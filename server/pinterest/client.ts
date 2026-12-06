import type { Board, Page, Pin, Section } from "../../shared/types.ts";
import { HttpError } from "../http-error.ts";
import { isLoggedIn, readFirefoxSession, type Session } from "./session.ts";

const RESOURCE_URL = "https://www.pinterest.com/resource";
const FIRST_PAGE_SIZE = 15;
const NEXT_PAGE_SIZE = 50;

interface RawImage {
  url: string;
  width: number;
  height: number;
}

interface RawPin {
  id: string;
  type?: string;
  is_promoted?: boolean;
  images?: Record<string, RawImage | undefined>;
  grid_title?: string;
  title?: string;
  description?: string;
  link?: string | null;
  dominant_color?: string;
}

interface RawBoard {
  id: string;
  name: string;
  section_count?: number;
}

interface RawSection {
  id: string;
  title: string;
}

interface ResourceResponse<T> {
  data: T;
  bookmark?: string;
  message?: string;
}

type Options = Record<string, unknown>;

let session = await readFirefoxSession();

export async function refreshSession() {
  session = await readFirefoxSession();
  return isLoggedIn(session);
}

function headers(current: Session) {
  const cookies = new Map(current.cookies);
  return {
    "User-Agent": current.userAgent,
    "X-Requested-With": "XMLHttpRequest",
    Accept: "application/json",
    "X-Pinterest-PWS-Handler": "www/[username].js",
    "X-CSRFToken": cookies.get("csrftoken") ?? "",
    Cookie: [...cookies].map(([name, value]) => `${name}=${value}`).join("; "),
  };
}

function send(method: "GET" | "POST", resource: string, options: Options, sourceUrl: string) {
  const params = new URLSearchParams({ source_url: sourceUrl, data: JSON.stringify({ options, context: {} }) });
  const init = { method, headers: headers(session) };
  if (method === "GET") return fetch(`${RESOURCE_URL}/${resource}/get/?${params}`, init);
  return fetch(`${RESOURCE_URL}/${resource}/create/`, { ...init, body: params });
}

async function call<T>(method: "GET" | "POST", resource: string, options: Options, sourceUrl = "/") {
  let response = await send(method, resource, options, sourceUrl);
  if (response.status === 401 && (await refreshSession())) {
    response = await send(method, resource, options, sourceUrl);
  }
  if (response.status === 401) throw new HttpError(401, "Log in to Pinterest first");
  const body: { resource_response?: ResourceResponse<T> } | null = await response.json().catch(() => null);
  if (!response.ok || !body?.resource_response) {
    throw new HttpError(502, body?.resource_response?.message ?? `Pinterest answered ${response.status}`);
  }
  return body.resource_response;
}

function toPin(raw: RawPin): Pin | null {
  if (raw.type !== "pin" || raw.is_promoted || !raw.images) return null;
  const small = raw.images["236x"];
  const grid = raw.images["474x"] ?? small;
  if (!grid) return null;
  const large = raw.images["736x"] ?? raw.images.orig ?? grid;
  const title = [raw.grid_title, raw.title, raw.description?.slice(0, 100)].map((text) => text?.trim()).find(Boolean);
  return {
    id: raw.id,
    title: title ?? "",
    image: grid.url,
    smallImage: small?.url ?? grid.url,
    largeImage: large.url,
    originalImage: (raw.images.orig ?? large).url,
    width: grid.width,
    height: grid.height,
    link: raw.link ?? null,
    color: raw.dominant_color ?? "#ddd",
  };
}

const nextBookmark = (response: ResourceResponse<unknown>) =>
  response.bookmark && response.bookmark !== "-end-" ? response.bookmark : null;

function toPage(items: RawPin[], response: ResourceResponse<unknown>): Page {
  return { pins: items.map(toPin).filter((pin) => pin !== null), bookmark: nextBookmark(response) };
}

const paged = (options: Options, bookmark: string | null): Options =>
  bookmark
    ? { ...options, page_size: NEXT_PAGE_SIZE, bookmarks: [bookmark] }
    : { ...options, page_size: FIRST_PAGE_SIZE };

export async function username() {
  const response = await call<{ username: string }>("GET", "UserSettingsResource", {}, "/settings/");
  return response.data.username;
}

export async function homeFeed(bookmark: string | null) {
  const options = {
    field_set_key: "hf_grid_partner",
    in_nux: false,
    prependPartner: false,
    prependUserNews: false,
    static_feed: false,
  };
  const response = await call<RawPin[]>("GET", "UserHomefeedResource", paged(options, bookmark));
  return toPage(response.data, response);
}

export async function search(query: string, bookmark: string | null) {
  const options = { query, scope: "pins", rs: "typed" };
  const sourceUrl = `/search/pins/?q=${encodeURIComponent(query)}`;
  const response = await call<{ results: RawPin[] }>("GET", "BaseSearchResource", paged(options, bookmark), sourceUrl);
  return toPage(response.data.results, response);
}

export async function relatedPins(pinId: string, bookmark: string | null) {
  const options = { pin: pinId, field_set_key: "react_grid_pin" };
  const response = await call<RawPin[]>("GET", "RelatedPinFeedResource", paged(options, bookmark), `/pin/${pinId}/`);
  return toPage(response.data, response);
}

async function everyPage<T>(resource: string, options: Options, sourceUrl = "/") {
  const all: T[] = [];
  let bookmark: string | null = null;
  do {
    const response: ResourceResponse<T[]> = await call("GET", resource, {
      ...options,
      page_size: 100,
      ...(bookmark && { bookmarks: [bookmark] }),
    }, sourceUrl);
    all.push(...response.data);
    bookmark = nextBookmark(response);
  } while (bookmark);
  return all;
}

async function sections(board: RawBoard): Promise<Section[]> {
  if (!board.section_count) return [];
  const raw = await everyPage<RawSection>("BoardSectionsResource", { board_id: board.id });
  return raw.map((section) => ({ id: section.id, title: section.title }));
}

export async function boards(owner: string): Promise<Board[]> {
  const options = { username: owner, privacy_filter: "all", sort: "custom", field_set_key: "profile_grid_item" };
  const raw = await everyPage<RawBoard>("BoardsResource", options, `/${owner}/boards/`);
  return Promise.all(
    raw.map(async (board) => ({ id: board.id, name: board.name, sections: await sections(board) })),
  );
}

export async function boardPins(boardId: string, bookmark: string | null) {
  const options = { board_id: boardId, field_set_key: "react_grid_pin", filter_section_pins: true, layout: "default" };
  const response = await call<RawPin[]>("GET", "BoardFeedResource", paged(options, bookmark));
  return toPage(response.data, response);
}

export async function sectionPins(sectionId: string, bookmark: string | null) {
  const options = { section_id: sectionId, field_set_key: "react_grid_pin", is_own_profile_pins: true };
  const response = await call<RawPin[]>("GET", "BoardSectionPinsResource", paged(options, bookmark));
  return toPage(response.data, response);
}

async function recommendations(type: "board" | "board_section", id: string, bookmark: string | null) {
  const response = await call<RawPin[]>("GET", "BoardContentRecommendationResource", paged({ type, id }, bookmark));
  return toPage(response.data, response);
}

export const boardIdeas = (boardId: string, bookmark: string | null) => recommendations("board", boardId, bookmark);

export const sectionIdeas = (sectionId: string, bookmark: string | null) =>
  recommendations("board_section", sectionId, bookmark);

export async function pin(pinId: string) {
  const options = { id: pinId, field_set_key: "auth_web_main_pin" };
  const response = await call<RawPin>("GET", "PinResource", options, `/pin/${pinId}/`);
  const found = toPin({ ...response.data, type: "pin" });
  if (!found) throw new HttpError(404, "That pin no longer exists");
  return found;
}

export async function saveToBoard(pinId: string, boardId: string, sectionId: string | null) {
  const options = { board_id: boardId, pin_id: pinId, section: sectionId, is_buyable_pin: false };
  const response = await call<RawPin>("POST", "RepinResource", options, `/pin/${pinId}/`);
  const saved = toPin({ ...response.data, type: "pin" });
  if (!saved) throw new HttpError(502, "Pinterest saved the pin but didn't say where");
  return saved;
}

import type { Board, Page, Pin, Section } from "../../shared/types.ts";
import { HttpError } from "../http-error.ts";
import { mapLimited } from "./concurrency.ts";
import { isLoggedIn, readFirefoxSession, type Session } from "./session.ts";

interface RawImage {
  url: string;
  width: number;
  height: number;
}

interface RawSize {
  width?: number;
  height?: number;
}

interface RawPin {
  id: string;
  type?: string;
  is_promoted?: boolean;
  images?: Record<string, RawImage | undefined>;
  image_large_url?: string;
  image_medium_url?: string;
  image_large_size_pixels?: RawSize;
  grid_title?: string;
  title?: string;
  description?: string;
  seo_alt_text?: string;
  auto_alt_text?: string;
  link?: string | null;
  dominant_color?: string;
}

interface RawBoard {
  id: string;
  name: string;
  section_count?: number;
}

interface RawPublicBoard {
  id?: string;
  name?: string;
  pin_count?: number;
  url?: string;
}

interface PublicBoard {
  id: string;
  name: string;
  pinCount: number;
  url: string;
}

interface OEmbedResponse {
  url?: string;
  title?: string;
  thumbnail_url?: string;
  thumbnail_width?: number;
  thumbnail_height?: number;
  width?: number;
  height?: number;
}

interface RawSection {
  id: string;
  title: string;
}

interface ResourceResponse<T> {
  data?: T;
  bookmark?: string;
  message?: string;
}

interface ResolvedImages {
  image: string;
  smallImage: string;
  largeImage: string;
  originalImage: string;
  width: number;
  height: number;
}

type Options = Record<string, unknown>;

const RESOURCE_URL = "https://www.pinterest.com/resource";
const OEMBED_URL = "https://www.pinterest.com/oembed.json";
const DEFAULT_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:144.0) Gecko/20100101 Firefox/144.0";
const DEFAULT_IMAGE_SIZE = 474;
const FIRST_PAGE_SIZE = 15;
const NEXT_PAGE_SIZE = 50;
const REQUEST_TIMEOUT_MS = 15_000;
const MAX_RETRIES = 3;
const BASE_BACKOFF_MS = 300;
const MAX_BACKOFF_MS = 10_000;
const BOARD_CONCURRENCY = 4;
const ENCRYPTED_PIN_PREFIX = "e1_";
const MAX_SEARCH_HINTS = 500;
const SEARCH_HINT_MAX_LENGTH = 80;

function headers(current: Session): Record<string, string> {
  const cookies = new Map(current.cookies);
  const result: Record<string, string> = {
    "User-Agent": current.userAgent || DEFAULT_USER_AGENT,
    "X-Requested-With": "XMLHttpRequest",
    Accept: "application/json",
    "X-Pinterest-PWS-Handler": "www/[username].js",
  };
  const csrf = cookies.get("csrftoken");
  if (csrf) result["X-CSRFToken"] = csrf;
  if (cookies.size > 0) {
    result.Cookie = [...cookies].map(([name, value]) => `${name}=${value}`).join("; ");
  }
  return result;
}

function isRetryableStatus(status: number) {
  return status === 429 || status >= 500;
}

function retryDelayMs(response: Response | null, attempt: number) {
  const retryAfter = response?.headers.get("Retry-After");
  if (retryAfter !== null && retryAfter !== undefined) {
    const seconds = Number(retryAfter.trim());
    if (Number.isFinite(seconds) && seconds >= 0) {
      return Math.min(seconds * 1000, MAX_BACKOFF_MS);
    }
  }
  const ceiling = Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS * 2 ** attempt);
  return Math.round(ceiling * (0.5 + Math.random() * 0.5));
}

function sendOnce(
  method: "GET" | "POST",
  resource: string,
  options: Options,
  sourceUrl: string,
  current: Session,
) {
  const params = new URLSearchParams({ source_url: sourceUrl, data: JSON.stringify({ options, context: {} }) });
  const init: RequestInit = {
    method,
    headers: headers(current),
    signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
  };
  if (method === "GET") return fetch(`${RESOURCE_URL}/${resource}/get/?${params}`, init);
  return fetch(`${RESOURCE_URL}/${resource}/create/`, { ...init, body: params });
}

function derivePinimgSize(url: string, size: string) {
  return url.replace(/(https?:\/\/i\.pinimg\.com\/)(?:236x|474x|564x|736x)(\/)/, `$1${size}$2`);
}

function positiveSize(value: number | undefined) {
  return typeof value === "number" && Number.isFinite(value) && value > 0 ? value : DEFAULT_IMAGE_SIZE;
}

function resolveImages(raw: RawPin): ResolvedImages | null {
  if (raw.images) {
    const small = raw.images["236x"];
    const grid = raw.images["474x"] ?? small;
    if (grid) {
      const large = raw.images["736x"] ?? raw.images.orig ?? grid;
      return {
        image: grid.url,
        smallImage: small?.url ?? grid.url,
        largeImage: large.url,
        originalImage: (raw.images.orig ?? large).url,
        width: grid.width,
        height: grid.height,
      };
    }
  }
  const largeUrl = raw.image_large_url;
  const mediumUrl = raw.image_medium_url;
  const primaryUrl = largeUrl ?? mediumUrl;
  if (!primaryUrl) return null;
  const largeImage = largeUrl ?? derivePinimgSize(mediumUrl!, "736x");
  return {
    image: primaryUrl,
    smallImage: mediumUrl ?? primaryUrl,
    largeImage,
    originalImage: derivePinimgSize(largeImage, "originals"),
    width: positiveSize(raw.image_large_size_pixels?.width),
    height: positiveSize(raw.image_large_size_pixels?.height),
  };
}

function firstText(values: readonly unknown[]) {
  return values.map((candidate) => (typeof candidate === "string" ? candidate.trim() : "")).find(Boolean);
}

function toPin(raw: RawPin): Pin | null {
  if (!raw.id || (raw.type && raw.type !== "pin") || raw.is_promoted) return null;
  const images = resolveImages(raw);
  if (!images) return null;
  const description = typeof raw.description === "string" ? raw.description.slice(0, 100) : "";
  const title = firstText([raw.grid_title, raw.title, description]);
  return {
    id: raw.id,
    title: title ?? "",
    ...images,
    link: raw.link ?? null,
    color: raw.dominant_color ?? "#ddd",
  };
}

function extractPinId(url: string) {
  return url.match(/\/pin\/(\d+)/)?.[1] ?? null;
}

function isEncryptedPinId(pinId: string) {
  return pinId.startsWith(ENCRYPTED_PIN_PREFIX);
}

function searchHintFor(raw: RawPin): string | null {
  const text = firstText([raw.grid_title, raw.title, raw.seo_alt_text, raw.auto_alt_text, raw.description]);
  return text ? text.slice(0, SEARCH_HINT_MAX_LENGTH).trim() : null;
}

function nextBookmark(response: ResourceResponse<unknown>) {
  return response.bookmark && response.bookmark !== "-end-" ? response.bookmark : null;
}

function toPage(items: unknown, response: ResourceResponse<unknown>): Page {
  const list = Array.isArray(items) ? (items as RawPin[]) : [];
  return { pins: list.map(toPin).filter((pin) => pin !== null), bookmark: nextBookmark(response) };
}

function paged(options: Options, bookmark: string | null): Options {
  return bookmark
    ? { ...options, page_size: NEXT_PAGE_SIZE, bookmarks: [bookmark] }
    : { ...options, page_size: FIRST_PAGE_SIZE };
}

function createPinterestClient(loadSession: () => Promise<Session> = readFirefoxSession) {
  let session: Session | null = null;
  let inflightRefresh: Promise<boolean> | null = null;
  const searchHints = new Map<string, string>();

  function rememberHints(items: unknown) {
    if (!Array.isArray(items)) return;
    for (const item of items as RawPin[]) {
      if (!item?.id) continue;
      const hint = searchHintFor(item);
      if (!hint) continue;
      searchHints.delete(item.id);
      searchHints.set(item.id, hint);
      if (searchHints.size > MAX_SEARCH_HINTS) {
        const oldest = searchHints.keys().next().value;
        if (oldest !== undefined) searchHints.delete(oldest);
      }
    }
  }

  function pageFrom(items: unknown, response: ResourceResponse<unknown>): Page {
    rememberHints(items);
    return toPage(items, response);
  }

  async function refreshSession(): Promise<boolean> {
    if (!inflightRefresh) {
      inflightRefresh = loadSession()
        .then((loaded) => {
          session = loaded;
          return isLoggedIn(loaded);
        })
        .finally(() => {
          inflightRefresh = null;
        });
    }
    return inflightRefresh;
  }

  async function currentSession(): Promise<Session> {
    if (session) return session;
    await refreshSession();
    return session ?? { cookies: [], userAgent: DEFAULT_USER_AGENT };
  }

  async function sendWithRetry(method: "GET" | "POST", resource: string, options: Options, sourceUrl: string) {
    const current = await currentSession();
    let lastError: unknown;
    for (let attempt = 0; attempt <= MAX_RETRIES; attempt++) {
      try {
        const response = await sendOnce(method, resource, options, sourceUrl, current);
        if (!isRetryableStatus(response.status) || attempt === MAX_RETRIES) return response;
        await Bun.sleep(retryDelayMs(response, attempt));
      } catch (error) {
        lastError = error;
        if (attempt === MAX_RETRIES) break;
        await Bun.sleep(retryDelayMs(null, attempt));
      }
    }
    const reason = lastError instanceof Error ? lastError.message : "Network error";
    throw new HttpError(502, `Pinterest request failed: ${reason}`);
  }

  async function call<T>(method: "GET" | "POST", resource: string, options: Options, sourceUrl = "/") {
    let response = await sendWithRetry(method, resource, options, sourceUrl);
    if (response.status === 401 && (await refreshSession())) {
      response = await sendWithRetry(method, resource, options, sourceUrl);
    }
    if (response.status === 401) throw new HttpError(401, "Log in to Pinterest first");
    const body: { resource_response?: ResourceResponse<T> } | null = await response.json().catch(() => null);
    if (response.status === 404) {
      throw new HttpError(404, body?.resource_response?.message ?? "Pinterest pin or resource not found");
    }
    if (!response.ok || !body?.resource_response) {
      throw new HttpError(502, body?.resource_response?.message ?? `Pinterest answered ${response.status}`);
    }
    return body.resource_response;
  }

  async function username(): Promise<string> {
    const response = await call<{ username?: string }>("GET", "UserSettingsResource", {}, "/settings/");
    if (!response.data?.username) throw new HttpError(502, "Pinterest did not return a username");
    return response.data.username;
  }

  async function homeFeed(bookmark: string | null): Promise<Page> {
    const options = {
      field_set_key: "hf_grid_partner",
      in_nux: false,
      prependPartner: false,
      prependUserNews: false,
      static_feed: false,
    };
    const response = await call<RawPin[]>("GET", "UserHomefeedResource", paged(options, bookmark));
    return pageFrom(response.data, response);
  }

  async function search(query: string, bookmark: string | null): Promise<Page> {
    const options = { query, scope: "pins", rs: "typed" };
    const sourceUrl = `/search/pins/?q=${encodeURIComponent(query)}`;
    const response = await call<{ results?: RawPin[] }>(
      "GET",
      "BaseSearchResource",
      paged(options, bookmark),
      sourceUrl,
    );
    return pageFrom(response.data?.results, response);
  }

  async function relatedFallback(pinId: string, bookmark: string | null): Promise<Page> {
    const hint = searchHints.get(pinId);
    if (!hint) return { pins: [], bookmark: null };
    try {
      return await search(hint, bookmark);
    } catch {
      return { pins: [], bookmark: null };
    }
  }

  async function relatedPins(pinId: string, bookmark: string | null): Promise<Page> {
    if (isEncryptedPinId(pinId)) return relatedFallback(pinId, bookmark);
    const options = { pin: pinId, field_set_key: "react_grid_pin" };
    try {
      const response = await call<RawPin[]>(
        "GET",
        "RelatedPinFeedResource",
        paged(options, bookmark),
        `/pin/${pinId}/`,
      );
      return pageFrom(response.data, response);
    } catch (error) {
      if (error instanceof HttpError && error.status === 404) {
        return relatedFallback(pinId, bookmark);
      }
      throw error;
    }
  }

  async function everyPage<T>(resource: string, options: Options, sourceUrl = "/"): Promise<T[]> {
    const all: T[] = [];
    let bookmark: string | null = null;
    do {
      const response: ResourceResponse<T[]> = await call(
        "GET",
        resource,
        {
          ...options,
          page_size: 100,
          ...(bookmark && { bookmarks: [bookmark] }),
        },
        sourceUrl,
      );
      if (Array.isArray(response.data)) all.push(...response.data);
      const next = nextBookmark(response);
      bookmark = next && next !== bookmark ? next : null;
    } while (bookmark);
    return all;
  }

  async function sections(board: RawBoard): Promise<Section[]> {
    if (!board.section_count) return [];
    const raw = await everyPage<RawSection>("BoardSectionsResource", { board_id: board.id });
    return raw.map((section) => ({ id: section.id, title: section.title }));
  }

  async function boards(owner: string): Promise<Board[]> {
    const options = { username: owner, privacy_filter: "all", sort: "custom", field_set_key: "profile_grid_item" };
    const raw = await everyPage<RawBoard>("BoardsResource", options, `/${owner}/boards/`);
    return mapLimited(raw, BOARD_CONCURRENCY, async (board) => ({
      id: board.id,
      name: board.name,
      sections: await sections(board),
    }));
  }

  async function boardPins(boardId: string, bookmark: string | null): Promise<Page> {
    const options = { board_id: boardId, field_set_key: "react_grid_pin", filter_section_pins: true, layout: "default" };
    const response = await call<RawPin[]>("GET", "BoardFeedResource", paged(options, bookmark));
    return pageFrom(response.data, response);
  }

  async function sectionPins(sectionId: string, bookmark: string | null): Promise<Page> {
    const options = { section_id: sectionId, field_set_key: "react_grid_pin", is_own_profile_pins: true };
    const response = await call<RawPin[]>("GET", "BoardSectionPinsResource", paged(options, bookmark));
    return pageFrom(response.data, response);
  }

  async function recommendations(type: "board" | "board_section", id: string, bookmark: string | null): Promise<Page> {
    const response = await call<RawPin[]>(
      "GET",
      "BoardContentRecommendationResource",
      paged({ type, id }, bookmark),
    );
    return pageFrom(response.data, response);
  }

  function boardIdeas(boardId: string, bookmark: string | null): Promise<Page> {
    return recommendations("board", boardId, bookmark);
  }

  function sectionIdeas(sectionId: string, bookmark: string | null): Promise<Page> {
    return recommendations("board_section", sectionId, bookmark);
  }

  async function pin(pinId: string): Promise<Pin> {
    const options = { id: pinId, field_set_key: "auth_web_main_pin" };
    const response = await call<RawPin>("GET", "PinResource", options, `/pin/${pinId}/`);
    const found = response.data && typeof response.data === "object" ? toPin({ ...response.data, type: "pin" }) : null;
    if (!found) throw new HttpError(404, "That pin no longer exists");
    return found;
  }

  async function exploreFeed(category?: string, bookmark?: string | null): Promise<Page> {
    const feed = category || "featured";
    const options = { feed, is_category_feed: true };
    const response = await call<RawPin[]>("GET", "CategoryFeedResource", paged(options, bookmark ?? null), "/ideas/");
    return pageFrom(response.data, response);
  }

  async function publicBoard(owner: string, slug: string): Promise<PublicBoard> {
    const sourceUrl = `/${encodeURIComponent(owner)}/${encodeURIComponent(slug)}/`;
    const options = { username: owner, slug, field_set_key: "detailed" };
    const response = await call<RawPublicBoard>("GET", "BoardResource", options, sourceUrl);
    const data = response.data;
    if (!data || typeof data !== "object" || !data.id) {
      throw new HttpError(404, "That board was not found");
    }
    return {
      id: data.id,
      name: data.name ?? slug,
      pinCount: typeof data.pin_count === "number" ? data.pin_count : 0,
      url: data.url ?? sourceUrl,
    };
  }

  async function publicBoardPins(boardId: string, boardUrl: string, bookmark?: string | null): Promise<Page> {
    const options = {
      board_id: boardId,
      board_url: boardUrl,
      field_set_key: "react_grid_pin",
      filter_section_pins: false,
      layout: "default",
    };
    const response = await call<RawPin[]>("GET", "BoardFeedResource", paged(options, bookmark ?? null), boardUrl || "/");
    return pageFrom(response.data, response);
  }

  async function oembedPin(pinUrl: string): Promise<Pin | null> {
    const current = await currentSession();
    const url = `${OEMBED_URL}?url=${encodeURIComponent(pinUrl)}`;
    try {
      const response = await fetch(url, {
        headers: {
          "User-Agent": current.userAgent || DEFAULT_USER_AGENT,
          Accept: "application/json",
        },
        signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
      });
      if (!response.ok) return null;
      const data = (await response.json()) as OEmbedResponse | null;
      if (!data?.thumbnail_url) return null;
      const id = extractPinId(data.url ?? "") ?? extractPinId(pinUrl);
      if (!id) return null;
      const smallImage = data.thumbnail_url;
      const largeImage = smallImage.replace("/236x/", "/736x/");
      return {
        id,
        title: data.title?.trim() ?? "",
        image: largeImage,
        smallImage,
        largeImage,
        originalImage: derivePinimgSize(largeImage, "originals"),
        width: positiveSize(data.thumbnail_width ?? data.width),
        height: positiveSize(data.thumbnail_height ?? data.height),
        link: null,
        color: "#ddd",
      };
    } catch {
      return null;
    }
  }

  async function saveToBoard(pinId: string, boardId: string, sectionId: string | null): Promise<Pin> {
    const options = { board_id: boardId, pin_id: pinId, section: sectionId, is_buyable_pin: false };
    const response = await call<RawPin>("POST", "RepinResource", options, `/pin/${pinId}/`);
    const saved = response.data && typeof response.data === "object" ? toPin({ ...response.data, type: "pin" }) : null;
    if (!saved) throw new HttpError(502, "Pinterest saved the pin but didn't say where");
    return saved;
  }

  return {
    boardIdeas,
    boardPins,
    boards,
    exploreFeed,
    homeFeed,
    oembedPin,
    pin,
    publicBoard,
    publicBoardPins,
    refreshSession,
    relatedPins,
    saveToBoard,
    search,
    sectionIdeas,
    sectionPins,
    username,
  };
}

const defaultClient = createPinterestClient();
const {
  boardIdeas,
  boardPins,
  boards,
  exploreFeed,
  homeFeed,
  oembedPin,
  pin,
  publicBoard,
  publicBoardPins,
  refreshSession,
  relatedPins,
  saveToBoard,
  search,
  sectionIdeas,
  sectionPins,
  username,
} = defaultClient;

export {
  boardIdeas,
  boardPins,
  boards,
  createPinterestClient,
  exploreFeed,
  homeFeed,
  oembedPin,
  pin,
  publicBoard,
  publicBoardPins,
  refreshSession,
  relatedPins,
  saveToBoard,
  search,
  sectionIdeas,
  sectionPins,
  username,
};
export type { PublicBoard };

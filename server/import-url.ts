import path from "node:path";
import type { ImportUrlResult, Pin } from "../shared/types.ts";
import { HttpError } from "./http-error.ts";
import * as library from "./library.ts";
import * as pinterest from "./pinterest/client.ts";
import { storeImportedImage } from "./uploads.ts";

interface ImportUrlInput {
  url: string;
  folderId?: string;
  maxPins?: number;
}

type ClassifiedUrl =
  | { kind: "pin"; pinId: string }
  | { kind: "board"; username: string; slug: string }
  | { kind: "other" };

const FETCH_TIMEOUT_MS = 10_000;
const MAX_REDIRECTS = 5;
const MAX_IMAGE_BYTES = 25 * 1024 * 1024;
const DEFAULT_MAX_PINS = 100;
const CAP_MAX_PINS = 200;
const DEFAULT_IMPORT_FOLDER = "Imported";
const PLACEHOLDER_COLOR = "#2a2a2e";

const PINTEREST_PIN_RE = /(?:^|\.)pinterest\.[a-z.]+\/pin\/(\d+)/i;
const PINTEREST_BOARD_RE = /(?:^|\.)pinterest\.[a-z.]+\/([^/?#]+)\/([^/?#]+)\/?/i;
const RESERVED_PINTEREST_SEGMENTS = new Set(["pin", "search", "ideas", "today"]);

function ipv4Octets(host: string): number[] | null {
  const parts = host.split(".");
  if (parts.length !== 4) return null;
  const octets = parts.map(Number);
  return octets.every((n) => Number.isInteger(n) && n >= 0 && n <= 255) ? octets : null;
}

function isPrivateIpv4(octets: number[]): boolean {
  const [a, b] = octets;
  if (a === 0 || a === 10 || a === 127) return true;
  if (a === 169 && b === 254) return true;
  if (a === 192 && b === 168) return true;
  if (a === 172 && b! >= 16 && b! <= 31) return true;
  return false;
}

function isBlockedHost(hostname: string): boolean {
  const lower = hostname.toLowerCase().replace(/^\[|\]$/g, "").replace(/\.$/, "");
  if (!lower || lower === "localhost" || lower.endsWith(".localhost")) return true;
  if (lower.endsWith(".local") || lower.endsWith(".internal")) return true;
  if (lower === "::1" || lower === "::") return true;
  if (lower.startsWith("fc") || lower.startsWith("fd")) return true;
  if (/^fe[89ab]/.test(lower)) return true;

  const ipv4 = ipv4Octets(lower);
  if (ipv4) return isPrivateIpv4(ipv4);

  if (lower.startsWith("::ffff:")) {
    const rest = lower.slice(7);
    const mappedDotted = ipv4Octets(rest);
    if (mappedDotted) return isPrivateIpv4(mappedDotted);
    const mappedHex = rest.match(/^([0-9a-f]{1,4}):([0-9a-f]{1,4})$/);
    if (mappedHex) {
      const hi = Number.parseInt(mappedHex[1]!, 16);
      const lo = Number.parseInt(mappedHex[2]!, 16);
      return isPrivateIpv4([hi >> 8, hi & 0xff, lo >> 8, lo & 0xff]);
    }
  }
  return false;
}

function assertSafeUrl(rawUrl: string): URL {
  let parsed: URL;
  try {
    parsed = new URL(rawUrl.trim());
  } catch {
    throw new HttpError(400, "Enter a valid URL");
  }
  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    throw new HttpError(400, "Only http and https URLs are supported");
  }
  if (isBlockedHost(parsed.hostname)) {
    throw new HttpError(400, "Local and private network URLs are not allowed");
  }
  return parsed;
}

function classifyUrl(url: URL): ClassifiedUrl {
  const target = `${url.hostname}${url.pathname}`;
  const pinMatch = target.match(PINTEREST_PIN_RE);
  if (pinMatch?.[1]) return { kind: "pin", pinId: pinMatch[1] };

  const boardMatch = target.match(PINTEREST_BOARD_RE);
  if (boardMatch?.[1] && boardMatch[2]) {
    const username = decodeURIComponent(boardMatch[1]);
    const slug = decodeURIComponent(boardMatch[2]);
    if (!RESERVED_PINTEREST_SEGMENTS.has(username.toLowerCase())) {
      return { kind: "board", username, slug };
    }
  }
  return { kind: "other" };
}

async function safeFetch(initialUrl: URL): Promise<Response> {
  let current = initialUrl;
  for (let hop = 0; hop <= MAX_REDIRECTS; hop++) {
    assertSafeUrl(current.href);
    const response = await fetch(current.href, {
      redirect: "manual",
      signal: AbortSignal.timeout(FETCH_TIMEOUT_MS),
      headers: { "User-Agent": "Mozilla/5.0 (compatible; Pinit/1.0)" },
    });
    if (response.status >= 300 && response.status < 400) {
      const location = response.headers.get("location");
      if (!location) throw new HttpError(502, "Redirect without location");
      current = new URL(location, current);
      continue;
    }
    assertSafeUrl(response.url || current.href);
    if (!response.ok) throw new HttpError(502, `Could not fetch URL (HTTP ${response.status})`);
    return response;
  }
  throw new HttpError(502, "Too many redirects");
}

function decodeHtmlEntities(text: string): string {
  return text
    .replace(/&amp;/g, "&")
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .trim();
}

function extractMetaContent(html: string, names: string[]): string | null {
  const tags = html.match(/<meta\b[^>]*>/gi) ?? [];
  for (const tag of tags) {
    const attr = tag.match(/\b(?:property|name)\s*=\s*(?:"([^"]*)"|'([^']*)')/i);
    const key = (attr?.[1] ?? attr?.[2] ?? "").toLowerCase();
    if (!names.includes(key)) continue;
    const content = tag.match(/\bcontent\s*=\s*(?:"([^"]*)"|'([^']*)')/i);
    const value = content?.[1] ?? content?.[2];
    if (value) return decodeHtmlEntities(value);
  }
  return null;
}

function extractHtmlTitle(html: string, fallback: string): string {
  const ogTitle = extractMetaContent(html, ["og:title", "twitter:title"]);
  if (ogTitle) return ogTitle;
  const match = html.match(/<title[^>]*>([^<]*)<\/title>/i);
  return match?.[1] ? decodeHtmlEntities(match[1]) : fallback;
}

function titleFromUrl(url: URL): string {
  const base = path.parse(decodeURIComponent(url.pathname)).name;
  return base || url.hostname;
}

function resolveTargetFolder(folderId: string | undefined): { id: string; name?: string } {
  if (folderId) return { id: folderId };
  const folder = library.findOrCreateFolder(DEFAULT_IMPORT_FOLDER);
  return { id: folder.id, name: folder.name };
}

function parseRssTag(block: string, tag: string): string {
  const match = block.match(new RegExp(`<${tag}[^>]*>(?:<!\\[CDATA\\[)?([\\s\\S]*?)(?:\\]\\]>)?<\\/${tag}>`, "i"));
  return match?.[1] ? decodeHtmlEntities(match[1]) : "";
}

function upgradePinterestImage(url: string, size: string): string {
  return url.replace(/\/236x\//, `/${size}/`);
}

function parseBoardRss(xml: string, fallbackName: string, limit: number): { boardName: string; pins: Pin[] } {
  const channelTitle = parseRssTag(xml.split(/<item\b/i)[0] ?? "", "title") || fallbackName;
  const items = xml.match(/<item\b[\s\S]*?<\/item>/gi) ?? [];
  const pins: Pin[] = [];

  for (const item of items) {
    if (pins.length >= limit) break;
    const link = parseRssTag(item, "link") || parseRssTag(item, "guid");
    const description = parseRssTag(item, "description");
    const imgMatch =
      description.match(/<img[^>]+src=["']([^"']+)["']/i) ??
      item.match(/<media:content[^>]+url=["']([^"']+)["']/i) ??
      item.match(/<enclosure[^>]+url=["']([^"']+)["']/i);
    const rawImage = imgMatch?.[1];
    if (!rawImage) continue;

    const pinIdMatch = link.match(/\/pin\/(\d+)/i);
    const id = pinIdMatch?.[1] ?? `rss-${crypto.randomUUID()}`;
    const small = rawImage;
    const medium = upgradePinterestImage(rawImage, "474x");
    const large = upgradePinterestImage(rawImage, "736x");
    const original = upgradePinterestImage(rawImage, "originals");

    pins.push({
      id,
      title: parseRssTag(item, "title"),
      image: medium,
      smallImage: small,
      largeImage: large,
      originalImage: original,
      width: 1,
      height: 1,
      link: link || null,
      color: PLACEHOLDER_COLOR,
    });
  }
  return { boardName: channelTitle, pins };
}

async function importPinterestPin(url: URL, pinId: string, folderId?: string): Promise<ImportUrlResult> {
  let loaded: Pin | null = null;
  try {
    loaded = await pinterest.pin(pinId);
  } catch {
    loaded = await pinterest.oembedPin(url.href);
  }
  if (!loaded) throw new HttpError(404, "Could not load that Pinterest pin");
  const target = resolveTargetFolder(folderId);
  library.addPins([loaded], target.id);
  return {
    kind: "pin",
    imported: 1,
    folderId: target.id,
    folderName: target.name,
    pin: loaded,
  };
}

async function fetchBoardPinsJson(username: string, slug: string, limit: number): Promise<{ boardName: string; pins: Pin[] }> {
  const board = await pinterest.publicBoard(username, slug);
  const boardUrl = board.url ?? `/${username}/${slug}/`;
  const collected: Pin[] = [];
  let bookmark: string | null = null;
  while (collected.length < limit) {
    const page = await pinterest.publicBoardPins(board.id, boardUrl, bookmark ?? undefined);
    collected.push(...page.pins);
    if (!page.bookmark || page.bookmark === bookmark || page.pins.length === 0) break;
    bookmark = page.bookmark;
  }
  return { boardName: board.name || slug, pins: collected.slice(0, limit) };
}

async function fetchBoardPinsRss(username: string, slug: string, limit: number): Promise<{ boardName: string; pins: Pin[] }> {
  const rssUrl = new URL(`https://www.pinterest.com/${encodeURIComponent(username)}/${encodeURIComponent(slug)}.rss`);
  const response = await safeFetch(rssUrl);
  const xml = await response.text();
  return parseBoardRss(xml, slug, limit);
}

async function importPinterestBoard(
  username: string,
  slug: string,
  folderId: string | undefined,
  maxPins: number,
): Promise<ImportUrlResult> {
  let result: { boardName: string; pins: Pin[] };
  try {
    result = await fetchBoardPinsJson(username, slug, maxPins);
    if (result.pins.length === 0) result = await fetchBoardPinsRss(username, slug, maxPins);
  } catch {
    result = await fetchBoardPinsRss(username, slug, maxPins);
  }
  if (result.pins.length === 0) throw new HttpError(404, "No pins found in that board");

  const folder = folderId ? { id: folderId, name: undefined } : library.createFolder(result.boardName, null);
  library.addPins(result.pins, folder.id);
  return {
    kind: "board",
    imported: result.pins.length,
    folderId: folder.id,
    folderName: folder.name ?? result.boardName,
  };
}

async function storeFetchedImage(response: Response, title: string, link: string | null, folderId?: string): Promise<ImportUrlResult> {
  const contentType = response.headers.get("content-type") ?? "";
  if (!contentType.toLowerCase().startsWith("image/")) {
    throw new HttpError(400, "Linked image did not return an image response");
  }
  const bytes = new Uint8Array(await response.arrayBuffer());
  if (bytes.byteLength === 0 || bytes.byteLength > MAX_IMAGE_BYTES) {
    throw new HttpError(400, "Image is empty or exceeds the 25 MB limit");
  }
  const target = resolveTargetFolder(folderId);
  const pin = await storeImportedImage({
    bytes,
    contentType,
    title,
    link,
    sourceUrl: response.url,
    folderId: target.id,
  });
  return {
    kind: "image",
    imported: 1,
    folderId: target.id,
    folderName: target.name,
    pin,
  };
}

async function importImageOrWebpage(url: URL, folderId?: string): Promise<ImportUrlResult> {
  const response = await safeFetch(url);
  const contentType = (response.headers.get("content-type") ?? "").toLowerCase();

  if (contentType.startsWith("image/")) {
    return storeFetchedImage(response, titleFromUrl(url), null, folderId);
  }
  if (contentType.includes("text/html") || contentType.includes("application/xhtml")) {
    const html = await response.text();
    const imageMeta = extractMetaContent(html, ["og:image", "twitter:image"]);
    if (!imageMeta) throw new HttpError(400, "No og:image or twitter:image found on that page");
    const pageUrl = response.url || url.href;
    const imageUrl = assertSafeUrl(new URL(imageMeta, pageUrl).href);
    const imageResponse = await safeFetch(imageUrl);
    const title = extractHtmlTitle(html, titleFromUrl(url));
    return storeFetchedImage(imageResponse, title, pageUrl, folderId);
  }
  throw new HttpError(400, "URL must point to a Pinterest pin or board, an image, or a webpage with an image");
}

async function importFromUrl(input: ImportUrlInput): Promise<ImportUrlResult> {
  const url = assertSafeUrl(input.url);
  const maxPins = Math.min(Math.max(1, input.maxPins ?? DEFAULT_MAX_PINS), CAP_MAX_PINS);
  const classified = classifyUrl(url);

  if (classified.kind === "pin") return importPinterestPin(url, classified.pinId, input.folderId);
  if (classified.kind === "board") return importPinterestBoard(classified.username, classified.slug, input.folderId, maxPins);
  return importImageOrWebpage(url, input.folderId);
}

export { assertSafeUrl, classifyUrl, importFromUrl };

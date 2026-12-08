import { mkdir, rename, rm } from "node:fs/promises";
import path from "node:path";
import { UPLOAD_ID_PREFIX, type Pin } from "../shared/types.ts";
import { matchesEtag } from "./etag.ts";
import { HttpError } from "./http-error.ts";
import { addPins } from "./library.ts";
import { UPLOADS_DIR, UPLOADS_URL, uploadFile } from "./paths.ts";

const PLACEHOLDER_COLOR = "#2a2a2e";
const SAFE_FILE_NAME = /^[\w-]+\.\w+$/;
const RESIZABLE_EXTENSIONS = new Set([".jpg", ".jpeg", ".png", ".webp", ".gif", ".avif"]);
const MIN_THUMB_WIDTH = 64;
const MAX_THUMB_WIDTH = 1600;
const THUMB_QUALITY = 80;
const IMMUTABLE_CACHE = "public, max-age=31536000, immutable";

const pendingThumbs = new Map<string, Promise<string | null>>();

const MIME_EXTENSIONS: Record<string, string> = {
  "image/jpeg": ".jpg",
  "image/jpg": ".jpg",
  "image/png": ".png",
  "image/webp": ".webp",
  "image/gif": ".gif",
  "image/avif": ".avif",
  "image/svg+xml": ".svg",
};

const extension = (file: File) => path.extname(file.name).toLowerCase().replace(/[^.\w]/g, "") || ".jpg";

function extensionFor(contentType: string, sourceUrl: string): string {
  const mime = (contentType.split(";")[0] ?? "").trim().toLowerCase();
  const mapped = MIME_EXTENSIONS[mime];
  if (mapped) return mapped;
  try {
    const ext = path.extname(new URL(sourceUrl).pathname).toLowerCase().replace(/[^.\w]/g, "");
    if (ext) return ext;
  } catch {}
  return ".jpg";
}

async function store(file: File, name: string) {
  await Bun.write(path.join(UPLOADS_DIR, name), file);
  return UPLOADS_URL + name;
}

export async function storeImportedImage(options: {
  bytes: Uint8Array;
  contentType: string;
  title: string;
  link: string | null;
  sourceUrl: string;
  folderId: string;
}): Promise<Pin> {
  const id = crypto.randomUUID();
  const filename = `${id}${extensionFor(options.contentType, options.sourceUrl)}`;
  await mkdir(UPLOADS_DIR, { recursive: true });
  await Bun.write(path.join(UPLOADS_DIR, filename), options.bytes);
  const url = UPLOADS_URL + filename;
  const pin: Pin = {
    id: UPLOAD_ID_PREFIX + id,
    title: options.title,
    image: url,
    smallImage: url,
    largeImage: url,
    originalImage: url,
    width: 1,
    height: 1,
    link: options.link,
    color: PLACEHOLDER_COLOR,
  };
  addPins([pin], options.folderId);
  return pin;
}

export async function uploadImage(form: FormData, folderId: string): Promise<Pin> {
  const file = form.get("file");
  if (!(file instanceof File) || !file.type.startsWith("image/")) throw new HttpError(400, "Only images can be uploaded");
  const thumbnail = form.get("thumbnail");
  const id = crypto.randomUUID();
  await mkdir(UPLOADS_DIR, { recursive: true });
  const original = await store(file, `${id}${extension(file)}`);
  const small = thumbnail instanceof File ? await store(thumbnail, `${id}-small${extension(thumbnail)}`) : original;
  const pin: Pin = {
    id: UPLOAD_ID_PREFIX + id,
    title: path.parse(file.name).name,
    image: small,
    smallImage: small,
    largeImage: original,
    originalImage: original,
    width: Number(form.get("width")) || 1,
    height: Number(form.get("height")) || 1,
    link: null,
    color: PLACEHOLDER_COLOR,
  };
  addPins([pin], folderId);
  return pin;
}

function parseThumbWidth(request: Request): number | null {
  const raw = new URL(request.url).searchParams.get("w");
  if (!raw) return null;
  const width = Number(raw);
  if (!Number.isInteger(width) || width < MIN_THUMB_WIDTH || width > MAX_THUMB_WIDTH) return null;
  return width;
}

function fileEtag(file: ReturnType<typeof Bun.file>): string {
  return `"${file.size.toString(36)}-${file.lastModified.toString(36)}"`;
}

async function generateThumb(sourcePath: string, thumbPath: string, width: number): Promise<string | null> {
  const magick = Bun.which("magick");
  if (!magick) return null;
  await mkdir(path.dirname(thumbPath), { recursive: true });
  const tempPath = `${thumbPath}.${crypto.randomUUID()}.tmp`;
  const proc = Bun.spawn(
    [magick, `${sourcePath}[0]`, "-auto-orient", "-thumbnail", `${width}x>`, "-strip", "-quality", String(THUMB_QUALITY), `webp:${tempPath}`],
    { stdout: "ignore", stderr: "ignore" },
  );
  if ((await proc.exited) !== 0) {
    await rm(tempPath, { force: true });
    return null;
  }
  await rename(tempPath, thumbPath);
  return thumbPath;
}

async function cachedThumbPath(sourcePath: string, name: string, width: number): Promise<string | null> {
  const thumbPath = path.join(UPLOADS_DIR, ".thumbs", `${name}-w${width}.webp`);
  const existing = Bun.file(thumbPath);
  if (await existing.exists()) return thumbPath;

  const inflight = pendingThumbs.get(thumbPath);
  if (inflight) return inflight;

  const task = generateThumb(sourcePath, thumbPath, width).finally(() => pendingThumbs.delete(thumbPath));
  pendingThumbs.set(thumbPath, task);
  return task;
}

function fileResponse(request: Request, file: ReturnType<typeof Bun.file>, contentType?: string): Response {
  const etag = fileEtag(file);
  const headers: Record<string, string> = {
    "Cache-Control": IMMUTABLE_CACHE,
    ETag: etag,
  };
  if (contentType) headers["Content-Type"] = contentType;
  if (matchesEtag(request.headers.get("If-None-Match"), etag)) {
    return new Response(null, { status: 304, headers });
  }
  return new Response(file, { headers });
}

export async function serveUpload(request: Request, name: string): Promise<Response> {
  if (!SAFE_FILE_NAME.test(name)) return new Response("Not found", { status: 404 });
  const sourcePath = uploadFile(name);
  const sourceFile = Bun.file(sourcePath);
  if (!(await sourceFile.exists())) return new Response("Not found", { status: 404 });

  const width = parseThumbWidth(request);
  if (width && RESIZABLE_EXTENSIONS.has(path.extname(name).toLowerCase())) {
    const thumbPath = await cachedThumbPath(sourcePath, name, width);
    if (thumbPath) return fileResponse(request, Bun.file(thumbPath), "image/webp");
  }
  return fileResponse(request, sourceFile);
}

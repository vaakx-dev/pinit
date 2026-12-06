import { mkdir } from "node:fs/promises";
import path from "node:path";
import { UPLOAD_ID_PREFIX, type Pin } from "../shared/types.ts";
import { HttpError } from "./http-error.ts";
import { addPins } from "./library.ts";
import { UPLOADS_DIR, UPLOADS_URL, uploadFile } from "./paths.ts";

const PLACEHOLDER_COLOR = "#2a2a2e";
const SAFE_FILE_NAME = /^[\w-]+\.\w+$/;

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

export async function serveUpload(name: string) {
  const file = Bun.file(uploadFile(name));
  if (!SAFE_FILE_NAME.test(name) || !(await file.exists())) return new Response("Not found", { status: 404 });
  return new Response(file, { headers: { "Cache-Control": "max-age=31536000, immutable" } });
}

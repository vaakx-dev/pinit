import { brotliCompressSync, constants } from "node:zlib";

const MIN_COMPRESS_BYTES = 1024;
const BROTLI_QUALITY = 4;

const COMPRESSIBLE_TYPES = new Set([
  "application/json",
  "application/javascript",
  "application/ecmascript",
  "application/manifest+json",
  "image/svg+xml",
]);

function isCompressible(contentType: string): boolean {
  const mime = (contentType.split(";")[0] ?? "").trim().toLowerCase();
  return mime.startsWith("text/") || COMPRESSIBLE_TYPES.has(mime) || mime.endsWith("+json") || mime.endsWith("+xml");
}

function acceptsEncoding(header: string, encoding: string): boolean {
  for (const part of header.toLowerCase().split(",")) {
    const [name, ...params] = part.trim().split(";");
    if (name?.trim() !== encoding) continue;
    const qParam = params.find((param) => param.trim().startsWith("q="));
    const quality = qParam ? Number(qParam.split("=")[1]) : 1;
    return Number.isFinite(quality) && quality > 0;
  }
  return false;
}

function preferredEncoding(header: string | null): "br" | "gzip" | null {
  if (!header) return null;
  if (acceptsEncoding(header, "br")) return "br";
  if (acceptsEncoding(header, "gzip")) return "gzip";
  return null;
}

function appendVary(headers: Headers, value: string) {
  const existing = headers.get("Vary");
  if (!existing) {
    headers.set("Vary", value);
    return;
  }
  const parts = existing.split(",").map((item) => item.trim().toLowerCase());
  if (!parts.includes(value.toLowerCase())) headers.set("Vary", `${existing}, ${value}`);
}

function encode(bytes: Uint8Array<ArrayBuffer>, encoding: "br" | "gzip"): Uint8Array<ArrayBuffer> {
  if (encoding === "br") {
    return new Uint8Array(brotliCompressSync(bytes, { params: { [constants.BROTLI_PARAM_QUALITY]: BROTLI_QUALITY } }));
  }
  return Bun.gzipSync(bytes);
}

async function compressResponse(request: Request, response: Response): Promise<Response> {
  if (response.status === 204 || response.status === 304 || response.headers.has("Content-Encoding")) {
    return response;
  }
  if (!isCompressible(response.headers.get("Content-Type") ?? "")) {
    return response;
  }
  const bytes = new Uint8Array(await response.arrayBuffer());
  const headers = new Headers(response.headers);
  if (bytes.byteLength < MIN_COMPRESS_BYTES) {
    return new Response(bytes, { status: response.status, statusText: response.statusText, headers });
  }
  appendVary(headers, "Accept-Encoding");
  const encoding = preferredEncoding(request.headers.get("Accept-Encoding"));
  if (!encoding) {
    return new Response(bytes, { status: response.status, statusText: response.statusText, headers });
  }
  const compressed = encode(bytes, encoding);
  headers.set("Content-Encoding", encoding);
  headers.set("Content-Length", String(compressed.byteLength));
  return new Response(compressed, { status: response.status, statusText: response.statusText, headers });
}

export { compressResponse };

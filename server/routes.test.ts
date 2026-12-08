import { afterAll, beforeAll, describe, expect, test } from "bun:test";
import { mkdtempSync, rmSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { brotliDecompressSync, inflateSync } from "node:zlib";
import type { Server } from "bun";
import type { Library, Page, Pin, SyncStatus } from "../shared/types.ts";

let tempDir = "";
let server: Server<undefined>;
let baseUrl = "";
let libraryModule: typeof import("./library.ts");
let dbModule: typeof import("./db.ts");
let importUrlModule: typeof import("./import-url.ts");

function samplePin(index: number): Pin {
  return {
    id: `pin-${index}`,
    title: `Reference study ${index} with enough text to keep the JSON payload realistic`,
    image: `https://example.com/images/${index}-medium.jpg`,
    smallImage: `https://example.com/images/${index}-small.jpg`,
    largeImage: `https://example.com/images/${index}-large.jpg`,
    originalImage: `https://example.com/images/${index}-original.jpg`,
    width: 800,
    height: 1200,
    link: `https://example.com/pins/${index}`,
    color: "#334455",
  };
}

beforeAll(async () => {
  tempDir = mkdtempSync(path.join(os.tmpdir(), "pinit-server-test-"));
  process.env.PINIT_DATA_DIR = tempDir;

  dbModule = await import("./db.ts");
  libraryModule = await import("./library.ts");
  importUrlModule = await import("./import-url.ts");
  const { routes, forbidden } = await import("./routes.ts");
  const { serveStatic } = await import("./main.ts");
  const { isAllowed } = await import("./tailscale.ts");

  server = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    routes,
    fetch(request, srv) {
      if (!isAllowed(srv.requestIP(request)?.address)) return forbidden();
      return serveStatic(request);
    },
  });
  baseUrl = server.url.origin;
  process.once("exit", () => {
    dbModule?.db.close();
    if (tempDir) rmSync(tempDir, { recursive: true, force: true });
  });
});

afterAll(() => {
  server?.stop(true);
});

describe("server API & static serving", () => {
  test("GET /api/sync returns sync status with ETag and 304 Not Modified", async () => {
    const response = await fetch(`${baseUrl}/api/sync`);
    expect(response.status).toBe(200);
    expect(response.headers.get("Cache-Control")).toBe("no-cache");
    const etag = response.headers.get("ETag");
    expect(etag).toBeTruthy();
    const body = (await response.json()) as SyncStatus;
    expect(body).toEqual({ running: false, syncedAt: null, error: null });

    const notModified = await fetch(`${baseUrl}/api/sync`, {
      headers: { "If-None-Match": etag! },
    });
    expect(notModified.status).toBe(304);
    expect(notModified.headers.get("ETag")).toBe(etag);
    expect(await notModified.text()).toBe("");
  });

  test("GET /api/library omits sync, returns ETag and 304, and invalidates on mutations and bumpLibraryVersion", async () => {
    const first = await fetch(`${baseUrl}/api/library`);
    expect(first.status).toBe(200);
    expect(first.headers.get("Cache-Control")).toBe("no-cache");
    const etag1 = first.headers.get("ETag");
    expect(etag1).toBe(`"v${libraryModule.getLibraryVersion()}"`);

    const library = (await first.json()) as Library & { sync?: unknown };
    expect(library.sync).toBeUndefined();
    expect(Array.isArray(library.folders)).toBe(true);

    const notModified = await fetch(`${baseUrl}/api/library`, {
      headers: { "If-None-Match": etag1! },
    });
    expect(notModified.status).toBe(304);
    expect(notModified.headers.get("ETag")).toBe(etag1);
    expect(await notModified.text()).toBe("");

    const created = await fetch(`${baseUrl}/api/folders`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ name: "Architecture", parentId: null }),
    });
    expect(created.status).toBe(200);

    const afterMutation = await fetch(`${baseUrl}/api/library`, {
      headers: { "If-None-Match": etag1! },
    });
    expect(afterMutation.status).toBe(200);
    const etag2 = afterMutation.headers.get("ETag");
    expect(etag2).not.toBe(etag1);

    libraryModule.bumpLibraryVersion();
    const afterBump = await fetch(`${baseUrl}/api/library`, {
      headers: { "If-None-Match": etag2! },
    });
    expect(afterBump.status).toBe(200);
    expect(afterBump.headers.get("ETag")).not.toBe(etag2);
  });

  test("compresses responses >= 512 bytes with br, gzip, or deflate and Vary: Accept-Encoding", async () => {
    const folder = libraryModule.createFolder("Large Set", null);
    libraryModule.addPins(Array.from({ length: 10 }, (_, index) => samplePin(index)), folder.id);

    const brResponse = await fetch(`${baseUrl}/api/library`, {
      headers: { "Accept-Encoding": "gzip, br" },
      decompress: false,
    });
    expect(brResponse.status).toBe(200);
    expect(brResponse.headers.get("Content-Encoding")).toBe("br");
    expect(brResponse.headers.get("Vary")).toContain("Accept-Encoding");
    const brBytes = new Uint8Array(await brResponse.arrayBuffer());
    const brDecoded = JSON.parse(brotliDecompressSync(brBytes).toString("utf8")) as Library;
    expect(Object.keys(brDecoded.pins)).toHaveLength(10);

    const gzipResponse = await fetch(`${baseUrl}/api/library`, {
      headers: { "Accept-Encoding": "gzip" },
      decompress: false,
    });
    expect(gzipResponse.status).toBe(200);
    expect(gzipResponse.headers.get("Content-Encoding")).toBe("gzip");
    expect(gzipResponse.headers.get("Vary")).toContain("Accept-Encoding");
    const gzipBytes = new Uint8Array(await gzipResponse.arrayBuffer());
    const gzipDecoded = JSON.parse(new TextDecoder().decode(Bun.gunzipSync(gzipBytes))) as Library;
    expect(Object.keys(gzipDecoded.pins)).toHaveLength(10);

    const deflateResponse = await fetch(`${baseUrl}/api/library`, {
      headers: { "Accept-Encoding": "deflate" },
      decompress: false,
    });
    expect(deflateResponse.status).toBe(200);
    expect(deflateResponse.headers.get("Content-Encoding")).toBe("deflate");
    expect(deflateResponse.headers.get("Vary")).toContain("Accept-Encoding");
    const deflateBytes = new Uint8Array(await deflateResponse.arrayBuffer());
    const deflateDecoded = JSON.parse(inflateSync(deflateBytes).toString("utf8")) as Library;
    expect(Object.keys(deflateDecoded.pins)).toHaveLength(10);

    const smallResponse = await fetch(`${baseUrl}/api/sync`, {
      headers: { "Accept-Encoding": "br, gzip, deflate" },
      decompress: false,
    });
    expect(smallResponse.status).toBe(200);
    expect(smallResponse.headers.get("Content-Encoding")).toBeNull();
  });

  test("serves local uploads with immutable Cache-Control, ETag/304, and disk-cached ?w= WebP thumbnails", async () => {
    const uploadsModule = await import("./uploads.ts");
    const folder = libraryModule.createFolder("Upload Test", null);
    const magick = Bun.which("magick");
    let sampleBytes: Uint8Array;
    let contentType = "image/png";
    let sourceUrl = "https://example.com/sample.png";
    if (magick) {
      const samplePath = path.join(tempDir, "sample-800x600.jpg");
      Bun.spawnSync([magick, "-size", "800x600", "plasma:fractal", "-quality", "92", samplePath]);
      sampleBytes = new Uint8Array(await Bun.file(samplePath).arrayBuffer());
      contentType = "image/jpeg";
      sourceUrl = "https://example.com/sample.jpg";
    } else {
      sampleBytes = new Uint8Array(await Bun.file(path.join(import.meta.dir, "..", "web", "apple-touch-icon.png")).arrayBuffer());
    }
    const pin = await uploadsModule.storeImportedImage({
      bytes: sampleBytes,
      contentType,
      title: "Sample",
      link: null,
      sourceUrl,
      folderId: folder.id,
    });

    const full = await fetch(`${baseUrl}${pin.originalImage}`);
    expect(full.status).toBe(200);
    expect(full.headers.get("Cache-Control")).toBe("public, max-age=31536000, immutable");
    const fullEtag = full.headers.get("ETag");
    expect(fullEtag).toBeTruthy();
    const fullBytes = new Uint8Array(await full.arrayBuffer());

    const full304 = await fetch(`${baseUrl}${pin.originalImage}`, {
      headers: { "If-None-Match": fullEtag! },
    });
    expect(full304.status).toBe(304);
    expect(await full304.text()).toBe("");

    const thumb = await fetch(`${baseUrl}${pin.originalImage}?w=360`);
    expect(thumb.status).toBe(200);
    expect(thumb.headers.get("Cache-Control")).toBe("public, max-age=31536000, immutable");
    const thumbEtag = thumb.headers.get("ETag");
    expect(thumbEtag).toBeTruthy();
    const thumbBytes = new Uint8Array(await thumb.arrayBuffer());
    if (magick) {
      expect(thumb.headers.get("Content-Type")).toBe("image/webp");
      expect(thumbBytes.byteLength).toBeLessThan(fullBytes.byteLength);
    }

    const thumb304 = await fetch(`${baseUrl}${pin.originalImage}?w=360`, {
      headers: { "If-None-Match": thumbEtag! },
    });
    expect(thumb304.status).toBe(304);
  });

  test("serves PWA assets with Cache-Control: no-cache", async () => {
    for (const asset of ["/icon.svg", "/apple-touch-icon.png"]) {
      const response = await fetch(`${baseUrl}${asset}`);
      expect(response.status).toBe(200);
      expect(response.headers.get("Cache-Control")).toBe("no-cache");
    }
  });

  test("rejects SSRF targets and non-http protocols in assertSafeUrl and POST /api/import-url", async () => {
    const blocked = [
      "http://localhost/test.png",
      "http://127.0.0.1/test.png",
      "http://10.0.0.1/test.png",
      "http://192.168.1.5/test.png",
      "http://172.16.0.1/test.png",
      "http://172.31.255.255/test.png",
      "http://169.254.169.254/latest/meta-data/",
      "http://[::1]/test.png",
      "http://[fc00::1]/test.png",
      "http://[fd12::1]/test.png",
      "http://[fe80::1]/test.png",
      "http://[::ffff:127.0.0.1]/test.png",
      "http://printer.local/test.png",
      "http://metadata.internal/test.png",
      "file:///etc/passwd",
    ];
    for (const candidate of blocked) {
      expect(() => importUrlModule.assertSafeUrl(candidate)).toThrow();
    }
    expect(importUrlModule.assertSafeUrl("https://www.pinterest.com/pin/123456/").hostname).toBe("www.pinterest.com");

    const missingUrl = await fetch(`${baseUrl}/api/import-url`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({}),
    });
    expect(missingUrl.status).toBe(400);

    const ssrfResponse = await fetch(`${baseUrl}/api/import-url`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ url: "http://127.0.0.1:4321/api/library" }),
    });
    expect(ssrfResponse.status).toBe(400);
  });

  test("classifies Pinterest pin, public board, reserved, and generic URLs", () => {
    expect(importUrlModule.classifyUrl(new URL("https://www.pinterest.com/pin/123456789/"))).toEqual({
      kind: "pin",
      pinId: "123456789",
    });
    expect(importUrlModule.classifyUrl(new URL("https://uk.pinterest.co.uk/pin/98765/"))).toEqual({
      kind: "pin",
      pinId: "98765",
    });
    expect(importUrlModule.classifyUrl(new URL("https://www.pinterest.com/alice/brutalist-concrete/"))).toEqual({
      kind: "board",
      username: "alice",
      slug: "brutalist-concrete",
    });
    expect(importUrlModule.classifyUrl(new URL("https://www.pinterest.com/search/pins/?q=chairs"))).toEqual({
      kind: "other",
    });
    expect(importUrlModule.classifyUrl(new URL("https://www.pinterest.com/ideas/architecture/91823/"))).toEqual({
      kind: "other",
    });
    expect(importUrlModule.classifyUrl(new URL("https://www.pinterest.com/today/best/something/"))).toEqual({
      kind: "other",
    });
    expect(importUrlModule.classifyUrl(new URL("https://example.com/gallery/photo.jpg"))).toEqual({
      kind: "other",
    });
  });

  test("GET /api/explore and GET /api/feed/ideas serve account-free feeds", async () => {
    const originalFetch = globalThis.fetch;
    const rawPin = (id: string) => ({
      id,
      type: "pin",
      title: `Pin ${id}`,
      images: {
        "236x": { url: `https://example.com/${id}-s.jpg`, width: 236, height: 300 },
        "474x": { url: `https://example.com/${id}.jpg`, width: 474, height: 600 },
      },
    });
    globalThis.fetch = Object.assign(
      async (input: string | URL | Request, init?: RequestInit) => {
        const url = String(input);
        if (url.startsWith(baseUrl)) return originalFetch(input, init);
        if (url.includes("CategoryFeedResource")) {
          return new Response(
            JSON.stringify({ resource_response: { data: [rawPin("explore-1")], bookmark: "bm-explore" } }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          );
        }
        if (url.includes("RelatedPinFeedResource")) {
          return new Response(
            JSON.stringify({ resource_response: { data: [rawPin("idea-1")], bookmark: "bm-idea" } }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          );
        }
        return new Response("Not found", { status: 404 });
      },
      { preconnect: originalFetch.preconnect },
    );

    try {
      const exploreRes = await originalFetch(`${baseUrl}/api/explore?category=architecture`);
      expect(exploreRes.status).toBe(200);
      const explorePage = (await exploreRes.json()) as Page;
      expect(explorePage.pins.map((p) => p.id)).toEqual(["explore-1"]);
      expect(explorePage.bookmark).toBe("bm-explore");

      const ideasRes = await originalFetch(`${baseUrl}/api/feed/ideas`);
      expect(ideasRes.status).toBe(200);
      const ideasPage = (await ideasRes.json()) as Page;
      expect(ideasPage.pins.some((p) => p.id === "idea-1")).toBe(true);
    } finally {
      globalThis.fetch = originalFetch;
    }
  });

  test("exports versioned backup, imports with BOM and legacy format, rejects unknown/newer formats, and preserves local overrides", async () => {
    const channelFile = path.join(tempDir, "update-channel.json");
    await Bun.write(channelFile, JSON.stringify({ channel: "nightly" }));

    const exportedRes = await fetch(`${baseUrl}/api/backup/export`);
    expect(exportedRes.status).toBe(200);
    expect(exportedRes.headers.get("Content-Disposition")).toContain("pinit-backup-");
    const envelope = (await exportedRes.json()) as { app: string; format: number; exportedAt: string; data: Library };
    expect(envelope.app).toBe("pinit");
    expect(envelope.format).toBe(1);
    expect(typeof envelope.exportedAt).toBe("string");

    const bomPayload = `\uFEFF${JSON.stringify({
      app: "pinit",
      format: 1,
      exportedAt: new Date().toISOString(),
      data: {
        folders: [{ id: "imp-folder-1", name: "Restored", parentId: null }],
        pins: {
          "imp-pin-1": { ...samplePin(99), id: "imp-pin-1", folderIds: ["imp-folder-1"], savedAt: Date.now() },
        },
        folderPins: { "imp-folder-1": ["imp-pin-1"] },
      },
    })}`;
    const importBom = await fetch(`${baseUrl}/api/backup/import`, { method: "POST", body: bomPayload });
    expect(importBom.status).toBe(200);
    expect(await importBom.json()).toEqual({ ok: true, folders: 1, pins: 1 });

    const legacyPayload = JSON.stringify({
      folders: [{ id: "legacy-folder-1", name: "Legacy", parentId: null }],
      pins: { "legacy-pin-1": { ...samplePin(100), id: "legacy-pin-1" } },
      folderPins: { "legacy-folder-1": ["legacy-pin-1"] },
    });
    const importLegacy = await fetch(`${baseUrl}/api/backup/import`, { method: "POST", body: legacyPayload });
    expect(importLegacy.status).toBe(200);

    const newerFormat = await fetch(`${baseUrl}/api/backup/import`, {
      method: "POST",
      body: JSON.stringify({ app: "pinit", format: 2, data: { folders: [], pins: {} } }),
    });
    expect(newerFormat.status).toBe(400);
    expect(((await newerFormat.json()) as { error: string }).error.toLowerCase()).toContain("upgrade");

    const wrongApp = await fetch(`${baseUrl}/api/backup/import`, {
      method: "POST",
      body: JSON.stringify({ app: "other-app", format: 1, data: { folders: [], pins: {} } }),
    });
    expect(wrongApp.status).toBe(400);

    expect(await Bun.file(channelFile).json()).toEqual({ channel: "nightly" });
  });

  test("GET /api/diagnostics returns redacted runtime info and rotating logger rotates at size limit", async () => {
    const diagModule = await import("./diagnostics.ts");
    const logPath = path.join(tempDir, "logs", "rotate-test.log");
    const logger = diagModule.createRotatingLogger({ logFile: logPath, maxBytes: 120, ringCapacity: 5 });

    await logger.error(
      `Failed at ${os.homedir()}\\secret.txt with Bearer superSecretToken123 ghp_abcdefghijklmnop123456 Cookie: _pinterest_sess=xyz999`,
    );
    await logger.info("Second line to trigger log rotation past 120 bytes threshold");
    await logger.flush();

    const lines = logger.recent();
    expect(lines[0]).not.toContain("superSecretToken123");
    expect(lines[0]).not.toContain("ghp_abcdefghijklmnop123456");
    expect(lines[0]).not.toContain("xyz999");
    expect(lines[0]).toContain("<HOME>");
    expect(await Bun.file(`${logPath}.1`).exists()).toBe(true);

    const res = await fetch(`${baseUrl}/api/diagnostics`);
    expect(res.status).toBe(200);
    expect(res.headers.get("Cache-Control")).toBe("no-store");
    const report = (await res.json()) as {
      app: string;
      version: string;
      commit: string;
      platform: string;
      bunVersion: string;
      uptimeSec: number;
      recentLogs: string[];
    };
    expect(report.app).toBe("pinit");
    expect(report.bunVersion).toBe(Bun.version);
    expect(Array.isArray(report.recentLogs)).toBe(true);
  });
});

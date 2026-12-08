import type { BunRequest, Server } from "bun";
import type { Me, PhoneConnection, Pin, Placement } from "../shared/types.ts";
import { backupStatus, startBackup } from "./backup.ts";
import { compressResponse } from "./compress.ts";
import { defaultLogger, getDiagnostics } from "./diagnostics.ts";
import { matchesEtag } from "./etag.ts";
import { folderIdeas, libraryIdeas } from "./folder-ideas.ts";
import { HttpError } from "./http-error.ts";
import { importFromUrl } from "./import-url.ts";
import * as library from "./library.ts";
import { exportLibraryBackup, importLibraryBackup } from "./library-backup.ts";
import { cachedPage } from "./page-cache.ts";
import * as pinterest from "./pinterest/client.ts";
import { syncPinterest } from "./sync.ts";
import { syncStatus } from "./sync-status.ts";
import { isAllowed, localNetworkAddress, tailscaleAddress, tailscaleMagicDns } from "./tailscale.ts";
import { defaultUpdater } from "./updater.ts";
import { serveUpload, uploadImage } from "./uploads.ts";

export const PORT = 4321;

let cachedUsername: string | null = null;

type Handler<Path extends string> = (request: BunRequest<Path>) => unknown;

export const forbidden = () =>
  new Response("Pinit only accepts this PC, local network, and Tailscale devices.", { status: 403 });

function api<Path extends string>(handler: Handler<Path>) {
  return async (request: BunRequest<Path>, server: Server<undefined>) => {
    if (!isAllowed(server.requestIP(request)?.address)) return forbidden();
    try {
      const result = await handler(request);
      const response = result instanceof Response ? result : Response.json(result ?? null);
      return compressResponse(request, response);
    } catch (error) {
      const status = error instanceof HttpError ? error.status : 500;
      const message = error instanceof Error ? error.message : String(error);
      if (status >= 500) {
        void defaultLogger.error(`${request.method} ${new URL(request.url).pathname} failed (${status}): ${message}`);
      }
      return Response.json({ error: message }, { status });
    }
  };
}

function libraryResponse(request: Request): Response {
  const etag = `"v${library.getLibraryVersion()}"`;
  const headers = { ETag: etag, "Cache-Control": "no-cache" };
  if (matchesEtag(request.headers.get("If-None-Match"), etag)) {
    return new Response(null, { status: 304, headers: { ...headers, Vary: "Accept-Encoding" } });
  }
  return Response.json(library.getLibrary(), { headers });
}

function syncResponse(request: Request): Response {
  const errorHash = syncStatus.error ? Bun.hash(syncStatus.error).toString(36) : "0";
  const etag = `"sync-${syncStatus.running ? 1 : 0}-${syncStatus.syncedAt ?? 0}-${errorHash}"`;
  const headers = { ETag: etag, "Cache-Control": "no-cache" };
  if (matchesEtag(request.headers.get("If-None-Match"), etag)) {
    return new Response(null, { status: 304, headers: { ...headers, Vary: "Accept-Encoding" } });
  }
  return Response.json(syncStatus, { headers });
}

function updateStatusResponse(request: Request) {
  const params = new URL(request.url).searchParams;
  const rawCode = params.get("currentVersionCode");
  const parsedCode = rawCode !== null && rawCode !== "" ? Number(rawCode) : null;
  return defaultUpdater.getStatus({
    channel: params.get("channel"),
    currentVersion: params.get("currentVersion"),
    currentVersionCode: parsedCode !== null && Number.isFinite(parsedCode) ? parsedCode : null,
    force: params.get("force") === "1" || params.get("force") === "true",
  });
}

function cached<T>(request: Request, load: (bookmark: string | null) => Promise<T>) {
  const url = new URL(request.url);
  return cachedPage(url.pathname + url.search, () => load(url.searchParams.get("bookmark")));
}

export async function me(): Promise<Me> {
  if (!(await pinterest.refreshSession())) {
    cachedUsername = null;
    return { loggedIn: false };
  }
  try {
    cachedUsername ??= await pinterest.username();
    return { loggedIn: true, username: cachedUsername };
  } catch (error) {
    if (error instanceof HttpError && error.status === 401) return { loggedIn: false };
    throw error;
  }
}

async function phoneConnection(): Promise<PhoneConnection> {
  const address = tailscaleAddress() ?? localNetworkAddress();
  const magicDns = await tailscaleMagicDns();
  const httpsUrl = magicDns ? `https://${magicDns}` : undefined;
  if (!address) {
    return magicDns ? { url: null, qr: null, magicDns, httpsUrl } : { url: null, qr: null };
  }
  const url = `http://${address}:${PORT}`;
  const { renderSVG } = await import("uqr");
  const qr = renderSVG(url);
  return magicDns ? { url, qr, magicDns, httpsUrl } : { url, qr };
}

async function saveToPinterest({ pin, place }: { pin: Pin; place: Placement }) {
  const saved = await pinterest.saveToBoard(pin.id, place.boardId, place.sectionId);
  library.recordPlacement(saved, place);
  return saved;
}

export const routes = {
  "/api/me": { GET: api(() => me()) },
  "/api/connect": { GET: api(() => phoneConnection()) },
  "/api/feed": { GET: api((request) => cached(request, pinterest.homeFeed)) },
  "/api/explore": {
    GET: api((request) => {
      const category = new URL(request.url).searchParams.get("category") ?? undefined;
      return cached(request, (bookmark) => pinterest.exploreFeed(category, bookmark ?? undefined));
    }),
  },
  "/api/feed/ideas": {
    GET: api((request) => cached(request, (bookmark) => libraryIdeas(bookmark ?? undefined))),
  },
  "/api/import-url": {
    POST: api(async (request) => {
      const body: { url?: string; folderId?: string; maxPins?: number } = await request.json();
      if (!body.url || typeof body.url !== "string") throw new HttpError(400, "URL is required");
      return importFromUrl({ url: body.url, folderId: body.folderId, maxPins: body.maxPins });
    }),
  },
  "/api/search": {
    GET: api((request) =>
      cached(request, (bookmark) => pinterest.search(new URL(request.url).searchParams.get("q") ?? "", bookmark)),
    ),
  },
  "/api/pins/:id/related": {
    GET: api<"/api/pins/:id/related">((request) =>
      cached(request, (bookmark) => pinterest.relatedPins(request.params.id, bookmark)),
    ),
  },
  "/api/pins/:id": { GET: api<"/api/pins/:id">((request) => pinterest.pin(request.params.id)) },
  "/api/boards/:id/ideas": {
    GET: api<"/api/boards/:id/ideas">((request) => cached(request, (bookmark) => pinterest.boardIdeas(request.params.id, bookmark))),
  },
  "/api/sections/:id/ideas": {
    GET: api<"/api/sections/:id/ideas">((request) =>
      cached(request, (bookmark) => pinterest.sectionIdeas(request.params.id, bookmark)),
    ),
  },
  "/api/folders/:id/ideas": {
    GET: api<"/api/folders/:id/ideas">((request) => cached(request, (bookmark) => folderIdeas(request.params.id, bookmark))),
  },
  "/api/library": { GET: api((request) => libraryResponse(request)) },
  "/api/sync": {
    GET: api((request) => syncResponse(request)),
    POST: api(() => void syncPinterest()),
  },
  "/api/pinterest-saves": { POST: api(async (request) => saveToPinterest(await request.json())) },
  "/api/folders": {
    POST: api(async (request) => {
      const { name, parentId }: { name: string; parentId: string | null } = await request.json();
      return library.createFolder(name, parentId ?? null);
    }),
  },
  "/api/folders/:id": {
    PATCH: api<"/api/folders/:id">(async (request) => {
      const changes: { name?: string; parentId?: string | null } = await request.json();
      if (changes.name !== undefined) library.renameFolder(request.params.id, changes.name);
      if (changes.parentId !== undefined) library.moveFolder(request.params.id, changes.parentId);
    }),
    DELETE: api<"/api/folders/:id">((request) => library.deleteFolder(request.params.id)),
  },
  "/api/folders/:id/pins": {
    POST: api<"/api/folders/:id/pins">(async (request) => {
      const { pins }: { pins: Pin[] } = await request.json();
      library.addPins(pins, request.params.id);
    }),
    DELETE: api<"/api/folders/:id/pins">(async (request) => {
      const { pinIds }: { pinIds: string[] } = await request.json();
      library.removePins(pinIds, request.params.id);
    }),
  },
  "/api/folders/:id/uploads": {
    POST: api<"/api/folders/:id/uploads">(async (request) => uploadImage(await request.formData(), request.params.id)),
  },
  "/uploads/:file": {
    GET: (request: BunRequest<"/uploads/:file">, server: Server<undefined>) =>
      isAllowed(server.requestIP(request)?.address) ? serveUpload(request, request.params.file) : forbidden(),
  },
  "/api/folders/:id/move-pins": {
    POST: api<"/api/folders/:id/move-pins">(async (request) => {
      const { pinIds, toFolderId }: { pinIds: string[]; toFolderId: string } = await request.json();
      library.movePins(pinIds, request.params.id, toFolderId);
    }),
  },
  "/api/folders/:id/backup": {
    POST: api<"/api/folders/:id/backup">(async (request) => {
      const { fullQuality }: { fullQuality: boolean } = await request.json();
      startBackup(request.params.id, fullQuality);
    }),
  },
  "/api/backup": { GET: api(() => backupStatus) },
  "/api/backup/export": {
    GET: api(() => {
      const stamp = new Date().toISOString().slice(0, 10);
      return Response.json(exportLibraryBackup(), {
        headers: {
          "Cache-Control": "no-store",
          "Content-Disposition": `attachment; filename="pinit-backup-${stamp}.json"`,
        },
      });
    }),
  },
  "/api/backup/import": {
    POST: api(async (request) => importLibraryBackup(await request.text())),
  },
  "/api/diagnostics": {
    GET: api(async () => Response.json(await getDiagnostics(), { headers: { "Cache-Control": "no-store" } })),
  },
  "/api/update/status": { GET: api((request) => updateStatusResponse(request)) },
  "/api/update/channel": {
    POST: api(async (request) => {
      const body = (await request.json()) as { channel?: unknown };
      return { channel: await defaultUpdater.setChannel(body.channel) };
    }),
  },
  "/api/update/apply": {
    POST: api(async (request) => {
      const body = (await request.json().catch(() => ({}))) as { channel?: unknown };
      return defaultUpdater.apply(body.channel);
    }),
  },
  "/api/update/apk": {
    GET: api((request) => defaultUpdater.streamApk(new URL(request.url).searchParams.get("channel"))),
  },
  "/api/boards/:id/add-to-folders": {
    POST: api<"/api/boards/:id/add-to-folders">((request) => library.addBoardToFolders(request.params.id, null)),
  },
};

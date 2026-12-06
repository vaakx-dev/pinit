import type { BunRequest, Server } from "bun";
import type { Me, PhoneConnection, Pin, Placement } from "../shared/types.ts";
import { backupStatus, startBackup } from "./backup.ts";
import { folderIdeas } from "./folder-ideas.ts";
import { HttpError } from "./http-error.ts";
import * as library from "./library.ts";
import { cachedPage } from "./page-cache.ts";
import * as pinterest from "./pinterest/client.ts";
import { syncPinterest } from "./sync.ts";
import { isAllowed, localNetworkAddress, tailscaleAddress } from "./tailscale.ts";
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
      return Response.json((await handler(request)) ?? null);
    } catch (error) {
      const status = error instanceof HttpError ? error.status : 500;
      return Response.json({ error: error instanceof Error ? error.message : String(error) }, { status });
    }
  };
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
  if (!address) return { url: null, qr: null };
  const url = `http://${address}:${PORT}`;
  const { renderSVG } = await import("uqr");
  return { url, qr: renderSVG(url) };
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
  "/api/library": { GET: api(() => library.getLibrary()) },
  "/api/sync": { POST: api(() => void syncPinterest()) },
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
      isAllowed(server.requestIP(request)?.address) ? serveUpload(request.params.file) : forbidden(),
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
  "/api/boards/:id/add-to-folders": {
    POST: api<"/api/boards/:id/add-to-folders">((request) => library.addBoardToFolders(request.params.id, null)),
  },
};

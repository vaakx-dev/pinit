import type { Folder, Library, Pin, Placement } from "../shared/types.ts";
import { api } from "./api.ts";
import { state } from "./state.ts";

const SYNC_POLL_MS = 2000;

const listeners = new Set<(dataChanged: boolean) => void>();
let lastData = "";
let version = 0;

export const libraryVersion = () => version;

export const onLibraryChange = (listener: (dataChanged: boolean) => void) => listeners.add(listener);

function notify(dataChanged: boolean) {
  for (const listener of listeners) listener(dataChanged);
}

export async function reloadLibrary({ redraw = true } = {}) {
  state.library = await api<Library>("/api/library");
  const data = JSON.stringify({ ...state.library, sync: null });
  const changed = data !== lastData;
  if (changed) version++;
  lastData = data;
  notify(redraw && changed);
}

export async function watchSync() {
  while (state.library.sync.running) {
    await new Promise((resolve) => setTimeout(resolve, SYNC_POLL_MS));
    await reloadLibrary();
  }
}

export async function startSync() {
  await api("/api/sync", { method: "POST" });
  state.library.sync.running = true;
  notify(false);
  await watchSync();
}

export const createFolder = (name: string, parentId: string | null) =>
  api<Folder>("/api/folders", { method: "POST", body: { name, parentId } });

export const renameFolder = (id: string, name: string) => api(`/api/folders/${id}`, { method: "PATCH", body: { name } });

export const moveFolder = (id: string, parentId: string | null) =>
  api(`/api/folders/${id}`, { method: "PATCH", body: { parentId } });

export const deleteFolder = (id: string) => api(`/api/folders/${id}`, { method: "DELETE" });

export const addPins = (pins: Pin[], folderId: string) =>
  api(`/api/folders/${folderId}/pins`, { method: "POST", body: { pins } });

export const removePins = (pinIds: string[], folderId: string) =>
  api(`/api/folders/${folderId}/pins`, { method: "DELETE", body: { pinIds } });

export const movePins = (pinIds: string[], fromFolderId: string, toFolderId: string) =>
  api(`/api/folders/${fromFolderId}/move-pins`, { method: "POST", body: { pinIds, toFolderId } });

export const saveToPinterest = (pin: Pin, place: Placement) =>
  api<Pin>("/api/pinterest-saves", { method: "POST", body: { pin, place } });

export const addBoardToFolders = (boardId: string) =>
  api<Folder>(`/api/boards/${boardId}/add-to-folders`, { method: "POST" });

import type { Folder, Library, LibraryPin, Pin, Placement, SyncStatus } from "../shared/types.ts";
import { api } from "./api.ts";
import { setSync, state } from "./state.ts";

const SYNC_POLL_MS = 2000;
const FOLDER_ORDER_KEY = "folderOrder";

const listeners = new Set<(dataChanged: boolean) => void>();
let lastData = "";
let version = 0;
let watchingSync = false;

function libraryVersion() {
  return version;
}

function onLibraryChange(listener: (dataChanged: boolean) => void) {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

function notify(dataChanged: boolean) {
  for (const listener of listeners) listener(dataChanged);
}

function commitLibrary(redraw = true) {
  const data = JSON.stringify(state.library);
  const changed = data !== lastData;
  if (changed) version++;
  lastData = data;
  notify(redraw && changed);
}

async function withOptimistic<T>(apply: () => void, request: () => Promise<T>, finalize?: (result: T) => void): Promise<T> {
  const snapshot = structuredClone(state.library);
  apply();
  commitLibrary(true);
  try {
    const result = await request();
    if (finalize) {
      finalize(result);
      commitLibrary(true);
    }
    return result;
  } catch (error) {
    state.library = snapshot;
    commitLibrary(true);
    throw error;
  }
}

async function reloadLibrary({ redraw = true } = {}) {
  state.library = await api<Library>("/api/library");
  commitLibrary(redraw);
}

async function refreshSyncStatus() {
  const status = await api<SyncStatus>("/api/sync");
  setSync(status);
  return status;
}

async function watchSync() {
  if (watchingSync) return;
  watchingSync = true;
  try {
    const wasRunning = state.sync.running;
    while (state.sync.running) {
      await new Promise((resolve) => setTimeout(resolve, SYNC_POLL_MS));
      await refreshSyncStatus();
    }
    if (wasRunning) await reloadLibrary();
  } finally {
    watchingSync = false;
  }
}

async function startSync() {
  await api("/api/sync", { method: "POST" });
  setSync({ ...state.sync, running: true, error: null });
  await watchSync();
}

function ensureLibraryPin(pin: Pin): LibraryPin {
  const existing = state.library.pins[pin.id];
  if (existing) return existing;
  const created: LibraryPin = { ...pin, folderIds: [], places: [], savedAt: Date.now() };
  state.library.pins[pin.id] = created;
  return created;
}

function addPinsLocal(pins: Pin[], folderId: string) {
  const list = state.library.folderPins[folderId] ?? [];
  const next = [...list];
  for (const pin of pins) {
    const entry = ensureLibraryPin(pin);
    if (!entry.folderIds.includes(folderId)) entry.folderIds.push(folderId);
    if (!next.includes(pin.id)) next.unshift(pin.id);
  }
  state.library.folderPins[folderId] = next;
}

function pruneUnusedLocal(pinIds: Iterable<string>) {
  for (const id of pinIds) {
    const entry = state.library.pins[id];
    if (entry && !entry.folderIds.length && !entry.places.length) delete state.library.pins[id];
  }
}

function removePinsLocal(pinIds: string[], folderId: string) {
  const removeSet = new Set(pinIds);
  const current = state.library.folderPins[folderId];
  if (current) state.library.folderPins[folderId] = current.filter((id) => !removeSet.has(id));
  for (const id of pinIds) {
    const entry = state.library.pins[id];
    if (entry) entry.folderIds = entry.folderIds.filter((fid) => fid !== folderId);
  }
  pruneUnusedLocal(pinIds);
}

function collectSubtreeIds(rootId: string): Set<string> {
  const removed = new Set<string>([rootId]);
  let expanded = true;
  while (expanded) {
    expanded = false;
    for (const folder of state.library.folders) {
      if (folder.parentId && removed.has(folder.parentId) && !removed.has(folder.id)) {
        removed.add(folder.id);
        expanded = true;
      }
    }
  }
  return removed;
}

function deleteFolderLocal(id: string) {
  const removed = collectSubtreeIds(id);
  const touched: string[] = [];
  state.library.folders = state.library.folders.filter((folder) => !removed.has(folder.id));
  for (const folderId of removed) {
    touched.push(...(state.library.folderPins[folderId] ?? []));
    delete state.library.folderPins[folderId];
  }
  for (const pin of Object.values(state.library.pins)) {
    pin.folderIds = pin.folderIds.filter((fid) => !removed.has(fid));
  }
  pruneUnusedLocal(touched);
}

function addPlacementLocal(pin: Pin, place: Placement) {
  const entry = ensureLibraryPin(pin);
  const hasPlace = entry.places.some(
    (item) => item.boardId === place.boardId && item.sectionId === place.sectionId,
  );
  if (!hasPlace) entry.places.push(place);
  const bucket = place.sectionId ?? place.boardId;
  const list = state.library.boardPins[bucket] ?? [];
  if (!list.includes(pin.id)) state.library.boardPins[bucket] = [pin.id, ...list];
}

function createFolder(name: string, parentId: string | null) {
  const tempId = `temp-${Date.now()}-${Math.random().toString(36).slice(2)}`;
  return withOptimistic(
    () => {
      state.library.folders.push({ id: tempId, name, parentId });
      state.library.folderPins[tempId] = [];
    },
    () => api<Folder>("/api/folders", { method: "POST", body: { name, parentId } }),
    (created) => {
      state.library.folders = state.library.folders.map((folder) => (folder.id === tempId ? created : folder));
      delete state.library.folderPins[tempId];
      state.library.folderPins[created.id] ??= [];
    },
  );
}

function renameFolder(id: string, name: string) {
  return withOptimistic(
    () => {
      const folder = state.library.folders.find((item) => item.id === id);
      if (folder) folder.name = name;
    },
    () => api(`/api/folders/${id}`, { method: "PATCH", body: { name } }),
  );
}

function moveFolder(id: string, parentId: string | null) {
  return withOptimistic(
    () => {
      const folder = state.library.folders.find((item) => item.id === id);
      if (folder) folder.parentId = parentId;
    },
    () => api(`/api/folders/${id}`, { method: "PATCH", body: { parentId } }),
  );
}

function deleteFolder(id: string) {
  return withOptimistic(
    () => deleteFolderLocal(id),
    () => api(`/api/folders/${id}`, { method: "DELETE" }),
  );
}

function addPins(pins: Pin[], folderId: string) {
  return withOptimistic(
    () => addPinsLocal(pins, folderId),
    () => api(`/api/folders/${folderId}/pins`, { method: "POST", body: { pins } }),
  );
}

function removePins(pinIds: string[], folderId: string) {
  return withOptimistic(
    () => removePinsLocal(pinIds, folderId),
    () => api(`/api/folders/${folderId}/pins`, { method: "DELETE", body: { pinIds } }),
  );
}

function movePins(pinIds: string[], fromFolderId: string, toFolderId: string) {
  return withOptimistic(
    () => {
      const pins = pinIds
        .map((id) => state.library.pins[id])
        .filter((pin): pin is LibraryPin => pin !== undefined);
      removePinsLocal(pinIds, fromFolderId);
      addPinsLocal(pins, toFolderId);
    },
    () => api(`/api/folders/${fromFolderId}/move-pins`, { method: "POST", body: { pinIds, toFolderId } }),
  );
}

function saveToPinterest(pin: Pin, place: Placement) {
  return withOptimistic(
    () => addPlacementLocal(pin, place),
    () => api<Pin>("/api/pinterest-saves", { method: "POST", body: { pin, place } }),
  );
}

const addBoardToFolders = (boardId: string) =>
  api<Folder>(`/api/boards/${boardId}/add-to-folders`, { method: "POST" });

function loadOrderMap(): Record<string, string[]> {
  try {
    const raw = localStorage.getItem(FOLDER_ORDER_KEY);
    const parsed = raw ? JSON.parse(raw) : {};
    return parsed && typeof parsed === "object" ? parsed : {};
  } catch {
    return {};
  }
}

function orderedFolders(parentId: string | null, siblings: Folder[]): Folder[] {
  const order = loadOrderMap()[parentId ?? "root"];
  if (!order?.length) return siblings;
  const rank = new Map(order.map((id, index) => [id, index]));
  return [...siblings].sort((a, b) => {
    const rankA = rank.get(a.id);
    const rankB = rank.get(b.id);
    if (rankA !== undefined && rankB !== undefined) return rankA - rankB;
    if (rankA !== undefined) return -1;
    if (rankB !== undefined) return 1;
    return a.name.localeCompare(b.name);
  });
}

function reorderFolder(parentId: string | null, siblings: Folder[], folderId: string, direction: "up" | "down") {
  const ordered = orderedFolders(parentId, siblings).map((folder) => folder.id);
  const index = ordered.indexOf(folderId);
  const target = direction === "up" ? index - 1 : index + 1;
  if (index < 0 || target < 0 || target >= ordered.length) return;
  [ordered[index], ordered[target]] = [ordered[target]!, ordered[index]!];
  const map = loadOrderMap();
  map[parentId ?? "root"] = ordered;
  localStorage.setItem(FOLDER_ORDER_KEY, JSON.stringify(map));
  version++;
  notify(true);
}

export {
  addBoardToFolders,
  addPins,
  createFolder,
  deleteFolder,
  libraryVersion,
  moveFolder,
  movePins,
  onLibraryChange,
  orderedFolders,
  refreshSyncStatus,
  reloadLibrary,
  removePins,
  renameFolder,
  reorderFolder,
  saveToPinterest,
  startSync,
  watchSync,
};

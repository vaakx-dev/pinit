import type { Board, Folder, Library, LibraryPin, Me, Pin, Placement, SyncStatus } from "../shared/types.ts";

interface State {
  me: Me;
  library: Library;
  sync: SyncStatus;
  expanded: Set<string>;
}

const IDLE_SYNC: SyncStatus = { running: false, syncedAt: null, error: null };

function loadExpanded(): Set<string> {
  try {
    const raw = localStorage.getItem("expanded");
    const parsed = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed) ? new Set(parsed.filter((item): item is string => typeof item === "string")) : new Set();
  } catch {
    return new Set();
  }
}

const state: State = {
  me: { loggedIn: false },
  library: {
    folders: [],
    boards: [],
    pins: {},
    folderPins: {},
    boardPins: {},
    sync: { ...IDLE_SYNC },
  } as Library,
  sync: { ...IDLE_SYNC },
  expanded: loadExpanded(),
};

const syncListeners = new Set<(sync: SyncStatus) => void>();
const view = { token: 0 };
const knownPins = new Map<string, Pin>();
const onThisPc = ["localhost", "127.0.0.1", "[::1]"].includes(location.hostname);

const plural = (count: number, word: string) => `${count} ${word}${count === 1 ? "" : "s"}`;

const byName = (a: { name: string }, b: { name: string }) => a.name.localeCompare(b.name);

function setSync(sync: SyncStatus): void {
  state.sync = sync;
  for (const listener of syncListeners) listener(sync);
}

function onSyncChange(fn: (sync: SyncStatus) => void): () => void {
  syncListeners.add(fn);
  return () => {
    syncListeners.delete(fn);
  };
}

const findFolder = (id: string | null) => state.library.folders.find((folder) => folder.id === id);
const findBoard = (id: string) => state.library.boards.find((board) => board.id === id);

const childFolders = (parentId: string | null) =>
  state.library.folders.filter((folder) => folder.parentId === parentId).sort(byName);

const pinsFor = (ids: string[] | undefined) =>
  (ids ?? []).map((id) => state.library.pins[id]).filter((pin): pin is LibraryPin => pin !== undefined);

const folderPins = (folderId: string) => pinsFor(state.library.folderPins[folderId]);

const boardLoosePins = (boardId: string) => pinsFor(state.library.boardPins[boardId]);
const sectionPins = (sectionId: string) => pinsFor(state.library.boardPins[sectionId]);

const boardPinCount = (board: Board) =>
  boardLoosePins(board.id).length + board.sections.reduce((sum, section) => sum + sectionPins(section.id).length, 0);

const imageKey = (pin: Pin) => pin.image.split("/").pop()?.split(".")[0] ?? pin.id;

const boardAllPins = (board: Board) => [
  ...boardLoosePins(board.id),
  ...board.sections.flatMap((section) => sectionPins(section.id)),
];

function folderTreePins(folderId: string): Pin[] {
  return [...folderPins(folderId), ...childFolders(folderId).flatMap((child) => folderTreePins(child.id))];
}

function folderTreeCount(folderId: string): number {
  return folderPins(folderId).length + childFolders(folderId).reduce((sum, child) => sum + folderTreeCount(child.id), 0);
}

function previewPins(folderId: string): Pin[] {
  const own = folderPins(folderId);
  const fromChildren = childFolders(folderId).flatMap((child) => previewPins(child.id));
  return [...own, ...fromChildren].slice(0, 3);
}

const boardPreviewPins = (board: Board) => boardAllPins(board).slice(0, 3);

function folderAncestors(folder: Folder): Folder[] {
  const parent = findFolder(folder.parentId);
  return parent ? [...folderAncestors(parent), parent] : [];
}

function folderPath(id: string) {
  const folder = findFolder(id);
  if (!folder) return "";
  return [...folderAncestors(folder), folder].map((part) => part.name).join(" / ");
}

function placeLabel(place: Placement) {
  const board = findBoard(place.boardId);
  const section = board?.sections.find((candidate) => candidate.id === place.sectionId);
  return [board?.name ?? "Pinterest", section?.title].filter(Boolean).join(" / ");
}

const placeRoute = (place: Placement) =>
  place.sectionId ? `section/${place.boardId}/${place.sectionId}` : `board/${place.boardId}`;

function searchableText(pin: LibraryPin) {
  return [pin.title, pin.link ?? "", ...pin.folderIds.map(folderPath), ...pin.places.map(placeLabel)].join(" ").toLowerCase();
}

function searchLibrary(text: string) {
  const words = text.toLowerCase().split(/\s+/).filter(Boolean);
  if (!words.length) return [];
  return Object.values(state.library.pins)
    .filter((pin) => {
      const haystack = searchableText(pin);
      return words.every((word) => haystack.includes(word));
    })
    .sort((a, b) => b.savedAt - a.savedAt);
}

function libraryPin(pin: Pin): LibraryPin | undefined {
  return state.library.pins[pin.id];
}

function rememberExpanded() {
  localStorage.setItem("expanded", JSON.stringify([...state.expanded]));
}

function expand(...keys: string[]) {
  for (const key of keys) state.expanded.add(key);
  rememberExpanded();
}

export {
  boardAllPins,
  boardPinCount,
  boardPreviewPins,
  boardLoosePins,
  childFolders,
  expand,
  findBoard,
  findFolder,
  folderAncestors,
  folderPath,
  folderPins,
  folderTreeCount,
  folderTreePins,
  imageKey,
  knownPins,
  libraryPin,
  onSyncChange,
  onThisPc,
  placeLabel,
  placeRoute,
  plural,
  previewPins,
  rememberExpanded,
  searchLibrary,
  sectionPins,
  setSync,
  state,
  view,
};

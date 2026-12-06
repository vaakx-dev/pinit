import type { Board, Folder, Library, LibraryPin, Me, Pin, Placement } from "../shared/types.ts";

interface State {
  me: Me;
  library: Library;
  expanded: Set<string>;
}

export const state: State = {
  me: { loggedIn: false },
  library: {
    folders: [],
    boards: [],
    pins: {},
    folderPins: {},
    boardPins: {},
    sync: { running: false, syncedAt: null, error: null },
  },
  expanded: new Set(JSON.parse(localStorage.getItem("expanded") ?? "[]")),
};

export const view = { token: 0 };
export const knownPins = new Map<string, Pin>();
export const onThisPc = ["localhost", "127.0.0.1", "[::1]"].includes(location.hostname);

export const plural = (count: number, word: string) => `${count} ${word}${count === 1 ? "" : "s"}`;

const byName = (a: { name: string }, b: { name: string }) => a.name.localeCompare(b.name);

export const findFolder = (id: string | null) => state.library.folders.find((folder) => folder.id === id);
export const findBoard = (id: string) => state.library.boards.find((board) => board.id === id);

export const childFolders = (parentId: string | null) =>
  state.library.folders.filter((folder) => folder.parentId === parentId).sort(byName);

const pinsFor = (ids: string[] | undefined) =>
  (ids ?? []).map((id) => state.library.pins[id]).filter((pin): pin is LibraryPin => pin !== undefined);

export const folderPins = (folderId: string) => pinsFor(state.library.folderPins[folderId]);

export const boardLoosePins = (boardId: string) => pinsFor(state.library.boardPins[boardId]);
export const sectionPins = (sectionId: string) => pinsFor(state.library.boardPins[sectionId]);

export const boardPinCount = (board: Board) =>
  boardLoosePins(board.id).length + board.sections.reduce((sum, section) => sum + sectionPins(section.id).length, 0);

export const imageKey = (pin: Pin) => pin.image.split("/").pop()?.split(".")[0] ?? pin.id;

export const boardAllPins = (board: Board) => [
  ...boardLoosePins(board.id),
  ...board.sections.flatMap((section) => sectionPins(section.id)),
];

export function folderTreePins(folderId: string): Pin[] {
  return [...folderPins(folderId), ...childFolders(folderId).flatMap((child) => folderTreePins(child.id))];
}

export function folderTreeCount(folderId: string): number {
  return folderPins(folderId).length + childFolders(folderId).reduce((sum, child) => sum + folderTreeCount(child.id), 0);
}

export function previewPins(folderId: string): Pin[] {
  const own = folderPins(folderId);
  const fromChildren = childFolders(folderId).flatMap((child) => previewPins(child.id));
  return [...own, ...fromChildren].slice(0, 3);
}

export const boardPreviewPins = (board: Board) => boardAllPins(board).slice(0, 3);

export function folderAncestors(folder: Folder): Folder[] {
  const parent = findFolder(folder.parentId);
  return parent ? [...folderAncestors(parent), parent] : [];
}

export function folderPath(id: string) {
  const folder = findFolder(id);
  if (!folder) return "";
  return [...folderAncestors(folder), folder].map((part) => part.name).join(" / ");
}

export function placeLabel(place: Placement) {
  const board = findBoard(place.boardId);
  const section = board?.sections.find((candidate) => candidate.id === place.sectionId);
  return [board?.name ?? "Pinterest", section?.title].filter(Boolean).join(" / ");
}

export const placeRoute = (place: Placement) =>
  place.sectionId ? `section/${place.boardId}/${place.sectionId}` : `board/${place.boardId}`;

function searchableText(pin: LibraryPin) {
  return [pin.title, pin.link ?? "", ...pin.folderIds.map(folderPath), ...pin.places.map(placeLabel)].join(" ").toLowerCase();
}

export function searchLibrary(text: string) {
  const words = text.toLowerCase().split(/\s+/).filter(Boolean);
  if (!words.length) return [];
  return Object.values(state.library.pins)
    .filter((pin) => {
      const haystack = searchableText(pin);
      return words.every((word) => haystack.includes(word));
    })
    .sort((a, b) => b.savedAt - a.savedAt);
}

export function libraryPin(pin: Pin): LibraryPin | undefined {
  return state.library.pins[pin.id];
}

export function rememberExpanded() {
  localStorage.setItem("expanded", JSON.stringify([...state.expanded]));
}

export function expand(...keys: string[]) {
  for (const key of keys) state.expanded.add(key);
  rememberExpanded();
}

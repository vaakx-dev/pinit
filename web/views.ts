import { Bookmark, FolderInput, FolderPlus, SquareCheck, Trash2 } from "lucide";
import { isUpload, type Board, type Page, type Pin, type Placement } from "../shared/types.ts";
import { loginPrompt } from "./account.ts";
import { api, query } from "./api.ts";
import { boardCards, collectionRow, folderCards, sectionCards } from "./collections.ts";
import { $, button, el } from "./dom.ts";
import { folderMenu, promptNewFolder } from "./folder-actions.ts";
import { setHeader, type Crumb } from "./header.ts";
import { showPin } from "./pin-page.ts";
import { showMine, showSearch } from "./search.ts";
import { addPins, saveToPinterest } from "./library.ts";
import { pinFeed, pinGrid, type QuickSave } from "./pins.ts";
import { openMove, openSave, removeFromFolder } from "./save.ts";
import { setSelectionActions, startSelecting, type SelectionAction } from "./selection.ts";
import { boardMenu, highlightActive, revealInSidebar, syncButton } from "./sidebar.ts";
import {
  boardAllPins,
  boardLoosePins,
  childFolders,
  findBoard,
  findFolder,
  folderAncestors,
  folderPins,
  folderTreePins,
  sectionPins,
  state,
  view,
} from "./state.ts";
import { toastError } from "./toast.ts";
import { uploadButton } from "./upload.ts";

export const saveAction: SelectionAction = { label: "Save", icon: Bookmark, run: async (pins) => openSave(pins) };

const content = () => $("view");

export const selectButton = () => button("Select", SquareCheck, () => startSelecting(), { className: "button secondary" });

function empty(text: string, ...actions: HTMLElement[]) {
  return el("div", { className: "empty" }, el("p", { textContent: text }), ...actions);
}

function heading(text: string) {
  return el("h2", { className: "group-title", textContent: text });
}

function moreIdeas(path: string, hide: Pin[], quickSave: QuickSave) {
  if (!state.me.loggedIn) return [];
  const feed = pinFeed((bookmark) => api<Page>(`${path}${query({ bookmark })}`), { hide, quickSave });
  return [el("section", { className: "ideas" }, heading("More ideas"), feed)];
}

const saveToBoard = (label: string, place: Placement): QuickSave => ({ label, save: (pin) => saveToPinterest(pin, place) });

export function showRemotePins(crumbs: Crumb[], load: (bookmark: string | null) => Promise<Page>) {
  setSelectionActions([saveAction]);
  setHeader({ crumbs, actions: [selectButton()] });
  content().append(pinFeed(load));
}

function showFeed() {
  if (!state.me.loggedIn) {
    setSelectionActions([]);
    setHeader({ crumbs: [{ label: "Home" }] });
    content().append(empty("Log in to Pinterest in Firefox to see your home feed. Search works without logging in.", loginPrompt()));
    return;
  }
  showRemotePins([{ label: "Home" }], (bookmark) => api<Page>(`/api/feed${query({ bookmark })}`));
}

const newFolderButton = (parentId: string | null, label = "New folder") =>
  button(label, FolderPlus, () => promptNewFolder(parentId).catch(toastError), { className: "button secondary" });

function showFolders() {
  setSelectionActions([]);
  setHeader({ crumbs: [{ label: "Folders" }], actions: [newFolderButton(null)] });
  const cards = folderCards(null);
  if (!cards.length) {
    const fromBoards = el("a", { className: "button secondary", href: "#/boards", textContent: "Add a Pinterest board" });
    content().append(empty("No folders yet. Make one, or turn a Pinterest board into folders.", newFolderButton(null), fromBoards));
    return;
  }
  content().append(el("div", { className: "collection-grid" }, ...cards));
}

function folderSelectionActions(folderId: string): SelectionAction[] {
  return [
    saveAction,
    { label: "Move", icon: FolderInput, run: async (pins) => openMove(pins, folderId) },
    { label: "Remove", icon: Trash2, danger: true, run: (pins: Pin[]) => removeFromFolder(pins, folderId) },
  ];
}

function showFolder(id: string) {
  const folder = findFolder(id);
  if (!folder) {
    setSelectionActions([]);
    setHeader({ crumbs: [{ label: "Folders", route: "folders" }, { label: "Not found" }] });
    content().append(empty("This folder doesn't exist any more."));
    return;
  }
  revealInSidebar(...folderAncestors(folder).map((ancestor) => ancestor.id));
  const pins = folderPins(id);
  setSelectionActions(folderSelectionActions(id));
  setHeader({
    crumbs: [
      { label: "Folders", route: "folders" },
      ...folderAncestors(folder).map((ancestor) => ({ label: ancestor.name, route: `folder/${ancestor.id}` })),
      { label: folder.name },
    ],
    actions: [uploadButton(id), ...(pins.length ? [selectButton()] : [])],
    menu: () => folderMenu(id).slice(1),
  });
  const hasChildren = childFolders(id).length > 0;
  content().append(...collectionRow("Folders", folderCards(id)));
  if (pins.length) {
    if (hasChildren) content().append(heading("Pins"));
    content().append(pinGrid(pins, id));
  } else if (!hasChildren) {
    const text = "Nothing here yet. Save pins or upload your own images into this folder, or make a folder inside it.";
    content().append(empty(text, uploadButton(id), newFolderButton(id, "New folder inside")));
  }
  if (folderTreePins(id).some((pin) => !isUpload(pin))) {
    const quickSave = { label: folder.name, save: (pin: Pin) => addPins([pin], id) };
    content().append(...moreIdeas(`/api/folders/${id}/ideas`, folderTreePins(id), quickSave));
  }
}

function boardsNotReady() {
  if (!state.me.loggedIn) return empty("Log in to Pinterest in Firefox to see your boards.", loginPrompt());
  if (state.library.sync.running) return empty("Getting your boards from Pinterest…");
  return empty("Your boards haven't been synced yet.", syncButton(true));
}

function showBoards() {
  setSelectionActions([]);
  setHeader({ crumbs: [{ label: "Pinterest" }], actions: state.me.loggedIn ? [syncButton(true)] : [] });
  const cards = boardCards(state.library.boards);
  content().append(cards.length ? el("div", { className: "collection-grid" }, ...cards) : boardsNotReady());
}

function boardCrumbs(board: Board | undefined): Crumb[] {
  return [{ label: "Pinterest", route: "boards" }, { label: board?.name ?? "Board", route: board && `board/${board.id}` }];
}

function showBoard(id: string) {
  const board = findBoard(id);
  setSelectionActions([saveAction]);
  if (!board) {
    setHeader({ crumbs: boardCrumbs(board) });
    content().append(boardsNotReady());
    return;
  }
  if (board.sections.length) revealInSidebar(`board:${board.id}`);
  const pins = boardLoosePins(id);
  setHeader({
    crumbs: boardCrumbs(board).map((crumb, index) => (index === 1 ? { label: crumb.label } : crumb)),
    actions: pins.length ? [selectButton()] : [],
    menu: () => boardMenu(board).slice(1),
  });
  content().append(...collectionRow("Sections", sectionCards(board)));
  if (pins.length) {
    if (board.sections.length) content().append(heading("Pins"));
    content().append(pinGrid(pins));
  }
  const quickSave = saveToBoard(board.name, { boardId: id, sectionId: null });
  content().append(...moreIdeas(`/api/boards/${id}/ideas`, boardAllPins(board), quickSave));
}

function showSection(arg: string) {
  const [boardId = "", sectionId = ""] = arg.split("/");
  const board = findBoard(boardId);
  const section = board?.sections.find((candidate) => candidate.id === sectionId);
  setSelectionActions([saveAction]);
  setHeader({ crumbs: [...boardCrumbs(board), { label: section?.title ?? "Section" }], actions: [selectButton()] });
  if (board) revealInSidebar(`board:${board.id}`);
  const pins = sectionPins(sectionId);
  content().append(pins.length ? pinGrid(pins) : board ? empty("This section is empty.") : boardsNotReady());
  if (!board || !section) return;
  const quickSave = saveToBoard(`${board.name} / ${section.title}`, { boardId, sectionId });
  content().append(...moreIdeas(`/api/sections/${sectionId}/ideas`, boardAllPins(board), quickSave));
}

function currentRoute() {
  const [type = "", ...rest] = location.hash.slice(2).split("/");
  return { type: type || "feed", arg: rest.map(decodeURIComponent).join("/") };
}

const views: Record<string, (arg: string) => void> = {
  feed: showFeed,
  search: showSearch,
  mine: showMine,
  folders: showFolders,
  folder: showFolder,
  boards: showBoards,
  board: showBoard,
  section: showSection,
  pin: showPin,
};

export function route() {
  view.token++;
  content().replaceChildren();
  const { type, arg } = currentRoute();
  (views[type] ?? showFeed)(arg);
  highlightActive();
}

export const currentView = () => currentRoute().type;

import { ChevronDown, ChevronRight, Folder, FolderOpen, FolderPlus, LayoutGrid, Layers, RefreshCw } from "lucide";
import type { Board } from "../shared/types.ts";
import { $, button, el, icon, routeLink } from "./dom.ts";
import { trailFor } from "./header.ts";
import { folderMenu, makeDraggable, makeDropTarget, promptNewFolder } from "./folder-actions.ts";
import { addBoardToFolders, reloadLibrary, startSync } from "./library.ts";
import { attachMenu, type MenuItem } from "./menu.ts";
import {
  boardPinCount,
  childFolders,
  expand,
  folderTreeCount,
  rememberExpanded,
  sectionPins,
  state,
} from "./state.ts";
import { toast, toastError } from "./toast.ts";

export function boardMenu(board: Board): MenuItem[] {
  return [
    { label: "Open", icon: FolderOpen, run: () => (location.hash = `#/board/${board.id}`) },
    {
      label: "Add to my folders",
      icon: FolderPlus,
      run: async () => {
        const folder = await addBoardToFolders(board.id);
        await reloadLibrary();
        toast(`Added "${board.name}" to your folders`);
        location.hash = `#/folder/${folder.id}`;
      },
    },
  ];
}

function toggle(key: string) {
  if (state.expanded.has(key)) state.expanded.delete(key);
  else state.expanded.add(key);
  rememberExpanded();
  renderSidebar();
}

function treeRow(route: string, kind: typeof Folder, name: string, count: number, expandKey: string | null) {
  const open = expandKey !== null && state.expanded.has(expandKey);
  const caret = el("button", { className: "caret", type: "button", tabIndex: -1, ariaLabel: open ? "Collapse" : "Expand" });
  if (expandKey) {
    caret.append(icon(open ? ChevronDown : ChevronRight));
    caret.addEventListener("click", (event) => {
      event.preventDefault();
      event.stopPropagation();
      toggle(expandKey);
    });
  }
  const row = routeLink(
    route,
    { className: "tree-row" },
    caret,
    icon(kind),
    el("span", { className: "name", textContent: name }),
    el("span", { className: "count", textContent: count ? String(count) : "" }),
  );
  return { row, open };
}

function folderBranch(parentId: string | null): HTMLElement[] {
  return childFolders(parentId).map((folder) => {
    const hasChildren = childFolders(folder.id).length > 0;
    const { row, open } = treeRow(`folder/${folder.id}`, Folder, folder.name, folderTreeCount(folder.id), hasChildren ? folder.id : null);
    makeDraggable(row, () => ({ kind: "folder", id: folder.id }));
    makeDropTarget(row, folder.id);
    attachMenu(row, () => folderMenu(folder.id), () => folder.name);
    const item = el("li", {}, row);
    if (open) item.append(el("ul", {}, ...folderBranch(folder.id)));
    return item;
  });
}

function boardBranch(board: Board) {
  const key = `board:${board.id}`;
  const { row, open } = treeRow(`board/${board.id}`, LayoutGrid, board.name, boardPinCount(board), board.sections.length ? key : null);
  attachMenu(row, () => boardMenu(board), () => board.name);
  const item = el("li", {}, row);
  if (open) {
    const sections = board.sections.map((section) =>
      el("li", {}, treeRow(`section/${board.id}/${section.id}`, Layers, section.title, sectionPins(section.id).length, null).row),
    );
    item.append(el("ul", {}, ...sections));
  }
  return item;
}

function syncLabel() {
  const { running, syncedAt, error } = state.library.sync;
  if (running) return "Syncing…";
  if (error) return `Sync failed: ${error}`;
  if (!syncedAt) return "Not synced yet";
  const minutes = Math.round((Date.now() - syncedAt) / 60_000);
  return minutes < 1 ? "Synced just now" : `Synced ${minutes} min ago`;
}

export function syncButton(withLabel = false) {
  const node = button(withLabel ? syncLabel() : "Sync with Pinterest", RefreshCw, () => startSync().catch(toastError), {
    className: withLabel ? "button secondary" : "icon-button small",
    iconOnly: !withLabel,
  });
  node.title = syncLabel();
  node.classList.toggle("spinning", state.library.sync.running);
  return node;
}

const TAB_FOR_ROUTE: Record<string, string> = {
  feed: "feed",
  search: "search",
  mine: "search",
  folders: "folders",
  folder: "folders",
  boards: "boards",
  board: "boards",
  section: "boards",
};

function tabFor(route: string): string {
  const [type = "", pinId = ""] = route.split("/");
  if (type === "pin") return tabFor(trailFor(pinId)[0]?.route ?? "feed");
  return TAB_FOR_ROUTE[type] ?? "feed";
}

export function highlightActive() {
  const current = location.hash.slice(2) || "feed";
  const tab = tabFor(current);
  for (const node of document.querySelectorAll<HTMLElement>("[data-route]")) {
    node.classList.toggle("active", node.dataset.route === current);
  }
  for (const node of document.querySelectorAll<HTMLElement>("[data-tab]")) {
    node.classList.toggle("active", node.dataset.tab === tab);
  }
}

export function renderSidebar() {
  const folders = $("folder-tree");
  folders.replaceChildren(...folderBranch(null));
  if (!state.library.folders.length) folders.append(el("li", { className: "empty-note", textContent: "No folders yet" }));
  const boards = $("board-tree");
  boards.replaceChildren(...state.library.boards.map(boardBranch));
  if (!state.library.boards.length) {
    const text = state.me.loggedIn ? syncLabel() : "Log in to see your boards";
    boards.append(el("li", { className: "empty-note", textContent: text }));
  }
  $("sync-slot").replaceChildren(syncButton());
  highlightActive();
}

export function setUpSidebar() {
  $("new-folder").append(icon(FolderPlus));
  $("new-folder").addEventListener("click", () => promptNewFolder(null).catch(toastError));
  makeDropTarget($("folders-head"), null);
}

export function revealInSidebar(...keys: string[]) {
  expand(...keys);
  renderSidebar();
}

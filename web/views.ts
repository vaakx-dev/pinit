import {
  ArrowUpDown,
  Bookmark,
  Check,
  Compass,
  Folder,
  FolderInput,
  FolderPlus,
  LayoutGrid,
  Link2,
  SquareCheck,
  Trash2,
  type IconNode,
} from "lucide";
import { isUpload, type Board, type Page, type Pin, type Placement } from "../shared/types.ts";
import { loginPrompt } from "./account.ts";
import { api, query } from "./api.ts";
import { boardCards, collectionRow, folderCards, sectionCards } from "./collections.ts";
import { $, button, el, icon } from "./dom.ts";
import { folderMenu, promptImportUrl, promptNewFolder } from "./folder-actions.ts";
import { setHeader, type Crumb } from "./header.ts";
import { addPins, saveToPinterest } from "./library.ts";
import { onPageLifecycle } from "./navigation.ts";
import { showPin } from "./pin-page.ts";
import { pinFeed, pinGrid, type QuickSave } from "./pins.ts";
import { openMove, openSave, removeFromFolder } from "./save.ts";
import { showMine, showSearch } from "./search.ts";
import { setSelectionActions, startSelecting, type SelectionAction } from "./selection.ts";
import { rememberNonSettingsRoute, showSettings } from "./settings.ts";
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

interface EmptyStateOptions {
  iconNode?: IconNode;
  title?: string;
  text: string;
  actions?: HTMLElement[];
}

const saveAction: SelectionAction = { label: "Save", icon: Bookmark, run: async (pins) => openSave(pins) };

const content = () => $("view");

const selectButton = () => button("Select", SquareCheck, () => startSelecting(), { className: "button secondary" });

let reorderingParent: string | null | undefined = undefined;

function emptyState({ iconNode, title, text, actions = [] }: EmptyStateOptions) {
  const parts: HTMLElement[] = [];
  if (iconNode) parts.push(el("div", { className: "empty-state-icon" }, icon(iconNode)));
  if (title) parts.push(el("h2", { textContent: title }));
  parts.push(el("p", { textContent: text }));
  if (actions.length) parts.push(el("div", { className: "empty-actions" }, ...actions));
  return el("div", { className: "empty-state" }, ...parts);
}

function heading(text: string) {
  return el("h2", { className: "group-title", textContent: text });
}

const EXPLORE_TOPICS = ["Featured", "Design", "Art", "Architecture", "Illustration", "Photography"] as const;

type FeedTab = "home" | "for-you" | "explore" | "rediscover";

function moreIdeas(path: string, hide: Pin[], quickSave: QuickSave) {
  const feed = pinFeed((bookmark) => api<Page>(`${path}${query({ bookmark })}`), {
    hide,
    quickSave,
    emptyText: "No more ideas right now.",
  });
  return [el("section", { className: "ideas" }, heading("More ideas"), feed)];
}

const saveToBoard = (contextKey: string, label: string, place: Placement): QuickSave => ({
  contextKey,
  label,
  save: (pin) => saveToPinterest(pin, place),
});

function showRemotePins(crumbs: Crumb[], load: (bookmark: string | null) => Promise<Page>) {
  setSelectionActions([saveAction]);
  setHeader({ crumbs, actions: [selectButton()] });
  content().append(pinFeed(load));
}

function shuffled<T>(items: T[]): T[] {
  const copy = [...items];
  for (let index = copy.length - 1; index > 0; index--) {
    const swap = Math.floor(Math.random() * (index + 1));
    [copy[index], copy[swap]] = [copy[swap]!, copy[index]!];
  }
  return copy;
}

function hasPinterestPins() {
  return Object.values(state.library.pins).some((pin) => !isUpload(pin));
}

const importUrlButton = (folderId?: string) =>
  button("Import URL", Link2, () => promptImportUrl(folderId).catch(toastError), { className: "button secondary" });

function showFeed() {
  setSelectionActions([saveAction]);
  setHeader({ crumbs: [{ label: "Home" }], actions: [selectButton()] });

  const loggedIn = state.me.loggedIn;
  const availableTabs: { id: FeedTab; label: string }[] = loggedIn
    ? [
        { id: "home", label: "Home" },
        { id: "explore", label: "Explore" },
      ]
    : [
        { id: "for-you", label: "For you" },
        { id: "explore", label: "Explore" },
        { id: "rediscover", label: "Rediscover" },
      ];

  let activeTab: FeedTab = loggedIn ? "home" : hasPinterestPins() ? "for-you" : "explore";
  let activeTopic: (typeof EXPLORE_TOPICS)[number] = "Featured";
  let feedController: AbortController | null = null;

  const tabsNav = el("div", { className: "feed-tabs", role: "tablist", ariaLabel: "Feed views" });
  const topicsNav = el("div", { className: "topic-chips", role: "group", ariaLabel: "Explore topics" });
  const stage = el("div", {});
  const root = el("div", {}, tabsNav, topicsNav, stage);

  function disposeFeed() {
    feedController?.abort();
    feedController = null;
  }

  function renderControls() {
    tabsNav.replaceChildren(
      ...availableTabs.map(({ id, label }) => {
        const active = id === activeTab;
        const btn = el("button", {
          type: "button",
          className: active ? "active" : "",
          textContent: label,
        });
        btn.setAttribute("aria-pressed", String(active));
        btn.addEventListener("click", () => {
          if (activeTab === id) return;
          activeTab = id;
          renderFeed();
        });
        return btn;
      }),
    );

    topicsNav.hidden = activeTab !== "explore";
    if (!topicsNav.hidden) {
      topicsNav.replaceChildren(
        ...EXPLORE_TOPICS.map((topic) => {
          const active = topic === activeTopic;
          const chip = el("button", {
            type: "button",
            className: active ? "active" : "",
            textContent: topic,
          });
          chip.setAttribute("aria-pressed", String(active));
          chip.addEventListener("click", () => {
            if (activeTopic === topic) return;
            activeTopic = topic;
            renderFeed();
          });
          return chip;
        }),
      );
    }
  }

  function renderFeed() {
    disposeFeed();
    renderControls();
    const controller = new AbortController();
    feedController = controller;
    const { signal } = controller;

    if (activeTab === "home") {
      stage.replaceChildren(
        pinFeed((bookmark) => api<Page>(`/api/feed${query({ bookmark })}`, { signal }), { signal }),
      );
      return;
    }

    if (activeTab === "for-you") {
      if (!hasPinterestPins()) {
        stage.replaceChildren(
          emptyState({
            iconNode: Compass,
            title: "Save a few pins to personalize this feed",
            text: "For you is seeded from Pinterest pins in your folders. Save from Explore or import a Pinterest board URL to start.",
            actions: [
              button("Browse Explore", Compass, () => {
                activeTab = "explore";
                renderFeed();
              }, { className: "button" }),
              importUrlButton(),
            ],
          }),
        );
        return;
      }
      stage.replaceChildren(
        pinFeed((bookmark) => api<Page>(`/api/feed/ideas${query({ bookmark })}`, { signal }), {
          signal,
          emptyText: "No recommendations yet. Save a few more pins to your folders.",
        }),
      );
      return;
    }

    if (activeTab === "explore") {
      const category = activeTopic.toLowerCase();
      stage.replaceChildren(
        pinFeed((bookmark) => api<Page>(`/api/explore${query({ category, bookmark })}`, { signal }), {
          signal,
          emptyText: `No pins found in ${activeTopic}.`,
        }),
      );
      return;
    }

    const allPins = Object.values(state.library.pins);
    if (!allPins.length) {
      stage.replaceChildren(
        emptyState({
          iconNode: Folder,
          title: "Nothing saved yet",
          text: "Rediscover shuffles your saved pins offline. Save from Explore or import a URL to build your library.",
          actions: [importUrlButton()],
        }),
      );
      return;
    }
    stage.replaceChildren(pinGrid(shuffled(allPins), null, signal));
  }

  onPageLifecycle(root, { dispose: disposeFeed });
  content().append(root);
  renderFeed();
}

const newFolderButton = (parentId: string | null, label = "New folder") =>
  button(label, FolderPlus, () => promptNewFolder(parentId).catch(toastError), { className: "button secondary" });

function reorderToggle(parentId: string | null) {
  const active = reorderingParent === parentId;
  return button(
    active ? "Done" : "Reorder",
    active ? Check : ArrowUpDown,
    () => {
      reorderingParent = active ? undefined : parentId;
      route();
    },
    { className: active ? "button" : "button secondary" },
  );
}

function showFolders() {
  setSelectionActions([]);
  const isReordering = reorderingParent === null;
  const cards = folderCards(null, { reordering: isReordering });
  const actions = [importUrlButton(), newFolderButton(null)];
  if (cards.length > 1) actions.push(reorderToggle(null));
  setHeader({ crumbs: [{ label: "Folders" }], actions });
  if (!cards.length) {
    const fromBoards = el("a", { className: "button secondary", href: "#/boards", textContent: "Add a Pinterest board" });
    content().append(
      emptyState({
        iconNode: Folder,
        title: "No folders yet",
        text: "Create a folder, import a Pinterest board or image URL, or copy a synced board into folders.",
        actions: [importUrlButton(), newFolderButton(null), fromBoards],
      }),
    );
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
    content().append(
      emptyState({
        iconNode: Folder,
        title: "Folder not found",
        text: "This folder doesn't exist any more.",
        actions: [el("a", { className: "button secondary", href: "#/folders", textContent: "Back to folders" })],
      }),
    );
    return;
  }
  revealInSidebar(...folderAncestors(folder).map((ancestor) => ancestor.id));
  const pins = folderPins(id);
  const children = childFolders(id);
  const isReordering = reorderingParent === id;
  setSelectionActions(folderSelectionActions(id));

  const actions = [importUrlButton(id), uploadButton(id)];
  if (children.length > 1) actions.push(reorderToggle(id));
  if (pins.length) actions.push(selectButton());

  setHeader({
    crumbs: [
      { label: "Folders", route: "folders" },
      ...folderAncestors(folder).map((ancestor) => ({ label: ancestor.name, route: `folder/${ancestor.id}` })),
      { label: folder.name },
    ],
    actions,
    menu: () => folderMenu(id).slice(1),
  });
  const hasChildren = children.length > 0;
  content().append(...collectionRow("Folders", folderCards(id, { reordering: isReordering })));
  if (pins.length) {
    if (hasChildren) content().append(heading("Pins"));
    content().append(pinGrid(pins, id));
  } else if (!hasChildren) {
    content().append(
      emptyState({
        iconNode: Folder,
        title: "Nothing in this folder yet",
        text: "Save pins here, import from a URL, upload your own images, or create a subfolder inside it.",
        actions: [importUrlButton(id), uploadButton(id), newFolderButton(id, "New folder inside")],
      }),
    );
  }
  if (folderTreePins(id).some((pin) => !isUpload(pin))) {
    const quickSave: QuickSave = { contextKey: `folder:${id}`, label: folder.name, save: (pin: Pin) => addPins([pin], id) };
    content().append(...moreIdeas(`/api/folders/${id}/ideas`, folderTreePins(id), quickSave));
  }
}

function boardsNotReady() {
  if (!state.me.loggedIn) {
    return emptyState({
      iconNode: LayoutGrid,
      title: "Connect Pinterest",
      text: "Log in to Pinterest in Firefox to see and sync your boards.",
      actions: [loginPrompt()],
    });
  }
  if (state.sync.running) {
    return emptyState({
      iconNode: LayoutGrid,
      title: "Syncing boards",
      text: "Getting your boards and pins from Pinterest…",
    });
  }
  return emptyState({
    iconNode: LayoutGrid,
    title: "No boards synced yet",
    text: "Sync your Pinterest account to browse boards and sections here.",
    actions: [syncButton(true)],
  });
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
  const quickSave = saveToBoard(`board:${id}`, board.name, { boardId: id, sectionId: null });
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
  content().append(
    pins.length
      ? pinGrid(pins)
      : board
        ? emptyState({ iconNode: LayoutGrid, title: "This section is empty", text: "Save pins into this section from Pinterest or More ideas below." })
        : boardsNotReady(),
  );
  if (!board || !section) return;
  const quickSave = saveToBoard(`section:${boardId}/${sectionId}`, `${board.name} / ${section.title}`, { boardId, sectionId });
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
  settings: showSettings,
};

function route() {
  view.token++;
  content().replaceChildren();
  const { type, arg } = currentRoute();
  if (type !== "settings") {
    document.body.classList.remove("in-settings");
    rememberNonSettingsRoute(location.hash.slice(2) || "feed");
  }
  if (type !== "folders" && type !== "folder") reorderingParent = undefined;
  (views[type] ?? showFeed)(arg);
  highlightActive();
}

const currentView = () => currentRoute().type;

export { currentView, route, saveAction, selectButton, showRemotePins };

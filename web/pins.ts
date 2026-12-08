import {
  Bookmark,
  Check,
  Copy,
  Ellipsis,
  ExternalLink,
  Folder,
  FolderInput,
  LayoutGrid,
  Maximize2,
  Pin as PinIcon,
  RefreshCw,
  SquareCheck,
  Trash2,
} from "lucide";
import { isUpload, type Page, type Pin } from "../shared/types.ts";
import { $, button, el, icon, routeLink } from "./dom.ts";
import { makeDraggable } from "./folder-actions.ts";
import { rememberTrail } from "./header.ts";
import { openMenu, type MenuItem } from "./menu.ts";
import { onPageLifecycle } from "./navigation.ts";
import { columnWidthForDensity, onPreferencesChange, preferences } from "./preferences.ts";
import { openMove, openSave, removeFromFolder } from "./save.ts";
import { canSelect, isSelecting, registerCard, selectedPins, startSelecting, togglePin } from "./selection.ts";
import { folderPath, imageKey, knownPins, libraryPin, placeLabel, placeRoute } from "./state.ts";
import { toast, toastError } from "./toast.ts";

const COLUMN_GAP = 12;
const PRELOAD_MARGIN_PX = 1200;
const EAGER_LOAD_COUNT = 8;
const HIGH_PRIORITY_COUNT = 4;
const LONG_PRESS_MS = 450;
const LONG_PRESS_MOVE_PX = 8;
const SYNTHETIC_CLICK_MS = 400;

interface QuickSave {
  contextKey: string;
  label: string;
  save: (pin: Pin) => Promise<unknown>;
}

interface FeedOptions {
  hide?: Pin[];
  quickSave?: QuickSave;
  emptyText?: string;
  signal?: AbortSignal;
  authFallback?: () => HTMLElement;
}

const isAuthError = (message: string) => /\b401\b|log\s*in|unauthori[sz]ed|sign\s*in/i.test(message);

const quickSaved = new Set<string>();

const quickSaveKey = (quickSave: QuickSave, pin: Pin) => `${quickSave.contextKey}:${pin.id}`;

function isQuickSaved(quickSave: QuickSave | undefined, pin: Pin) {
  return quickSave !== undefined && quickSaved.has(quickSaveKey(quickSave, pin));
}

async function runQuickSave(pin: Pin, quickSave: QuickSave, saveButton: HTMLButtonElement) {
  saveButton.disabled = true;
  try {
    await quickSave.save(pin);
    quickSaved.add(quickSaveKey(quickSave, pin));
    showSaved(saveButton);
    toast(`Saved to ${quickSave.label}`);
  } catch (error) {
    saveButton.disabled = false;
    toastError(error);
  }
}

function showSaved(saveButton: HTMLButtonElement) {
  saveButton.disabled = true;
  saveButton.classList.add("saved");
  saveButton.replaceChildren(icon(Check), el("span", { textContent: "Saved" }));
}

async function copyText(text: string) {
  if (navigator.clipboard) return navigator.clipboard.writeText(text);
  const field = Object.assign(document.createElement("textarea"), { value: text });
  document.body.append(field);
  field.select();
  document.execCommand("copy");
  field.remove();
}

function pinMenu(pin: Pin, folderId: string | null, quickSave?: QuickSave, saveButton?: HTMLButtonElement): MenuItem[] {
  const items: MenuItem[] = [{ label: "Open", icon: Maximize2, run: () => openPin(pin) }];
  if (quickSave && saveButton && !isQuickSaved(quickSave, pin)) {
    items.push({ label: `Save to ${quickSave.label}`, icon: Bookmark, run: () => runQuickSave(pin, quickSave, saveButton) });
  }
  items.push({ label: quickSave ? "Save somewhere else…" : "Save…", icon: Bookmark, run: () => openSave([pin]) });
  if (folderId) items.push({ label: "Move to…", icon: FolderInput, run: () => openMove([pin], folderId) });
  if (pin.link) items.push({ label: "Open website", icon: ExternalLink, run: () => open(pin.link ?? "", "_blank", "noopener") });
  if (!isUpload(pin)) {
    items.push({ label: "Open on Pinterest", icon: PinIcon, run: () => open(`https://www.pinterest.com/pin/${pin.id}/`, "_blank", "noopener") });
  }
  items.push({
    label: "Copy image link",
    icon: Copy,
    run: async () => {
      await copyText(new URL(pin.originalImage, location.href).href);
      toast("Image link copied");
    },
  });
  if (canSelect()) items.push({ label: "Select", icon: SquareCheck, run: () => startSelecting(pin) });
  if (folderId) items.push({ label: "Remove from folder", icon: Trash2, danger: true, run: () => removeFromFolder([pin], folderId) });
  return items;
}

function pinImage(pin: Pin, index: number) {
  const saveData = preferences().dataSaver;
  const image = el("img", {
    src: saveData ? pin.smallImage : pin.image,
    width: pin.width,
    height: pin.height,
    alt: pin.title,
    loading: index < EAGER_LOAD_COUNT ? "eager" : "lazy",
    decoding: "async",
  });
  if (!saveData) {
    image.srcset = `${pin.smallImage} 236w, ${pin.image} 474w`;
    image.sizes = `(max-width: 768px) 50vw, ${columnWidthForDensity()}px`;
  }
  if (index < HIGH_PRIORITY_COUNT) image.fetchPriority = "high";
  image.style.background = pin.color;
  image.style.aspectRatio = `${pin.width} / ${pin.height}`;
  const markLoaded = () => image.classList.add("loaded");
  image.addEventListener("load", markLoaded, { once: true });
  image.addEventListener("error", markLoaded, { once: true });
  if (image.complete && image.naturalWidth > 0) markLoaded();
  return image;
}

function cardButtons(pin: Pin, folderId: string | null, quickSave: QuickSave | undefined) {
  const save = button(
    "Save",
    Bookmark,
    (event) => {
      event.stopPropagation();
      if (quickSave) runQuickSave(pin, quickSave, save);
      else openSave([pin]);
    },
    { className: quickSave ? "button overlay quick" : "button overlay" },
  );
  if (isQuickSaved(quickSave, pin)) showSaved(save);
  const menu = () => pinMenu(pin, folderId, quickSave, save);
  const openAt = (anchor: HTMLElement) => {
    const items = menu();
    if (!items.length) return;
    const box = anchor.getBoundingClientRect();
    openMenu(items, box.left, box.bottom + 8, pin.title);
  };
  const more = button(
    "More",
    Ellipsis,
    (event) => {
      event.stopPropagation();
      openAt(more);
    },
    { className: "icon-button overlay", iconOnly: true },
  );
  return { node: el("div", { className: "card-buttons" }, folderId ? el("span") : save, more), menu };
}

function attachCardMenu(card: HTMLElement, menu: () => MenuItem[], title: string) {
  let timer: ReturnType<typeof setTimeout> | undefined;
  let start = { x: 0, y: 0 };
  let longPressed = false;
  let suppressClickUntil = 0;

  const cancel = () => {
    clearTimeout(timer);
    timer = undefined;
  };

  card.addEventListener("contextmenu", (event) => {
    if (isSelecting()) return;
    event.preventDefault();
    event.stopPropagation();
    if (longPressed || Date.now() < suppressClickUntil) return;
    const items = menu();
    if (items.length) openMenu(items, event.clientX, event.clientY, title);
  });

  card.addEventListener("pointerdown", (event) => {
    longPressed = false;
    if (event.pointerType !== "touch") return;
    if (isSelecting()) return;
    if (event.target instanceof Element && event.target.closest("button")) return;
    if (!menu().length) return;
    start = { x: event.clientX, y: event.clientY };
    timer = setTimeout(() => {
      timer = undefined;
      longPressed = true;
      suppressClickUntil = Date.now() + SYNTHETIC_CLICK_MS;
      navigator.vibrate?.(10);
      openMenu(menu(), start.x, start.y, title);
    }, LONG_PRESS_MS);
  });

  card.addEventListener("pointermove", (event) => {
    if (timer === undefined) return;
    if (Math.hypot(event.clientX - start.x, event.clientY - start.y) > LONG_PRESS_MOVE_PX) cancel();
  });

  const endPointer = () => {
    cancel();
    if (longPressed) {
      suppressClickUntil = Date.now() + SYNTHETIC_CLICK_MS;
      longPressed = false;
    }
  };

  card.addEventListener("pointerup", endPointer);
  card.addEventListener("pointercancel", endPointer);
  card.addEventListener(
    "click",
    (event) => {
      if (Date.now() >= suppressClickUntil) return;
      event.preventDefault();
      event.stopImmediatePropagation();
    },
    { capture: true },
  );
}

function savedBadge(pin: Pin) {
  const saved = libraryPin(pin);
  if (!saved?.folderIds.length) return null;
  return el("span", { className: "saved-badge", title: "In your folders" }, icon(Check));
}

function pinCard(pin: Pin, folderId: string | null = null, quickSave?: QuickSave, index = EAGER_LOAD_COUNT) {
  const buttons = cardButtons(pin, folderId, quickSave);
  const card = el("figure", { className: "card", tabIndex: 0 }, pinImage(pin, index), buttons.node);
  card.dataset.pinId = pin.id;
  card.dataset.height = String(pin.height / pin.width + (pin.title ? 0.14 : 0));
  card.append(el("span", { className: "check" }, icon(Check)));
  const badge = savedBadge(pin);
  if (badge && !folderId) card.append(badge);
  if (pin.title) card.append(el("figcaption", { textContent: pin.title }));

  const activate = (event: MouseEvent | KeyboardEvent) => {
    const wantsSelect = canSelect() && (event.ctrlKey || event.metaKey || event.shiftKey);
    if (isSelecting()) togglePin(pin);
    else if (wantsSelect) startSelecting(pin);
    else openPin(pin);
  };
  card.addEventListener("click", activate);
  card.addEventListener("keydown", (event) => {
    if (event.key !== "Enter" && event.key !== " ") return;
    event.preventDefault();
    activate(event);
  });
  attachCardMenu(card, buttons.menu, pin.title);
  makeDraggable(card, () => {
    const group = selectedPins();
    const pins = group.some((selected) => selected.id === pin.id) ? group : [pin];
    return { kind: "pins", pins, fromFolderId: folderId };
  });
  registerCard(card, pin);
  return card;
}

const columnCount = (width: number) => {
  const colWidth = columnWidthForDensity();
  return Math.max(2, Math.floor((width + COLUMN_GAP) / (colWidth + COLUMN_GAP)));
};

function masonry(signal?: AbortSignal) {
  const node = el("div", { className: "grid" });
  const cards: HTMLElement[] = [];
  let columns: HTMLElement[] = [];
  let heights: number[] = [];

  function place(card: HTMLElement) {
    const shortest = heights.indexOf(Math.min(...heights));
    columns[shortest]?.append(card);
    heights[shortest] = (heights[shortest] ?? 0) + Number(card.dataset.height);
  }

  function layout(count: number) {
    columns = Array.from({ length: count }, () => el("div", { className: "column" }));
    heights = columns.map(() => 0);
    node.replaceChildren(...columns);
    cards.forEach(place);
  }

  function syncColumns() {
    const width = node.clientWidth || $("view").clientWidth;
    if (!width) return;
    const count = columnCount(width);
    if (count !== columns.length) layout(count);
  }

  layout(columnCount($("view").clientWidth));
  const resizeObserver = new ResizeObserver(([entry]) => {
    const width = entry?.contentRect.width ?? 0;
    if (!width) return;
    const count = columnCount(width);
    if (count !== columns.length) layout(count);
  });
  resizeObserver.observe(node);

  const unsubDensity = onPreferencesChange(syncColumns);
  const dispose = () => {
    resizeObserver.disconnect();
    unsubDensity();
  };
  signal?.addEventListener("abort", dispose, { once: true });

  onPageLifecycle(node, {
    pause: () => resizeObserver.disconnect(),
    resume: () => {
      if (signal?.aborted) return;
      resizeObserver.observe(node);
      syncColumns();
    },
    dispose,
  });

  return {
    node,
    get size() {
      return cards.length;
    },
    add(newCards: HTMLElement[]) {
      cards.push(...newCards);
      newCards.forEach(place);
    },
  };
}

function pinGrid(pins: Pin[], folderId: string | null = null, signal?: AbortSignal) {
  const grid = masonry(signal);
  grid.add(pins.map((pin, index) => pinCard(pin, folderId, undefined, index)));
  return grid.node;
}

function feedErrorCard(message: string, onRetry: () => void) {
  return el(
    "div",
    { className: "feed-error", role: "alert" },
    el("p", { textContent: message }),
    button("Retry", RefreshCw, onRetry, { className: "button secondary" }),
  );
}

function pinFeed(
  load: (bookmark: string | null) => Promise<Page>,
  { hide = [], quickSave, emptyText = "Nothing here.", signal, authFallback }: FeedOptions = {},
) {
  const grid = masonry(signal);
  const status = el("div", { className: "status", textContent: "Loading…" });
  const root = el("div", {}, grid.node, status);
  const shown = new Set(hide.map(imageKey));
  let bookmark: string | null = null;
  let loading = false;
  let done = false;
  let failed = false;
  let paused = false;
  let disposed = Boolean(signal?.aborted);

  const observer = new IntersectionObserver((entries) => {
    if (entries[0]?.isIntersecting && !paused && !disposed && !failed) loadMore();
  }, { rootMargin: `${PRELOAD_MARGIN_PX}px` });
  const nearBottom = () => status.getBoundingClientRect().top < innerHeight + PRELOAD_MARGIN_PX;

  const dispose = () => {
    disposed = true;
    done = true;
    observer.disconnect();
  };
  signal?.addEventListener("abort", dispose, { once: true });

  function retry() {
    failed = false;
    status.replaceChildren("Loading…");
    if (!paused && !disposed) observer.observe(status);
    loadMore();
  }

  async function loadMore() {
    if (loading || done || paused || disposed || failed) return;
    loading = true;
    try {
      const page = await load(bookmark);
      if (disposed) return;
      const fresh = page.pins.filter((pin) => {
        const key = imageKey(pin);
        if (shown.has(key)) return false;
        shown.add(key);
        return true;
      });
      const startIndex = grid.size;
      grid.add(fresh.map((pin, offset) => pinCard(pin, null, quickSave, startIndex + offset)));
      bookmark = page.bookmark;
      done = !bookmark;
      if (done) {
        if (grid.size) status.replaceChildren();
        else status.replaceChildren(el("div", { className: "empty-state" }, el("p", { textContent: emptyText })));
      } else {
        status.replaceChildren("Loading…");
      }
    } catch (error) {
      if (disposed) return;
      failed = true;
      observer.disconnect();
      const message = error instanceof Error ? error.message : String(error);
      if (authFallback && isAuthError(message)) status.replaceChildren(authFallback());
      else status.replaceChildren(feedErrorCard(message, retry));
    }
    loading = false;
    if (done) observer.disconnect();
    else if (!failed && !paused && !disposed && status.isConnected && nearBottom()) loadMore();
  }

  if (!disposed) observer.observe(status);
  onPageLifecycle(root, {
    pause: () => {
      paused = true;
      observer.disconnect();
    },
    resume: () => {
      paused = false;
      if (!done && !disposed && !failed) {
        observer.observe(status);
        if (nearBottom()) loadMore();
      }
    },
    dispose,
  });

  return root;
}

function savedIn(pin: Pin) {
  const saved = libraryPin(pin);
  if (!saved || (!saved.folderIds.length && !saved.places.length)) return [];
  const chips = [
    ...saved.places.map((place) => routeLink(placeRoute(place), { className: "chip" }, icon(LayoutGrid), placeLabel(place))),
    ...saved.folderIds.map((id) => routeLink(`folder/${id}`, { className: "chip" }, icon(Folder), folderPath(id))),
  ];
  return [el("div", { className: "saved-in" }, el("h3", { textContent: "Saved in" }), el("div", { className: "chips" }, ...chips))];
}

function openPin(pin: Pin) {
  knownPins.set(pin.id, pin);
  rememberTrail(pin.id);
  location.hash = `#/pin/${pin.id}`;
}

export { masonry, openPin, pinCard, pinFeed, pinGrid, pinMenu, savedIn, type QuickSave };

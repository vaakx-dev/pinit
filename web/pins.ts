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
  SquareCheck,
  Trash2,
} from "lucide";
import { isUpload, type Page, type Pin } from "../shared/types.ts";
import { $, button, el, icon, routeLink } from "./dom.ts";
import { rememberTrail } from "./header.ts";
import { makeDraggable } from "./folder-actions.ts";
import { attachMenu, openMenu, type MenuItem } from "./menu.ts";
import { openMove, openSave, removeFromFolder } from "./save.ts";
import { canSelect, isSelecting, registerCard, selectedPins, startSelecting, togglePin } from "./selection.ts";
import { reloadLibrary } from "./library.ts";
import { folderPath, imageKey, knownPins, libraryPin, placeLabel, placeRoute } from "./state.ts";
import { toast, toastError } from "./toast.ts";

const COLUMN_WIDTH = 236;
const COLUMN_GAP = 16;
const PRELOAD_MARGIN_PX = 1200;

export interface QuickSave {
  label: string;
  save: (pin: Pin) => Promise<unknown>;
}

const quickSaved = new Set<string>();

async function runQuickSave(pin: Pin, quickSave: QuickSave, saveButton: HTMLButtonElement) {
  saveButton.disabled = true;
  try {
    await quickSave.save(pin);
    quickSaved.add(pin.id);
    showSaved(saveButton);
    toast(`Saved to ${quickSave.label}`);
    await reloadLibrary({ redraw: false });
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

export function pinMenu(pin: Pin, folderId: string | null, quickSave?: QuickSave, saveButton?: HTMLButtonElement): MenuItem[] {
  const items: MenuItem[] = [{ label: "Open", icon: Maximize2, run: () => openPin(pin) }];
  if (quickSave && saveButton && !quickSaved.has(pin.id)) {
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

function pinImage(pin: Pin) {
  const image = el("img", {
    src: pin.image,
    srcset: `${pin.smallImage} 236w, ${pin.image} 474w`,
    sizes: "(max-width: 760px) 50vw, 236px",
    width: pin.width,
    height: pin.height,
    alt: pin.title,
    loading: "lazy",
    decoding: "async",
  });
  image.style.background = pin.color;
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
  if (quickSaved.has(pin.id)) showSaved(save);
  const menu = () => pinMenu(pin, folderId, quickSave, save);
  const more = button(
    "More",
    Ellipsis,
    (event) => {
      event.stopPropagation();
      const box = more.getBoundingClientRect();
      openMenu(menu(), box.left, box.bottom + 4, pin.title);
    },
    { className: "icon-button overlay", iconOnly: true },
  );
  return { node: el("div", { className: "card-buttons" }, folderId ? el("span") : save, more), menu };
}

function savedBadge(pin: Pin) {
  const saved = libraryPin(pin);
  if (!saved?.folderIds.length) return null;
  return el("span", { className: "saved-badge", title: "In your folders" }, icon(Check));
}

export function pinCard(pin: Pin, folderId: string | null = null, quickSave?: QuickSave) {
  const buttons = cardButtons(pin, folderId, quickSave);
  const card = el("figure", { className: "card", tabIndex: 0 }, pinImage(pin), buttons.node);
  card.dataset.pinId = pin.id;
  card.dataset.height = String(pin.height / pin.width + (pin.title ? 0.1 : 0));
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
  attachMenu(card, buttons.menu, () => pin.title);
  makeDraggable(card, () => {
    const group = selectedPins();
    const pins = group.some((selected) => selected.id === pin.id) ? group : [pin];
    return { kind: "pins", pins, fromFolderId: folderId };
  });
  registerCard(card, pin);
  return card;
}

const columnCount = (width: number) =>
  Math.max(2, Math.floor((width + COLUMN_GAP) / (COLUMN_WIDTH + COLUMN_GAP)));

export function masonry() {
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

  layout(columnCount($("view").clientWidth));
  new ResizeObserver(([entry]) => {
    const count = columnCount(entry?.contentRect.width ?? 0);
    if (count !== columns.length) layout(count);
  }).observe(node);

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

export function pinGrid(pins: Pin[], folderId: string | null = null) {
  const grid = masonry();
  grid.add(pins.map((pin) => pinCard(pin, folderId)));
  return grid.node;
}

interface FeedOptions {
  hide?: Pin[];
  quickSave?: QuickSave;
}

export function pinFeed(load: (bookmark: string | null) => Promise<Page>, { hide = [], quickSave }: FeedOptions = {}) {
  const grid = masonry();
  const status = el("div", { className: "status", textContent: "Loading…" });
  const shown = new Set(hide.map(imageKey));
  let bookmark: string | null = null;
  let loading = false;
  let done = false;

  const observer = new IntersectionObserver((entries) => entries[0]?.isIntersecting && loadMore(), {
    rootMargin: `${PRELOAD_MARGIN_PX}px`,
  });
  const nearBottom = () => status.getBoundingClientRect().top < innerHeight + PRELOAD_MARGIN_PX;

  async function loadMore() {
    if (loading || done) return;
    loading = true;
    try {
      const page = await load(bookmark);
      const fresh = page.pins.filter((pin) => {
        const key = imageKey(pin);
        if (shown.has(key)) return false;
        shown.add(key);
        return true;
      });
      grid.add(fresh.map((pin) => pinCard(pin, null, quickSave)));
      bookmark = page.bookmark;
      done = !bookmark;
      status.textContent = done ? (grid.size ? "" : "Nothing here.") : "Loading…";
    } catch (error) {
      status.textContent = error instanceof Error ? error.message : String(error);
      done = true;
    }
    loading = false;
    if (done) observer.disconnect();
    else if (status.isConnected && nearBottom()) loadMore();
  }

  observer.observe(status);
  return el("div", {}, grid.node, status);
}

export function savedIn(pin: Pin) {
  const saved = libraryPin(pin);
  if (!saved || (!saved.folderIds.length && !saved.places.length)) return [];
  const chips = [
    ...saved.places.map((place) => routeLink(placeRoute(place), { className: "chip" }, icon(LayoutGrid), placeLabel(place))),
    ...saved.folderIds.map((id) => routeLink(`folder/${id}`, { className: "chip" }, icon(Folder), folderPath(id))),
  ];
  return [el("div", { className: "saved-in" }, el("h3", { textContent: "Saved in" }), el("div", { className: "chips" }, ...chips))];
}

export function openPin(pin: Pin) {
  knownPins.set(pin.id, pin);
  rememberTrail(pin.id);
  location.hash = `#/pin/${pin.id}`;
}

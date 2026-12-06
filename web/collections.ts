import { ArrowDown, ArrowUp, Folder, LayoutGrid, Layers, type IconNode } from "lucide";
import type { Board, Folder as FolderModel, Pin } from "../shared/types.ts";
import { button, el, icon, routeLink } from "./dom.ts";
import { folderMenu, makeDraggable, makeDropTarget } from "./folder-actions.ts";
import { orderedFolders, reorderFolder } from "./library.ts";
import { attachMenu, type MenuItem } from "./menu.ts";
import { boardMenu } from "./sidebar.ts";
import {
  boardPinCount,
  boardPreviewPins,
  childFolders,
  folderTreeCount,
  plural,
  previewPins,
  sectionPins,
} from "./state.ts";

interface CollectionCard {
  route: string;
  name: string;
  count: number;
  pins: Pin[];
  kind: IconNode;
  menu?: () => MenuItem[];
}

interface FolderCardOptions {
  reordering?: boolean;
}

function mosaic(pins: Pin[], kind: IconNode) {
  if (!pins.length) return el("div", { className: "mosaic empty" }, icon(kind));
  const images = pins.map((pin) => {
    const image = el("img", { src: pin.smallImage, alt: "", loading: "lazy", decoding: "async" });
    image.style.background = pin.color;
    return image;
  });
  return el("div", { className: `mosaic count-${pins.length}` }, ...images);
}

function collectionCard({ route, name, count, pins, kind, menu }: CollectionCard) {
  const card = routeLink(
    route,
    { className: "collection" },
    mosaic(pins, kind),
    el("span", { className: "collection-name" }, icon(kind), el("span", { className: "name", textContent: name })),
    el("span", { className: "collection-count", textContent: plural(count, "pin") }),
  );
  if (menu) attachMenu(card, menu, () => name);
  return card;
}

function reorderControls(parentId: string | null, siblings: FolderModel[], folder: FolderModel, index: number) {
  const up = button(
    `Move ${folder.name} earlier`,
    ArrowUp,
    (event) => {
      event.preventDefault();
      event.stopPropagation();
      reorderFolder(parentId, siblings, folder.id, "up");
    },
    { className: "icon-button small", iconOnly: true },
  );
  up.disabled = index === 0;

  const down = button(
    `Move ${folder.name} later`,
    ArrowDown,
    (event) => {
      event.preventDefault();
      event.stopPropagation();
      reorderFolder(parentId, siblings, folder.id, "down");
    },
    { className: "icon-button small", iconOnly: true },
  );
  down.disabled = index === siblings.length - 1;

  return el("div", { className: "reorder-controls" }, up, down);
}

function folderCards(parentId: string | null, { reordering = false }: FolderCardOptions = {}) {
  const siblings = orderedFolders(parentId, childFolders(parentId));
  return siblings.map((folder, index) => {
    const card = collectionCard({
      route: `folder/${folder.id}`,
      name: folder.name,
      count: folderTreeCount(folder.id),
      pins: previewPins(folder.id),
      kind: Folder,
      menu: () => folderMenu(folder.id),
    });
    if (reordering && siblings.length > 1) {
      card.append(reorderControls(parentId, siblings, folder, index));
    }
    makeDraggable(card, () => ({ kind: "folder", id: folder.id }));
    makeDropTarget(card, folder.id);
    return card;
  });
}

const boardCards = (boards: Board[]) =>
  boards.map((board) =>
    collectionCard({
      route: `board/${board.id}`,
      name: board.name,
      count: boardPinCount(board),
      pins: boardPreviewPins(board),
      kind: LayoutGrid,
      menu: () => boardMenu(board),
    }),
  );

const sectionCards = (board: Board) =>
  board.sections.map((section) =>
    collectionCard({
      route: `section/${board.id}/${section.id}`,
      name: section.title,
      count: sectionPins(section.id).length,
      pins: sectionPins(section.id).slice(0, 3),
      kind: Layers,
    }),
  );

function collectionRow(title: string, cards: HTMLElement[]) {
  if (!cards.length) return [];
  return [el("section", { className: "collections" }, el("h2", { textContent: title }), el("div", { className: "collection-grid" }, ...cards))];
}

export { boardCards, collectionRow, folderCards, sectionCards };

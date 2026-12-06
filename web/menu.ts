import type { IconNode } from "lucide";
import { $, el, icon } from "./dom.ts";
import { toastError } from "./toast.ts";

export interface MenuItem {
  label: string;
  icon: IconNode;
  run: () => unknown;
  danger?: boolean;
}

const LONG_PRESS_MS = 500;
const MOVE_TOLERANCE_PX = 10;
const EDGE_GAP_PX = 8;

const RELEASE_CLICK_MS = 400;

const sheetLayout = matchMedia("(max-width: 760px), (pointer: coarse)");
let ignoreClicksUntil = 0;

function menuItem(item: MenuItem, dialog: HTMLDialogElement) {
  const node = el(
    "button",
    { className: item.danger ? "menu-item danger" : "menu-item", type: "button", role: "menuitem" },
    icon(item.icon),
    el("span", { textContent: item.label }),
  );
  node.addEventListener("click", async () => {
    dialog.close();
    try {
      await item.run();
    } catch (error) {
      toastError(error);
    }
  });
  return node;
}

export function openMenu(items: MenuItem[], x: number, y: number, title = "") {
  const dialog = $<HTMLDialogElement>("menu");
  const header = title ? [el("p", { className: "menu-title", textContent: title })] : [];
  dialog.replaceChildren(...header, ...items.map((item) => menuItem(item, dialog)));
  dialog.classList.toggle("sheet", sheetLayout.matches);
  dialog.style.left = "0px";
  dialog.style.top = "0px";
  if (dialog.open) dialog.close();
  dialog.showModal();
  if (sheetLayout.matches) return;
  const { width, height } = dialog.getBoundingClientRect();
  dialog.style.left = `${Math.max(EDGE_GAP_PX, Math.min(x, innerWidth - width - EDGE_GAP_PX))}px`;
  dialog.style.top = `${Math.max(EDGE_GAP_PX, Math.min(y, innerHeight - height - EDGE_GAP_PX))}px`;
}

const isReleaseClick = () => Date.now() < ignoreClicksUntil;

export function attachMenu(node: HTMLElement, items: () => MenuItem[], title: () => string = () => "") {
  let pressTimer: ReturnType<typeof setTimeout> | undefined;
  let start = { x: 0, y: 0 };
  let longPressed = false;
  let touching = false;
  const cancelPress = () => {
    touching = false;
    clearTimeout(pressTimer);
  };

  node.addEventListener("contextmenu", (event) => {
    event.preventDefault();
    event.stopPropagation();
    if (touching || longPressed) return;
    openMenu(items(), event.clientX, event.clientY, title());
  });
  node.addEventListener("pointerdown", (event) => {
    longPressed = false;
    if (event.pointerType === "mouse") return;
    touching = true;
    start = { x: event.clientX, y: event.clientY };
    pressTimer = setTimeout(() => {
      longPressed = true;
      navigator.vibrate?.(10);
      openMenu(items(), start.x, start.y, title());
    }, LONG_PRESS_MS);
  });
  node.addEventListener("pointermove", (event) => {
    if (Math.hypot(event.clientX - start.x, event.clientY - start.y) > MOVE_TOLERANCE_PX) cancelPress();
  });
  node.addEventListener("pointerup", () => {
    cancelPress();
    if (longPressed) ignoreClicksUntil = Date.now() + RELEASE_CLICK_MS;
  });
  node.addEventListener("pointercancel", cancelPress);
  node.addEventListener(
    "click",
    (event) => {
      if (!isReleaseClick()) return;
      event.preventDefault();
      event.stopImmediatePropagation();
    },
    { capture: true },
  );
}

export function setUpMenu() {
  const dialog = $<HTMLDialogElement>("menu");
  const closeOnBackdrop = (event: MouseEvent) => {
    if (event.target !== dialog || isReleaseClick()) return;
    event.preventDefault();
    dialog.close();
  };
  dialog.addEventListener("click", closeOnBackdrop);
  dialog.addEventListener("contextmenu", closeOnBackdrop);
}

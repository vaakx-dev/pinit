import type { IconNode } from "lucide";
import { $, el, icon } from "./dom.ts";
import { toastError } from "./toast.ts";

interface MenuItem {
  label: string;
  icon: IconNode;
  run: () => unknown;
  danger?: boolean;
}

const LONG_PRESS_MS = 500;
const MOVE_TOLERANCE_PX = 10;
const EDGE_GAP_PX = 8;
const RELEASE_CLICK_MS = 400;
const DISMISS_DISTANCE_PX = 80;
const DISMISS_VELOCITY = 0.55;

const sheetLayout = matchMedia("(max-width: 768px), (pointer: coarse)");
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

function openMenu(items: MenuItem[], x: number, y: number, title = "") {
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

function isAtScrollTop(target: EventTarget | null, boundary: HTMLElement) {
  let node = target instanceof HTMLElement ? target : null;
  while (node && node !== boundary) {
    if (node.scrollTop > 0) return false;
    node = node.parentElement;
  }
  return boundary.scrollTop <= 0;
}

function attachSwipeDismiss(dialog: HTMLDialogElement) {
  let startY = 0;
  let startTime = 0;
  let deltaY = 0;
  let dragging = false;

  const resetTransform = () => {
    dialog.style.transition = "";
    dialog.style.transform = "";
  };

  dialog.addEventListener("pointerdown", (event) => {
    if (!sheetLayout.matches || event.pointerType === "mouse") return;
    if (event.target === dialog || !isAtScrollTop(event.target, dialog)) return;
    startY = event.clientY;
    startTime = Date.now();
    deltaY = 0;
    dragging = true;
    dialog.style.transition = "none";
  });

  dialog.addEventListener("pointermove", (event) => {
    if (!dragging) return;
    const dy = event.clientY - startY;
    if (dy <= 0) {
      deltaY = 0;
      dialog.style.transform = "";
      return;
    }
    deltaY = dy;
    dialog.style.transform = `translateY(${dy}px)`;
  });

  const finishDrag = () => {
    if (!dragging) return;
    dragging = false;
    const elapsed = Math.max(1, Date.now() - startTime);
    const velocity = deltaY / elapsed;
    if (deltaY > DISMISS_DISTANCE_PX || (deltaY > 28 && velocity > DISMISS_VELOCITY)) {
      dialog.style.transition = "transform 0.16s ease-out";
      dialog.style.transform = "translateY(100%)";
      setTimeout(() => {
        dialog.close();
        resetTransform();
      }, 150);
    } else {
      dialog.style.transition = "transform 0.18s ease-out";
      dialog.style.transform = "";
      setTimeout(resetTransform, 180);
    }
    deltaY = 0;
  };

  dialog.addEventListener("pointerup", finishDrag);
  dialog.addEventListener("pointercancel", finishDrag);
  dialog.addEventListener("close", resetTransform);
}

function attachMenu(node: HTMLElement, items: () => MenuItem[], title: () => string = () => "") {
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

function setUpMenu() {
  const dialog = $<HTMLDialogElement>("menu");
  const closeOnBackdrop = (event: MouseEvent) => {
    if (event.target !== dialog || isReleaseClick()) return;
    event.preventDefault();
    dialog.close();
  };
  dialog.addEventListener("click", closeOnBackdrop);
  dialog.addEventListener("contextmenu", closeOnBackdrop);
  attachSwipeDismiss(dialog);
}

export { attachMenu, attachSwipeDismiss, openMenu, setUpMenu };
export type { MenuItem };

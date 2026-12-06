import { Bookmark, ExternalLink, Pin as PinIcon, RefreshCw, X } from "lucide";
import { isUpload, type Page, type Pin } from "../shared/types.ts";
import { loginPrompt } from "./account.ts";
import { api, query } from "./api.ts";
import { $, button, el, icon } from "./dom.ts";
import { setHeader, trailFor } from "./header.ts";
import { pinFeed, pinMenu, savedIn } from "./pins.ts";
import { openSave } from "./save.ts";
import { setSelectionActions } from "./selection.ts";
import { knownPins, state, view } from "./state.ts";

const CRUMB_LENGTH = 32;
const MIN_SCALE = 1;
const MAX_SCALE = 5;
const DOUBLE_TAP_SCALE = 2.5;
const DOUBLE_TAP_MS = 300;
const SWIPE_DISMISS_PX = 100;

interface Point {
  x: number;
  y: number;
}

let refreshSaved = () => {};

function refreshSavedIn() {
  refreshSaved();
}

const crumbLabel = (pin: Pin) =>
  pin.title.length > CRUMB_LENGTH ? `${pin.title.slice(0, CRUMB_LENGTH).trim()}…` : pin.title || "Pin";

const clamp = (value: number, min: number, max: number) => Math.max(min, Math.min(max, value));

function pointerDistance(a: Point, b: Point) {
  return Math.hypot(a.x - b.x, a.y - b.y);
}

function pointerMidpoint(a: Point, b: Point): Point {
  return { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 };
}

function openLightbox(pin: Pin) {
  const image = el("img", {
    src: pin.originalImage || pin.largeImage,
    alt: pin.title,
    draggable: false,
  });
  const stage = el("div", { className: "lightbox-stage" }, image);
  Object.assign(stage.style, {
    display: "flex",
    alignItems: "center",
    justifyContent: "center",
    width: "100%",
    height: "100%",
    touchAction: "none",
  });
  const closeBtn = button("Close", X, () => dismiss(), { className: "icon-button lightbox-close", iconOnly: true });
  const overlay = el("div", { className: "lightbox", role: "dialog", ariaModal: "true", ariaLabel: pin.title || "Image viewer" }, stage, closeBtn);

  let scale = 1;
  let tx = 0;
  let ty = 0;
  let swipeY = 0;
  let lastTapTime = 0;
  let dragging = false;
  let dragStart: Point = { x: 0, y: 0 };
  let originStart: Point = { x: 0, y: 0 };
  let moved = false;
  let pinchStartDist = 0;
  let pinchStartScale = 1;
  const pointers = new Map<number, Point>();

  function applyTransform(animate = false) {
    image.style.transition = animate ? "transform 160ms ease" : "none";
    const yOffset = scale === 1 ? swipeY : ty;
    image.style.transform = `translate3d(${tx}px, ${yOffset}px, 0) scale(${scale})`;
    overlay.style.setProperty("--lightbox-opacity", String(scale === 1 ? clamp(1 - Math.abs(swipeY) / 360, 0.25, 1) : 1));
    stage.style.cursor = scale > 1 ? (dragging ? "grabbing" : "grab") : "zoom-in";
  }

  function resetZoom(animate = true) {
    scale = 1;
    tx = 0;
    ty = 0;
    swipeY = 0;
    applyTransform(animate);
  }

  function zoomTo(nextScale: number, focus?: Point, animate = false) {
    const clamped = clamp(nextScale, MIN_SCALE, MAX_SCALE);
    if (clamped <= MIN_SCALE) {
      resetZoom(animate);
      return;
    }
    if (focus) {
      const rect = stage.getBoundingClientRect();
      const cx = focus.x - (rect.left + rect.width / 2);
      const cy = focus.y - (rect.top + rect.height / 2);
      const ratio = clamped / scale;
      tx = cx - (cx - tx) * ratio;
      ty = cy - (cy - ty) * ratio;
    }
    scale = clamped;
    swipeY = 0;
    applyTransform(animate);
  }

  function toggleDoubleZoom(point: Point) {
    if (scale > MIN_SCALE) resetZoom(true);
    else zoomTo(DOUBLE_TAP_SCALE, point, true);
  }

  function onKeyDown(event: KeyboardEvent) {
    if (event.key === "Escape") dismiss();
  }

  function dismiss() {
    document.removeEventListener("keydown", onKeyDown);
    overlay.remove();
  }

  stage.addEventListener("wheel", (event) => {
    event.preventDefault();
    const factor = event.deltaY < 0 ? 1.18 : 1 / 1.18;
    zoomTo(scale * factor, { x: event.clientX, y: event.clientY });
  }, { passive: false });

  stage.addEventListener("dblclick", (event) => {
    event.preventDefault();
    toggleDoubleZoom({ x: event.clientX, y: event.clientY });
  });

  stage.addEventListener("pointerdown", (event) => {
    if (event.button !== 0 && event.pointerType === "mouse") return;
    stage.setPointerCapture(event.pointerId);
    const point = { x: event.clientX, y: event.clientY };
    pointers.set(event.pointerId, point);
    moved = false;

    if (pointers.size === 2) {
      const [first, second] = [...pointers.values()];
      pinchStartDist = pointerDistance(first!, second!);
      pinchStartScale = scale;
      dragging = false;
      return;
    }

    if (event.pointerType !== "mouse") {
      const now = Date.now();
      if (now - lastTapTime < DOUBLE_TAP_MS) {
        lastTapTime = 0;
        toggleDoubleZoom(point);
        return;
      }
      lastTapTime = now;
    }

    dragging = true;
    dragStart = point;
    originStart = { x: tx, y: ty };
  });

  stage.addEventListener("pointermove", (event) => {
    if (!pointers.has(event.pointerId)) return;
    const point = { x: event.clientX, y: event.clientY };
    pointers.set(event.pointerId, point);

    if (pointers.size === 2) {
      const [first, second] = [...pointers.values()];
      const dist = pointerDistance(first!, second!);
      if (pinchStartDist > 0) {
        moved = true;
        zoomTo(pinchStartScale * (dist / pinchStartDist), pointerMidpoint(first!, second!));
      }
      return;
    }

    if (!dragging) return;
    const dx = point.x - dragStart.x;
    const dy = point.y - dragStart.y;
    if (Math.hypot(dx, dy) > 4) moved = true;

    if (scale > MIN_SCALE) {
      tx = originStart.x + dx;
      ty = originStart.y + dy;
      applyTransform();
    } else if (dy > 0) {
      swipeY = dy;
      applyTransform();
    }
  });

  function endPointer(event: PointerEvent) {
    pointers.delete(event.pointerId);
    if (pointers.size < 2) pinchStartDist = 0;
    if (pointers.size === 0) {
      const shouldDismiss = scale === MIN_SCALE && swipeY > SWIPE_DISMISS_PX;
      const backdropTap = !moved && event.target === stage && scale === MIN_SCALE;
      dragging = false;
      if (shouldDismiss || backdropTap) {
        dismiss();
      } else if (swipeY !== 0) {
        swipeY = 0;
        applyTransform(true);
      } else {
        applyTransform();
      }
    }
  }

  stage.addEventListener("pointerup", endPointer);
  stage.addEventListener("pointercancel", endPointer);
  document.addEventListener("keydown", onKeyDown);

  document.body.append(overlay);
  applyTransform();
  closeBtn.focus();
}

function pinSkeleton() {
  const media = el("div", { className: "pin-skeleton" });
  media.style.minHeight = "420px";
  const title = el("div", { className: "pin-skeleton" });
  title.style.minHeight = "32px";
  const subtitle = el("div", { className: "pin-skeleton" });
  subtitle.style.minHeight = "20px";
  subtitle.style.width = "60%";
  const action = el("div", { className: "pin-skeleton" });
  action.style.minHeight = "40px";
  action.style.width = "140px";
  return el(
    "div",
    { className: "pin-main", ariaBusy: "true", ariaLabel: "Loading pin" },
    el("div", { className: "pin-image" }, media),
    el("div", { className: "pin-info" }, title, subtitle, action),
  );
}

async function findPin(id: string) {
  const known = knownPins.get(id) ?? state.library.pins[id];
  if (known) return known;
  const fetched = await api<Pin>(`/api/pins/${id}`);
  knownPins.set(id, fetched);
  return fetched;
}

function pinDetails(pin: Pin) {
  const info = el("div", { className: "pin-info" }, el("h2", { textContent: pin.title || "Untitled pin" }));
  if (pin.link) {
    const site = pin.link.replace(/^https?:\/\/(www\.)?/, "").split("/")[0] ?? pin.link;
    info.append(el("a", { className: "site-link", href: pin.link, target: "_blank", rel: "noopener" }, icon(ExternalLink), site));
  }
  const actions = el("div", { className: "pin-actions" }, button("Save", Bookmark, () => openSave([pin]), { className: "button" }));
  if (!isUpload(pin)) {
    actions.append(
      el(
        "a",
        {
          className: "button secondary",
          href: `https://www.pinterest.com/pin/${pin.id}/`,
          target: "_blank",
          rel: "noopener",
        },
        icon(PinIcon),
        el("span", { textContent: "Pinterest" }),
      ),
    );
  }
  const savedSlot = el("div", { className: "saved-in-slot" }, ...savedIn(pin));
  refreshSaved = () => savedSlot.replaceChildren(...savedIn(pin));
  info.append(actions, savedSlot);

  const image = el("img", {
    src: pin.largeImage,
    alt: pin.title,
    width: pin.width,
    height: pin.height,
    fetchPriority: "high",
    tabIndex: 0,
    role: "button",
    ariaLabel: "Open full-size image",
  });
  image.style.background = pin.color;
  image.style.aspectRatio = `${pin.width} / ${pin.height}`;
  image.style.cursor = "zoom-in";
  const markLoaded = () => image.classList.add("loaded");
  image.addEventListener("load", markLoaded, { once: true });
  image.addEventListener("error", markLoaded, { once: true });
  if (image.complete && image.naturalWidth > 0) markLoaded();
  image.addEventListener("click", () => openLightbox(pin));
  image.addEventListener("keydown", (event) => {
    if (event.key !== "Enter" && event.key !== " ") return;
    event.preventDefault();
    openLightbox(pin);
  });

  return el("div", { className: "pin-main" }, el("div", { className: "pin-image" }, image), info);
}

function moreLikeThis(pin: Pin) {
  const results = pinFeed((bookmark) => api<Page>(`/api/pins/${pin.id}/related${query({ bookmark })}`), {
    emptyText: "No similar pins found.",
    authFallback: () =>
      el(
        "div",
        { className: "empty-state" },
        el("p", { textContent: "Log in to Pinterest in Firefox to see similar pins." }),
        loginPrompt(),
      ),
  });
  return el("section", {}, el("h2", { className: "group-title", textContent: "More like this" }), results);
}

async function showPin(id: string) {
  const token = view.token;
  const trail = trailFor(id);
  setSelectionActions([{ label: "Save", icon: Bookmark, run: async (pins) => openSave(pins) }]);
  setHeader({ crumbs: [...trail, { label: "Pin" }] });

  const cached = knownPins.get(id) ?? state.library.pins[id];
  const skeleton = cached ? null : pinSkeleton();
  if (skeleton) $("view").append(skeleton);

  try {
    const pin = await findPin(id);
    if (token !== view.token) return;
    skeleton?.remove();
    setHeader({ crumbs: [...trail, { label: crumbLabel(pin) }], menu: () => pinMenu(pin, null).slice(1) });
    $("view").append(pinDetails(pin));
    if (!isUpload(pin)) $("view").append(moreLikeThis(pin));
  } catch (error) {
    if (token !== view.token) return;
    skeleton?.remove();
    const message = error instanceof Error ? error.message : String(error);
    $("view").append(
      el(
        "div",
        { className: "feed-error", role: "alert" },
        el("p", { textContent: message }),
        button("Retry", RefreshCw, () => {
          $("view").replaceChildren();
          showPin(id);
        }, { className: "button secondary" }),
      ),
    );
  }
}

export { refreshSavedIn, showPin };

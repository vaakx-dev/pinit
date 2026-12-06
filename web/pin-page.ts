import { Bookmark, ExternalLink } from "lucide";
import { isUpload, type Page, type Pin } from "../shared/types.ts";
import { api, query } from "./api.ts";
import { $, button, el, icon } from "./dom.ts";
import { setHeader, trailFor } from "./header.ts";
import { pinFeed, pinMenu, savedIn } from "./pins.ts";
import { openSave } from "./save.ts";
import { setSelectionActions } from "./selection.ts";
import { knownPins, state, view } from "./state.ts";

const CRUMB_LENGTH = 32;

let refreshSaved = () => {};

export const refreshSavedIn = () => refreshSaved();

const crumbLabel = (pin: Pin) =>
  pin.title.length > CRUMB_LENGTH ? `${pin.title.slice(0, CRUMB_LENGTH).trim()}…` : pin.title || "Pin";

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
  const savedSlot = el("div", { className: "saved-in-slot" }, ...savedIn(pin));
  refreshSaved = () => savedSlot.replaceChildren(...savedIn(pin));
  info.append(button("Save", Bookmark, () => openSave([pin]), { className: "button" }), savedSlot);
  const image = el("img", { src: pin.largeImage, alt: pin.title, width: pin.width, height: pin.height });
  image.style.background = pin.color;
  return el("div", { className: "pin-main" }, el("div", { className: "pin-image" }, image), info);
}

function moreLikeThis(pin: Pin) {
  const results = state.me.loggedIn
    ? pinFeed((bookmark) => api<Page>(`/api/pins/${pin.id}/related${query({ bookmark })}`))
    : el("p", { className: "empty-note", textContent: "Log in to Pinterest in Firefox to see similar pins." });
  return el("section", {}, el("h2", { className: "group-title", textContent: "More like this" }), results);
}

export async function showPin(id: string) {
  const token = view.token;
  const trail = trailFor(id);
  setSelectionActions([{ label: "Save", icon: Bookmark, run: async (pins) => openSave(pins) }]);
  setHeader({ crumbs: [...trail, { label: "Pin" }] });
  try {
    const pin = await findPin(id);
    if (token !== view.token) return;
    setHeader({ crumbs: [...trail, { label: crumbLabel(pin) }], menu: () => pinMenu(pin, null).slice(1) });
    $("view").append(pinDetails(pin));
    if (!isUpload(pin)) $("view").append(moreLikeThis(pin));
  } catch (error) {
    $("view").append(el("p", { className: "status", textContent: error instanceof Error ? error.message : String(error) }));
  }
}

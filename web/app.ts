import { Folder, House, LayoutGrid, Search, Settings } from "lucide";
import type { Me, SyncStatus } from "../shared/types.ts";
import { renderAccount, renderMobileStatus } from "./account.ts";
import { api } from "./api.ts";
import { installCrashBoundary } from "./diagnostics.ts";
import { $, el, icon } from "./dom.ts";
import { onLibraryChange, reloadLibrary, watchSync } from "./library.ts";
import { attachSwipeDismiss, setUpMenu } from "./menu.ts";
import { isRemoteView, redraw, startNavigation } from "./navigation.ts";
import { openPalette, setUpPalette } from "./palette.ts";
import { setUpPhone } from "./phone.ts";
import { refreshSavedIn } from "./pin-page.ts";
import { initPreferences } from "./preferences.ts";
import { isSelecting, stopSelecting } from "./selection.ts";
import { clearSettingsSearch, exitSettings } from "./settings.ts";
import { renderSidebar, renderSyncIndicator, setUpSidebar } from "./sidebar.ts";
import { onSyncChange, onThisPc, setSync, state } from "./state.ts";
import { dismissTopToast } from "./toast.ts";
import { checkUpdatesQuietly, hasAvailableUpdate, onUpdateChange } from "./updates.ts";
import { currentView, route } from "./views.ts";

type SearchScope = "search" | "mine";

const TAB_ICONS = { feed: House, search: Search, folders: Folder, boards: LayoutGrid };
const SKELETON_HEIGHTS = [240, 180, 290, 210, 260, 190, 230, 270];

let searchScope: SearchScope = "search";

function updateSettingsBadge() {
  const node = document.getElementById("settings-button");
  if (!node) return;
  const available = hasAvailableUpdate();
  const label = available ? "Settings (update available)" : "Settings";
  node.title = label;
  node.ariaLabel = label;
  let dot = node.querySelector<HTMLElement>(".update-dot");
  if (available) {
    if (!dot) {
      dot = el("span", { className: "update-dot", ariaLabel: "Update available" });
      node.append(dot);
    }
  } else {
    dot?.remove();
  }
}

function setUpChrome() {
  $("home-link").prepend(icon(House));
  $("settings-button").replaceChildren(icon(Settings));
  for (const tab of $("tabs").querySelectorAll<HTMLElement>("[data-tab]")) {
    tab.prepend(icon(TAB_ICONS[tab.dataset.tab as keyof typeof TAB_ICONS]));
  }
  if (!onThisPc) $("phone-button").hidden = true;
}

function applySearchScope(scope: SearchScope) {
  searchScope = scope;
  const input = $<HTMLInputElement>("search-input");
  const toggle = $<HTMLButtonElement>("search-scope");
  const mine = scope === "mine";
  input.placeholder = mine ? "Search your pins…" : "Search Pinterest…";
  input.ariaLabel = mine ? "Search your pins" : "Search Pinterest";
  toggle.textContent = mine ? "Yours" : "All";
  toggle.title = mine ? "Searching your saved pins (click to search Pinterest)" : "Searching Pinterest (click to search your pins)";
  toggle.setAttribute("aria-pressed", String(mine));
}

function syncSearchScopeFromRoute() {
  const hash = location.hash.slice(2);
  if (hash.startsWith("mine")) applySearchScope("mine");
  else if (hash.startsWith("search")) applySearchScope("search");
}

function setUpSearch() {
  const form = $("search-form");
  const input = $<HTMLInputElement>("search-input");
  const toggle = $<HTMLButtonElement>("search-scope");
  form.prepend(icon(Search));
  applySearchScope(location.hash.slice(2).startsWith("mine") ? "mine" : "search");

  toggle.addEventListener("click", () => {
    const next: SearchScope = searchScope === "mine" ? "search" : "mine";
    applySearchScope(next);
    const text = input.value.trim();
    if (text) location.hash = `#/${next}/${encodeURIComponent(text)}`;
    else if (next === "mine") location.hash = "#/mine";
    input.focus();
  });

  form.addEventListener("submit", (event) => {
    event.preventDefault();
    const text = input.value.trim();
    if (text) location.hash = `#/${searchScope}/${encodeURIComponent(text)}`;
    else if (searchScope === "mine") location.hash = "#/mine";
  });

  window.addEventListener("hashchange", syncSearchScopeFromRoute);
}

function isTypingTarget(target: EventTarget | null) {
  if (!(target instanceof HTMLElement)) return false;
  return target.matches("input, textarea, select") || target.isContentEditable;
}

function setUpDialogs() {
  for (const dialog of document.querySelectorAll<HTMLDialogElement>("dialog:not(#menu)")) {
    dialog.addEventListener("click", (event) => {
      if (event.target === dialog) dialog.close();
    });
  }
  attachSwipeDismiss($<HTMLDialogElement>("picker-dialog"));
  document.addEventListener("keydown", (event) => {
    if (event.isComposing) return;
    const mod = event.ctrlKey || event.metaKey;
    if (mod && event.key.toLowerCase() === "k") {
      event.preventDefault();
      openPalette();
      return;
    }
    if (mod && event.key === ",") {
      event.preventDefault();
      location.hash = "#/settings";
      return;
    }
    if (event.key === "/" && !mod && !event.altKey && !isTypingTarget(event.target) && !document.querySelector("dialog[open]")) {
      event.preventDefault();
      const input = document.getElementById("search-input") as HTMLInputElement | null;
      if (input && input.offsetParent) input.focus();
      else location.hash = "#/search";
      return;
    }
    if (event.key !== "Escape") return;
    const openDialogs = [...document.querySelectorAll<HTMLDialogElement>("dialog[open]")];
    if (openDialogs.length) {
      event.preventDefault();
      openDialogs.at(-1)?.close();
      return;
    }
    if (clearSettingsSearch()) {
      event.preventDefault();
      return;
    }
    if (isSelecting()) {
      event.preventDefault();
      stopSelecting();
      return;
    }
    if (currentView() === "settings") {
      event.preventDefault();
      exitSettings();
      return;
    }
    if (currentView() === "pin") {
      event.preventDefault();
      history.back();
      return;
    }
    if (dismissTopToast()) event.preventDefault();
  });
}

function showBootSkeleton() {
  const cards = SKELETON_HEIGHTS.map((height) => {
    const card = el("div", { className: "pin-skeleton" });
    card.style.height = `${height}px`;
    return card;
  });
  $("view").replaceChildren(el("div", { className: "boot-skeleton", ariaHidden: "true" }, ...cards));
}

function registerServiceWorker() {
  if (!("serviceWorker" in navigator)) return;
  navigator.serviceWorker.register("./sw.js").catch(() => {});
}

async function boot() {
  installCrashBoundary();
  initPreferences();
  document.body.dataset.booting = "true";
  setUpChrome();
  setUpSearch();
  setUpSidebar();
  setUpMenu();
  setUpPhone();
  setUpPalette();
  setUpDialogs();
  registerServiceWorker();
  showBootSkeleton();

  const renderer = { render: route, currentType: currentView };
  let booted = false;

  onLibraryChange((dataChanged) => {
    if (!booted) return;
    renderSidebar();
    if (!dataChanged || isSelecting()) return;
    if (currentView() === "pin") refreshSavedIn();
    else if (!isRemoteView(currentView())) redraw(renderer);
  });

  onSyncChange(() => {
    if (!booted) return;
    renderSyncIndicator();
    renderMobileStatus();
  });

  onUpdateChange(() => {
    if (!booted) return;
    updateSettingsBadge();
    renderMobileStatus();
  });

  startNavigation(renderer);

  const [me, , sync] = await Promise.all([
    api<Me>("/api/me").catch((): Me => ({ loggedIn: false })),
    reloadLibrary({ redraw: false }).catch(() => {}),
    api<SyncStatus>("/api/sync").catch(() => state.sync),
  ]);

  state.me = me;
  if (sync) setSync(sync);
  booted = true;
  delete document.body.dataset.booting;

  renderAccount();
  renderSidebar();
  route();
  void checkUpdatesQuietly();
  await watchSync();
}

void boot();

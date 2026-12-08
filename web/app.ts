import { Folder, House, LayoutGrid, Search } from "lucide";
import type { Me, SyncStatus } from "../shared/types.ts";
import { renderAccount, renderMobileStatus } from "./account.ts";
import { api } from "./api.ts";
import { $, el, icon } from "./dom.ts";
import { onLibraryChange, reloadLibrary, watchSync } from "./library.ts";
import { attachSwipeDismiss, setUpMenu } from "./menu.ts";
import { isRemoteView, redraw, startNavigation } from "./navigation.ts";
import { setUpPhone } from "./phone.ts";
import { refreshSavedIn } from "./pin-page.ts";
import { isSelecting, stopSelecting } from "./selection.ts";
import { renderSidebar, renderSyncIndicator, setUpSidebar } from "./sidebar.ts";
import { onSyncChange, onThisPc, setSync, state } from "./state.ts";
import { checkUpdatesQuietly, onUpdateChange, setUpUpdates } from "./updates.ts";
import { currentView, route } from "./views.ts";

type SearchScope = "search" | "mine";

const TAB_ICONS = { feed: House, search: Search, folders: Folder, boards: LayoutGrid };
const SKELETON_HEIGHTS = [240, 180, 290, 210, 260, 190, 230, 270];

let searchScope: SearchScope = "search";

function setUpChrome() {
  $("home-link").prepend(icon(House));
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

function setUpDialogs() {
  for (const dialog of document.querySelectorAll<HTMLDialogElement>("dialog:not(#menu)")) {
    dialog.addEventListener("click", (event) => {
      if (event.target === dialog) dialog.close();
    });
  }
  attachSwipeDismiss($<HTMLDialogElement>("picker-dialog"));
  document.addEventListener("keydown", (event) => {
    if (event.key === "Escape" && isSelecting() && !document.querySelector("dialog[open]")) stopSelecting();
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
  document.body.dataset.booting = "true";
  setUpChrome();
  setUpSearch();
  setUpSidebar();
  setUpMenu();
  setUpPhone();
  setUpUpdates();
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

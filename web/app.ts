import { Folder, House, LayoutGrid, Search } from "lucide";
import type { Me } from "../shared/types.ts";
import { renderAccount } from "./account.ts";
import { api } from "./api.ts";
import { $, icon } from "./dom.ts";
import { onLibraryChange, reloadLibrary, watchSync } from "./library.ts";
import { setUpMenu } from "./menu.ts";
import { isRemoteView, redraw, startNavigation } from "./navigation.ts";
import { setUpPhone } from "./phone.ts";
import { isSelecting, stopSelecting } from "./selection.ts";
import { renderSidebar, setUpSidebar } from "./sidebar.ts";
import { onThisPc, state } from "./state.ts";
import { refreshSavedIn } from "./pin-page.ts";
import { currentView, route } from "./views.ts";

const TAB_ICONS = { feed: House, search: Search, folders: Folder, boards: LayoutGrid };

function setUpChrome() {
  $("home-link").prepend(icon(House));
  for (const tab of $("tabs").querySelectorAll<HTMLElement>("[data-tab]")) {
    tab.prepend(icon(TAB_ICONS[tab.dataset.tab as keyof typeof TAB_ICONS]));
  }
  if (!onThisPc) $("phone-button").hidden = true;
}

function setUpSearch() {
  $("search-form").addEventListener("submit", (event) => {
    event.preventDefault();
    const text = $<HTMLInputElement>("search-input").value.trim();
    if (text) location.hash = `#/search/${encodeURIComponent(text)}`;
  });
}

function setUpDialogs() {
  for (const dialog of document.querySelectorAll<HTMLDialogElement>("dialog:not(#menu)")) {
    dialog.addEventListener("click", (event) => event.target === dialog && dialog.close());
  }
  document.addEventListener("keydown", (event) => {
    if (event.key === "Escape" && isSelecting() && !document.querySelector("dialog[open]")) stopSelecting();
  });
}

setUpChrome();
setUpSearch();
setUpSidebar();
setUpMenu();
setUpPhone();
setUpDialogs();
const renderer = { render: route, currentType: currentView };

onLibraryChange((dataChanged) => {
  renderSidebar();
  if (!dataChanged || isSelecting()) return;
  if (currentView() === "pin") refreshSavedIn();
  else if (!isRemoteView(currentView())) redraw(renderer);
});
startNavigation(renderer);

state.me = await api<Me>("/api/me").catch((): Me => ({ loggedIn: false }));
renderAccount();
await reloadLibrary();
if (isRemoteView(currentView())) route();
await watchSync();

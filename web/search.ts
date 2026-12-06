import { ArrowRight, History, Search, X } from "lucide";
import type { Page } from "../shared/types.ts";
import { api, query } from "./api.ts";
import { $, button, el, icon } from "./dom.ts";
import { setHeader } from "./header.ts";
import { onPageLifecycle } from "./navigation.ts";
import { pinGrid } from "./pins.ts";
import { setSelectionActions } from "./selection.ts";
import { plural, searchLibrary } from "./state.ts";
import { saveAction, selectButton, showRemotePins } from "./views.ts";

type Mode = "search" | "mine";

const RECENT_KEY = "recentSearches";
const RECENT_LIMIT = 8;

const recentSearches = (): string[] => JSON.parse(localStorage.getItem(RECENT_KEY) ?? "[]");

function remember(text: string) {
  const recent = [text, ...recentSearches().filter((item) => item !== text)].slice(0, RECENT_LIMIT);
  localStorage.setItem(RECENT_KEY, JSON.stringify(recent));
}

const searchRoute = (mode: Mode, text: string) => `#/${mode}/${encodeURIComponent(text)}`;

function searchBox(mode: Mode, text: string, onType?: (text: string) => void) {
  const input = Object.assign(document.createElement("input"), {
    type: "search",
    value: text,
    placeholder: mode === "mine" ? "Search your pins" : "Search Pinterest",
    enterKeyHint: "search",
    ariaLabel: "Search",
  });
  const submit = button("Search", ArrowRight, () => {}, { className: "icon-button small", iconOnly: true });
  submit.type = "submit";
  const form = el("form", { className: "search big", role: "search" }, icon(Search), input, submit);
  let shownText = text;
  form.addEventListener("submit", (event) => {
    event.preventDefault();
    input.blur();
    const typed = input.value.trim();
    if (!typed || typed === shownText) return;
    input.value = shownText;
    location.hash = searchRoute(mode, typed);
  });
  if (onType) {
    input.addEventListener("input", () => {
      shownText = input.value.trim();
      onType(shownText);
    });
  }
  return { form, input };
}

function modeTabs(mode: Mode, text: string) {
  const tab = (target: Mode, label: string) => {
    const link = el("a", { className: target === mode ? "segment active" : "segment", href: searchRoute(target, text) });
    link.textContent = label;
    return link;
  };
  return el(
    "nav",
    { className: "segments" },
    tab("search", "Pinterest"),
    tab("mine", `Your pins · ${searchLibrary(text).length}`),
  );
}

function recentList() {
  const recent = recentSearches();
  if (!recent.length) return [];
  const chips = recent.map((text) =>
    el("a", { className: "chip", href: searchRoute("search", text) }, icon(History), el("span", { textContent: text })),
  );
  const clear = button("Clear", X, () => {
    localStorage.removeItem(RECENT_KEY);
    section.remove();
  }, { className: "button secondary small-button" });
  const section = el(
    "section",
    { className: "recent" },
    el("div", { className: "recent-head" }, el("h2", { className: "group-title", textContent: "Recent searches" }), clear),
    el("div", { className: "chips" }, ...chips),
  );
  return [section];
}

export function showSearch(text: string) {
  $<HTMLInputElement>("search-input").value = text;
  const box = searchBox("search", text);
  if (!text) {
    setSelectionActions([]);
    setHeader({ crumbs: [{ label: "Search" }] });
    $("view").append(box.form, ...recentList());
    box.input.focus();
    return;
  }
  remember(text);
  box.form.classList.add("phone-only");
  $("view").append(box.form, modeTabs("search", text));
  showRemotePins([{ label: "Search", route: "search" }, { label: text }], (bookmark) =>
    api<Page>(`/api/search${query({ q: text, bookmark })}`),
  );
}

function mineResults(text: string) {
  const pins = searchLibrary(text);
  if (!text) return el("p", { className: "status", textContent: "Type to search titles, folders, boards and websites." });
  if (!pins.length) return el("p", { className: "status", textContent: `None of your pins match "${text}".` });
  return el("div", {}, el("p", { className: "result-count", textContent: plural(pins.length, "pin") }), pinGrid(pins));
}

export function showMine(text: string) {
  const sidebarInput = $<HTMLInputElement>("search-input");
  let currentText = text;
  sidebarInput.value = text;

  const header = (current: string) =>
    setHeader({ crumbs: [{ label: "Search", route: "search" }, { label: current || "Your pins" }], actions: [selectButton()] });

  const results = el("div", {}, mineResults(text));
  let tabs = modeTabs("mine", text);

  const update = (typed: string) => {
    currentText = typed;
    history.replaceState(history.state, "", searchRoute("mine", typed));
    header(typed);
    const fresh = modeTabs("mine", typed);
    tabs.replaceWith(fresh);
    tabs = fresh;
    results.replaceChildren(mineResults(typed));
  };

  const box = searchBox("mine", text, (typed) => {
    sidebarInput.value = typed;
    update(typed);
  });
  box.form.classList.add("phone-only");

  const onSidebarInput = () => {
    const typed = sidebarInput.value.trim();
    box.input.value = typed;
    update(typed);
  };
  sidebarInput.addEventListener("input", onSidebarInput);

  const root = el("div", {}, box.form, tabs, results);
  onPageLifecycle(root, {
    pause: () => sidebarInput.removeEventListener("input", onSidebarInput),
    resume: () => {
      sidebarInput.value = currentText;
      sidebarInput.addEventListener("input", onSidebarInput);
    },
    dispose: () => sidebarInput.removeEventListener("input", onSidebarInput),
  });

  setSelectionActions([saveAction]);
  header(text);
  if (text) remember(text);
  $("view").append(root);
}

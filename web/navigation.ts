import { $ } from "./dom.ts";
import { currentHeader, setHeader, type HeaderOptions } from "./header.ts";
import { libraryVersion } from "./library.ts";
import { selectionActions, setSelectionActions, type SelectionAction } from "./selection.ts";
import { highlightActive } from "./sidebar.ts";
import { view } from "./state.ts";

const KEPT_PAGES = 20;
const REMOTE_VIEWS = new Set(["feed", "search", "pin"]);

interface SavedPage {
  type: string;
  header: HeaderOptions;
  nodes: Node[];
  scroll: number;
  actions: SelectionAction[];
  libraryVersion: number;
}

interface Renderer {
  render: () => void;
  currentType: () => string;
}

const savedPages = new Map<string, SavedPage>();
let shownKey = "";

const newKey = () => `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;

const routeOf = (url: string) => new URL(url).hash.slice(2) || "feed";

export const isRemoteView = (type: string) => REMOTE_VIEWS.has(type);

function scrollBackTo(y: number) {
  scrollTo(0, y);
  requestAnimationFrame(() => scrollTo(0, y));
}

function savePage(type: string) {
  savedPages.delete(shownKey);
  savedPages.set(shownKey, {
    type,
    header: currentHeader(),
    nodes: [...$("view").childNodes],
    scroll: scrollY,
    actions: selectionActions(),
    libraryVersion: libraryVersion(),
  });
  if (savedPages.size > KEPT_PAGES) savedPages.delete(savedPages.keys().next().value ?? "");
}

function showSaved(page: SavedPage) {
  view.token++;
  setHeader(page.header);
  $("view").replaceChildren(...page.nodes);
  setSelectionActions(page.actions);
  highlightActive();
}

function restore(key: string, { render }: Renderer) {
  const page = savedPages.get(key);
  if (!page) return render();
  const isStale = !isRemoteView(page.type) && page.libraryVersion !== libraryVersion();
  if (isStale) render();
  else showSaved(page);
  scrollBackTo(page.scroll);
}

export function redraw({ render }: Renderer) {
  const scroll = scrollY;
  render();
  scrollBackTo(scroll);
}

export function startNavigation(renderer: Renderer) {
  history.scrollRestoration = "manual";
  if (!history.state?.key) history.replaceState({ key: newKey(), from: null }, "");
  shownKey = history.state.key;
  let shownType = renderer.currentType();

  window.addEventListener("hashchange", (event) => {
    savePage(shownType);
    if (history.state?.key) {
      shownKey = history.state.key;
      restore(shownKey, renderer);
    } else {
      shownKey = newKey();
      history.replaceState({ key: shownKey, from: routeOf(event.oldURL) }, "");
      renderer.render();
      scrollTo(0, 0);
    }
    shownType = renderer.currentType();
  });
}

import { $ } from "./dom.ts";
import { currentHeader, setHeader, trailFor, type HeaderOptions } from "./header.ts";
import { libraryVersion } from "./library.ts";
import { selectionActions, setSelectionActions, type SelectionAction } from "./selection.ts";
import { highlightActive } from "./sidebar.ts";
import { view } from "./state.ts";

interface PageLifecycleHooks {
  pause?: () => void;
  resume?: () => void;
  dispose?: () => void;
}

interface SavedPage {
  type: string;
  section: string;
  header: HeaderOptions;
  nodes: Node[];
  targets: HTMLElement[];
  scroll: number;
  actions: SelectionAction[];
  libraryVersion: number;
}

interface Renderer {
  render: () => void;
  currentType: () => string;
}

const KEPT_PAGES = 20;
const REMOTE_VIEWS = new Set(["feed", "search", "pin"]);
const SECTION_FOR_TYPE: Record<string, string> = {
  feed: "feed",
  search: "search",
  mine: "search",
  folders: "folders",
  folder: "folders",
  boards: "boards",
  board: "boards",
  section: "boards",
  settings: "settings",
};

const lifecycle = new WeakMap<HTMLElement, PageLifecycleHooks[]>();
const savedPages = new Map<string, SavedPage>();
let currentTargets = new Set<HTMLElement>();
let shownKey = "";
let currentSection = "feed";

const newKey = () => `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;

const routeOf = (url: string) => new URL(url).hash.slice(2) || "feed";

const isRemoteView = (type: string) => REMOTE_VIEWS.has(type);

function sectionForRoute(route: string, fallback = currentSection): string {
  const [type = "", pinId = ""] = route.split("/");
  if (type === "pin") {
    if (history.state?.section) return history.state.section;
    const trailStart = trailFor(pinId)[0]?.route;
    if (trailStart) return sectionForRoute(trailStart, fallback);
    return fallback;
  }
  return SECTION_FOR_TYPE[type] ?? fallback;
}

function activeSection() {
  return currentSection;
}

function invokeLifecycle(targets: Iterable<HTMLElement>, hook: keyof PageLifecycleHooks) {
  for (const target of targets) {
    const entries = lifecycle.get(target);
    if (!entries) continue;
    for (const entry of entries) entry[hook]?.();
    if (hook === "dispose") lifecycle.delete(target);
  }
}

function onPageLifecycle(target: HTMLElement, hooks: PageLifecycleHooks): void {
  const existing = lifecycle.get(target) ?? [];
  existing.push(hooks);
  lifecycle.set(target, existing);
  currentTargets.add(target);
}

function disposeCurrentTargets() {
  invokeLifecycle(currentTargets, "dispose");
  currentTargets.clear();
}

function scrollBackTo(y: number) {
  scrollTo(0, y);
  requestAnimationFrame(() => scrollTo(0, y));
}

function savePage(type: string) {
  const previous = savedPages.get(shownKey);
  if (previous) {
    invokeLifecycle(previous.targets, "dispose");
    savedPages.delete(shownKey);
  }
  const targets = [...currentTargets];
  currentTargets.clear();
  invokeLifecycle(targets, "pause");

  savedPages.set(shownKey, {
    type,
    section: currentSection,
    header: currentHeader(),
    nodes: [...$("view").childNodes],
    targets,
    scroll: scrollY,
    actions: selectionActions(),
    libraryVersion: libraryVersion(),
  });

  if (savedPages.size > KEPT_PAGES) {
    const oldestKey = savedPages.keys().next().value;
    if (oldestKey !== undefined) {
      const oldest = savedPages.get(oldestKey);
      if (oldest) invokeLifecycle(oldest.targets, "dispose");
      savedPages.delete(oldestKey);
    }
  }
}

function showSaved(page: SavedPage) {
  view.token++;
  currentSection = page.section;
  currentTargets = new Set(page.targets);
  setHeader(page.header);
  $("view").replaceChildren(...page.nodes);
  setSelectionActions(page.actions);
  invokeLifecycle(page.targets, "resume");
  highlightActive();
}

function restore(key: string, { render }: Renderer) {
  const page = savedPages.get(key);
  if (!page) {
    currentSection = sectionForRoute(location.hash.slice(2) || "feed");
    return render();
  }
  const isStale = !isRemoteView(page.type) && page.libraryVersion !== libraryVersion();
  if (isStale) {
    invokeLifecycle(page.targets, "dispose");
    savedPages.delete(key);
    currentSection = page.section;
    render();
  } else {
    showSaved(page);
  }
  scrollBackTo(page.scroll);
}

function redraw({ render }: Renderer) {
  const scroll = scrollY;
  disposeCurrentTargets();
  render();
  scrollBackTo(scroll);
}

function startNavigation(renderer: Renderer) {
  history.scrollRestoration = "manual";
  const initialRoute = location.hash.slice(2) || "feed";
  currentSection = sectionForRoute(initialRoute, "feed");
  if (!history.state?.key) {
    history.replaceState({ key: newKey(), from: null, section: currentSection }, "");
  } else if (history.state.section) {
    currentSection = history.state.section;
  }
  shownKey = history.state.key;
  let shownType = renderer.currentType();

  window.addEventListener("hashchange", (event) => {
    savePage(shownType);
    const nextRoute = location.hash.slice(2) || "feed";
    if (history.state?.key) {
      shownKey = history.state.key;
      if (history.state.section) currentSection = history.state.section;
      restore(shownKey, renderer);
    } else {
      shownKey = newKey();
      const [nextType = ""] = nextRoute.split("/");
      currentSection = nextType === "pin" ? currentSection : sectionForRoute(nextRoute, currentSection);
      history.replaceState({ key: shownKey, from: routeOf(event.oldURL), section: currentSection }, "");
      renderer.render();
      scrollTo(0, 0);
    }
    shownType = renderer.currentType();
  });
}

export { activeSection, isRemoteView, onPageLifecycle, redraw, sectionForRoute, startNavigation };
export type { PageLifecycleHooks };

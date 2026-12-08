import { ArrowLeft, ChevronRight, Ellipsis } from "lucide";
import { $, button, el, icon } from "./dom.ts";
import { openMenu, type MenuItem } from "./menu.ts";

interface Crumb {
  label: string;
  route?: string;
}

interface HeaderOptions {
  crumbs: Crumb[];
  actions?: HTMLElement[];
  menu?: () => MenuItem[];
}

const MAX_PARENT_CRUMBS = 4;
const TRAIL_KEY = "trail:";

let shownCrumbs: Crumb[] = [];
let shownHeader: HeaderOptions = { crumbs: [] };

const currentHeader = () => shownHeader;

const cameFrom = (route: string) => history.state?.from === route;

function goBack(route: string) {
  if (cameFrom(route)) history.back();
  else location.hash = `#/${route}`;
}

function crumbLink(label: string, route: string) {
  const link = el("a", { className: "crumb", href: `#/${route}`, textContent: label });
  link.addEventListener("click", (event) => {
    if (!cameFrom(route)) return;
    event.preventDefault();
    history.back();
  });
  return link;
}

function rememberTrail(pinId: string) {
  const here = shownCrumbs.map((crumb, index) =>
    index === shownCrumbs.length - 1 ? { ...crumb, route: location.hash.slice(2) } : crumb,
  );
  sessionStorage.setItem(TRAIL_KEY + pinId, JSON.stringify(here));
}

function trailFor(pinId: string): Crumb[] {
  try {
    const saved = sessionStorage.getItem(TRAIL_KEY + pinId);
    return saved ? JSON.parse(saved) : [{ label: "Home", route: "feed" }];
  } catch {
    return [{ label: "Home", route: "feed" }];
  }
}

function shortenParents(parents: Crumb[]) {
  if (parents.length <= MAX_PARENT_CRUMBS) return parents;
  const hidden = parents.slice(1, -2);
  return [parents[0]!, { label: "…", route: hidden.at(-1)?.route }, ...parents.slice(-2)];
}

function backTarget(crumbs: Crumb[]) {
  return crumbs.slice(0, -1).reverse().find((crumb) => crumb.route)?.route;
}

function parentBreadcrumbs(parents: Crumb[]) {
  const parts = shortenParents(parents).flatMap((crumb, index) => {
    const part = crumb.route
      ? crumbLink(crumb.label, crumb.route)
      : el("span", { className: "crumb", textContent: crumb.label });
    return index === 0 ? [part] : [el("span", { className: "crumb-sep" }, icon(ChevronRight)), part];
  });
  return el("nav", { className: "breadcrumbs", ariaLabel: "Breadcrumb" }, ...parts);
}

function titleBlock(crumbs: Crumb[]) {
  const current = crumbs.at(-1)?.label ?? "";
  const parents = crumbs.slice(0, -1);
  const title = el("h1", { className: "view-title", textContent: current });
  const stack = el("div", { className: "head-title" });
  if (parents.length) stack.append(parentBreadcrumbs(parents));
  stack.append(title);
  return stack;
}

function setHeader({ crumbs, actions = [], menu }: HeaderOptions) {
  const head = $("view-head");
  const back = backTarget(crumbs);
  const nodes: HTMLElement[] = [];
  if (back) {
    nodes.push(button("Back", ArrowLeft, () => goBack(back), { className: "icon-button back-button", iconOnly: true }));
  }
  shownCrumbs = crumbs;
  shownHeader = { crumbs, actions, menu };
  const actionGroup = el("div", { className: "view-actions" }, ...actions);
  if (menu) {
    const more = button(
      "More",
      Ellipsis,
      () => {
        const box = more.getBoundingClientRect();
        openMenu(menu(), box.right - 220, box.bottom + 8);
      },
      { className: "icon-button", iconOnly: true },
    );
    actionGroup.append(more);
  }
  nodes.push(titleBlock(crumbs), actionGroup);
  head.replaceChildren(...nodes);
  const headerBar = head.parentElement;
  if (headerBar) {
    headerBar.classList.toggle("is-detail", Boolean(back));
    headerBar.classList.toggle("has-actions", actionGroup.childElementCount > 0);
  }
  const label = crumbs.at(-1)?.label;
  document.title = label ? `${label} · pinit` : "pinit";
}

export { currentHeader, rememberTrail, setHeader, trailFor };
export type { Crumb, HeaderOptions };

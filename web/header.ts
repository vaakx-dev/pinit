import { ArrowLeft, ChevronRight, Ellipsis } from "lucide";
import { $, button, el, icon } from "./dom.ts";
import { openMenu, type MenuItem } from "./menu.ts";

export interface Crumb {
  label: string;
  route?: string;
}

export interface HeaderOptions {
  crumbs: Crumb[];
  actions?: HTMLElement[];
  menu?: () => MenuItem[];
}

const MAX_CRUMBS = 5;
const TRAIL_KEY = "trail:";

let shownCrumbs: Crumb[] = [];
let shownHeader: HeaderOptions = { crumbs: [] };

export const currentHeader = () => shownHeader;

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

export function rememberTrail(pinId: string) {
  const here = shownCrumbs.map((crumb, index) =>
    index === shownCrumbs.length - 1 ? { ...crumb, route: location.hash.slice(2) } : crumb,
  );
  sessionStorage.setItem(TRAIL_KEY + pinId, JSON.stringify(here));
}

export function trailFor(pinId: string): Crumb[] {
  const saved = sessionStorage.getItem(TRAIL_KEY + pinId);
  return saved ? JSON.parse(saved) : [{ label: "Home", route: "feed" }];
}

function shorten(crumbs: Crumb[]) {
  if (crumbs.length <= MAX_CRUMBS) return crumbs;
  const hidden = crumbs.slice(1, -3);
  return [crumbs[0]!, { label: "…", route: hidden.at(-1)?.route }, ...crumbs.slice(-3)];
}

function backTarget(crumbs: Crumb[]) {
  return crumbs.slice(0, -1).reverse().find((crumb) => crumb.route)?.route;
}

function breadcrumbs(crumbs: Crumb[]) {
  const parts = crumbs.flatMap((crumb, index) => {
    const isLast = index === crumbs.length - 1;
    const part = isLast || !crumb.route
      ? el(isLast ? "h1" : "span", { className: "crumb current", textContent: crumb.label })
      : crumbLink(crumb.label, crumb.route);
    return index === 0 ? [part] : [el("span", { className: "crumb-sep" }, icon(ChevronRight)), part];
  });
  return el("nav", { className: "breadcrumbs", ariaLabel: "Breadcrumb" }, ...parts);
}

export function setHeader({ crumbs, actions = [], menu }: HeaderOptions) {
  const head = $("view-head");
  const back = backTarget(crumbs);
  const nodes: HTMLElement[] = [];
  if (back) {
    nodes.push(button("Back", ArrowLeft, () => goBack(back), { className: "icon-button back-button", iconOnly: true }));
  }
  shownCrumbs = crumbs;
  shownHeader = { crumbs, actions, menu };
  nodes.push(breadcrumbs(shorten(crumbs)), el("div", { className: "view-actions" }, ...actions));
  if (menu) {
    const more = button("More", Ellipsis, () => {
      const box = more.getBoundingClientRect();
      openMenu(menu(), box.right - 220, box.bottom + 4);
    }, { className: "icon-button", iconOnly: true });
    nodes.at(-1)?.append(more);
  }
  head.replaceChildren(...nodes);
  document.title = `${crumbs.at(-1)?.label ?? ""} · pinit`;
}

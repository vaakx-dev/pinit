import { createElement, type IconNode } from "lucide";

type Child = Node | string;

export function $<T extends HTMLElement = HTMLElement>(id: string) {
  const node = document.getElementById(id);
  if (!node) throw new Error(`Missing #${id}`);
  return node as T;
}

export function el<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  props: Partial<HTMLElementTagNameMap[K]> = {},
  ...children: Child[]
) {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children);
  return node;
}

export const icon = (node: IconNode) => createElement(node, { class: "icon", "aria-hidden": "true" });

export function routeLink(route: string, props: Partial<HTMLAnchorElement>, ...children: Child[]) {
  const link = el("a", { href: `#/${route}`, ...props }, ...children);
  link.dataset.route = route;
  return link;
}

interface ButtonOptions {
  className?: string;
  iconOnly?: boolean;
}

export function button(
  label: string,
  iconNode: IconNode,
  onClick: (event: MouseEvent) => void,
  { className = "button secondary", iconOnly = false }: ButtonOptions = {},
) {
  const node = el("button", { className, type: "button", ariaLabel: label }, icon(iconNode));
  if (iconOnly) node.title = label;
  else node.append(el("span", { textContent: label }));
  node.addEventListener("click", onClick);
  return node;
}

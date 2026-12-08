import { createElement, X, type IconNode } from "lucide";

type Child = Node | string;

interface ButtonOptions {
  className?: string;
  iconOnly?: boolean;
}

interface PromptOptions {
  title: string;
  label?: string;
  defaultValue?: string;
  placeholder?: string;
  confirmText?: string;
}

interface ConfirmOptions {
  title: string;
  message?: string;
  confirmText?: string;
  danger?: boolean;
}

function $<T extends HTMLElement = HTMLElement>(id: string) {
  const node = document.getElementById(id);
  if (!node) throw new Error(`Missing #${id}`);
  return node as T;
}

function el<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  props: Partial<HTMLElementTagNameMap[K]> = {},
  ...children: Child[]
): HTMLElementTagNameMap[K] {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children);
  return node;
}

const icon = (node: IconNode) => createElement(node, { class: "icon", "aria-hidden": "true" });

function routeLink(route: string, props: Partial<HTMLAnchorElement>, ...children: Child[]) {
  const link = el("a", { href: `#/${route}`, ...props }, ...children);
  link.dataset.route = route;
  return link;
}

function button(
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

function modalDialog(title: string) {
  const dialog = el("dialog", { className: "small-dialog modal-dialog" });
  const close = button("Close", X, () => dialog.close(), { className: "icon-button", iconOnly: true });
  const head = el("div", { className: "dialog-head" }, el("h2", { textContent: title }), close);
  dialog.addEventListener("click", (event) => {
    if (event.target === dialog) dialog.close();
  });
  return { dialog, head };
}

function promptDialog({
  title,
  label,
  defaultValue = "",
  placeholder = "",
  confirmText = "Save",
}: PromptOptions): Promise<string | null> {
  return new Promise((resolve) => {
    const { dialog, head } = modalDialog(title);
    const input = el("input", {
      type: "text",
      className: "dialog-input",
      value: defaultValue,
      placeholder,
      ariaLabel: label ?? title,
      autocomplete: "off",
    });
    const field = label
      ? el("label", { className: "field" }, el("span", { textContent: label }), input)
      : el("div", { className: "field" }, input);
    const cancel = el("button", { className: "button secondary", type: "button", textContent: "Cancel" });
    const submit = el("button", { className: "button primary", type: "submit", textContent: confirmText });
    const form = el("form", { className: "dialog-form" }, field, el("div", { className: "dialog-buttons end" }, cancel, submit));

    let result: string | null = null;
    cancel.addEventListener("click", () => dialog.close());
    form.addEventListener("submit", (event) => {
      event.preventDefault();
      const trimmed = input.value.trim();
      if (!trimmed) {
        input.focus();
        return;
      }
      result = trimmed;
      dialog.close();
    });
    dialog.addEventListener("close", () => {
      dialog.remove();
      resolve(result);
    });

    dialog.append(head, form);
    document.body.append(dialog);
    dialog.showModal();
    input.focus();
    if (defaultValue) input.select();
  });
}

function confirmDialog({
  title,
  message,
  confirmText = "Confirm",
  danger = false,
}: ConfirmOptions): Promise<boolean> {
  return new Promise((resolve) => {
    const dialog = el("dialog", { className: "confirm-dialog" });
    dialog.addEventListener("click", (event) => {
      if (event.target === dialog) dialog.close();
    });
    const cancel = el("button", { className: "button secondary", type: "button", textContent: "Cancel" });
    const confirm = el("button", {
      className: "button primary",
      type: "button",
      textContent: confirmText,
    });
    const buttons = el("div", { className: "confirm-actions" }, cancel, confirm);

    let confirmed = false;
    cancel.addEventListener("click", () => dialog.close());
    confirm.addEventListener("click", () => {
      confirmed = true;
      dialog.close();
    });
    dialog.addEventListener("close", () => {
      dialog.remove();
      resolve(confirmed);
    });

    dialog.append(el("h2", { className: "confirm-title", textContent: title }));
    if (message) dialog.append(el("p", { className: "confirm-body", textContent: message }));
    dialog.append(buttons);
    document.body.append(dialog);
    dialog.showModal();
    (danger ? cancel : confirm).focus();
  });
}

export { $, button, confirmDialog, el, icon, promptDialog, routeLink };

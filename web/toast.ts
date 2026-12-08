import { CircleAlert, CircleCheck, X, type IconNode } from "lucide";
import { $, button, el, icon } from "./dom.ts";

interface ToastOptions {
  persist?: boolean;
  action?: { label: string; run: () => void };
}

interface ToastEntry {
  text: string;
  node: HTMLElement;
  timer?: ReturnType<typeof setTimeout>;
}

const VISIBLE_MS = 4500;
const MAX_TOASTS = 4;

const active: ToastEntry[] = [];

function removeEntry(entry: ToastEntry) {
  clearTimeout(entry.timer);
  const index = active.indexOf(entry);
  if (index >= 0) active.splice(index, 1);
  entry.node.classList.remove("visible");
  setTimeout(() => entry.node.remove(), 160);
}

function dismissTopToast() {
  const top = active.at(-1);
  if (!top) return false;
  removeEntry(top);
  return true;
}

function toast(text: string, iconNode: IconNode = CircleCheck, { persist = false, action }: ToastOptions = {}) {
  const host = $("toast");
  const duplicate = active.find((entry) => entry.text === text);
  if (duplicate) {
    clearTimeout(duplicate.timer);
    if (!persist) duplicate.timer = setTimeout(() => removeEntry(duplicate), VISIBLE_MS);
    return;
  }

  while (active.length >= MAX_TOASTS) {
    const oldest = active[0];
    if (oldest) removeEntry(oldest);
  }

  const parts: Node[] = [icon(iconNode), el("span", { className: "toast-text", textContent: text })];
  const node = el("div", { className: persist ? "toast-item sticky" : "toast-item", role: persist ? "alert" : "status" }, ...parts);
  const entry: ToastEntry = { text, node };

  if (action) {
    const act = el("button", { className: "toast-action", type: "button", textContent: action.label });
    act.addEventListener("click", () => {
      removeEntry(entry);
      action.run();
    });
    node.append(act);
  }

  if (persist) {
    const close = button("Dismiss", X, () => removeEntry(entry), { className: "icon-button small", iconOnly: true });
    node.append(close);
  }

  active.push(entry);
  host.append(node);
  requestAnimationFrame(() => node.classList.add("visible"));
  if (!persist) entry.timer = setTimeout(() => removeEntry(entry), VISIBLE_MS);
}

function toastError(error: unknown) {
  const message = error instanceof Error ? error.message : String(error);
  toast(message, CircleAlert, { persist: true });
}

export { dismissTopToast, toast, toastError };

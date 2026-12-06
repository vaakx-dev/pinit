import { CircleAlert, CircleCheck, type IconNode } from "lucide";
import { $, el, icon } from "./dom.ts";

const VISIBLE_MS = 3000;

let hideTimer: ReturnType<typeof setTimeout> | undefined;

function toast(text: string, iconNode: IconNode = CircleCheck, { persist = false } = {}) {
  const node = $("toast");
  node.replaceChildren(icon(iconNode), el("span", { textContent: text }));
  node.classList.add("visible");
  clearTimeout(hideTimer);
  if (!persist) hideTimer = setTimeout(() => node.classList.remove("visible"), VISIBLE_MS);
}

function toastError(error: unknown) {
  toast(error instanceof Error ? error.message : String(error), CircleAlert);
}

export { toast, toastError };

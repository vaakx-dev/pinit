import { Archive } from "lucide";
import type { BackupStatus } from "../shared/types.ts";
import { api } from "./api.ts";
import { $, button, el } from "./dom.ts";
import { closeButton } from "./folder-picker.ts";
import { findFolder, folderTreeCount, plural } from "./state.ts";

const POLL_MS = 1000;

function delay(ms: number, signal: AbortSignal) {
  return new Promise<void>((resolve) => {
    if (signal.aborted) return resolve();
    const timer = setTimeout(() => {
      signal.removeEventListener("abort", stop);
      resolve();
    }, ms);
    const stop = () => {
      clearTimeout(timer);
      resolve();
    };
    signal.addEventListener("abort", stop, { once: true });
  });
}

function qualityOption(value: string, title: string, detail: string, checked: boolean) {
  const input = Object.assign(document.createElement("input"), { type: "radio", name: "quality", value, checked });
  return el(
    "label",
    { className: "choice" },
    input,
    el("span", {}, el("strong", { textContent: title }), el("small", { textContent: detail })),
  );
}

async function watch(progress: HTMLProgressElement, message: HTMLElement, signal: AbortSignal) {
  while (!signal.aborted) {
    const status = await api<BackupStatus>("/api/backup");
    if (signal.aborted) return;
    progress.max = Math.max(status.total, 1);
    progress.value = status.done;
    if (status.error) return void (message.textContent = status.error);
    if (!status.running && status.file) return void (message.textContent = `Saved to ${status.file}`);
    message.textContent = status.total ? `Downloading ${status.done} of ${status.total}…` : "Starting…";
    if (status.total && status.done === status.total) message.textContent = "Packing with 7-Zip…";
    await delay(POLL_MS, signal);
  }
}

export function openBackup(folderId: string) {
  const folder = findFolder(folderId);
  if (!folder) return;
  const dialog = $<HTMLDialogElement>("backup-dialog");
  const controller = new AbortController();
  dialog.addEventListener("close", () => controller.abort(), { once: true });

  const form = el(
    "form",
    { className: "choices" },
    qualityOption("small", "Smaller images", "About 736 px wide. Quick and light.", true),
    qualityOption("full", "Full quality", "The original files. Can be several times bigger.", false),
  );
  const progress = el("progress", { value: 0, max: 1, hidden: true });
  const message = el("p", { className: "message", role: "status" });
  const start = button(
    "Start backup",
    Archive,
    async () => {
      start.disabled = true;
      progress.hidden = false;
      const fullQuality = new FormData(form).get("quality") === "full";
      try {
        await api(`/api/folders/${folderId}/backup`, { method: "POST", body: { fullQuality } });
        await watch(progress, message, controller.signal);
      } catch (error) {
        if (!controller.signal.aborted) {
          message.textContent = error instanceof Error ? error.message : String(error);
        }
      }
      if (!controller.signal.aborted) start.disabled = false;
    },
    { className: "button" },
  );
  dialog.replaceChildren(
    el("header", { className: "dialog-head" }, el("h2", { textContent: `Back up "${folder.name}"` }), closeButton(dialog)),
    el("p", {
      className: "dialog-note",
      textContent: `${plural(folderTreeCount(folderId), "pin")} with subfolders, packed into a .7z file in Pictures\\pinit backups.`,
    }),
    form,
    progress,
    message,
    el("div", { className: "dialog-buttons end" }, start),
  );
  dialog.showModal();
}

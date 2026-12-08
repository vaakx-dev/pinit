import { Copy, Download, RefreshCw, X } from "lucide";
import { api } from "./api.ts";
import { $, button, el } from "./dom.ts";
import { preferences, resolvedTheme } from "./preferences.ts";
import { toast, toastError } from "./toast.ts";

interface DiagnosticsPayload {
  client: {
    route: string;
    viewport: string;
    theme: string;
    density: string;
    online: boolean;
    capturedAt: string;
  };
  server: unknown;
  recentErrors: string[];
}

const MAX_CLIENT_ERRORS = 12;
const clientErrors: string[] = [];

function recordClientError(message: string) {
  clientErrors.push(`${new Date().toISOString()} ${message}`);
  if (clientErrors.length > MAX_CLIENT_ERRORS) clientErrors.shift();
}

async function collectDiagnostics(): Promise<DiagnosticsPayload> {
  const server = await api<unknown>("/api/diagnostics").catch((error) => ({
    unavailable: error instanceof Error ? error.message : String(error),
  }));
  return {
    client: {
      route: location.hash || "#/feed",
      viewport: `${window.innerWidth}x${window.innerHeight}`,
      theme: `${preferences().theme} (${resolvedTheme()})`,
      density: preferences().density,
      online: navigator.onLine,
      capturedAt: new Date().toISOString(),
    },
    server,
    recentErrors: [...clientErrors],
  };
}

async function copyDiagnostics() {
  const payload = await collectDiagnostics();
  const json = JSON.stringify(payload, null, 2);
  if (navigator.clipboard) {
    await navigator.clipboard.writeText(json);
    toast("Diagnostics copied to clipboard");
    return;
  }
  downloadJson(json, diagnosticsFilename());
  toast("Diagnostics downloaded");
}

function diagnosticsFilename() {
  const date = new Date().toISOString().slice(0, 10);
  return `pinit-diagnostics-${date}.json`;
}

function downloadJson(json: string, filename: string) {
  const blob = new Blob([json], { type: "application/json" });
  const url = URL.createObjectURL(blob);
  const link = el("a", { href: url, download: filename });
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

async function openReportProblemDialog() {
  const dialog = $<HTMLDialogElement>("diagnostics-dialog");
  const close = button("Close", X, () => dialog.close(), { className: "icon-button", iconOnly: true });
  const head = el("div", { className: "dialog-head" }, el("h2", { textContent: "Report a problem" }), close);
  const note = el("p", {
    className: "dialog-note",
    textContent: "This snapshot includes app version, settings, and recent logs with private details removed.",
  });
  const preview = el("pre", { className: "diagnostics-preview", textContent: "Loading diagnostics…" });

  let latestJson = "";

  const copyBtn = button("Copy", Copy, () => {
    if (!latestJson) return;
    navigator.clipboard
      ?.writeText(latestJson)
      .then(() => toast("Diagnostics copied to clipboard"))
      .catch(toastError);
  }, { className: "button secondary" });

  const downloadBtn = button("Download", Download, () => {
    if (!latestJson) return;
    downloadJson(latestJson, diagnosticsFilename());
    toast("Diagnostics downloaded");
  }, { className: "button primary" });

  copyBtn.disabled = true;
  downloadBtn.disabled = true;

  const actions = el("div", { className: "dialog-buttons end" }, copyBtn, downloadBtn);
  dialog.replaceChildren(head, note, preview, actions);
  if (!dialog.open) dialog.showModal();

  const payload = await collectDiagnostics();
  latestJson = JSON.stringify(payload, null, 2);
  preview.textContent = latestJson;
  copyBtn.disabled = false;
  downloadBtn.disabled = false;
}

function showCrashRecovery(message: string) {
  const host = document.getElementById("crash-banner");
  if (!host) return;
  const reload = button("Reload", RefreshCw, () => location.reload(), { className: "button primary" });
  const copy = button("Copy diagnostics", Copy, () => {
    copyDiagnostics().catch(toastError);
  }, { className: "button secondary" });
  const dismiss = button("Dismiss", X, () => {
    host.hidden = true;
    host.replaceChildren();
  }, { className: "icon-button", iconOnly: true });

  host.replaceChildren(
    el(
      "div",
      { className: "crash-banner-body" },
      el("strong", { textContent: "Something went wrong" }),
      el("span", { textContent: message || "An unexpected error occurred." }),
    ),
    el("div", { className: "crash-banner-actions" }, copy, reload, dismiss),
  );
  host.hidden = false;
}

function installCrashBoundary() {
  window.addEventListener("error", (event) => {
    const message = event.error instanceof Error ? event.error.message : event.message || "Unexpected error";
    recordClientError(message);
    showCrashRecovery(message);
  });
  window.addEventListener("unhandledrejection", (event) => {
    const reason = event.reason;
    if (reason instanceof DOMException && reason.name === "AbortError") return;
    const message = reason instanceof Error ? reason.message : String(reason || "Unexpected error");
    recordClientError(message);
    showCrashRecovery(message);
  });
}

export { collectDiagnostics, copyDiagnostics, installCrashBoundary, openReportProblemDialog };

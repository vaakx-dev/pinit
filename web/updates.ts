import { ArrowUpCircle, Download, RefreshCw, Smartphone, X } from "lucide";
import { api, query } from "./api.ts";
import { $, button, el, icon } from "./dom.ts";
import { toast, toastError } from "./toast.ts";

type UpdateChannel = "stable" | "nightly";

interface LatestRelease {
  version: string;
  versionCode: number;
  commit: string;
  publishedAt: string | null;
  notes: string | null;
  hasApk: boolean;
  apkSize: number | null;
}

interface UpdateStatus {
  channel: UpdateChannel;
  server: {
    version: string;
    commit: string;
    updateAvailable: boolean;
  };
  latest: LatestRelease | null;
  androidUpdateAvailable: boolean;
  checkedAt: number | null;
  error?: string;
}

interface ApplyResult {
  ok?: boolean;
  restarting?: boolean;
  version?: string;
  commit?: string;
  error?: string;
}

interface ApkInfo {
  channel: UpdateChannel;
  version: string;
  size: number | null;
}

const RESTART_POLL_MS = 1500;
const RESTART_TIMEOUT_MS = 60_000;

let cachedStatus: UpdateStatus | null = null;
let checking = false;
let applying = false;
let dialogError: string | null = null;
const listeners = new Set<() => void>();

const notify = () => listeners.forEach((fn) => fn());

const shortCommit = (commit: string) => (commit ? commit.slice(0, 7) : "");

const apkUrl = (channel: UpdateChannel) => `/api/update/apk${query({ channel })}`;

function formatBytes(bytes: number | null) {
  if (!bytes || bytes <= 0) return "";
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${Math.round(bytes / 1024)} KB`;
}

function versionText(version: string, commit: string) {
  const short = shortCommit(commit);
  return short ? `${version} (${short})` : version;
}

function hasAvailableUpdate() {
  return Boolean(cachedStatus?.server.updateAvailable);
}

function latestApkInfo(): ApkInfo | null {
  if (!cachedStatus?.latest?.hasApk) return null;
  return {
    channel: cachedStatus.channel,
    version: cachedStatus.latest.version,
    size: cachedStatus.latest.apkSize,
  };
}

function onUpdateChange(fn: () => void) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

async function fetchStatus(options: { channel?: UpdateChannel; force?: boolean } = {}) {
  const path = `/api/update/status${query({
    channel: options.channel,
    force: options.force ? "1" : null,
  })}`;
  const status = await api<UpdateStatus>(path);
  cachedStatus = status;
  notify();
  return status;
}

async function checkUpdatesQuietly() {
  try {
    await fetchStatus();
  } catch {
    return;
  }
}

function delay(ms: number) {
  return new Promise<void>((resolve) => setTimeout(resolve, ms));
}

async function waitForServerRestart() {
  const deadline = Date.now() + RESTART_TIMEOUT_MS;
  await delay(RESTART_POLL_MS);
  while (Date.now() < deadline) {
    try {
      const response = await fetch("/api/me", { cache: "no-store" });
      if (response.ok) {
        location.reload();
        return;
      }
    } catch {
      await delay(RESTART_POLL_MS);
      continue;
    }
    await delay(RESTART_POLL_MS);
  }
  applying = false;
  dialogError = "Server is taking longer than expected to restart. Reload the page to reconnect.";
  renderUpdatesDialog();
}

async function refreshDialogStatus(options: { channel?: UpdateChannel; force?: boolean } = {}) {
  checking = true;
  dialogError = null;
  renderUpdatesDialog();
  try {
    await fetchStatus(options);
  } catch (error) {
    dialogError = error instanceof Error ? error.message : String(error);
  } finally {
    checking = false;
    renderUpdatesDialog();
  }
}

async function changeChannel(channel: UpdateChannel) {
  if (checking || applying || cachedStatus?.channel === channel) return;
  checking = true;
  dialogError = null;
  renderUpdatesDialog();
  try {
    await api<{ channel: UpdateChannel }>("/api/update/channel", { method: "POST", body: { channel } });
    await fetchStatus({ channel, force: true });
    toast(`Switched update channel to ${channel}`);
  } catch (error) {
    dialogError = error instanceof Error ? error.message : String(error);
  } finally {
    checking = false;
    renderUpdatesDialog();
  }
}

async function applyUpdate() {
  if (!cachedStatus || applying) return;
  applying = true;
  dialogError = null;
  renderUpdatesDialog();
  try {
    const result = await api<ApplyResult>("/api/update/apply", {
      method: "POST",
      body: { channel: cachedStatus.channel },
    });
    if (result.error) {
      applying = false;
      dialogError = result.error;
      renderUpdatesDialog();
      return;
    }
    if (result.restarting || result.ok) {
      void waitForServerRestart();
      return;
    }
    applying = false;
    renderUpdatesDialog();
  } catch (error) {
    if (error instanceof Error && error.message.includes("Could not reach")) {
      void waitForServerRestart();
      return;
    }
    applying = false;
    dialogError = error instanceof Error ? error.message : String(error);
    renderUpdatesDialog();
  }
}

function channelControl(active: UpdateChannel) {
  const makeOption = (channel: UpdateChannel, label: string) => {
    const node = el("button", {
      className: channel === active ? "segment active" : "segment",
      type: "button",
      textContent: label,
      disabled: checking || applying,
    });
    node.setAttribute("aria-pressed", String(channel === active));
    node.addEventListener("click", () => void changeChannel(channel));
    return node;
  };
  return el("div", { className: "segments update-channels", role: "group", ariaLabel: "Update channel" }, makeOption("stable", "Stable"), makeOption("nightly", "Nightly"));
}

function statusSummary(status: UpdateStatus | null) {
  if (applying) {
    return el(
      "div",
      { className: "update-status" },
      el("p", { className: "update-status-title", textContent: "Installing update and restarting…" }),
      el("p", { className: "update-status-meta", textContent: "This page will reload automatically when Pinit is back." }),
    );
  }
  if (dialogError) {
    return el("div", { className: "update-status" }, el("p", { className: "update-status-title", textContent: dialogError }));
  }
  if (!status && checking) {
    return el("div", { className: "update-status" }, el("p", { className: "update-status-title", textContent: "Checking for updates…" }));
  }
  if (!status) {
    return el("div", { className: "update-status" }, el("p", { className: "update-status-title", textContent: "Unable to check updates right now." }));
  }
  if (status.error) {
    return el("div", { className: "update-status" }, el("p", { className: "update-status-title", textContent: status.error }));
  }

  const parts: HTMLElement[] = [];
  if (status.server.updateAvailable && status.latest) {
    parts.push(
      el("p", {
        className: "update-status-title",
        textContent: `Update available: ${versionText(status.latest.version, status.latest.commit)}`,
      }),
    );
  } else {
    parts.push(el("p", { className: "update-status-title", textContent: "Up to date" }));
  }
  if (status.latest?.notes) {
    parts.push(el("p", { className: "update-notes", textContent: status.latest.notes.trim() }));
  }
  return el("div", { className: "update-status" }, ...parts);
}

function apkDownloadLink(apk: ApkInfo) {
  const size = formatBytes(apk.size);
  const meta = [apk.channel === "nightly" ? "Nightly" : "Stable", apk.version, size].filter(Boolean).join(" · ");
  const link = el(
    "a",
    {
      className: "button secondary update-apk",
      href: apkUrl(apk.channel),
      download: "pinit-android.apk",
    },
    icon(Smartphone),
    el("span", { textContent: `Download Android APK (${meta})` }),
  );
  return link;
}

function renderUpdatesDialog() {
  const dialog = $<HTMLDialogElement>("updates-dialog");
  const close = button("Close", X, () => dialog.close(), { className: "icon-button", iconOnly: true });
  const head = el("div", { className: "dialog-head" }, el("h2", { textContent: "Updates" }), close);

  const channel: UpdateChannel = cachedStatus?.channel ?? "stable";
  const currentVersion = cachedStatus ? versionText(cachedStatus.server.version, cachedStatus.server.commit) : "—";

  const meta = el(
    "div",
    { className: "update-meta" },
    el(
      "div",
      { className: "update-row" },
      el("span", { className: "update-label", textContent: "Current version" }),
      el("span", { className: "update-value", textContent: currentVersion }),
    ),
    el(
      "div",
      { className: "update-row" },
      el("span", { className: "update-label", textContent: "Channel" }),
      channelControl(channel),
    ),
  );

  const checkBtn = button(checking ? "Checking…" : "Check now", RefreshCw, () => void refreshDialogStatus({ channel, force: true }), {
    className: "button secondary",
  });
  checkBtn.disabled = checking || applying;
  checkBtn.classList.toggle("spinning", checking);

  const footer = el("div", { className: "dialog-buttons" }, checkBtn);
  if (cachedStatus?.server.updateAvailable) {
    const updateBtn = button(applying ? "Updating…" : "Update now", Download, () => void applyUpdate(), {
      className: "button primary",
    });
    updateBtn.disabled = checking || applying;
    footer.append(updateBtn);
  }

  const apk = latestApkInfo();
  const children: HTMLElement[] = [head, meta, statusSummary(cachedStatus)];
  if (apk) children.push(apkDownloadLink(apk));
  children.push(footer);
  dialog.replaceChildren(...children);
}

function openUpdatesDialog() {
  const dialog = $<HTMLDialogElement>("updates-dialog");
  dialogError = null;
  renderUpdatesDialog();
  if (!dialog.open) dialog.showModal();
  if (!cachedStatus && !checking) void refreshDialogStatus();
}

function updateSidebarBadge() {
  const node = document.getElementById("updates-button");
  if (!node) return;
  let dot = node.querySelector<HTMLElement>(".update-dot");
  if (hasAvailableUpdate()) {
    if (!dot) {
      dot = el("span", { className: "update-dot", ariaLabel: "Update available" });
      node.append(dot);
    }
  } else {
    dot?.remove();
  }
}

function setUpUpdates() {
  const updatesButton = $("updates-button");
  updatesButton.prepend(icon(ArrowUpCircle));
  updatesButton.addEventListener("click", () => {
    try {
      openUpdatesDialog();
    } catch (error) {
      toastError(error);
    }
  });
  onUpdateChange(updateSidebarBadge);
  updateSidebarBadge();
}

export {
  apkDownloadLink,
  checkUpdatesQuietly,
  hasAvailableUpdate,
  latestApkInfo,
  onUpdateChange,
  openUpdatesDialog,
  setUpUpdates,
};
export type { ApkInfo, UpdateChannel, UpdateStatus };

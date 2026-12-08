import { Smartphone } from "lucide";
import { api, query } from "./api.ts";
import { el, icon } from "./dom.ts";
import { preferences } from "./preferences.ts";
import { toast } from "./toast.ts";

type UpdateChannel = "stable" | "nightly";

interface LatestRelease {
  version: string;
  versionCode: number;
  commit: string;
  publishedAt: string | null;
  notes: string | null;
  hasApk: boolean;
  apkSize: number | null;
  apkSha256?: string | null;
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
  sha256: string | null;
}

const RESTART_POLL_MS = 1500;
const RESTART_TIMEOUT_MS = 60_000;

let cachedStatus: UpdateStatus | null = null;
let checking = false;
let applying = false;
let lastError: string | null = null;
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

function updateState() {
  return { status: cachedStatus, checking, applying, error: lastError };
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
    sha256: cachedStatus.latest.apkSha256 ?? null,
  };
}

function onUpdateChange(fn: () => void) {
  listeners.add(fn);
  return () => {
    listeners.delete(fn);
  };
}

async function fetchStatus(options: { channel?: UpdateChannel; force?: boolean } = {}) {
  const path = `/api/update/status${query({
    channel: options.channel,
    force: options.force ? "1" : null,
  })}`;
  const status = await api<UpdateStatus>(path);
  cachedStatus = status;
  lastError = null;
  notify();
  return status;
}

async function checkUpdatesQuietly() {
  if (!preferences().autoCheckUpdates) return;
  try {
    await fetchStatus();
  } catch {
    return;
  }
}

async function checkForUpdates(options: { channel?: UpdateChannel; force?: boolean } = {}) {
  if (checking || applying) return cachedStatus;
  checking = true;
  lastError = null;
  notify();
  try {
    return await fetchStatus({ ...options, force: options.force ?? true });
  } catch (error) {
    lastError = error instanceof Error ? error.message : String(error);
    return null;
  } finally {
    checking = false;
    notify();
  }
}

async function changeUpdateChannel(channel: UpdateChannel) {
  if (checking || applying || cachedStatus?.channel === channel) return;
  checking = true;
  lastError = null;
  notify();
  try {
    await api<{ channel: UpdateChannel }>("/api/update/channel", { method: "POST", body: { channel } });
    await fetchStatus({ channel, force: true });
    toast(`Switched update channel to ${channel === "nightly" ? "Nightly" : "Stable"}`);
  } catch (error) {
    lastError = error instanceof Error ? error.message : String(error);
  } finally {
    checking = false;
    notify();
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
  lastError = "Server is taking longer than expected to restart. Reload the page to reconnect.";
  notify();
}

async function applyUpdate() {
  if (!cachedStatus || applying) return;
  applying = true;
  lastError = null;
  notify();
  try {
    const result = await api<ApplyResult>("/api/update/apply", {
      method: "POST",
      body: { channel: cachedStatus.channel },
    });
    if (result.error) {
      applying = false;
      lastError = result.error;
      notify();
      return;
    }
    if (result.restarting || result.ok) {
      void waitForServerRestart();
      return;
    }
    applying = false;
    notify();
  } catch (error) {
    if (error instanceof Error && error.message.includes("Could not reach")) {
      void waitForServerRestart();
      return;
    }
    applying = false;
    lastError = error instanceof Error ? error.message : String(error);
    notify();
  }
}

function apkDownloadLink(apk: ApkInfo) {
  const size = formatBytes(apk.size);
  const meta = [apk.channel === "nightly" ? "Nightly" : "Stable", apk.version, size].filter(Boolean).join(" · ");
  return el(
    "a",
    {
      className: "button secondary update-apk",
      href: apkUrl(apk.channel),
      download: "pinit-android.apk",
    },
    icon(Smartphone),
    el("span", { textContent: `Download Android APK (${meta})` }),
  );
}

export {
  apkDownloadLink,
  applyUpdate,
  changeUpdateChannel,
  checkForUpdates,
  checkUpdatesQuietly,
  formatBytes,
  hasAvailableUpdate,
  latestApkInfo,
  onUpdateChange,
  shortCommit,
  updateState,
  versionText,
};
export type { ApkInfo, LatestRelease, UpdateChannel, UpdateStatus };

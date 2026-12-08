import path from "node:path";
import { defaultLogger } from "./diagnostics.ts";
import { HttpError } from "./http-error.ts";
import { DATA_DIR, ROOT, WEB_BUILD_DIR, WEB_ENTRY } from "./paths.ts";
import { readJsonSafe, writeJsonAtomic } from "./state-file.ts";

type UpdateChannel = "stable" | "nightly";

interface LatestRelease {
  version: string;
  versionCode: number;
  commit: string;
  publishedAt: string;
  notes: string;
  hasApk: boolean;
  apkSize: number;
  apkSha256?: string;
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
  checkedAt: string;
  error?: string;
}

interface ApplyUpdateResult {
  ok: true;
  restarting: boolean;
  version: string;
  commit: string;
}

interface StatusQuery {
  channel?: unknown;
  currentVersion?: string | null;
  currentVersionCode?: number | null;
  force?: boolean;
}

interface GitHubAsset {
  name: string;
  url: string;
  size: number;
}

interface GitHubRelease {
  tag_name: string;
  draft: boolean;
  prerelease: boolean;
  published_at?: string;
  created_at?: string;
  target_commitish?: string;
  body?: string;
  assets?: GitHubAsset[];
}

interface ReleaseManifest {
  version?: string;
  versionCode?: number;
  commit?: string;
  publishedAt?: string;
  notes?: string;
  apkSize?: number;
  apkSha256?: string;
}

interface ResolvedRelease {
  tagName: string;
  latest: LatestRelease;
  apkAssetUrl: string | null;
}

interface CommandResult {
  exitCode: number;
  stdout: string;
  stderr: string;
}

interface UpdaterDeps {
  repo?: string;
  channelFile?: string;
  rootDir?: string;
  fetchImpl?: typeof fetch;
  runCommand?: (args: string[], cwd?: string) => Promise<CommandResult>;
  resolveToken?: () => Promise<string | null>;
  onRestart?: () => void;
  now?: () => number;
}

const DEFAULT_REPO = "vaakx-dev/pinit";
const GITHUB_API = "https://api.github.com";
const CACHE_TTL_MS = 2 * 60_000;
const REQUEST_TIMEOUT_MS = 10_000;
const APK_FILENAME = "pinit-android.apk";
const MANIFEST_FILENAME = "update-manifest.json";
const APK_CONTENT_TYPE = "application/vnd.android.package-archive";
const SHA256_HEX_RE = /^[0-9a-f]{64}$/i;
const DEFAULT_RATE_LIMIT_BACKOFF_MS = 60_000;

function normalizeSha256(value: unknown): string | undefined {
  if (typeof value !== "string") return undefined;
  const trimmed = value.trim().toLowerCase();
  return SHA256_HEX_RE.test(trimmed) ? trimmed : undefined;
}

function parseRateLimitUntil(headers: Headers, nowMs: number): number | null {
  const retryAfter = headers.get("retry-after");
  if (retryAfter) {
    const seconds = Number(retryAfter);
    if (Number.isFinite(seconds) && seconds > 0) return nowMs + seconds * 1000;
  }
  const reset = headers.get("x-ratelimit-reset");
  if (reset) {
    const epochSec = Number(reset);
    if (Number.isFinite(epochSec) && epochSec > 0) {
      const target = epochSec * 1000;
      return target > nowMs ? target : nowMs + DEFAULT_RATE_LIMIT_BACKOFF_MS;
    }
  }
  return null;
}

function isRateLimitedResponse(response: Response): boolean {
  if (response.status === 429) return true;
  if (response.status !== 403) return false;
  return (
    response.headers.get("x-ratelimit-remaining") === "0" ||
    response.headers.has("retry-after") ||
    response.headers.has("x-ratelimit-reset")
  );
}

function isUpdateChannel(value: unknown): value is UpdateChannel {
  return value === "stable" || value === "nightly";
}

function parseChannel(value: unknown, fallback: UpdateChannel): UpdateChannel {
  if (value === undefined || value === null || value === "") return fallback;
  if (isUpdateChannel(value)) return value;
  throw new HttpError(400, 'Channel must be "stable" or "nightly"');
}

function normalizeVersion(version: string): string {
  return version.trim().replace(/^v/i, "");
}

function commitsMatch(localCommit: string, remoteCommit: string): boolean {
  const a = localCommit.trim().toLowerCase();
  const b = remoteCommit.trim().toLowerCase();
  if (!a || !b) return false;
  return a === b || a.startsWith(b) || b.startsWith(a);
}

function selectRelease(releases: GitHubRelease[], channel: UpdateChannel): GitHubRelease | null {
  const published = releases.filter((release) => !release.draft);
  if (channel === "stable") {
    return published.find((release) => !release.prerelease) ?? null;
  }
  const nightlyTag = published.find((release) => release.tag_name.toLowerCase() === "nightly");
  if (nightlyTag) return nightlyTag;
  return published.find((release) => release.prerelease) ?? null;
}

function findApkAsset(assets: GitHubAsset[]): GitHubAsset | null {
  return (
    assets.find((asset) => asset.name === APK_FILENAME) ??
    assets.find((asset) => asset.name.toLowerCase().endsWith(".apk")) ??
    null
  );
}

function isServerUpdateAvailable(server: { version: string; commit: string }, latest: LatestRelease | null): boolean {
  if (!latest) return false;
  if (server.commit && latest.commit) return !commitsMatch(server.commit, latest.commit);
  if (latest.version && server.version) return normalizeVersion(latest.version) !== normalizeVersion(server.version);
  return false;
}

function isAndroidUpdateAvailable(
  latest: LatestRelease | null,
  currentVersion: string | null | undefined,
  currentVersionCode: number | null | undefined,
): boolean {
  if (!latest || !latest.hasApk) return false;
  if (typeof currentVersionCode === "number" && Number.isFinite(currentVersionCode) && currentVersionCode > 0 && latest.versionCode > 0) {
    return latest.versionCode > currentVersionCode;
  }
  const normalizedCurrent = currentVersion ? normalizeVersion(currentVersion) : "";
  if (!normalizedCurrent) return false;
  if (latest.commit && commitsMatch(normalizedCurrent, latest.commit)) return false;
  return normalizeVersion(latest.version) !== normalizedCurrent;
}

async function defaultRunCommand(args: string[], cwd = ROOT): Promise<CommandResult> {
  const proc = Bun.spawn(args, { cwd, stdout: "pipe", stderr: "pipe" });
  const [exitCode, stdout, stderr] = await Promise.all([
    proc.exited,
    new Response(proc.stdout).text(),
    new Response(proc.stderr).text(),
  ]);
  return { exitCode, stdout: stdout.trim(), stderr: stderr.trim() };
}

function createUpdater(deps: UpdaterDeps = {}) {
  const repo = deps.repo ?? process.env.PINIT_UPDATE_REPO ?? DEFAULT_REPO;
  const channelFile = deps.channelFile ?? path.join(DATA_DIR, "update-channel.json");
  const rootDir = deps.rootDir ?? ROOT;
  const fetchImpl = deps.fetchImpl ?? fetch;
  const runCommand = deps.runCommand ?? defaultRunCommand;
  const now = deps.now ?? Date.now;
  const onRestart =
    deps.onRestart ??
    (() => {
      setTimeout(() => process.exit(0), 500);
    });

  let cachedGhToken: string | null | undefined;
  let rateLimitedUntil = 0;
  const releaseCache = new Map<UpdateChannel, { cachedAt: number; resolved: ResolvedRelease | null }>();

  async function githubToken(): Promise<string | null> {
    if (deps.resolveToken) return deps.resolveToken();
    const fromEnv = (process.env.PINIT_GITHUB_TOKEN || process.env.GITHUB_TOKEN || "").trim();
    if (fromEnv) return fromEnv;
    if (cachedGhToken !== undefined) return cachedGhToken;
    const gh = Bun.which("gh");
    if (!gh) {
      cachedGhToken = null;
      return null;
    }
    try {
      const result = await runCommand([gh, "auth", "token"], rootDir);
      cachedGhToken = result.exitCode === 0 && result.stdout ? result.stdout : null;
    } catch {
      cachedGhToken = null;
    }
    return cachedGhToken;
  }

  async function githubHeaders(accept: string): Promise<Record<string, string>> {
    const headers: Record<string, string> = {
      Accept: accept,
      "User-Agent": "pinit-updater",
      "X-GitHub-Api-Version": "2022-11-28",
    };
    const token = await githubToken();
    if (token) headers.Authorization = `Bearer ${token}`;
    return headers;
  }

  async function fetchAsset(assetUrl: string): Promise<Response> {
    const headers = await githubHeaders("application/octet-stream");
    const response = await fetchImpl(assetUrl, {
      headers,
      redirect: "manual",
      signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
    });
    if (response.status >= 300 && response.status < 400) {
      const location = response.headers.get("location");
      if (!location) throw new HttpError(502, "GitHub asset redirect missing location");
      return fetchImpl(location, { signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS) });
    }
    return response;
  }

  async function readChannel(): Promise<UpdateChannel> {
    return readJsonSafe<UpdateChannel>(
      channelFile,
      (raw) => {
        if (!raw || typeof raw !== "object") return null;
        const candidate = (raw as { channel?: unknown }).channel;
        return isUpdateChannel(candidate) ? candidate : null;
      },
      "stable",
    );
  }

  async function setChannel(value: unknown): Promise<UpdateChannel> {
    if (!isUpdateChannel(value)) throw new HttpError(400, 'Channel must be "stable" or "nightly"');
    await writeJsonAtomic(channelFile, { channel: value });
    return value;
  }

  async function localServerInfo(): Promise<{ version: string; commit: string }> {
    let version = "";
    try {
      const pkg = (await Bun.file(path.join(rootDir, "package.json")).json()) as { version?: unknown };
      if (typeof pkg.version === "string" && pkg.version.trim()) version = pkg.version.trim();
    } catch {}

    let commit = "";
    try {
      const rev = await runCommand(["git", "rev-parse", "--short", "HEAD"], rootDir);
      if (rev.exitCode === 0) commit = rev.stdout;
    } catch {}

    if (!version) {
      try {
        const tag = await runCommand(["git", "describe", "--tags", "--abbrev=0"], rootDir);
        if (tag.exitCode === 0 && tag.stdout) version = normalizeVersion(tag.stdout);
      } catch {}
    }

    return { version: version || "0.1.0", commit };
  }

  async function readManifest(asset: GitHubAsset | undefined): Promise<ReleaseManifest | null> {
    if (!asset) return null;
    try {
      const response = await fetchAsset(asset.url);
      if (!response.ok) return null;
      return (await response.json()) as ReleaseManifest;
    } catch {
      return null;
    }
  }

  async function resolveRelease(channel: UpdateChannel, force: boolean): Promise<ResolvedRelease | null> {
    const cached = releaseCache.get(channel);
    const currentNow = now();
    if (!force && cached && currentNow - cached.cachedAt < CACHE_TTL_MS) {
      return cached.resolved;
    }
    if (currentNow < rateLimitedUntil) {
      if (cached) return cached.resolved;
      const waitSec = Math.max(1, Math.ceil((rateLimitedUntil - currentNow) / 1000));
      throw new HttpError(429, `GitHub API rate limit active; try again in ${waitSec}s`);
    }

    const headers = await githubHeaders("application/vnd.github+json");
    const response = await fetchImpl(`${GITHUB_API}/repos/${repo}/releases?per_page=20`, {
      headers,
      signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
    });
    if (isRateLimitedResponse(response)) {
      const until = parseRateLimitUntil(response.headers, currentNow) ?? currentNow + DEFAULT_RATE_LIMIT_BACKOFF_MS;
      rateLimitedUntil = Math.max(rateLimitedUntil, until);
      const waitSec = Math.max(1, Math.ceil((rateLimitedUntil - currentNow) / 1000));
      void defaultLogger.warn(`GitHub Releases rate-limited (HTTP ${response.status}); backing off for ${waitSec}s`);
      throw new HttpError(429, `GitHub API rate limit reached; try again in ${waitSec}s`);
    }
    if (!response.ok) {
      throw new HttpError(502, `GitHub Releases returned HTTP ${response.status}`);
    }

    const releases = (await response.json()) as GitHubRelease[];
    const match = selectRelease(Array.isArray(releases) ? releases : [], channel);
    if (!match) {
      releaseCache.set(channel, { cachedAt: now(), resolved: null });
      return null;
    }

    const assets = match.assets ?? [];
    const manifestAsset = assets.find((asset) => asset.name === MANIFEST_FILENAME);
    const apkAsset = findApkAsset(assets);
    const manifest = await readManifest(manifestAsset);

    const version = normalizeVersion(manifest?.version || match.tag_name);
    const versionCode = typeof manifest?.versionCode === "number" && Number.isFinite(manifest.versionCode) ? manifest.versionCode : 0;
    const commit = (manifest?.commit || match.target_commitish || "").trim();
    const publishedAt = manifest?.publishedAt || match.published_at || match.created_at || "";
    const notes = (manifest?.notes ?? match.body ?? "").trim();
    const apkSize = apkAsset?.size ?? manifest?.apkSize ?? 0;
    const apkSha256 = normalizeSha256(manifest?.apkSha256);

    const resolved: ResolvedRelease = {
      tagName: match.tag_name,
      apkAssetUrl: apkAsset?.url ?? null,
      latest: {
        version,
        versionCode,
        commit,
        publishedAt,
        notes,
        hasApk: apkAsset !== null,
        apkSize,
        ...(apkSha256 ? { apkSha256 } : {}),
      },
    };
    releaseCache.set(channel, { cachedAt: now(), resolved });
    return resolved;
  }

  async function getStatus(query: StatusQuery = {}): Promise<UpdateStatus> {
    const savedChannel = await readChannel();
    const channel = parseChannel(query.channel, savedChannel);
    const serverInfo = await localServerInfo();
    const checkedAt = new Date(now()).toISOString();

    try {
      const resolved = await resolveRelease(channel, Boolean(query.force));
      const latest = resolved?.latest ?? null;
      return {
        channel,
        server: {
          ...serverInfo,
          updateAvailable: isServerUpdateAvailable(serverInfo, latest),
        },
        latest,
        androidUpdateAvailable: isAndroidUpdateAvailable(latest, query.currentVersion, query.currentVersionCode),
        checkedAt,
        ...(latest ? {} : { error: `No ${channel} release published yet` }),
      };
    } catch (error) {
      return {
        channel,
        server: { ...serverInfo, updateAvailable: false },
        latest: null,
        androidUpdateAvailable: false,
        checkedAt,
        error: error instanceof Error ? error.message : String(error),
      };
    }
  }

  async function runOrThrow(args: string[], label: string): Promise<string> {
    const result = await runCommand(args, rootDir);
    if (result.exitCode !== 0) {
      throw new HttpError(500, `${label} failed: ${result.stderr || result.stdout || `exit ${result.exitCode}`}`);
    }
    return result.stdout;
  }

  async function lockfileRef(): Promise<string> {
    for (const file of ["bun.lock", "bun.lockb"]) {
      const result = await runCommand(["git", "rev-parse", `HEAD:${file}`], rootDir);
      if (result.exitCode === 0) return result.stdout;
    }
    return "";
  }

  async function apply(requestedChannel?: unknown): Promise<ApplyUpdateResult> {
    const channel = parseChannel(requestedChannel, await readChannel());
    const status = await runCommand(["git", "status", "--porcelain"], rootDir);
    if (status.exitCode !== 0) {
      throw new HttpError(500, `Could not check git status: ${status.stderr || status.stdout}`);
    }
    if (status.stdout.length > 0) {
      throw new HttpError(409, "Cannot apply update while there are uncommitted local changes");
    }

    const beforeLock = await lockfileRef();
    await runOrThrow(["git", "fetch", "origin", "--tags"], "git fetch");

    if (channel === "nightly") {
      const hasMain = (await runCommand(["git", "rev-parse", "--verify", "origin/main"], rootDir)).exitCode === 0;
      const target = hasMain ? "origin/main" : "origin/master";
      await runOrThrow(["git", "merge", "--ff-only", target], "git merge");
    } else {
      const resolved = await resolveRelease("stable", true);
      if (!resolved) throw new HttpError(404, "No stable release tag available to apply");
      const merge = await runCommand(["git", "merge", "--ff-only", resolved.tagName], rootDir);
      if (merge.exitCode !== 0) {
        await runOrThrow(["git", "checkout", resolved.tagName], "git checkout");
      }
    }

    const afterLock = await lockfileRef();
    if (afterLock && afterLock !== beforeLock) {
      await runOrThrow([process.execPath, "install", "--frozen-lockfile"], "bun install");
    }
    await runOrThrow([process.execPath, "build", WEB_ENTRY, "--outdir", WEB_BUILD_DIR, "--minify"], "bun build");

    releaseCache.clear();
    const updated = await localServerInfo();
    onRestart();
    return {
      ok: true,
      restarting: true,
      version: updated.version,
      commit: updated.commit,
    };
  }

  async function streamApk(requestedChannel?: unknown): Promise<Response> {
    const channel = parseChannel(requestedChannel, await readChannel());
    let resolved = await resolveRelease(channel, false);
    if (!resolved?.apkAssetUrl) {
      resolved = await resolveRelease(channel, true);
    }
    if (!resolved?.apkAssetUrl) {
      throw new HttpError(404, `No Android APK found for the ${channel} channel`);
    }

    const upstream = await fetchAsset(resolved.apkAssetUrl);
    if (!upstream.ok || !upstream.body) {
      throw new HttpError(502, `Could not download APK from GitHub (HTTP ${upstream.status})`);
    }

    const headers = new Headers({
      "Content-Type": APK_CONTENT_TYPE,
      "Content-Disposition": `attachment; filename="${APK_FILENAME}"`,
      "Cache-Control": "no-store",
    });

    const expectedSha256 = resolved.latest.apkSha256;
    if (expectedSha256) {
      const bytes = new Uint8Array(await upstream.arrayBuffer());
      const actualSha256 = new Bun.CryptoHasher("sha256").update(bytes).digest("hex");
      if (actualSha256 !== expectedSha256) {
        void defaultLogger.error(`APK SHA-256 mismatch for ${channel}: expected ${expectedSha256}, got ${actualSha256}`);
        throw new HttpError(502, "Downloaded APK failed SHA-256 integrity verification");
      }
      headers.set("Content-Length", String(bytes.byteLength));
      headers.set("X-Pinit-Apk-Sha256", expectedSha256);
      return new Response(bytes, { status: 200, headers });
    }

    const contentLength = upstream.headers.get("content-length") || (resolved.latest.apkSize > 0 ? String(resolved.latest.apkSize) : "");
    if (contentLength) headers.set("Content-Length", contentLength);

    return new Response(upstream.body, { status: 200, headers });
  }

  return {
    getStatus,
    readChannel,
    setChannel,
    apply,
    streamApk,
  };
}

const defaultUpdater = createUpdater();

export {
  createUpdater,
  defaultUpdater,
  type ApplyUpdateResult,
  type LatestRelease,
  type UpdateChannel,
  type UpdateStatus,
};

import { afterEach, describe, expect, test } from "bun:test";
import { mkdtempSync, rmSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { HttpError } from "./http-error.ts";
import { createUpdater } from "./updater.ts";

const tempDirs: string[] = [];

function makeTempDir() {
  const dir = mkdtempSync(path.join(os.tmpdir(), "pinit-updater-test-"));
  tempDirs.push(dir);
  return dir;
}

function mockFetch(handler: (input: string | URL | Request, init?: RequestInit) => Promise<Response>): typeof fetch {
  return Object.assign(handler, { preconnect: fetch.preconnect });
}

afterEach(() => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    if (dir) rmSync(dir, { recursive: true, force: true });
  }
});

const SAMPLE_RELEASES = [
  {
    tag_name: "v9.9.9-draft",
    draft: true,
    prerelease: false,
    published_at: "2026-12-08T01:00:00Z",
    body: "Draft release",
    assets: [],
  },
  {
    tag_name: "nightly",
    draft: false,
    prerelease: true,
    published_at: "2026-12-08T00:30:00Z",
    target_commitish: "abc1234",
    body: "Nightly notes",
    assets: [
      { name: "update-manifest.json", url: "https://api.github.com/repos/vaakx-dev/pinit/releases/assets/101", size: 120 },
      { name: "pinit-android.apk", url: "https://api.github.com/repos/vaakx-dev/pinit/releases/assets/102", size: 1104527 },
    ],
  },
  {
    tag_name: "v1.2.0",
    draft: false,
    prerelease: false,
    published_at: "2026-12-07T12:00:00Z",
    target_commitish: "def5678",
    body: "Stable release notes",
    assets: [
      { name: "update-manifest.json", url: "https://api.github.com/repos/vaakx-dev/pinit/releases/assets/201", size: 120 },
      { name: "pinit-android.apk", url: "https://api.github.com/repos/vaakx-dev/pinit/releases/assets/202", size: 980000 },
    ],
  },
];

describe("updater", () => {
  test("selects stable vs nightly releases, parses manifest, caches, and compares versionCode", async () => {
    const dir = makeTempDir();
    let releaseCalls = 0;
    let clock = 1_700_000_000_000;

    const updater = createUpdater({
      channelFile: path.join(dir, "update-channel.json"),
      rootDir: dir,
      now: () => clock,
      resolveToken: async () => "ghp_secret_test_token",
      runCommand: async (args) => {
        if (args[1] === "rev-parse") return { exitCode: 0, stdout: "def5678", stderr: "" };
        return { exitCode: 1, stdout: "", stderr: "" };
      },
      fetchImpl: mockFetch(async (input, init) => {
        const url = String(input);
        const headers = new Headers(init?.headers);
        expect(headers.get("Authorization")).toBe("Bearer ghp_secret_test_token");

        if (url.includes("/releases?per_page=20")) {
          releaseCalls += 1;
          return Response.json(SAMPLE_RELEASES);
        }
        if (url.endsWith("/assets/201")) {
          return Response.json({ version: "1.2.0", versionCode: 120, commit: "def5678", notes: "Stable manifest" });
        }
        if (url.endsWith("/assets/101")) {
          return Response.json({ version: "1.3.0-nightly", versionCode: 130, commit: "abc1234", notes: "Nightly manifest" });
        }
        return new Response("Not found", { status: 404 });
      }),
    });

    const stableOlderPhone = await updater.getStatus({ channel: "stable", currentVersionCode: 110 });
    expect(stableOlderPhone.channel).toBe("stable");
    expect(stableOlderPhone.server.updateAvailable).toBe(false);
    expect(stableOlderPhone.latest?.version).toBe("1.2.0");
    expect(stableOlderPhone.latest?.versionCode).toBe(120);
    expect(stableOlderPhone.latest?.hasApk).toBe(true);
    expect(stableOlderPhone.latest?.apkSize).toBe(980000);
    expect(stableOlderPhone.androidUpdateAvailable).toBe(true);
    expect(releaseCalls).toBe(1);

    const stableCurrentPhone = await updater.getStatus({ channel: "stable", currentVersionCode: 120 });
    expect(stableCurrentPhone.androidUpdateAvailable).toBe(false);
    expect(releaseCalls).toBe(1);

    const stableForced = await updater.getStatus({ channel: "stable", currentVersionCode: 120, force: true });
    expect(stableForced.latest?.version).toBe("1.2.0");
    expect(releaseCalls).toBe(2);

    const nightly = await updater.getStatus({ channel: "nightly", currentVersionCode: 125 });
    expect(nightly.channel).toBe("nightly");
    expect(nightly.server.updateAvailable).toBe(true);
    expect(nightly.latest?.version).toBe("1.3.0-nightly");
    expect(nightly.latest?.versionCode).toBe(130);
    expect(nightly.androidUpdateAvailable).toBe(true);

    const nightlyByVersionString = await updater.getStatus({ channel: "nightly", currentVersion: "1.2.0" });
    expect(nightlyByVersionString.androidUpdateAvailable).toBe(true);

    clock += 125_000;
    await updater.getStatus({ channel: "stable" });
    expect(releaseCalls).toBe(4);
  });

  test("persists update channel and rejects invalid values", async () => {
    const dir = makeTempDir();
    const channelFile = path.join(dir, "update-channel.json");
    const updater = createUpdater({ channelFile, rootDir: dir });

    expect(await updater.readChannel()).toBe("stable");
    expect(await updater.setChannel("nightly")).toBe("nightly");
    expect(await updater.readChannel()).toBe("nightly");

    const secondInstance = createUpdater({ channelFile, rootDir: dir });
    expect(await secondInstance.readChannel()).toBe("nightly");

    await expect(updater.setChannel("beta")).rejects.toBeInstanceOf(HttpError);
  });

  test("refuses apply() with 409 when git working tree is dirty and runs clean nightly update", async () => {
    const dir = makeTempDir();
    const ran: string[][] = [];
    let dirty = true;
    let restarted = false;
    let lockHash = "lock-v1";

    const updater = createUpdater({
      channelFile: path.join(dir, "update-channel.json"),
      rootDir: dir,
      onRestart: () => {
        restarted = true;
      },
      runCommand: async (args) => {
        ran.push(args);
        if (args[0] === "git" && args[1] === "status") {
          return { exitCode: 0, stdout: dirty ? " M server/routes.ts" : "", stderr: "" };
        }
        if (args[0] === "git" && args[1] === "rev-parse" && args[2] === "HEAD:bun.lock") {
          return { exitCode: 0, stdout: lockHash, stderr: "" };
        }
        if (args[0] === "git" && args[1] === "merge") {
          lockHash = "lock-v2";
          return { exitCode: 0, stdout: "Fast-forward", stderr: "" };
        }
        if (args[0] === "git" && args[1] === "rev-parse" && args[2] === "--short") {
          return { exitCode: 0, stdout: "abc1234", stderr: "" };
        }
        return { exitCode: 0, stdout: "", stderr: "" };
      },
    });

    try {
      await updater.apply("nightly");
      throw new Error("Expected apply to reject on dirty tree");
    } catch (error) {
      expect(error).toBeInstanceOf(HttpError);
      expect((error as HttpError).status).toBe(409);
    }
    expect(ran).toHaveLength(1);
    expect(restarted).toBe(false);

    dirty = false;
    const result = await updater.apply("nightly");
    expect(result).toEqual({ ok: true, restarting: true, version: "0.1.0", commit: "abc1234" });
    expect(restarted).toBe(true);
    expect(ran.some((cmd) => cmd[0] === "git" && cmd[1] === "fetch")).toBe(true);
    expect(ran.some((cmd) => cmd[0] === "git" && cmd[1] === "merge" && cmd[2] === "--ff-only")).toBe(true);
    expect(ran.some((cmd) => cmd[1] === "install" && cmd[2] === "--frozen-lockfile")).toBe(true);
    expect(ran.some((cmd) => cmd[1] === "build")).toBe(true);
  });

  test("streams APK through server proxy without leaking GitHub auth to redirect target", async () => {
    const dir = makeTempDir();
    const apkPayload = new Uint8Array([0x50, 0x4b, 0x03, 0x04, 1, 2, 3, 4]);
    let s3SawAuthHeader = false;

    const updater = createUpdater({
      channelFile: path.join(dir, "update-channel.json"),
      rootDir: dir,
      resolveToken: async () => "ghp_private_token",
      fetchImpl: mockFetch(async (input, init) => {
        const url = String(input);
        const headers = new Headers(init?.headers);
        if (url.includes("/releases?per_page=20")) {
          return Response.json(SAMPLE_RELEASES);
        }
        if (url.endsWith("/assets/101")) {
          return Response.json({ version: "1.3.0-nightly", versionCode: 130, commit: "abc1234" });
        }
        if (url.endsWith("/assets/102")) {
          expect(headers.get("Authorization")).toBe("Bearer ghp_private_token");
          expect(headers.get("Accept")).toBe("application/octet-stream");
          return new Response(null, {
            status: 302,
            headers: { Location: "https://objects.githubusercontent.com/signed-apk" },
          });
        }
        if (url === "https://objects.githubusercontent.com/signed-apk") {
          s3SawAuthHeader = headers.has("Authorization");
          return new Response(apkPayload, {
            status: 200,
            headers: { "Content-Length": String(apkPayload.byteLength) },
          });
        }
        return new Response("Not found", { status: 404 });
      }),
    });

    const response = await updater.streamApk("nightly");
    expect(response.status).toBe(200);
    expect(response.headers.get("Content-Type")).toBe("application/vnd.android.package-archive");
    expect(response.headers.get("Content-Disposition")).toBe('attachment; filename="pinit-android.apk"');
    expect(response.headers.get("Content-Length")).toBe(String(apkPayload.byteLength));
    expect(s3SawAuthHeader).toBe(false);
    expect(new Uint8Array(await response.arrayBuffer())).toEqual(apkPayload);
  });

  test("verifies apkSha256, sets X-Pinit-Apk-Sha256 header, and rejects mismatched bytes", async () => {
    const dir = makeTempDir();
    const apkPayload = new Uint8Array([0x50, 0x4b, 0x03, 0x04, 9, 8, 7, 6]);
    const validSha = new Bun.CryptoHasher("sha256").update(apkPayload).digest("hex");
    let serveCorrupted = false;

    const updater = createUpdater({
      channelFile: path.join(dir, "update-channel.json"),
      rootDir: dir,
      resolveToken: async () => "ghp_test_sha",
      fetchImpl: mockFetch(async (input) => {
        const url = String(input);
        if (url.includes("/releases?per_page=20")) return Response.json(SAMPLE_RELEASES);
        if (url.endsWith("/assets/101")) {
          return Response.json({ version: "1.3.0-nightly", versionCode: 130, commit: "abc1234", apkSha256: validSha });
        }
        if (url.endsWith("/assets/102")) {
          const body = serveCorrupted ? new Uint8Array([0, 1, 2, 3]) : apkPayload;
          return new Response(body, { status: 200 });
        }
        return new Response("Not found", { status: 404 });
      }),
    });

    const status = await updater.getStatus({ channel: "nightly" });
    expect(status.latest?.apkSha256).toBe(validSha);

    const okRes = await updater.streamApk("nightly");
    expect(okRes.status).toBe(200);
    expect(okRes.headers.get("X-Pinit-Apk-Sha256")).toBe(validSha);
    expect(new Uint8Array(await okRes.arrayBuffer())).toEqual(apkPayload);

    serveCorrupted = true;
    await expect(updater.streamApk("nightly")).rejects.toBeInstanceOf(HttpError);
  });

  test("backs off on GitHub 429/403 rate limits and quarantines corrupt channel file", async () => {
    const dir = makeTempDir();
    const channelFile = path.join(dir, "update-channel.json");
    await Bun.write(channelFile, "{not valid json");

    let calls = 0;
    let clock = 1_700_000_000_000;
    const updater = createUpdater({
      channelFile,
      rootDir: dir,
      now: () => clock,
      resolveToken: async () => null,
      fetchImpl: mockFetch(async () => {
        calls += 1;
        return new Response("rate limited", {
          status: 403,
          headers: { "x-ratelimit-remaining": "0", "retry-after": "120" },
        });
      }),
    });

    expect(await updater.readChannel()).toBe("stable");
    expect(await Bun.file(`${channelFile}.corrupt`).exists()).toBe(true);

    const first = await updater.getStatus({ channel: "stable" });
    expect(first.latest).toBeNull();
    expect(first.error).toContain("rate limit");
    expect(calls).toBe(1);

    clock += 10_000;
    const duringBackoff = await updater.getStatus({ channel: "stable", force: true });
    expect(duringBackoff.error).toContain("rate limit");
    expect(calls).toBe(1);
  });
});

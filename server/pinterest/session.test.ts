import { Database } from "bun:sqlite";
import { afterEach, describe, expect, it } from "bun:test";
import { mkdir, mkdtemp, rm, utimes } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { readFirefoxSession } from "./session.ts";

const tempDirs: string[] = [];

async function createProfileDir(cookies: [name: string, value: string][]) {
  const root = await mkdtemp(path.join(os.tmpdir(), "pinit-session-test-"));
  tempDirs.push(root);
  const profile = path.join(root, "default.profile");
  await mkdir(profile, { recursive: true });
  const dbPath = path.join(profile, "cookies.sqlite");
  const db = new Database(dbPath);
  try {
    db.run("PRAGMA journal_mode = WAL");
    db.run(`
      CREATE TABLE moz_cookies (
        host TEXT NOT NULL,
        name TEXT NOT NULL,
        value TEXT NOT NULL,
        originAttributes TEXT NOT NULL
      )
    `);
    const insert = db.query("INSERT INTO moz_cookies (host, name, value, originAttributes) VALUES (?, ?, ?, ?)");
    for (const [name, value] of cookies) {
      insert.run(".pinterest.com", name, value, "");
    }
  } finally {
    db.close();
  }
  return { root, dbPath };
}

afterEach(async () => {
  while (tempDirs.length > 0) {
    await rm(tempDirs.pop()!, { recursive: true, force: true });
  }
});

describe("readFirefoxSession", () => {
  it("caches session while cookie files are unchanged and invalidates on change", async () => {
    const { root, dbPath } = await createProfileDir([
      ["_auth", "1"],
      ["csrftoken", "token-v1"],
    ]);

    const first = await readFirefoxSession(root);
    const second = await readFirefoxSession(root);
    expect(second).toBe(first);
    expect(first.cookies).toContainEqual(["csrftoken", "token-v1"]);

    const db = new Database(dbPath);
    try {
      db.query("UPDATE moz_cookies SET value = ? WHERE name = ?").run("token-v2", "csrftoken");
    } finally {
      db.close();
    }
    const future = new Date(Date.now() + 5_000);
    await utimes(dbPath, future, future);

    const third = await readFirefoxSession(root);
    expect(third).not.toBe(first);
    expect(third.cookies).toContainEqual(["csrftoken", "token-v2"]);
  });

  it("returns anonymous session when profiles directory does not exist", async () => {
    const missing = path.join(os.tmpdir(), `pinit-missing-${crypto.randomUUID()}`);
    const session = await readFirefoxSession(missing);
    expect(session.cookies).toEqual([]);
  });
});

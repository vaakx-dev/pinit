import { Database } from "bun:sqlite";
import { existsSync } from "node:fs";
import { copyFile, mkdtemp, readdir, rm } from "node:fs/promises";
import os from "node:os";
import path from "node:path";

export interface Session {
  cookies: [name: string, value: string][];
  userAgent: string;
}

const PROFILES_DIR = path.join(process.env.APPDATA ?? "", "Mozilla", "Firefox", "Profiles");
const COOKIE_QUERY = `
  SELECT name, value FROM moz_cookies
  WHERE (host = 'pinterest.com' OR host LIKE '%.pinterest.com') AND originAttributes NOT LIKE '%partitionKey%'`;
const DEFAULT_FIREFOX_VERSION = "144";

const userAgent = (version: string) =>
  `Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:${version}.0) Gecko/20100101 Firefox/${version}.0`;

export const isLoggedIn = (session: Session) =>
  session.cookies.some(([name, value]) => name === "_auth" && value === "1");

async function firefoxVersion(profile: string) {
  const file = Bun.file(path.join(profile, "compatibility.ini"));
  const text = (await file.exists()) ? await file.text() : "";
  return text.match(/LastVersion=(\d+)/)?.[1] ?? DEFAULT_FIREFOX_VERSION;
}

function queryCookies(database: string): Session["cookies"] {
  const db = new Database(database);
  try {
    const rows = db.query<{ name: string; value: string }, []>(COOKIE_QUERY).all();
    return rows.map(({ name, value }) => [name, value]);
  } finally {
    db.close();
  }
}

async function readCookies(profile: string): Promise<Session["cookies"]> {
  if (!existsSync(path.join(profile, "cookies.sqlite"))) return [];
  const copyDir = await mkdtemp(path.join(os.tmpdir(), "pinit-"));
  try {
    for (const file of ["cookies.sqlite", "cookies.sqlite-wal"]) {
      if (existsSync(path.join(profile, file))) await copyFile(path.join(profile, file), path.join(copyDir, file));
    }
    return queryCookies(path.join(copyDir, "cookies.sqlite"));
  } finally {
    await rm(copyDir, { recursive: true, force: true });
  }
}

export async function readFirefoxSession(): Promise<Session> {
  const anonymous = { cookies: [], userAgent: userAgent(DEFAULT_FIREFOX_VERSION) };
  if (!existsSync(PROFILES_DIR)) return anonymous;
  for (const name of await readdir(PROFILES_DIR)) {
    const profile = path.join(PROFILES_DIR, name);
    const session = { cookies: await readCookies(profile), userAgent: userAgent(await firefoxVersion(profile)) };
    if (isLoggedIn(session)) return session;
  }
  return anonymous;
}

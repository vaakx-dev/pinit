import { Database } from "bun:sqlite";
import { existsSync } from "node:fs";
import { copyFile, mkdtemp, readdir, rm, stat } from "node:fs/promises";
import os from "node:os";
import path from "node:path";

interface Session {
  cookies: [name: string, value: string][];
  userAgent: string;
}

interface CachedSession {
  fingerprint: string;
  session: Session;
}

const PROFILES_DIR = path.join(process.env.APPDATA ?? "", "Mozilla", "Firefox", "Profiles");
const COOKIE_QUERY = `
  SELECT name, value FROM moz_cookies
  WHERE (host = 'pinterest.com' OR host LIKE '%.pinterest.com') AND originAttributes NOT LIKE '%partitionKey%'`;
const COOKIE_FILES = ["cookies.sqlite", "cookies.sqlite-wal", "cookies.sqlite-shm"] as const;
const FINGERPRINT_FILES = ["cookies.sqlite", "cookies.sqlite-wal"] as const;
const DEFAULT_FIREFOX_VERSION = "144";

const sessionCache = new Map<string, CachedSession>();

function userAgent(version: string) {
  return `Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:${version}.0) Gecko/20100101 Firefox/${version}.0`;
}

function isLoggedIn(session: Session) {
  return session.cookies.some(([name, value]) => name === "_auth" && value === "1");
}

async function fileStamp(filePath: string) {
  try {
    const info = await stat(filePath);
    return `${info.mtimeMs}:${info.size}`;
  } catch {
    return "missing";
  }
}

async function profileNames(profilesDir: string) {
  const entries = await readdir(profilesDir);
  return entries.sort();
}

async function profilesFingerprint(profilesDir: string, profiles: string[]) {
  const stamps = await Promise.all(
    profiles.map(async (name) => {
      const profile = path.join(profilesDir, name);
      const parts = await Promise.all(FINGERPRINT_FILES.map((file) => fileStamp(path.join(profile, file))));
      return `${name}=${parts.join(",")}`;
    }),
  );
  return stamps.join("|");
}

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
    for (const file of COOKIE_FILES) {
      const source = path.join(profile, file);
      if (existsSync(source)) await copyFile(source, path.join(copyDir, file));
    }
    return queryCookies(path.join(copyDir, "cookies.sqlite"));
  } finally {
    await rm(copyDir, { recursive: true, force: true });
  }
}

async function loadSession(profilesDir: string, profiles: string[]): Promise<Session> {
  const anonymous: Session = { cookies: [], userAgent: userAgent(DEFAULT_FIREFOX_VERSION) };
  for (const name of profiles) {
    const profile = path.join(profilesDir, name);
    const session: Session = {
      cookies: await readCookies(profile),
      userAgent: userAgent(await firefoxVersion(profile)),
    };
    if (isLoggedIn(session)) return session;
  }
  return anonymous;
}

async function readFirefoxSession(profilesDir = PROFILES_DIR): Promise<Session> {
  const anonymous: Session = { cookies: [], userAgent: userAgent(DEFAULT_FIREFOX_VERSION) };
  if (!existsSync(profilesDir)) {
    sessionCache.delete(profilesDir);
    return anonymous;
  }
  const profiles = await profileNames(profilesDir);
  const fingerprint = await profilesFingerprint(profilesDir, profiles);
  const cached = sessionCache.get(profilesDir);
  if (cached && cached.fingerprint === fingerprint) return cached.session;

  const session = await loadSession(profilesDir, profiles);
  sessionCache.set(profilesDir, { fingerprint, session });
  return session;
}

export { isLoggedIn, readFirefoxSession };
export type { Session };

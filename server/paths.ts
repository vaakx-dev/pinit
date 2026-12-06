import path from "node:path";

export const ROOT = path.resolve(import.meta.dir, "..");
export const DATA_DIR = process.env.PINIT_DATA_DIR || path.join(ROOT, "data");
export const DATABASE_FILE = path.join(DATA_DIR, "pinit.db");
export const UPLOADS_DIR = path.join(DATA_DIR, "uploads");
export const UPLOADS_URL = "/uploads/";
export const WEB_DIR = path.join(ROOT, "web");
export const WEB_ENTRY = path.join(WEB_DIR, "index.html");
export const WEB_BUILD_DIR = path.join(ROOT, ".web");

export const uploadFile = (url: string) => path.join(UPLOADS_DIR, path.basename(url));

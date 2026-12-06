import { Database } from "bun:sqlite";
import { mkdirSync, rmSync } from "node:fs";
import { UPLOAD_ID_PREFIX } from "../shared/types.ts";
import { DATA_DIR, DATABASE_FILE, uploadFile } from "./paths.ts";

mkdirSync(DATA_DIR, { recursive: true });

export const db = new Database(DATABASE_FILE, { strict: true });

db.run("PRAGMA journal_mode = WAL");
db.run("PRAGMA foreign_keys = ON");
db.run(`
  CREATE TABLE IF NOT EXISTS pins (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    image TEXT NOT NULL,
    small_image TEXT NOT NULL,
    large_image TEXT NOT NULL,
    original_image TEXT NOT NULL,
    width INTEGER NOT NULL,
    height INTEGER NOT NULL,
    link TEXT,
    color TEXT NOT NULL,
    saved_at INTEGER NOT NULL
  );
  CREATE TABLE IF NOT EXISTS boards (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    position INTEGER NOT NULL
  );
  CREATE TABLE IF NOT EXISTS sections (
    id TEXT PRIMARY KEY,
    board_id TEXT NOT NULL REFERENCES boards(id) ON DELETE CASCADE,
    title TEXT NOT NULL,
    position INTEGER NOT NULL
  );
  CREATE TABLE IF NOT EXISTS placements (
    pin_id TEXT NOT NULL REFERENCES pins(id) ON DELETE CASCADE,
    board_id TEXT NOT NULL REFERENCES boards(id) ON DELETE CASCADE,
    section_id TEXT REFERENCES sections(id) ON DELETE CASCADE,
    position INTEGER NOT NULL,
    PRIMARY KEY (pin_id, board_id)
  );
  CREATE TABLE IF NOT EXISTS folders (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    parent_id TEXT REFERENCES folders(id) ON DELETE CASCADE
  );
  CREATE TABLE IF NOT EXISTS folder_pins (
    folder_id TEXT NOT NULL REFERENCES folders(id) ON DELETE CASCADE,
    pin_id TEXT NOT NULL REFERENCES pins(id) ON DELETE CASCADE,
    added_at INTEGER NOT NULL,
    PRIMARY KEY (folder_id, pin_id)
  );
`);

const UNUSED = "id NOT IN (SELECT pin_id FROM placements) AND id NOT IN (SELECT pin_id FROM folder_pins)";

export function pruneUnusedPins() {
  const uploads = db
    .query<{ image: string; original_image: string }, [string]>(
      `SELECT image, original_image FROM pins WHERE id LIKE ? || '%' AND ${UNUSED}`,
    )
    .all(UPLOAD_ID_PREFIX);
  db.run(`DELETE FROM pins WHERE ${UNUSED}`);
  for (const upload of uploads) {
    for (const url of [upload.image, upload.original_image]) rmSync(uploadFile(url), { force: true });
  }
}

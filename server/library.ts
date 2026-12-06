import type { Board, Folder, Library, LibraryPin, Pin, Placement } from "../shared/types.ts";
import { db, pruneUnusedPins } from "./db.ts";
import { HttpError } from "./http-error.ts";

let libraryVersion = 1;

export function getLibraryVersion(): number {
  return libraryVersion;
}

export function bumpLibraryVersion(): void {
  libraryVersion += 1;
}

interface PinRow {
  id: string;
  title: string;
  image: string;
  small_image: string;
  large_image: string;
  original_image: string;
  width: number;
  height: number;
  link: string | null;
  color: string;
  saved_at: number;
}

const upsertPin = db.query(`
  INSERT INTO pins (id, title, image, small_image, large_image, original_image, width, height, link, color, saved_at)
  VALUES ($id, $title, $image, $smallImage, $largeImage, $originalImage, $width, $height, $link, $color, $savedAt)
  ON CONFLICT (id) DO UPDATE SET
    title = excluded.title, image = excluded.image, small_image = excluded.small_image,
    large_image = excluded.large_image, original_image = excluded.original_image,
    width = excluded.width, height = excluded.height, link = excluded.link, color = excluded.color`);

export function savePin(pin: Pin) {
  upsertPin.run({ ...pin, savedAt: Date.now() });
  bumpLibraryVersion();
}

function toLibraryPin(row: PinRow): LibraryPin {
  return {
    id: row.id,
    title: row.title,
    image: row.image,
    smallImage: row.small_image,
    largeImage: row.large_image,
    originalImage: row.original_image,
    width: row.width,
    height: row.height,
    link: row.link,
    color: row.color,
    savedAt: row.saved_at,
    folderIds: [],
    places: [],
  };
}

function loadBoards(): Board[] {
  const boards = db.query<{ id: string; name: string }, []>("SELECT id, name FROM boards ORDER BY position").all();
  const sections = db
    .query<{ id: string; board_id: string; title: string }, []>("SELECT id, board_id, title FROM sections ORDER BY position")
    .all();
  return boards.map((board) => ({
    ...board,
    sections: sections.filter((section) => section.board_id === board.id).map(({ id, title }) => ({ id, title })),
  }));
}

function append(map: Record<string, string[]>, key: string, value: string) {
  (map[key] ??= []).push(value);
}

export function getLibrary(): Library {
  const pins: Record<string, LibraryPin> = {};
  for (const row of db.query<PinRow, []>("SELECT * FROM pins").all()) pins[row.id] = toLibraryPin(row);
  const folderPins: Record<string, string[]> = {};
  const folderRows = db
    .query<{ folder_id: string; pin_id: string }, []>("SELECT folder_id, pin_id FROM folder_pins ORDER BY added_at DESC")
    .all();
  for (const { folder_id, pin_id } of folderRows) {
    pins[pin_id]?.folderIds.push(folder_id);
    append(folderPins, folder_id, pin_id);
  }
  const boardPins: Record<string, string[]> = {};
  const placements = db
    .query<{ pin_id: string; board_id: string; section_id: string | null }, []>(
      "SELECT pin_id, board_id, section_id FROM placements ORDER BY position",
    )
    .all();
  for (const { pin_id, board_id, section_id } of placements) {
    pins[pin_id]?.places.push({ boardId: board_id, sectionId: section_id });
    append(boardPins, section_id ?? board_id, pin_id);
  }
  const folders = db
    .query<{ id: string; name: string; parent_id: string | null }, []>("SELECT id, name, parent_id FROM folders")
    .all()
    .map(({ id, name, parent_id }) => ({ id, name, parentId: parent_id }));
  return { folders, boards: loadBoards(), pins, folderPins, boardPins };
}

function requireFolder(id: string) {
  const found = db.query<{ id: string }, [string]>("SELECT id FROM folders WHERE id = ?").get(id);
  if (!found) throw new HttpError(404, "That folder no longer exists");
}

function isInside(folderId: string, possibleAncestorId: string) {
  const row = db
    .query<{ found: number }, [string, string]>(
      `WITH RECURSIVE up(id, parent_id) AS (
         SELECT id, parent_id FROM folders WHERE id = ?
         UNION ALL SELECT f.id, f.parent_id FROM folders f JOIN up ON f.id = up.parent_id)
       SELECT COUNT(*) AS found FROM up WHERE id = ?`,
    )
    .get(folderId, possibleAncestorId);
  return (row?.found ?? 0) > 0;
}

export function createFolder(name: string, parentId: string | null): Folder {
  if (parentId) requireFolder(parentId);
  const folder = { id: crypto.randomUUID(), name, parentId };
  db.query("INSERT INTO folders (id, name, parent_id) VALUES (?, ?, ?)").run(folder.id, name, parentId);
  bumpLibraryVersion();
  return folder;
}

export function findOrCreateFolder(name: string, parentId: string | null = null): Folder {
  const existing = db
    .query<{ id: string; name: string; parent_id: string | null }, [string, string | null]>(
      "SELECT id, name, parent_id FROM folders WHERE name = ? AND parent_id IS ?",
    )
    .get(name, parentId);
  if (existing) return { id: existing.id, name: existing.name, parentId: existing.parent_id };
  return createFolder(name, parentId);
}

export function renameFolder(id: string, name: string) {
  requireFolder(id);
  db.query("UPDATE folders SET name = ? WHERE id = ?").run(name, id);
  bumpLibraryVersion();
}

export function moveFolder(id: string, parentId: string | null) {
  requireFolder(id);
  if (parentId) {
    requireFolder(parentId);
    if (isInside(parentId, id)) throw new HttpError(400, "A folder can't go inside itself");
  }
  db.query("UPDATE folders SET parent_id = ? WHERE id = ?").run(parentId, id);
  bumpLibraryVersion();
}

export const deleteFolder = db.transaction((id: string) => {
  requireFolder(id);
  db.query("DELETE FROM folders WHERE id = ?").run(id);
  pruneUnusedPins();
  bumpLibraryVersion();
});

export const addPins = db.transaction((pins: Pin[], folderId: string) => {
  requireFolder(folderId);
  const link = db.query("INSERT OR IGNORE INTO folder_pins (folder_id, pin_id, added_at) VALUES (?, ?, ?)");
  for (const pin of pins) {
    savePin(pin);
    link.run(folderId, pin.id, Date.now());
  }
  bumpLibraryVersion();
});

export const removePins = db.transaction((pinIds: string[], folderId: string) => {
  const unlink = db.query("DELETE FROM folder_pins WHERE folder_id = ? AND pin_id = ?");
  for (const pinId of pinIds) unlink.run(folderId, pinId);
  pruneUnusedPins();
  bumpLibraryVersion();
});

export const movePins = db.transaction((pinIds: string[], fromFolderId: string, toFolderId: string) => {
  requireFolder(toFolderId);
  const move = db.query("UPDATE OR IGNORE folder_pins SET folder_id = ? WHERE folder_id = ? AND pin_id = ?");
  for (const pinId of pinIds) move.run(toFolderId, fromFolderId, pinId);
  removePins(pinIds, fromFolderId);
});

export const recordPlacement = db.transaction((pin: Pin, place: Placement) => {
  savePin(pin);
  db.query("INSERT OR REPLACE INTO placements (pin_id, board_id, section_id, position) VALUES (?, ?, ?, -1)").run(
    pin.id,
    place.boardId,
    place.sectionId,
  );
  bumpLibraryVersion();
});

export const addBoardToFolders = db.transaction((boardId: string, parentId: string | null): Folder => {
  const board = loadBoards().find((candidate) => candidate.id === boardId);
  if (!board) throw new HttpError(404, "That board isn't synced yet. Press sync and try again.");
  const linkPins = db.query(`
    INSERT OR IGNORE INTO folder_pins (folder_id, pin_id, added_at)
    SELECT $folderId, pin_id, $now - position FROM placements
    WHERE board_id = $boardId AND section_id IS $sectionId`);
  const root = createFolder(board.name, parentId);
  linkPins.run({ folderId: root.id, boardId, sectionId: null, now: Date.now() });
  for (const section of board.sections) {
    const folder = createFolder(section.title, root.id);
    linkPins.run({ folderId: folder.id, boardId, sectionId: section.id, now: Date.now() });
  }
  bumpLibraryVersion();
  return root;
});

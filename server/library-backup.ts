import type { Folder, Library, Pin } from "../shared/types.ts";
import { db } from "./db.ts";
import { HttpError } from "./http-error.ts";
import { bumpLibraryVersion, getLibrary } from "./library.ts";
import { stripUtf8Bom } from "./state-file.ts";

const BACKUP_APP = "pinit";
const BACKUP_FORMAT = 1;

interface BackupEnvelope {
  app: typeof BACKUP_APP;
  format: number;
  exportedAt: string;
  data: Library;
}

interface BackupImportResult {
  ok: true;
  folders: number;
  pins: number;
}

interface BackupPayload {
  folders: Folder[];
  pins: Record<string, Pin & { folderIds?: string[]; savedAt?: number }>;
  folderPins: Record<string, string[]>;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

function unwrapBackup(rawText: string): BackupPayload {
  let parsed: unknown;
  try {
    parsed = JSON.parse(stripUtf8Bom(rawText));
  } catch {
    throw new HttpError(400, "Backup file is not valid JSON");
  }
  if (!isRecord(parsed)) {
    throw new HttpError(400, "Backup file must be a JSON object");
  }

  let candidate: unknown = parsed;
  if ("app" in parsed || "format" in parsed) {
    if (parsed.app !== BACKUP_APP) {
      throw new HttpError(400, "This backup file is not a Pinit backup");
    }
    if (typeof parsed.format !== "number" || !Number.isInteger(parsed.format) || parsed.format < 1) {
      throw new HttpError(400, "Backup file has an invalid format version");
    }
    if (parsed.format > BACKUP_FORMAT) {
      throw new HttpError(
        400,
        `This backup uses format ${parsed.format}, which is newer than this version of Pinit supports (format ${BACKUP_FORMAT}). Please upgrade Pinit first.`,
      );
    }
    candidate = parsed.data;
  }

  if (!isRecord(candidate) || !Array.isArray(candidate.folders) || !isRecord(candidate.pins)) {
    throw new HttpError(400, "Backup file is missing required folders or pins data");
  }

  const folders: Folder[] = [];
  for (const item of candidate.folders) {
    if (!isRecord(item) || typeof item.id !== "string" || typeof item.name !== "string") continue;
    const parentId = typeof item.parentId === "string" ? item.parentId : null;
    folders.push({ id: item.id, name: item.name, parentId });
  }

  const pins: Record<string, Pin & { folderIds?: string[]; savedAt?: number }> = {};
  for (const [key, item] of Object.entries(candidate.pins)) {
    if (!isRecord(item) || typeof item.image !== "string") continue;
    const id = typeof item.id === "string" ? item.id : key;
    pins[id] = {
      id,
      title: typeof item.title === "string" ? item.title : "",
      image: item.image,
      smallImage: typeof item.smallImage === "string" ? item.smallImage : item.image,
      largeImage: typeof item.largeImage === "string" ? item.largeImage : item.image,
      originalImage: typeof item.originalImage === "string" ? item.originalImage : item.image,
      width: typeof item.width === "number" && Number.isFinite(item.width) ? item.width : 1,
      height: typeof item.height === "number" && Number.isFinite(item.height) ? item.height : 1,
      link: typeof item.link === "string" ? item.link : null,
      color: typeof item.color === "string" ? item.color : "#2a2a2e",
      savedAt: typeof item.savedAt === "number" && Number.isFinite(item.savedAt) ? item.savedAt : Date.now(),
      folderIds: Array.isArray(item.folderIds) ? item.folderIds.filter((fid): fid is string => typeof fid === "string") : [],
    };
  }

  const folderPins: Record<string, string[]> = {};
  if (isRecord(candidate.folderPins)) {
    for (const [folderId, ids] of Object.entries(candidate.folderPins)) {
      if (Array.isArray(ids)) {
        folderPins[folderId] = ids.filter((id): id is string => typeof id === "string");
      }
    }
  }

  return { folders, pins, folderPins };
}

function orderFoldersParentsFirst(folders: Folder[]): Folder[] {
  const byId = new Map(folders.map((folder) => [folder.id, folder]));
  const ordered: Folder[] = [];
  const visited = new Set<string>();

  const visit = (folder: Folder, stack: Set<string>) => {
    if (visited.has(folder.id)) return;
    if (stack.has(folder.id)) return;
    stack.add(folder.id);
    if (folder.parentId && byId.has(folder.parentId)) {
      visit(byId.get(folder.parentId)!, stack);
    }
    stack.delete(folder.id);
    visited.add(folder.id);
    ordered.push({
      ...folder,
      parentId: folder.parentId && visited.has(folder.parentId) ? folder.parentId : null,
    });
  };

  for (const folder of folders) visit(folder, new Set());
  return ordered;
}

const applyImport = db.transaction((payload: BackupPayload) => {
  const upsertFolder = db.query(`
    INSERT INTO folders (id, name, parent_id) VALUES (?, ?, ?)
    ON CONFLICT (id) DO UPDATE SET name = excluded.name, parent_id = excluded.parent_id`);
  const upsertPin = db.query(`
    INSERT INTO pins (id, title, image, small_image, large_image, original_image, width, height, link, color, saved_at)
    VALUES ($id, $title, $image, $smallImage, $largeImage, $originalImage, $width, $height, $link, $color, $savedAt)
    ON CONFLICT (id) DO UPDATE SET
      title = excluded.title, image = excluded.image, small_image = excluded.small_image,
      large_image = excluded.large_image, original_image = excluded.original_image,
      width = excluded.width, height = excluded.height, link = excluded.link, color = excluded.color`);
  const linkPin = db.query("INSERT OR IGNORE INTO folder_pins (folder_id, pin_id, added_at) VALUES (?, ?, ?)");

  const orderedFolders = orderFoldersParentsFirst(payload.folders);
  const validFolderIds = new Set(orderedFolders.map((folder) => folder.id));
  for (const folder of orderedFolders) {
    upsertFolder.run(folder.id, folder.name, folder.parentId);
  }

  const now = Date.now();
  const pinList = Object.values(payload.pins);
  for (const pin of pinList) {
    upsertPin.run({
      id: pin.id,
      title: pin.title,
      image: pin.image,
      smallImage: pin.smallImage,
      largeImage: pin.largeImage,
      originalImage: pin.originalImage,
      width: pin.width,
      height: pin.height,
      link: pin.link,
      color: pin.color,
      savedAt: pin.savedAt ?? now,
    });
    for (const folderId of pin.folderIds ?? []) {
      if (validFolderIds.has(folderId)) linkPin.run(folderId, pin.id, now);
    }
  }

  for (const [folderId, pinIds] of Object.entries(payload.folderPins)) {
    if (!validFolderIds.has(folderId)) continue;
    for (const [index, pinId] of pinIds.entries()) {
      if (payload.pins[pinId]) linkPin.run(folderId, pinId, now - index);
    }
  }

  bumpLibraryVersion();
  return { folders: orderedFolders.length, pins: pinList.length };
});

function exportLibraryBackup(): BackupEnvelope {
  return {
    app: BACKUP_APP,
    format: BACKUP_FORMAT,
    exportedAt: new Date().toISOString(),
    data: getLibrary(),
  };
}

function importLibraryBackup(rawText: string): BackupImportResult {
  const payload = unwrapBackup(rawText);
  const counts = applyImport(payload);
  return { ok: true, ...counts };
}

export {
  BACKUP_APP,
  BACKUP_FORMAT,
  exportLibraryBackup,
  importLibraryBackup,
  type BackupEnvelope,
  type BackupImportResult,
};

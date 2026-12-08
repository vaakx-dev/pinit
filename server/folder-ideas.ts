import { UPLOAD_ID_PREFIX, type Page, type Pin } from "../shared/types.ts";
import { db } from "./db.ts";
import { relatedPins } from "./pinterest/client.ts";

interface Seed {
  pinId: string;
  bookmark: string | null;
}

const SEED_COUNT = 3;
const LIBRARY_SEED_COUNT = 4;
const LEGACY_UPLOAD_PREFIX = "upload:";
const ENCRYPTED_PIN_PREFIX = "e1_";

function isSeed(value: unknown): value is Seed {
  if (!value || typeof value !== "object") return false;
  const candidate = value as Record<string, unknown>;
  return typeof candidate.pinId === "string" && (candidate.bookmark === null || typeof candidate.bookmark === "string");
}

function decodeBookmark(bookmark: string): Seed[] | null {
  try {
    const parsed: unknown = JSON.parse(atob(bookmark));
    if (!Array.isArray(parsed) || !parsed.every(isSeed)) return null;
    return parsed;
  } catch {
    return null;
  }
}

function folderSeedPins(folderId: string): Seed[] {
  return db
    .query<{ pin_id: string }, [string, string, string, string, number]>(
      `WITH RECURSIVE tree(id) AS (
         SELECT ? UNION ALL SELECT f.id FROM folders f JOIN tree ON f.parent_id = tree.id)
       SELECT pin_id FROM folder_pins
       WHERE folder_id IN (SELECT id FROM tree)
         AND pin_id NOT LIKE ? || '%'
         AND pin_id NOT LIKE ? || '%'
         AND pin_id NOT LIKE ? || '%'
       GROUP BY pin_id ORDER BY MAX(added_at) DESC LIMIT ?`,
    )
    .all(folderId, UPLOAD_ID_PREFIX, LEGACY_UPLOAD_PREFIX, ENCRYPTED_PIN_PREFIX, SEED_COUNT)
    .map((row) => ({ pinId: row.pin_id, bookmark: null }));
}

function pickUnique(target: string[], candidates: readonly string[], limit: number) {
  for (const pinId of candidates) {
    if (target.length >= limit) break;
    if (!target.includes(pinId)) target.push(pinId);
  }
}

function librarySeedPins(): Seed[] {
  const perFolder = db
    .query<{ pin_id: string }, [string, string, string, number]>(
      `SELECT pin_id FROM (
         SELECT folder_id, pin_id, added_at,
                ROW_NUMBER() OVER (PARTITION BY folder_id ORDER BY added_at DESC) AS rank
         FROM folder_pins
         WHERE pin_id NOT LIKE ? || '%' AND pin_id NOT LIKE ? || '%' AND pin_id NOT LIKE ? || '%'
       )
       WHERE rank = 1
       ORDER BY added_at DESC
       LIMIT ?`,
    )
    .all(UPLOAD_ID_PREFIX, LEGACY_UPLOAD_PREFIX, ENCRYPTED_PIN_PREFIX, LIBRARY_SEED_COUNT)
    .map((row) => row.pin_id);

  const perBoard = db
    .query<{ pin_id: string }, [string, string, string, number]>(
      `SELECT pin_id FROM (
         SELECT board_id, pin_id, position,
                ROW_NUMBER() OVER (PARTITION BY board_id ORDER BY position ASC) AS rank
         FROM placements
         WHERE pin_id NOT LIKE ? || '%' AND pin_id NOT LIKE ? || '%' AND pin_id NOT LIKE ? || '%'
       )
       WHERE rank = 1
       ORDER BY position ASC
       LIMIT ?`,
    )
    .all(UPLOAD_ID_PREFIX, LEGACY_UPLOAD_PREFIX, ENCRYPTED_PIN_PREFIX, LIBRARY_SEED_COUNT)
    .map((row) => row.pin_id);

  const selected: string[] = [];
  for (let index = 0; selected.length < LIBRARY_SEED_COUNT && (index < perFolder.length || index < perBoard.length); index++) {
    const folderPin = perFolder[index];
    if (folderPin) pickUnique(selected, [folderPin], LIBRARY_SEED_COUNT);
    const boardPin = perBoard[index];
    if (boardPin) pickUnique(selected, [boardPin], LIBRARY_SEED_COUNT);
  }

  if (selected.length < LIBRARY_SEED_COUNT) {
    const recentFolderPins = db
      .query<{ pin_id: string }, [string, string, string, number]>(
        `SELECT pin_id FROM folder_pins
         WHERE pin_id NOT LIKE ? || '%' AND pin_id NOT LIKE ? || '%' AND pin_id NOT LIKE ? || '%'
         GROUP BY pin_id ORDER BY MAX(added_at) DESC LIMIT ?`,
      )
      .all(UPLOAD_ID_PREFIX, LEGACY_UPLOAD_PREFIX, ENCRYPTED_PIN_PREFIX, LIBRARY_SEED_COUNT * 2)
      .map((row) => row.pin_id);
    pickUnique(selected, recentFolderPins, LIBRARY_SEED_COUNT);
  }

  if (selected.length < LIBRARY_SEED_COUNT) {
    const recentPlacements = db
      .query<{ pin_id: string }, [string, string, string, number]>(
        `SELECT pin_id FROM placements
         WHERE pin_id NOT LIKE ? || '%' AND pin_id NOT LIKE ? || '%' AND pin_id NOT LIKE ? || '%'
         GROUP BY pin_id ORDER BY MIN(position) ASC LIMIT ?`,
      )
      .all(UPLOAD_ID_PREFIX, LEGACY_UPLOAD_PREFIX, ENCRYPTED_PIN_PREFIX, LIBRARY_SEED_COUNT * 2)
      .map((row) => row.pin_id);
    pickUnique(selected, recentPlacements, LIBRARY_SEED_COUNT);
  }

  return selected.map((pinId) => ({ pinId, bookmark: null }));
}

function interleave(lists: Pin[][]) {
  const mixed: Pin[] = [];
  for (let index = 0; lists.some((list) => index < list.length); index++) {
    for (const list of lists) {
      const pin = list[index];
      if (pin) mixed.push(pin);
    }
  }
  return mixed;
}

async function ideasForSeeds(seeds: Seed[]): Promise<Page> {
  if (seeds.length === 0) return { pins: [], bookmark: null };
  const settled = await Promise.allSettled(seeds.map((seed) => relatedPins(seed.pinId, seed.bookmark)));
  const pinLists: Pin[][] = [];
  const next: Seed[] = [];
  for (const [index, result] of settled.entries()) {
    if (result.status !== "fulfilled") continue;
    pinLists.push(result.value.pins);
    if (result.value.bookmark) {
      next.push({ pinId: seeds[index]!.pinId, bookmark: result.value.bookmark });
    }
  }
  return {
    pins: interleave(pinLists),
    bookmark: next.length ? btoa(JSON.stringify(next)) : null,
  };
}

async function folderIdeas(folderId: string, bookmark: string | null): Promise<Page> {
  const seeds = (bookmark ? decodeBookmark(bookmark) : null) ?? folderSeedPins(folderId);
  return ideasForSeeds(seeds);
}

async function libraryIdeas(bookmark?: string | null): Promise<Page> {
  const seeds = (bookmark ? decodeBookmark(bookmark) : null) ?? librarySeedPins();
  return ideasForSeeds(seeds);
}

export { folderIdeas, libraryIdeas };

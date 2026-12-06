import { UPLOAD_ID_PREFIX, type Page, type Pin } from "../shared/types.ts";
import { db } from "./db.ts";
import { relatedPins } from "./pinterest/client.ts";

const SEED_COUNT = 3;

interface Seed {
  pinId: string;
  bookmark: string | null;
}

function seedPins(folderId: string) {
  return db
    .query<{ pin_id: string }, [string, string, number]>(
      `WITH RECURSIVE tree(id) AS (
         SELECT ? UNION ALL SELECT f.id FROM folders f JOIN tree ON f.parent_id = tree.id)
       SELECT pin_id FROM folder_pins WHERE folder_id IN (SELECT id FROM tree) AND pin_id NOT LIKE ? || '%'
       GROUP BY pin_id ORDER BY MAX(added_at) DESC LIMIT ?`,
    )
    .all(folderId, UPLOAD_ID_PREFIX, SEED_COUNT)
    .map((row) => ({ pinId: row.pin_id, bookmark: null }));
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

export async function folderIdeas(folderId: string, bookmark: string | null): Promise<Page> {
  const seeds: Seed[] = bookmark ? JSON.parse(atob(bookmark)) : seedPins(folderId);
  const pages = await Promise.all(seeds.map((seed) => relatedPins(seed.pinId, seed.bookmark)));
  const next = seeds
    .map((seed, index) => ({ pinId: seed.pinId, bookmark: pages[index]?.bookmark ?? null }))
    .filter((seed) => seed.bookmark);
  return {
    pins: interleave(pages.map((page) => page.pins)),
    bookmark: next.length ? btoa(JSON.stringify(next)) : null,
  };
}

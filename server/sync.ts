import type { Board, Page, Pin, Placement } from "../shared/types.ts";
import { db, pruneUnusedPins } from "./db.ts";
import { bumpLibraryVersion, savePin } from "./library.ts";
import * as pinterest from "./pinterest/client.ts";
import { mapLimited } from "./pinterest/concurrency.ts";
import { syncStatus } from "./sync-status.ts";

interface PlacedPin {
  pin: Pin;
  place: Placement;
}

interface FetchTask {
  place: Placement;
  load: (bookmark: string | null) => Promise<Page>;
}

const SYNC_CONCURRENCY = 4;

async function everyPin(load: (bookmark: string | null) => Promise<Page>) {
  const pins: Pin[] = [];
  let bookmark: string | null = null;
  do {
    const page = await load(bookmark);
    pins.push(...page.pins);
    bookmark = page.bookmark && page.bookmark !== bookmark ? page.bookmark : null;
  } while (bookmark);
  return pins;
}

function buildFetchTasks(boards: Board[]): FetchTask[] {
  const tasks: FetchTask[] = [];
  for (const board of boards) {
    tasks.push({
      place: { boardId: board.id, sectionId: null },
      load: (bookmark) => pinterest.boardPins(board.id, bookmark),
    });
    for (const section of board.sections) {
      tasks.push({
        place: { boardId: board.id, sectionId: section.id },
        load: (bookmark) => pinterest.sectionPins(section.id, bookmark),
      });
    }
  }
  return tasks;
}

async function collectPlacedPins(boards: Board[]): Promise<PlacedPin[]> {
  const tasks = buildFetchTasks(boards);
  const batches = await mapLimited(tasks, SYNC_CONCURRENCY, async ({ place, load }) => {
    const pins = await everyPin(load);
    return pins.map((pin) => ({ pin, place }));
  });
  return batches.flat();
}

const store = db.transaction((boards: Board[], placed: PlacedPin[]) => {
  db.run("DELETE FROM placements");
  db.run("DELETE FROM sections");
  db.run("DELETE FROM boards");
  const addBoard = db.query("INSERT INTO boards (id, name, position) VALUES (?, ?, ?)");
  const addSection = db.query("INSERT INTO sections (id, board_id, title, position) VALUES (?, ?, ?, ?)");
  const addPlacement = db.query(
    "INSERT OR IGNORE INTO placements (pin_id, board_id, section_id, position) VALUES (?, ?, ?, ?)",
  );
  for (const [index, board] of boards.entries()) {
    addBoard.run(board.id, board.name, index);
    for (const [position, section] of board.sections.entries()) {
      addSection.run(section.id, board.id, section.title, position);
    }
  }
  for (const [position, { pin, place }] of placed.entries()) {
    savePin(pin);
    addPlacement.run(pin.id, place.boardId, place.sectionId, position);
  }
  pruneUnusedPins();
});

async function runSync() {
  const username = await pinterest.username();
  const boards = await pinterest.boards(username);
  const placed = await collectPlacedPins(boards);
  store(boards, placed);
  bumpLibraryVersion();
}

async function syncPinterest() {
  if (syncStatus.running) return;
  syncStatus.running = true;
  syncStatus.error = null;
  try {
    await runSync();
    syncStatus.syncedAt = Date.now();
  } catch (error) {
    syncStatus.error = error instanceof Error ? error.message : String(error);
  } finally {
    syncStatus.running = false;
  }
}

export { syncPinterest };

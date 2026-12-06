import { Database } from "bun:sqlite";
import { afterEach, beforeEach, describe, expect, it, mock } from "bun:test";
import type { Pin } from "../shared/types.ts";

const memDb = new Database(":memory:", { strict: true });
memDb.run("PRAGMA foreign_keys = ON");
memDb.run(`
  CREATE TABLE pins (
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
  CREATE TABLE boards (id TEXT PRIMARY KEY, name TEXT NOT NULL, position INTEGER NOT NULL);
  CREATE TABLE sections (
    id TEXT PRIMARY KEY,
    board_id TEXT NOT NULL REFERENCES boards(id) ON DELETE CASCADE,
    title TEXT NOT NULL,
    position INTEGER NOT NULL
  );
  CREATE TABLE placements (
    pin_id TEXT NOT NULL REFERENCES pins(id) ON DELETE CASCADE,
    board_id TEXT NOT NULL REFERENCES boards(id) ON DELETE CASCADE,
    section_id TEXT REFERENCES sections(id) ON DELETE CASCADE,
    position INTEGER NOT NULL,
    PRIMARY KEY (pin_id, board_id)
  );
  CREATE TABLE folders (id TEXT PRIMARY KEY, name TEXT NOT NULL, parent_id TEXT);
  CREATE TABLE folder_pins (folder_id TEXT NOT NULL, pin_id TEXT NOT NULL, added_at INTEGER NOT NULL);
`);

let versionBumps = 0;

mock.module("./db.ts", () => ({
  db: memDb,
  pruneUnusedPins: () => {},
}));

mock.module("./library.ts", () => ({
  savePin: (pin: Pin) => {
    memDb
      .query(
        `INSERT OR REPLACE INTO pins
         (id, title, image, small_image, large_image, original_image, width, height, link, color, saved_at)
         VALUES ($id, $title, $image, $smallImage, $largeImage, $originalImage, $width, $height, $link, $color, $savedAt)`,
      )
      .run({ ...pin, savedAt: 1 });
  },
  bumpLibraryVersion: () => {
    versionBumps++;
  },
}));

const { syncPinterest } = await import("./sync.ts");
const { syncStatus } = await import("./sync-status.ts");

const originalFetch = globalThis.fetch;

function mockFetch(handler: (input: string | URL | Request, init?: RequestInit) => Promise<Response>): typeof fetch {
  return Object.assign(handler, { preconnect: originalFetch.preconnect });
}

function rawPin(id: string) {
  return {
    id,
    type: "pin",
    title: `Pin ${id}`,
    images: {
      "236x": { url: `https://example.com/${id}-s.jpg`, width: 236, height: 300 },
      "474x": { url: `https://example.com/${id}.jpg`, width: 474, height: 600 },
    },
  };
}

function jsonResponse(body: unknown) {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  });
}

beforeEach(() => {
  versionBumps = 0;
  syncStatus.running = false;
  syncStatus.syncedAt = null;
  syncStatus.error = null;
});

afterEach(() => {
  globalThis.fetch = originalFetch;
});

describe("syncPinterest", () => {
  it("fetches boards and sections with bounded concurrency and stores deterministic positions", async () => {
    const sectionsByBoard: Record<string, { id: string; title: string }[]> = {
      b1: [
        { id: "s1", title: "Sec 1" },
        { id: "s2", title: "Sec 2" },
      ],
      b2: [{ id: "s3", title: "Sec 3" }],
      b3: [
        { id: "s4", title: "Sec 4" },
        { id: "s5", title: "Sec 5" },
      ],
    };
    const delays: Record<string, number> = {
      b1: 45,
      s1: 40,
      s2: 35,
      b2: 25,
      s3: 20,
      b3: 15,
      s4: 10,
      s5: 2,
    };

    let inFlightPins = 0;
    let maxInFlightPins = 0;

    globalThis.fetch = mockFetch(async (input) => {
      const url = new URL(String(input));
      const data = JSON.parse(url.searchParams.get("data") ?? "{}");
      const options = data.options ?? {};

      if (url.pathname.includes("/UserSettingsResource/")) {
        return jsonResponse({ resource_response: { data: { username: "alice" } } });
      }
      if (url.pathname.includes("/BoardsResource/")) {
        return jsonResponse({
          resource_response: {
            data: [
              { id: "b1", name: "Board 1", section_count: 2 },
              { id: "b2", name: "Board 2", section_count: 1 },
              { id: "b3", name: "Board 3", section_count: 2 },
            ],
          },
        });
      }
      if (url.pathname.includes("/BoardSectionsResource/")) {
        return jsonResponse({ resource_response: { data: sectionsByBoard[options.board_id] ?? [] } });
      }
      if (url.pathname.includes("/BoardFeedResource/") || url.pathname.includes("/BoardSectionPinsResource/")) {
        const key: string = options.section_id ?? options.board_id;
        inFlightPins++;
        maxInFlightPins = Math.max(maxInFlightPins, inFlightPins);
        await Bun.sleep(delays[key] ?? 5);
        inFlightPins--;
        return jsonResponse({ resource_response: { data: [rawPin(`pin-${key}`)] } });
      }
      return jsonResponse({ resource_response: { data: [] } });
    });

    await syncPinterest();

    expect(syncStatus.running).toBe(false);
    expect(syncStatus.error).toBeNull();
    expect(syncStatus.syncedAt).not.toBeNull();
    expect(versionBumps).toBe(1);
    expect(maxInFlightPins).toBeLessThanOrEqual(4);
    expect(maxInFlightPins).toBeGreaterThan(1);

    const rows = memDb
      .query<{ pin_id: string; board_id: string; section_id: string | null; position: number }, []>(
        "SELECT pin_id, board_id, section_id, position FROM placements ORDER BY position",
      )
      .all();

    expect(rows).toEqual([
      { pin_id: "pin-b1", board_id: "b1", section_id: null, position: 0 },
      { pin_id: "pin-s1", board_id: "b1", section_id: "s1", position: 1 },
      { pin_id: "pin-s2", board_id: "b1", section_id: "s2", position: 2 },
      { pin_id: "pin-b2", board_id: "b2", section_id: null, position: 3 },
      { pin_id: "pin-s3", board_id: "b2", section_id: "s3", position: 4 },
      { pin_id: "pin-b3", board_id: "b3", section_id: null, position: 5 },
      { pin_id: "pin-s4", board_id: "b3", section_id: "s4", position: 6 },
      { pin_id: "pin-s5", board_id: "b3", section_id: "s5", position: 7 },
    ]);
  });
});

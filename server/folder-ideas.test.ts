import { Database } from "bun:sqlite";
import { afterEach, beforeEach, describe, expect, it, mock } from "bun:test";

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

mock.module("./db.ts", () => ({
  db: memDb,
  pruneUnusedPins: () => {},
}));

const { folderIdeas, libraryIdeas } = await import("./folder-ideas.ts");

const originalFetch = globalThis.fetch;

function mockFetch(handler: (input: string | URL | Request, init?: RequestInit) => Promise<Response>): typeof fetch {
  return Object.assign(handler, { preconnect: originalFetch.preconnect });
}

function rawPin(id: string) {
  return {
    id,
    type: "pin",
    title: id,
    images: {
      "236x": { url: `https://example.com/${id}-s.jpg`, width: 236, height: 300 },
      "474x": { url: `https://example.com/${id}.jpg`, width: 474, height: 600 },
    },
  };
}

function jsonResponse(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

beforeEach(() => {
  memDb.run("DELETE FROM placements");
  memDb.run("DELETE FROM sections");
  memDb.run("DELETE FROM boards");
  memDb.run("DELETE FROM folder_pins");
  memDb.run("DELETE FROM folders");
  memDb.run("DELETE FROM pins");
  memDb.query("INSERT INTO folders (id, name, parent_id) VALUES (?, ?, ?)").run("f1", "Ideas", null);
  memDb.query("INSERT INTO folder_pins (folder_id, pin_id, added_at) VALUES (?, ?, ?)").run("f1", "seed-1", 300);
  memDb.query("INSERT INTO folder_pins (folder_id, pin_id, added_at) VALUES (?, ?, ?)").run("f1", "seed-2", 200);
  memDb.query("INSERT INTO folder_pins (folder_id, pin_id, added_at) VALUES (?, ?, ?)").run("f1", "seed-3", 100);
});

afterEach(() => {
  globalThis.fetch = originalFetch;
});

describe("folderIdeas", () => {
  it("falls back to folder seed pins when bookmark is malformed", async () => {
    const requestedSeeds: string[] = [];
    globalThis.fetch = mockFetch(async (input) => {
      const url = new URL(String(input));
      const { options } = JSON.parse(url.searchParams.get("data") ?? "{}");
      const pinId: string = options.pin;
      requestedSeeds.push(pinId);
      return jsonResponse({ resource_response: { data: [rawPin(`rel-${pinId}`)] } });
    });

    const invalidBase64 = await folderIdeas("f1", "%%%not-base64%%%");
    expect(invalidBase64.pins.map((pin) => pin.id)).toEqual(["rel-seed-1", "rel-seed-2", "rel-seed-3"]);

    requestedSeeds.length = 0;
    const wrongShape = await folderIdeas("f1", btoa(JSON.stringify({ not: "an array" })));
    expect(wrongShape.pins.map((pin) => pin.id)).toEqual(["rel-seed-1", "rel-seed-2", "rel-seed-3"]);
    expect(requestedSeeds).toEqual(["seed-1", "seed-2", "seed-3"]);
  });

  it("returns results from healthy seeds when one seed fails", async () => {
    globalThis.fetch = mockFetch(async (input) => {
      const url = new URL(String(input));
      const { options } = JSON.parse(url.searchParams.get("data") ?? "{}");
      const pinId: string = options.pin;
      if (pinId === "seed-2") return jsonResponse({ resource_response: { message: "Not found" } }, 404);
      return jsonResponse({
        resource_response: {
          data: [rawPin(`${pinId}-a`), rawPin(`${pinId}-b`)],
          bookmark: `bm-${pinId}`,
        },
      });
    });

    const page = await folderIdeas("f1", null);
    expect(page.pins.map((pin) => pin.id)).toEqual(["seed-1-a", "seed-3-a", "seed-1-b", "seed-3-b"]);
    expect(page.bookmark).not.toBeNull();
    expect(JSON.parse(atob(page.bookmark!))).toEqual([
      { pinId: "seed-1", bookmark: "bm-seed-1" },
      { pinId: "seed-3", bookmark: "bm-seed-3" },
    ]);
  });
});

function insertPinRow(id: string) {
  memDb
    .query(
      `INSERT OR IGNORE INTO pins
       (id, title, image, small_image, large_image, original_image, width, height, link, color, saved_at)
       VALUES (?, ?, '', '', '', '', 100, 100, NULL, '#ddd', 1)`,
    )
    .run(id, id);
}

describe("libraryIdeas", () => {
  it("picks diverse seeds across folders and boards while skipping upload IDs", async () => {
    memDb.run("DELETE FROM folder_pins");
    memDb.run("DELETE FROM folders");
    memDb.query("INSERT INTO folders (id, name, parent_id) VALUES (?, ?, ?)").run("f1", "One", null);
    memDb.query("INSERT INTO folders (id, name, parent_id) VALUES (?, ?, ?)").run("f2", "Two", null);
    memDb.query("INSERT INTO boards (id, name, position) VALUES (?, ?, ?)").run("b1", "Board One", 0);

    for (const id of ["upload-local-1", "upload:local-2", "fp-1", "fp-2", "bp-1"]) insertPinRow(id);
    memDb.query("INSERT INTO folder_pins (folder_id, pin_id, added_at) VALUES (?, ?, ?)").run("f1", "upload-local-1", 500);
    memDb.query("INSERT INTO folder_pins (folder_id, pin_id, added_at) VALUES (?, ?, ?)").run("f1", "upload:local-2", 450);
    memDb.query("INSERT INTO folder_pins (folder_id, pin_id, added_at) VALUES (?, ?, ?)").run("f1", "fp-1", 400);
    memDb.query("INSERT INTO folder_pins (folder_id, pin_id, added_at) VALUES (?, ?, ?)").run("f2", "fp-2", 300);
    memDb
      .query("INSERT INTO placements (pin_id, board_id, section_id, position) VALUES (?, ?, ?, ?)")
      .run("bp-1", "b1", null, 0);

    const requestedSeeds: string[] = [];
    globalThis.fetch = mockFetch(async (input) => {
      const url = new URL(String(input));
      const { options } = JSON.parse(url.searchParams.get("data") ?? "{}");
      const pinId: string = options.pin;
      requestedSeeds.push(pinId);
      return jsonResponse({
        resource_response: { data: [rawPin(`rel-${pinId}`)], bookmark: `bm-${pinId}` },
      });
    });

    const page = await libraryIdeas();
    expect(requestedSeeds).toEqual(["fp-1", "bp-1", "fp-2"]);
    expect(page.pins.map((pin) => pin.id)).toEqual(["rel-fp-1", "rel-bp-1", "rel-fp-2"]);
    expect(page.bookmark).not.toBeNull();
  });

  it("returns an empty page without fetching when the library has no Pinterest pins", async () => {
    memDb.run("DELETE FROM folder_pins");
    memDb.query("INSERT INTO folder_pins (folder_id, pin_id, added_at) VALUES (?, ?, ?)").run("f1", "upload-only", 100);
    memDb.query("INSERT INTO folder_pins (folder_id, pin_id, added_at) VALUES (?, ?, ?)").run("f1", "upload:only", 200);

    let fetchCalls = 0;
    globalThis.fetch = mockFetch(async () => {
      fetchCalls++;
      return jsonResponse({ resource_response: { data: [] } });
    });

    expect(await libraryIdeas()).toEqual({ pins: [], bookmark: null });
    expect(fetchCalls).toBe(0);
  });
});

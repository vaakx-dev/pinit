import { afterEach, describe, expect, it } from "bun:test";
import { createPinterestClient } from "./client.ts";
import type { Session } from "./session.ts";

const originalFetch = globalThis.fetch;

function jsonResponse(body: unknown, status = 200, headers: Record<string, string> = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", ...headers },
  });
}

function mockFetch(handler: (input: string | URL | Request, init?: RequestInit) => Promise<Response>): typeof fetch {
  return Object.assign(handler, { preconnect: originalFetch.preconnect });
}

afterEach(() => {
  globalThis.fetch = originalFetch;
});

describe("Pinterest client", () => {
  it("deduplicates concurrent 401 session refreshes into a single read", async () => {
    let readSessionCalls = 0;
    let activeSession: Session = {
      cookies: [
        ["_auth", "1"],
        ["csrftoken", "initial"],
      ],
      userAgent: "TestAgent",
    };

    const client = createPinterestClient(async () => {
      readSessionCalls++;
      await Bun.sleep(20);
      return activeSession;
    });

    await client.refreshSession();
    readSessionCalls = 0;
    activeSession = {
      cookies: [
        ["_auth", "1"],
        ["csrftoken", "refreshed"],
      ],
      userAgent: "TestAgent",
    };

    const seenTokens: string[] = [];
    globalThis.fetch = mockFetch(async (_input, init) => {
      const headers = new Headers(init?.headers);
      const token = headers.get("X-CSRFToken") ?? "";
      seenTokens.push(token);
      if (token !== "refreshed") return jsonResponse({}, 401);
      return jsonResponse({ resource_response: { data: { username: "alice" } } });
    });

    const results = await Promise.all([client.username(), client.username(), client.username()]);
    expect(results).toEqual(["alice", "alice", "alice"]);
    expect(readSessionCalls).toBe(1);
    expect(seenTokens.filter((token) => token === "refreshed")).toHaveLength(3);
  });

  it("retries 429 with Retry-After and 5xx responses before succeeding", async () => {
    const client = createPinterestClient(async () => ({
      cookies: [["_auth", "1"]],
      userAgent: "TestAgent",
    }));

    let attempts = 0;
    globalThis.fetch = mockFetch(async () => {
      attempts++;
      if (attempts === 1) return jsonResponse({}, 429, { "Retry-After": "0" });
      if (attempts === 2) return jsonResponse({}, 503, { "Retry-After": "0" });
      return jsonResponse({ resource_response: { data: { username: "bob" } } });
    });

    expect(await client.username()).toBe("bob");
    expect(attempts).toBe(3);
  });

  it("handles missing or non-array response.data without throwing", async () => {
    const client = createPinterestClient(async () => ({
      cookies: [["_auth", "1"]],
      userAgent: "TestAgent",
    }));

    globalThis.fetch = mockFetch(async () => jsonResponse({ resource_response: { data: null } }));
    expect(await client.homeFeed(null)).toEqual({ pins: [], bookmark: null });
  });

  it("bounds section concurrency to 4 while preserving board order", async () => {
    const client = createPinterestClient(async () => ({
      cookies: [["_auth", "1"]],
      userAgent: "TestAgent",
    }));

    const rawBoards = Array.from({ length: 10 }, (_, index) => ({
      id: `b-${index}`,
      name: `Board ${index}`,
      section_count: 1,
    }));

    let inFlightSections = 0;
    let maxInFlightSections = 0;

    globalThis.fetch = mockFetch(async (input) => {
      const url = String(input);
      if (url.includes("/BoardsResource/")) {
        return jsonResponse({ resource_response: { data: rawBoards } });
      }
      inFlightSections++;
      maxInFlightSections = Math.max(maxInFlightSections, inFlightSections);
      const match = url.match(/b-(\d+)/);
      const index = Number(match?.[1] ?? 0);
      await Bun.sleep((10 - index) * 5);
      inFlightSections--;
      return jsonResponse({
        resource_response: { data: [{ id: `s-${index}`, title: `Section ${index}` }] },
      });
    });

    const result = await client.boards("alice");
    expect(maxInFlightSections).toBeLessThanOrEqual(4);
    expect(maxInFlightSections).toBeGreaterThan(1);
    expect(result.map((board) => board.id)).toEqual(rawBoards.map((board) => board.id));
    expect(result.map((board) => board.sections[0]?.id)).toEqual(rawBoards.map((_, index) => `s-${index}`));
  });

  it("loads exploreFeed without cookies and maps legacy image_large_url pins", async () => {
    const client = createPinterestClient(async () => ({ cookies: [], userAgent: "TestAgent" }));
    let seenCookie: string | null = "unset";
    let seenCsrf: string | null = "unset";
    let seenOptions: Record<string, unknown> = {};

    globalThis.fetch = mockFetch(async (input, init) => {
      const headers = new Headers(init?.headers);
      seenCookie = headers.get("Cookie");
      seenCsrf = headers.get("X-CSRFToken");
      const url = new URL(String(input));
      seenOptions = JSON.parse(url.searchParams.get("data") ?? "{}").options ?? {};
      return jsonResponse({
        resource_response: {
          bookmark: "next-page",
          data: [
            {
              id: "12345",
              type: "pin",
              title: "Warm Interior",
              image_large_url: "https://i.pinimg.com/736x/ab/cd/ef/room.jpg",
              image_medium_url: "https://i.pinimg.com/236x/ab/cd/ef/room.jpg",
              image_large_size_pixels: { width: 736, height: 1104 },
              dominant_color: "#c4a484",
            },
            {
              id: "promoted-1",
              type: "pin",
              is_promoted: true,
              image_large_url: "https://i.pinimg.com/736x/ad.jpg",
            },
          ],
        },
      });
    });

    const page = await client.exploreFeed();
    expect(seenCookie).toBeNull();
    expect(seenCsrf).toBeNull();
    expect(seenOptions).toMatchObject({ feed: "featured", is_category_feed: true });
    expect(page.bookmark).toBe("next-page");
    expect(page.pins).toEqual([
      {
        id: "12345",
        title: "Warm Interior",
        image: "https://i.pinimg.com/736x/ab/cd/ef/room.jpg",
        smallImage: "https://i.pinimg.com/236x/ab/cd/ef/room.jpg",
        largeImage: "https://i.pinimg.com/736x/ab/cd/ef/room.jpg",
        originalImage: "https://i.pinimg.com/originals/ab/cd/ef/room.jpg",
        width: 736,
        height: 1104,
        link: null,
        color: "#c4a484",
      },
    ]);
  });

  it("loads publicBoard and publicBoardPins without cookies", async () => {
    const client = createPinterestClient(async () => ({ cookies: [], userAgent: "TestAgent" }));
    const seenResources: string[] = [];

    globalThis.fetch = mockFetch(async (input, init) => {
      const headers = new Headers(init?.headers);
      expect(headers.get("Cookie")).toBeNull();
      const url = new URL(String(input));
      seenResources.push(url.pathname);
      if (url.pathname.includes("/BoardResource/")) {
        const { options } = JSON.parse(url.searchParams.get("data") ?? "{}");
        expect(options).toEqual({ username: "design", slug: "chairs", field_set_key: "detailed" });
        return jsonResponse({
          resource_response: {
            data: { id: "9001", name: "Chairs", pin_count: 42, url: "/design/chairs/" },
          },
        });
      }
      return jsonResponse({
        resource_response: {
          bookmark: "bm-2",
          data: [
            {
              id: "p1",
              type: "pin",
              title: "Oak Chair",
              images: {
                "236x": { url: "https://i.pinimg.com/236x/p1.jpg", width: 236, height: 300 },
                "474x": { url: "https://i.pinimg.com/474x/p1.jpg", width: 474, height: 600 },
              },
            },
          ],
        },
      });
    });

    const board = await client.publicBoard("design", "chairs");
    expect(board).toEqual({ id: "9001", name: "Chairs", pinCount: 42, url: "/design/chairs/" });

    const page = await client.publicBoardPins(board.id, board.url);
    expect(page.pins.map((pin) => pin.id)).toEqual(["p1"]);
    expect(page.bookmark).toBe("bm-2");
    expect(seenResources).toEqual(["/resource/BoardResource/get/", "/resource/BoardFeedResource/get/"]);
  });

  it("resolves oembedPin and upgrades 236x thumbnail URL to 736x", async () => {
    const client = createPinterestClient(async () => ({ cookies: [], userAgent: "TestAgent" }));

    globalThis.fetch = mockFetch(async (input) => {
      expect(String(input)).toContain("https://www.pinterest.com/oembed.json?url=");
      return jsonResponse({
        url: "https://www.pinterest.com/pin/555111/",
        title: "Ceramic Vase",
        thumbnail_url: "https://i.pinimg.com/236x/11/22/33/vase.jpg",
        thumbnail_width: 236,
        thumbnail_height: 354,
      });
    });

    const found = await client.oembedPin("https://www.pinterest.com/pin/555111/");
    expect(found).toEqual({
      id: "555111",
      title: "Ceramic Vase",
      image: "https://i.pinimg.com/736x/11/22/33/vase.jpg",
      smallImage: "https://i.pinimg.com/236x/11/22/33/vase.jpg",
      largeImage: "https://i.pinimg.com/736x/11/22/33/vase.jpg",
      originalImage: "https://i.pinimg.com/originals/11/22/33/vase.jpg",
      width: 236,
      height: 354,
      link: null,
      color: "#ddd",
    });

    globalThis.fetch = mockFetch(async () => jsonResponse({}, 404));
    expect(await client.oembedPin("https://www.pinterest.com/pin/000/")).toBeNull();
  });

  it("falls back to BaseSearchResource for e1_ encrypted pin IDs and returns empty page on unknown 404", async () => {
    const client = createPinterestClient(async () => ({ cookies: [], userAgent: "TestAgent" }));
    const seenPaths: string[] = [];
    let searchQuery = "";

    globalThis.fetch = mockFetch(async (input) => {
      const url = new URL(String(input));
      seenPaths.push(url.pathname);
      if (url.pathname.includes("/RelatedPinFeedResource/")) {
        const { options } = JSON.parse(url.searchParams.get("data") ?? "{}");
        if (options.pin === "999999999") return jsonResponse({ resource_response: { message: "Pin not found." } }, 404);
        return jsonResponse({
          resource_response: {
            data: [
              {
                id: "e1_encrypted_pin_abc",
                type: "pin",
                seo_alt_text: "minimalist wooden chair",
                images: {
                  "236x": { url: "https://i.pinimg.com/236x/a.jpg", width: 236, height: 300 },
                  "474x": { url: "https://i.pinimg.com/474x/a.jpg", width: 474, height: 600 },
                },
              },
            ],
          },
        });
      }
      if (url.pathname.includes("/BaseSearchResource/")) {
        const { options } = JSON.parse(url.searchParams.get("data") ?? "{}");
        searchQuery = options.query;
        return jsonResponse({
          resource_response: {
            bookmark: "search-bm",
            data: {
              results: [
                {
                  id: "e1_similar_pin_1",
                  type: "pin",
                  title: "Oak Chair",
                  images: {
                    "236x": { url: "https://i.pinimg.com/236x/b.jpg", width: 236, height: 300 },
                    "474x": { url: "https://i.pinimg.com/474x/b.jpg", width: 474, height: 600 },
                  },
                },
              ],
            },
          },
        });
      }
      return jsonResponse({ resource_response: { data: [] } });
    });

    await client.relatedPins("1114570607815334682", null);
    const fromEncrypted = await client.relatedPins("e1_encrypted_pin_abc", null);
    expect(searchQuery).toBe("minimalist wooden chair");
    expect(fromEncrypted.pins.map((pin) => pin.id)).toEqual(["e1_similar_pin_1"]);
    expect(fromEncrypted.bookmark).toBe("search-bm");
    expect(seenPaths).toEqual(["/resource/RelatedPinFeedResource/get/", "/resource/BaseSearchResource/get/"]);

    expect(await client.relatedPins("e1_unknown_id", null)).toEqual({ pins: [], bookmark: null });
    expect(await client.relatedPins("999999999", null)).toEqual({ pins: [], bookmark: null });
  });
});

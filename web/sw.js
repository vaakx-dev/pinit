const SHELL_CACHE = "pinit-shell-v1";
const IMAGE_CACHE = "pinit-images-v1";
const MAX_IMAGE_ENTRIES = 250;
const STATIC_EXTENSIONS = /\.(?:css|js|svg|png|jpg|jpeg|webp|woff2|webmanifest)$/i;

self.addEventListener("install", (event) => {
  event.waitUntil(
    caches
      .open(SHELL_CACHE)
      .then((cache) => cache.addAll(["./", "./icon.svg", "./manifest.webmanifest"]))
      .catch(() => {}),
  );
  self.skipWaiting();
});

self.addEventListener("activate", (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((keys) => Promise.all(keys.filter((key) => key !== SHELL_CACHE && key !== IMAGE_CACHE).map((key) => caches.delete(key))))
      .then(() => self.clients.claim()),
  );
});

async function trimCache(cacheName, maxEntries) {
  const cache = await caches.open(cacheName);
  const keys = await cache.keys();
  if (keys.length <= maxEntries) return;
  const excess = keys.slice(0, keys.length - maxEntries);
  await Promise.all(excess.map((request) => cache.delete(request)));
}

async function networkFirst(request, cacheName, fallbackJson) {
  try {
    const response = await fetch(request);
    if (response.ok && cacheName) {
      const cache = await caches.open(cacheName);
      cache.put(request, response.clone()).catch(() => {});
    }
    return response;
  } catch {
    if (cacheName) {
      const cached = await caches.match(request);
      if (cached) return cached;
    }
    if (fallbackJson) {
      return new Response(JSON.stringify({ error: "You appear to be offline." }), {
        status: 503,
        headers: { "Content-Type": "application/json" },
      });
    }
    return new Response("Offline", { status: 503, headers: { "Content-Type": "text/plain" } });
  }
}

async function cacheFirst(request, cacheName, maxEntries) {
  const cached = await caches.match(request);
  if (cached) return cached;
  const response = await fetch(request);
  if (response.ok || response.type === "opaque") {
    const cache = await caches.open(cacheName);
    cache.put(request, response.clone()).then(() => {
      if (maxEntries) trimCache(cacheName, maxEntries).catch(() => {});
    }).catch(() => {});
  }
  return response;
}

self.addEventListener("fetch", (event) => {
  const { request } = event;
  if (request.method !== "GET") return;
  const url = new URL(request.url);

  if (request.mode === "navigate") {
    event.respondWith(networkFirst(request, SHELL_CACHE, false));
    return;
  }

  if (url.origin === self.location.origin && url.pathname.startsWith("/api/")) {
    event.respondWith(networkFirst(request, null, true));
    return;
  }

  const isThumbnail =
    request.destination === "image" ||
    url.hostname.endsWith("pinimg.com") ||
    (url.origin === self.location.origin && (url.pathname.startsWith("/uploads/") || url.pathname.startsWith("/thumb/")));

  if (isThumbnail) {
    event.respondWith(cacheFirst(request, IMAGE_CACHE, MAX_IMAGE_ENTRIES));
    return;
  }

  if (url.origin === self.location.origin && STATIC_EXTENSIONS.test(url.pathname)) {
    event.respondWith(cacheFirst(request, SHELL_CACHE, null));
  }
});

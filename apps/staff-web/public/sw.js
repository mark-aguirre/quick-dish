/*
 * The staff console's service worker: enough cached shell for a terminal to open while the network is down, and
 * nothing else.
 *
 * Two rules decide everything here, and both are about money:
 *
 *   1. No write is ever cached, and no request is ever replayed. Only GET is looked at, and of the GETs only the
 *      console's own documents, its built assets and the signed catalog snapshot. A POST passes straight through
 *      to the network, so a tender, a sync or a close can never be answered by this worker, served twice, or
 *      resent by a browser's background sync. The one thing that makes an offline sale safe is that the server
 *      decides it, and the queue in IndexedDB — which carries the id the cashier's own act was confirmed with —
 *      is what gets it there.
 *
 *   2. The network is tried first for anything that is a fact about the restaurant. The cache is a fallback for a
 *      terminal that has lost the line, never a source of truth: a stale screen that looks live would be worse
 *      than a screen that says it is offline.
 *
 * The catalog snapshot is the one API response worth keeping, because it is exactly what a terminal must still
 * have when the line drops. It is kept in its own cache and served only when the network cannot answer.
 */

const SHELL_CACHE = "quickdish-staff-shell-v1";
const SNAPSHOT_CACHE = "quickdish-staff-snapshot-v1";
const SNAPSHOT_PATH = "/api/offline/catalog-snapshot";

/** The documents a terminal needs to open at all. Each is fetched fresh whenever the network allows. */
const SHELL_PATHS = ["/", "/home", "/order-entry", "/shift", "/offline", "/manifest.webmanifest"];

self.addEventListener("install", (event) => {
  event.waitUntil(
    caches.open(SHELL_CACHE)
      .then((cache) => cache.addAll(SHELL_PATHS))
      // A shell that could not be pre-cached is not a failure: the first successful visit fills it in.
      .catch(() => undefined)
      .then(() => self.skipWaiting()),
  );
});

self.addEventListener("activate", (event) => {
  event.waitUntil(
    caches.keys()
      .then((names) => Promise.all(names
        .filter((name) => name !== SHELL_CACHE && name !== SNAPSHOT_CACHE)
        .map((name) => caches.delete(name))))
      .then(() => self.clients.claim()),
  );
});

self.addEventListener("fetch", (event) => {
  const request = event.request;
  // Anything that is not a plain same-origin GET is none of this worker's business. That is what keeps every
  // write — a tender, a sync, a shift close — on the network and out of any cache.
  if (request.method !== "GET") return;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;

  if (url.pathname === SNAPSHOT_PATH) {
    event.respondWith(snapshotFirstFromNetwork(request));
    return;
  }
  if (isShell(url.pathname) || isAsset(url.pathname)) {
    event.respondWith(shellFirstFromNetwork(request));
  }
});

function isShell(pathname) {
  return SHELL_PATHS.includes(pathname);
}

/** The built assets of the console. Nothing under /api is ever an asset. */
function isAsset(pathname) {
  return pathname.startsWith("/_next/static/") || pathname.startsWith("/icons/");
}

/**
 * The console shell: the network, and the cached copy only when the network cannot answer. A successful answer
 * replaces the copy, so a terminal always opens on the last shell it actually saw.
 */
async function shellFirstFromNetwork(request) {
  try {
    const response = await fetch(request);
    if (response.ok) {
      const cache = await caches.open(SHELL_CACHE);
      await cache.put(request, response.clone());
    }
    return response;
  } catch (unreachable) {
    const cached = await caches.match(request);
    if (cached) return cached;
    throw unreachable;
  }
}

/**
 * The signed catalog: the same rule, in its own cache. The signature is the server's and is verified by the
 * server alone, so a copy served from here proves nothing about itself — it is the figures a till prices against
 * while the line is down, and every act taken against it is re-priced and re-checked when it is replayed.
 */
async function snapshotFirstFromNetwork(request) {
  try {
    const response = await fetch(request);
    if (response.ok) {
      const cache = await caches.open(SNAPSHOT_CACHE);
      await cache.put(SNAPSHOT_PATH, response.clone());
    }
    return response;
  } catch (unreachable) {
    const cached = await caches.match(SNAPSHOT_PATH);
    if (cached) return cached;
    throw unreachable;
  }
}

/* Service worker for ADON PANEL.
   A cached copy paints at once; the network is given a moment to answer with something newer, and
   whatever it returns is stored for the next visit. Without the race every launch waited on GitHub
   Pages, which is what made the panel feel slow on a phone. */
const CACHE = 'adon-panel-v3';
const SHELL = [
  './admin.html',
  './panel/panel.css',
  './panel/icons.css',
  './panel/icons-solid.woff2',
  './panel/icons-regular.woff2',
  './panel/panel-core.js',
  './panel/panel-projection.js',
  './panel/panel-features.js',
  './manifest.json',
  './icons/icon-192.png',
  './icons/icon-512.png',
  './icons/apple-touch-icon.png',
];

/** How long the network may take before the cached copy is shown instead. */
const NET_GRACE_MS = 1200;

self.addEventListener('install', event => {
  self.skipWaiting();
  event.waitUntil(caches.open(CACHE).then(c => c.addAll(SHELL)).catch(() => {}));
});

self.addEventListener('activate', event => {
  event.waitUntil(
    caches.keys()
      .then(keys => Promise.all(keys.filter(k => k !== CACHE).map(k => caches.delete(k))))
      .then(() => self.clients.claim()),
  );
});

const later = ms => new Promise(resolve => setTimeout(() => resolve(null), ms));

self.addEventListener('fetch', event => {
  const request = event.request;
  if (request.method !== 'GET') return;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;

  // The release APKs live under the same scope; caching them would waste storage for nothing.
  const cacheable = request.mode === 'navigate' || /\.(html|json|png|css|js|woff2|webp|svg)$/i.test(url.pathname);
  if (!cacheable) return;

  const network = fetch(request).then(response => {
    if (response && response.ok) {
      const copy = response.clone();
      caches.open(CACHE).then(c => c.put(request, copy)).catch(() => {});
    }
    return response;
  });

  event.respondWith((async () => {
    const cached = await caches.match(request);
    if (!cached) return network.catch(() => caches.match('./admin.html'));
    const fresh = await Promise.race([network.catch(() => null), later(NET_GRACE_MS)]);
    return fresh || cached;
  })());
});

/* Service worker for ADON PANEL.
   The panel itself is always fetched from the network first, so a new build shows up immediately;
   the cache only covers the offline case. */
const CACHE = 'adon-panel-v2';
const SHELL = [
  './admin.html',
  './panel/panel.css',
  './panel/panel-core.js',
  './panel/panel-projection.js',
  './panel/panel-features.js',
  './manifest.json',
  './icons/icon-192.png',
  './icons/icon-512.png',
  './icons/apple-touch-icon.png',
];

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

self.addEventListener('fetch', event => {
  const request = event.request;
  if (request.method !== 'GET') return;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;

  // The release APKs live under the same scope; caching them would waste storage for nothing.
  const cacheable = request.mode === 'navigate' || /\.(html|json|png|css|js|webp|svg)$/i.test(url.pathname);
  if (!cacheable) return;

  event.respondWith(
    fetch(request)
      .then(response => {
        const copy = response.clone();
        caches.open(CACHE).then(c => c.put(request, copy)).catch(() => {});
        return response;
      })
      .catch(() => caches.match(request).then(hit => hit || caches.match('./admin.html'))),
  );
});

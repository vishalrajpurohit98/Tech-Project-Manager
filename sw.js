// Study Hub service worker: fast loading, offline use and daily reminders.
const VERSION = 'sh-v23-editor';
const CORE = ['./', './index.html', './manifest.webmanifest', './icons/icon-192.png', './icons/icon-512.png'];
const CDN = /^(https:\/\/(cdnjs\.cloudflare\.com|cdn\.jsdelivr\.net|fonts\.googleapis\.com|fonts\.gstatic\.com)|https:\/\/www\.gstatic\.com\/firebasejs\/)/;

self.addEventListener('install', e => {
  e.waitUntil(caches.open(VERSION).then(c => c.addAll(CORE)).then(() => self.skipWaiting()));
});
self.addEventListener('activate', e => {
  e.waitUntil(caches.keys().then(keys => Promise.all(keys.filter(k => k !== VERSION && k !== 'sh-cdn' && k !== 'sh-reminder').map(k => caches.delete(k)))).then(() => self.clients.claim()));
});

async function notifyUpdated() {
  const cs = await self.clients.matchAll({ type: 'window' });
  cs.forEach(c => c.postMessage({ type: 'updated' }));
}

self.addEventListener('fetch', e => {
  const req = e.request;
  if (req.method !== 'GET') return;
  const url = new URL(req.url);

  // Libraries and fonts from CDNs: cache first (versions are pinned).
  if (CDN.test(req.url)) {
    e.respondWith(caches.open('sh-cdn').then(async c => {
      const hit = await c.match(req);
      if (hit) return hit;
      const res = await fetch(req);
      if (res.ok || res.type === 'opaque') c.put(req, res.clone());
      return res;
    }));
    return;
  }
  if (url.origin !== location.origin) return; // AI APIs, Firebase etc. go straight to the network

  // config.js: always try the network first (so Firebase settings changes apply).
  if (url.pathname.endsWith('/config.js')) {
    e.respondWith(fetch(req).then(res => { caches.open(VERSION).then(c => c.put(req, res.clone())); return res; }).catch(() => caches.match(req)));
    return;
  }

  // The app page: show the cached copy instantly, refresh it in the background.
  const isPage = req.mode === 'navigate' || url.pathname.endsWith('/') || url.pathname.endsWith('/index.html');
  if (isPage) {
    e.respondWith(caches.open(VERSION).then(async c => {
      const cached = await c.match('./index.html');
      const net = fetch('./index.html', { cache: 'no-cache' }).then(async res => {
        if (res.ok) {
          const old = cached ? await cached.clone().text() : null;
          const fresh = await res.clone().text();
          await c.put('./index.html', res.clone());
          if (old !== null && old !== fresh) notifyUpdated();
        }
        return res;
      }).catch(() => cached);
      return cached || net;
    }));
    return;
  }

  // Other own files (icons, manifest): stale-while-revalidate.
  e.respondWith(caches.open(VERSION).then(async c => {
    const cached = await c.match(req);
    const net = fetch(req).then(res => { if (res.ok) c.put(req, res.clone()); return res; }).catch(() => cached);
    return cached || net;
  }));
});

// ---- Daily reminder (Chrome/Android installed app: periodic background sync) ----
function ymd(d) { return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`; }
async function maybeRemind() {
  const c = await caches.open('sh-reminder');
  const r = await c.match('./__reminder.json');
  if (!r) return;
  const p = await r.json();
  if (!p.on) return;
  const now = new Date();
  const [h, m] = (p.time || '20:00').split(':').map(Number);
  if (now.getHours() * 60 + now.getMinutes() < h * 60 + m) return;
  const today = ymd(now);
  if (p.last === today) return;
  const d = p.days && p.days[today];
  let title = 'Study Hub', body = 'Time for today’s study — 15 minutes keeps it fresh.';
  if (p.plan && d) {
    title = `Study Hub · Day ${d.day}`;
    const parts = [d.n ? `${d.n} new topic${d.n > 1 ? 's' : ''}` : '', d.r ? `${d.r} revision${d.r > 1 ? 's' : ''}` : '', d.t ? 'a test' : ''].filter(Boolean);
    body = parts.length ? parts.join(' + ') + ' today' : 'All done for today ✓ — a quick flashcard round?';
  }
  await self.registration.showNotification(title, { body, icon: 'icons/icon-192.png', badge: 'icons/icon-192.png', tag: 'sh-daily', data: { url: './#timetable' } });
  p.last = today;
  await c.put('./__reminder.json', new Response(JSON.stringify(p), { headers: { 'Content-Type': 'application/json' } }));
}
self.addEventListener('periodicsync', e => { if (e.tag === 'sh-daily') e.waitUntil(maybeRemind()); });
self.addEventListener('notificationclick', e => {
  e.notification.close();
  const target = (e.notification.data && e.notification.data.url) || './';
  e.waitUntil(self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(cs => {
    for (const c of cs) { if ('focus' in c) { c.navigate(target).catch(() => {}); return c.focus(); } }
    return self.clients.openWindow(target);
  }));
});

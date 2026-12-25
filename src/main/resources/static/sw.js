// ClearPath Service Worker v39
const CACHE_NAME = 'clearpath-v39';
const ASSETS_TO_CACHE = [
  '/',
  '/index.html?v=20261225e',
  '/privacy.html',
  '/terms.html',
  '/css/clearpath.css?v=20261225e',
  '/js/clearpath-app.js?v=20261225c',
  '/js/civilian-app.js?v=20261225b',
  '/js/driver-app.js?v=20261225c',
  '/js/ui-extras.js?v=20261225d',
  '/js/audio-siren.js?v=20261215a',
  '/images/clearpath-logo.svg',
  '/images/role-police.svg',
  '/images/role-civilian.svg',
  '/images/role-driver.svg',
  '/manifest.json'
];

self.addEventListener('install', (event) => {
  self.skipWaiting();
  event.waitUntil(
    caches.open(CACHE_NAME).then((cache) => {
      return cache.addAll(ASSETS_TO_CACHE);
    })
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys().then((keys) => {
      return Promise.all(
        keys.filter((key) => key !== CACHE_NAME).map((key) => caches.delete(key))
      );
    }).then(() => self.clients.claim())
  );
});

// Network-first strategy for live updates
self.addEventListener('fetch', (event) => {
  if (event.request.url.includes('/api/') || event.request.url.includes('/ws')) {
    return;
  }
  event.respondWith(
    fetch(event.request)
      .then((networkResponse) => {
        if (networkResponse && networkResponse.status === 200) {
          const responseClone = networkResponse.clone();
          caches.open(CACHE_NAME).then((cache) => cache.put(event.request, responseClone));
        }
        return networkResponse;
      })
      .catch(() => caches.match(event.request))
  );
});

// Background push notification event listener (Firebase Cloud Messaging)
self.addEventListener('push', (event) => {
  let data = { title: 'EMERGENCY: Ambulance Approaching', body: 'Clear traffic route ahead!' };
  if (event.data) {
    try {
      data = event.data.json();
    } catch (e) {
      data = { title: 'EMERGENCY ALERT', body: event.data.text() };
    }
  }

  const options = {
    body: data.body,
    icon: '/manifest.json',
    badge: '/manifest.json',
    vibrate: [500, 200, 500, 200, 500],
    data: data.data || {},
    requireInteraction: true,
    actions: [
      { action: 'ack', title: "I'm Clearing Road" },
      { action: 'dismiss', title: 'Dismiss' }
    ]
  };

  event.waitUntil(
    self.registration.showNotification(data.title, options)
  );
});

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  event.waitUntil(
    clients.matchAll({ type: 'window', includeUncontrolled: true }).then((clientList) => {
      for (const client of clientList) {
        if (client.url.includes('/') && 'focus' in client) {
          return client.focus();
        }
      }
      if (clients.openWindow) {
        return clients.openWindow('/');
      }
    })
  );
});

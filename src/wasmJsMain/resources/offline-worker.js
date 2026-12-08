// Production packaging substitutes the content-addressed shell and its complete asset list.
const assets = /* ASSETS */ [];
const shell = "sparrow-shell-BUILD_ID";
self.addEventListener("install", event => event.waitUntil((async () => {
  if (!assets.length) return;
  const cache = await caches.open(shell);
  await cache.addAll(assets.map(path => new Request(path, {cache: "reload"})));
})()));
self.addEventListener("activate", event => event.waitUntil((async () => {
  for (const key of await caches.keys())
    if (key.startsWith("sparrow-shell-") && key !== shell) await caches.delete(key);
  await self.clients.claim();
})()));
self.addEventListener("fetch", event => {
  if (!assets.length || event.request.method !== "GET") return;
  const url = new URL(event.request.url);
  const root = self.registration.scope;
  if (!url.href.startsWith(root)) return;
  const relative = url.pathname.slice(new URL(root).pathname.length) || "index.html";
  if (!assets.includes(relative)) return;
  event.respondWith(caches.open(shell).then(async cache =>
    (await cache.match(new URL(relative, root))) || fetch(event.request)));
});

// Production packaging substitutes the content-addressed shell and its complete asset list.
const assets = /* ASSETS */ [];
const shell = "sparrow-shell-BUILD_ID";
self.addEventListener("install", event => event.waitUntil((async () => {
  if (!assets.length) return;
  const cache = await caches.open(shell);
  await cache.addAll(assets.map(path => new Request(path, {cache: "reload"})));
  const index = await cache.match("index.html");
  if (!index || !(await index.text()).includes("build=" + shell.slice("sparrow-shell-".length))) {
    await caches.delete(shell);
    throw new Error("Player release changed during installation");
  }
  // A complete new shell can take over even when another player tab is open.
  await self.skipWaiting();
})()));
self.addEventListener("activate", event => event.waitUntil((async () => {
  // Keep the preceding shell available for tabs still playing from that build.
  const previous = (await caches.keys()).filter(key => key.startsWith("sparrow-shell-") && key !== shell);
  for (const key of previous.slice(0, -1)) await caches.delete(key);
  await self.clients.claim();
})()));
self.addEventListener("fetch", event => {
  if (!assets.length || event.request.method !== "GET") return;
  const url = new URL(event.request.url);
  const root = self.registration.scope;
  if (!url.href.startsWith(root)) return;
  const relative = url.pathname.slice(new URL(root).pathname.length) || "index.html";
  if (relative === "index.html") {
    // Online navigation should always see the current release. Offline navigation
    // uses the complete installed shell rather than a partially downloaded update.
    event.respondWith((async () => {
      try {
        const response = await fetch(event.request, {cache: "no-cache"});
        if (response.ok) return response;
      } catch (_) {}
      return (await caches.open(shell)).match(new URL("index.html", root));
    })());
    return;
  }
  if (!assets.includes(relative)) return;
  event.respondWith((async () => {
    const version = url.searchParams.get("build");
    const key = version ? "sparrow-shell-" + version : shell;
    if ((await caches.keys()).includes(key)) {
      const cached = await (await caches.open(key)).match(new URL(relative, root));
      if (cached) return cached;
    }
    // A new index may arrive before its worker has finished installing. Never
    // supply a stable-named script from a different build in that interval.
    return fetch(event.request);
  })());
});

// Production packaging substitutes the content-addressed shell and its complete asset list.
const assets = /* ASSETS */ [];
const shell = "sparrow-shell-BUILD_ID";
self.addEventListener("install", event => event.waitUntil((async () => {
  if (!assets.length) return;
  const cache = await caches.open(shell);
  const version = shell.slice("sparrow-shell-".length);
  const previous = (await caches.keys()).filter(key => key.startsWith("sparrow-shell-") && key !== shell);
  try {
    // Avoid monopolizing a slow connection while the foreground player loads.
    for (let offset = 0; offset < assets.length; offset += 4) {
      await Promise.all(assets.slice(offset, offset + 4).map(async path => {
        let response;
        // Webpack names Wasm files by content, so unchanged binaries can be reused.
        if (/^[a-f0-9]{20}\.wasm$/.test(path)) {
          for (const key of previous) {
            response = await caches.match(path, {cacheName: key});
            if (response) break;
          }
        }
        if (!response) {
          const versioned = ["startup.js", "offline.js", "text-entry.js", "text-entry.css", "audio-timeline.js", "sparrow-player.js"].includes(path);
          const immutable = /^[a-f0-9]{20}\.wasm$/.test(path) || versioned;
          // The foreground just loaded these exact URLs. Reuse the HTTP cache
          // instead of downloading the entire Wasm shell a second time.
          response = await fetch(versioned ? `${path}?build=${version}` : path,
            {cache: immutable ? "force-cache" : "no-cache"});
        }
        if (!response.ok) throw new Error(`Could not cache ${path}`);
        await cache.put(path, response);
      }));
    }
    const index = await cache.match("index.html");
    if (!index || !(await index.text()).includes("build=" + version))
      throw new Error("Player release changed during installation");
  } catch (error) {
    await caches.delete(shell);
    throw error;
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
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), 2500);
      try {
        const response = await fetch(event.request, {cache: "no-cache", signal: controller.signal});
        if (response.ok) return response;
      } catch (_) {
        // A cached shell is usable even when the live server stalls.
      } finally {
        clearTimeout(timer);
      }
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

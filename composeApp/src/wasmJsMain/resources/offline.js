// Store complete local responses under synthetic keys. Never persist authenticated request URLs.
globalThis.sparrowOffline = (() => {
  const pending = new Map();
  const locks = new Map();
  const storage = () => caches.open("sparrow-media-v1");
  const path = key => new URL("./_audio/" + encodeURIComponent(key), document.baseURI).href;
  const catalogPath = key => new URL("./_catalog/" + encodeURIComponent(key), document.baseURI).href;
  return {
    available() { return !!globalThis.caches; },
    uploadPlex(url, bearer) {
      return new Promise((resolve, reject) => {
        const input = document.createElement("input");
        input.type = "file";
        input.addEventListener("cancel", () => resolve(null), {once: true});
        input.addEventListener("change", async () => {
          const file = input.files?.[0];
          if (!file) return resolve(null);
          try {
            if (!file.size || file.size > 8 * 1024 ** 3)
              throw new Error("Choose a snapshot no larger than 8 GiB");
            const target = new URL(url);
            target.searchParams.set("filename", file.name);
            const headers = {"Content-Type": "application/octet-stream"};
            if (bearer) headers.Authorization = `Bearer ${bearer}`;
            const response = await fetch(target, {method: "POST", body: file, headers, cache: "no-store", redirect: "error"});
            if (!response.ok) throw new Error(`Upload failed (HTTP ${response.status})`);
            resolve(await response.text());
          } catch (error) {
            reject(error);
          }
        }, {once: true});
        input.click();
      });
    },
    pickArtwork(maxBytes) {
      return new Promise((resolve, reject) => {
        const input = document.createElement("input");
        input.type = "file";
        input.accept = "image/jpeg,image/png,image/gif";
        input.addEventListener("cancel", () => resolve(null), {once: true});
        input.addEventListener("change", () => {
          const file = input.files?.[0];
          if (!file) return resolve(null);
          if (!file.size || file.size > maxBytes) return reject(new Error("Choose a non-empty image up to 12 MB"));
          const reader = new FileReader();
          reader.onerror = () => reject(new Error("Could not read image"));
          reader.onload = () => resolve(String(reader.result).split(",")[1]);
          reader.readAsDataURL(file);
        }, {once: true});
        input.click();
      });
    },
    async catalog(key) {
      if (!globalThis.caches) return null;
      const entry = await (await storage()).match(catalogPath(key));
      return entry ? entry.text() : null;
    },
    async saveCatalog(key, value) {
      await (await storage()).put(catalogPath(key), new Response(value));
    },
    async removeCatalog(key) {
      await (await storage()).delete(catalogPath(key));
    },
    lockCatalog(key) {
      if (!navigator.locks) return Promise.resolve();
      return new Promise((acquired, reject) => {
        navigator.locks.request("sparrow-catalog:" + key, () =>
          new Promise(release => { locks.set(key, release); acquired(); })
        ).catch(reject);
      });
    },
    unlockCatalog(key) { locks.get(key)?.(); locks.delete(key); },
    async save(key, url, bearer) {
      const controller = new AbortController();
      pending.set(key, controller);
      let timer;
      const progress = () => {
        clearTimeout(timer);
        timer = setTimeout(() => controller.abort(), 30000);
      };
      try {
        progress();
        const response = await fetch(url, {
          headers: bearer ? {Authorization: `Bearer ${bearer}`} : {},
          signal: controller.signal, cache: "no-store", priority: "low"
        });
        if (response.status === 429) {
          const seconds = Number.parseInt(response.headers.get("Retry-After"), 10);
          return -Math.max(1, Math.min(60, Number.isFinite(seconds) ? seconds : 5));
        }
        const type = response.headers.get("content-type") || "";
        if (!response.ok || !/^(audio\/|application\/(ogg|octet-stream))/.test(type))
          throw new Error("Download failed");
        progress();
        const reader = response.body.getReader();
        const chunks = [];
        try {
          while (true) {
            const {done, value} = await reader.read();
            if (done) break;
            progress();
            chunks.push(value);
          }
        } finally { reader.releaseLock(); }
        clearTimeout(timer);
        const blob = new Blob(chunks, {type});
        const length = Number(response.headers.get("content-length"));
        if (!blob.size || (length && length !== blob.size)) throw new Error("Incomplete download");
        const cache = await storage();
        controller.signal.throwIfAborted();
        await cache.put(path(key), new Response(blob, {headers: {"Content-Type": type}}));
        return blob.size;
      } finally {
        clearTimeout(timer);
        controller.abort();
        if (pending.get(key) === controller) pending.delete(key);
      }
    },
    abort(key) { pending.get(key)?.abort(); },
    async source(key) {
      const response = await (await storage()).match(path(key));
      return response ? URL.createObjectURL(await response.blob()) : null;
    },
    async exists(key) { return Boolean(await (await storage()).match(path(key))); },
    async remove(key) { await (await storage()).delete(path(key)); },
    metered() {
      const network = navigator.connection;
      return network?.saveData === true || network?.type === "cellular" || network?.metered === true;
    }
  };
})();
// Register only after the first screen/session is ready, so initial shell
// prefetching does not compete with rendering and authentication.
globalThis.sparrowRegisterOffline = () => {
  if ("serviceWorker" in navigator)
    navigator.serviceWorker.register("./offline-worker.js", {updateViaCache: "none"})
      .then(registration => registration.update()).catch(() => {});
};

// Store complete local responses under synthetic keys. Never persist authenticated request URLs.
globalThis.sparrowOffline = (() => {
  const pending = new Map();
  const locks = new Map();
  const storage = () => caches.open("sparrow-media-v1");
  // Only pre-decode completed local files. One decoder at a time, with a shared
  // memory ceiling for the three openers. No playback context or media session.
  const warm = new Map();
  // Selecting a song changes the next opener before the audio engine receives
  // its URL. Hold the selected buffer across that handoff only.
  let selected;
  let decoding = false;
  async function decodeOpeners() {
    if (decoding) return;
    decoding = true;
    try {
      for (const [key, clip] of warm) {
        if (clip.checked) continue;
        clip.checked = true;
        try {
          const response = await (await storage()).match(path(key));
          if (!response || warm.get(key) !== clip) continue;
          const blob = await response.blob();
          if (blob.size > 64 * 1024 * 1024 || warm.get(key) !== clip) continue;
          clip.blob = blob;
          const budget = 112 * 1024 * 1024;
          let used = 0;
          for (const entry of warm.values()) used += entry.bytes || 0;
          if (!(clip.duration > 0) || clip.duration * 44100 * 8 + used > budget) continue;
          const decoder = new OfflineAudioContext(2, 1, 44100);
          const buffer = await decoder.decodeAudioData(await blob.arrayBuffer());
          const bytes = buffer.length * buffer.numberOfChannels * 4;
          if (warm.get(key) === clip && used + bytes <= budget) {
            clip.buffer = buffer;
            clip.bytes = bytes;
          }
        } catch (_) { /* Unsupported codecs still use normal playback. */ }
      }
    } finally { decoding = false; }
  }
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
    async save(key, url, bearer, onProgress) {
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
          signal: controller.signal, cache: "no-store", priority: onProgress ? "auto" : "low"
        });
        if (response.status === 429) {
          const seconds = Number.parseInt(response.headers.get("Retry-After"), 10);
          return -Math.max(1, Math.min(60, Number.isFinite(seconds) ? seconds : 5));
        }
        const type = response.headers.get("content-type") || "";
        if (response.status !== 200 || !/^(audio\/|application\/(ogg|octet-stream))/.test(type))
          throw new Error("Download failed");
        progress();
        const length = Number(response.headers.get("content-length"));
        let received = 0;
        onProgress?.(received, length);
        const reader = response.body.getReader();
        const chunks = [];
        try {
          while (true) {
            const {done, value} = await reader.read();
            if (done) break;
            progress();
            chunks.push(value);
            received += value.byteLength;
            onProgress?.(received, length);
          }
        } finally { reader.releaseLock(); }
        clearTimeout(timer);
        const blob = new Blob(chunks, {type});
        if (!blob.size || (length && length !== blob.size)) throw new Error("Incomplete download");
        const cache = await storage();
        controller.signal.throwIfAborted();
        await cache.put(path(key), new Response(blob, {headers: {"Content-Type": type}}));
        warm.delete(key);
        return blob.size;
      } finally {
        clearTimeout(timer);
        controller.abort();
        if (pending.get(key) === controller) pending.delete(key);
      }
    },
    abort(key) { pending.get(key)?.abort(); },
    warm(entries) {
      if (!Object.keys(entries).length) selected = null;
      for (const key of warm.keys()) if (!Object.hasOwn(entries, key)) warm.delete(key);
      for (const [key, duration] of Object.entries(entries)) {
        if (!warm.has(key)) warm.set(key, {duration});
      }
      decodeOpeners();
    },
    prepared(url) {
      if (selected?.url !== url) return;
      const buffer = selected?.clip.buffer;
      selected = null;
      return buffer;
    },
    async source(key) {
      selected = null;
      const clip = warm.get(key);
      if (clip?.blob) {
        const url = URL.createObjectURL(clip.blob);
        selected = {key, url, clip};
        return url;
      }
      const response = await (await storage()).match(path(key));
      return response ? URL.createObjectURL(await response.blob()) : null;
    },
    async exists(key) { return !!warm.get(key)?.blob || Boolean(await (await storage()).match(path(key))); },
    async remove(key) {
      if (selected?.key === key) selected = null;
      warm.delete(key);
      await (await storage()).delete(path(key));
    },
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

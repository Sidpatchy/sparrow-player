// Exercise real service-worker updates without a music server or a forced reload.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const {chromium, webkit} = require('playwright');

const resources = path.resolve(__dirname, '../../composeApp/src/wasmJsMain/resources');
const template = fs.readFileSync(path.join(resources, 'offline-worker.js'), 'utf8');
const legacy = `const shell = "sparrow-shell-legacy";
self.addEventListener("install", e => e.waitUntil(caches.open(shell).then(c => c.addAll(["index.html", "app.js"]))));
self.addEventListener("activate", e => e.waitUntil(self.clients.claim()));
self.addEventListener("fetch", e => {
  const url = new URL(e.request.url);
  const name = url.pathname.split("/").pop() || "index.html";
  if (["index.html", "app.js"].includes(name))
    e.respondWith(caches.open(shell).then(c => c.match(name)).then(r => r || fetch(e.request)));
});`;

async function run(engine) {
  let release = 'legacy';
  let stallNavigation = false;
  const server = http.createServer((req, res) => {
    const name = new URL(req.url, 'http://localhost').pathname.split('/').pop() || 'index.html';
    const register = release === 'legacy'
      ? 'navigator.serviceWorker.register("offline-worker.js")'
      : 'navigator.serviceWorker.register("offline-worker.js", {updateViaCache:"none"}).then(r => r.update())';
    const files = {
      'index.html': `<html><body><script src="app.js?build=${release}"></script></body></html>`,
      'app.js': `window.release = "${release}"; ${register}.catch(() => {});`,
      'offline-worker.js': release === 'legacy' ? legacy : template
        .replace('/* ASSETS */ []', '["index.html","app.js"]')
        .replace('BUILD_ID', release),
    };
    if (!(name in files)) { res.writeHead(404).end(); return; }
    const respond = () => {
      res.writeHead(200, {
        'Content-Type': name.endsWith('.js') ? 'application/javascript' : 'text/html',
        'Cache-Control': 'no-cache',
      });
      res.end(files[name]);
    };
    if (stallNavigation && name === 'index.html') {
      const timer = setTimeout(respond, 10000);
      res.on('close', () => clearTimeout(timer));
    } else respond();
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const url = `http://127.0.0.1:${server.address().port}/player/`;
  let browser;
  try {
    browser = await engine.launch();
    const context = await browser.newContext();
    const original = await context.newPage();
    await original.goto(url);
    await original.waitForFunction(() => navigator.serviceWorker.controller !== null);
    await original.evaluate(async () => {
      const media = await caches.open('sparrow-media-v1');
      await media.put('./_audio/test', new Response('downloaded music'));
    });
    const tab = await context.newPage();
    await tab.goto(url);
    assert.equal(await tab.evaluate(() => window.release), 'legacy');

    // Even a legacy worker can be replaced while both tabs remain open.
    await original.evaluate(() => {
      window.workerChanged = false;
      navigator.serviceWorker.addEventListener('controllerchange', () => window.workerChanged = true, {once: true});
    });
    release = 'first';
    await tab.reload();
    await original.waitForFunction(() => window.workerChanged);
    await tab.waitForFunction(async () => {
      const registration = await navigator.serviceWorker.getRegistration();
      return registration.active?.state === 'activated' && navigator.serviceWorker.controller?.state === 'activated' &&
        !registration.installing && !registration.waiting &&
        (await caches.keys()).includes('sparrow-shell-first') &&
        (await (await fetch('index.html')).text()).includes('build=first') &&
        (await (await fetch('app.js?build=first')).text()).includes('window.release = "first"');
    });
    await tab.reload();
    assert.equal(await tab.evaluate(() => window.release), 'first', await tab.content());
    assert.equal(await original.evaluate(() => window.release), 'legacy');

    // Once the new policy is installed, a single ordinary reload gets the
    // latest document and script, even if the new worker is still installing.
    release = 'second';
    await tab.reload();
    assert.equal(await tab.evaluate(() => window.release), 'second');
    await tab.waitForFunction(async () => {
      const registration = await navigator.serviceWorker.getRegistration();
      return !registration.installing && !registration.waiting &&
        (await caches.keys()).includes('sparrow-shell-second');
    });
    assert.equal(await tab.evaluate(async () => (await (await fetch('app.js?build=first')).text()).includes('"first"')), true);
    stallNavigation = true;
    const stalled = Date.now();
    await tab.reload();
    assert.equal(await tab.evaluate(() => window.release), 'second');
    assert(Date.now() - stalled < 7000, 'Cached page should not wait for a stalled server');
    stallNavigation = false;
    await context.setOffline(true);
    await tab.reload();
    assert.equal(await tab.evaluate(() => window.release), 'second');
    assert.equal(await tab.evaluate(async () => (await (await caches.open('sparrow-media-v1')).match('./_audio/test')).text()), 'downloaded music');
    console.log(`PASS ${engine.name()}: normal reload, open tabs, offline shell and downloads`);
  } finally {
    await browser?.close();
    server.close();
  }
}

(async () => {
  await run(process.argv[2] === 'webkit' ? webkit : chromium);
})().catch(error => { console.error(error); process.exitCode = 1; });

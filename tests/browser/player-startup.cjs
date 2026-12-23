// Serve the production bundle with an analytics script appended by a proxy.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {chromium, webkit} = require('playwright');

const root = path.resolve(__dirname, '../../composeApp/build/dist/wasmJs/productionExecutable');
const base = 'https://music.test/player/';
const beacon = 'https://analytics.invalid/scripts/beacon.js';
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8')
  .replace('</body>', `<script defer src="${beacon}"></script></body>`);

async function run(engine) {
  const browser = await engine.launch();
  try {
    const page = await browser.newPage({serviceWorkers: 'block'});
    const wasm = new Set();
    let blocked = false;
    await page.route('**/*', route => {
      const url = route.request().url();
      if (url === beacon) {
        blocked = true;
        return route.abort('blockedbyclient');
      }
      if (url === base) return route.fulfill({contentType: 'text/html', body: html});
      if (!url.startsWith(base)) return route.abort();
      const asset = new URL(url).pathname.slice('/player/'.length);
      if (asset.endsWith('.wasm')) wasm.add(asset);
      return route.fulfill({path: path.join(root, asset)});
    });
    await page.goto(base);
    await page.locator('#sparrow-loading').waitFor({state: 'detached'});
    // The static fixture has no sessions. Compose's canvas receives clicks
    // at the locations of its accessibility nodes.
    await page.getByRole('button', {name: 'Sign in manually'}).click({force: true});
    const logo = page.locator('#sparrow-sign-in h1 img[alt="Sparrow"]');
    await logo.evaluate(image => image.decode());
    assert.equal(await logo.evaluate(image => image.currentSrc), `${base}sparrow-header.svg`);
    assert.equal(await page.locator('.sparrow-login').evaluate(el =>
      getComputedStyle(el).getPropertyValue('--accent').trim()), '#e5a00d');
    assert(blocked);
    assert.equal(await page.locator('section[role="alert"]').count(), 0);
    assert.deepEqual([...wasm].sort(), fs.readdirSync(root).filter(name => name.endsWith('.wasm')).sort());

    // Required player scripts still need a visible recovery action.
    await page.route(`${base}sparrow-player.js*`, route => route.abort());
    await page.reload();
    const retry = page.getByRole('alert').getByRole('button', {name: 'Retry'});
    await retry.waitFor();
    assert.equal(await retry.evaluate(el => getComputedStyle(el).backgroundColor), 'rgb(229, 160, 13)');
    console.log(`PASS ${engine.name()}: relative Wasm URLs, sign-in logo, blocked analytics and startup recovery`);
  } finally {
    await browser.close();
  }
}

(async () => {
  for (const engine of [chromium, webkit]) await run(engine);
})().catch(error => { console.error(error); process.exitCode = 1; });

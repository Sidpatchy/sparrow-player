// Use the built player, a real server, synthetic audio and local sidecars. No provider calls.
const assert = require('node:assert/strict');
const {execFileSync, spawn} = require('node:child_process');
const {once} = require('node:events');
const fs = require('node:fs');
const net = require('node:net');
const os = require('node:os');
const path = require('node:path');
const {chromium, firefox, webkit} = require('playwright');
const {expect} = require('playwright/test');

const player = path.resolve(__dirname, '../..');
const server = process.env.SPARROW_TEST_SERVER ||
  path.resolve(player, '../sparrow-server/build/install/sparrow-server/bin/sparrow-server');
const username = 'lyric-test', password = 'Local-test-only!';

async function check(engine, width, origin) {
  const browser = await engine.launch();
  let page;
  try {
    const mobile = width < 600;
    page = await browser.newPage({
      viewport: {width, height: 844}, isMobile: mobile, hasTouch: mobile, serviceWorkers: 'block',
    });
    const errors = [], requests = [];
    page.on('pageerror', e => errors.push(e.message));
    page.on('request', r => {
      if (r.url().includes('/getLyricsBySongId')) requests.push(new URL(r.url()).searchParams);
    });
    const button = name => page.getByRole('button', {name, exact: typeof name === 'string'}).first();
    async function tap(locator) {
      await locator.waitFor();
      const {x, y, width, height} = await locator.boundingBox();
      if (mobile) await page.touchscreen.tap(x + width / 2, y + height / 2);
      else await page.mouse.click(x + width / 2, y + height / 2);
    }
    await page.goto(origin + '/player/');
    await page.locator('[data-sparrow-field="login-username"]').fill(username);
    await page.locator('[data-sparrow-field="login-password"]').fill(password);
    await button('Sign in').click();
    await tap(button('Library'));
    await tap(button(/^Albums \d+/));
    await tap(button('Neon Paper Birds'));
    await button('Play album').waitFor();
    await page.evaluate(() => {
      const seek = SparrowAudioTimeline.prototype.seek;
      window.lyricSeeks = [];
      SparrowAudioTimeline.prototype.seek = function(seconds, ...args) {
        window.lyricSeeks.push(seconds);
        return seek.call(this, seconds, ...args);
      };
    });
    await tap(button('Play album'));
    await tap(button(/^(First Light Paper Birds|Paper Birds First Light)$/));
    await button('Collapse now playing').waitFor();
    // Stop the clock while aiming at a timed line, especially on slow CI machines.
    await tap(button('Pause'));
    await button('Play').waitFor();
    const cover = page.getByRole('img', {name: 'Album cover: Neon', exact: true});
    await expect(cover).toBeInViewport();
    await page.getByText('44.1 / 16', {exact: true}).waitFor();
    await tap(button(/^(More|Track menu)$/));
    await tap(button(/Show lyrics/i));
    const line = button('Streetlights on the water');
    await line.waitFor();
    if (mobile) {
      await expect(cover).toHaveCount(0);
    } else {
      await expect(cover).toBeInViewport();
      await page.setViewportSize({width: 1920, height: 1000});
      await expect.poll(async () => (await cover.boundingBox())?.width ?? 0).toBeGreaterThan(600);
      const art = await cover.boundingBox();
      assert((await line.boundingBox()).x > art.x + art.width, 'Lyrics should be beside the cover');
      assert((await button('Play').boundingBox()).width >= 80, 'Transport should grow with the window');
    }
    await tap(button('Lyrics options'));
    await tap(button(/Show translation/));
    const translated = button('Streetlights on the water Réverbères');
    if (!mobile) {
      await tap(button('Queue'));
      await expect(button('UP NEXT')).toBeInViewport();
      await expect(translated).toBeInViewport();
      await expect(cover).toBeInViewport();
      await tap(button('Queue'));
      await expect(button('UP NEXT')).toHaveCount(0);
      await expect(translated).toBeInViewport();
    }
    await tap(translated);
    await page.waitForFunction(() => window.lyricSeeks.includes(6.7));
    await tap(button('Lyrics options'));
    await tap(button('Adjust timing'));
    await tap(button('Earlier'));
    await page.getByText('100 ms earlier', {exact: true}).waitFor();
    await tap(button('Apply'));
    await tap(translated);
    await page.waitForFunction(() => window.lyricSeeks.includes(6.6));
    await tap(button('Next track'));
    await page.getByText('320 kbps', {exact: true}).waitFor();
    await expect(page.getByText('44.1 / 16', {exact: true})).toHaveCount(0);
    const missing = page.getByText('No lyrics found for this track.', {exact: true});
    await expect(missing).toBeInViewport();
    // Smart Cache can fetch Lanterns while First Light is paused, so check
    // for one enhanced lookup per song once both tracks have been opened.
    assert.equal(requests.length, 2);
    assert.equal(new Set(requests.map(r => r.get('id'))).size, 2);
    assert(requests.every(r => r.get('id') && r.get('enhanced') === 'true'));
    if (!mobile) {
      await expect(cover).toBeInViewport();
      await tap(button('Lyrics'));
      await expect(missing).toHaveCount(0);
      await expect(cover).toBeInViewport();
      await tap(button(/^Playback path:/));
      await expect(page.getByText('MP3 · 320 kbps · 44.1 kHz', {exact: true})).toBeInViewport();
      await tap(button('Close'));
    }
    assert.deepEqual(errors, []);
    console.log(`${engine.name()} ${width}px: lyrics layout, translation, 6.7s and adjusted 6.6s seeks, FLAC and MP3 quality`);
  } catch (error) {
    if (page) console.error(await page.locator('body').ariaSnapshot());
    throw error;
  } finally {
    await browser.close();
  }
}

async function run() {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'sparrow-lyrics-'));
  let child;
  try {
    const listener = net.createServer().listen(0, '127.0.0.1');
    await once(listener, 'listening');
    const {port} = listener.address();
    await new Promise(resolve => listener.close(resolve));
    const origin = `http://127.0.0.1:${port}`;
    const env = {
      ...Object.fromEntries(Object.entries(process.env).filter(([key]) => !/^(SPARROW_|SPICY_)/.test(key))),
      SPARROW_DB: path.join(root, 'test.sqlite'), SPARROW_HOST: '127.0.0.1', SPARROW_PORT: String(port),
      SPARROW_OFFLINE: 'true', SPARROW_USERS: JSON.stringify({[username]: password}),
      SPARROW_PLAYER_DIR: path.join(player, 'composeApp/build/dist/wasmJs/productionExecutable'),
    };
    const folder = path.join(root, 'Neon');
    fs.mkdirSync(folder);
    execFileSync('ffmpeg', ['-v', 'error', '-f', 'lavfi', '-i', 'color=c=teal:s=256x256',
      '-frames:v', '1', path.join(folder, 'cover.png')]);
    execFileSync('ffmpeg', ['-v', 'error', '-f', 'lavfi', '-i', 'sine=duration=40',
      '-metadata', 'artist=Paper Birds', '-metadata', 'album=Neon', '-metadata', 'title=First Light',
      '-metadata', 'track=1', path.join(folder, '01.flac')]);
    execFileSync('ffmpeg', ['-v', 'error', '-f', 'lavfi', '-i', 'sine=duration=40', '-b:a', '320k',
      '-metadata', 'artist=Paper Birds', '-metadata', 'album=Neon', '-metadata', 'title=Lanterns',
      '-metadata', 'track=2', path.join(folder, '02.mp3')]);
    fs.writeFileSync(path.join(folder, '01.ttml'), `<tt xml:lang="en"><body><div>
      <p begin="0.2" end="3"><span begin="0.2" end="1">We</span> <span begin="1" end="3">left</span></p>
      <p begin="3.2" end="6.5">Two voices on the wire</p>
      <p begin="6.7" end="12.3"><span begin="6.7" end="9">Streetlights</span> <span begin="9" end="12.3">on the water</span></p>
      <p begin="13" end="16">Across the river</p>
      </div></body></tt>`);
    fs.writeFileSync(path.join(folder, '01.fr.translation.lrc'), '[00:06.70]Réverbères');
    execFileSync(server, ['import', folder], {env});
    child = spawn(server, ['serve'], {env, stdio: ['ignore', 'ignore', 'inherit']});
    await expect.poll(async () => fetch(origin + '/player/').then(r => r.ok).catch(() => false),
      {timeout: 20000}).toBe(true);
    for (const [engine, width] of [[chromium, 390], [chromium, 1150], [webkit, 390], [webkit, 1150], [firefox, 1150]])
      await check(engine, width, origin);
  } finally {
    if (child && child.exitCode === null && !child.signalCode) {
      const stopped = once(child, 'exit');
      child.kill('SIGTERM');
      await stopped;
    }
    fs.rmSync(root, {recursive: true, force: true});
  }
}
run().catch(error => { console.error(error); process.exitCode = 1; });

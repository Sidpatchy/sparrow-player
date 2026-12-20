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

async function check(engine, width, origin, albumId) {
  const browser = await engine.launch();
  let page;
  try {
    const mobile = width < 600;
    page = await browser.newPage({
      viewport: {width, height: 844}, isMobile: mobile, hasTouch: mobile,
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
    await button('Library').waitFor();
    await page.goto(origin + '/player/offline.js');
    await page.evaluate(([key, albumId]) => {
      sessionStorage.setItem(key, JSON.stringify({tab: 'Library', screen: {page: 'Album', albumId},
        history: [{page: 'Library'}]}));
    }, [`sparrow.player.v1.${origin}\x1f${username}\x1fnavigation`, albumId]);
    await page.goto(origin + '/player/');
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
    await tap(button(/^(More|Track menu)$/));
    await tap(button(/Show lyrics/i));
    await button('Streetlights on the water').waitFor();
    await tap(button('Lyrics options'));
    await tap(button(/Show translation/));
    const translated = button('Streetlights on the water Réverbères');
    await tap(translated);
    await page.waitForFunction(() => window.lyricSeeks.includes(6.7));
    await tap(button('Lyrics options'));
    await tap(button('Adjust timing'));
    await tap(button('Earlier'));
    await page.getByText('100 ms earlier', {exact: true}).waitFor();
    await tap(button('Apply'));
    await tap(translated);
    await page.waitForFunction(() => window.lyricSeeks.includes(6.6));
    assert.equal(requests.length, 1);
    assert.equal(requests[0].get('enhanced'), 'true');
    assert.deepEqual(errors, []);
    console.log(`${engine.name()} ${width}px: one enhanced request, translation, 6.7s and adjusted 6.6s seeks`);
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
    execFileSync('ffmpeg', ['-v', 'error', '-f', 'lavfi', '-i', 'sine=duration=40',
      '-metadata', 'artist=Paper Birds', '-metadata', 'album=Neon', '-metadata', 'title=First Light',
      '-metadata', 'track=1', path.join(folder, '01.flac')]);
    fs.writeFileSync(path.join(folder, '01.ttml'), `<tt xml:lang="en"><body><div>
      <p begin="0.2" end="3"><span begin="0.2" end="1">We</span> <span begin="1" end="3">left</span></p>
      <p begin="3.2" end="6.5">Two voices on the wire</p>
      <p begin="6.7" end="12.3"><span begin="6.7" end="9">Streetlights</span> <span begin="9" end="12.3">on the water</span></p>
      <p begin="13" end="16">Across the river</p>
      </div></body></tt>`);
    fs.writeFileSync(path.join(folder, '01.fr.translation.lrc'), '[00:06.70]Réverbères');
    const albumId = execFileSync(server, ['import', folder], {env, encoding: 'utf8'}).trim().split('\n').at(-1);
    child = spawn(server, ['serve'], {env, stdio: ['ignore', 'ignore', 'inherit']});
    await expect.poll(async () => fetch(origin + '/player/').then(r => r.ok).catch(() => false),
      {timeout: 20000}).toBe(true);
    for (const [engine, width] of [[chromium, 390], [chromium, 1150], [webkit, 390], [firefox, 1150]])
      await check(engine, width, origin, albumId);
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

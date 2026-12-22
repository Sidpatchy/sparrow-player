// Exercise real application screens against an isolated, newly provisioned Sparrow server.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const net = require('node:net');
const http = require('node:http');
const { spawn, execFileSync } = require('node:child_process');
const { chromium, devices, firefox, webkit } = require('playwright');
const { expect } = require('playwright/test');

const player = path.resolve(__dirname, '../..');
const server = process.env.SPARROW_TEST_SERVER ||
  path.resolve(player, '../sparrow-server/build/install/sparrow-server/bin/sparrow-server');
const distribution = path.join(player, 'composeApp/build/dist/wasmJs/productionExecutable');
const username = 'field-test';
const password = 'Local-generated-password-2026!';
const expected = new Set([
  'server-url', 'setup-code', 'login-username', 'login-password', 'login-api-key',
  'search', 'release-year', 'music-roots', 'local-endpoint', 'remote-endpoint',
  'new-user-username', 'new-user-email', 'new-user-password',
  'plex-snapshot-path', 'plex-source', 'plex-path-mapping', 'playlist-name',
  'artist-merge-search', 'metadata-name', 'metadata-romanizedName', 'metadata-title', 'metadata-originalYear',
  'metadata-releaseTypes', 'metadata-label', 'metadata-year', 'metadata-artist',
  'metadata-genre', 'metadata-disc', 'metadata-position',
  'provider-musicbrainz-url', 'provider-acoustid-url', 'provider-user-agent',
  'provider-acoustid-key', 'provider-fanart-key', 'provider-public-url',
  'podcast-directory',
  'oidc-issuer', 'oidc-client-id', 'oidc-client-secret', 'oidc-redirect-uri',
  'oidc-allowed-group', 'oidc-admin-group', 'oidc-credential-days',
]);
const appManagedSettings = new Set([
  'SPARROW_ACOUSTID_KEY', 'SPARROW_ACOUSTID_URL', 'SPARROW_FANART_KEY', 'SPARROW_JUKEBOX',
  'SPARROW_MUSICBRAINZ_URL', 'SPARROW_MUSIC_ROOTS', 'SPARROW_OFFLINE',
  'SPARROW_OIDC_ADMIN_GROUP', 'SPARROW_OIDC_ALLOWED_GROUP', 'SPARROW_OIDC_CLIENT_ID',
  'SPARROW_OIDC_CLIENT_SECRET', 'SPARROW_OIDC_CREDENTIAL_TTL_DAYS', 'SPARROW_OIDC_ISSUER',
  'SPARROW_OIDC_REDIRECT_URI', 'SPARROW_PODCAST_DIR', 'SPARROW_PUBLIC_URL',
  'SPARROW_SCAN_ON_START', 'SPARROW_USER_AGENT', 'SPARROW_USERS',
]);
// Remaining startup/deployment wiring requires a separate migration/apply workflow.
const deploymentSettings = new Set([
  'SPARROW_AUTH_KEY', 'SPARROW_DB', 'SPARROW_HOST', 'SPARROW_PLAYER_DIR',
  'SPARROW_PORT', 'SPARROW_POSTGRES_URL', 'PGUSER', 'PGPASSWORD',
]);
const pause = ms => new Promise(resolve => setTimeout(resolve, ms));

async function freePort() {
  const listener = net.createServer();
  await new Promise(resolve => listener.listen(0, '127.0.0.1', resolve));
  const port = listener.address().port;
  await new Promise(resolve => listener.close(resolve));
  return port;
}

async function fixture(large = false) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'sparrow-text-entry-'));
  const port = await freePort();
  const origin = `http://127.0.0.1:${port}`;
  const env = {
    ...process.env, SPARROW_DB: path.join(root, 'sparrow.sqlite'),
    SPARROW_OFFLINE: 'true', SPARROW_HOST: '127.0.0.1', SPARROW_PORT: String(port),
    SPARROW_PLAYER_DIR: distribution,
  };
  for (const name of Object.keys(env))
    if (name === 'SPARROW_USERS' || name === 'SPARROW_MUSIC_ROOTS' || name === 'SPARROW_SCAN_ON_START' ||
        name === 'SPARROW_POSTGRES_URL' || name === 'SPARROW_AUTH_KEY' || name.startsWith('SPARROW_OIDC_'))
      delete env[name];
  let processHandle;
  try {
    for (const [artist, album, title] of [
      ['Field Artist', 'Field Album', 'Field Track'], ['Other Artist', 'Other Album', 'Other Track'],
    ]) {
      const folder = path.join(root, artist, album);
      fs.mkdirSync(folder, {recursive: true});
      execFileSync('ffmpeg', ['-v', 'error', '-f', 'lavfi', '-i', 'sine=duration=10',
        '-metadata', `artist=${artist}`, '-metadata', `album_artist=${artist}`,
        '-metadata', `album=${album}`, '-metadata', `title=${title}`, '-metadata', 'track=1',
        '-metadata', 'date=1995', path.join(folder, '01.flac')]);
      execFileSync(server, ['import', folder], {env});
    }
    if (large) {
      // Synthetic catalog-only rows reproduce a large authenticated Home/Library
      // without copying any personal music, account or listening data.
      execFileSync('python3', ['-c', `import sqlite3,sys
c=sqlite3.connect(sys.argv[1])
def clone(table, original, changes):
    row=dict(zip([x[1] for x in c.execute('pragma table_info('+table+')')], c.execute('select * from '+table+' where id=?',(original,)).fetchone()))
    row.update(changes)
    c.execute('insert into '+table+'('+','.join(row)+') values('+','.join('?' for _ in row)+')',list(row.values()))
artist,group,edition,track=[c.execute('select id from '+t+' limit 1').fetchone()[0] for t in ('artist','album_group','edition','track')]
for i in range(127):
    clone('artist',artist,{'id':'synthetic-artist-'+str(i),'name':'Synthetic artist '+str(i)})
for i in range(823):
    group_id='synthetic-group-'+str(i)
    edition_id='synthetic-edition-'+str(i)
    clone('album_group',group,{'id':group_id,'artist_id':'synthetic-artist-'+str(i%127),'title':'Synthetic album '+str(i)})
    clone('edition',edition,{'id':edition_id,'group_id':group_id,'folder':'/synthetic/'+str(i),'created':'2026-12-08T00:00:00Z'})
    for j in range(14 if i<757 else 13):
        tid='synthetic-track-'+str(i)+'-'+str(j)
        clone('track',track,{'id':tid,'edition_id':edition_id,'path':'/synthetic/'+str(i)+'/'+str(j)+'.flac','title':'Synthetic track '+str(j)})
c.commit()
`, env.SPARROW_DB]);
    }
    const snapshot = path.join(root, 'plex.sqlite');
    execFileSync('python3', ['-c', `import sqlite3,sys
c=sqlite3.connect(sys.argv[1])
c.executescript("""
CREATE TABLE accounts(id INTEGER,name TEXT);
INSERT INTO accounts VALUES(1,'Owner');
CREATE TABLE library_sections(id INTEGER,name TEXT,section_type INTEGER);
INSERT INTO library_sections VALUES(3,'Music',8);
CREATE TABLE metadata_items(id INTEGER,library_section_id INTEGER,metadata_type INTEGER);
CREATE TABLE metadata_item_views(account_id INTEGER,library_section_id INTEGER,metadata_type INTEGER);
""")
c.close()
`, snapshot]);
    processHandle = spawn(server, ['serve'], {env, stdio: ['ignore', 'pipe', 'pipe']});
    let log = '';
    processHandle.stdout.on('data', data => { log += data; });
    processHandle.stderr.on('data', data => { log += data; });
    let code;
    for (let i = 0; i < 100; i++) {
      code = log.match(/Sparrow first-time setup code: (\S+)/)?.[1];
      if (processHandle.exitCode !== null) throw Error(log);
      if (code && await fetch(origin + '/rest/getSparrowSetup.view?f=json').then(r => r.ok).catch(() => false)) break;
      await pause(100);
    }
    assert(code, 'isolated server did not generate its setup code');
    return {origin, root, code, snapshot, async close() {
      if (processHandle.exitCode === null) {
        const exited = new Promise(resolve => processHandle.once('exit', resolve));
        processHandle.kill('SIGTERM');
        await exited;
      }
      fs.rmSync(root, {recursive: true, force: true});
    }};
  } catch (error) {
    if (processHandle) processHandle.kill('SIGTERM');
    fs.rmSync(root, {recursive: true, force: true});
    throw error;
  }
}

// Compose mirrors controls into an invisible accessibility tree. A successful
// locator lookup does not prove that WebKit painted the corresponding frame.
async function paintedPlayer(page) {
  const {width, height} = page.viewportSize();
  const frame = await page.screenshot({
    clip: {x: 0, y: 0, width, height: Math.floor(height / 2)}, scale: 'css',
  });
  return page.evaluate(async png => {
    const image = new Image();
    image.src = `data:image/png;base64,${png}`;
    await image.decode();
    const canvas = document.createElement('canvas');
    canvas.width = image.width;
    canvas.height = image.height;
    const ctx = canvas.getContext('2d');
    ctx.drawImage(image, 0, 0);
    const pixels = ctx.getImageData(0, 0, canvas.width, canvas.height).data;
    let dark = 0, light = 0;
    for (let i = 0; i < pixels.length; i += 4) {
      if (pixels[i] < 80 && pixels[i + 1] < 80 && pixels[i + 2] < 80) dark++;
      if (pixels[i] > 160 && pixels[i + 1] > 160 && pixels[i + 2] > 160) light++;
    }
    // The fixture's dark player surface and light headings must both be visible.
    return dark > canvas.width * canvas.height * .1 && light > 100;
  }, frame.toString('base64'));
}

async function postLogin(engine = webkit) {
  const f = await fixture(true);
  const browser = await engine.launch();
  let page;
  const errors = [];
  try {
    const context = await browser.newContext({
      viewport: {width: 390, height: 844}, deviceScaleFactor: 3, isMobile: true,
      hasTouch: true, serviceWorkers: 'allow',
    });
    page = await context.newPage();
    page.on('pageerror', error => errors.push(error.message));
    let releasePlayer;
    const loadingGate = new Promise(resolve => { releasePlayer = resolve; });
    const playerScript = /\/player\/sparrow-player\.js(?:\?|$)/;
    await page.route(playerScript, async route => {
      await loadingGate;
      await route.continue();
    });
    await page.goto(f.origin + '/player/', {waitUntil: 'commit'});
    await page.locator('#sparrow-loading').waitFor({timeout: 10000});
    releasePlayer();
    const field = id => page.locator(`[data-sparrow-field="${id}"]`);
    const touch = async locator => {
      await locator.waitFor({timeout: 30000});
      const box = await locator.boundingBox();
      await page.touchscreen.tap(box.x + box.width / 2, box.y + box.height / 2);
    };
    await page.getByRole('button', {name: 'Create administrator'}).waitFor({timeout: 60000});
    await page.unroute(playerScript);
    assert.equal(await page.locator('#sparrow-loading').count(), 0);
    await field('setup-code').fill(f.code);
    await field('login-username').fill(username);
    await field('login-password').fill(password);
    await page.getByRole('button', {name: 'Create administrator'}).click();
    await page.getByRole('button', {name: 'Scan library', exact: true}).waitFor({timeout: 60000});
    await page.goto(f.origin + '/player/offline.js');
    await page.evaluate(async user => {
      await fetch('/rest/deleteSparrowSession.view', {method: 'POST',
        body: new URLSearchParams({sessionUser: user, v: '1.16.1', f: 'json', c: 'login-test'})});
    }, username);
    await page.goto(f.origin + '/player/');
    await field('login-username').fill(username);
    await field('login-password').fill(password);
    // Playwright has no iOS keyboard. Deliver its visual-only resize events
    // and verify that the actual drawing buffer follows the DOM login form.
    const canvas = page.locator('canvas').first();
    const height = await canvas.evaluate(el => el.height);
    await page.evaluate(() => {
      Object.defineProperty(visualViewport, 'height', {configurable: true, value: 480});
      visualViewport.dispatchEvent(new Event('resize'));
    });
    await expect.poll(() => canvas.evaluate(el => el.height)).toBe(480 * 3);
    await page.getByRole('button', {name: 'Sign in', exact: true}).click();
    await page.evaluate(() => {
      delete visualViewport.height;
      visualViewport.dispatchEvent(new Event('resize'));
    });
    await expect.poll(() => canvas.evaluate(el => el.height)).toBe(height);
    await page.getByRole('button', {name: 'Library', exact: true}).waitFor({timeout: 60000});
    await expect.poll(() => paintedPlayer(page), {message: 'First signed-in frame was blank'}).toBe(true);
    await touch(page.getByRole('button', {name: 'Home', exact: true}));
    await page.getByText('MIXES FOR YOU', {exact: true}).waitFor({timeout: 30000});
    await expect.poll(() => paintedPlayer(page), {message: 'Home did not paint'}).toBe(true);
    await page.screenshot({path: path.join(os.tmpdir(), 'sparrow-webkit-post-login.png')});
    const library = page.getByRole('button', {name: 'Library', exact: true});
    await touch(library);
    const entry = name => page.getByRole('button', {name: new RegExp(`^${name} \\d+`)});
    await entry('Artists').waitFor({timeout: 30000});
    for (const [name, first] of [['Artists', 'Field Artist'], ['Tracks', 'Field Track'], ['Albums', 'Field Album']]) {
      const start = Date.now();
      await touch(entry(name));
      await page.getByRole('button', {name: new RegExp(first)})
        .or(page.getByText(first, {exact: false})).first().waitFor({timeout: 30000});
      console.log(`${name} first rows, large mobile ${engine.name()} fixture: ${Date.now() - start} ms`);
      if (name === 'Artists') {
        const artistBounds = title => page.getByText(title, {exact: true}).first().boundingBox();
        const [a, b, c, nextRow] = await Promise.all(
          ['Field Artist', 'Other Artist', 'Synthetic artist 0', 'Synthetic artist 1'].map(artistBounds)
        );
        assert(a.x < b.x && b.x < c.x && Math.abs(a.y - c.y) < 2 && nextRow.y > c.y,
          'A 390-point phone should fit three artists before wrapping');
      }
      await touch(library);
      await entry('Artists').waitFor({timeout: 30000});
    }
    await page.reload();
    await page.getByRole('button', {name: 'Library', exact: true}).waitFor({timeout: 60000});
    assert.equal(await page.locator('form#sparrow-sign-in').count(), 0);
    await expect.poll(() => paintedPlayer(page), {message: 'Restored session did not paint'}).toBe(true);
    await page.waitForFunction(() => navigator.serviceWorker?.controller != null, {}, {timeout: 30000});
    // Playwright cannot intercept requests from a service-worker-controlled
    // page. Retain the cookie session in a separate context for transport tests.
    const recoveryContext = await browser.newContext({
      viewport: {width: 390, height: 844}, deviceScaleFactor: 3, isMobile: true,
      hasTouch: true, serviceWorkers: 'block', storageState: await context.storageState(),
    });
    page = await recoveryContext.newPage();
    page.on('pageerror', error => errors.push(error.message));
    const recoveredLibrary = page.getByRole('button', {name: 'Library', exact: true});
    // A rejected session fetch must not be mistaken for an expired sign-in.
    let failures = 0;
    const sessionRoute = /\/rest\/getSparrowSession\.view(?:\?|$)/;
    await page.route(sessionRoute, route => ++failures <= 2 ? route.abort() : route.continue());
    await page.goto(f.origin + '/player/');
    await recoveredLibrary.waitFor({timeout: 60000});
    assert.equal(failures, 3);
    assert.equal(await page.locator('form#sparrow-sign-in').count(), 0);
    await page.unroute(sessionRoute);
    await page.route(sessionRoute, route => route.abort());
    await page.reload();
    const retry = page.getByRole('button', {name: 'Retry connection'});
    await retry.waitFor({timeout: 60000});
    assert.equal(await page.locator('form#sparrow-sign-in').count(), 0);
    await page.unroute(sessionRoute);
    await touch(retry);
    await recoveredLibrary.waitFor({timeout: 60000});
    assert.equal(await page.locator('form#sparrow-sign-in').count(), 0);
    assert.deepEqual(errors, []);
    console.log(`PASS mobile ${engine.name()}, large catalog, cookie sign-in, Home, Library, reload, connection recovery`);
  } catch (error) {
    console.error(`${engine.name()} errors:`, errors);
    if (page) {
      console.error(await page.locator('body').ariaSnapshot());
      await page.screenshot({path: path.join(os.tmpdir(), 'sparrow-webkit-post-login-failure.png')});
    }
    throw error;
  } finally {
    await browser.close();
    await f.close();
  }
}

// Playwright's WebKit mobile context has taps but no wheel or swipe API.
// Feed the Compose surface the same pointer gesture as a touch scroll.
async function swipe(page, x, top, bottom, up = true) {
  await page.evaluate(async ([x, top, bottom, up]) => {
    const start = up ? bottom : top, end = up ? top : bottom;
    let target = document.elementFromPoint(x, start);
    while (target?.shadowRoot) {
      const next = target.shadowRoot.elementFromPoint(x, start);
      if (!next || next === target) break;
      target = next;
    }
    const send = (type, y, buttons) => target?.dispatchEvent(new PointerEvent(type, {
      bubbles: true, composed: true, cancelable: true, pointerId: 77, pointerType: 'touch',
      clientX: x, clientY: y, isPrimary: true, button: type === 'pointermove' ? -1 : 0, buttons,
    }));
    send('pointerdown', start, 1);
    for (let step = 1; step <= 8; step++) {
      send('pointermove', start + (end - start) * step / 8, 1);
      await new Promise(resolve => setTimeout(resolve, 16));
    }
    send('pointerup', end, 0);
  }, [x, top, bottom, up]);
}

async function run(engine, mobile, layoutsOnly = false) {
  const f = await fixture();
  let browser, context, page;
  try {
    browser = await engine.launch(engine.name() === 'firefox' ? {
      firefoxUserPrefs: {'webgl.force-enabled': true, 'webgl.disabled': false,
        'webgl.enable-webgl2': true, 'webgl.allow-software-rendering': true},
    } : {});
    context = await browser.newContext({
      viewport: mobile ? {width: 390, height: 844} : {width: 1100, height: 950},
      isMobile: mobile, hasTouch: mobile, serviceWorkers: 'block',
    });
    page = await context.newPage();
  } catch (error) {
    await browser?.close();
    await f.close();
    throw error;
  }
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  const covered = new Set();
  const btn = name => page.getByRole('button', {name, exact: typeof name === 'string'});
  const input = field => page.locator(`[data-sparrow-field="${field}"]`);
  const prefix = `sparrow.player.v1.${f.origin}\x1f${username}\x1f`;
  const clip = engine.name() === 'chromium';
  if (clip) await context.grantPermissions(['clipboard-read', 'clipboard-write'], {origin: f.origin});

  // Canvas navigation uses native pointer/touch input. The editable nodes themselves are real DOM.
  async function reveal(locator) {
    if (layoutsOnly) {
      // The layout controls fit in these viewports. Scrolling while Compose is
      // still placing a new screen can move the settings picker out of sight.
      await expect(locator).toBeInViewport({ratio: 1, timeout: 15000});
      return locator.boundingBox();
    }
    await locator.waitFor({state: 'attached', timeout: 3000}).catch(() => {});
    const viewport = page.viewportSize();
    for (let i = 0; i < 45; i++) {
      const box = await locator.boundingBox({timeout: 300}).catch(() => null);
      if (box && box.width > 0 && box.height > 0 && box.y >= 0 && box.y + box.height <= viewport.height &&
          await locator.evaluate(node => {
            const rect = node.getBoundingClientRect();
            const visible = document.elementFromPoint(rect.x + rect.width / 2, rect.y + rect.height / 2);
            return visible === node || node.contains(visible) || !node.matches('input,textarea');
          }).catch(() => false)) return box;
      // Use the scrollable Compose surface outside the native textbox.
      const dialog = await page.getByRole('dialog').first().boundingBox({timeout: 100}).catch(() => null);
      const x = dialog ? dialog.x + 28 :
        viewport.width / 2 + Math.min(260, viewport.width / 2 - 6);
      const up = dialog
        ? (box && box.height > 0 ? box.y + box.height / 2 > viewport.height / 2 : i < 8 || i >= 24)
        : !box || box.y >= 0;
      const top = dialog ? Math.max(dialog.y + 65, 10) : viewport.height * .28;
      const bottom = dialog ? Math.min(dialog.y + dialog.height - 65, viewport.height - 10) : viewport.height * .76;
      if (mobile && engine.name() === 'webkit') {
        await swipe(page, x, top, bottom, up);
      } else {
        const y = dialog ? (top + bottom) / 2 : await page.evaluate(([x, height]) =>
          [.63, .45, .35, .8, .2].map(fraction => height * fraction).find(y =>
            !document.elementFromPoint(x, y)?.closest('.sparrow-entry, .sparrow-login')) ?? height * .63,
          [x, viewport.height]);
        await page.mouse.move(x, y);
        await page.mouse.wheel(0, up ? 430 : -430);
      }
      await page.waitForTimeout(150);
    }
    throw Error(`Cannot reveal ${locator}`);
  }
  async function click(locator) {
    if (!String(locator).includes('data-sparrow-field')) {
      // Dismiss the simulated soft keyboard before tapping a canvas action.
      await page.evaluate(() => {
        const active = document.activeElement;
        if (active?.matches('input,textarea') && !active.closest('form')) active.blur();
      });
      await page.waitForTimeout(120);
    }
    // Compose suspends its canvas accessibility mirror while a native interop element
    // owns focus. A tap on the non-actionable header restores canvas navigation.
    if (!await locator.count() && await page.evaluate(() => document.activeElement?.matches('input,textarea'))) {
      const viewport = page.viewportSize();
      if (mobile) await page.touchscreen.tap(viewport.width / 2, 24);
      else await page.mouse.click(viewport.width / 2, 24);
      await page.waitForTimeout(250);
    }
    const box = await reveal(locator);
    const x = box.x + box.width / 2, y = box.y + box.height / 2;
    if (mobile) await page.touchscreen.tap(x, y);
    else await page.mouse.click(x, y);
    await page.waitForTimeout(250);
  }
  async function edit(field, value, {restore = false, expectedValue = value} = {}) {
    const locator = input(field);
    await locator.waitFor({state: 'attached', timeout: 30000});
    const previous = await locator.inputValue();
    const tag = await locator.evaluate(node => node.tagName);
    assert(['INPUT', 'TEXTAREA'].includes(tag), `${field} must be native`);
    assert(await locator.evaluate(node => !!node.labels?.length), `${field} must have an associated label`);
    await click(locator);
    assert(await locator.evaluate(node => node.getRootNode().activeElement === node), `${field} did not retain focus`);
    await page.keyboard.press('Control+A');
    if (clip) {
      await page.evaluate(text => navigator.clipboard.writeText(text), value);
      await page.keyboard.press('Control+V');
    } else await page.keyboard.insertText(value);
    await page.waitForTimeout(150);
    assert.equal(await locator.inputValue(), expectedValue, `${field} did not accept text`);
    assert(await locator.evaluate(node => node.getRootNode().activeElement === node), `${field} lost focus after editing`);
    if (mobile) {
      await page.setViewportSize({width: 390, height: 420});
      await page.waitForFunction(id => {
        const node = document.querySelector(`[data-sparrow-field="${id}"]`);
        if (!node || document.activeElement !== node) return false;
        const rect = node.getBoundingClientRect();
        return rect.top >= 0 && rect.bottom <= visualViewport.height &&
          document.elementFromPoint(rect.x + rect.width / 2, rect.y + rect.height / 2) === node;
      }, field, {timeout: 5000});
      await page.setViewportSize({width: 390, height: 844});
      await page.waitForTimeout(350);
    }
    covered.add(field);
    if (restore) {
      await page.keyboard.press('Control+A');
      if (previous) await page.keyboard.insertText(previous);
      else await page.keyboard.press('Backspace');
      await page.waitForTimeout(150);
      assert.equal(await locator.inputValue(), previous, `${field} did not restore value`);
    }
  }
  async function rest(method, args = {}, write = false) {
    const data = new URLSearchParams({u: username, p: password, v: '1.16.1', f: 'json', c: 'field-tests', ...args});
    const response = await fetch(`${f.origin}/rest/${method}.view${write ? '' : '?' + data}`,
      write ? {method: 'POST', body: data} : {});
    const result = (await response.json())['subsonic-response'];
    assert.equal(result.status, 'ok', JSON.stringify(result));
    return result;
  }
  async function visit(tab, screen, offset = 0) {
    await page.goto(f.origin + '/player/offline.js');
    await page.evaluate(([key, tab, screen]) => sessionStorage.setItem(key + 'navigation',
      JSON.stringify({tab, screen, history: [{page: tab}]})), [prefix, tab, screen]);
    await page.goto(f.origin + '/player/');
    await btn('Library').waitFor({timeout: 30000});
    if (offset) {
      const {width, height} = page.viewportSize();
      await page.mouse.move(width * 0.7, height * 0.55);
      await page.mouse.wheel(0, offset);
      await pause(350);
    }
  }
  async function fields(values) {
    for (const [field, value] of Object.entries(values)) await edit(field, value, {restore: true});
  }
  async function tabTo(field, reverse = false) {
    await page.keyboard.press(reverse ? 'Shift+Tab' : 'Tab');
    await expect(input(field)).toBeFocused();
    await expect.poll(() => input(field).evaluate(node => {
      const rect = node.getBoundingClientRect();
      return document.elementFromPoint(rect.x + rect.width / 2, rect.y + rect.height / 2) === node;
    })).toBe(true);
  }

  try {
    await page.goto(f.origin + '/player/');
    await btn('Create administrator').waitFor({timeout: 30000});
    await edit('server-url', f.origin);
    await input('setup-code').waitFor();
    await edit('setup-code', f.code);
    await edit('login-username', username);
    assert.equal(await input('login-username').getAttribute('autocomplete'), 'username');
    assert.equal(await input('login-password').getAttribute('autocomplete'), 'new-password');
    assert.equal(await input('setup-code').getAttribute('type'), 'text');
    assert.equal(await input('login-password').evaluate(node => node.form.id), 'sparrow-sign-in');
    assert.equal(await input('login-password').evaluate(node => node.form.method), 'post');
    await edit('login-password', password);
    await click(btn('Create administrator'));
    await btn(/^Library & scanning/).waitFor({timeout: 30000});
    assert.equal((await rest('getUser', {username})).user.adminRole, true);

    if (layoutsOnly) {
      await page.setViewportSize({width: 1400, height: 850});
      const album = (await rest('search3', {query: 'Field Album'})).searchResult3.album[0];
      await visit('Library', {page: 'Album', albumId: album.id});
      await click(btn('Play album'));
      const expand = btn('Field Track Field Artist');
      const collapse = btn('Collapse now playing');
      const upNext = btn('UP NEXT');
      await click(expand);
      await collapse.waitFor();
      // Keep the short fixture from advancing while comparing styles and reloading.
      await click(btn('Pause'));
      await reveal(btn('Play'));
      assert.equal(await upNext.count(), 0, 'Large artwork should open without a queue');
      const mute = btn('Mute or unmute');
      const classicShuffle = await reveal(btn('Shuffle'));
      assert(classicShuffle.y > (await reveal(mute)).y, 'Classic should keep shuffle below volume');
      assert.equal((await reveal(btn('Lyrics'))).y, classicShuffle.y);
      await click(btn('Queue'));
      await upNext.waitFor();
      await click(btn('BACK TO'));
      await click(upNext);
      await btn('RELATED').waitFor();
      await click(collapse);
      await click(expand);
      await collapse.waitFor();
      assert.equal(await upNext.count(), 0, 'Opening the queue must not change the default');
      await click(collapse);

      await click(btn('Settings'));
      await click(btn('Appearance'));
      await page.setViewportSize({width: 1400, height: 1000});
      const controls = /^Controls on wide screens /;
      const chooseControls = async style => {
        await click(btn(controls));
        await click(page.getByRole('radio', {name: style, exact: true}).or(btn(style)));
        await btn(new RegExp(`^Controls on wide screens ${style}`)).waitFor();
      };
      await btn(/^Controls on wide screens Classic/).waitFor();
      await chooseControls('Centered icons and labels');
      const volume = btn(/^Show volume slider/).or(page.getByRole('switch', {name: /^Show volume slider/}));
      await click(volume);
      await click(expand);
      await reveal(collapse);
      await expect(mute).toHaveCount(0);
      assert((await reveal(btn('Shuffle'))).y < (await reveal(btn('Lyrics'))).y);
      await click(btn('Lyrics'));
      await expect(page.getByText('No lyrics found for this track.', {exact: true})).toBeInViewport();
      await click(collapse);
      await chooseControls('Centered icons only');
      await page.setViewportSize({width: 1400, height: 850});
      let compactPlayX;
      for (const layout of ['Compact player + queue', 'Large artwork + queue']) {
        await click(btn(/Player layout on this device/));
        await click(page.getByRole('radio', {name: layout, exact: true}).or(btn(layout)));
        await btn(`Player layout on this device ${layout}`).waitFor();
        await click(expand);
        const queue = await reveal(upNext);
        const play = await reveal(btn('Previous track'));
        assert(play.x < queue.x, 'Playback controls should be to the left of the queue');
        if (layout === 'Compact player + queue') compactPlayX = play.x;
        else {
          assert(play.x > compactPlayX + 120, 'Large artwork should occupy its own column');
          await click(btn('Lyrics'));
          await expect(page.getByText('No lyrics found for this track.', {exact: true})).toBeInViewport();
          await expect(upNext).toBeInViewport();
          await expect(btn('Next track')).toBeInViewport();
          await click(btn('Lyrics'));
        }
        await page.setViewportSize({width: 390, height: 844});
        await expect(upNext).toBeInViewport({ratio: 1});
        if (layout === 'Compact player + queue') await click(btn('Show large artwork'));
        await page.setViewportSize({width: 1400, height: 850});
        await expect.poll(async () => (await collapse.boundingBox())?.x ?? 0).toBeGreaterThan(390);
        await click(collapse);
        await btn(`Player layout on this device ${layout}`).waitFor();
      }
      await page.reload();
      await btn('Player layout on this device Large artwork + queue').waitFor();
      await btn(/^Controls on wide screens Centered icons only/).waitFor();
      await expect.poll(() => paintedPlayer(page), {timeout: 15000}).toBe(true);
      await expect(expand).toBeEnabled();
      // Start the touch devices from the saved Appearance page, before opening
      // the player again changes the persisted navigation state.
      const saved = await context.storageState({indexedDB: true});
      await click(expand);
      await reveal(upNext);
      await expect(mute).toHaveCount(0);
      await click(collapse);
      await page.setViewportSize({width: 1400, height: 1000});
      await click(volume);
      await click(expand);
      await reveal(mute);
      await click(collapse);
      for (const deviceName of ['iPhone 13', 'Pixel 7', 'iPad Mini landscape']) {
        const device = await browser.newContext({...devices[deviceName], storageState: saved, serviceWorkers: 'block'});
        try {
          const screen = await device.newPage();
          screen.on('pageerror', error => errors.push(`${deviceName}: ${error.message}`));
          const button = name => screen.getByRole('button', {name, exact: true});
          const tap = async name => {
            const target = button(name);
            await expect(target).toBeInViewport({ratio: 1});
            await expect(target).toBeEnabled();
            // Compose paints the actual button on the canvas underneath the
            // accessibility node. Let Playwright resolve it again if it moves.
            await target.tap({force: true});
          };
          await screen.goto(f.origin + '/player/');
          await screen.getByText('Background saturation', {exact: true}).first().waitFor();
          await expect.poll(() => paintedPlayer(screen), {
            message: `${deviceName} did not finish restoring`, timeout: 15000,
          }).toBe(true);
          if (deviceName === 'iPad Mini landscape') {
            await button('Player layout on this device Large artwork + queue').waitFor();
            await screen.getByRole('button', {name: /^Controls on wide screens Centered icons only/}).waitFor();
            await tap('Field Track Field Artist');
            await expect(button('UP NEXT')).toBeInViewport();
            await tap('Lyrics');
            await expect(screen.getByText('No lyrics found for this track.', {exact: true})).toBeInViewport();
            await expect(button('UP NEXT')).toBeInViewport();
            await expect(button('Collapse now playing')).toBeInViewport({ratio: 1});
            await tap('Lyrics');
            await screen.setViewportSize(devices['iPad Mini'].viewport);
            await expect.poll(async () => (await button('UP NEXT').boundingBox())?.y ?? 0,
              {timeout: 15000}).toBeGreaterThan(768);
            await expect(button('UP NEXT')).toBeInViewport({ratio: 1});
          } else {
            await expect(screen.getByRole('button', {name: /Player layout on this device/})).toHaveCount(0);
            await expect(screen.getByRole('button', {name: controls})).toHaveCount(0);
            await tap('Field Track Field Artist');
            await expect(button('Collapse now playing')).toBeInViewport();
            await expect(button('UP NEXT')).toHaveCount(0);
            await tap('Queue');
            await expect(button('Show large artwork')).toBeInViewport();
            await expect(button('UP NEXT')).toBeInViewport();
            await tap('Show large artwork');
            await expect(button('UP NEXT')).toHaveCount(0);
            const {width, height} = screen.viewportSize();
            await swipe(screen, width / 2, height * .12, height * .7);
            await expect(button('UP NEXT')).toBeInViewport();
          }
        } finally {
          await device.close();
        }
      }
      assert.deepEqual(errors, []);
      console.log('PASS Now Playing: wide control styles, desktop and iPad layouts, phone artwork default and on-demand queue');
      return;
    }

    // Sign out, check API-key mode, then simulate a password manager that fills DOM values
    // without dispatching input events. Native form submit must read those values.
    await page.goto(f.origin + '/player/offline.js');
    await page.evaluate(async username => {
      await fetch('/rest/deleteSparrowSession.view', {method: 'POST',
        body: new URLSearchParams({sessionUser: username, v: '1.16.1', f: 'json', c: 'field-tests'})});
    }, username);
    await page.goto(f.origin + '/player/');
    await page.getByText('Use API key', {exact: true}).waitFor();
    await page.getByText('Use API key', {exact: true}).click();
    await edit('login-api-key', 'not-an-account-password');
    assert.equal(await input('login-api-key').getAttribute('autocomplete'), 'off');
    await page.getByText('Use API key', {exact: true}).click();
    assert.equal(await input('login-password').getAttribute('autocomplete'), 'current-password');
    await page.evaluate(([user, password]) => {
      document.querySelector('[data-sparrow-field="login-username"]').value = user;
      document.querySelector('[data-sparrow-field="login-password"]').value = password;
    }, [username, password]);
    assert.equal(await input('login-password').evaluate(node =>
      getComputedStyle(node.labels[0]).fontSize), '11px', 'silent autofill must float the label');
    await click(btn('Sign in'));
    await btn('Library').waitFor({timeout: 30000});
    assert(!await page.evaluate(secret => JSON.stringify(localStorage).includes(secret), password));

    await visit('Search', {page: 'Search'});
    await edit('search', 'Field Artist');
    await btn('Clear search').waitFor();
    await click(btn('Clear search'));
    assert.equal(await input('search').inputValue(), '');
    await visit('Search', {page: 'Top releases by year'});
    await edit('release-year', '1995x', {expectedValue: '1995'});
    assert.equal(await input('release-year').getAttribute('inputmode'), 'numeric');

    await visit('Settings', {page: 'Server'});
    await click(btn('Edit'));
    await edit('music-roots', `${f.root}\n${f.root}/Field Artist`);
    assert.equal(await input('music-roots').evaluate(node => node.tagName), 'TEXTAREA');
    assert.equal(await input('music-roots').getAttribute('autocapitalize'), 'none');
    await click(btn('Cancel'));
    await visit('Settings', {page: 'Server'}, 10000);
    await fields({'local-endpoint': 'http://127.0.0.1:4040', 'remote-endpoint': 'https://music.example.test'});
    await visit('Settings', {page: 'Server'}, 10000);
    if (!mobile) {
      await click(input('local-endpoint'));
      await tabTo('remote-endpoint');
      await tabTo('local-endpoint', true);
      await page.keyboard.insertText('http://unsaved.example.test:4040');
    }
    await click(btn('Add user'));
    await expect(input('new-user-username')).toBeVisible();
    for (const field of ['local-endpoint', 'remote-endpoint']) {
      await expect(input(field)).toBeHidden();
    }
    if (!mobile) {
      // The underlying native fields must not affect pixels even outside the dialog.
      // Temporarily remove their interop wrappers from painting to check the real frame.
      const frame = await page.screenshot();
      await page.evaluate(() => {
        for (const field of document.querySelectorAll('[data-sparrow-field$="-endpoint"]'))
          field.closest('.sparrow-entry').parentElement.style.opacity = '0';
      });
      assert((await page.screenshot()).equals(frame), 'Background textboxes bleed through the modal');
      await page.evaluate(() => {
        for (const field of document.querySelectorAll('[data-sparrow-field$="-endpoint"]'))
          field.closest('.sparrow-entry').parentElement.style.removeProperty('opacity');
      });
      await click(input('new-user-username'));
      for (const field of ['local-endpoint', 'remote-endpoint']) {
        assert(await input(field).evaluate(node => {
          const wrapper = node.closest('.sparrow-entry').parentElement;
          const rect = wrapper.getBoundingClientRect();
          node.focus();
          return document.activeElement !== node &&
            !wrapper.contains(document.elementFromPoint(rect.x + rect.width / 2, rect.y + rect.height / 2));
        }), `${field} can receive input through the modal`);
      }
      await tabTo('new-user-email');
      await tabTo('new-user-password');
      await tabTo('new-user-email', true);
      await tabTo('new-user-username', true);
      // Create is disabled on an empty form. Tab from Password must reach Cancel,
      // and pressing Enter after dismissal should reopen the focused Add user button.
      await tabTo('new-user-email');
      await tabTo('new-user-password');
      await page.keyboard.press('Tab');
      await page.keyboard.press('Enter');
      await expect(input('new-user-username')).toHaveCount(0);
      await expect(input('local-endpoint')).toBeVisible();
      // Compose keeps the exiting dialog's focus layer until its animation ends.
      await page.waitForTimeout(350);
      await page.keyboard.press('Enter');
      await expect(input('new-user-username')).toBeVisible();
      await tabTo('new-user-username');
    }
    await edit('new-user-username', 'new-field-user');
    await edit('new-user-email', 'listener@example.test');
    await edit('new-user-password', 'new-listener-password');
    assert.equal(await input('new-user-password').getAttribute('autocomplete'), 'new-password');
    if (!mobile) {
      // With all fields filled, the enabled Create action is reachable from Password.
      await page.keyboard.press('Tab');
      await page.waitForTimeout(250);
      await page.keyboard.press('Enter');
      await expect(input('new-user-username')).toHaveCount(0);
      await expect.poll(async () =>
        (await rest('getUsers')).users.user.some(user => user.username === 'new-field-user')).toBe(true);
      await expect(input('local-endpoint')).toBeVisible();
      assert((await input('local-endpoint').inputValue()).includes('http://unsaved.example.test:4040'));
    } else await click(btn('Cancel'));
    await visit('Settings', {page: 'Server'}, mobile ? 1000 : 800);
    await click(btn(/Provider settings/));
    if (!mobile) {
      const viewport = page.viewportSize();
      await page.setViewportSize({width: viewport.width, height: 475});
      const order = ['provider-musicbrainz-url', 'provider-acoustid-url', 'provider-user-agent',
        'provider-acoustid-key', 'provider-fanart-key', 'provider-public-url'];
      await click(input(order[0]));
      for (const field of order.slice(1)) await tabTo(field);
      for (const field of order.slice(0, -1).reverse()) await tabTo(field, true);
      await page.setViewportSize(viewport);
    }
    await fields({
      'provider-musicbrainz-url': 'https://metadata.example.test/ws/2',
      'provider-acoustid-url': 'https://fingerprint.example.test/lookup',
      'provider-user-agent': 'Sparrow test',
      'provider-acoustid-key': 'fixture-acoustid-key',
      'provider-fanart-key': 'fixture-fanart-key',
      'provider-public-url': 'https://music.example.test',
    });
    assert.equal(await input('provider-acoustid-key').getAttribute('autocomplete'), 'off');
    assert.equal(await input('provider-fanart-key').getAttribute('type'), 'password');
    await click(btn('Cancel'));

    await visit('Settings', {page: 'Server'}, mobile ? 1000 : 800);
    await click(btn(/Podcast storage/));
    await edit('podcast-directory', `${f.root}/podcasts`);
    await click(btn('Cancel'));

    await visit('Settings', {page: 'Server'}, mobile ? 1000 : 800);
    await click(btn(/OpenID Connect/));
    await fields({
      'oidc-issuer': 'https://auth.example.test/application/o/sparrow/',
      'oidc-client-id': 'fixture-client',
      'oidc-client-secret': 'fixture-client-secret',
      'oidc-redirect-uri': 'https://music.example.test/auth/oidc/callback',
      'oidc-allowed-group': 'listeners',
      'oidc-admin-group': 'admins',
      'oidc-credential-days': '60',
    });
    assert.equal(await input('oidc-client-secret').getAttribute('autocomplete'), 'off');
    await click(btn('Cancel'));

    await visit('Settings', {page: 'Import from Plex'});
    await edit('plex-snapshot-path', f.snapshot);
    await edit('plex-source', 'field-test-plex');
    await click(btn('Inspect snapshot'));
    await btn(/Review all .* source tables/).waitFor();
    await edit('plex-path-mapping', `/plex/music => ${f.root}\n/another => ${f.root}/Other Artist`);
    assert.equal(await input('plex-path-mapping').evaluate(node => node.tagName), 'TEXTAREA');
    await click(btn('Cancel import'));

    const album = (await rest('search3', {query: 'Field Album'})).searchResult3.album[0];
    const artist = (await rest('getArtist', {id: album.artistId})).artist;
    await visit('Library', {page: artist.name, artistId: artist.id});
    await click(btn('Edit artist metadata'));
    await fields({'metadata-name': 'Corrected artist', 'metadata-romanizedName': 'Latin artist'});
    await click(btn('Merge artists…'));
    await edit('artist-merge-search', 'Other Artist');

    await visit('Library', {page: 'Album', albumId: album.id});
    await click(btn('Album actions'));
    await click(btn('Edit release metadata'));
    await fields({'metadata-title': 'Corrected album', 'metadata-originalYear': '2000', 'metadata-releaseTypes': 'Album;Live'});

    await visit('Library', {page: 'Album', albumId: album.id});
    await click(btn('Album actions'));
    await click(btn('Edit edition metadata'));
    await fields({'metadata-label': 'Corrected edition', 'metadata-year': '2001'});

    await visit('Library', {page: 'Album', albumId: album.id});
    await click(btn('Album actions'));
    await click(btn('Edit track metadata'));
    await click(btn(/Field Track/));
    await fields({'metadata-title': 'Corrected track', 'metadata-artist': 'Corrected performer',
      'metadata-genre': 'Jazz', 'metadata-disc': '2', 'metadata-position': '3'});

    await visit('Library', {page: 'Album', albumId: album.id});
    await click(btn('Play album'));
    await click(btn('Field Artist Field Track'));
    await click(btn('More'));
    await click(btn('Add to Playlist…'));
    await click(btn('New Playlist…'));
    await edit('playlist-name', 'Field test playlist');
    await click(btn('Save'));
    async function waitForPlaylist(name) {
      const deadline = Date.now() + 5000;
      while (Date.now() < deadline) {
        if ((await rest('getPlaylists')).playlists.playlist.some(p => p.name === name)) return;
        await pause(100);
      }
      assert.fail(`Playlist ${name} was not saved`);
    }
    await waitForPlaylist('Field test playlist');
    await click(btn('More'));
    await click(btn('Save Play Queue as Playlist…'));
    await edit('playlist-name', 'Field test queue');
    await click(btn('Save'));
    await waitForPlaylist('Field test queue');

    // Sonic is opt-in; verify the app can manage it and start a station.
    await visit('Settings', {page: 'Server'}, mobile ? 550 : 350);
    const enabled = btn('Enable Sparrow Sonic');
    await click(enabled);
    const sonicDeadline = Date.now() + 5000;
    while (!(await rest('getSparrowSonicAnalysisStatus')).sonicAnalysisStatus.enabled) {
      assert(Date.now() < sonicDeadline, 'Sonic was not enabled from the app');
      await pause(100);
    }
    await visit('Home', {page: 'Home'});
    await click(btn('Radio'));
    const radioDeadline = Date.now() + 10000;
    while (true) {
      const queue = (await rest('getPlayQueueByIndex')).playQueueByIndex;
      if (queue?.entry?.length >= 2) break;
      assert(Date.now() < radioDeadline, 'Radio did not populate the queue');
      await pause(250);
    }

    // A slow provider must leave visible progress, even after leaving Settings.
    let releaseLookup;
    const slowLookup = new Promise(resolve => { releaseLookup = resolve; });
    let requests = 0;
    const provider = http.createServer(async (request, response) => {
      const route = new URL(request.url, 'http://localhost').pathname;
      if (route === '/release-group' && requests++ === 0) {
        await slowLookup;
        response.writeHead(400).end();
      } else {
        response.writeHead(200, {'Content-Type': 'application/json'});
        response.end(route === '/artist' ? '{"count":1,"artists":[]}' : '{"count":0,"release-groups":[]}');
      }
    });
    await new Promise(resolve => provider.listen(0, '127.0.0.1', resolve));
    try {
      await rest('setSparrowProviderSettings', {musicBrainzUrl: `http://127.0.0.1:${provider.address().port}`}, true);
      await visit('Settings', {page: 'Server'}, mobile ? 900 : 650);
      await click(btn('Fetch missing metadata and artwork'));
      await page.getByText('Checking release metadata', {exact: true}).last().waitFor({timeout: 10000});
      await page.getByText('0 of 2 checked', {exact: true}).waitFor({timeout: 10000});
      await visit('Settings', {page: 'Server'}, mobile ? 900 : 650);
      await page.getByText('0 of 2 checked', {exact: true}).waitFor({timeout: 10000});
      releaseLookup();
      await btn('View metadata issues (1)').waitFor({timeout: 30000});
      await page.getByText('6 items checked in total', {exact: true}).waitFor();
      await click(btn('View metadata issues (1)'));
      await page.getByText(/Metadata provider returned HTTP 400/).waitFor();
      const report = (await rest('getSparrowScanReport')).scanStatus;
      assert.equal(report.operation, 'metadata');
      assert.equal(report.metadataChecked, 6);
      assert.equal(report.issueCount, 1);
    } finally {
      releaseLookup();
      provider.close();
    }

    assert.deepEqual([...covered].sort(), [...expected].sort());
    assert.deepEqual(errors, []);
    console.log(`PASS ${engine.name()} ${mobile ? 'mobile' : 'desktop'}: ${covered.size} text field identities`);
  } catch (error) {
    console.error('Covered before failure:', [...covered].sort());
    console.error(await page.locator('body').ariaSnapshot());
    console.error('Active element:', await page.evaluate(() => document.activeElement?.outerHTML.slice(0, 300)));
    await page.screenshot({path: path.join(os.tmpdir(), `sparrow-text-entry-failure-${engine.name()}-${mobile?'mobile':'desktop'}.png`)});
    throw error;
  } finally {
    await browser.close();
    await f.close();
  }
}

// Guard the inventory against introducing another canvas-only editable field.
function assertInventory() {
  const common = path.join(player, 'composeApp/src/commonMain/kotlin/com/sidpatchy/sparrow/player');
  const actual = new Set();
  for (const name of fs.readdirSync(common).filter(name => name.endsWith('.kt'))) {
    const code = fs.readFileSync(path.join(common, name), 'utf8');
    assert(!/\b(?:OutlinedTextField|BasicTextField|BasicSecureTextField|TextField)\s*\(/.test(code),
      `${name} bypasses SparrowTextField`);
    for (const match of code.matchAll(/SparrowTextField\(\s*"([^"]+)"/g))
      if (match[1] !== 'metadata-$field') actual.add(match[1]);
  }
  const metadata = fs.readFileSync(path.join(common, 'MetadataEditorScreen.kt'), 'utf8')
    .split('private val fieldLabels =')[1].split('@Composable')[0];
  for (const match of metadata.matchAll(/"([^"]+)" to "/g)) actual.add(`metadata-${match[1]}`);
  const login = fs.readFileSync(path.join(player, 'composeApp/src/wasmJsMain/resources/text-entry.js'), 'utf8');
  for (const match of login.matchAll(/entry\("([^"]+)",/g)) actual.add(match[1]);
  actual.add('login-api-key');
  assert.deepEqual([...actual].sort(), [...expected].sort(), 'Text field test inventory must match production fields');
  const serverSources = path.join(player, '../sparrow-server/src/main/java/com/sidpatchy/sparrow/server');
  const serverSettings = new Set();
  for (const name of fs.readdirSync(serverSources).filter(name => name.endsWith('.java'))) {
    const code = fs.readFileSync(path.join(serverSources, name), 'utf8');
    for (const match of code.matchAll(/"(SPARROW_[A-Z0-9_]+|PGUSER|PGPASSWORD)"/g)) serverSettings.add(match[1]);
  }
  assert.deepEqual([...serverSettings].sort(), [...appManagedSettings, ...deploymentSettings].sort(),
    'Every server setting must be inventoried alongside its app controls or deployment workflow');
}

module.exports = {fixture, paintedPlayer, swipe, username, password};

if (require.main === module) (async () => {
  const mode = process.argv[2] || 'all';
  // The standalone player layout check uses the server fixture but no field inventory.
  if (mode === 'layouts') return run(chromium, false, true);
  assertInventory();
  if (mode === 'all' || mode === 'desktop') await run(chromium, false);
  if (mode === 'all' || mode === 'mobile') await run(chromium, true);
  if (mode === 'firefox') await run(firefox, false);
  if (mode === 'webkit') await run(webkit, true);
  if (mode === 'webkit-login') await postLogin();
  if (mode === 'chromium-login') await postLogin(chromium);
})().catch(error => { console.error(error); process.exitCode = 1; });

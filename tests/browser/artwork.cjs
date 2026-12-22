// Exercise cached online choices on a real offline server. No provider or personal library is needed.
const {execFileSync} = require('node:child_process');
const path = require('node:path');
const {chromium, webkit} = require('playwright');
const {expect} = require('playwright/test');
const {fixture, paintedPlayer, swipe, username, password} = require('./text-entry.cjs');

function seed(root) {
  for (const [size, color] of [['1000x1000', 'indigo'], ['1000x666', 'teal'], ['600x600', 'orange']]) {
    execFileSync('ffmpeg', ['-v', 'error', '-f', 'lavfi', '-i', `color=c=${color}:s=${size}`,
      '-frames:v', '1', path.join(root, `${size}.png`)]);
  }
  execFileSync('python3', ['-c', `
import pathlib, sqlite3, sys
root = pathlib.Path(sys.argv[1])
with sqlite3.connect(root / 'sparrow.sqlite') as db:
    for scope in ('edition', 'artist'):
        for item, in db.execute('SELECT id FROM ' + scope):
            for priority, label, size, width, height in [
                (0, 'Square', '1000x1000', 1200, 1200),
                (10001, 'Landscape', '1000x666', None, None),
                (10002, 'Legacy', '600x600', None, None),
            ]:
                db.execute("""INSERT INTO artwork_option(id,scope,entity_id,priority,label,source,mime,image,width,height)
                              VALUES(?,?,?,?,?,'fixture','image/png',?,?,?)""",
                           (scope + item + label, scope, item, priority, label,
                            (root / (size + '.png')).read_bytes(), width, height))
    # The real bulk action can inspect this placeholder without using the network.
    db.execute("DELETE FROM artwork_option WHERE scope='artist' AND entity_id IN (SELECT id FROM artist WHERE name='Other Artist')")
    db.execute("UPDATE artist SET name='Unknown Album Artist' WHERE name='Other Artist'")
`, root]);
}

async function check(engine, mobile) {
  const f = await fixture();
  let browser;
  try {
    seed(f.root);
    browser = await engine.launch();
    const page = await browser.newPage({
      viewport: mobile ? {width: 390, height: 844} : {width: 1150, height: 900},
      isMobile: mobile, hasTouch: mobile, serviceWorkers: 'block',
    });
    const errors = [];
    page.on('pageerror', error => errors.push(error.message));
    const button = name => page.getByRole('button', {name, exact: typeof name === 'string'});
    const input = id => page.locator(`[data-sparrow-field="${id}"]`);
    const body = () => page.locator('body').ariaSnapshot();
    async function tap(control) {
      await control.waitFor();
      const {x, y, width, height} = await control.boundingBox();
      const pointer = mobile ? page.touchscreen.tap.bind(page.touchscreen) : page.mouse.click.bind(page.mouse);
      await pointer(x + width / 2, y + height / 2);
    }
    const press = name => tap(button(name));
    await page.goto(f.origin + '/player/');
    await input('setup-code').fill(f.code);
    await input('login-username').fill(username);
    await input('login-password').fill(password);
    await button('Create administrator').click();
    await button(/Library & scanning/).waitFor();
    await press(/^Metadata Missing metadata/);
    await expect(button('Find missing artwork')).toHaveCount(1);
    const portraits = 'Find missing artist portraits';
    const [bulk] = await Promise.all([
      page.waitForRequest('**/rest/refreshSparrowMetadata.view*'),
      press(portraits),
    ]);
    const form = new URLSearchParams(bulk.postData());
    expect(bulk.method()).toBe('POST');
    expect(form.get('scope')).toBe('portraits');
    expect(form.get('artworkOnly')).toBe('true');
    expect(form.has('id')).toBe(false);
    await expect.poll(body, {timeout: 10000}).toContain('Metadata refresh complete');
    await expect.poll(body).toContain('0 filled · 0 need a choice · 1 no image');

    // Hold a second scan open while browsing. The picker should see its result
    // without dropping an unsaved file preview or starting a concurrent search.
    const setAutomaticPortrait = enabled => execFileSync('python3', ['-c', `
import sqlite3, sys
with sqlite3.connect(sys.argv[1]) as db:
    db.execute("UPDATE artwork_option SET priority=? WHERE scope='artist' AND label='Square'", (int(sys.argv[2]),))
`, path.join(f.root, 'sparrow.sqlite'), enabled ? '0' : '10000']);
    setAutomaticPortrait(false);
    const startedAt = Date.now();
    let scanning = true;
    const report = route => route.fulfill({json: {'subsonic-response': {status: 'ok', scanStatus: {
      operation: 'metadata', startedAt, scanning, phase: scanning ? 'Checking artist portraits' : 'Completed',
      metadataChecked: scanning ? 0 : 1,
    }}}});
    let refreshRequests = 0;
    const startScan = route => {
      refreshRequests++;
      return report(route);
    };
    await page.route('**/rest/refreshSparrowMetadata.view*', startScan);
    await page.route('**/rest/getSparrowScanReport.view*', report);
    await press(portraits);
    await expect.poll(body).toContain('Checking artist portraits');
    await press('Library');
    await press(/^Artists\b/);
    await tap(page.getByText('Field Artist', {exact: true}).first());
    await press('Artist actions');
    await press('Change portrait');
    await expect.poll(body).toContain('Finding missing artist portraits');
    // Compose's web accessibility mirror omits aria-disabled. Exercise the
    // actual button and check that no second refresh reaches the server.
    await press('Search online');
    await expect(button(/px Current/)).toHaveCount(0);
    const [file] = await Promise.all([page.waitForEvent('filechooser'), press('Choose image…')]);
    await file.setFiles(path.join(f.root, '600x600.png'));
    await page.getByLabel('New portrait', {exact: true}).waitFor();
    setAutomaticPortrait(true);
    scanning = false;
    await expect(button('1200 × 1200 px Current Square')).toHaveCount(1, {timeout: 10000});
    expect(refreshRequests).toBe(1);
    await expect.poll(body).not.toContain('Finding missing artist portraits');
    await expect(button('Save portrait')).toHaveCount(1);
    await expect.poll(body).not.toContain('Source:');
    await press('Cancel preview');
    await expect.poll(body).toContain('Source: 1200 × 1200 px');
    await press('Close');
    await press('Settings');
    await button('Find missing artwork').waitFor();
    await page.unroute('**/rest/refreshSparrowMetadata.view*', startScan);
    await page.unroute('**/rest/getSparrowScanReport.view*', report);

    // Earlier servers can still run the combined scan but cannot limit it to artists.
    await page.route('**/rest/getOpenSubsonicExtensions.view*', async route => {
      const response = await route.fetch();
      const json = await response.json();
      const data = json['subsonic-response'];
      data.openSubsonicExtensions = data.openSubsonicExtensions.filter(e => e.name !== 'sparrowPortraitScan');
      await route.fulfill({response, json});
    });
    await page.reload();
    await button('Find missing artwork').waitFor();
    await expect(button(portraits)).toHaveCount(0);
    await page.unroute('**/rest/getOpenSubsonicExtensions.view*');
    const args = new URLSearchParams({u: username, p: password, v: '1.16.1', f: 'json', c: 'artwork-test', query: 'Field Album'});
    const response = await fetch(`${f.origin}/rest/search3.view?${args}`);
    const album = (await response.json())['subsonic-response'].searchResult3.album[0];
    const searches = [];
    // Simulate a completed provider lookup, keeping metadata reloads and saves
    // on the real offline server. The existing cached image gains a source size.
    await page.route('**/rest/refreshSparrowMetadata.view*', async route => {
      const form = new URLSearchParams(route.request().postData());
      searches.push([form.get('scope'), form.get('id'), form.get('artworkOnly')]);
      execFileSync('python3', ['-c', `
import sqlite3, sys
with sqlite3.connect(sys.argv[1]) as db:
    db.execute("UPDATE artwork_option SET width=2400,height=1600 WHERE label='Landscape' AND scope=? AND entity_id=?",
               (sys.argv[2],sys.argv[3]))
`, path.join(f.root, 'sparrow.sqlite'), form.get('scope'), form.get('id')]);
      await route.fulfill({json: {'subsonic-response': {status: 'ok', scanStatus: {scanning: false}}}});
    });
    for (const artist of [false, true]) {
      const kind = artist ? 'portrait' : 'cover';
      const screen = artist ? {page: 'Field Artist', artistId: album.artistId} : {page: 'Album', albumId: album.id};
      await page.goto(f.origin + '/player/offline.js');
      await page.evaluate(([key, screen]) => sessionStorage.setItem(key, JSON.stringify({
        tab: 'Library', screen, history: [{page: 'Library'}],
      })), [`sparrow.player.v1.${f.origin}\x1f${username}\x1fnavigation`, screen]);
      await page.goto(f.origin + '/player/');
      async function open() {
        await press(artist ? 'Artist actions' : 'Album actions');
        await press(`Change ${kind}`);
        await button(/Landscape/).waitFor();
      }
      async function checkPreview(text) {
        await expect.poll(body).toContain(text);
        // Compose mirrors offscreen choices too. Check that both the preview
        // and its resolution are actually between the tabs and the save button.
        const tab = button(artist ? 'Portrait' : 'Cover');
        const save = button(`Save ${kind}`);
        await expect.poll(async () => {
          const [top, preview, image, size, bottom] = await Promise.all([
            tab, page.getByText('Preview', {exact: true}), page.getByLabel(`New ${kind}`, {exact: true}),
            page.getByText(text, {exact: true}), save,
          ].map(el => el.boundingBox()));
          return !!(top && preview && image && size && bottom && preview.height > 0 && size.height > 0
            && preview.y >= top.y + top.height && size.y + size.height <= bottom.y
            && image.width >= 80 && image.height === image.width && image.y + image.height <= bottom.y);
        }).toBe(true);
      }
      await open();
      await expect.poll(() => paintedPlayer(page)).toBe(true);
      await expect(button('1200 × 1200 px Current Square')).toHaveCount(1);
      await expect(button('600 × 600 px Cached · Legacy')).toHaveCount(1);
      await expect(button(`Restore original ${kind}`)).toHaveCount(0);
      if (mobile) {
        // Tapping an already selected card should also reveal its preview.
        const legacy = '600 × 600 px Cached · Legacy';
        for (let i = 0; i < 2; i++) {
          await swipe(page, 25, 245, 680);
          // A sliver of the card can be visible before the swipe. Wait for
          // the square thumbnail and its labels to clear the pinned footer.
          await expect.poll(async () => {
            const box = await button(legacy).boundingBox();
            return !!box && box.height > box.width;
          }).toBe(true);
          await press(legacy);
          await checkPreview('Cached: 600 × 600 px');
        }
        await press('Cancel preview');
        await expect(button(`Save ${kind}`)).toHaveCount(0);
      }
      await press('1000 × 666 px Cached · Landscape');
      await checkPreview('Cached: 1000 × 666 px');
      await press('Search online');
      const detail = 'Source: 2400 × 1600 px · Cached: 1000 × 666 px';
      await checkPreview(detail);
      await expect(page.getByText('Select an image to preview it.')).toHaveCount(0);
      await expect(button('2400 × 1600 px Landscape')).toHaveCount(1);
      await expect(button('1200 × 1200 px Current Square')).toHaveCount(1);
      if (mobile) {
        // Rotation must keep both the comparison and resolution above the save bar.
        for (const [width, height] of [[640, 360], [390, 844]]) {
          await page.setViewportSize({width, height});
          await expect.poll(async () => (await button('Close').boundingBox())?.width).toBe(width);
          await checkPreview(detail);
        }
      }
      await press(`Save ${kind}`);
      await page.getByText(/saved to library/).first().waitFor();
      await press('Close');
      await open();
      await expect.poll(body).toContain(detail);
      await expect(button('2400 × 1600 px Current Landscape')).toHaveCount(1);
      await expect(button('1200 × 1200 px Square')).toHaveCount(1);
      await expect(button(`Restore original ${kind}`)).toHaveCount(1);
      await press('Close');
      // Earlier servers report a manual selection but no current flag or image sizes.
      const params = new URLSearchParams(args);
      params.set('scope', artist ? 'artist' : 'edition');
      params.set('id', artist ? album.artistId : album.id);
      const json = await (await fetch(`${f.origin}/rest/getSparrowMetadata.view?${params}`)).json();
      const metadata = json['subsonic-response'].metadata;
      metadata.artworkOptions = metadata.artworkOptions.map(
        ({id, label, source, coverArt}) => ({id, label, source, coverArt}));
      await page.route('**/rest/getSparrowMetadata.view*', route => route.fulfill({json}), {times: 1});
      await open();
      await expect(button('Current Landscape')).toHaveCount(1);
      await expect(button('Square')).toHaveCount(1);
      await expect.poll(body).not.toMatch(/ × |Cached:|Source:/);
      await press('Close');

      // A file preview must not borrow the current online image's dimensions.
      // Saving the upload also removes its Current badge, without losing the choices.
      await open();
      await expect.poll(body).toContain(detail);
      const [chooser] = await Promise.all([page.waitForEvent('filechooser'), press('Choose image…')]);
      await chooser.setFiles(path.join(f.root, '600x600.png'));
      await page.getByLabel(`New ${kind}`, {exact: true}).waitFor();
      await expect.poll(body).not.toContain(detail);
      await expect(button('2400 × 1600 px Current Landscape')).toHaveCount(1);
      await press(`Save ${kind}`);
      await page.getByText(/saved to library/).first().waitFor();
      await press('Close');
      await open();
      await expect(button('2400 × 1600 px Landscape')).toHaveCount(1);
      await expect(button(/px Current/)).toHaveCount(0);
      await expect.poll(body).not.toContain('Source:');
      // Cancelling a restore keeps the upload. Confirming it should restore
      // the automatic image, including its source size and Current badge.
      const restore = `Restore original ${kind}`;
      await press(restore);
      await page.getByText('Use the original artwork again', {exact: true}).waitFor();
      await expect(button(restore)).toHaveCount(1);
      await press('Cancel preview');
      await expect(button('Cancel preview')).toHaveCount(0);
      await expect(button(/px Current/)).toHaveCount(0);
      await press(restore);
      await page.getByText('Use the original artwork again', {exact: true}).waitFor();
      await press(restore);
      await page.getByText(/saved to library/).first().waitFor();
      await expect(button('1200 × 1200 px Current Square')).toHaveCount(1);
      await expect.poll(body).toContain('Source: 1200 × 1200 px · Cached: 1000 × 1000 px');
      await expect(button(restore)).toHaveCount(0);
      await press('Close');
    }
    expect(searches).toEqual([['edition', album.id, 'true'], ['artist', album.artistId, 'true']]);
    expect(errors).toEqual([]);
    console.log(`${engine.name()}: portrait scan, older servers, cover and portrait sizes, previews, saves, uploads and restores`);
  } finally {
    await browser?.close();
    await f.close();
  }
}

(async () => {
  await check(chromium, false);
  await check(webkit, true);
})().catch(error => { console.error(error); process.exitCode = 1; });

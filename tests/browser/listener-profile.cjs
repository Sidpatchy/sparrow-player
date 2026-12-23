// Exercise the real profile and its accessibility tree on an isolated server.
const assert = require('node:assert/strict');
const {chromium, webkit} = require('playwright');
const {expect} = require('playwright/test');
const {fixture, swipe, username, password} = require('./text-entry.cjs');

async function check(engine, mobile) {
  const f = await fixture();
  let browser;
  try {
    async function rest(method, args = {}) {
      const body = new URLSearchParams({v: '1.16.1', f: 'json', c: 'profile-test', u: username, p: password, ...args});
      const response = await fetch(`${f.origin}/rest/${method}.view`, {method: 'POST', body});
      const result = (await response.json())['subsonic-response'];
      assert.equal(result.status, 'ok', `${method}: ${result.error?.message}`);
      return result;
    }
    await rest('completeSparrowSetup', {code: f.code, username, password});
    const {song} = (await rest('search3', {query: 'Track'})).searchResult3;
    const id = song.find(t => t.title === 'Field Track').id;
    const other = song.find(t => t.title === 'Other Track').id;
    const time = Date.now() - 60000;
    await rest('setRating', {id, rating: 4});
    await rest('scrobble', {id, time, submission: true});
    // Other Track has more listening time. Its early skip and a play outside
    // the 180-day window leave the listener's own pick at the top.
    const events = [
      {trackId: id, source: 'manual'},
      {trackId: other, source: 'radio'},
      {trackId: other, source: 'radio'},
      {trackId: other, source: 'manual', action: 'skip', listenedMs: 2000},
      {trackId: other, source: 'manual', sessionId: 'old', occurredAt: time - 182 * 86400000},
    ].map((event, i) => ({
      eventId: `play-${i}`, sessionId: 'queue', occurredAt: time + i * 10000,
      action: 'complete', durationMs: 10000, listenedMs: 10000, ...event,
    }));
    await rest('reportSparrowListeningEvents', {events: JSON.stringify(events)});

    browser = await engine.launch();
    const page = await browser.newPage({
      viewport: mobile ? {width: 390, height: 844} : {width: 1150, height: 950},
      isMobile: mobile, hasTouch: mobile, serviceWorkers: 'block',
    });
    const errors = [], resets = [];
    page.on('pageerror', error => errors.push(error.message));
    page.on('request', request => {
      if (request.url().includes('/resetSparrowTasteProfile.')) resets.push(request.method());
    });
    const button = name => page.getByRole('button', {name, exact: typeof name === 'string'});
    async function tap(locator) {
      await expect(locator).toBeInViewport({timeout: 15000});
      const {x, y, width, height} = await locator.boundingBox();
      if (mobile) await page.touchscreen.tap(x + width / 2, y + height / 2);
      else await page.mouse.click(x + width / 2, y + height / 2);
    }
    await page.goto(f.origin + '/player/');
    await page.locator('[data-sparrow-field="login-username"]').fill(username);
    await page.locator('[data-sparrow-field="login-password"]').fill(password);
    await button('Sign in').click();
    await tap(button('Settings'));
    await tap(mobile ? button(/^Account\b/) : page.getByRole('tab', {name: 'Account'}).or(button('Account')));
    const loading = page.waitForResponse('**/rest/getSparrowTasteProfile.view*');
    await tap(button(/^Listener profile\b/));
    const chart = (await (await loading).json())['subsonic-response'].tasteProfile.visualization;
    assert.deepEqual(chart.tracks.map(track => track.id), [id, other]);
    const relative = Math.round(100 * chart.tracks[1].strength / chart.tracks[0].strength);
    const sleeve = button('Play Field Track');
    await expect(sleeve).toBeInViewport();
    await expect(button(`2 Other Track, Other Artist, ${relative}% of the top track’s influence`)).toHaveCount(1);
    await tap(button('How it works'));
    await expect(page.getByText(`“Other Track” has ${relative}% of the influence of “Field Track”.`)).toBeInViewport();
    await tap(button('Close'));
    await expect(sleeve).toBeInViewport();

    const reset = button(/^Reset listener profile\b/);
    if (mobile) await swipe(page, 200, 160, 700);
    else {
      await page.mouse.move(700, 450);
      await page.mouse.wheel(0, 600);
    }
    // The dock floats over the page. A row under it still counts as in the viewport.
    await expect.poll(async () => {
      const row = await reset.boundingBox();
      const dock = await button('Settings').boundingBox();
      return row && dock && row.height >= 48 && row.y + row.height < dock.y;
    }).toBe(true);
    await expect(page.getByText('Radio · 20 sec (48%)')).toBeInViewport();
    await expect(page.getByText('Other listening · 22 sec')).toBeInViewport();
    await expect(page.getByText('5 plays across 2 tracks in 2 sessions')).toBeInViewport();
    await tap(reset);
    await expect(page.getByRole('heading', {name: 'Reset your listener profile?'})).toBeInViewport();
    await expect(page.getByRole('button')).toHaveCount(2);
    await tap(button('Cancel'));
    // A dismissed browser dialog used to leave its controls in the accessibility
    // tree, making the visible profile unreachable after cancelling.
    await expect(button('Reset profile')).toHaveCount(0);
    await expect(reset).toBeInViewport();
    await tap(reset);
    await expect(button('Cancel')).toBeInViewport();
    if (mobile) await page.touchscreen.tap(200, 100);
    else {
      await page.keyboard.press('Tab');
      await page.keyboard.press('Escape');
    }
    await expect(reset).toBeInViewport();
    if (!mobile) {
      // Focus starts on Cancel. A complete tab cycle must return to the safe action.
      await tap(reset);
      await expect(button('Cancel')).toBeInViewport();
      await page.keyboard.press('Tab');
      await page.keyboard.press('Tab');
      await page.keyboard.press('Enter');
      await expect(reset).toBeInViewport();
    }
    assert.deepEqual(resets, []);
    await tap(reset);
    await tap(button('Reset profile'));
    await expect(button('Browse albums')).toBeInViewport();
    await expect(sleeve).toHaveCount(0);
    assert.deepEqual(resets, ['POST']);
    // A delayed report from an offline device must not bring the old profile back.
    await rest('reportSparrowListeningEvents', {events: JSON.stringify([{...events[0], eventId: 'delayed'}])});
    const {tasteProfile} = await rest('getSparrowTasteProfile', {includeVisualization: true});
    assert.equal(tasteProfile.events, 0);
    assert.equal(tasteProfile.listenedMs, 0);
    assert.equal(tasteProfile.radioMs, 0);
    assert.deepEqual(tasteProfile.visualization, {tracks: [], genres: []});
    assert.equal((await rest('getSong', {id})).song.userRating, 4);
    assert((await rest('getSparrowRecentPlays')).recentPlays.play.some(p => p.track.id === id && p.playedAt === time));
    assert.deepEqual(errors, []);
    console.log(`PASS ${engine.name()}: listener profile, guide, cancel, reset and retained history`);
  } finally {
    await browser?.close();
    await f.close();
  }
}

(async () => {
  await check(chromium, false);
  await check(webkit, true);
})().catch(error => { console.error(error); process.exitCode = 1; });

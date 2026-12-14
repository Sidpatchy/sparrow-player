// Exercise the actual browser decoder and Cache Storage without a music server.
const assert = require('node:assert/strict');
const http = require('node:http');
const path = require('node:path');
const {chromium, webkit} = require('playwright');
const {expect} = require('playwright/test');

async function check(engine, origin) {
  const browser = await engine.launch();
  try {
    const page = await browser.newPage();
    await page.goto(origin);
    for (const name of ['offline.js', 'audio-timeline.js']) {
      await page.addScriptTag({path: path.join(__dirname, '../../composeApp/src/wasmJsMain/resources', name)});
    }
    await page.evaluate(async () => {
      // One second of silent mono PCM, no network audio and no playback gesture.
      const bytes = new Uint8Array(44 + 88200);
      const view = new DataView(bytes.buffer);
      bytes.set(new TextEncoder().encode('RIFF    WAVEfmt '));
      bytes.set(new TextEncoder().encode('data'), 36);
      for (const [offset, value] of [[4, bytes.length - 8], [16, 16], [24, 44100], [28, 88200], [40, 88200]])
        view.setUint32(offset, value, true);
      for (const [offset, value] of [[20, 1], [22, 1], [32, 2], [34, 16]])
        view.setUint16(offset, value, true);
      const cache = await caches.open('sparrow-media-v1');
      await cache.put('./_audio/first', new Response(bytes, {headers: {'Content-Type': 'audio/wav'}}));
      window.events = [];
      window.timeline = new SparrowAudioTimeline(event => events.push(event));
      timeline.decode = () => { throw Error('The opener should already be decoded'); };
      sparrowOffline.warm({first: 1});
      document.querySelector('button').onclick = () => timeline.open(source, source, 0, 0, true, 1);
    });
    await expect.poll(() => page.evaluate(async () => {
      const url = await sparrowOffline.source('first');
      if (sparrowOffline.prepared(url)) {
        URL.revokeObjectURL(url);
        window.source = await sparrowOffline.source('first');
        // Advancing the selected queue immediately changes the next opener.
        sparrowOffline.warm({second: 1});
        return true;
      }
      URL.revokeObjectURL(url);
      return false;
    }), {timeout: 5000}).toBe(true);
    assert.deepEqual(await page.evaluate(() => events), []);
    await page.context().setOffline(true);
    await page.click('button');
    await page.waitForFunction(() => !!timeline.current?.voice && timeline.sample().position > 0, null, {timeout: 5000});
    assert.equal(await page.evaluate(async () => {
      timeline.clear();
      URL.revokeObjectURL(source);
      await sparrowOffline.remove('first');
      return !sparrowOffline.prepared(source) && !(await sparrowOffline.exists('first'));
    }), true);
    console.log(`${engine.name()}: prepared opener played offline and was evicted`);
  } finally {
    await browser.close();
  }
}

const server = http.createServer((req, res) => {
  res.writeHead(200, {'Content-Type': 'text/html'}).end('<button>Play</button>');
});
server.listen(0, '127.0.0.1', async () => {
  try {
    for (const engine of [chromium, webkit]) await check(engine, `http://127.0.0.1:${server.address().port}/`);
  } finally {
    server.close();
  }
});

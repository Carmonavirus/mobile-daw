// "Transfer by QR" test of the built web app: a "laptop" shows a code, a "phone" with a beat and
// an imported loop scans it (the scan is simulated by handing over the code's text, exactly what
// the phone's scanner returns) and the project arrives with its loop byte for byte. Then the other
// way round, and two devices that both want to send are told so. The pairing server is a local
// PeerServer instead of the free PeerJS cloud one the app uses.
// Usage: node tests/qr-transfer.mjs <dist folder>   (needs: npm install --no-save peer playwright)
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright');
const { ExpressPeerServer } = require('peer');
const express = require('express');
const root = path.resolve(process.argv[2] || 'build/dist/wasmJs/productionExecutable');
const types = { '.html': 'text/html', '.js': 'text/javascript', '.wasm': 'application/wasm', '.json': 'application/json', '.svg': 'image/svg+xml', '.ttf': 'font/ttf' };
const server = http.createServer((req, res) => {
  let p = decodeURIComponent(req.url.split('?')[0]);
  if (p.endsWith('/')) p += 'index.html';
  fs.readFile(path.join(root, p), (err, data) => {
    if (err) { res.writeHead(404); res.end(); return; }
    res.writeHead(200, { 'content-type': types[path.extname(p)] || 'application/octet-stream' });
    res.end(data);
  });
}).listen(0);
const url = `http://localhost:${server.address().port}/`;
const signalApp = express();
const signal = http.createServer(signalApp);
signalApp.use('/', ExpressPeerServer(signal, { path: '/' }));
await new Promise((resolve) => signal.listen(0, '127.0.0.1', resolve));
const signalPort = signal.address().port;

let failed = false;
const fail = (msg) => { console.error('FAIL: ' + msg); failed = true; process.exitCode = 1; };
const check = (ok, msg) => { if (ok) console.log('ok: ' + msg); else fail(msg); };

/** A mono 16-bit WAV, [seconds] long: big enough to need many chunks. */
function wav(freq, seconds = 30, rate = 44100) {
  const n = Math.floor(seconds * rate);
  const buf = Buffer.alloc(44 + n * 2);
  buf.write('RIFF', 0); buf.writeUInt32LE(36 + n * 2, 4); buf.write('WAVE', 8);
  buf.write('fmt ', 12); buf.writeUInt32LE(16, 16); buf.writeUInt16LE(1, 20); buf.writeUInt16LE(1, 22);
  buf.writeUInt32LE(rate, 24); buf.writeUInt32LE(rate * 2, 28); buf.writeUInt16LE(2, 32); buf.writeUInt16LE(16, 34);
  buf.write('data', 36); buf.writeUInt32LE(n * 2, 40);
  for (let i = 0; i < n; i++) buf.writeInt16LE(Math.round(Math.sin((2 * Math.PI * freq * i) / rate) * 12000), 44 + i * 2);
  return [...buf];
}

const browser = await chromium.launch({
  args: ['--autoplay-policy=no-user-gesture-required', '--use-angle=swiftshader', '--enable-unsafe-swiftshader',
    // Two browser windows on one machine: let WebRTC use plain local addresses.
    '--disable-features=WebRtcHideLocalIpsWithMdns'],
});

async function device(name) {
  const context = await browser.newContext({ viewport: { width: 390, height: 844 } });
  await context.addInitScript((port) => {
    window.DAW_QR_SERVER = { host: '127.0.0.1', port, path: '/', secure: false, config: { iceServers: [] } };
  }, signalPort);
  const page = await context.newPage();
  page.on('pageerror', (e) => console.log(`${name} page error:`, e.message));
  await page.goto(url);
  await page.waitForFunction(() => window.dawQr && window.dawShare && typeof window.dawQr.probe === 'function', null, { timeout: 60000 });
  return page;
}
const qr = (page) => page.evaluate(() => JSON.parse(window.dawQr.probe()));
const share = (page) => page.evaluate(() => JSON.parse(window.dawShare.probe()));
async function waitQr(page, want, timeout = 30000) {
  try {
    await page.waitForFunction((w) => JSON.parse(window.dawQr.probe()).state === w, want, { timeout });
  } catch (e) {
    throw new Error(`waiting for "${want}", still ${JSON.stringify(await qr(page))}`);
  }
  return qr(page);
}
const fileBytes = (page, p) => page.evaluate((p) => { const b = window.dawShare.fileBytes(p); return b ? [...b] : null; }, p);
const same = (a, b) => a && b && a.length === b.length && a.every((v, i) => v === b[i]);

try {
  // ---------------------------------------------------------------- phone → laptop
  const phone = await device('phone');
  await phone.evaluate(() => window.dawAddBeat());
  await phone.evaluate((b) => window.dawShare.importAudio(new Int8Array(b), 'loop.wav'), wav(440));
  await phone.waitForFunction(() => JSON.parse(window.dawShare.probe()).audio.length === 1, null, { timeout: 20000 });
  const phoneBeat = await share(phone);
  const loopPath = phoneBeat.audio[0];
  const loop = await fileBytes(phone, loopPath);
  check(loop && loop.length > 2000000, `the phone's beat has a ${loop.length}-byte loop`);

  const laptop = await device('laptop');
  check((await qr(laptop)).canScan === false, 'the web app shows codes rather than scanning');
  await laptop.evaluate(() => { window.dawQr.open(); window.dawQr.receive(); });
  let l = await waitQr(laptop, 'showing');
  check(/^mobiledaw:\/\/qr\/[a-z0-9]+\/receive$/.test(l.link), `the laptop shows a receive code (${l.link})`);

  await phone.evaluate((link) => window.dawQr.scanned(link), l.link);
  const pm = await qr(phone);
  check(pm.state === 'menu' && pm.forCode && pm.picking, 'scanning a receive code goes straight to picking the project to send');
  await phone.evaluate((name) => window.dawQr.send(name), phoneBeat.open);

  l = await waitQr(laptop, 'done', 60000);
  check(l.ok && l.title === 'Project received', `the laptop got the project (${l.title}: ${l.text})`);
  const p = await waitQr(phone, 'done', 20000);
  check(p.ok && p.title === 'Project sent', `the phone says it arrived (${p.title}: ${p.text})`);
  const got = await share(laptop);
  check(got.channels === phoneBeat.channels, `the laptop's copy has the phone's ${phoneBeat.channels} channels`);
  check(got.audio.length === 1, `the laptop's copy has the loop clip (${got.audio[0]})`);
  check(same(await fileBytes(laptop, got.audio[0]), loop), "the laptop's loop is byte-for-byte the phone's");
  check(got.open === phoneBeat.open || got.open.startsWith(phoneBeat.open), `the laptop opened "${got.open}"`);

  // ---------------------------------------------------------------- laptop → phone
  await laptop.evaluate(() => window.dawQr.close());
  await phone.evaluate(() => window.dawQr.close());
  const before = (await share(phone)).projects.length;
  await laptop.evaluate((name) => { window.dawQr.open(); window.dawQr.send(name); }, got.open);
  l = await waitQr(laptop, 'showing');
  check(/\/send$/.test(l.link), `the laptop shows a send code (${l.link})`);
  await phone.evaluate((link) => window.dawQr.scanned(link), l.link);
  const back = await waitQr(phone, 'done', 60000);
  check(back.ok && back.title === 'Project received', `the phone received the laptop's project (${back.title}: ${back.text})`);
  check((await share(phone)).projects.length === before + 1, 'it came in as a new project beside the original');
  const lDone = await waitQr(laptop, 'done', 20000);
  check(lDone.ok, `the laptop says it arrived (${lDone.text})`);

  // ---------------------------------------------------------------- both want to send
  await laptop.evaluate(() => window.dawQr.close());
  await phone.evaluate(() => window.dawQr.close());
  await laptop.evaluate((name) => { window.dawQr.open(); window.dawQr.send(name); }, got.open);
  l = await waitQr(laptop, 'showing');
  // The phone's scanner refuses a send code when sending; a send code opened from a link
  // receives. Force the clash at the connection level: join the send code as a sender.
  await phone.evaluate((link) => {
    window.dawQr.open();
    window.dawQr.scanned(link.replace(/\/send$/, '/receive'));
  }, l.link);
  await phone.evaluate((name) => window.dawQr.send(name), phoneBeat.open);
  const clash = await waitQr(phone, 'done', 40000);
  check(!clash.ok && /Both devices/.test(clash.text), `two senders are told what to do (${clash.text})`);

  // A code that isn't ours does nothing.
  await phone.evaluate(() => { window.dawQr.close(); window.dawQr.scanned('https://example.com/'); });
  check((await qr(phone)).state === 'none', 'a link that is not a Mobile DAW code is ignored');
} catch (e) {
  fail(e.stack || String(e));
} finally {
  await browser.close();
  server.close();
  signal.close();
}
if (!failed) console.log('QR transfer test passed');
process.exit(process.exitCode || 0);

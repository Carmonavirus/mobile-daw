// Link test: the plugin's C++ receiver (tools/receive_cli.cpp) against the phone's own transfer
// code (app/src/main/assets/qr/qr-transfer.js + PeerJS) running in Chromium, through a local
// PeerServer instead of the free PeerJS cloud one.
//  1. A 6 MB "FL package" goes phone -> plugin byte for byte, and the phone hears the plugin's answer.
//  2. A phone that is set to receive is told what to do instead.
// Usage: node fl-plugin/tests/link-test.mjs <mdl-receive binary>
//        (needs: npm install --no-save playwright peer@1.0.2)
import http from 'node:http';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { spawn } from 'node:child_process';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright');
const { ExpressPeerServer } = require('peer');
const express = require('express');

const here = path.dirname(fileURLToPath(import.meta.url));
const assets = path.resolve(here, '../../app/src/main/assets/qr');
const cli = path.resolve(process.argv[2] || 'build/mdl-receive');

let failed = false;
const check = (ok, msg) => { if (ok) console.log('ok: ' + msg); else { console.error('FAIL: ' + msg); failed = true; process.exitCode = 1; } };

// The "phone": a page with the app's transfer script.
const page = `<!doctype html><meta charset="utf-8"><script src="peerjs.min.js"></script><script src="qr-transfer.js"></script>`;
const web = http.createServer((req, res) => {
  const name = req.url.split('?')[0].slice(1);
  if (name === '' || name === 'index.html') { res.writeHead(200, { 'content-type': 'text/html' }); res.end(page); return; }
  fs.readFile(path.join(assets, path.basename(name)), (err, data) => {
    if (err) { res.writeHead(404); res.end(); return; }
    res.writeHead(200, { 'content-type': 'text/javascript' });
    res.end(data);
  });
}).listen(0, '127.0.0.1');
await new Promise((r) => web.on('listening', r));

const signalApp = express();
const signal = http.createServer(signalApp);
signalApp.use('/', ExpressPeerServer(signal, { path: '/' }));
await new Promise((resolve) => signal.listen(0, '127.0.0.1', resolve));
const signalPort = signal.address().port;

const browser = await chromium.launch({ args: ['--disable-features=WebRtcHideLocalIpsWithMdns'] });

/** Starts the receiver; resolves its link and collects its lines. */
function receiver(out) {
  const proc = spawn(cli, [out, '--server', `127.0.0.1:${signalPort}`, '--insecure-ws', '--no-ice'], { stdio: ['ignore', 'pipe', 'inherit'] });
  const lines = [];
  let onLine = () => {};
  let buf = '';
  proc.stdout.on('data', (d) => {
    buf += d;
    let i;
    while ((i = buf.indexOf('\n')) >= 0) {
      const line = buf.slice(0, i);
      buf = buf.slice(i + 1);
      if (!line.startsWith('PROGRESS')) console.log('  plugin: ' + line);
      lines.push(line);
      onLine(line);
    }
  });
  const exited = new Promise((r) => proc.on('exit', (code) => r(code)));
  const wait = (prefix, ms = 30000) => new Promise((resolve, reject) => {
    const found = lines.find((l) => l.startsWith(prefix));
    if (found) { resolve(found); return; }
    const t = setTimeout(() => reject(new Error(`no "${prefix}" from the plugin within ${ms} ms`)), ms);
    onLine = (l) => { if (l.startsWith(prefix)) { clearTimeout(t); resolve(l); } };
  });
  return { proc, lines, wait, exited };
}

/** The phone side: joins [code] with [role], sends [bytes] when sending; resolves its events. */
async function phone(code, role, bytes) {
  const ctx = await browser.newContext();
  const p = await ctx.newPage();
  p.on('pageerror', (e) => console.log('phone page error:', e.message));
  await p.goto(`http://127.0.0.1:${web.address().port}/`);
  await p.evaluate(({ port, code, role, bytes }) => {
    window.DAW_QR_SERVER = { host: '127.0.0.1', port, path: '/', secure: false, config: { iceServers: [] } };
    const data = bytes ? Uint8Array.from(atob(bytes), (c) => c.charCodeAt(0)) : new Uint8Array(0);
    window.events = [];
    window.QrTransfer.start({
      event: (j) => window.events.push(JSON.parse(j)),
      read: (o, n) => data.subarray(o, o + n),
      begin: () => {}, write: () => {}, finish: () => {},
    }, { code, role, name: 'Test song', size: data.length, sounds: 3 });
  }, { port: signalPort, code, role, bytes: bytes ? bytes.toString('base64') : null });
  return {
    until: (t, ms = 60000) => p.waitForFunction((t) => window.events.find((e) => e.t === t || e.t === 'failed'), t, { timeout: ms })
      .then((h) => h.jsonValue()),
    close: () => ctx.close(),
  };
}

const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'mdl-link-'));
try {
  // ---------------------------------------------------------------- 1. phone -> plugin
  const payload = crypto.randomBytes(6 * 1024 * 1024 + 123);
  const out = path.join(tmp, 'in', 'incoming.zip');
  const r = receiver(out);
  const link = (await r.wait('LINK ')).slice(5);
  const m = /^mobiledaw:\/\/qr\/([a-z0-9]{12})\/fl$/.exec(link);
  check(!!m, `the plugin shows an FL code (${link})`);
  const ph = await phone(m[1], 'send', payload);
  const saved = await ph.until('saved');
  check(saved.t === 'saved' && saved.ok === true, `the phone hears the plugin's answer (${JSON.stringify(saved)})`);
  check(r.lines.some((l) => l === 'INCOMING Test song 6291579 3'), 'the plugin was told the name, size and sound count');
  check((await r.exited) === 0, 'the receiver finished cleanly');
  const got = fs.readFileSync(out);
  check(got.length === payload.length && got.equals(payload), `the ${payload.length} bytes arrived byte for byte`);
  await ph.close();

  // ---------------------------------------------------------------- 2. phone set to receive
  const r2 = receiver(path.join(tmp, 'two.zip'));
  const link2 = (await r2.wait('LINK ')).slice(5);
  const ph2 = await phone(link2.split('/')[3], 'receive', null);
  const f = await r2.wait('FAILED ');
  check(/This phone → FL Studio/.test(f), `a phone set to receive is told what to choose (${f})`);
  const pf = await ph2.until('failed');
  check(pf.t === 'failed', `the phone stops too (${pf.text})`);
  await r2.exited;
  await ph2.close();
} catch (e) {
  check(false, e.message);
} finally {
  await browser.close();
  web.close();
  signal.close();
  fs.rmSync(tmp, { recursive: true, force: true });
}
console.log(failed ? 'LINK TEST FAILED' : 'link test passed');
process.exit(failed ? 1 : 0);

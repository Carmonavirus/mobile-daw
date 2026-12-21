// Plugin test: the real plugin (its Standalone build, under Xvfb on Linux) receives an FL Studio
// package from the phone's own transfer code, exactly as FL Studio would host it:
//  1. it shows an FL code, the package arrives, is unpacked into Documents/Mobile DAW/FL Studio/<song>/
//     with Stems, MIDI and Sounds, and the phone is told it's in FL Studio;
//  2. a package with a "../" entry is refused: nothing is written outside its folder, and the
//     phone is told.
// Usage: HOME=<scratch> node fl-plugin/tests/plugin-test.mjs "<Standalone binary>"
//        (needs xvfb-run, python3, and: npm install --no-save playwright peer@1.0.2)
import http from 'node:http';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn, execFileSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright');
const { ExpressPeerServer } = require('peer');
const express = require('express');

const here = path.dirname(fileURLToPath(import.meta.url));
const assets = path.resolve(here, '../../app/src/main/assets/qr');
const app = path.resolve(process.argv[2]);

let failed = false;
const check = (ok, msg) => { if (ok) console.log('ok: ' + msg); else { console.error('FAIL: ' + msg); failed = true; process.exitCode = 1; } };

const page = `<!doctype html><meta charset="utf-8"><script src="peerjs.min.js"></script><script src="qr-transfer.js"></script>`;
const web = http.createServer((req, res) => {
  const name = req.url.split('?')[0].slice(1);
  if (name === '') { res.writeHead(200, { 'content-type': 'text/html' }); res.end(page); return; }
  fs.readFile(path.join(assets, path.basename(name)), (err, data) => {
    if (err) { res.writeHead(404); res.end(); return; }
    res.writeHead(200, { 'content-type': 'text/javascript' }); res.end(data);
  });
}).listen(0, '127.0.0.1');
await new Promise((r) => web.on('listening', r));
const signalApp = express();
const signal = http.createServer(signalApp);
signalApp.use('/', ExpressPeerServer(signal, { path: '/' }));
await new Promise((resolve) => signal.listen(0, '127.0.0.1', resolve));

const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'mdl-plugin-'));
const home = path.join(tmp, 'home');
fs.mkdirSync(home);

/** A zip made with Python's zipfile: [entries] maps names to contents. */
function zip(file, entries) {
  const script = 'import sys, json, zipfile\n' +
    'e = json.load(open(sys.argv[2]))\n' +
    'with zipfile.ZipFile(sys.argv[1], "w", zipfile.ZIP_DEFLATED, compresslevel=1) as z:\n' +
    '    for k, v in e.items(): z.writestr(k, bytes.fromhex(v))\n';
  const spec = path.join(tmp, 'spec.json');
  fs.writeFileSync(spec, JSON.stringify(Object.fromEntries(Object.entries(entries).map(([k, v]) => [k, Buffer.from(v).toString('hex')]))));
  execFileSync('python3', ['-I', '-c', script, file, spec]);
  return fs.readFileSync(file);
}

function wav(seconds, freq) {
  const rate = 48000, n = Math.floor(seconds * rate), buf = Buffer.alloc(44 + n * 2);
  buf.write('RIFF', 0); buf.writeUInt32LE(36 + n * 2, 4); buf.write('WAVE', 8); buf.write('fmt ', 12);
  buf.writeUInt32LE(16, 16); buf.writeUInt16LE(1, 20); buf.writeUInt16LE(1, 22); buf.writeUInt32LE(rate, 24);
  buf.writeUInt32LE(rate * 2, 28); buf.writeUInt16LE(2, 32); buf.writeUInt16LE(16, 34); buf.write('data', 36); buf.writeUInt32LE(n * 2, 40);
  for (let i = 0; i < n; i++) buf.writeInt16LE(Math.round(Math.sin(2 * Math.PI * freq * i / rate) * 9000), 44 + i * 2);
  return buf;
}
const midi = Buffer.from('4d546864000000060000000101e04d54726b0000000400ff2f00', 'hex');

/** Runs the plugin until [until] shows in its status lines. */
function plugin(statusFile) {
  const proc = spawn('xvfb-run', ['-a', app], {
    env: { ...process.env, HOME: home, MDL_PAIRING_SERVER: `127.0.0.1:${signal.address().port}`, MDL_STATUS_FILE: statusFile },
    stdio: 'ignore', detached: true,
  });
  const lines = () => (fs.existsSync(statusFile) ? fs.readFileSync(statusFile, 'utf8').trim().split('\n').filter(Boolean) : []);
  const wait = async (stage, ms = 60000) => {
    const end = Date.now() + ms;
    while (Date.now() < end) {
      const l = lines().map((x) => x.split('\t')).find((x) => x[0] === stage || (stage !== 'failed' && x[0] === 'failed'));
      if (l) return l;
      await new Promise((r) => setTimeout(r, 200));
    }
    throw new Error(`plugin never reached "${stage}": ${JSON.stringify(lines())}`);
  };
  const kill = () => { try { process.kill(-proc.pid, 'SIGTERM'); } catch (e) {} };
  return { wait, kill, lines };
}

const browser = await chromium.launch({ args: ['--disable-features=WebRtcHideLocalIpsWithMdns'] });
async function phone(link, bytes) {
  const ctx = await browser.newContext();
  const p = await ctx.newPage();
  await p.goto(`http://127.0.0.1:${web.address().port}/`);
  const code = /^mobiledaw:\/\/qr\/([a-z0-9]+)\/fl$/.exec(link)[1];
  await p.evaluate(({ port, code, bytes }) => {
    window.DAW_QR_SERVER = { host: '127.0.0.1', port, path: '/', secure: false, config: { iceServers: [] } };
    const data = Uint8Array.from(atob(bytes), (c) => c.charCodeAt(0));
    window.events = [];
    window.QrTransfer.start({ event: (j) => window.events.push(JSON.parse(j)), read: (o, n) => data.subarray(o, o + n), begin() {}, write() {}, finish() {} },
      { code, role: 'send', name: 'Night drive', size: data.length, sounds: 2 });
  }, { port: signal.address().port, code, bytes: bytes.toString('base64') });
  const h = await p.waitForFunction(() => window.events.find((e) => e.t === 'saved' || e.t === 'failed'), null, { timeout: 60000 });
  const v = await h.jsonValue();
  await ctx.close();
  return v;
}

const root = path.join(home, 'Documents', 'Mobile DAW', 'FL Studio');
try {
  // ---------------------------------------------------------------- 1. a real package
  const kick = wav(4, 60), bass = wav(4, 110), sample = wav(0.3, 80);
  const pkg = zip(path.join(tmp, 'pkg.zip'), {
    'mobile-daw-fl.json': JSON.stringify({ format: 1, name: 'Night drive', bpm: 140, key: 'A minor', bars: 2, stems: ['Stems/01 Kick.wav', 'Stems/02 Bass.wav'] }),
    'Stems/01 Kick.wav': kick, 'Stems/02 Bass.wav': bass,
    'MIDI/Night drive.mid': midi, 'MIDI/Channel rack/All channels.mid': midi, 'MIDI/Channels/01 Kick.mid': midi, 'MIDI/Channels/02 Bass.mid': midi,
    'MIDI/Patterns/01 Pattern 1.mid': midi, 'Sounds/kick.wav': sample,
  });
  const one = plugin(path.join(tmp, 'status1.txt'));
  const showing = await one.wait('showing');
  check(/^mobiledaw:\/\/qr\/[a-z0-9]{12}\/fl$/.test(showing[1]), `the plugin window shows an FL code (${showing[1]})`);
  const saved = await phone(showing[1], pkg);
  check(saved.t === 'saved' && saved.ok, `the phone is told: ${saved.text}`);
  check(/2 stems/.test(saved.text || ''), 'the answer counts the stems');
  await one.wait('done');
  const folder = path.join(root, 'Night drive');
  const same = (rel, want) => { const f = path.join(folder, rel); return fs.existsSync(f) && fs.readFileSync(f).equals(want); };
  check(same('Stems/01 Kick.wav', kick) && same('Stems/02 Bass.wav', bass), 'both stems are in Documents/Mobile DAW/FL Studio/Night drive/Stems, byte for byte');
  check(same('MIDI/Channels/02 Bass.mid', midi) && same('MIDI/Night drive.mid', midi), 'the MIDI files are there');
  check(same('MIDI/Channel rack/All channels.mid', midi), 'the one-drag Channel rack MIDI is there');
  check(same('Sounds/kick.wav', sample), 'the sample is in Sounds');
  check(!fs.existsSync(path.join(os.tmpdir(), 'Mobile DAW Link', 'incoming.zip')), 'the downloaded .zip was cleaned up');
  one.kill();

  // ---------------------------------------------------------------- 2. a "../" entry
  const evil = zip(path.join(tmp, 'evil.zip'), {
    'mobile-daw-fl.json': JSON.stringify({ format: 1, name: 'Evil', bpm: 120 }),
    'Stems/01 Kick.wav': kick,
    '../../escaped.txt': Buffer.from('nope'),
  });
  const two = plugin(path.join(tmp, 'status2.txt'));
  const s2 = await two.wait('showing');
  const answer = await phone(s2[1], evil);
  check(answer.t === 'saved' && !answer.ok, `a package that tries to write outside its folder is refused (${answer.text})`);
  check(!fs.existsSync(path.join(root, '..', 'escaped.txt')) && !fs.existsSync(path.join(root, 'escaped.txt')), 'nothing was written outside the song folder');
  check(!fs.existsSync(path.join(root, 'Evil')), 'the half-unpacked folder was removed');
  await two.wait('failed');
  two.kill();
} catch (e) {
  check(false, e.message);
} finally {
  await browser.close();
  web.close();
  signal.close();
  fs.rmSync(tmp, { recursive: true, force: true });
}
console.log(failed ? 'PLUGIN TEST FAILED' : 'plugin test passed');
process.exit(failed ? 1 : 0);

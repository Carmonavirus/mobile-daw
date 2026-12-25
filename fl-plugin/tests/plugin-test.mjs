// Plugin test: the real plugin (its Standalone build, under Xvfb on Linux) receives an FL Studio
// package from the phone's own transfer code, exactly as FL Studio would host it:
//  1. it shows an FL code, the package arrives, is unpacked into Documents/Mobile DAW/FL Studio/<song>/
//     with Stems, MIDI and Sounds, and the phone is told it's in FL Studio;
//  2. a package with a "../" entry is refused: nothing is written outside its folder, and the
//     phone is told;
//  3. FL Studio -> phone: a saved .flp and a WAV picked for sending become a Mobile DAW project
//     .zip (tempo, channels, notes, playlist, sounds), shown as a "send" code; a receiving phone
//     gets it and its answer shows in the plugin.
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

/** A small saved FL project, event by event (see src/fl/FlpReader.h). */
function flp({ tempo, channels, patterns, playlist }) {
  const ev = [];
  const u8 = (id, v) => ev.push(Buffer.from([id, v]));
  const u16 = (id, v) => { const b = Buffer.alloc(3); b[0] = id; b.writeUInt16LE(v, 1); ev.push(b); };
  const u32 = (id, v) => { const b = Buffer.alloc(5); b[0] = id; b.writeUInt32LE(v, 1); ev.push(b); };
  const data = (id, d) => {
    const len = [];
    let n = d.length;
    do { let x = n & 0x7f; n >>= 7; if (n) x |= 0x80; len.push(x); } while (n);
    ev.push(Buffer.from([id, ...len]), d);
  };
  const text = (id, s) => data(id, Buffer.from(s + '\0', 'utf16le'));
  data(199, Buffer.from('21.2.3.4004\0', 'ascii'));
  u32(156, Math.round(tempo * 1000));
  channels.forEach((c, i) => {
    u16(64, i); u8(21, c.sample ? 0 : 2); text(201, c.plugin || ''); text(203, c.name);
    if (c.sample) text(196, c.sample);
  });
  patterns.forEach((p, i) => {
    u16(65, i + 1); text(193, p.name);
    const notes = Buffer.alloc(24 * p.notes.length);
    p.notes.forEach((n, k) => {
      const o = k * 24;
      notes.writeUInt32LE(n.pos, o); notes.writeUInt16LE(0x4000, o + 4); notes.writeUInt16LE(n.ch, o + 6);
      notes.writeUInt32LE(n.len, o + 8); notes.writeUInt16LE(n.key, o + 12); notes[o + 16] = 120; notes[o + 18] = 64;
      notes[o + 20] = 64; notes[o + 21] = n.vel ?? 100; notes[o + 22] = 128; notes[o + 23] = 128;
    });
    data(224, notes);
  });
  u16(99, 0);
  const items = Buffer.alloc(60 * playlist.length);
  playlist.forEach((it, k) => {
    const o = k * 60;
    items.writeUInt32LE(it.pos, o); items.writeUInt16LE(20480, o + 4);
    items.writeUInt16LE(it.pattern ? 20480 + it.pattern : it.channel, o + 6);
    items.writeUInt32LE(it.len, o + 8); items.writeUInt16LE(499 - it.track, o + 12);
    items.writeFloatLE(-1, o + 24); items.writeFloatLE(-1, o + 28);
  });
  data(233, items);
  const body = Buffer.concat(ev);
  const head = Buffer.alloc(22);
  head.write('FLhd', 0); head.writeUInt32LE(6, 4); head.writeUInt16LE(0, 8); head.writeUInt16LE(channels.length, 10);
  head.writeUInt16LE(96, 12); head.write('FLdt', 14); head.writeUInt32LE(body.length, 18);
  return Buffer.concat([head, body]);
}

/** Runs the plugin until [until] shows in its status lines. */
function plugin(statusFile, extraEnv = {}) {
  const proc = spawn('xvfb-run', ['-a', app], {
    env: { ...process.env, HOME: home, MDL_PAIRING_SERVER: `127.0.0.1:${signal.address().port}`, MDL_STATUS_FILE: statusFile, ...extraEnv },
    stdio: 'ignore', detached: true,
  });
  const lines = () => (fs.existsSync(statusFile) ? fs.readFileSync(statusFile, 'utf8').trim().split('\n').filter(Boolean) : []);
  const wait = async (stage, ms = 60000) => {
    const end = Date.now() + ms;
    while (Date.now() < end) {
      const l = lines().map((x) => x.split('\t')).find((x) => x[0] === stage || (!stage.endsWith('failed') && x[0].endsWith('failed')));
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

/** A phone that scans a "send" code and receives; resolves the .zip it got and the plugin's events. */
async function phoneReceive(link) {
  const ctx = await browser.newContext();
  const p = await ctx.newPage();
  await p.goto(`http://127.0.0.1:${web.address().port}/`);
  const code = /^mobiledaw:\/\/qr\/([a-z0-9]+)\/send$/.exec(link)[1];
  await p.evaluate(({ port, code }) => {
    window.DAW_QR_SERVER = { host: '127.0.0.1', port, path: '/', secure: false, config: { iceServers: [] } };
    window.events = [];
    window.got = [];
    window.QrTransfer.start({
      event: (j) => window.events.push(JSON.parse(j)),
      read() {}, begin: (m) => { window.meta = m; }, write: (b) => window.got.push(b.slice()),
      finish: () => {
        const all = new Uint8Array(window.got.reduce((n, b) => n + b.length, 0));
        let o = 0;
        for (const b of window.got) { all.set(b, o); o += b.length; }
        window.zip = btoa(Array.from(all, (c) => String.fromCharCode(c)).join(''));
        window.QrTransfer.reply(true, 'Test: "FL beat" is open on the phone.');
      },
    }, { code, role: 'receive' });
  }, { port: signal.address().port, code });
  await p.waitForFunction(() => window.zip || window.events.find((e) => e.t === 'failed'), null, { timeout: 60000 });
  const v = await p.evaluate(() => ({ zip: window.zip, meta: window.meta, events: window.events }));
  await new Promise((r) => setTimeout(r, 500));
  await ctx.close();
  return v;
}

/** The entries of a .zip (Python's zipfile): name -> Buffer. */
function unzip(buf) {
  const file = path.join(tmp, 'got.zip');
  fs.writeFileSync(file, buf);
  const out = execFileSync('python3', ['-I', '-c',
    'import sys, json, zipfile\nz = zipfile.ZipFile(sys.argv[1])\nprint(json.dumps({n: z.read(n).hex() for n in z.namelist()}))', file]);
  return Object.fromEntries(Object.entries(JSON.parse(out)).map(([k, v]) => [k, Buffer.from(v, 'hex')]));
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

  // ---------------------------------------------------------------- 3. FL Studio -> phone
  const kickFile = path.join(tmp, 'Kick 1.wav');
  fs.writeFileSync(kickFile, wav(0.25, 70));
  const voxFile = path.join(tmp, 'Vox take.wav');
  fs.writeFileSync(voxFile, wav(1.5, 220));
  const flpFile = path.join(tmp, 'FL beat.flp');
  fs.writeFileSync(flpFile, flp({
    tempo: 150,
    channels: [
      { name: 'Kick', sample: kickFile },
      { name: 'Serum Lead', plugin: 'Fruity Wrapper' },
      { name: 'Lost snare', sample: 'C:\\Nowhere\\Snare 9.wav' },
    ],
    patterns: [
      { name: 'Beat', notes: [0, 96, 192, 288].map((pos) => ({ pos, ch: 0, len: 24, key: 60 })).concat([{ pos: 0, ch: 1, len: 192, key: 72, vel: 90 }]) },
      // 20 bars: more than the phone's 16, so it comes in two parts.
      { name: 'Long', notes: [{ pos: 0, ch: 1, len: 96, key: 64 }, { pos: 18 * 384, ch: 1, len: 96, key: 67 }] },
    ],
    playlist: [
      { pos: 0, pattern: 1, len: 384, track: 0 }, { pos: 384, pattern: 1, len: 384, track: 0 },
      { pos: 0, pattern: 2, len: 20 * 384, track: 2 },
    ],
  }));
  const three = plugin(path.join(tmp, 'status3.txt'), { MDL_SEND_FILES: `${flpFile}|${voxFile}` });
  const s3 = await three.wait('send-showing');
  check(/^mobiledaw:\/\/qr\/[a-z0-9]{12}\/send$/.test(s3[1]), `the plugin shows a send code (${s3[1]})`);
  const got3 = await phoneReceive(s3[1]);
  check(!!got3.zip, `the phone got the project (${JSON.stringify(got3.events.filter((e) => e.t !== 'progress'))})`);
  check(got3.meta && got3.meta.name === 'FL beat', `the phone was told its name (${got3.meta && got3.meta.name})`);
  const done3 = await three.wait('send-done');
  check(done3[0] === 'send-done' && /open on the phone/.test(done3[3]), `the plugin shows the phone's answer (${done3.slice(2).join(' / ')})`);
  three.kill();
  if (got3.zip) {
    const files = unzip(Buffer.from(got3.zip, 'base64'));
    check('mobile-daw-project.txt' in files && 'project.json' in files, 'it is a Mobile DAW project .zip');
    const pj = JSON.parse(files['project.json'].toString('utf8'));
    check(pj.name === 'FL beat' && pj.bpm === 150, `name and tempo (${pj.name}, ${pj.bpm})`);
    const ch = Object.fromEntries(pj.channels.map((c) => [c.name, c]));
    check(ch.Kick && ch.Kick.instrument === 'SAMPLE' && ch.Kick.sample === 'imports/FL beat/Kick 1.wav', `the Sampler channel keeps its sample (${JSON.stringify(ch.Kick)})`);
    check(ch['Serum Lead'] && ch['Serum Lead'].instrument === 'LEAD' && !ch['Serum Lead'].sample, 'the plugin channel gets a phone synth');
    check(ch['Lost snare'] && ch['Lost snare'].instrument === 'SNARE', 'a sample FL lost becomes a phone snare');
    check('files/imports/FL beat/Kick 1.wav' in files && 'files/imports/FL beat/Vox take.wav' in files, `the sounds are in the zip (${Object.keys(files).join(', ')})`);
    const beat = pj.patterns.find((p) => p.name === 'Beat');
    check(beat && beat.bars === 1 && beat.notes[String(ch.Kick.id)].length === 4 && beat.notes[String(ch['Serum Lead'].id)][0].velocity === 90, 'the Beat pattern has its notes per channel');
    const long = pj.patterns.filter((p) => p.name.startsWith('Long'));
    check(long.length === 2 && long[0].bars === 16 && long[1].bars === 4 && long[1].notes[String(ch['Serum Lead'].id)][0].start === 2 * 384, `a 20-bar pattern comes in two parts (${long.map((p) => p.name + ':' + p.bars).join(', ')})`);
    const beatClips = pj.clips.filter((c) => c.patternId === beat.id);
    check(beatClips.length === 2 && beatClips[1].bar === 1 && beatClips[1].lane === 0, 'pattern clips sit where they were on the playlist');
    const longClips = pj.clips.filter((c) => long.some((p) => p.id === c.patternId));
    check(longClips.length === 2 && longClips[1].bar === 16 && longClips.every((c) => c.lane === 2), 'the long pattern plays on as two clips');
    const vox = pj.audioClips.find((a) => a.name === 'Vox take');
    check(vox && vox.lane === 3 && vox.startTick === 0 && Math.abs(vox.seconds - 1.5) < 0.01, `the dropped WAV is an audio clip on its own row (${JSON.stringify(vox)})`);
  }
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

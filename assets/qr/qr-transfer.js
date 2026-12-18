// Transfer by QR: moves one project .zip (the same file as Projects → Export project, so every
// sound, mixer, master and effect setting comes along) straight from one copy of Mobile DAW to
// another over a direct WebRTC link. Used by the web app (web/app/.../resources/qr.js) and by
// the phone app, which runs this page in a hidden WebView (QrLink.kt).
//
// How the two devices find each other: the device that shows the QR registers a random code with
// the free PeerJS server (signalling only, the project never passes through it); the device that
// scans the QR asks that server to introduce it to that code. From then on the data goes device
// to device, encrypted by WebRTC. When a direct path is blocked (some mobile networks), PeerJS's
// free relay servers carry it instead, still encrypted end to end.
//
// QrTransfer.start(io, opts)
//   opts: { host: true } shows the code; { code: '...' } joins it. role: 'send' | 'receive'.
//         size/name/sounds: what the sender is sending.
//   io.event(json)          progress for the app: code, connected, incoming, progress, received,
//                           sent, saved, failed (see below)
//   io.read(offset, length) sender: the next part of the file (Uint8Array, or a Promise of one)
//   io.begin(meta)          receiver: a file is coming
//   io.write(bytes)         receiver: the next part (Uint8Array)
//   io.finish()             receiver: all of it arrived; the app imports it, then calls
//                           QrTransfer.reply(ok, text) to tell the sender how it went.
(function () {
  'use strict';
  const PREFIX = 'mobile-daw-qr-';
  const CHUNK = 64 * 1024;
  const HIGH_WATER = 1024 * 1024;
  const VERSION = 1;
  const CONNECT_TIMEOUT = 30000;

  let run = null;

  function newCode() {
    const abc = 'abcdefghijkmnpqrstuvwxyz23456789';
    const bytes = new Uint8Array(12);
    crypto.getRandomValues(bytes);
    let s = '';
    for (const b of bytes) s += abc[b % abc.length];
    return s;
  }

  function peerOptions() {
    // Tests point this at a local PeerServer; everyone else uses the free PeerJS cloud server.
    const o = Object.assign({ debug: 0 }, window.DAW_QR_SERVER || {});
    return o;
  }

  function errorText(e) {
    const type = e && e.type;
    if (type === 'peer-unavailable') return 'The other device isn\'t waiting any more. Show a fresh QR code there and scan it again.';
    if (type === 'network' || type === 'server-error' || type === 'socket-error' || type === 'socket-closed') return 'Couldn\'t reach the pairing server. Check that this device is online and try again.';
    if (type === 'browser-incompatible') return 'This browser can\'t make direct connections (WebRTC). Try Chrome, Edge, Firefox or Safari.';
    return (e && e.message) || String(e);
  }

  function stop() {
    const r = run;
    run = null;
    if (!r) return;
    r.closed = true;
    clearTimeout(r.timer);
    try { if (r.conn) r.conn.close(); } catch (e) {}
    try { if (r.peer) r.peer.destroy(); } catch (e) {}
  }

  function start(io, opts) {
    stop();
    const r = run = { io, opts, peer: null, conn: null, closed: false, got: 0, size: 0, lastProgress: 0, timer: 0, finished: false };
    const emit = (obj) => { if (!r.closed || obj.t === 'failed' || obj.t === 'saved') io.event(JSON.stringify(obj)); };
    r.emit = emit;
    const fail = (text) => {
      if (r.closed) return;
      emit({ t: 'failed', text });
      stop();
    };
    r.fail = fail;
    if (typeof Peer === 'undefined') { fail('The connection library didn\'t load. Check that this device is online.'); return; }

    const open = (code) => {
      const peer = r.peer = opts.host ? new Peer(PREFIX + code, peerOptions()) : new Peer(peerOptions());
      peer.on('open', () => {
        if (r.closed) return;
        if (opts.host) {
          emit({ t: 'code', code });
        } else {
          emit({ t: 'connecting' });
          attach(r, peer.connect(PREFIX + opts.code, { reliable: true, serialization: 'raw' }));
          r.timer = setTimeout(() => {
            if (!r.ready) fail('The devices couldn\'t connect. Put both on the same Wi-Fi (or turn mobile data on for both) and try again.');
          }, CONNECT_TIMEOUT);
        }
      });
      peer.on('connection', (c) => {
        if (r.conn) { try { c.close(); } catch (e) {} return; }
        emit({ t: 'connecting' });
        attach(r, c);
        r.timer = setTimeout(() => {
          if (!r.ready) fail('The devices couldn\'t connect. Put both on the same Wi-Fi (or turn mobile data on for both) and try again.');
        }, CONNECT_TIMEOUT);
      });
      peer.on('disconnected', () => {
        // Lost the pairing server: fine once the devices are talking, otherwise reconnect.
        if (!r.closed && !r.conn) { try { peer.reconnect(); } catch (e) {} }
      });
      peer.on('error', (e) => {
        if (r.closed) return;
        if (opts.host && e.type === 'unavailable-id' && !r.conn) { // someone has this code: pick another
          try { peer.destroy(); } catch (x) {}
          open(newCode());
          return;
        }
        if (r.conn && (e.type === 'network' || e.type === 'disconnected' || e.type === 'socket-closed')) return;
        fail(errorText(e));
      });
    };
    open(opts.host ? newCode() : null);
  }

  function attach(r, conn) {
    r.conn = conn;
    conn.on('open', () => {
      if (r.closed) return;
      send(r, { t: 'hello', v: VERSION, role: r.opts.role });
    });
    conn.on('data', (d) => { if (!r.closed) onData(r, d); });
    conn.on('close', () => {
      if (r.closed || r.done) return;
      r.fail(r.ready ? 'The connection dropped before the project was all there. Keep both screens on and try again.' : 'The other device closed the connection.');
    });
    conn.on('error', (e) => r.fail(errorText(e)));
  }

  function send(r, obj) { r.conn.send(JSON.stringify(obj)); }

  function onData(r, d) {
    if (typeof d !== 'string') { onChunk(r, d); return; }
    let m;
    try { m = JSON.parse(d); } catch (e) { return; }
    const io = r.io;
    switch (m.t) {
      case 'hello':
        if ((m.v | 0) > VERSION) { r.fail('The other device has a newer Mobile DAW. Update this one first.'); return; }
        if (m.role === r.opts.role) {
          r.fail(m.role === 'send'
            ? 'Both devices are set to send. On one of them, start again and choose the other way round.'
            : 'Both devices are set to receive. On the device with the project, start again and choose to send from it.');
          send(r, { t: 'bye' });
          return;
        }
        r.ready = true;
        clearTimeout(r.timer);
        r.emit({ t: 'connected', role: r.opts.role });
        if (r.opts.role === 'send') pump(r);
        break;
      case 'meta':
        r.size = m.size;
        r.got = 0;
        io.begin(m);
        r.emit({ t: 'incoming', name: m.name, size: m.size, sounds: m.sounds });
        break;
      case 'end':
        if (r.got !== r.size) { r.fail('Part of the project went missing on the way. Try again.'); return; }
        r.finished = true;
        r.emit({ t: 'received', size: r.size });
        io.finish();
        break;
      case 'saved':
        r.done = true;
        r.emit({ t: 'saved', ok: !!m.ok, text: m.text || '' });
        setTimeout(() => { if (run === r) stop(); }, 300);
        break;
      case 'bye':
        if (!r.done) r.fail('The other device stopped the transfer.');
        break;
    }
  }

  function onChunk(r, d) {
    const bytes = d instanceof ArrayBuffer ? new Uint8Array(d) : new Uint8Array(d.buffer || d, d.byteOffset || 0, d.byteLength);
    r.got += bytes.length;
    r.io.write(bytes);
    progress(r, r.got, r.size);
  }

  function progress(r, done, total) {
    const now = Date.now();
    if (now - r.lastProgress < 150 && done < total) return;
    r.lastProgress = now;
    r.emit({ t: 'progress', done, total });
  }

  function waitDrain(dc) {
    return new Promise((resolve) => {
      if (!dc || dc.bufferedAmount <= HIGH_WATER / 4) { resolve(); return; }
      let settled = false;
      const done = () => { if (!settled) { settled = true; dc.removeEventListener('bufferedamountlow', done); resolve(); } };
      dc.bufferedAmountLowThreshold = HIGH_WATER / 4;
      dc.addEventListener('bufferedamountlow', done);
      setTimeout(done, 200); // some browsers miss the event: check again shortly
    });
  }

  async function pump(r) {
    const o = r.opts;
    const total = o.size | 0;
    send(r, { t: 'meta', name: o.name || 'Project', size: total, sounds: o.sounds | 0 });
    let offset = 0;
    try {
      while (offset < total) {
        if (r.closed) return;
        const dc = r.conn.dataChannel;
        while (dc && dc.bufferedAmount > HIGH_WATER) {
          await waitDrain(dc);
          if (r.closed) return;
        }
        const n = Math.min(CHUNK, total - offset);
        let part = r.io.read(offset, n);
        if (part && typeof part.then === 'function') part = await part;
        if (!part || part.length !== n) throw new Error('Couldn\'t read the project file.');
        // A copy of exactly these bytes (the view may sit inside a bigger buffer).
        r.conn.send(part.slice().buffer);
        offset += n;
        progress(r, offset, total);
      }
      send(r, { t: 'end' });
      r.emit({ t: 'sent', size: total });
    } catch (e) {
      r.fail((e && e.message) || 'Sending failed.');
    }
  }

  /** Receiver: tells the sender whether the import worked, then hangs up. */
  function reply(ok, text) {
    const r = run;
    if (!r || !r.conn) return;
    r.done = true;
    try { send(r, { t: 'saved', ok: !!ok, text: text || '' }); } catch (e) {}
    setTimeout(() => { if (run === r) stop(); }, 1500);
  }

  window.QrTransfer = { start, stop, reply, PREFIX };
})();

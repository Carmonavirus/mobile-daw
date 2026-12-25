// Web side of Transfer by QR (twin/QrLink.kt). Loads the shared connection script
// (assets/qr/qr-transfer.js, the same one the phone runs) the first time it's needed.
(function () {
  'use strict';
  let loading = null;
  function load() {
    if (loading) return loading;
    const v = (window.DAW_PAGE_BUILD && window.DAW_PAGE_BUILD.indexOf('__') !== 0) ? '?v=' + window.DAW_PAGE_BUILD : '';
    const one = (src) => new Promise((resolve, reject) => {
      const s = document.createElement('script');
      s.src = src + v;
      s.onload = resolve;
      s.onerror = () => reject(new Error('Couldn\'t load ' + src));
      document.head.appendChild(s);
    });
    loading = one('assets/qr/peerjs.min.js').then(() => one('assets/qr/qr-transfer.js'));
    loading.catch(() => { loading = null; });
    return loading;
  }

  window.dawQrStart = function (optsJson, bytes, onEvent, onFile) {
    const opts = JSON.parse(optsJson);
    const data = bytes ? new Uint8Array(bytes.buffer, bytes.byteOffset, bytes.byteLength) : null;
    let parts = [];
    let got = 0;
    const io = {
      event: (json) => onEvent(json),
      read: (offset, n) => data.subarray(offset, offset + n),
      begin: () => { parts = []; got = 0; },
      write: (b) => { parts.push(b.slice()); got += b.length; },
      finish: () => {
        const all = new Int8Array(got);
        let at = 0;
        for (const p of parts) { all.set(new Int8Array(p.buffer, p.byteOffset, p.byteLength), at); at += p.length; }
        parts = [];
        onFile(all);
      },
    };
    load().then(() => QrTransfer.start(io, opts)).catch(() => {
      onEvent(JSON.stringify({ t: 'failed', text: 'Couldn\'t load the transfer tools. Check that this device is online and try again.' }));
    });
  };
  window.dawQrReply = (ok, text) => { if (window.QrTransfer) QrTransfer.reply(ok, text); };
  window.dawQrStop = () => { if (window.QrTransfer) QrTransfer.stop(); };
})();

// Tests only (web/app/tests/qr-transfer.mjs).
function registerQrProbe(probe, open, receive, send, scanned, close) { window.dawQr = { probe, open, receive, send, scanned, close }; }

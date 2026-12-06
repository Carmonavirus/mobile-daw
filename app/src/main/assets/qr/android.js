// Phone side of Transfer by QR: connects qr-transfer.js to the app (QrLink.kt, "DawQr").
// Bytes cross the bridge as base64 text, 64 KB at a time.
(function () {
  'use strict';
  function toB64(u8) {
    let s = '';
    for (let i = 0; i < u8.length; i += 0x8000) s += String.fromCharCode.apply(null, u8.subarray(i, i + 0x8000));
    return btoa(s);
  }
  function fromB64(b) {
    const s = atob(b);
    const u = new Uint8Array(s.length);
    for (let i = 0; i < s.length; i++) u[i] = s.charCodeAt(i);
    return u;
  }
  const io = {
    event: (json) => DawQr.event(json),
    read: (offset, n) => fromB64(DawQr.read(offset, n)),
    begin: (meta) => DawQr.begin(JSON.stringify(meta)),
    write: (bytes) => DawQr.write(toB64(bytes)),
    finish: () => DawQr.finish(),
  };
  window.dawQrStart = (json) => QrTransfer.start(io, JSON.parse(json));
  window.dawQrReply = (ok, text) => QrTransfer.reply(ok, text);
  window.dawQrStop = () => QrTransfer.stop();
  DawQr.loaded();
})();

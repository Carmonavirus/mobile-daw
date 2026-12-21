# Mobile DAW Link (FL Studio plugin)

The FL Studio companion of the Mobile DAW phone app. Add it to FL Studio, open it, and it shows a
QR code. On the phone open **Projects → Transfer by QR → This phone → FL Studio** and scan it: the
song open on the phone arrives in the plugin, ready to drag into FL Studio.

## What arrives

The phone renders the song with the same offline bounce as Export (`app/.../export/FlPackage.kt`)
and sends one package. The plugin unpacks it into `Documents/Mobile DAW/FL Studio/<song>/`:

| Folder | What | In FL Studio |
| --- | --- | --- |
| `Stems/` | one 24-bit WAV per channel / mixer track, whole song, effects included, all from bar 1 | drag **All stems** onto the Playlist at bar 1 |
| `MIDI/Channel rack/` | every channel, each on its own MIDI channel (16 per file) | drag **All channels** onto the Channel rack: one FL channel per part |
| `MIDI/` | the whole song's notes | File → Import → MIDI file |
| `MIDI/Channels/` | one channel each | drop onto a Channel rack channel |
| `MIDI/Patterns/` | one pattern each, from bar 1 | drop onto a channel |
| `Sounds/` | the samples the channels play | drop onto the Channel rack |

On the phone, **Drums** chooses "Sounds and MIDI" (a stem per drum channel) or "MIDI notes only"
(no drum stems: notes plus the drum samples). Audio clips on the playlist always come as stems.
The manifest's `drums` field says which (`audio` / `midi`).

The window lists them all; every row drags straight into FL Studio (double-click shows the file).
It also shows the song's tempo: set FL Studio's tempo to it first. A plugin can't change FL
Studio's tempo or build its Playlist itself (VST3 has no way to), so the drag is the one step left.
The folder of the last song is saved with the FL project, so reopening the song shows the files
again.

## How the link works

Exactly the phone's own Transfer by QR (`app/src/main/assets/qr/qr-transfer.js`), in C++
(`src/link/QrReceiver.cpp`, libdatachannel): the plugin registers a random code with the free
PeerJS pairing server, the QR holds `mobiledaw://qr/<code>/fl`, the phone connects and the package
goes over an encrypted WebRTC data channel, phone to computer (PeerJS's free relay if a direct path
is blocked). Both need internet. The connection to the pairing server is TLS-verified against the
bundled Mozilla CA list (`resources/cacert.pem`).

## Install

The installers are on the [fl-plugin-build release](https://github.com/Carmonavirus/mobile-daw/releases/tag/fl-plugin-build),
rebuilt by `.github/workflows/fl-plugin.yml`.

- **Windows**: `Mobile-DAW-Link-Setup-Windows.exe` puts the VST3 in `C:\Program Files\Common Files\VST3`.
- **Mac**: `Mobile-DAW-Link-Mac.pkg` installs the VST3 and AU in `/Library/Audio/Plug-Ins` and the
  Standalone app in Applications. It isn't notarized: the first time, right-click it → Open.

Then in FL Studio: **Options → Manage plugins → Find installed plugins**, and add **Mobile DAW Link**
to the Channel rack (it makes no sound).

## Build and test

```sh
cmake -S fl-plugin -B fl-plugin/build -DCMAKE_BUILD_TYPE=Release
cmake --build fl-plugin/build --config Release --target MobileDawLink_VST3 MobileDawLink_Standalone mdl-receive

cd fl-plugin/tests && npm install --no-save playwright peer@1.0.2 && cd ../..
node fl-plugin/tests/link-test.mjs fl-plugin/build/mdl-receive
node fl-plugin/tests/plugin-test.mjs "fl-plugin/build/MobileDawLink_artefacts/Release/Standalone/Mobile DAW Link"
```

- `link-test.mjs`: the C++ receiver against `qr-transfer.js` in Chromium through a local PeerServer.
- `plugin-test.mjs`: the real plugin (Standalone, under Xvfb) receives a package, unpacks it, and
  refuses one with a `../` entry.
- `MDL_PAIRING_SERVER=host:port` points the plugin at a local PeerServer (plain ws);
  `MDL_STATUS_FILE` makes it log its states (tests only).

Bump `VERSION` when the plugin changes. The package layout is shared with
`app/.../export/FlPackage.kt` and `src/plugin/ReceivedProject.cpp`: change both together.

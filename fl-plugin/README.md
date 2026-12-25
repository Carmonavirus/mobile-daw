# FL Studio plugins

Two plugins, one installer: **Mobile DAW Link** (songs from the phone, and FL projects to the phone) and
[**Mobile DAW Photo Notes**](#mobile-daw-photo-notes) (a picture of a piano roll becomes notes).

# Mobile DAW Link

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

## FL Studio → phone

The window's second tab, **FL Studio → phone**. Save the song in FL Studio and drop the `.flp` on
the window (or **Choose files…**), plus any WAV / AIFF / FLAC / MP3 / MIDI to send with it. **Send
to phone** packs it and shows a code with `mobiledaw://qr/<code>/send`; on the phone open
**Projects → Transfer by QR → FL Studio → this phone** (any "receive" works) and scan it. The
phone imports it like any shared project and opens it.

A VST3 plugin can't see inside the project FL has open, so it reads the saved `.flp`
(`src/fl/FlpReader.cpp`, plain C++; the event ids come from the community's notes on the format,
PyFLP's documentation) and `src/plugin/PhonePackage.cpp` turns it into the phone's own project
`.zip` (`mobile-daw-project.txt`, `project.json`, `files/imports/<song>/…`; see
`app/.../model/ProjectShare.kt`):

| From FL | On the phone |
| --- | --- |
| tempo | tempo (whole BPM) |
| Sampler / audio clip channels with their samples | Sample channels (samples decoded and sent as 24-bit WAV; `%FLStudioFactoryData%` and friends are looked up, then a dropped file or one near the `.flp` with the same name) |
| plugin channels (Serum, FLEX, Fruit Kick…) | a phone instrument picked from the name (kick, snare, hat, clap, bass, pad, pluck, else lead), with all their notes |
| patterns | patterns with every note per channel; longer than 16 bars → parts of 16 |
| playlist pattern clips / audio clips | clips on the same rows (squeezed if FL used rows past 64); audio clips play straight to the master |
| dropped audio | an audio clip at bar 1 on its own row |
| dropped MIDI | a channel per track (drums on MIDI channel 10 split into kick / snare / clap / hat) and a pattern at bar 1 |

Can't come across: plugin sounds and presets, effects, the mixer, automation, and anything not
saved in the `.flp` yet; time-stretched audio clips are stretched by the plugin
(TIME, PITCH and MUL of the channel, and each clip's own stretch), so they arrive at the length they have in FL. The window
says what changed on the way. FL 2025+ files carry no tempo event: the plugin uses FL's own tempo
(the playhead), else the tempo the trimmed audio clips agree on (ticks vs. ms). Without a `.flp` the tempo is
FL's (from the playhead), else the MIDI's. The phone has room for 32 channels and 64 rows.

## How the link works

Exactly the phone's own Transfer by QR (`app/src/main/assets/qr/qr-transfer.js`), in C++
(`src/link/QrReceiver.cpp`, libdatachannel): the plugin registers a random code with the free
PeerJS pairing server, the QR holds `mobiledaw://qr/<code>/fl`, the phone connects and the package
goes over an encrypted WebRTC data channel, phone to computer (PeerJS's free relay if a direct path
is blocked). Both need internet. The connection to the pairing server is TLS-verified against the
bundled Mozilla CA list (`resources/cacert.pem`).

# Mobile DAW Photo Notes

The phone app's piano roll **Photo** tool, inside FL Studio.

1. **Choose picture**, **Paste picture** (Ctrl+V after a screenshot) or drop an image on the window.
2. The notes appear on top of the picture. Edit them as in FL: click adds, drag moves, the right end
   resizes, right-click deletes, Ctrl-drag selects. **Play** plays them. Bar 1 is found from
   the picture's bar numbers; if it's wrong, **Move picture** (or Alt-drag) slides the picture and its
   notes to another start. Dragging a bar number stretches the bars, as do Bars ÷2 / ×2. Pitch is read from the drawn piano keys; the octave is a
   guess, so there are Octave buttons.
3. **Copy for FL**, then in the piano roll you want them in: **Tools → Scripting → Paste photo
   notes** (Ctrl+Alt+Y runs the last script again). Or drag the **Drag into FL** tile, a .mid.

VST3 has no way to write into FL's piano roll, so Copy for FL saves the notes next to a piano roll
script it installs in `Documents/Image-Line/FL Studio/Settings/Piano roll scripts`, and the script
adds them (`src/photo-plugin/FlScript.cpp`).

`src/photo/PhotoReader.cpp` is a port of the app's `model/PhotoNotes.kt`: change both together. It
doesn't read text (note names, bar numbers), which the phone does.

# Both

## Install

The installers are on the [fl-plugin-build release](https://github.com/Carmonavirus/mobile-daw/releases/tag/fl-plugin-build),
rebuilt by `.github/workflows/fl-plugin.yml`.

- **Windows**: `Mobile-DAW-Link-Setup-Windows.exe` puts both VST3s in `C:\Program Files\Common Files\VST3`.
- **Mac**: `Mobile-DAW-Link-Mac.pkg` installs both as VST3 and AU in `/Library/Audio/Plug-Ins` and the
  Standalone apps in Applications. It isn't notarized: the first time, right-click it → Open.

Then in FL Studio: **Options → Manage plugins → Find installed plugins**, and add the
plugin to the Channel rack (Link makes no sound).

## Build and test

```sh
cmake -S fl-plugin -B fl-plugin/build -DCMAKE_BUILD_TYPE=Release
cmake --build fl-plugin/build --config Release --target MobileDawLink_VST3 MobileDawLink_Standalone mdl-receive flp-reader-test

cd fl-plugin/tests && npm install --no-save playwright peer@1.0.2 && cd ../..
node fl-plugin/tests/link-test.mjs fl-plugin/build/mdl-receive
node fl-plugin/tests/plugin-test.mjs "fl-plugin/build/MobileDawLink_artefacts/Release/Standalone/Mobile DAW Link"
```

- `link-test.mjs`: the C++ receiver against `qr-transfer.js` in Chromium through a local PeerServer.
- `link-test.mjs` also sends: the C++ side shows a `send` code and a receiving phone gets the bytes.
- `plugin-test.mjs`: the real plugin (Standalone, under Xvfb) receives a package, unpacks it, and
  refuses one with a `../` entry; then sends a made-up `.flp` + WAV to a receiving phone and checks
  the project inside (`MDL_SEND_FILES="a.flp|b.wav"` starts that).
- `flp-reader-test [file.flp]`: the `.flp` reader on projects built byte by byte (FL 21 and FL 9
  layouts); with a file it also prints what it reads. `mdl-phone-package <dir> <files…>` builds the
  phone package without FL. `app/src/test/.../FlToPhoneProjectTest.kt` checks that its
  `project.json` opens with the app's own model.
- `photo-reader-test`, `photo-plugin-test <scratch>` then `paste-script-test.py <scratch>`: Photo
  Notes on redrawn screenshots with known notes, its window driven with mouse events, and the FL
  script run against a stand-in for FL's `flpianoroll`. `--clipboard` (Windows, Mac) also pastes a
  real picture. `-DMDL_TESTS=OFF` leaves them out.
- `MDL_PAIRING_SERVER=host:port` points the plugin at a local PeerServer (plain ws);
  `MDL_STATUS_FILE` makes it log its states (tests only).

Bump `VERSION` when the plugin changes. The package layout is shared with
`app/.../export/FlPackage.kt` and `src/plugin/ReceivedProject.cpp`: change both together.

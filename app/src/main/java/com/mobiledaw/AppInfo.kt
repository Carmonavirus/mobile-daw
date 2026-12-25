package com.mobiledaw

import android.content.Context
import android.content.Intent
import android.net.Uri

/** Version info and the in-app changelog shown in Settings → Versions. */
object AppInfo {
    /** Always points at the newest build CI published. */
    const val LATEST_APK_URL = "https://github.com/Carmonavirus/mobile-daw/releases/download/latest-build/mobile-daw.apk"

    /** [utc] is when the update was made, e.g. "2026-11-12T11:20:00Z"; shown in the phone's time zone. */
    class Release(val version: String, val utc: String, val changes: List<String>) {
        val localTime: String
            get() = runCatching { formatLocal(java.time.Instant.parse(utc).toEpochMilli()) }.getOrDefault(utc)
    }

    /** When this APK was built (stamped by Gradle), in the phone's time zone. */
    val buildTime: String get() = formatLocal(BuildConfig.BUILD_TIME)

    private fun formatLocal(epochMillis: Long): String =
        java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy · HH:mm")
            .withZone(java.time.ZoneId.systemDefault())
            .format(java.time.Instant.ofEpochMilli(epochMillis))

    /** Newest first. Add an entry here with every update. */
    val releases = listOf(
        Release(
            "0.12.64", "2026-12-25T15:05:00Z",
            listOf(
                "Imported audio (files, shared sounds, reels) and patterns rendered to audio no longer get a mixer track of their own, and never end up on the Vocals track. They play straight to the Master. To send one through a track, open the clip and pick it under Mixer track. Clips already in your projects keep the track they have. Mic recordings still go through the recordings track (Vocals).",
            ),
        ),
        Release(
            "0.12.63", "2026-12-25T15:00:00Z",
            listOf(
                "Text size setting: Settings → Appearance → Text size. Pick Small (85%), Default (100%), Large (115%) or Larger (130%) and all text in the app follows it, windows and menus included. Your phone's own font size is still ignored, so the app looks the same on every phone until you choose otherwise.",
            ),
        ),
        Release(
            "0.12.62", "2026-12-25T14:20:00Z",
            listOf(
                "New Compressor plugin. Add it from + Add effect on any mixer track, the master or a channel. Threshold, Ratio (up to 20:1), Knee, Attack, Release, Makeup or Auto makeup, Mix for parallel compression, a sidechain low cut so the bass doesn't pump the whole mix, and Peak or RMS detection. A live curve shows the sound going in and a GR meter shows how much it is turned down. Presets: All-round, Vocal, Drum punch, Drum smash, 808 / bass, Mix glue and Peak catcher.",
            ),
        ),
        Release(
            "0.12.61", "2026-12-25T13:30:00Z",
            listOf(
                "Same size on every phone, windows too. 0.12.58 evened out the main screens, but windows (Projects, clip and pattern windows, menus) still followed the phone's own Display size and Font size, so on some phones their buttons stayed too big. The whole app, every window included, is now drawn at the same size on every phone.",
            ),
        ),
        Release(
            "0.12.60", "2026-12-25T13:40:00Z",
            listOf(
                "Mute works while the song plays. Muting a playlist row (or a clip) now silences it straight away, even long audio clips and stems that were already sounding; before, they kept playing until you pressed pause and play. Unmuting brings a long audio clip back in from the point the song is at. Other rows play on without a gap.",
            ),
        ),
        Release(
            "0.12.59", "2026-12-25T13:30:00Z",
            listOf(
                "Import pack. Settings → Sounds → Drum kits → Import pack takes any sample pack .zip (or folder), even ones made for Serum, Kontakt or other plugins, and sorts it out: one-shots and loops become a drum kit; samples named after notes (\"Rhodes C3\", \"Piano_F#2_v2\") become a playable instrument spread across the keyboard, with velocity layers; .sfz instruments and .sf2 SoundFonts are added; Serum and Vital wavetables (.wav) go to the wavetable synth. Anything that needs the original plugin (Serum/Vital presets, Kontakt .nki and its locked .ncw samples, Analog Lab presets) is skipped, and a summary lists what was added and what was skipped. Sharing a .zip to the app that isn't a project does the same.",
                "Wavetable synth: imported wavetables. Tap an oscillator's table name → Imported wavetables to play one; the position knob moves through its frames.",
            ),
        ),
        Release(
            "0.12.58", "2026-12-25T12:50:00Z",
            listOf(
                "Same size on every phone. The app now ignores the phone's own Display size and Font size settings and lays itself out the same way on every phone, so buttons take the same share of the screen everywhere and nothing gets pushed off. Tablets and computers keep their own size. In Projects, Export project, Import project and Transfer by QR share one row, and the OPEN label sits on its own line above your projects.",
            ),
        ),
        Release(
            "0.12.57", "2026-12-24T23:10:00Z",
            listOf(
                "Fits every phone. On smaller phones, or phones set to a bigger Display size or Font size, buttons were pushed off the screen; an audio clip's Delete button could vanish. The app now scales itself to fit the screen so it looks like it does on a normal-size phone, and rows of buttons in windows (Mute, Clone, Delete and others) move onto a second line instead of disappearing.",
            ),
        ),
        Release(
            "0.12.56", "2026-12-23T20:30:00Z",
            listOf(
                "FL Studio → this phone. Save your song in FL Studio, open Mobile DAW Link 1.2 in FL, choose FL Studio → phone and drop the .flp on it (plus any WAV or MIDI you want with it). Then on the phone open Projects → Transfer by QR → FL Studio → this phone and scan its code. The song opens here with FL's tempo, its channels, every pattern's notes, the samples of Sampler and audio clip channels, and patterns and audio clips where they were on the playlist. Plugin sounds (Serum, Sytrus, FLEX...) can't run on a phone, so those channels come with their notes and a phone sound; drop a WAV of a synth to bring its real sound. Effects, mixer and automation stay in FL.",
            ),
        ),
        Release(
            "0.12.55", "2026-12-23T18:00:00Z",
            listOf(
                "Send a project to a friend by QR. Projects → Transfer by QR now starts with Send to a friend: pick the project and a QR code appears. Your friend opens Projects → Transfer by QR → Get from a friend in their Mobile DAW and scans it (their camera app works too), and the whole project arrives as it was: every sound it uses, the mixer, effects and settings. It opens as a new project on their phone, so nothing of theirs is overwritten. Both phones need internet. Share on a project also has QR to a friend.",
            ),
        ),
        Release(
            "0.12.54", "2026-12-23T13:45:00Z",
            listOf(
                "Piano roll Photo starts on the right bar. It now finds the bar numbers above the notes and lines bar 1 up with them, and FL's toolbar icons in the picture are no longer read as notes.",
            ),
        ),
        Release(
            "0.12.53", "2026-12-22T17:50:00Z",
            listOf(
                "Chopping a reversed audio clip keeps it reversed. Chop this sample on a clip with Reverse on now chops the backwards sound you hear, so the waveform, the chops and every pad play reversed. The Chop panel's Play button (and tapping a group card) now plays only the chopped sample: no other channels and no playlist, even when the transport was on Song. Any other Play, or Stop, goes back to normal.",
            ),
        ),
        Release(
            "0.12.52", "2026-12-22T17:40:00Z",
            listOf(
                "Piano roll Photo gets the pitch and timing right on more pictures. Each row's note is now read from the black and white piano keys beside the roll, and FL's tiny note names are enlarged before reading them, so notes land on the right keys. A sample browser open beside the piano roll no longer throws the rows off, and bars come out right even when all the notes start on half bars.",
            ),
        ),
        Release(
            "0.12.51", "2026-12-22T17:30:00Z",
            listOf(
                "Channel names follow their sound now. Swap a channel to Bell Piano and it's called Bell Piano, not the old sound's name. If you want a name of your own, untick \"Keep the sound's original name\" in the sound picker or in ⋯ → Rename and type it; that name then stays when you swap sounds. Ticking it again puts the sound's name back.",
            ),
        ),
        Release(
            "0.12.50", "2026-12-22T16:00:00Z",
            listOf(
                "Piano roll Photo reads FL screenshots properly now. Pale notes (like FL's lavender and white note colours) are found, the bars come out right (16 steps to a bar, so a 4-bar riff is 4 bars, not 16), two touching notes on the same key are split at the name FL writes on each one, and the keyboard, toolbar and playhead arrow no longer count as notes. On the phone, names like A♭6 are read even when the ♭ is missed now and then.",
            ),
        ),
        Release(
            "0.12.49", "2026-12-22T13:30:00Z",
            listOf(
                "New in the piano roll: Photo. Take a picture of a piano roll, like FL Studio paused on a YouTube video (or pick a screenshot), and its notes land in this sound's piano roll. The picture is straightened for you, and what was read is drawn on top so you can check it: tap a note to leave it out, nudge the pitch or octave, drag bar markers 1 and 2 onto the picture's bar lines if the timing is off, and pick the snap. On the phone it also reads FL's note names (C5…) and bar numbers for the exact pitch and timing. One Undo takes it all back.",
            ),
        ),
        Release(
            "0.12.48", "2026-12-22T13:00:00Z",
            listOf(
                "Piano chords sound clean now. SoundFont instruments (Grand Piano, strings, pads...) played so loud that a single note was already near the top, so a chord overloaded the output and got squashed, which sounded crushed. Pitched SoundFont notes now play about 8 dB lower, leaving room for big chords like a DAW does. Drum hits keep their level. Turn the channel up if a lone melody feels quiet.",
            ),
        ),
        Release(
            "0.12.47", "2026-12-22T12:30:00Z",
            listOf(
                "New mixer effects from Airwindows (free, MIT licence): Tape, a tape machine with Input drive, Soften, Head bump, Flutter, Output and Mix, plus presets from Subtle to Lo-fi wobble; and Console, analog desk colour with five desk voicings, Drive and Output. Add them from + Add effect on any mixer track, the master or a channel.",
                "New: Plaits synth screen. Macro sounds (Plaits by Emilie Gillet) now have Edit synth in their channel settings: pick any of its 20 models (analog, FM, chords, strings, bells, drums and more) and shape it with Harmonics, Timbre, Morph, Decay, Colour, Level and its second output. Your edits are saved with the channel; Back to preset undoes them.",
            ),
        ),
        Release(
            "0.12.46", "2026-12-21T19:30:00Z",
            listOf(
                "FL Studio: one drag for the whole Channel rack. The plugin now has \"All channels\" at the top of the MIDI: drop it on FL's Channel rack and every channel arrives as its own FL channel, named after it, with its notes (drums too, each on its own channel). Songs with more than 16 channels get one file per 16. Update the plugin from Transfer by QR → Get the FL Studio plugin for the new row and for the dots in its tempo line showing properly on Windows.",
            ),
        ),
        Release(
            "0.12.45", "2026-12-21T19:00:00Z",
            listOf(
                "New: Settings → Update now updates the app by itself. It checks for a newer build, downloads it inside the app with a progress bar and opens Android's installer, so you no longer need the browser. Your projects are kept.",
                "The first time, Android asks you to allow installs from Mobile DAW: turn on \"Allow from this source\", come back and tap Install. After that it's one tap.",
                "Settings also tells you when a newer build is ready as soon as you open it.",
            ),
        ),
        Release(
            "0.12.44", "2026-12-21T18:30:00Z",
            listOf(
                "Fixed: sending to FL Studio could stop with \"Rendering ... failed: open failed: ENOENT\" on a stem. Each send now renders in a folder of its own that nothing else can clear halfway.",
                "New: This phone → FL Studio asks how to send your drums: \"Sounds and MIDI\" (a stem for each drum channel plus its notes) or \"MIDI notes only\" (just the notes and the drum samples, to use your own drums in FL). Audio clips on the playlist always come as audio. Your choice is remembered.",
            ),
        ),
        Release(
            "0.12.43", "2026-12-21T12:40:00Z",
            listOf(
                "Changed: the bar numbers at the top of the playlist now stay put when you scroll down through the rows, so you can tap or drag them to move the playhead from anywhere without scrolling back up.",
            ),
        ),
        Release(
            "0.12.42", "2026-12-21T12:30:00Z",
            listOf(
                "New: send the song you're working on straight into FL Studio. Install the free Mobile DAW Link plugin on your computer (Projects → Transfer by QR → Get the FL Studio plugin), add it to FL Studio's Channel rack and it shows a QR code. On the phone open Projects → Transfer by QR → This phone → FL Studio and scan it. Every channel arrives as a stem (all from bar 1, effects included), plus MIDI for the whole song, each channel and each pattern, and the samples your channels use. Drag \"All stems\" from the plugin onto FL's Playlist and the song is there, lined up.",
            ),
        ),
        Release(
            "0.12.41", "2026-12-21T11:10:00Z",
            listOf(
                "Fixed: audio on the playlist stayed silent, only some clips played, or they played the wrong part and drifted off the beat (since 0.12.38). It happened with files recorded at a different rate than your phone plays at (most WAVs and MP3s are 44.1 kHz, phones play at 48 kHz). Every clip plays the right part, in time, again.",
            ),
        ),
        Release(
            "0.12.40", "2026-12-21T11:00:00Z",
            listOf(
                "See notes: the Play bar with the time and Copy notes really sits above the phone's navigation bar now. The window measures the visible part of the screen itself, because some phones never told it where the bar was. Settings, the sound browser and effect windows use the same fix.",
            ),
        ),
        Release(
            "0.12.39", "2026-12-21T10:30:00Z",
            listOf(
                "Fixed: the app closed straight away on opening when the last project you had open has audio clips on the playlist (since 0.12.38). It opens normally again, with your project as you left it.",
            ),
        ),
        Release(
            "0.12.38", "2026-12-21T01:15:00Z",
            listOf(
                "Fixed: in a song with lots of audio clips, the newest ones (like chops cut from a sample and placed on the playlist) stayed silent while the rest played. Every sound only had room for 32 rack channels and audio clips together, and clips past that were skipped without a word. Clips now share that room: pieces and copies of the same sound play from one place, and small separate files (pieces made unique) are packed together, so a song can have hundreds of clips and every one plays.",
            ),
        ),
        Release(
            "0.12.37", "2026-12-21T01:00:00Z",
            listOf(
                "Tool buttons (Pencil, Cut, Mute, Loop) in the playlist and piano roll are icons only now, without the names under them, so the windows above get a bit more height. Once a loop is set, its bars show beside the Loop icon.",
            ),
        ),
        Release(
            "0.12.36", "2026-12-21T00:50:00Z",
            listOf(
                "See notes: the Play bar with the time and Copy notes no longer hides under the phone's navigation bar. Settings, the sound browser and effect windows also stop above it now.",
            ),
        ),
        Release(
            "0.12.35", "2026-12-21T00:30:00Z",
            listOf(
                "Playlist bar numbers: tapping or sliding your finger along them now just moves the playhead there. It no longer sets a loop by accident.",
                "To loop with your finger, tap Loop first (it says \"Drag bars\"), then drag along the bar numbers. Tap Loop again to cancel or to stop looping. Hold Loop to type the start and end bar.",
            ),
        ),
        Release(
            "0.12.34", "2026-12-21T00:20:00Z",
            listOf(
                "Audio clip window scrolls again, so Mute, Clone, Delete, Make unique and Chop are back at the bottom (the Mixer track row had pushed them off screen).",
                "Mixer track row is just the name and the track picker now, without the explanation text.",
            ),
        ),
        Release(
            "0.12.33", "2026-12-21T00:10:00Z",
            listOf(
                "Playlist Loop button: a single tap works like before again (pick the loop by dragging along the bar numbers, tap to stop looping). Hold the Loop button to type the start and end bar.",
            ),
        ),
        Release(
            "0.12.32", "2026-12-21T00:10:00Z",
            listOf(
                "Channel rack: new \"Clone channel\" in a channel's ⋯ menu. It makes a copy right below it with the same sound and every setting (volume, pan, pitch, envelope, effects, mixer track) plus its steps in the pattern you're on, named \"Kick 2\" and so on. Change the copy's sound or steps without touching the original. Undo takes it away again.",
            ),
        ),
        Release(
            "0.12.31", "2026-12-20T18:50:00Z",
            listOf(
                "The note readout next to Play now names notes played on imported samples too, like an 808 or a vocal sample played as a melody in the piano roll. Drum hits placed on steps (one pitch) still aren't named.",
                "While playing with no named notes under the playhead (only drums or audio clips), it shows a dim dash, so you can see where the notes will appear.",
            ),
        ),
        Release(
            "0.12.30", "2026-12-20T18:25:00Z",
            listOf(
                "Playlist: every other group of 4 bars has a slightly different background again (bars 1-4, 9-12... plain, 5-8, 13-16... shaded), so it's easier to line up patterns. On dark themes the two shades had become almost the same colour.",
            ),
        ),
        Release(
            "0.12.29", "2026-12-20T18:10:00Z",
            listOf(
                "The little soundwave next to Play now shows the notes playing in the song instead, named like the piano roll's keys: C4, G3, or a whole chord like C4  E4  G4, lowest first. It follows the pattern in PAT mode and every clip under the playhead in SONG mode.",
                "Drums and chopped samples aren't listed, since their keys pick a sound rather than a pitch. Muted notes, muted channels and muted playlist rows are skipped. Between notes the last ones stay, dimmed.",
            ),
        ),
        Release(
            "0.12.28", "2026-12-20T17:50:00Z",
            listOf(
                "Make unique for audio clips, like FL Studio: tap a clip you cut from a bigger sample and choose Make unique. It gets its own sound with only the part it plays, so it can't be stretched back out into the rest. The original sample stays whole for every other clip.",
                "When several pieces were cut from one sample, All pieces makes each of them its own sound in one go. They're named guitar 2, guitar 3... left to right. Undo takes it back.",
            ),
        ),
        Release(
            "0.12.27", "2026-12-20T17:30:00Z",
            listOf(
                "Piano roll tools: Pencil, Cut and Mute now sit at the start of the row under the piano roll, like the playlist's. Pencil works as before.",
                "Cut: hold a note and a line shows where it will be cut (on the grid); lift your finger to split it in two. With selected notes on a computer, every selected note under the line is cut.",
                "Mute: tap a note to silence it. It stays in place as a faded outline and doesn't play or export; tap it again to bring it back. With the Cut or Mute tool, a swipe on the grid still scrolls.",
                "On a computer the same keys as the playlist work in the piano roll: P for Pencil, C for Cut, M for Mute. Undo takes back a cut or mute.",
            ),
        ),
        Release(
            "0.12.26", "2026-12-20T17:20:00Z",
            listOf(
                "Settings → Audio sync has a Test tune: tap Play and random notes loop on a little piano roll. Each note lights up when the screen thinks you hear it. If the light comes before the sound, slide Fine-tune right; if after, slide left, until they land together. Saved for each pair of earbuds. New notes picks a fresh tune.",
            ),
        ),
        Release(
            "0.12.25", "2026-12-20T17:10:00Z",
            listOf(
                "Send audio and samples into a mixer track. Tap an audio clip on the playlist and use the new Mixer track picker: Master, any mixer track, or + New track named after the clip. That track's effects, volume and pan then apply to the clip.",
                "In the Mixer, a track's ⋯ menu has Add sounds or audio…: tick channel rack sounds and playlist audio to send them through that track (every copy of a loop moves together). Untick to send it back to the master.",
                "Deleting a mixer track now sends imported audio on it straight to the master instead of the recordings track.",
            ),
        ),
        Release(
            "0.12.24", "2026-12-20T12:05:00Z",
            listOf(
                "Changing a drum's sound: the sound list now stays open after you tap Use, so you can try one sound after another. The sound the drum has now is marked In use. Tap Done to close.",
            ),
        ),
        Release(
            "0.12.23", "2026-12-20T12:00:00Z",
            listOf(
                "Samples no longer click when they end. 808s and other one-shots that are cut off mid-wave used to stop dead on their last sample, which made a click. Now the last few milliseconds fade out smoothly (like FL Studio's declicking), at any pitch and when reversed. You hear the same sound otherwise.",
            ),
        ),
        Release(
            "0.12.22", "2026-12-20T11:50:00Z",
            listOf(
                "Channel rack: a sound that has notes in another pattern now shows that pattern's name (with its colour dot) next to its own name, e.g. \"slow\", or \"slow +1\" when it's in more. Above the channels, \"Hide\" tucks away every sound that's only used in other patterns, so the rack lists just what the pattern you're editing uses (plus sounds that aren't used anywhere yet). \"Show\" brings them back. The choice is remembered.",
            ),
        ),
        Release(
            "0.12.21", "2026-12-20T11:45:00Z",
            listOf(
                "See notes: a Play button at the bottom plays the sound while a line runs across the notes, and the notes it passes light up, so you can see which notes play at that moment (the line follows your Bluetooth delay). Tap anywhere to play from there; Pause carries on from where it stopped.",
                "See notes: Copy notes puts the notes on the piano roll's clipboard at the song's tempo, snapped to 1/16 steps (tiny blips left out). Open the piano roll, pick any sound, a drum or 808 too, and tap Paste.",
            ),
        ),
        Release(
            "0.12.19", "2026-12-20T11:30:00Z",
            listOf(
                "Playlist loop: tap the Loop button and type the start bar and end bar to loop (both bars are included). Dragging along the bar numbers still works, and Stop looping is in the same panel.",
            ),
        ),
        Release(
            "0.12.18", "2026-12-18T10:55:00Z",
            listOf(
                "Rename patterns: tap the selected pattern chip (above the channel rack or piano roll) and pick Rename pattern. You can also tap a pattern clip on the playlist and tap its name or Rename. The new name shows on the chip and on every playlist clip of that pattern.",
            ),
        ),
        Release(
            "0.12.16", "2026-12-18T10:20:00Z",
            listOf(
                "Piano roll: \"Loop bars\" is now \"Copy to next bars\". It takes the bars your notes are in (say kicks in bars 1–4) and copies them into the empty bars after them, up to the end of the pattern (bars 5–8 of an 8-bar pattern; with notes in bars 1–2 they repeat into 3–4, 5–6 and 7–8). The pattern only gets longer when your notes already reach its last bar. A message says which bars went where, and Undo takes it back.",
            ),
        ),
        Release(
            "0.12.15", "2026-12-18T10:15:00Z",
            listOf(
                "Playlist loop region: drag along the bar numbers to select bars, and the song loops there. Play starts at the region's start and jumps back to it at the end (audio clips pick up mid-way, in time). The Loop chip next to the tools shows the bars; tap it to stop looping. A tap on the bar numbers still moves the playhead.",
            ),
        ),
        Release(
            "0.12.14", "2026-12-18T10:10:00Z",
            listOf(
                "Channel rack: hold your finger on the steps and a magnifier pops up above it, showing the nearby steps big with the one you're on outlined (and which bar, beat and step it is). Slide to move it; when lots of bars are shown it moves at half speed so you can land on the exact step. Let go to add or remove that step, or slide well up or down off the row to cancel. A quick tap still adds/removes straight away.",
            ),
        ),
        Release(
            "0.12.13", "2026-12-18T09:50:00Z",
            listOf(
                "Channel rack: the channel menu's \"Loop pattern to 8 bars\" is now \"Repeat bar 1 to all bars\". It copies that channel's steps in bar 1 (say a clap on beat 2) into every other bar of the pattern, in the same spots. The pattern stays the same length, other channels aren't touched, and Undo brings back what was there.",
            ),
        ),
        Release(
            "0.12.12", "2026-12-07T16:45:00Z",
            listOf(
                "Transfer by QR now asks which way first. On the phone: \"This phone → computer\" (pick a project, then scan the computer's code) or \"Computer → this phone\" (scan the computer's code and its project lands on your phone). On the computer the same two choices: \"This computer → phone\" (pick a project and show its code) or \"Phone → this computer\" (show a code to receive). Choose the same way round on both.",
            ),
        ),
        Release(
            "0.12.11", "2026-12-06T14:20:00Z",
            listOf(
                "Piano roll: tap the bar numbers along the top to pick where the song starts playing, like on the playlist. A blue marker shows the spot, Play starts there and Pause/Stop come back to it. Drag along the bar numbers to move it, tap bar 1 to go back to the beginning.",
            ),
        ),
        Release(
            "0.12.10", "2026-12-06T14:05:00Z",
            listOf(
                "Piano roll works like FL Studio's last note: click, move or resize a note and the next note you draw gets the same length and velocity. The length shows as \"Note\" next to Grid; picking a grid goes back to one grid step.",
            ),
        ),
        Release(
            "0.12.9", "2026-12-06T14:00:00Z",
            listOf(
                "Render as audio clip: tap a pattern clip on the playlist, then Render as audio clip. It becomes an audio clip of exactly how it sounds (channel effects and mixer tracks included), in the same place, on its own new mixer track. Notes that ring past the end are kept when the row has room. Undo brings the pattern clip back.",
            ),
        ),
        Release(
            "0.12.8", "2026-12-06T13:50:00Z",
            listOf(
                "Mixer: every strip shows its name again (Kick, Snare, 808...). On narrow strips, like the Channels grid on a tablet or PC and on phones, the name now sits on the left of the level meter, so you can see which channels are playing without opening them. Tap the name to open or fold the strip, as before.",
            ),
        ),
        Release(
            "0.12.7", "2026-12-06T13:45:00Z",
            listOf(
                "New Reverb plugin, built like a studio reverb: Pre-delay, Size, Decay (0.2 to 20 s, a real RT60), Diffusion, Damping (highs fade faster), Bass decay (lows ring longer or shorter), Early reflections, Movement (stops metallic ringing), Low cut and High cut on the reverb only, Width up to 150% and Mix. Presets: Room, Vocal plate, Hall, Drum room, Big ambient, Mix glue.",
                "New Delay plugin, a tape-style echo: Time synced to the song tempo (1/32 to 1 bar, straight, dotted or triplet) or free in ms, Offset for the right side, Feedback (never runs away), Low cut and High cut on every repeat so the trail darkens like tape, Drive, Wow, Ducking (echoes dip while you sing and bloom in the gaps), Stereo / Ping-pong / Mono, Width and Mix. Presets: 1/8 dotted, Slapback, Ping-pong, Vocal throw, Dub echo, Wide double.",
                "Both go on the master, any mixer track or any channel: tap + Add effect on a mixer strip. Changing the time or size while playing never clicks.",
                "Exports keep the whole reverb and delay tail at the end of the song.",
            ),
        ),
        Release(
            "0.12.6", "2026-12-06T13:20:00Z",
            listOf(
                "Song mode now ends at the last clip you can hear. Clips on muted rows (or muted clips) after that point no longer make the song keep playing silence, and exports stop there too. The playlist still shows them.",
            ),
        ),
        Release(
            "0.12.5", "2026-12-06T12:40:00Z",
            listOf(
                "Tap tempo: tap the BPM at the top, then tap the TAP button along to the beat. From the second tap the project's tempo follows your tapping (averaged over the last few taps, rounded to a whole BPM, 40 to 240). Stop for 2 seconds and the next tap starts a fresh count.",
                "On a PC or laptop, press T on the beat anywhere in the app to tap the tempo.",
            ),
        ),
        Release(
            "0.12.4", "2026-12-06T12:30:00Z",
            listOf(
                "Playlist: mute a whole row. Each row number has a small light under it: tap the light to mute the row (it goes dark and the row dims), tap again to bring it back. You can also tap the row number and choose Mute row. Muted rows stay silent when you play the song and in every export (WAV, MP3, stems), and they are saved with the project. Undo works on it too.",
            ),
        ),
        Release(
            "0.12.3", "2026-12-06T02:00:00Z",
            listOf(
                "Transfer by QR: move a project between your phone and your laptop (or any two devices) in one scan. On the laptop open Projects → Transfer by QR → Receive a project and a QR code appears; on the phone open Projects → Transfer by QR, tap the project and scan the code. The whole project arrives exactly as it is: every sound it uses (imported audio, recordings, kit samples, SoundFonts, SFZ instruments), the mixer, master, effects and all settings. It opens there as a new project, so nothing is overwritten.",
                "Transfer by QR works the other way too: on the laptop tap a project to show its code, then on the phone choose Receive a project and scan. Phone to phone works with \"Show a code instead\". The project goes straight from device to device over an encrypted link (WebRTC); a free pairing server only introduces the two devices. Both need internet.",
                "Share on a project now also has Send by QR.",
            ),
        ),
        Release(
            "0.12.2", "2026-12-06T01:35:00Z",
            listOf(
                "Fixed Play sometimes doing nothing after opening the app (no sound, playhead not moving). The app now repairs the sound output when Play is pressed, retries when Bluetooth or headphones connect, and reopens it if it stops responding.",
                "If the sound still can't start, a message says so (close other music apps or check Settings → Audio devices) instead of failing silently.",
            ),
        ),
        Release(
            "0.12.1", "2026-12-06T01:30:00Z",
            listOf(
                "Playlist: audio clips' waveforms now line up with the beat. Long files (like stems exported from FL Studio) used to be drawn from a rough outline, so hits later in the song looked like they started a little before the beat even though they played on time. The sound itself didn't change.",
                "Playlist: the snap setting now shows its grid. Beat draws a line on every beat and Step a line on every step (beats a bit darker), so you can see where clips will land. When zoomed out too far for steps, it shows beats.",
            ),
        ),
        Release(
            "0.12.0", "2026-12-06T01:10:00Z",
            listOf(
                "Playlist: an Undo button right of Play, like the piano roll's. Tap it to undo the last playlist edit (placing, moving, resizing, cutting, muting or deleting clips, clip settings like volume and pitch, Copy/Clone/Split, adding or removing rows). Hold it to redo. On a computer, Ctrl+Z / Ctrl+Y work on the playlist too.",
            ),
        ),
        Release(
            "0.11.9", "2026-12-06T01:00:00Z",
            listOf(
                "Playlist Cut tool: hold your finger on a clip and a line shows where the cut will land. Slide to move it (it follows the snap grid); the clip is cut when you lift your finger. Slide off the clip or add a second finger to cancel.",
            ),
        ),
        Release(
            "0.11.8", "2026-12-02T09:00:00Z",
            listOf(
                "Chop: a sample you've already chopped opens its existing chop channel again (from Load a sample, the playlist's Chop this sample, or the Chop button on that channel), with the settings and selection you used last time, instead of making a new channel each time.",
                "Chop: + New channel from this sample makes a second chop channel from the same sample when you do want one; the first stays as it is. The Chop panel also lists your chop channels so you can jump back into one.",
            ),
        ),
        Release(
            "0.11.7", "2026-12-01T13:40:00Z",
            listOf(
                "Chop: new Each chop plays ×1 / ×2 / ×4 / ×8. With ×2 every picked chop plays twice in a row (37 37, 34 34, 33 33…), with ×4 four times. Generate follows it.",
                "Chop: Same chops for is now called Repeat the bar for: how many bars play the same bar of chops before the next group gets new ones.",
                "Chop: Edit chops in the piano roll keeps the chops and closes the panel, so you can build the pattern yourself like on a slicer: chop 1 is on C4, chop 2 above it and so on. Draw, move, stretch and delete chop notes like any notes.",
                "Piano roll: tap a key name on the left to hear it. On a chopped sample, that plays the chop on that row.",
                "Opening Chop again on a chopped sound keeps the notes you edited by hand; nothing is rewritten until you press Generate or change a setting.",
            ),
        ),
        Release(
            "0.11.6", "2026-12-01T12:45:00Z",
            listOf(
                "Chop: pick which part of the sample gets chopped. The bright part of the waveform is the selection; drag it along the song, drag its edges to make it longer or shorter, or tap somewhere else to jump there. It snaps to whole bars of the sample, and the chops are cut only from that part.",
                "The selection can be up to 48 chops long (12 bars of 1-beat chops, 6 bars of ½-beat chops, and so on). Before, a long song was only ever chopped from its start.",
            ),
        ),
        Release(
            "0.11.5", "2026-12-01T11:40:00Z",
            listOf(
                "Fixed: adding a full song (anything longer than about 40 seconds) to the playlist crashed the app, and kept crashing it every time the project opened. Long files now import and show their waveform normally.",
            ),
        ),
        Release(
            "0.11.4", "2026-12-01T11:20:00Z",
            listOf(
                "Chop: each group card now says how many times its chops repeat (Repeats ×2 for a 2-bar group). The numbers on the card are one bar of chops, and every bar of the group plays them again.",
                "Chop: Wild really jumps around now. The same chop playing twice in a row is rarer (a little more common towards Tidy), and never three times in a row.",
            ),
        ),
        Release(
            "0.11.3", "2026-12-01T11:05:00Z",
            listOf(
                "Settings: the version at the top now always matches the newest entry in the Version log. The automatic build number is shown separately underneath (e.g. build 270).",
            ),
        ),
        Release(
            "0.11.2", "2026-12-01T09:30:00Z",
            listOf(
                "Chop: hold a group card and drag it left or right to move it. Its chops and octave go to the new spot and the other groups shift over; the card where it will land is outlined while you drag.",
            ),
        ),
        Release(
            "0.11.1", "2026-12-01T09:15:00Z",
            listOf(
                "Settings: the version log is now folded up so Settings is shorter. Tap Version log to see what changed in each update, and tap it again to hide it.",
            ),
        ),
        Release(
            "0.11.0", "2026-12-01T08:30:00Z",
            listOf(
                "Sample chop in the piano roll: tap Chop, then Load a sample (or chop the sampler channel you're on). The sample is cut on the beat into chops, like a slicer, and lands on its own channel with chop 1 on C4, chop 2 above it and so on.",
                "Chop by ½ beat, 1 beat, ½ bar, 1 bar or 2 bars. Sample tempo sets where the cuts fall (it's guessed from the loop's length); the lines on the wave show the chops.",
                "Pick the pattern Length (4, 8 or 16 bars) and Same chops for (1, 2, 4 or 8 bars): those bars repeat the same chops, and the next group gets different ones. Generate picks random chops; the slider goes from Tidy (chops mostly in order) to Wild.",
                "Each group has its own card: tap to hear it from there, lock it, reroll just that group (↻), or move it up or down an octave (▴ ▾). Keep writes the chops in, Cancel takes them out again.",
                "Chop straight from the playlist: tap an audio clip and pick Chop this sample. The part of the sound the clip uses opens in the Chop tool on a new channel.",
            ),
        ),
        Release(
            "0.10.1", "2026-11-17T12:10:00Z",
            listOf(
                "Export on a PC: Cancel now stops the export straight away, and when an export finishes the screen shows Done so you can close it. Before, the page froze while exporting and could stay stuck on the progress screen.",
                "On a PC, a master volume knob sits at the top, next to the metronome: drag it, scroll the mouse wheel over it, or double-click to put it back. It's the same level as the Master strip in the mixer.",
                "Zoom the channel rack on a PC: Ctrl+mouse wheel (or a trackpad pinch), Ctrl+= and Ctrl+-, or the − and + buttons beside the bar count. Shift+wheel moves to the next or previous bars.",
            ),
        ),
        Release(
            "0.10.0", "2026-11-17T12:00:00Z",
            listOf(
                "Export project: Projects now has Export project next to Import project, and the Export screen has a Project (.zip) option. It packs the project with every sound it uses; open it anywhere with Projects → Import project.",
                "Import project accepts the file however it arrives (chat apps and cloud drives often send a .zip without a zip type), and big projects with long loops and recordings no longer run out of memory while importing.",
                "Picking an audio export (WAV, MP3, stems or MIDI .zip) in Import project now explains that it isn't a project instead of a vague error. The Projects button for audio is now called Export audio.",
            ),
        ),
        Release(
            "0.9.9", "2026-11-17T11:50:00Z",
            listOf(
                "Playlist: pattern clips now show their notes inside the clip, like a tiny piano roll, instead of a plain colour block. Melodies go by pitch and each drum sound gets its own row.",
                "Audio clips: tap a clip and use Clone to put an identical copy right after it.",
                "On a computer: in the playlist, P picks the Pencil, C the Cut tool and M the Mute tool.",
                "A moving soundwave now sits to the right of the Play button. It and the piano roll's Wave now show the loudness of the last few seconds of what you hear, so the peaks line up with the kicks, snares and quiet parts of your song.",
            ),
        ),
        Release(
            "0.9.8", "2026-11-17T11:45:00Z",
            listOf(
                "Pan knobs in the Mixer: every channel and mixer track has a small knob next to its volume, even when the strip is folded. Drag up or right to send the sound right, down or left for left. Double-tap puts it back in the middle (C).",
                "Play and pause inside an effect: the effect window now has its own Play button (and Space works on a computer), so you can hear the song while you turn the knobs.",
                "Soft Clipper fits on a computer screen: the curve stays a sensible size, with the knobs beside it on wide windows.",
            ),
        ),
        Release(
            "0.9.7", "2026-11-16T07:30:00Z",
            listOf(
                "Effects on every sound: in the Mixer, open any channel (tap its name) and tap + Add effect. Parametric EQ, Soft Clipper, Pitch Correct and Key Detector now work on each channel, not only on the master and mixer tracks.",
                "A channel's effects come before its volume and pan, and the sound still goes on to its mixer track or the master. A small FX badge shows which channels have effects.",
            ),
        ),
        Release(
            "0.9.6", "2026-11-16T07:30:00Z",
            listOf(
                "Instagram reel links: when Instagram turns the app's request away, the app now opens the reel behind the scenes the way your browser does and takes the video from there. It also tries more places for the video first.",
                "If a reel still can't be fetched, the note on the playlist now says exactly which step failed, so it can be fixed.",
            ),
        ),
        Release(
            "0.9.5", "2026-11-14T11:30:00Z",
            listOf(
                "Add a reel's audio straight from Instagram: on a reel tap Share → Mobile DAW (\"Add audio to Mobile DAW\"), then pick a playlist row. Or tap a playlist row number → Add audio from a link and paste the reel's link.",
                "The sound lands on that row with its own mixer track, like any imported loop. Public reels only, for personal use.",
                "Settings → Link downloads: add your own downloader (a cobalt server, or any address with {url}) as a backup for when Instagram changes something. The web app needs one, because Instagram blocks browser pages from reading reels.",
            ),
        ),
        Release(
            "0.9.4", "2026-11-14T01:00:00Z",
            listOf(
                "New note viewer: tap an audio clip on the playlist (or open Channel settings on a sample) and tap See notes. It finds the notes in the sound and shows them as blobs on a piano roll, with a line for the exact pitch so slides and vibrato show.",
                "Tap a note to see its name, how many cents sharp or flat it is and how long it lasts. The top line shows the range and the key the notes fit. Zoom with − and +. Works best on one voice or instrument at a time (vocals, bass, 808s, leads).",
            ),
        ),
        Release(
            "0.9.3", "2026-11-14T00:10:00Z",
            listOf(
                "New Key Detector effect: in the Mixer, tap + Add effect → Key Detector on any track (or the Master for the whole song). Play your song or a sample and it shows the key it hears, like \"A minor\", with how sure it is, updating live.",
                "Tap \"Use as song key\" to make it the project's key; Pitch Correct and the piano roll's key shading follow it. \"Notes heard\" shows which notes came up most, and you can choose how far back it listens (last 5 s, last 20 s or everything) or start over.",
            ),
        ),
        Release(
            "0.9.2", "2026-11-13T23:50:00Z",
            listOf(
                "Share projects with friends: Projects → Share packs a project and every sound it uses (imported loops, recordings, kit samples, SoundFonts, SFZ) into one .zip. Send it from the share sheet or save it to Download/Mobile DAW/Shared projects.",
                "Projects → Import project opens a .zip a friend sent, on the phone and in the web app. You can also share or open the .zip straight into the app.",
                "Imports never replace anything: a project with a name you already use gets a number (\"Beat 2\"), and a sound that clashes with one of yours is saved under a new name.",
            ),
        ),
        Release(
            "0.9.1", "2026-11-13T23:45:00Z",
            listOf(
                "Web app works offline: after one visit with internet, the whole app (screens, sound engine, built-in drums, synths and GeneralUser GS instruments) is kept on your device, so it opens and plays with no connection. Freesound and the other online sound libraries, and Google Drive sync, still need internet.",
                "Add the web app to your home screen (iPhone: Share → Add to Home Screen; Android and Brave: Install app) and it opens like a normal app. Updates still arrive the next time you open it online.",
            ),
        ),
        Release(
            "0.9.0", "2026-11-13T23:20:00Z",
            listOf(
                "Piano roll: the moving soundwave above the play bar is now hidden by default, so the note grid is bigger. Tap the new Wave chip in the bottom row (next to Resume) to show it again. The app and the web app remember your choice.",
            ),
        ),
        Release(
            "0.8.9", "2026-11-13T22:50:00Z",
            listOf(
                "Web app on phones: pinching the playlist with two fingers zooms in and out again (the browser only passed on the finger that moved, so a pinch never started). Two-finger scrolling and zooming in the piano roll work in the browser too.",
            ),
        ),
        Release(
            "0.8.8", "2026-11-13T22:45:00Z",
            listOf(
                "Piano roll: Play now starts from the beginning every time, and Pause goes back to the start.",
                "Want it to carry on from where you paused instead? Turn on the new Resume chip in the piano roll's bottom bar, next to Grid and Key.",
            ),
        ),
        Release(
            "0.8.7", "2026-11-13T21:00:00Z",
            listOf(
                "Web app on a PC or laptop: Space plays and stops, F5 / F6 / F7 / F9 (or 1–4) switch screens, Ctrl+Z / Ctrl+Y undo and redo, Ctrl+S saves, Ctrl+O opens projects. Cmd works instead of Ctrl on a Mac.",
                "Piano roll with a mouse, FL-style: click to place a note and drag to move it, drag a note's right end to resize, right click deletes (right-drag deletes many), Ctrl or Shift+drag selects with a box. Ctrl+A, Ctrl+C / X / V, Ctrl+B duplicate, Delete, and the arrow keys work on the selection.",
                "Mouse wheel or two fingers scroll, Ctrl+wheel or a trackpad pinch zooms the piano roll and playlist. Right click deletes playlist clips and clears rack steps. Notes and clips light up under the pointer.",
                "Typing keyboard (Ctrl+K): play the selected sound from the Z and Q key rows, and record notes into the pattern while it plays.",
                "F1 or ? shows every shortcut; it's also in Settings. Phones and tablets with touch work as before.",
            ),
        ),
        Release(
            "0.8.6", "2026-11-13T20:50:00Z",
            listOf(
                "Side-by-side view: the two small close arrows now sit at the top of the dividing line and only appear while the mouse is over the line. On touch, tap the line to show them for a few seconds.",
            ),
        ),
        Release(
            "0.8.5", "2026-11-13T20:10:00Z",
            listOf(
                "Side-by-side view: the whole dividing line is now the resize handle, like on a Windows PC. With a mouse, hover anywhere on the line and the cursor turns into the left/right arrows; drag to resize. On touch, press anywhere along the line and drag. The line lights up while you do.",
                "The two small arrows in the middle of the line still close a side, and the strip on the edge still opens it again.",
            ),
        ),
        Release(
            "0.8.4", "2026-11-13T19:55:00Z",
            listOf(
                "Channel rack: a channel's ⋯ menu (or a long-press on it) now has Fill every step, next to Fill every 2, 4 and 8 steps. Fills cover every bar of the pattern.",
                "Fill and Clear steps can now be undone: tap Undo on the bar that pops up at the bottom.",
            ),
        ),
        Release(
            "0.8.3", "2026-11-13T19:50:00Z",
            listOf(
                "The play button turns into a pause button (two bars) while playing. Pause stops right where you are, and play carries on from there.",
                "Stop is still its own button: it stops, cuts every sound and goes back to where play started.",
                "Sideways, the play button now sits in the middle of the screen, and Stop sits where play used to be.",
                "Tablet side-by-side view: drag the handle on the dividing line to make either side bigger. Tap its arrows, or drag it all the way to an edge, to close a side. A closed side leaves a slim strip on the edge: tap it to open it again. Sizes are kept until you close the app.",
            ),
        ),
        Release(
            "0.8.2", "2026-11-13T19:20:00Z",
            listOf(
                "New projects now start empty: no demo beat, no preloaded sounds, no notes and nothing on the playlist. Tap + Add drums or + Add sounds in the Rack to begin.",
                "The first time you open the app you get an empty project too. Your saved projects are not changed.",
            ),
        ),
        Release(
            "0.8.1", "2026-11-13T16:30:00Z",
            listOf(
                "The app now turns sideways. Tablets turn right away, like any app.",
                "Phones turn too, but safely: when you turn the phone, the screen shows a 3, 2, 1 countdown (and ignores touches) before it flips, so a tilt by accident doesn't flip it in the middle of a beat. Turn the phone back before it reaches 0 to cancel. Turning back upright works the same way. If auto-rotate is off on your phone, the app stays put.",
                "Sideways on a phone: one screen at a time, with the tabs and play controls sharing one row so the screen gets as much height as possible.",
                "Tablet held sideways: the Playlist tab shows the playlist with the channel rack beside it, and the Rack tab shows the rack with the piano roll beside it (pick a sound on the left, write its notes on the right). The tabs and play controls share one row to leave more room.",
                "Tablet mixer: the master and mixer tracks sit on the left, and the channel strips fill a grid on the right.",
                "Turning the phone or tablet never stops playback or a recording.",
            ),
        ),
        Release(
            "0.8.0", "2026-11-13T16:00:00Z",
            listOf(
                "Playlist rows: tap + under the row numbers to add a row. Tap a row number to insert an empty row above it or delete the row (Undo brings it back).",
                "Playlist zoom: pinch the playlist with two fingers, or use the − and + buttons in the bottom-right corner. Zoomed in far enough you see every bar number and the beats.",
                "Follow: the playlist no longer jumps to the playhead while you're touching, dragging or have a clip open. It waits 4 seconds after you let go. Turn Follow off in the bottom-right corner to stop it paging along at all.",
                "Play from your spot: tap or drag to a point, press play, then stop, and the playhead goes back to that point instead of the beginning (like FL).",
                "Pattern clips: tap one for Copy (the same pattern again, right after it), Clone (this clip gets its own copy of the pattern, so you can change it alone) and Split by channel (one pattern per sound, each on its own row). Render as audio clip turns it into an audio clip of how it sounds, in its place. Clone pattern is also in the pattern's menu at the top.",
            ),
        ),
        Release(
            "0.7.9", "2026-11-13T15:45:00Z",
            listOf(
                "Fixed: single drums from SoundFont kits (like a closed hi-hat) played much lower than they should in the rack and piano roll, so they sounded like a different drum. They now sound as picked on their own note.",
                "Piano roll: when a whole drum kit is on one sound, each row shows which drum it plays.",
                "Piano roll: bar numbers at the top of each bar line.",
                "Piano roll: \"Loop bars\" repeats your notes in blocks of 4 bars. Notes in bars 1–2 copy bars 1–4 into 5–8; tap again for 9–12. The pattern gets longer if it needs to. Undo takes it back.",
                "Piano roll: \"Copy\" copies the notes of the sound you're on. Pick another sound in the row above and tap \"Paste\" to clone them there. Drum to drum, the beat lands on the new drum's own note. Undo works here too.",
            ),
        ),
        Release(
            "0.7.8", "2026-11-13T15:40:00Z",
            listOf(
                "Export: when Stems or MIDI are on, everything comes as one .zip (the mix, a stems folder and the .mid), saved to Download › Mobile DAW › <song name>. Share .zip sends it in one go.",
                "Projects: each saved project has a Delete button (tap the song name). It asks first. Deleting the open project opens your most recent other one, or a new empty project.",
                "Freesound: the \"Under 30 s\" chip is now a length filter. Tap it to pick Any length, Under 1 s, Under 5 s, Under 30 s, 30 s – 2 min or Over 2 min, or drag the two handles to set your own range.",
            ),
        ),
        Release(
            "0.7.7", "2026-11-13T15:20:00Z",
            listOf(
                "New effect: Soft Clipper. It rounds off loud peaks so a track or the whole song gets louder and punchier without harsh clipping. Three knobs: Gain (how hard the sound hits it), Threshold (where clipping starts) and Post (how loud it comes out).",
                "The Master in the Mixer now has its own effects, so you can put the Soft Clipper (or EQ) on the whole song. Effects on the master are in your exports too.",
                "To clip just your drums: add a mixer track, send the drum channels to it, and add the Soft Clipper there.",
            ),
        ),
        Release(
            "0.7.6", "2026-11-13T12:20:00Z",
            listOf(
                "Piano roll: new Undo button right of the play button. It takes back adding, moving, resizing and deleting notes, and chords you put in. Hold it to redo. It's greyed out when there's nothing to undo.",
            ),
        ),
        Release(
            "0.7.5", "2026-11-13T11:50:00Z",
            listOf(
                "Channel settings are the same for every drum: the built-in Kick, Snare, Hi-hat and Clap and single drums from SoundFont kits now get Trim, Pitch, Reverse, Boost, Normalize and the Envelope, just like sounds from your drum kits.",
                "Synths and instruments (Bass, Lead, Pad, Wavetable, SoundFont instruments...) now get Pitch and Boost in Channel settings too. Trim, Reverse and the Envelope stay for one-shot sounds.",
            ),
        ),
        Release(
            "0.7.4", "2026-11-13T11:25:00Z",
            listOf(
                "Rack: \"+ Add drums\" and \"+ Add sounds\" are now separate buttons. Drums opens on your kits with Kick, Snare, Hi-hat and Clap at the top; Sounds opens on Instruments with Bass, Lead, Pluck, Pad and Wavetable at the top.",
                "Tap a channel's name to open its channel settings. To change its sound, tap the new ⇄ icon next to the ⋯ menu.",
            ),
        ),
        Release(
            "0.7.3", "2026-11-13T11:20:00Z",
            listOf(
                "Pitch audio clips without changing their tempo: in the clip window (Pencil, tap a clip) pick Resample, Stretch or Vocal under Pitch.",
                "Stretch keeps the clip's length and timing at any pitch, for loops, beats or anything else. Vocal also keeps a singer's natural tone, so a lowered voice doesn't sound slowed down or deep.",
                "Resample works like before (lower is slower, like a turntable). The new pitch takes a moment to make on long takes; the clip plays its original sound until then.",
            ),
        ),
        Release(
            "0.7.2", "2026-11-13T11:00:00Z",
            listOf(
                "Drums follow the piano roll: put a hi-hat (or clap, or a single drum from a kit) on any note and it plays at that pitch, like a sample. G3 is an octave under G4: lower and longer, higher and shorter.",
                "Steps from the step sequencer still play the drum as it was (C4 for hi-hat, clap and samples). The channel's Pitch setting and Boost still apply on top.",
            ),
        ),
        Release(
            "0.7.1", "2026-11-13T10:40:00Z",
            listOf(
                "Recording timing: tap a recording on the playlist and use Timing (− / + for 5 ms, « / » for 25 ms) to slide your voice earlier or later until it sits on the beat. The clip stays where it is.",
                "Use for new takes (in that window) saves the fix for your earbuds, so the next takes land right. Also in Settings → Audio sync → Recording timing.",
                "Takes keep the count-in audio hidden before them, so they can be slid later as well as earlier.",
            ),
        ),
        Release(
            "0.7", "2026-11-13T04:00:00Z",
            listOf(
                "Export: Settings → Export (or tap the song name → Export). Pick Song (the whole playlist) or Pattern, then any of WAV (16/24-bit), MP3 (128/192/320 kbps), Stems and MIDI.",
                "Stems: one WAV per channel (recordings grouped per mixer track, e.g. Vocals), all exactly the same length so they line up at bar 1 in any DAW.",
                "Exports are rendered by the engine faster than real time with the same sound you hear (effects included, metronome never), and the last notes ring out at the end.",
                "Files are saved to Download › Mobile DAW › <song name>, and each one (or all of them) can be shared straight to another app.",
                "FL Studio: its .flp project format is closed, so use Stems + MIDI — drag the stems into FL's playlist and drop the .mid on a channel for the notes.",
            ),
        ),
        Release(
            "0.6.6", "2026-11-13T03:45:00Z",
            listOf(
                "Pitch Correct sounds much cleaner: notes are moved without the sped-up, chipmunk tone, so your voice keeps its own sound even on big jumps.",
                "Hard tune is truly hard now: at instant speed each note sits dead flat on the key and snaps to the next one, the classic tuned-vocal sound.",
                "Pick a sound with one tap: Natural, Classic, Hard tune, Double, Deep duet, Harmony and Choir. Harmony and Choir sing extra notes in the song's key.",
                "Simpler screen: Sound, Key and four knobs (Speed, Strength, Voices, Mix). Note switches, transpose, humanize and singer's range are under More options.",
                "New Pitch Correct effects start on Classic (fast, tight tuning).",
            ),
        ),
        Release(
            "0.6.5", "2026-11-12T23:40:00Z",
            listOf(
                "Piano roll: dragging a note now always resizes or moves it — only dragging empty space scrolls.",
                "Piano roll: the grid and note-label controls are now on one line, with the grid as a dropdown, leaving more room for the notes.",
            ),
        ),
        Release(
            "0.6.4", "2026-11-12T23:30:00Z",
            listOf(
                "Metronome: tap the metronome button at the top left to turn the click on or off. It clicks every beat at the project's tempo, with a higher click on beat 1 of each bar. Remembered.",
                "The click is made by the audio engine itself, so it stays exactly on the beat, and it is only in what you hear: it never ends up in your recordings' audio or a future export.",
                "Recording now counts in one full bar (1, 2, 3, 4, GO) with the click, and the take starts exactly on the next beat. With the metronome on, it keeps clicking while you record.",
            ),
        ),
        Release(
            "0.6.3", "2026-11-12T23:00:00Z",
            listOf(
                "Bluetooth sync: the playhead, step lights and meters now wait for the sound, so with earbuds what you see matches what you hear.",
                "Settings → Audio sync: Auto uses the delay the phone measures for your earbuds/speaker; a slider (and − / +) fine-tunes it. Remembered for each output.",
                "Recordings are lined up with that delay too, so a take lands where you actually sang it.",
            ),
        ),
        Release(
            "0.6.2", "2026-11-12T18:00:00Z",
            listOf(
                "Chord generator in the piano roll: tap Chords. It writes a progression in the project's key into the channel you're on (great with the Wavetable synth).",
                "Generate for a new progression; the slider goes from Conventional to Adventurous (borrowed chords, 7ths, sus, add9).",
                "Each chord: tap to hear it, lock it, reroll just that one (↻), or move its voicing up/down (▴ ▾).",
                "Set how many chords, the octave, ½/1/2 bars each, a bass note, and a rhythm (Hold, Beats, Arp). Keep writes them in, Cancel puts back what was there.",
            ),
        ),
        Release(
            "0.6.1", "2026-11-12T17:50:00Z",
            listOf(
                "Channel envelope: a row of knobs under the graph — delay, attack, hold, decay, sustain, release and tension (drag a knob up or down).",
                "Channel envelope: delay (silence before the sound) and tension (curve the attack/decay/release).",
                "Channel settings: the Trim waveform now flips when Reverse is on, matching what you hear.",
            ),
        ),
        Release(
            "0.6", "2026-11-12T17:45:00Z",
            listOf(
                "Mixer tracks: the Mixer now has a Vocals track with its own effects. Recordings play through it; add more tracks with + Track.",
                "Send any channel to a mixer track with its → Master chip in the Mixer.",
                "New Parametric EQ: up to 8 bands you drag on a graph over the live spectrum. Bell, shelves, cuts (12/24/48 dB) and notch.",
                "New Pitch Correct (auto-tune): pulls the voice to the song's key. Retune speed from instant (robotic) to natural, humanize, transpose.",
            ),
        ),
        Release(
            "0.5", "2026-11-12T17:40:00Z",
            listOf(
                "PAT / SONG moved from the top bar to the left of the play button.",
                "Record on the playlist: tap Record (right of play). The bar switches to a big play button and a big red record button.",
                "Tap the red button: 1, 2, 3, GO count-in, then it records the microphone. Tap again to stop. The take lands on the playlist at the playhead, on the first free track, with its waveform.",
                "Recordings play back in SONG mode, also when you start playing in the middle of one. Tap a recording to remove it (Undo is there for a few seconds).",
                "Close goes back to the normal play bar.",
                "Piano roll: fixed one-finger scroll — hold and drag now actually scrolls (Settings → Editing).",
            ),
        ),
        Release(
            "0.4.5", "2026-11-12T17:30:00Z",
            listOf(
                "Channel settings: a graphical envelope — drag the dots for attack, hold, decay, sustain and release.",
            ),
        ),
        Release(
            "0.4.4", "2026-11-12T17:20:00Z",
            listOf(
                "Channel settings: Pitch slider to move a sample up or down 12 semitones.",
                "Channel settings: Reverse toggle to play a sample backwards.",
            ),
        ),
        Release(
            "0.4.3", "2026-11-12T13:15:00Z",
            listOf(
                "Piano roll: FL-style scale colouring — in Key mode, notes in your scale are light and the rest are dark.",
                "Piano roll: optional one-finger scroll (Settings → Editing); tap still places notes.",
                "Piano roll: the track chips no longer overlap the note grid.",
            ),
        ),
        Release(
            "0.4.2", "2026-11-12T13:05:00Z",
            listOf(
                "Rack: the ♪ / ⋯ / M buttons always stay visible; long names now shorten with …",
                "Rack: swipe anywhere (not just the steps) to change bars.",
                "Rack: Delete and a new Rename moved into the ⋯ menu; added sounds get a short name.",
                "Audio: the sound engine now re-opens itself if the system interrupts it, so playback doesn't go quiet.",
            ),
        ),
        Release(
            "0.4.1", "2026-11-12T12:20:00Z",
            listOf("Fix: the app crashed on launch after the last update. Fixed."),
        ),
        Release(
            "0.4", "2026-11-12T11:35:00Z",
            listOf(
                "Progress bar above the play button: shows where the pattern or song is (bar.beat) and its length.",
                "Tap or drag the progress bar to jump; while stopped, play starts from there.",
                "Piano roll NOTES switch: label only the notes in the project key, or every note.",
                "Rack: pinch to show 1, 2, 3 or 4 bars at once.",
                "Rack: swipe across the steps to go to the next/previous bar. Swipe a channel's name row right to delete.",
                "New Wavetable synth: + Add channel → Wavetable. Two wavetable oscillators you can morph, unison, sub and noise, a filter, two envelopes and an LFO that can follow the tempo.",
                "28 built-in presets: 808, bass, pluck, pad, lead, bells and keys. Save your own with Save in the synth.",
                "Tap a synth channel's name to open it. Play it with the keyboard at the bottom, or from the piano roll like any channel.",
                "808s and basses slide: in Mono mode, overlap two notes in the piano roll to glide between them.",
            ),
        ),
        Release(
            "0.3", "2026-11-12T11:20:00Z",
            listOf(
                "Sound library (Settings → Sounds → Sound library): every free source in one place, each on its own page.",
                "General MIDI instruments built in: GeneralUser GS, 261 instruments and 13 drum kits (pianos, strings, brass, guitars, synths, every GM drum). Import your own .sf2/.sf3 too.",
                "Two new synth engines with 60+ presets: Macro (leads, keys, chords, pads, plucks, 808s) and Modeled (FM, plucked strings, bells, flute, sax, brass, bowed strings, sitar, shakers, analog drums).",
                "SFZ instruments: import a .zip with .sfz files and samples.",
                "Freesound search inside the app (CC0 by default), plus Wikimedia Commons and Internet Archive. Tap to preview, Save puts the sound in Drum kits with its credit.",
                "Credits & licences page with a Copy credits button for when you release a beat.",
                "The sound picker (tap a channel's name) has tabs: Kits, Instruments, Synths, SFZ, Freesound, Commons, Archive.",
                "New Settings menu (the ≡ button, top right).",
                "Themes: pick a preset or your own background, note/step and accent colours.",
                "Versions page with this list of what changed.",
                "Update button to get the newest build.",
                "Drum kits now live in Settings → Drum kits. Each import adds a kit, nothing gets replaced.",
                "Channel settings (⋯ on each channel, or long-press its name): volume with boost, pan, Cut itself, trim start/end on the waveform, attack and release.",
                "Versions show the time of each update, and the exact build time of the app you have.",
                "Rack: swipe a channel right to delete it (with Undo). Tap any channel's name to pick a kit sound; your name stays, the sound's file name shows small beside it.",
                "Playlist now runs left to right like the rest of the app, with 8 tracks. Swipe sideways to move through the song.",
                "Piano roll: two fingers now scroll freely (left/right and up/down); a clear pinch zooms.",
                "Settings → How to get around: a guide to every gesture.",
                "Long-press a channel name: Fill every 2 / 4 / 8 steps, Clear steps, or Loop the pattern (copies its bars to double the length).",
                "Piano roll grid: vertical lines follow the Grid buttons (1/32 to 1/2), notes snap to it and new notes take its length.",
                "No more double hits: placing steps or notes is silent while the beat plays (Settings → Editing to silence it always).",
                "Pattern templates: tap the selected pattern, Save as template, then load it from + in any project.",
                "Tapping a drum shows all your kits and their folders, with matching folders (e.g. Kicks) opened.",
                "Smaller play button, now just above the tabs.",
            ),
        ),
        Release(
            "0.2", "2026-11-12T10:37:00Z",
            listOf(
                "Import drum kits from a .zip or a folder (WAV sounds).",
                "Tap a drum channel's name to choose a sound from your kits.",
                "The rack shows one bar at a time, with arrows to move between bars and + to add one (up to 16).",
            ),
        ),
        Release(
            "0.1", "2026-11-09T21:40:00Z",
            listOf(
                "First version: playlist, channel rack, piano roll and mixer.",
                "Eight built-in instruments: kick, snare, hi-hat, clap, bass, lead, pluck and pad.",
                "Projects save automatically.",
            ),
        ),
    )

    /**
     * The version shown at the top of Settings: always the newest entry of [releases], so it
     * matches the version log. (The APK's versionName is read from the same entry at build time.)
     */
    val version: String get() = releases.first().version

    /** Which CI build this is, e.g. "build 269" for the APK or "build 1a2b3c4" for the web app. */
    val buildLabel: String get() = BuildConfig.BUILD_LABEL

    fun openLatestDownload(context: Context) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(LATEST_APK_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }
}

# Audio engineering playbook

Read this before building or changing any effect, instrument or anything else that touches
samples. It is how we build DSP in this project: what to build, the numbers to start from, the
mistakes that make a plugin sound cheap, and how to prove it sounds right before it ships.

Contents: 1 Ground rules · 2 How our effects are built · 3 Adding an effect · 4 Core DSP craft ·
5 Effect recipes · 6 Instruments · 7 Gain staging and loudness · 8 CPU budgets · 9 Sound check

---

## 1. Ground rules

1. **The audio thread never waits.** No allocation, locks, file or log I/O, `std::vector`
   growth, exceptions or system calls inside `process()`. Allocate in the constructor or on
   the control thread (see `EffectSlot::ensure`). Parameters arrive as atomics, snapshotted once
   per block.
2. **Portable C++17, no platform headers** in `fx/` and `wavesynth/`. The same files build for
   Android (Oboe), the desktop tests and WebAssembly (`web/engine/build.sh`).
3. **Every parameter change is smooth.** Gains, mixes and cutoffs glide (5 to 20 ms). A knob
   that clicks is a bug.
4. **Nothing ever outputs NaN, Inf or subnormals,** whatever the input or settings. One NaN
   kills every effect after it and the whole mix until the effect is reset.
5. **Bypass/neutral means bit-identical** (or latency-compensated identical) output. Users
   A/B effects; any change in "off" sounds like the effect is broken.
6. **Sample rate is a variable.** Phones run 44.1 or 48 kHz, sometimes 96. Never hard-code
   48000; derive every time constant and coefficient from `prepare(sampleRate)`.
7. **The block size is the host's business.** Output must not depend on how the stream is
   chopped (the engine renders in blocks of up to 256 frames; Oboe bursts are often 96-240).
8. **Measure, then trust your ears.** Each effect gets a sound check spec (section 9) before
   it merges. Listen too: render a WAV in the test (see `fx_test.cpp`'s `writeWav`).

## 2. How our effects are built

Code lives in `app/src/main/cpp/fx/`. The mixer (`fx/Mixer.h`) has inserts (mixer tracks,
master, and one per channel), each with 8 `EffectSlot`s. A slot holds a type id and 64 float
parameters.

The contract every effect class follows:

```cpp
class MyEffect {
public:
    void prepare(float sampleRate);   // cheap if the rate is unchanged; called every block
    void reset();                     // forget all state (called when the slot's type changes)
    void process(float* left, float* right, int frames, const float* params); // in place
};
```

- `params` is the slot's 64-value snapshot. Declare the layout as an enum in the header
  (`kClipGain = 0, ...`, `kXxxParamCount`) and `static_assert` it fits `kSlotParams`.
- Clamp every parameter inside `process()`. Never trust the UI or a project file.
- Small effects are members of `EffectSlot`; large ones (big buffers, FFTs) are heap-allocated
  by `ensure()` on the control thread the first time a slot uses them.
- Read-only analysis for the UI (meters, detected pitch/key) goes out through atomics.
- Report latency if the effect has any (`PitchCorrector::latency()`), and delay the dry path
  by the same amount inside the effect so the mix knob never combs.

Existing effects, as references:

| Effect | File | What to copy from it |
|---|---|---|
| Parametric EQ | `ParametricEq.*` | RBJ biquads in TDF-II (double state), log-domain coefficient glide on a fixed 8-sample grid, fade bands in/out from 0 dB, denormal flush |
| Soft Clipper | `SoftClipper.*` | 4x polyphase oversampling with a Kaiser FIR, tanh knee, 10 ms parameter glide |
| Pitch Correct | `PitchCorrector.*` | YIN on a decimated copy, PSOLA grains, fixed latency with matching dry delay |
| Key Detector | `KeyDetector.*` | Pass-through analyser, decimate then FFT, results via atomics |
| Clip stretch | `ClipStretch.*` | Offline pitch/time (not a mixer effect) |
| Delay | `Delay.*` | Crossfaded read heads for time changes, filters + ADAA saturation inside a feedback loop, ducking |
| Reverb | `Reverb.*` | FDN with Hadamard mixing, per-sample ramped line lengths, frequency-dependent decay |
| Tape (Airwindows ToTape6) | `AirTape.*` | Porting a third-party algorithm: keep its per-sample maths, wrap it in our contract (glides, oversampling, flushes, fixed seeds), drop output dither |
| Compressor | `Compressor.*` | Soft-knee gain computer, smooth decoupled detector with a 5 ms peak hold (no gain ripple on steady tones), gliding sidechain low cut, meters out through atomics |
| Console (Airwindows Channel9) | `AirConsole.*` | 8x oversampling for a hard slew-clamp corner; a stepped choice (desk voicing) that glides its numbers instead of jumping |
| Shared | `Oversampler.h` | Polyphase Kaiser up/down sampler (any factor) for wrapping per-sample curves |
| Shared | `Denormal.h` | `flushDenormal()` for recursive state, once per block |
| Shared | `SpaceDsp.h` | `Glide`, TPT `Svf` (per-sample denormal snap), Hermite `Ring` (flushes on write), mix law |

## 3. Adding an effect (checklist)

1. `fx/MyEffect.h/.cpp` following the contract above. Parameter enum in the header.
2. `fx/Mixer.h`: a new `EffectType` id **before `kFxCount`** (ids are saved in projects:
   never renumber), a `static_assert` on the param count, construct it in `EffectSlot`
   (member, or `ensure()` if large) and dispatch in `process()` and `reset()`.
3. Kotlin: `model/Mixer.kt` (`EffectType`, a settings data class with defaults and
   `toParams()` in the same order as the C++ enum), editor in `ui/fx/`, hook into
   `EffectEditor.kt`. The classic web UI (`web/src/ui/Mixer.tsx`) lists effects too.
4. `engine-test/soundcheck_test.cpp`: add a `Spec` (section 9). CI fails until you do.
5. Functional tests for what the effect is *for* (an EQ boosts where it says, a compressor
   reaches its ratio) in `engine-test/fx_test.cpp`.
6. Defaults: the first time someone adds the effect it must sound good and safe, never
   louder than bypass by more than a dB or two.

## 4. Core DSP craft

### Parameter smoothing (zipper noise)
- One-pole glide per sample: `y += (target - y) * k`, `k = 1 - exp(-1 / (tau * sr))`.
  tau 5 ms for gains and mixes, 10-20 ms for filter cutoffs, 30-50 ms for delay times.
- Smooth in the perceptual domain: gains in linear amplitude are fine for short glides;
  frequencies in log (octaves), Q as a ratio, delay time with a slew or crossfade.
- Filters: smoothing the knob is not enough when coefficients only update per block. Redesign
  on a short fixed grid (8-32 samples) while gliding, like the EQ, or use a topology that
  tolerates modulation (the TPT/"Simper" state-variable filter is the best choice for
  anything an LFO or envelope moves).
- Snap to the target once within a tiny epsilon so the glide (and its CPU) ends.
- Switching a whole filter type or slope cannot glide: crossfade two instances over ~10 ms,
  or fade the band's gain to 0 dB first (EQ does this).

### Denormals
Recursive state decaying toward zero becomes subnormal and can cost 10-100x more CPU, so
silence gets *more* expensive. Android ARM cores and WebAssembly do not flush them for us.
Call `flushDenormal()` (`fx/Denormal.h`) on every filter/feedback/envelope state once per
block. The sound check fails an effect whose silent tail is slower than its loud part.

### Filters
- Biquads: RBJ Audio EQ Cookbook formulas. Use Transposed Direct Form II with **double**
  state for low frequencies (below ~100 Hz at 48 kHz float state gets noisy). Clamp freq
  to 10 Hz .. 0.49 x sample rate and Q to 0.1 .. 30.
- Steeper slopes: cascade Butterworth sections (12 dB/oct each); only the first carries
  the user's resonance.
- One-pole for smoothing, DC blocking (`y = x - x1 + R*y1`, R = 0.995 at 48 kHz, scale with
  rate) and gentle tilts.
- Modulated filters (synths, wahs, auto-filter): TPT SVF; it stays stable with fast cutoff
  changes and gives LP/BP/HP from one structure.
- Linear-phase EQ (FFT convolution) only for mastering and only with reported latency.

### Nonlinearities and aliasing
Any curve (clipper, saturation, drive, waveshaper, hard limit on samples) creates overtones
that fold back below Nyquist as inharmonic, harsh tones.
- Oversample 2x for gentle saturation, 4x for clipping/drive (the Soft Clipper's polyphase
  FIR: 96 taps at 4x, Kaiser beta 7, cutoff 0.45 of the base rate). 8x only for extreme drive.
- Cheaper or better on top: first-order antiderivative anti-aliasing (ADAA) of the curve,
  which removes most aliasing at 1-2x. Next upgrade for the Soft Clipper at very high drive.
- Never hard-clamp after the down-sampling filter to "enforce" a ceiling: that reintroduces
  the aliasing (measured: -50 dBc becomes -25 dBc). Use a true-peak limiter instead.
- Smooth curves (tanh, cubic soft clip) alias far less than corners.
- Sound check target: folded overtones at or below -60 dBc for realistic settings.

### Delay lines and interpolation
- Power-of-two ring buffers, allocated up front for the longest allowed time at 96 kHz.
- Fractional reads: linear for chorus/flanger (smooth), cubic/Hermite (4-point) for pitch
  shifting and modulated reverbs, allpass interpolation only for fixed delays (it smears
  when modulated).
- Changing a delay time: slew it (tape-style pitch bend) or crossfade between two read
  heads (clean jump). Never jump the read pointer.

### Stereo
- Linked processing: the same gain reduction on both sides (detector on max(|L|,|R|) or
  the mid), or the image wanders.
- Mid/side: `M = (L+R)/2`, `S = (L-R)/2`, back `L = M+S`, `R = M-S`.
- Pan law: -3 dB centre (constant power, `cos/sin` of `(pan+1)*pi/4`) for channels; balance
  (attenuate one side only) on stereo buses.
- Same signal in both sides must give the same output in both (sound check "stereo").

### Latency
Report it, delay the dry path inside the effect by the same amount, and keep it constant.
Effects with lookahead (limiters) or analysis windows (pitch) must say so in the header.

## 5. Effect recipes

Defaults are "safe and sound good on first add". Ranges are what the UI should offer.

### EQ
Already built (`ParametricEq`). Typical vocal: low cut 80-100 Hz 12-24 dB/oct, -2..-4 dB
bell at 250-400 Hz (mud), +2..+4 dB at 3-5 kHz Q ~1 (presence), high shelf +2..+3 dB at
10-12 kHz (air). Bass: low cut 30 Hz, bell at 60-100 Hz, cut 200-300 Hz. Gain ±30 dB max,
Q 0.1-30, output ±24 dB.

### Compressor
Built (`Compressor`, PR for 0.12.62). Defaults and ranges below; ratio stops at 20:1 (a real
limiter is still to come). Lesson from the sound check: a plain decoupled detector with a
fast attack rippled the gain between the peaks of a 5 kHz tone (-50 dBc sidebands); holding
each peak 5 ms before the release fixed it (-83 dBc).
- Detector: peak or RMS (RMS window ~10 ms) on the linked stereo signal, in dB.
- Gain computer with soft knee: below `T - W/2` no change; above `T + W/2`
  `gr = (x - T) * (1/R - 1)`; inside the knee `gr = (1/R - 1) * (x - T + W/2)^2 / (2W)`.
- Ballistics on the gain reduction (in dB): separate attack/release one-poles; the
  "smooth decoupled" or branching peak detector avoids pumping artifacts.
- Defaults: threshold -18 dB, ratio 4:1, attack 10 ms, release 100 ms, knee 6 dB,
  auto makeup off (or makeup = half the static GR at threshold), mix 100%.
- Ranges: threshold -60..0 dB, ratio 1..20 (plus inf for limiting), attack 0.1..100 ms,
  release 10..1000 ms, knee 0..24 dB, makeup 0..24 dB, mix 0..100%.
- Sidechain high-pass (80-150 Hz) on the detector stops bass from pumping the whole mix.
- Expose a gain-reduction meter (atomic) for the UI; producers need to see it.

### Limiter (true-peak)
- Lookahead 1-5 ms (report as latency), gain computed from the peak in the lookahead window
  (sliding max), attack equal to lookahead so the gain is already down when the peak arrives,
  release 50-200 ms (auto-release ideal).
- True peak: detect on a 4x-oversampled copy of the signal (inter-sample peaks), ceiling
  -1 dBTP default (streaming services transcode and need headroom).
- Must pass the sound check `ceilingParams`: +12 dBFS noise in, never above the ceiling.
- This is the missing piece after the Soft Clipper (which can overshoot by ~2 dB after its
  anti-alias filter) and the natural master-chain finisher.

### Clipper
Built (`SoftClipper`). tanh knee from the threshold, 4x oversampling, gain -24..+36 dB,
threshold -36..0 dB, post -36..+12 dB, defaults 0 / -6 / 0.

### Saturation / distortion
- Curves: `tanh(drive*x)/tanh(drive)` (warm, symmetric), asymmetric `x + a*x^2` before tanh
  for even harmonics (tube-like), cubic `x - x^3/3` for gentle.
- Pre-emphasis/de-emphasis (tilt before, inverse after) controls what saturates.
- Always oversample (2x-4x) and add a DC blocker after asymmetric curves.
- Auto gain: compensate level by the curve's small-signal gain so Drive changes tone, not
  volume. Mix knob for parallel saturation.

### Airwindows ports (Tape, Console)
Built (`AirTape`, type 7, from ToTape6; `AirConsole`, type 8, from Channel9; MIT, credits in
THIRD_PARTY_NOTICES.md). Airwindows code computes coefficients once per block, adds 32-bit
dither and anti-denormal noise, seeds randomness with `rand()` and never oversamples. Each of
those fails the bench, so the ports keep the per-sample maths and change the wrapper:
- Oversample (Tape 4x: 2x measured -43 dBc; Console 8x: its slew clamp is a hard corner, 4x
  measured -55 dBc). Their sample-rate scaling (`overallscale`) uses the oversampled rate.
  Channel9's slew limit is per sample, so it is divided by the factor to keep the same slopes.
- Glide every knob per sample; a stepped choice (Console desk) glides its underlying numbers.
- No dither or noise injection: flush state per block, and flush tiny outputs after the
  down-sampler (a decaying tail can land in float's subnormal range there).
- Fixed-seed random (Tape's flutter) so `reset()` matches a fresh unit.
- Tape's head bump never fully settles in the original (its restraint stops short of zero);
  a ~5 Hz leak lets the tail reach silence.
- Run trig curves in float when state stays double: Tape went from 4.6% to 3.2% CPU.
- Level: ToTape6's curve has pi/2 small-signal gain (+3.9 dB), so our default Output is -4 dB.
- Console voicings are named by character, not by the brands Airwindows names them after.

### Delay
Built (`Delay`, type 5). What each control is for, and how ours does it:
- **Time**: synced note values (1/32..1 bar x straight / dotted 1.5 / triplet 2/3), worked out
  in Kotlin from the BPM, or free 1-2000 ms. Up to 4 s. A time change **crossfades** two read
  heads over 50 ms (smoothstep): clean jump, no pitch zip. **Offset R** scales the right time
  (-50..+50%) for width (Haas below ~30 ms, rhythmic above).
- **Feedback** 0..100% maps to 0..0.98 loop gain; the loop also holds the filters and the
  saturator (slope <= 1), so it cannot run away.
- **Low cut / High cut in the loop** (TPT SVF, 12 dB/oct): every repeat is filtered again, so
  the trail thins and darkens like tape generations. Defaults HP 150 Hz, LP 6 kHz.
- **Drive**: cubic soft clip `u - 4/27 u^3` (flat top at u = 1.5, no corner) with first-order
  **ADAA**; only the distortion residual is added to the clean repeat, so the linear part keeps
  full brightness and the ADAA half-sample lag never combs. Measured -61..-66 dBc aliasing at
  full drive with a bright loop, no oversampling.
- **Wow**: 0.6 Hz wow + 5.3 Hz flutter (4%), up to 2.5 ms, same on both sides (one tape).
  Hermite reads.
- **Ducking**: envelope (5 ms attack, 250 ms release) on the input dips the wet:
  `1 / (1 + 8 * duck * env)` (~-10 dB under a -10 dBFS vocal at 100%).
- **Mode**: stereo, ping-pong (mono in, feedback crosses sides, first echo left), mono.
- Mix law (shared with Reverb, `SpaceDsp.h`): dry = min(1, 2(1-mix)), wet = min(1, 2 mix).
- Defaults: 1/8 dotted, feedback 35%, mix 25%, LP 6 kHz, HP 150 Hz, drive 15%, wow 10%.
- Measured: ~0.4% CPU. Exports wait for silence longer than the longest echo time.

### Reverb
Built (`Reverb`, type 6). Signal path: pre-delay -> early reflections (6 taps per side, scaled
by Size) -> input diffusion (4 Schroeder allpasses per side, gain 0.72 x Diffusion) -> 8-line
FDN (lengths 31-74 ms x Size scale 0.3..1.5, 8x8 Hadamard, Hermite reads with 8 slow LFOs
0.31-1.11 Hz) -> wet low cut / high cut -> M/S width -> mix.
- **Pre-delay** 0-250 ms (crossfaded heads, like the delay). 10-40 ms keeps vocals upfront.
- **Size**: line lengths and ER spacing. Ramped per sample between 16-sample control steps
  (stepping the read position clicked: 37x on the bench).
- **Decay** 0.2-20 s: per-line `g = 10^(-3 * len / RT60)`. Measured RT60 within 7% of the knob.
- **Damping** 1-20 kHz: one-pole low-pass in each line, so highs die faster (like absorbent walls).
- **Bass decay** x0.5-2: one-pole split at 250 Hz, lows get their own `g` for RT60 x Bass.
  Proven stable: `|gMid + (gLow - gMid) L(w)| <= max(g) < 1` for a one-pole L.
- **Early** level, **Movement** (LFO depth up to 1 ms, ~11 cents at 1 Hz), **Low/High cut**
  on the wet only (defaults 200 Hz / 9 kHz), **Width** 0-150% (M/S on the wet).
- Wet level: on noise, 100% wet is within about +-2 dB of the dry across sizes and decays.
  A slow sine sweep piles up ~10 dB at 25% (steady tones feed room resonances); that is what a
  real room does, and why the bench allows it.
- Left and right tails are decorrelated on purpose, so the bench's "stereo" check is off;
  Width 0 gives an exactly mono reverb (space_test).
- Measured: ~0.9% CPU, ~1.1 MB (allocated lazily by `EffectSlot::ensure`).
- Ideas for later: freeze, tempo-synced pre-delay, a shimmer (pitch-shifted feedback) mode.

### Chorus / flanger / phaser
- Chorus: 2-3 modulated delays of 7-25 ms, LFO 0.1-2 Hz, depth 1-5 ms, voices spread across
  the stereo field. Flanger: 0.5-10 ms with feedback ±90%. Phaser: 4-12 first-order allpasses
  with the break frequency swept on a log scale, feedback for resonance.

### Pitch and time
- Live voice: built (`PitchCorrector`, YIN + PSOLA). PSOLA is right for monophonic voice
  because it keeps formants.
- Polyphonic or full mixes: phase vocoder (STFT 2048-4096, 4x overlap, phase locking) or
  WSOLA for time-stretch; formant preservation needs spectral envelope correction.
- Resampling is right for drums and when the "chipmunk" change is wanted.

### Gate / expander
- Hysteresis (open threshold a few dB above close), attack 0.1-1 ms, hold 10-50 ms, release
  50-200 ms, range (how far down) instead of full mute, sidechain filter.

## 6. Instruments

- Oscillators must be band-limited: wavetables with per-octave mip-maps (as `wavesynth/`
  does), or PolyBLEP for virtual-analog saw/square. A naive saw aliases audibly above ~1 kHz.
- Envelopes: exponential segments (one-pole toward an overshoot target) sound natural;
  linear attack is fine. Minimum attack/release ~1 ms so notes never click.
- Voice stealing: steal the quietest or oldest voice and give it a 2-5 ms fade-out.
- Filters in voices are modulated every sample: use the TPT SVF or ladder with
  per-sample (or per-16-sample) coefficients.
- Unison: detune spread in cents, random start phases, stereo spread, and scale level by
  `1/sqrt(voices)` so adding voices doesn't jump the level.
- Drums: pitch envelopes for kicks (fast drop from ~150 Hz to ~50 Hz), noise through band-pass
  for snares/hats, and the existing resampling for pitch-following hits.
- Headroom: a full chord on any preset should stay under -6 dBFS on the channel.

## 7. Gain staging and loudness

- Float has huge headroom inside the engine, but the output, exports and plugins with curves
  care about level. Aim for channels peaking around -12 to -6 dBFS and a master peaking
  -6 to -3 dBFS before the master chain.
- Unity in, unity out: an effect at default settings should be within ±1 dB of bypass.
  Provide output/makeup gain where an effect changes level, and match levels when comparing
  (louder always sounds "better").
- Meters: peak for clipping, RMS/LUFS for loudness. dB readouts use `20*log10` for amplitude.
- Streaming targets: about -14 LUFS integrated, -1 dBTP ceiling. Club/beat stores often
  louder (-9 to -7 LUFS); that is the limiter's job, not the channel faders'.
- Export: dither (TPDF, ±1 LSB) when converting to 16-bit; none for 24-bit or float.
- Pan law and summing: N equal channels add up to `20*log10(N)` dB coherent, `10*log10(N)`
  incoherent. The master needs headroom for that.

## 8. CPU budgets

The whole engine on a mid-range phone has to fit comfortably inside one audio callback.
Aim for **under 50% of a core in total** for a busy project, so the system never glitches.

| Kind of effect | Desktop CI budget (sound check `cpuPct`) | Mid-range phone, roughly |
|---|---|---|
| Biquad EQ, gate, simple delay | <= 1% | <= 3% |
| Compressor, chorus, saturation 2x | <= 2% | <= 6% |
| Clipper/saturation 4x, limiter with true peak | <= 4% | <= 12% |
| Reverb (FDN), pitch correction | <= 6% | <= 15-20% |

The CI number is one desktop core rendering 48 kHz stereo in real time; phones are 3-6x
slower per core and throttle when hot. Measured today: EQ 0.1-0.2%, Soft Clipper ~1.3%,
Pitch Correct ~1.8%, Key Detector ~0.1%, Delay ~0.4%, Reverb ~0.9%, Tape ~3.2% (4x),
Console ~3.5% (8x), Compressor ~0.2%.

Cheapening tips: compute coefficients per block or per glide step, not per sample; skip work
when the input is silent and the tail has finished; use float for audio and double only for
low-frequency filter state and phase accumulators; tables for expensive curves; avoid
`std::pow`/`exp` per sample (precompute or use `exp2` approximations); keep hot loops free of
branches and virtual calls.

## 9. Sound check

`engine-test/soundcheck.h` is a reusable offline bench; `engine-test/soundcheck_test.cpp`
runs it on every mixer effect in CI (step "Sound check every mixer effect"). It fails if an
`EffectType` has no spec. Build and run locally:

```sh
engine-test/build.sh && engine-test/out/soundcheck
```

What each check does, at 44.1 and 48 kHz (plus a 96 kHz stability pass):

| Check | How | Default limit |
|---|---|---|
| finite | full-scale sweep, full-scale noise, impulse, silence, DC step, at typical and extreme settings | no NaN/Inf, no subnormals |
| bounded | -12 dBFS exponential sweep 20 Hz-20 kHz, typical settings | `maxGainDb` peak gain |
| ceiling | +12 dBFS noise and sweep, `ceilingParams` | never above `ceilingDb` |
| null | multisine (40 Hz-12 kHz) with `neutral` settings, aligned by cross-correlation | `nullDb` (-120, bit-exact effects use -300) |
| tail | 1 s noise then silence | below -120 dBFS after `tailSeconds` |
| denormal | CPU per block late in the silent tail vs. during noise | at most 3x |
| blocks | 192-frame blocks vs. a jumble of 1..2048 | `blockTolDb` |
| stereo | same sound both sides | `stereoTolDb` |
| reset | used + `reset()` vs. a fresh instance | `resetTolDb` |
| clicks | 220 Hz sine, a parameter jumps (four cycle phases); second-difference spike vs. both steady states | `clickRatio` (4x) |
| aliasing | 4987 Hz tone through `aliasParams`, every folded overtone up to the 60th | `aliasDb` (-60 dBc) |
| cpu | 10 s of stereo noise, 192-frame blocks, 48 kHz | `cpuPct` of one core |

It also prints the frequency response of linear effects (31.5 Hz-16 kHz) for the log.

Writing a spec: fill `typical` with what a producer would actually dial in, `extreme` with
every control at its UI limit, `neutral` with settings that should change nothing, list the
parameters whose jumps must not click (every continuous control), and set `aliasParams` for
anything with a curve. Set the limits from what the effect *should* do, run it, and fix the
effect rather than loosening a limit. When a limit truly has to differ (the Soft Clipper's
filter cannot null deeper than ~-88 dB), write down why next to it.

Things the bench caught on day one, as examples of what it is for: EQ band moves clicked
(coefficients jumped per block; now they glide on an 8-sample grid) and its filters went
subnormal on silence (30x slower tail); the Key Detector's filters did the same (90x). For the Reverb and Delay it caught Size steps
clicking (37x), a bright loop filter going subnormal inside one block at 96 kHz, and -20 dBc
aliasing from the first drive curve (fixed with ADAA, now -61 dBc).

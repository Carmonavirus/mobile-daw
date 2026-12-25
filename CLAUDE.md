# Notes for Claude

## Audio / DSP work
Before building or changing any plugin, effect, instrument or other sample-processing code,
read [docs/audio-engineering.md](docs/audio-engineering.md) and follow it. In short:
- Effects live in `app/src/main/cpp/fx/` (portable C++17, also built for WebAssembly) and
  follow the `prepare / reset / process(left, right, frames, params)` contract.
- No allocation or locks on the audio thread; smooth every parameter; flush denormals;
  oversample anything with a curve.
- Every mixer effect needs a sound check `Spec` in `engine-test/soundcheck_test.cpp`
  (CI fails without one). Run `engine-test/build.sh && engine-test/out/soundcheck`.

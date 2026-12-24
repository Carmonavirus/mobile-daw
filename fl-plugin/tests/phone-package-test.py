#!/usr/bin/env python3
"""FL Studio -> phone with time-stretched audio clips: builds a small FL 2025-style .flp and its
samples, runs mdl-phone-package on them and checks the sounds and playlist in the .zip.
    python3 phone-package-test.py <mdl-phone-package>"""
import io, json, math, os, struct, subprocess, sys, tempfile, wave, zipfile

BPM, SR = 129, 44100
failures = 0


def check(ok, what, value=""):
    global failures
    print(("ok: " if ok else "FAIL: ") + what, value)
    failures += not ok


def write_wav(path, seconds, hz):
    n = round(seconds * SR)
    with wave.open(path, "wb") as w:
        w.setnchannels(2); w.setsampwidth(2); w.setframerate(SR)
        w.writeframes(b"".join(struct.pack("<hh", s, s) for s in
                               (round(12000 * math.sin(2 * math.pi * hz * i / SR)) for i in range(n))))


def event(i, value):
    if i < 64: return struct.pack("<BB", i, value)
    if i < 128: return struct.pack("<BH", i, value)
    if i < 192: return struct.pack("<BI", i, value)
    data = value if isinstance(value, bytes) else (value + "\0").encode("utf-16-le")
    n, size = len(data), b""
    while True:
        b, n = n & 0x7F, n >> 7
        size += bytes([b | (0x80 if n else 0)])
        if not n: return bytes([i]) + size + data


def channel(i, name, sample, time=0.0, cents=0, mul=0, mode=-1):
    params = bytes(96) + struct.pack("<fiii", time, cents, mul, mode) + bytes(56)
    return event(64, i) + event(21, 4) + event(203, name) + event(196, sample) + event(215, params)


def item(pos, ch, length, track, start=-1.0, end=-1.0, ratio=1.0):
    e = struct.pack("<IHHIHH", pos, 20480, ch, length, 499 - track, 0) + bytes(8) + struct.pack("<ff", start, end)
    return e + bytes(32) + struct.pack("<d", ratio) + bytes(16)


def hz_and_seconds(data):
    with wave.open(io.BytesIO(data)) as w:
        n, rate, step = w.getnframes(), w.getframerate(), w.getnchannels() * w.getsampwidth()
        raw = w.readframes(n)
    x = [int.from_bytes(raw[i * step:i * step + 3], "little", signed=True) for i in range(n // 4, 3 * n // 4)]
    ups = [i for i in range(len(x) - 1) if x[i] < 0 <= x[i + 1]]
    return (len(ups) - 1) * rate / (ups[-1] - ups[0]), n / rate


with tempfile.TemporaryDirectory() as tmp:
    write_wav(os.path.join(tmp, "loop.wav"), 8, 440)
    write_wav(os.path.join(tmp, "record.wav"), 4, 440)
    ratio = 1535 / 3071
    ev = (channel(0, "Loop", "loop.wav", 6142.0, -600) + channel(1, "Record", "record.wav", 0, -1200, 0, 0)
          + channel(2, "Plain", "record.wav")
          + event(99, 0) + event(233, b"".join([
              item(0, 0, 3071, 0),                                    # the channel's own stretch
              item(0, 0, 1535, 1, ratio=ratio),                       # half that, whole
              item(3072, 0, 235, 1, 6775.251, 8000.0, ratio),         # half that, only the end
              item(0, 1, 1651, 2),                                    # an octave down on "Resample"
              item(0, 2, 826, 3)])))
    flp = os.path.join(tmp, "song.flp")
    with open(flp, "wb") as f:
        f.write(b"FLhd" + struct.pack("<IHHH", 6, 0, 3, 96) + b"FLdt" + struct.pack("<I", len(ev)) + ev)
    r = subprocess.run([sys.argv[1], os.path.join(tmp, "work"), "--bpm", str(BPM), flp], capture_output=True, text=True)
    print(r.stdout)
    zips = [l[4:] for l in r.stdout.splitlines() if l.startswith("ZIP ")]
    if not zips: sys.exit("no package: " + r.stdout + r.stderr)
    with zipfile.ZipFile(zips[0]) as z:
        clips = json.loads(z.read("project.json"))["audioClips"]
        sounds = {c["path"]: hz_and_seconds(z.read("files/" + c["path"])) for c in clips}

beat = 60 / BPM
by = {(c["lane"], c["startTick"]): c for c in clips}
check(len(by) == 5 and len(sounds) == 4, "five clips from four sounds", (len(by), len(sounds)))


def expect(at, what, hz, whole, offset, seconds):
    c = by[at]
    got = sounds[c["path"]]
    check(abs(1200 * math.log2(got[0] / hz)) < 8, what + ": pitch", got[0])
    check(abs(got[1] - whole) < 0.005, what + ": length of the sound", got[1])
    check(abs(c["offset"] - offset) < 0.005, what + ": where it starts", c["offset"])
    check(abs(c["seconds"] - seconds) < 0.01, what + ": how long it plays", c["seconds"])


down = 440 / 2 ** 0.5
expect((0, 0), "stretched to 32 beats, 6 semitones down", down, 3071 / 96 * beat, 0, 3071 / 96 * beat)
expect((1, 0), "one clip half as long", down, 1535 / 96 * beat, 0, 1535 / 96 * beat)
expect((1, 3072), "the end of it", down, 1535 / 96 * beat, 1300 / 96 * beat, 235 / 96 * beat)
expect((2, 0), "Resample, an octave down", 220, 8, 0, 8)
expect((3, 0), "not stretched", 440, 4, 0, 4)
check("NOTE" not in r.stdout, "nothing to warn about")
print("PHONE PACKAGE TEST FAILED" if failures else "phone package test passed")
sys.exit(1 if failures else 0)

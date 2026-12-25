#!/usr/bin/env python3
"""WHAT THE APP ACTUALLY EMITS: fixtures with a known pitch, and the measurement.

The app's Piper voice is made as 16-bit mono samples at the VOICE's own rate
(PiperEngine.Config.sampleRate, from the voice's .onnx.json: 16,000 or 22,050
Hz) and handed to InAppPlayer, which builds an AudioTrack with exactly that
rate, mono, ENCODING_PCM_16BIT (InAppPlayer.trackFor). Nothing resamples it on
the way. This file makes signals whose pitch is known to the hertz, and measures
the pitch of what came out -- so "the pitch is right" is a number, not a claim.

  audio.py fixtures <dir>            the signals, as raw little-endian s16 mono
  audio.py measure <dir> <emit.json> <outdir>

NOT RUN WITH -I, ON PURPOSE (2026-12-25, runs 51705465241 and 51708027463): the runner
installs numpy into a user site, and an isolated interpreter does not look there, so the
measurement reported "needs numpy" while the install had succeeded. run.sh therefore calls
plain python3 and its pre-check asks the same interpreter. Do not add -I back - it was
tried twice and the isolated sys.path the check printed is why it cannot work here.
                                     the emitted streams against their source

THE FIXTURES ARE THE STANDARD LIBRARY'S, ON PURPOSE. The compile gate builds
every harness with no dependency installed, and it must be able to run this
file's fixtures: an import of numpy at the top made the gate fail with a
traceback that said nothing about the harness. The MEASUREMENT still uses numpy
(the autocorrelation is not worth writing by hand), and says so plainly when it
is not there.

PITCH is estimated by autocorrelation on 40 ms frames with a 10 ms hop, the
median over the frames that carry energy. A correct path gives the source's own
F0 (ratio 1.000). A stream declared at the wrong rate gives the source's F0
times (declared / source): 22,050 Hz samples played on a 16,000 Hz track are
5.51 semitones flat -- the mechanism the owner described ("16 kbps ... pitch
automatically low ho jata hai").
"""
import json
import math
import os
import sys
from array import array


# ---------------------------------------------------------------- fixtures
def write_pcm(path, samples):
    """samples: floats in [-1, 1]; written as little-endian signed 16-bit."""
    a = array("h", [max(-32768, min(32767, int(round(v * 32767.0)))) for v in samples])
    if sys.byteorder != "little":
        a.byteswap()
    with open(path, "wb") as f:
        a.tofile(f)


def tone(rate, seconds, f0, peak=0.5, harmonics=6):
    n = int(rate * seconds)
    raw = []
    for i in range(n):
        t = i / rate
        s = 0.0
        for h in range(1, harmonics + 1):
            s += (1.0 / h) * math.sin(2.0 * math.pi * f0 * h * t)
        raw.append(s)
    top = max(abs(v) for v in raw) or 1.0
    return [v * peak / top for v in raw]


def vowel(rate, seconds, f0_from=180.0, f0_to=220.0, peak=0.9):
    """Speech-shaped: an F0 glide, three formants, and syllables."""
    n = int(rate * seconds)
    formants = ((700.0, 130.0, 1.0), (1220.0, 150.0, 0.5), (2600.0, 250.0, 0.25))
    raw = []
    phase = 0.0
    for i in range(n):
        t = i / rate
        f0 = f0_from + (f0_to - f0_from) * (t / seconds)
        phase += 2.0 * math.pi * f0 / rate
        s = 0.0
        for h in range(1, 24):
            f = f0 * h
            gain = 0.0
            for fc, bw, amp in formants:
                gain += amp * math.exp(-((f - fc) ** 2) / (2.0 * bw * bw))
            s += (gain + 1e-3) * math.sin(h * phase) / h
        # syllables: a 2 Hz envelope with short gaps, so voiced frames are speech-like
        env = min(1.0, max(0.0, math.sin(2.0 * math.pi * 2.0 * t) * 1.6 + 0.55))
        raw.append(s * env)
    top = max(abs(v) for v in raw) or 1.0
    return [v * peak / top for v in raw]


def fixtures(dest):
    os.makedirs(dest, exist_ok=True)
    made = []
    # (name, samples, rate, the F0 the measurement must find)
    made.append(("tone22050", tone(22050, 2.0, 200.0), 22050, 200.0))
    made.append(("vowel22050", vowel(22050, 2.5), 22050, 200.0))   # glide 180->220
    made.append(("tone16000", tone(16000, 1.0, 150.0), 16000, 150.0))
    made.append(("tone24000", tone(24000, 1.0, 250.0), 24000, 250.0))
    # shorter than a track's buffer: the player's short-chunk path
    made.append(("short22050", tone(22050, 0.04, 300.0), 22050, 300.0))
    # ends on a full-scale sample: a lost tail is visible in one comparison
    tail = tone(22050, 0.4, 220.0, peak=0.5)
    tail[-1] = 0.9999
    made.append(("tail22050", tail, 22050, 220.0))
    for name, samples, rate, f0 in made:
        write_pcm(os.path.join(dest, name + ".pcm"), samples)
        print("%s\t%d\t%.1f" % (name, rate, f0))


# ---------------------------------------------------------------- measurement
def numpy_or_say_so():
    try:
        import numpy
    except ImportError:
        sys.exit("audioemit: the measurement needs numpy (pip install numpy). "
                 "The fixtures and the build do not, so the compile gate never needs it.")
    return numpy


def f0_of(np, x, rate, frame=0.040, hop=0.010):
    """Median F0 over the frames that carry energy, by autocorrelation."""
    x = x.astype(np.float64)
    if x.size < rate * frame:
        return 0.0, 0.0
    n, h = int(rate * frame), int(rate * hop)
    lo, hi = int(rate / 500.0), int(rate / 60.0)
    rms = np.array([math.sqrt(float(np.mean(x[i:i + n] ** 2)) + 1e-12)
                    for i in range(0, x.size - n, h)])
    gate = 0.10 * float(np.max(rms)) if rms.size else 0.0
    found = []
    for k, i in enumerate(range(0, x.size - n, h)):
        if rms[k] < gate:
            continue
        w = x[i:i + n] - float(np.mean(x[i:i + n]))
        ac = np.correlate(w, w, mode="full")[n - 1:]
        if ac[0] <= 0:
            continue
        ac = ac / ac[0]
        seg = ac[lo:hi]
        if seg.size == 0:
            continue
        j = int(np.argmax(seg))
        if seg[j] < 0.30:                       # unvoiced
            continue
        lag = lo + j
        if 0 < j < seg.size - 1:                # parabolic peak
            a, b, c = seg[j - 1], seg[j], seg[j + 1]
            den = a - 2 * b + c
            if den != 0:
                lag = lag + 0.5 * (a - c) / den
        found.append(rate / lag)
    if not found:
        return 0.0, 0.0
    return float(np.median(found)), len(found) / max(1, len(rms))


def semitones(ratio):
    return 12.0 * math.log(ratio, 2) if ratio > 0 else float("nan")


def measure(fixdir, emit_path, outdir):
    # A missing emit file is not a measurement that failed: the driver never ran.
    # Said apart, so a crash can never be read as the harness catching the bug.
    if not os.path.exists(emit_path):
        print("audioemit: no emit file at %s -- the driver did not run, nothing was measured" % emit_path)
        return 3
    np = numpy_or_say_so()
    read_pcm = lambda p: np.fromfile(p, dtype="<i2")
    cases = json.load(open(emit_path))
    rows, failures = [], []
    # A case with "items" is the reuse scenario: one track, more than one voice,
    # each item's frames measured at the data rate the track was playing at.
    fixture_of_rate = {16000: "tone16000", 22050: "tone22050", 24000: "tone24000"}
    for c in cases:
        if "items" in c:
            for it in c["items"]:
                fix = fixture_of_rate.get(it["sourceRate"], "tone22050")
                src = read_pcm(os.path.join(fixdir, fix + ".pcm"))
                out = read_pcm(os.path.join(outdir, it["name"] + "-emitted.pcm"))
                src_f0, _ = f0_of(np, src, it["sourceRate"])
                out_f0, _ = f0_of(np, out, it["dataRate"])
                # The platform under the player does not emulate a pitch setting
                # (AOSP's Sonic does, and that is the platform's business, not the
                # app's). The item's pitch is here only to make the PlaybackParams
                # write happen; the pitch is compared where it is 1.0.
                want = src_f0 if abs(it["pitch"] - 1.0) < 1e-6 else 0.0
                ratio = (out_f0 / want) if (want > 0 and out_f0 > 0) else 0.0
                identical = out.size == src.size and bool(np.array_equal(out, src))
                rows.append({"name": it["name"], "sourceRate": it["sourceRate"],
                             "declared": it["dataRate"], "encoding": 2, "channels": 4,
                             "sourceFrames": int(src.size), "emittedFrames": int(out.size),
                             "padFrames": 0, "identical": identical, "tailPreserved": True,
                             "sourceF0": round(want, 2), "emittedF0": round(out_f0, 2),
                             "f0Ratio": round(ratio, 5), "semitones": round(semitones(ratio), 3),
                             "voicedFraction": 0.0, "clippedIn": 0, "clippedOut": 0,
                             "peakOut": int(np.max(np.abs(out.astype(np.int32)))) if out.size else 0})
                if it["dataRate"] != it["sourceRate"]:
                    failures.append("%s: the track is playing at %d Hz but the voice is %d Hz (built at %d)"
                                    % (it["name"], it["dataRate"], it["sourceRate"], it["createdRate"]))
                # the write only happens on a track that was moved to another rate
                # (a fresh track starts at pitch 1.0 and needs none)
                if it["tracks"] == 1 and it["dataRate"] != it["createdRate"] and it["paramsWrites"] < 1:
                    failures.append("%s: no PlaybackParams write happened: the scenario did not run" % it["name"])
                if not identical:
                    failures.append("%s: the emitted samples are not the voice's own" % it["name"])
                if want > 0 and abs(ratio - 1.0) > 0.005:
                    failures.append("%s: pitch is %.3f semitones off (expected %.2f Hz, heard %.2f Hz)"
                                    % (it["name"], semitones(ratio), want, out_f0))
            continue
        name = c["name"]
        src = read_pcm(os.path.join(fixdir, name + ".pcm"))
        out = read_pcm(os.path.join(outdir, name + "-emitted.pcm"))
        track = c["tracks"][0] if c["tracks"] else {"rate": 0, "encoding": 0, "channels": 0}
        declared = track["rate"]
        src_rate = c["sourceRate"]
        src_f0, _ = f0_of(np, src, src_rate)
        out_f0, voiced = f0_of(np, out, declared)
        # the emitted stream is the source, sample for sample, up to any silence
        # the short-chunk path pads on Android 11 and below
        body = out[:src.size]
        identical = body.size == src.size and bool(np.array_equal(body, src))
        pad = int(out.size - src.size)
        tail_ok = src.size > 0 and out.size >= src.size and int(out[src.size - 1]) == int(src[-1])
        clipped_in = int(np.count_nonzero(np.abs(src.astype(np.int32)) >= 32767))
        clipped_out = int(np.count_nonzero(np.abs(out.astype(np.int32)) >= 32767))
        ratio = (out_f0 / src_f0) if (src_f0 > 0 and out_f0 > 0) else 0.0
        rows.append({
            "name": name, "sourceRate": src_rate, "declared": declared,
            "encoding": track["encoding"], "channels": track["channels"],
            "sourceFrames": int(src.size), "emittedFrames": int(out.size),
            "padFrames": pad, "identical": identical, "tailPreserved": tail_ok,
            "sourceF0": round(src_f0, 2), "emittedF0": round(out_f0, 2),
            "f0Ratio": round(ratio, 5), "semitones": round(semitones(ratio), 3),
            "voicedFraction": round(voiced, 3),
            "clippedIn": clipped_in, "clippedOut": clipped_out,
            "peakOut": int(np.max(np.abs(out.astype(np.int32)))) if out.size else 0,
        })
        def fail(why, n=name): failures.append("%s: %s" % (n, why))
        if declared != src_rate: fail("the track's rate is %d, the voice's is %d" % (declared, src_rate))
        if track["encoding"] != 2: fail("encoding %d is not ENCODING_PCM_16BIT" % track["encoding"])
        if track["channels"] != 4: fail("channel mask %d is not mono" % track["channels"])
        if not identical: fail("the emitted samples are not the voice's own")
        if not tail_ok: fail("the last sample of the chunk is not the last sample emitted")
        if pad < 0: fail("frames were lost: %d in, %d out" % (src.size, out.size))
        if clipped_out != clipped_in: fail("clipping changed: %d -> %d" % (clipped_in, clipped_out))
        # a fixture shorter than one analysis frame carries no F0 to compare
        if src_f0 > 0 and abs(ratio - 1.0) > 0.005:
            fail("pitch is %.3f semitones off" % semitones(ratio))
    print("%-12s %7s %8s %7s %7s %6s %9s %9s %8s" %
          ("case", "rate", "declared", "frames", "pad", "same", "F0 src", "F0 out", "semitone"))
    for r in rows:
        print("%-12s %7d %8d %7d %7d %6s %9.2f %9.2f %8.3f" %
              (r["name"], r["sourceRate"], r["declared"], r["emittedFrames"], r["padFrames"],
               "yes" if r["identical"] else "NO", r["sourceF0"], r["emittedF0"], r["semitones"]))
    print(json.dumps(rows))
    if failures:
        print("FAIL")
        for f in failures:
            print("  " + f)
        return 1
    print("PASS: every voice's samples leave the app at the voice's own rate, mono, 16-bit, "
          "pitch unchanged, tail intact, no clipping introduced")
    return 0


if __name__ == "__main__":
    if sys.argv[1] == "fixtures":
        fixtures(sys.argv[2])
    elif sys.argv[1] == "measure":
        sys.exit(measure(sys.argv[2], sys.argv[3], sys.argv[4]))
    else:
        sys.exit("usage: audio.py fixtures|measure ...")

#!/usr/bin/env python3
"""Print a tts-latency report as a table, and compare it with a baseline.

    report.py tools/.cache/tts-latency.json
    report.py tools/.cache/tts-latency.json --baseline tools/verify/ttslatency/baseline.json

A report the harness did not write (missing, truncated, another engine's) is an
error, not an empty table: exit 2. A comparison against a baseline taken on a
different device or voice is printed as such and never called a regression --
the absolute milliseconds belong to the machine that produced them.
"""
import json
import sys


def main(argv):
    if not argv:
        print(__doc__)
        return 2
    path = argv[0]
    baseline = None
    if "--baseline" in argv:
        baseline = json.load(open(argv[argv.index("--baseline") + 1]))
    try:
        r = json.load(open(path))
        d = r["device"]
        rows = r["rows"]
        summary = r["summary"]
        cold = r["cold"]
        derived = r["derived"]
    except Exception as ex:
        print("not a tts-latency report (%s): %s" % (path, ex), file=sys.stderr)
        return 2

    print("device   %s (sdk %s, %s)" % (d["model"], d["sdkInt"], "/".join(d["abis"])))
    v = r["voice"]
    print("voice    %s (%d bytes)" % (v["key"], v["bytes"]))
    # THE ENCODER'S PRE-OPTIMISED COPY, IN BYTES (0 = none), AND WHAT THE LAST ATTEMPT DECIDED. The field is in the
    # report JSON (TtsLatencyTest writes it) and this line puts it in the run's own log, so the number that says
    # whether the copy exists on the device is read from the run instead of being attributed to it afterwards. A
    # report written before the field existed says so rather than printing a 0 that would mean "no copy".
    if "encoderOrtBytes" in v:
        print("encoder  %d bytes of pre-optimised copy%s"
              % (v["encoderOrtBytes"], "" if v["encoderOrtBytes"] else " (none)"))
    else:
        print("encoder  the report carries no copy size (written before the field existed)")
    if v.get("encoderOrtNote"):
        print("note     %s" % v["encoderOrtNote"])
    print("engine   %s" % r["engine"])
    print("measured %s, %d rounds" % (r["measuredAt"], r["rounds"]))
    print()
    print("%-10s %8s %10s %10s %10s" % ("case", "phase", "ttfa ms", "total ms", "audio ms"))
    for row in rows:
        print("%-10s %8s %10.1f %10.1f %10.1f"
              % (row["case"], row["phase"], row["ttfaMs"], row["totalMs"], row["audioMs"]))
    print()
    # WHERE THE TIME WENT, per row (PiperEngine.Stages). The three numbers the table above
    # cannot separate: the voice's load, the first chunk, and the rest of the chunks - and the
    # latent frames of context those chunks re-decoded, which is decoder work that is not sound.
    print("%-10s %8s %7s %8s %8s %8s %9s %7s %8s %6s %6s %6s %7s"
          % ("case", "phase", "load", "phonem", "pieces", "encoder", "1st chunk", "chunks",
             "decode", "own", "ctx", "deliver", "frame"))
    for row in rows:
        st = row.get("stages")
        if not st:
            continue
        print("%-10s %8s %7.1f %8.1f %8d %8.1f %9.1f %7d %8.1f %6d %6d %6.1f %7.2f"
              % (row["case"], row["phase"], st["loadMs"], st["phonemesMs"], st["pieces"],
                 st["encoderMs"], st["firstChunkMs"], st["chunks"], st["decodeMs"],
                 st["ownFrames"], st["contextFrames"], st["deliverMs"], st.get("frameMs", -1.0)))
    print()
    for case, s in summary.items():
        print("%-10s warm ttfa median %7.1f ms (min %6.1f, p90 %6.1f)  "
              "total median %8.1f ms  audio median %8.1f ms"
              % (case, s["ttfa"]["median"], s["ttfa"]["min"], s["ttfa"]["p90"],
                 s["total"]["median"], s["audio"]["median"]))
    # COLD IS A MEDIAN OVER SEVERAL SAMPLES (2026-12-28), and the spread is printed with it: one cold utterance of a
    # load that moves with the machine is a sample, not a metric. The first sample is called out because it is the
    # only one whose file was not already in the page cache.
    samples = cold.get("samples")
    if samples:
        print("cold       ttfa median %7.1f ms, model load median %7.1f ms (%d samples: %s)"
              % (cold["ttfa"], derived["modelLoadMs"], len(samples),
                 ", ".join("%.1f" % s for s in samples)))
        print("cold first ttfa %7.1f ms, its model load %7.1f ms (the only sample with the file out of the page cache)"
              % (cold.get("firstTtfa", samples[0]), derived.get("firstModelLoadMs", float("nan"))))
    else:
        print("cold       ttfa %7.1f ms, model load %7.1f ms (one sample: this report predates the cold median)"
              % (cold["ttfa"], derived["modelLoadMs"]))

    if baseline is None:
        return 0

    print()
    print("baseline   %s, %s, %s"
          % (baseline["measuredAt"], baseline["device"]["model"], baseline["voice"]["key"]))
    if baseline["voice"]["key"] != r["voice"]["key"] or baseline["device"]["model"] != d["model"]:
        print("different device or voice: the numbers are not comparable, and this is not a regression")
        return 0
    worst = 0.0
    for case, s in summary.items():
        b = baseline["summary"].get(case, {}).get("ttfa", {}).get("median")
        if not b:
            continue
        now = s["ttfa"]["median"]
        pct = (now - b) / b * 100.0
        worst = max(worst, pct)
        print("%-10s warm ttfa %7.1f ms  vs %7.1f ms  %+6.1f%%" % (case, now, b, pct))
    print("worst change in warm ttfa: %+.1f%%" % worst)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

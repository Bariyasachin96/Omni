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

    print("device   %s (sdk %s, %s, page %s)"
          % (d["model"], d["sdkInt"], "/".join(d["abis"]), d.get("pageSize")))
    print("voice    %s (%d bytes)" % (r["voice"]["key"], r["voice"]["bytes"]))
    print("engine   %s" % r["engine"])
    print("measured %s, %d rounds" % (r["measuredAt"], r["rounds"]))
    print()
    print("%-10s %8s %10s %10s %10s" % ("case", "phase", "ttfa ms", "total ms", "audio ms"))
    for row in rows:
        print("%-10s %8s %10.1f %10.1f %10.1f"
              % (row["case"], row["phase"], row["ttfaMs"], row["totalMs"], row["audioMs"]))
    print()
    for case, s in summary.items():
        print("%-10s warm ttfa median %7.1f ms (min %6.1f, p90 %6.1f)  "
              "total median %8.1f ms  audio median %8.1f ms"
              % (case, s["ttfa"]["median"], s["ttfa"]["min"], s["ttfa"]["p90"],
                 s["total"]["median"], s["audio"]["median"]))
    print("cold       ttfa %7.1f ms, model load %7.1f ms"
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

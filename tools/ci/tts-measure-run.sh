#!/usr/bin/env bash
# RUN THE MEASUREMENT, AND PUT ITS NUMBERS WHERE A PERSON CAN READ THEM (2026-12-23).
#
#   bash tools/ci/tts-measure-run.sh          from the emulator step of tts-measure.yml
#
# THE PROBLEM THIS SOLVES. TtsMeasureTest prints every number it takes as a TTSMEASURE line, and those
# lines went into the job log, which needs admin rights to download. So a GREEN run said nothing about
# what it measured and a RED one said only that a device test failed: the numbers the whole workflow
# exists for were unreadable from outside GitHub. Annotations are readable from the commit itself, so
# they carry them - a ::notice with the lines on a green run, an ::error when the run produced none.
#
# A RUN THAT PRINTS NO TTSMEASURE LINE IS NOT A GREEN RUN, whatever gradle says. That is the third trap
# of this kind in one day (the pieces-0 line, the reattaching launch, the scenario that read no list), so
# it is checked here rather than assumed: no lines is a red of its own.
set -u
LOG=${EV_GRADLE_LOG:-/tmp/ev-gradle.log}
OUT=${EV_MEASURE_LINES:-/tmp/ev-ttsmeasure.txt}

export EV_GRADLE_LOG=$LOG
bash tools/ci/gradle-retry.sh :app:connectedDebugAndroidTest \
  -PevEmulatorAbis=x86_64 \
  -Pandroid.testInstrumentationRunnerArguments.class=com.sachinbaria.easyvoice.TtsMeasureTest \
  -Pandroid.testInstrumentationRunnerArguments.evMeasure=true
s=$?

echo "== the numbers"
adb logcat -d -v brief | grep -E "TTSMEASURE" > "$OUT" 2>/dev/null || true
cat "$OUT"
if [ -s "$OUT" ]; then
  # 40 lines is the whole test's output; the cap keeps the annotation inside what GitHub will carry.
  msg=$(head -40 "$OUT" | cut -c1-300 | sed -e 's/%/%25/g' -e 's/\r/%0D/g' |
        awk 'BEGIN{ORS=""} NR>1{print "%0A"} {print}')
  echo "::notice title=tts measurement::$msg"
else
  echo "::error title=tts measurement measured nothing::the run finished with no TTSMEASURE line in logcat, so no number here was taken; the assertion in TtsMeasureTest is not the reason this is red"
fi

echo "== logcat: the engine"
adb logcat -d -v brief | grep -iE "piper|espeak|easyvoice|AndroidRuntime" | tail -200
exit $s

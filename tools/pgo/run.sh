#!/usr/bin/env bash
# THE PGO TRAINER IS GONE WITH THE CORE (2026-12-28), AND THE PROFILE IS FROZEN.
#
# This script trained app/src/main/cpp/pgo/easyvoice.profdata by building driver.cpp - a static
# x86_64-android executable around a fake JNIEnv - and running it over a corpus against the core's
# real JNI entry points. Those entry points were tts_engine_core.cpp, and that file is deleted: the
# app publishes through EngineSettings and reads through the Kotlin port, so there was nothing left
# for the driver to call.
#
# WHAT REMAINS TRUE: the committed profile still describes the native code that is still compiled -
# CLD2 and the JNI bridge - and CMakeLists still builds with -fprofile-instr-use against it. Dropping
# a source file from a build removes functions from what is compiled; the profile does not object.
#
# WHAT IS LOST: the profile can no longer be REGENERATED. A trainer for the remaining native code -
# CLD2 exercised through Cld2Bridge rather than through our own core - is a named follow-up and is
# not done. Until it exists, any latency number measured after this date is comparable to the ones
# before it only while the profile is this same file.
set -euo pipefail
echo "the PGO trainer went with tts_engine_core.cpp; pgo/easyvoice.profdata is frozen and still used by the build"

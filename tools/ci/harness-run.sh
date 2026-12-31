#!/usr/bin/env bash
# RUN the harnesses that are on the list, and fail when one does not finish.
#
#   tools/ci/harness-run.sh                 the list below
#   EV_HARNESS_LIST="persist" ...           only these
#   EV_RUN_TIMEOUT=600 ...                  per harness (default 1200 s)
#
# BEFORE YOU READ A VERDICT FROM THIS FILE, TWO QUESTIONS, AND THEY ARE THE SAME QUESTION (2026-12-26).
#
#   1. IS THIS RUN ABOUT THE TREE I THINK IT IS? Match the run's sha to the branch tip. A green belongs to the
#      commit that produced it, and on a fast-pushing branch the newest green is routinely two or three commits
#      behind - true, and useless for the question "is the tip clean". Tonight one was four behind.
#   2. IS THIS CHECK THE ONE I THINK IT IS? A check's text can change under a verdict: invariant #30 was replaced
#      the same day it fired, and a green that had meant "the probe is present" then meant "the probe is absent",
#      because the literal the old check grepped for was inside the new check's regex. Read the check's own source
#      in the tree before you believe what its colour says.
#
# Both mistakes are the same mistake: an artifact about a different tree, or a different check, read as if it were
# about this one. Neither is visible in the verdict line, which is why they cost what they cost.
#
# WHY THIS EXISTS (2026-12-24). tools/ci/harness-compile.sh proves every harness still BUILDS and runs none of
# them, which is right for a compile gate. But it left three harnesses red or unrun with nobody able to see it:
# persist compared two things the app had deliberately made different (4000 red cases), prefetch reports 27
# differences no one has ever read, and voicenow had never completed a run at all. A harness nothing runs is
# indistinguishable from one that passes, which is the worst state a gate can be in.
#
# THE LIST IS SHORT AND GROWS ONLY WITH A MEASURED RUNTIME, written beside the entry:
#   persist     40 s   2000 steps (its default), green
#   voicenow    77 s   200000 cases per group (its default, 400000 cases), green
#   prefetch    held out, and it is MEASURED, not unknown: 30 s, and red. It reports differing cases in 400000
#               where the two arms load a different language for the same chunk (en_GB against en_US on an en_GB
#               voice), and the same count at the commit before the app change that made it visible. That is a
#               product question - whether the prefetch window should settle on the voice's own locale - so it
#               stays off this list until it is answered. Putting it on now would make this job red every run for
#               a question no commit can close, which is how a red stops being read.
#               THE COUNT IS THE MACHINE'S, NOT THE APP'S (2026-12-25). This note said 27, and chasing that number
#               found it is 25 here - three runs out of three on the current tree, and 25 again on a tree from
#               before tonight's changes, so nothing in the app moved it. The differences are the same phenomenon
#               (seed 4: a chunk whose lang is en_US loaded on a com.b-en_GB-0 voice); what changes the total is
#               the platform's locale data, which is what decides which scenarios can differ at all. So 27 was
#               another box's number. If prefetch ever joins this list its figure must carry the machine and the
#               JDK it was measured on, or it will be a red nobody can attribute - which is what this one was.
#   added 2026-12-25  awaitlang, 9 s, green: the one re-fetch and one retry in PiperEngine.awaitLanguage, which
#            espeakunpack could not lift (a suspend function that posts to eSpeak's Handler). It is on this list in
#            the commit that adds it, for the reason the scanblob line below gives.
#   MOVED TO PUSH_SET 2026-12-30  route, which was the harness this list's rule was written for: it arrived with no
#            measured runtime at all, because it was written on a box with no kotlinc. It has one now - built and run on
#            kotlinc 17, PASS in 9 s: cases=41472 app=4320 engine=2736 fallback=34416 disabled=2304 runs=9 wrong=0. The
#            subject: where a detected run is spoken, asserted against the rule the modes mean. It lifts one function,
#            stubs its three inputs and sweeps 6 modes x 6 enabled sets x 4 app sets x 3 fallback pairs x 12 languages x
#            2 scripts. 9 s is LOCAL and stays labelled local until this commit's run writes its CI number here, which
#            is the comparison that matters: the seven figures above, field by field, against the same seven on a
#            runner. Its breaks (EV_NEG=hindi|noapp|disable) mutate the routing decision and each must fail by name;
#            they are not run on a push.
#   MOVED TO PUSH_SET 2026-12-30  inappvoices. It was held out because it had never run in CI, and holding it out was
#            the one thing that guaranteed it never would. The subject: the generation -> order -> stop contract -
#            InAppVoices.stop, InAppPlayer's stopped/markStopped and the service's orderOf - which no harness executed
#            at all, because eight harnesses declare their own stand-in carrying the real file's name. Four questions a
#            person with a Stop button asks (stop before start, stop with nothing playing, stop then next, two stops)
#            plus two service instances; 6 cases, 0.2 s of java, 6 s end to end on the box it was written on - a LOCAL
#            figure, and it stays labelled local here until the run this commit produces writes its first CI number
#            into this line. Its breaks (EV_NEG=allgens|nomax|noserial) mutate the contract and each must fail by name;
#            they are not run on a push.
#            IT DOES NOT NEED THE BUILD JOB'S 21: it lifts Kotlin source and compiles against no app bytecode, so the
#            push job's 17 builds and runs it. Held out, it was compiled by the compile job and run by nothing - the
#            orphan shape the set check below exists to prevent, one list entry away.
#   MOVED TO PUSH_SET 2026-12-30  downloadgate, after it was measured rather than assumed: built and run on kotlinc 17,
#            PASS in 7 s (cases=26 asked=2 direct=14 online=4 wrong=0). The subject: the mobile-data gate - whether a tap
#            asks before 60 MB goes out over mobile data, whether a yes is remembered, whether the 5 MB line is where the
#            app says it is, and whether the phone is really online. It lifts
#            download/downloadAnyway/dismissMetered/the marker, meteredWaiting (the one record every observer reads) and the
#            online answer from PiperVoices.kt, stubs the link (the platform's own metered answer) and start (the
#            transport), and sweeps 4 sizes x metered x marker, with a yes and a no after every question it raises. 7 s is
#            the LOCAL figure and stays labelled local until this commit's run writes its CI number here. Its breaks
#            (EV_NEG=noask|yesforgot|boundary|novalidated) mutate the gate and each must fail by name; they are not run on
#            a push. EV_NEG=silentask went on 2026-12-31 with the second record it broke: downloadStates was the
#            downloader's, it was deleted with the downloader, and meteredWaiting is now the only record there is - a break
#            there would fail every case for the wrong reason.
#   MOVED TO PUSH_SET 2026-12-30  stoppath, for the same reason inappvoices moves in the same commit: held out, it
#            had never run in CI and never could. The subject: the service's stop path - the generation onStop captures
#            under the lock, which engine it stops, and the order it hands that engine, which nothing executed before.
#            Four cases (native speaker with a Piper chunk queued ahead, an in-app speaker, nothing speaking, and the
#            next utterance arriving mid-stop); 4 cases, 0.2 s of java, 6 s end to end on the box it was written on -
#            a LOCAL figure, and it stays labelled local until this commit's run writes its first CI number here. Its
#            breaks (EV_NEG=fresh|every|noinapp) mutate the service and each must fail by name; they are not run on a
#            push. The speak path's two stop sites are NOT covered here and are named as owed in the harness.
#            IT DOES NOT NEED 21 either: it lifts the service's own source, not its bytecode.
#   MOVED TO PUSH_SET 2026-12-30  notices, measured the same way: built and run on kotlinc 17, PASS in 8 s
#            (cases=8 wrong=0). The subject: the download notice - what the phone shows while a voice downloads, and
#            that it goes away when the download ends however it ends, which is the one thing every failure path
#            shares. Nothing in tools/verify executed VoiceDownloadNotice.kt before this. Five cases over eight checks
#            (waiting, preparing, a percentage, an ending cancels once, the ticker only while a system download is in
#            flight). 8 s is LOCAL and stays labelled local until this commit's run writes its CI number here. Its
#            breaks (EV_NEG=stuck|always|nopreparing) mutate the notice logic and each must fail by name; they are not
#            run on a push.
#   added 2026-12-27  endsynth, 13 s at its default 1000 cases (200 rounds of each of its five), green: the answer
#            before the release in endSynthesis, over a real FileChannel, and the tail's own answer to a stopped
#            utterance. It is here in the commit that adds it for
#            the reason scanblob is - a harness no list names is compiled and never run. Measured on this box's
#            Temurin 17 with kotlinc 2.5.0 from tools/.cache; EV_NEG=releasefirst is the control and is not run here
#            (it takes ~10 s per failing case, because each one waits out the close that the wrong order never
#            lets land).
#   added 2026-12-25  scanblob, finding 42's own harness, and it is here in the commit that adds it because a
#            harness no list names is compiled and never run - the same shape as a check that cannot see its
#            subject. 8 s of work, and the CONDITIONS matter as much as the number: measured by hand on this
#            box's JDK 11 with -Xallow-pre-17-runtime-jdk passed explicitly (run.sh does not pass it; the
#            harness itself compiles and runs on 17 and 21, which is what harness-compile.yml and build.yml
#            use), with its eight DataStore jars already in tools/.cache - so on a clean runner add its jar
#            fetches. A runtime whose conditions are not written down becomes a wrong number later.
# Measured on a developer box, 2026-12-24. A harness that starts taking ten times longer still finishes inside
# the per-harness timeout; one that hangs fails instead of running the job out.
#
# WHAT IT COSTS, so nobody extends it by accident: these run for real - prefetch and voicenow compile the app's
# own Kotlin, persist fetches the Jetpack DataStore jars, and a harness that wanted models or an emulator would
# make this job depend on those. A harness joins the list when someone has measured it and written the number.
set -uo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$ROOT" || exit 2

# THE APP'S REAL CLASSPATH, FOR EVERY HARNESS THAT COMPILES APP CODE (2026-12-27). A harness that names third-party
# jars by hand compiles app code against a SMALLER classpath than the one the app really builds with, so every
# dependency the app takes breaks it with "unresolved reference" until somebody adds a jar by hand -- okio in piper was
# the third time in one day.
# SO THE HARNESSES PREFER THE FILE AND KEEP THEIR NAMED JARS AS THE FALLBACK. When tools/ci/app-classpath.sh check
# passes, EV_APP_CP is prepended to each harness's own -cp and anything the app resolves resolves here too. When it does
# not -- a person's box with no Gradle build, a runner that has never staged one, a set written for other library
# versions -- EV_APP_CP is empty, the named jars are exactly what they were, and every harness behaves as it did before
# this block existed. It is PREPENDED and never a replacement, because a harness's jars are not all app dependencies:
# onnxruntime's desktop jar and org.json stand in for what the phone already has.
#
# NOTHING HERE CAN PRODUCE IT: that needs Gradle, AGP and the Android SDK. tools/ci/app-classpath.sh stages what the
# "App compiles" job resolves, the harness jobs restore those jars from their own cache, and check is what decides
# whether the copy in hand belongs to THIS tree. It is loud on failure on purpose -- see that script's header -- because
# a run that fell back must not read as a run that used the real classpath.
EV_APP_CP=""
if bash tools/ci/app-classpath.sh check; then
  EV_APP_CP=$(bash tools/ci/app-classpath.sh value)
fi
export EV_APP_CP
# THE WHOLE LAYER RUNS, NOT TWO OF IT (2026-12-24). Until today this default was "persist voicenow": two of
# seventy-four harnesses executed their assertions on a push and the other seventy-two were only compiled, which
# made the harness layer a gate that reported a state it was not in. The list below is the measured one - every
# harness whose measured runtime is under 60 s, from the matrix taken on 0c382d67 (tools/verify's own run.sh as
# the unit, 63 harnesses, 891 s of work in total). A harness joins a list only when someone has measured it and
# written the number down, and EVERY harness is in exactly one of the three lists below or the run fails - the
# sentence that used to stand here said everything unnamed ran nightly, and eight harnesses proved it false: they
# were compiled on every push and run by nothing (2026-12-25).
#
#   push     every harness measured under 60 s (63) plus persist (40 s, measured earlier), playerstress (16 s),
#            segmenter (13 s) and (1 s) - about 16 minutes. Those three were "unmeasured" this morning;
#            they were measured on 2026-12-24 and the rule applied to them the moment there was a number.
#   nightly  the three that are genuinely slow, measured on 2026-12-24: fgquery 92 s, voicenow 100 s, piper more
#            than 140 s and not yet measured to the end (see the timeout note below).
#   retired  playtrace, removed 2026-12-24 in fdd432c8 with its reason written down. It stayed in this list after
#            its directory went, so a push run failed with "no tools/verify/playtrace/run.sh" - a red for a reason
#            that is not the app, which is the whole class this list exists to avoid. A retired harness leaves the
#            set in the same commit that removes it; this one did not, and the run found it.
#   NIGHTLY  ortreduced, moved here 2026-12-24 by main's call rather than left out: it BUILDS ONNX RUNTIME FROM
#            SOURCE with the Android NDK's own cmake, which this job does not install - so on a clean runner it fails
#            on its own prerequisite line and reads as a red about the app. It is not a slow harness, it is a bigger
#            job: the nightly is the set that may take an hour and is allowed to install what it needs, so it runs
#            there with the NDK available rather than being dropped. If the nightly's own job does not install the
#            NDK, that step goes in that workflow, not in this list.
#   retired 2026-12-26  oldnew and corebytes: both compared the C++ core with the Kotlin port by LINKING the
#            core, and the core's bodies are the next thing to go. Their proof is kept, not dropped: oldnew's
#            104,640 answers are the corpus oldnewreplay reads (differ 2848, onlyOldLog 10360, cutOnly 256,
#            emojiOnly 144, all pinned in tools/ci/harness-baselines.tsv under oldnewreplay's own rows), and
#            corebytes' byte-identity cross product is measured by tools/pgo, which is why the two extra.txt
#            corpus files moved to tools/verify/corpus rather than going with the directories - pgo and
#            cld2tables read them and neither is being retired.
#   retired 2026-12-26  warmtables and fuzzcore: both measured the C++ core itself - warmtables the page
#            residency of the detector's tables after the populate, fuzzcore random text through the core's
#            own entry points - and neither has a subject once the bodies go. What warmtables was for is now
#            measured on the side that ships: the Kotlin tables are static data in the APK, and coldstart and
#            latency measure the work a read does before the first word. What fuzzcore found (HotSpot's
#            NewStringUTF misreading 4-byte UTF-8 that ART reads) is kept in CLAUDE.md and pinned by
#            oldnewreplay's F1 decision and its 115,104 recorded comparisons.
#   retired 2026-12-26  replay, BUT NOT ITS CORPUS: replay compiled the C++ core, drove it over a corpus and
#            compared the answers with the recording it had made - so its two sides are the C++ and a recording
#            of the C++, and the C++ is going. What survives is what two live harnesses read: corpus/replay.corpus
#            (1,806 recorded cases) and stub/RecordedCld2.kt are portreplay's reference, and they stay exactly where
#            they are. The directory keeps those two and nothing else.
#   retired 2026-12-26  readers: it compared HEAD's processDirect answer readers with the working tree's,
#            over oldnew's 54,000 real core answers, and it got those answers by RUNNING oldnew. Both sides of
#            that comparison are the port now - oldnew's C++ is being deleted - so there is nothing left for it
#            to compare. Its subject was the reader layer of the core, which the Kotlin port replaced, and
#            portreplay covers the same functions against a recording that outlives the C++.
#   retired 2026-12-28  selfcheck: its only subject was DetectorChecks.kt, the three checks the app used to show on a
#            screen, and both halves measured that one file: the checks run against the recorded detector, and the pinned
#            constants re-derived from the records they came from. The owner had the checks removed on 2026-12-28 (the
#            Advanced tab's row, its screen, then the checks themselves), so there is nothing left to check. Its PUSH_SET
#            name went with the directory; the recording it shared with portreplay stays for portreplay.
#   re-pointed 2026-12-26  speechtext, 26 s here, green: its subject is the app's KOTLIN chunker now
#            (MixChunker.kt compiled by kotlinc and run on a JVM) instead of a slice of tts_engine_core.cpp, so
#            it is no longer one of the harnesses holding the C++ alive. The 26 s includes eSpeak NG's own build
#            and the kotlinc pass, which keeps it inside the 60 s line this set is drawn at. Its reference is
#            eSpeak NG, pinned in tools/ci/espeak.sh and asserted against the checkout at run time: a pin that is
#            missing, or a source tree at a different commit, FAILS the run rather than measuring nothing. Its
#            negatives are EV_NEG=expect (an expected IPA altered) and EV_NEG=langs (the chunker's own language
#            assignment broken), and both must fail by name.
#   WHAT HELD_OUT MEANS, MEASURED 2026-12-30 (and the sentence that stood here was false): NOT "the set that runs on
#            the build job's JDK 21". build.yml's build job runs three harnesses NAMED IN THE STEP ITSELF - allscripts,
#            autottslog, oldnewreplay, the same three harness-compile.sh calls JDK21_SET - and no CI job runs any other
#            name in this list. A name in here is compiled on 17 by the compile job and RUN BY NOBODY, which is the
#            orphan shape the set check below refuses when a harness is in no list at all: one list entry away, and
#            silent. So this list is a queue, and its direction of travel is into PUSH_SET with a first CI number
#            written beside the entry.
#            THE THREE THAT NEED 21 STAY: the push and compile jobs stay on 17 deliberately - unicode2's reference is
#            pinned to Temurin 17 and Java 17 carries Unicode 13 where 21 carries 15, so a blanket move to 21 would red
#            every JDK-derived reference in the tree for a reason that is not a defect - and a harness that needs
#            Locale.of (the API 36 factory) cannot build on 17 at all. Being in this list is a statement about which
#            job can build the harness, and never a statement that some job runs it.
#
#   held out allscripts, with its reason (2026-12-26): its re-point made it compile the app's IsoCodes.kt,
#            which calls Locale.of - the API 36 path - so the compile and push jobs' 17 cannot build it
#            ("IsoCodes.kt: unresolved reference 'of'", run on 506e8c7). Same floor as autottslog and
#            oldnewreplay, same job: build.yml's build job, JDK 21.
#   held out autottslog, with its reason (2026-12-26): same floor as oldnewreplay below. It needs a
#            JDK 19 OR NEWER (the port's IsoCodes.kt calls Locale.of, the API 36 path, which a 17 cannot
#            compile) and CLD2 cloned into app/src/main/cpp/cld2_src, because it builds the real detector.
#            On this job it would exit 2 for a toolchain it does not have and read as a red about the app.
#            It is NOT unrun: build.yml's build job runs it on the JDK 21 that job sets up, after its own
#            CLD2 clone, in the step right after oldnewreplay's.
#   held out oldnewreplay, with its reason (2026-12-26): it needs a JDK 19 OR NEWER and this workflow's
#            jobs are on 17. It compiles the app's own IsoCodes.kt, which calls Locale.of - the API 36
#            path - and a 17 cannot compile that, so on a clean runner the harness stops with "no JDK 19
#            or newer found" and reads as a red about the app. It is NOT unrun: build.yml's build job
#            runs it on the JDK 21 that job already sets up, after the CLD2 clone it needs. That is the
#            same shape as registernatives below - held out of the job that cannot build it, named here,
#            and run by the job that can.
#   held out registernatives, with its reason (2026-12-24): it reads the app's COMPILED classes from
#            app/build/intermediates and its native libeasyvoice.so, and its own header says what that means - "only a
#            Gradle build makes them; build.yml's gate does that". This job builds no app, so on a runner it exits 2
#            with "no compiled EasyVoiceTtsService.class" and reads as a red about the app. It is NOT skipped here:
#            it belongs where the building happens, and its own script names build.yml as that place. Wiring it into
#            build.yml is the integrator's file, so it is recorded here and asked for rather than done.
#   prefetch, and its 25 was never a defect (2026-12-25). The harness exited 1 on ANY difference between the two
#            orders, and the differences it was counting are the prefetch change working: the old order speaks a chunk
#            in the locale the engine already had (3 of them), and the new order lets a pooled engine go after the
#            sentence where the old one kept hold of it (22). Both are counted apart now, per difference, and the only
#            figure left in its verdict is `differ`, which must be 0. Measured 29 s at its own default (200000 seeds,
#            400000 cases - every case runs in both logging modes, so a case count is twice a seed count).
#   found 2026-12-25: callbackid, enginepool, fgswitch, keybytes, pipersplitload, restore, stopexec and voicepromote
#            were in NO list - eight harnesses, compiled on every push by tools/ci/harness-compile.sh and executed by
#            nothing, with no line anywhere saying so. Measured on a one-core box, green: callbackid 6 s, stopexec
#            7 s, keybytes 7 s, pipersplitload 8 s, voicepromote 9 s, fgswitch 49 s (push), restore 68 s (nightly,
#            over the 60 s line). enginepool did not finish in 100 s and is not measured to the end, so it is held
#            out until it is: a list entry without a number is what this file refuses. MEASURED 2026-12-25 on one core,
#            alone: 91 s, PASS - so it is a slow harness, not a bigger job, and it belongs in the nightly.
#   added 2026-12-25  setters, 20 s, green: the four settings setters, C++ half then the Kotlin port against
#            it (8 cases, 293 lines, 0 differing). It was in NO list for the minutes between its arrival and
#            this line, and the run said so: "tools/verify/setters/run.sh is in no list ... so no job runs it".
#            It joins on its own measurement, like every other entry here.
#   NOT RUN ttslatency, and it is out of both lists on purpose: it needs a real device or an emulator (its run.sh
#            exits 2 with "no device: connect a phone (adb devices) or boot an emulator"), and a runner has
#            neither. In NIGHTLY_SET it made the nightly exit 2 every night and mail a red that measured nothing,
#            and a red a person cannot act on is how the mail stops being read. It belongs to a DEVICE JOB - a
#            workflow with an emulator action or a self-hosted phone - and it is named here so it is not silently
#            orphaned. A skip that prints green would be worse than either list: it would claim coverage.
#   elsewhere voicecatalogue has its own workflow (it talks to the Hub for 193 files); registernatives and ttslatency
#            are here for the same reason, each named above with the job that runs it.
#   added 2026-12-25  logger, 11 s, green: the restored log switch, 22 checks on behaviour - no file when
#            off, rotation at the cap, header first in every part, oldest-first Share, Copy's last-part
#            line, Clear, shape() never carrying the words. It was in NO list before this commit, so its
#            eleven seconds of assertions ran only when someone remembered to run them by hand - and it
#            printed no HARNESS VERDICT line either, so the one job that could have run it called it red.
# streamclock RUNS IN TWO PLACES ON PURPOSE (2026-12-29), and the two places check different things: build.yml
# fails on a non-zero exit and so gates the artifact it just built, while this job holds the harness to a
# HARNESS VERDICT line and a counted figure - which is the check that catches a harness landing with assertions
# that never run. Do not "fix" the double run by moving the name to HELD_OUT: that keeps the exit code and loses
# the verdict enforcement, which is the half that was missing.
#   added 2026-12-29  readymarker, 12 s here, green: the eSpeak language marker as its two threads see it. ready()
#            reads it from the fetch half on Dispatchers.IO while compileLanguage publishes it on eSpeak NG's
#            thread, and the write was File.writeText - which truncates before it writes - so a read landing in
#            that window saw a short or empty marker and fetched the language again. The harness drives the app's
#            own ready(), writeReadyMarker(), publish() and compileLanguage() with a real reader thread against a
#            real file: 208 looks at the marker's length, 160 of them while a write was in flight, and no short or
#            empty one. EV_NEG=inplace puts File.writeText back and the same case goes red - 36681 short and
#            22473 empty looks out of 59344, with the lengths it saw printed beside it - which is gate two's
#            control. It is here in the commit that adds it, for the reason scanblob's line gives: a harness no
#            list names is compiled and never run.
#   added 2026-12-28  scriptroute, 18 s, green: a Latin run inside a Chinese sentence is spoken in auto, Google and
#            none, measured on the sound -- the pinyin voice drops the word (0 tokens, droppedLatin = 6) and the
#            routed English voice makes it audible. Two controls, both red as they must be: EV_NEG=drop (the run
#            answered by nothing) and EV_NEG=mergeipa (eSpeak's IPA merged into the pinyin voice, which has no such
#            symbol). It fetches two voices from our own catalogue into tools/.cache, as hebrewlatin does.
PUSH_SET="allscripts approute audioemit audiofocus awaitlang callbackid chars chunkiso3 cld2tables coldstart datespeak downloadgate endsynth enginefinder enginetest enginewait espeakunpack familyselect fgswitch googleinit googlepick hebrew hebrewlatin inappplayer inappvoices invert isocache japanese keybytes knownengines knownvoice langcodes langnames langstore langview latency localespans logger modekeep modelfmt namesearch normalizer notices persist phoneroute piperfiles pipersplitload playerstress portreplay prefetch readymarker rebuild runjoin runlang route scanblob scanmemory scanmerge scansched scanyield scriptfamily scriptroute segmenter sender setters settingsread sortkeys speakpipe speechtext stopexec stoppath streamclock streamsched toiso3 uilists unicode unicode2 usageaccess voicelist voicepromote voicerows writequeue"
NIGHTLY_SET="enginepool fgquery ortreduced piper restore voicenow"
# WHO RUNS EACH NAME LEFT IN THIS LIST, MEASURED 2026-12-30 - because a name in a list is not a job, and for months this
# list read as if every name in it ran somewhere. Nothing below is a claim; each line names the file and the step that
# runs it, and the two that say "nothing" say why:
#   allscripts, autottslog, oldnewreplay   build.yml, "The harnesses that need this job's JDK 21" (the same three
#                                          harness-compile.sh calls JDK21_SET). They need 21 for IsoCodes.kt's
#                                          Locale.of; that is a real home and green there means green.
#   registernatives                        build.yml, the JNI step after the Gradle build - it reads the app's own
#                                          compiled classes from app/build/intermediates, so it can only run where the
#                                          app has just been built. Real home.
#   voicecatalogue                         voice-catalogue.yml, its own workflow: it walks 193 catalogue entries
#                                          against huggingface.co (sizes and sha256), so it is network-bound and over a
#                                          minute - a third-party site on the critical path of every push is the wrong
#                                          place for it, and a job of its own is the right one. Real home.
#   ttslatency                             NOTHING. It needs a phone or an emulator (its run.sh exits 2 with "no device:
#                                          connect a phone (adb devices) or boot an emulator"), and a runner has neither.
#                                          OWED, on the record with what would close it: a device job - a self-hosted
#                                          phone or an emulator action - running on-device.sh against a named handset,
#                                          recording what it measures (the first-audio latency the app actually delivers).
#   icuwords                               NOTHING, and it is broken rather than homeless: it builds on 17 and its
#                                          run.sh exits 1 with no output at all. Being fixed; see the entry below.
HELD_OUT="allscripts autottslog detectsplit icuwords oldnewreplay registernatives ttslatency voicecatalogue"
# icuwords IS HELD OUT FOR A REASON THAT IS A DEFECT, NOT A TOOLCHAIN (measured 2026-12-30, kotlinc 17): it BUILDS -
# its Driver.kt compiles against tools/.cache/icu4j.jar with no errors - and then its run.sh exits 1 with NO OUTPUT
# AT ALL. No verdict line, no error, no name: a harness that fails silently is the same fault as a check that cannot
# fail, one layer down, and it is being fixed rather than described. It was in no list at all once before
# (2026-12-27), which is why the entry stays here while the defect is open. TO MOVE IT INTO PUSH_SET: it needs to
# print why it stopped, a HARNESS VERDICT line with figures, and a baseline row if it can legitimately FAIL.
case "${EV_HARNESS_SET:-push}" in
  nightly) LIST=${EV_HARNESS_LIST:-$NIGHTLY_SET} ;;
  *)       LIST=${EV_HARNESS_LIST:-$PUSH_SET} ;;
esac

# A HARNESS IN NO LIST IS COMPILED ON EVERY PUSH AND RUN BY NOTHING (2026-12-25). Eight of them were, and nothing
# said so: tools/ci/harness-compile.sh builds every run.sh it finds, so the layer looked complete while those eight
# assertions had never executed on a runner. The sets are therefore checked against the tree in BOTH directions,
# structurally, before a single harness runs - so the harness added tomorrow cannot be orphaned by forgetting a
# list, and a name left behind by a retired directory is a set error rather than a red about the app.
setfails=()
for r in tools/verify/*/run.sh; do
  h=$(basename "$(dirname "$r")")
  case " $PUSH_SET $NIGHTLY_SET $HELD_OUT " in
    *" $h "*) ;;
    *) setfails+=("tools/verify/$h/run.sh is in no list: not in PUSH_SET, NIGHTLY_SET or HELD_OUT, so no job runs it") ;;
  esac
done
for h in $PUSH_SET $NIGHTLY_SET $HELD_OUT; do
  [ -f "tools/verify/$h/run.sh" ] || setfails+=("$h is named in a list but tools/verify/$h/run.sh does not exist")
done
# THE VERDICT EXEMPTIONS ARE READ HERE, ONCE (2026-12-25). A push-list harness that exits 0 without a HARNESS VERDICT line
# is a red named "no verdict" - a green that cannot state a figure and a green that measured nothing read the same on an
# annotation. The exception list is a migration queue (tools/ci/harness-verdict-exemptions.tsv): every entry is a harness
# that should eventually state its own verdict, and an entry naming a harness that no longer exists is a red too, because
# a list nobody prunes is a list that only looks like it has a direction.
EXEMPT_FILE=tools/ci/harness-verdict-exemptions.tsv
exempt_shape() {  # exempt_shape <harness> -> the shape letter, or nothing
  [ -f "$EXEMPT_FILE" ] || return 0
  awk -F'\t' -v h="$1" '$1 == h { print $2; exit }' "$EXEMPT_FILE"
}
if [ -f "$EXEMPT_FILE" ]; then
  while IFS=$'\t' read -r h shape rest; do
    case "$h" in ''|'#'*) continue ;; esac
    [ -f "tools/verify/$h/run.sh" ] || setfails+=("$h is exempt from the verdict line but tools/verify/$h/run.sh does not exist")
  done < "$EXEMPT_FILE"
fi
if [ ${#setfails[@]} -ne 0 ]; then
  echo "FAIL set   the harness lists and the tree disagree"
  for f in "${setfails[@]}"; do echo "           $f"; done
fi
# THE TIMEOUT IS UNTESTED FOR ONE HARNESS AND THAT IS SAID HERE RATHER THAN ASSUMED (2026-12-24). fgquery (92 s)
# and voicenow (100 s) are well inside it. piper's own runtime is NOT known: sections 1-2 take it past 140 s here,
# and section 3 (the streaming split, seven voices, one of them a 63 MB model) could not be finished on the box
# this was measured on - it was killed for memory at 2 GB, which a runner does not have. So 1200 s is a figure
# nobody has read off a completed run of piper; when a nightly first runs it to the end, replace this sentence
# with the number.
TIMEOUT=${EV_RUN_TIMEOUT:-1200}
fail=0
ran=0
fails=()
total_harness_seconds=0
slow=()
# THE SET ERRORS ARE REDS OF THIS RUN (2026-12-25): they land in the list the exit status is read from, so a harness
# in no list cannot be a line in a log above a green summary.
[ ${#setfails[@]} -eq 0 ] || for f in "${setfails[@]}"; do fails+=("SET: $f"); done
known=()
# A KNOWN STATE IS A NUMBER THAT CAN MOVE (2026-12-24, main's call, option (b) over holding harnesses out).
# Four harnesses on this list are red for states no commit closes: speakpipe reports every difference between the
# two arms as FAIL and the differences that remain are a product question being read, oldnew counts differences
# nobody has triaged, inapplayer's four reds are documented, audioemit's controls disagree between a developer box
# and a runner. Holding them out (the prefetch precedent) loses the signal; a recorded baseline keeps it and turns
# "red" into "these numbers, today". FOUR CONDITIONS, because a baseline is the most abusable thing in this file:
#   1. per FIGURE, not per harness - speakpipe's verdict is eight numbers and "speakpipe may be red" would let any
#      of the eight move freely;
#   2. a baseline change is its own commit with the reason in the message, and this job prints which baseline
#      commit it compared against, so a number edited in the same commit as the code it excuses is visible;
#   3. it only moves DOWN without a justification - an improvement lowers the baseline, so a regression back to the
#      old number is red, and a baseline that is only ever raised is a red that gets quieter over time;
#   3b. every row states its own DIRECTION - up for a quality figure (a rise is red), down for a coverage figure (a
#      fall is red), exact for a number that must not move. There is no default (2026-12-25): a row without one is a
#      red that says so, because the one-way reading this replaced was itself a default nobody had written down;
#   4. every line names what would bring the figure to zero and who owns it. If the answer is "nobody" the harness
#      belongs in the held-out list instead, because then it is not a known state, it is an abandoned one.
BASELINES=tools/ci/harness-baselines.tsv
baseline_for() {  # baseline_for <harness> <figure> -> "direction<TAB>value", or nothing
  [ -f "$BASELINES" ] || return 0
  awk -F'\t' -v h="$1" -v f="$2" '$1 == h && $2 == f { print $3 "\t" $4; exit }' "$BASELINES"
}
# known_state <harness> <verdict line>: 0 when EVERY figure the verdict states is at or under its recorded
# baseline, and 1 otherwise - which includes a figure with no baseline at all, because a new number appearing is
# not a known state even when it is small. Sets MOVED to say which figure decided it.
known_state() {
  local h=$1 line=$2 rest name figs kv f v b dir row
  MOVED=""
  [ -f "$BASELINES" ] || { MOVED="no $BASELINES"; return 1; }
  case "$line" in
    "HARNESS VERDICT: FAIL "*) rest=${line#HARNESS VERDICT: FAIL } ;;
    *) MOVED="its verdict line is not a FAIL it can be compared"; return 1 ;;
  esac
  name=${rest%% *}
  [ "$name" = "$h" ] || { MOVED="it names itself $name, not $h"; return 1; }
  figs=${rest#* }
  [ "$figs" != "$rest" ] || { MOVED="its verdict states no figures"; return 1; }
  # A RUN MUST NOT HIDE A RED IT FOUND (2026-12-29, 0151). This loop used to return on the FIRST figure that was out of
  # bounds, so a verdict with two of them named one: on run 52576090480 speakpipe was over on differ 8796/650 AND on
  # newLonger 9008/8990, and the annotation named differ only - the second reason was in the log and nowhere a reader
  # looks. Every bound violation is collected now and the sentence carries all of them. The structural cases above
  # (no baseline, not a number, a row with no direction) still return at once: continuing past those would be
  # reporting on a comparison that cannot be made. A single offender reads exactly as it did before.
  local moved=""
  for kv in $figs; do
    f=${kv%%=*}; v=${kv#*=}
    case "$v" in ''|*[!0-9]*) MOVED="$f is not a number ($v)"; return 1 ;; esac
    row=$(baseline_for "$h" "$f")
    if [ -z "$row" ]; then MOVED="$f has no baseline"; return 1; fi
    # A ROW'S DIRECTION DECIDES WHICH WAY IS RED (2026-12-25). This was one-way - above the row was red, at or under was
    # known - which catches a harness that grew and cannot catch one that stopped measuring: a coverage figure that falls
    # read as a known state. So every row states its own direction and there is NO DEFAULT; a row without one is a red
    # with a sentence, because a default is how the one-way reading got in.
    dir=${row%%$'\t'*}; b=${row##*$'\t'}
    case "$dir" in
      up)    [ "$v" -le "$b" ] || moved="${moved:+$moved; }$f is $v, above its baseline $b, and this is a quality figure that may only fall" ;;
      down)  [ "$v" -ge "$b" ] || moved="${moved:+$moved; }$f is $v, below its baseline $b, and this is a coverage figure that may not fall" ;;
      exact) [ "$v" -eq "$b" ] || moved="${moved:+$moved; }$f is $v, and its row is exactly $b" ;;
      *)     MOVED="$f's row states no direction ('$dir'), so nothing about it can be read"; return 1 ;;
    esac
  done
  [ -z "$moved" ] || { MOVED="$moved"; return 1; }
  return 0
}
# THE LIST IS PART OF THE RECORD (2026-12-24). A green run that does not say what it ran is a green that could
# be one harness or ten, and the next person extending the list has nothing to go on. So the SET it took, the
# COUNT it is about to run, the list itself and the per-harness timeout are printed whether it passes or fails.
started_all=$SECONDS
set_names=$(printf '%s\n' $LIST | grep -c . )
echo "harness run: set=${EV_HARNESS_SET:-push} count=${set_names} timeout=${TIMEOUT}s"
echo "harness list: $LIST"
if [ -f "$BASELINES" ]; then
  # CONDITION 2: the number that is allowed today, and the commit that allowed it. A baseline edited in the same
  # commit as the code it excuses reads as one change and hides itself; this line makes the two commits visible
  # side by side in the job's own output.
  echo "baselines: $BASELINES at $(git log -1 --format=%h -- "$BASELINES" 2>/dev/null || echo 'not in git')"
else
  echo "baselines: none ($BASELINES is absent - every red is a red)"
fi

# DID IT RUN AT ALL (2026-12-24). A harness that cannot build its own tools has NOT failed an assertion, and the
# two must not read the same: on the first full run a bootstrap miss reported as "FAIL run" would teach everyone
# that the gate is broken, which is how a gate stops being read. Checked once, before anything runs, because the
# cause is shared by every harness in the list.
KOTLINC_BIN=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
if [ ! -x "$KOTLINC_BIN" ]; then
  msg="the harnesses' own tools are not installed: $KOTLINC_BIN is missing (run tools/bootstrap.sh --harness-tools). Nothing ran; this is not a harness failure."
  echo "NOT RUN: $msg" >&2
  if [ -n "${GITHUB_ACTIONS:-}" ]; then echo "::error title=harness run: nothing ran::$msg"; fi
  exit 2
fi
for h in $LIST; do
  r="tools/verify/$h/run.sh"
  if [ ! -f "$r" ]; then
    fail=1; fails+=("$h: no tools/verify/$h/run.sh")
    echo "FAIL missing  $h (no $r)"
    continue
  fi
  ran=$((ran + 1))
  started=$SECONDS
  timedout=0
  if out=$(timeout "$TIMEOUT" bash "$r" 2>&1); then
    # NO VERDICT LINE IS A RED, NOT A GREEN (2026-12-25). The exit code says the harness was happy; the verdict line is
    # what makes the number quotable and baselinable, and a harness that cannot state one reports the same thing whether
    # it measured or not. The exemption file above is the migration queue for the ones that cannot yet.
    if ! printf '%s\n' "$out" | grep -q '^HARNESS VERDICT:'; then
      if shape=$(exempt_shape "$h") && [ -n "$shape" ]; then
        echo "ok           $h in $((SECONDS - started))s: (no verdict line; exempt, shape $shape)"
      else
        fails+=("$h: exited 0 without a HARNESS VERDICT line, so nothing it measured can be quoted or held to a figure")
        echo "FAIL verdict $h after $((SECONDS - started))s: no HARNESS VERDICT line and no exemption"
      fi
    else
    echo "ok           $h in $((SECONDS - started))s: $(printf '%s\n' "$out" | tail -1)"
    fi
  else
    code=$?
    # NOT `fail=1` HERE (2026-12-24). The flag used to be set the moment the harness exited non-zero, BEFORE its own
    # verdict was read - so a harness at its recorded baseline was reported "known" and still failed the job, which
    # is the worst of both: the state is visible and the gate is red anyway. The list of failures is what decides
    # now, and it is appended only where a failure is actually decided.
    if [ "$code" -eq 124 ]; then
      timedout=1
      fails+=("$h: did not finish inside ${TIMEOUT}s")
      echo "FAIL timeout $h (${TIMEOUT}s)"
    else
      # THE HARNESS'S OWN VERDICT LINE, NOT THE FIRST LINE THAT HAPPENS TO SAY FAIL (2026-12-24). A harness with a
      # negative control prints FAIL lines on a GREEN run - that is the control proving itself - and quoting the
      # first one told a reader nothing: audioemit's annotation read "negative declare16000 failed as it must:" as
      # though that were the failure. So a harness states its own verdict on one line, prefixed HARNESS VERDICT:,
      # and this quotes that line. A harness that fails without one is reported as having said nothing, which is
      # itself the finding rather than a guess from its text.
      why=$(printf '%s\n' "$out" | grep -m1 '^HARNESS VERDICT:' || true)
      if [ -z "$why" ]; then
        # A HARNESS THAT DIES STILL SAYS WHY (2026-12-24). "It printed no verdict" is a finding, but on its own it
        # is the END of the finding, and the crash text that would explain it sits in the job log, which nobody can
        # read without a token. So quote the harness's own last words and its exit status, and label them as its
        # last line rather than as its verdict: the distinction above stays visible, and a reader gets the reason.
        # piper's first nightly red read "printed no HARNESS VERDICT line" while the cause was in the output the
        # whole time - the same shape as a check that fails without naming what it checked.
        last=$(printf '%s\n' "$out" | grep -v '^[[:space:]]*$' | tail -1 | tr -d '\r')
        why="(no HARNESS VERDICT line; exit $code; its last line: ${last:-(nothing)})"
      fi
      # DID NOT RUN IS NOT DID NOT PASS (2026-12-24), DECIDED BY MECHANISM RATHER THAN BY WORDS. This first
      # classified by grepping the output for "did not compile" and friends, which is the same defect as every
      # source check we removed today: a genuine assertion failure that mentions a missing file would have been
      # reported as infrastructure, and a build failure that words itself differently as a real red. So ask the
      # question directly - every run.sh already stops after its build under EV_COMPILE_ONLY=1, which is exactly
      # what the compile job uses. Build fails: nothing was measured. Build passes and the run still fails: the
      # assertion failed. It costs nothing on a green run because it only runs when something is already red, and
      # its result goes into the annotation so the label is evidence rather than a verdict.
      # AT ITS RECORDED BASELINE IS NOT GREEN AND IS NOT HIDDEN: it is named on its own line with the numbers, it
      # is counted in the summary, and it is repeated in the annotation. What it stops doing is mailing a red for a
      # state no commit closes - which is how a red stops being read (this file's own words, about prefetch).
      if known_state "$h" "$why"; then
        known+=("$h: at its recorded baseline ($why)")
        echo "known        $h after $((SECONDS - started))s: $why"
        continue
      fi
      # A figure that moved is a red, and the annotation says WHICH figure and by how much, because "speakpipe
      # failed" over eight numbers is the same as saying nothing.
      [ -n "$MOVED" ] && why="$why [not a known state: $MOVED]"
      # THE HARNESS'S OWN CASE NAMES GO IN THE ANNOTATION TOO (2026-12-25). A verdict that says how many failed and not
      # which is the thing this layer exists to end, and the names are on a line of their own because they are not a number
      # a baseline can hold - audioemit prints "HARNESS CASES: audioemit api31: tone22050,vowel22050" for each API that
      # failed. Appended AFTER the baseline comparison, so it never reaches the figure parser above.
      cases=$(printf '%s\n' "$out" | grep -m1 '^HARNESS CASES:' || true)
      [ -z "$cases" ] || why="$why | $cases"
      build_out=$(EV_COMPILE_ONLY=1 timeout "$TIMEOUT" bash "$r" 2>&1)
      build_rc=$?
      # DID NOT RUN IS A RED, AND THAT IS DELIBERATE (2026-12-26). A harness whose own build failed appends to
      # fails exactly like an assertion failure: it does not get a "skipped" state, it is not counted apart from
      # the reds, and it does not leave the summary. The temptation to change that is real and comes from a decent
      # instinct - the harness measured nothing, so "skipping" it looks more honest than calling it red. It is not.
      # A harness that stops compiling has STOPPED COVERING its subject, and a gate that reports that as a skip
      # goes green while a whole file is unmeasured. speakpipe on cad8dde (2026-12-26) is the worked example: one
      # new class field in the service and its own build failed, so 326 checks became 325 measured and the 326th
      # was the entire harness. A missing verdict is a red. The piper report job's "0 API level(s) reported, 1
      # expected: a missing artifact is a missing verdict, not a pass" is the same rule on the other side of the
      # gate, and the two must not drift apart.
      if [ "$build_rc" -ne 0 ]; then
        # THE CAUSE, NOT THE INSTRUMENT (2026-12-27). This line used to append `$why`, which for a harness that never
        # measured anything is the BASELINE reader's verdict - "cases has no baseline" - so the annotation named a
        # missing row instead of the compile error that produced it, one layer along from UNCLASSIFIED. The build's own
        # line is the cause, and it is the only thing a person reading the annotation can act on; the harness's verdict
        # line is still in the log for anyone who wants the instrument.
        cause=$(printf '%s\n' "$build_out" | grep -m1 -E 'error:|^e: |cannot|not compile|FAIL' || true)
        fails+=("$h: DID NOT RUN (its own build failed, so nothing was measured): ${cause:-its build printed no error line; the last lines are in the log}")
        echo "NOT RUN      $h after $((SECONDS - started))s: its build failed"
        printf '%s\n' "$build_out" | tail -5
      else
        fails+=("$h: FAILED (assertion; it built, then failed): $why")
        echo "FAIL run     $h after $((SECONDS - started))s"
      fi
      printf '%s\n' "$out" | tail -20
    fi
  fi
  # WHERE THE TIME WENT, RECORDED FOR EVERY HARNESS (2026-12-25). The runner always knew each harness's duration - it
  # prints it on every line - but the only surface anyone can read is the annotation, and the annotation carried the
  # summary alone. A 43-minute run against a 16-minute measurement was therefore undiagnosable without a log token.
  dur=$((SECONDS - started))
  total_harness_seconds=$((total_harness_seconds + dur))
  if [ "$dur" -ge 60 ] || [ "$timedout" -eq 1 ]; then
    slow+=("$h ${dur}s$([ "$timedout" -eq 1 ] && echo ' (TIMEOUT)')")
  fi
done
# THE NEGATIVES THAT MUST FAIL, RUN ON EVERY PUSH (2026-12-28, main's call). A negative control is what shows a harness
# can still catch the thing it is for. langstore's two - noinvalidate and noversion - were named in its own header and
# run by nothing: a negative that never runs rots, and the gate would go green over a harness that had stopped
# measuring. Each costs about 25 s, which is why they sat on demand; three is under a minute and a half, and that is
# cheaper than a harness nobody can vouch for.
#
# A NEGATIVE IS GOOD WHEN IT FAILS AND SAYS SO, and the exit status alone cannot tell that. A break that did not apply
# - gen.py's own assert, or portdrop's "changed nothing" - also exits non-zero and would read as a healthy negative. So
# the test is the harness's verdict line: it must have run far enough to print HARNESS VERDICT: FAIL.
# endsynth's two joined the set on 2026-12-29 (main's call, after ten runs each at 11fa16f). endsynth is in
# PUSH_SET, so a green there is read as evidence - and its own header said releasefirst "is the control and is not run
# here", which left that green proving the harness passes and nothing about whether it can fail. Measured here:
# releasefirst 9 s, tailmute 10 s.
#
# THE RELEASEFIRST COUNT MOVES BETWEEN RUNS, AND THAT IS THE RACE RATHER THAN FLAKINESS. OBSERVED, AND NOT A BOUND:
# fails= read 1936-1964 and wrong= 388-394 over the ten runs measured at 11fa16f, 1992/404 on run 52464571512 at
# 31f027d, and 1984/402 on run 52464715065 at d9335dd - every one of them FAIL, because the close landing under an
# answer is a real race and each run samples a different schedule. DO NOT TURN THAT RANGE INTO A BOUND: the next two
# runs sat outside the ten-run range with nothing changed, and a bound drawn around a sampled count is exceeded by the
# next sample - which is how a control gets "fixed" by widening it until it can never go red. tailmute is exact -
# 600/1000/200, every run so far. WHAT THIS GATE READS IS THE VERDICT AND NEVER THE COUNT, so a moving count cannot
# drift the control green; for a run to pass, the harness would have to catch none of a race it caught 402 times,
# which would mean the case had stopped running. SO IF A RUN EVER COMES BACK PASS, that is a finding to report, not a
# flake to retry.
# speakpipe:heldwait IS HERE BECAUSE THE CONTROL THAT PROVED THE heldNew NARROWING COULD FAIL WAS ITSELF NEVER RUN
# (2026-12-31). 0208 narrowed heldNew to a delay a stop landed inside, and put EV_NEG=heldwait back to the old counting
# so the narrowing could be shown able to fail - but nothing in this list ran it, so the proof lived in a person's
# terminal. That is the fourth time this week the thing doing the judging sat outside the thing being judged.
# audiofocus's two joined on 2026-12-31 (main's call), because their proof lived in a message rather than in the gate:
# `notresumed` and `notresaid` are counted over random histories on a fact the lift records, and EV_NEG=nospeech
# (notresaid=539) and EV_NEG=noresume (notresumed=466) are what show each can go red. A counter proved once by hand and
# never again is the thing this list exists to stop. Measured here: 9 s each, 18 s for the pair.
NEGATIVES=${EV_HARNESS_NEGATIVES:-"langstore:portdrop langstore:noinvalidate langstore:noversion endsynth:releasefirst endsynth:tailmute speakpipe:heldwait audiofocus:nospeech audiofocus:noresume"}
for spec in $NEGATIVES; do
  nh=${spec%%:*}
  nn=${spec#*:}
  nr="tools/verify/$nh/run.sh"
  if [ ! -f "$nr" ]; then
    fails+=("$nh EV_NEG=$nn: no $nr")
    echo "FAIL negative $nh EV_NEG=$nn: no $nr"
    continue
  fi
  started=$SECONDS
  if nout=$(EV_NEG=$nn timeout "$TIMEOUT" bash "$nr" 2>&1); then
    fails+=("$nh EV_NEG=$nn: the negative PASSED, so nothing shows this harness still catches a $nn break")
    echo "FAIL negative $nh EV_NEG=$nn after $((SECONDS - started))s: it passed, and a negative that passes proves nothing"
    printf '%s\n' "$nout" | tail -3
  elif nverdict=$(printf '%s\n' "$nout" | grep -m1 '^HARNESS VERDICT: FAIL'); then
    echo "ok negative  $nh EV_NEG=$nn in $((SECONDS - started))s: $nverdict"
  else
    nlast=$(printf '%s\n' "$nout" | grep -v '^[[:space:]]*$' | tail -1 | tr -d '\r')
    fails+=("$nh EV_NEG=$nn: the break did not apply, so nothing was measured: ${nlast:-(no output)}")
    echo "FAIL negative $nh EV_NEG=$nn after $((SECONDS - started))s: no HARNESS VERDICT line, so the break did not apply"
    printf '%s\n' "$nout" | tail -3
  fi
  ndur=$((SECONDS - started))
  total_harness_seconds=$((total_harness_seconds + ndur))
  [ "$ndur" -lt 60 ] || slow+=("$nh EV_NEG=$nn ${ndur}s")
done

# A LIST THAT MATCHES NOTHING MUST FAIL: a typo in the list would otherwise read as a green job that ran nothing.
if [ "$ran" -eq 0 ]; then
  echo "nothing ran: the list matched no harness, which is a failure and not a pass" >&2
  exit 1
fi
# THE LIST ERRORS ARE NOT HARNESS REDS (2026-12-25). They are pushed into the same list the exit status reads, so the
# count above subtracted them from the harnesses too and printed "-1 of 1 harnesses ran green" when the only failure was
# a stale list entry. Counted apart, and named apart in the summary.
harnessfails=$(( ${#fails[@]} - ${#setfails[@]} ))
summary="$((ran - harnessfails - ${#known[@]})) of $ran harnesses ran green, ${#known[@]} at their recorded baseline, $harnessfails red, in $((SECONDS - started_all))s"
[ "${#setfails[@]}" -eq 0 ] || summary="$summary, ${#setfails[@]} list error(s)"
echo "$summary: $LIST"
# THE COUNT GOES INTO THE ANNOTATION, ON EVERY RUN, PASS OR FAIL (2026-12-24). Two runs of this job were read as
# "63 of 64 green" and "one red" from an annotation that lists failures only, and the difference between that and
# the truth could not be settled without the log, which needs a token nobody here has. A summary line in the
# annotation is a number anyone can read without asking.
# THE TOTAL AND THE SLOW ONES, ALWAYS, IN ONE LINE (2026-12-25). The summary above says how long the run took; this
# says where it went. Both halves are printed even when nothing is over 60 s, because "total 15m40s, none over 60s" is a
# healthy layer in one line, and a run that only speaks when something is wrong teaches nobody what normal looks like.
# A harness that hit the per-harness timeout is named as one here rather than only in its own red, because the timeout is
# what eats twenty minutes of the slot and it currently reads as one more failure among several.
if [ ${#slow[@]} -eq 0 ]; then
  timing="total $((total_harness_seconds / 60))m$((total_harness_seconds % 60))s of harness time, none over 60s"
else
  timing="total $((total_harness_seconds / 60))m$((total_harness_seconds % 60))s of harness time, slow or timed out: ${slow[*]}"
fi
echo "harness time: $timing"
if [ -n "${GITHUB_ACTIONS:-}" ]; then
  echo "::notice title=harness run: where the time went::$timing"
fi
if [ -n "${GITHUB_ACTIONS:-}" ]; then
  echo "::notice title=harness run: $summary::$summary (set=${EV_HARNESS_SET:-push}, timeout=${TIMEOUT}s)"
fi
# THE BASELINE IS READ OUT LOUD ON A GREEN RUN TOO. A job that says "61 of 64 green" and says nothing about the
# three it excused has hidden the difference between a state someone recorded and a state nobody looked at.
if [ -n "${GITHUB_ACTIONS:-}" ] && [ "${#known[@]}" -gt 0 ]; then
  for k in "${known[@]}"; do
    echo "::notice title=harness run: at its baseline::$k"
  done
fi
if [ "${#fails[@]}" -gt 0 ]; then
  # ONE ANNOTATION PER HARNESS, NOT ONE CONCATENATED MESSAGE. The old form joined every failure into a single
  # message and cut it at 3500 characters, so a run with enough reds would have silently lost the tail of the
  # list - and a truncated list of failures reads exactly like a shorter list of failures.
  if [ -n "${GITHUB_ACTIONS:-}" ]; then
    for f in "${fails[@]}"; do
      echo "::error title=harness run: $summary::$f"
    done
  fi
  exit 1
fi

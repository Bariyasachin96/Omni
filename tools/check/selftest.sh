#!/usr/bin/env bash
# Prove that tools/check/invariants.sh actually fires.
#
#   tools/check/selftest.sh
#
# A checker that always says "ok" is worse than no checker, because it is
# believed. This copies the repository to a scratch directory, breaks each rule
# on purpose, and asserts that the corresponding check reports FAIL. Nothing in
# the real tree is touched.
#
# It exists because writing invariants.sh produced exactly that failure twice:
#
#   * `set -o pipefail` plus `grep -q`. grep -q exits the moment it finds a
#     match, the upstream command gets SIGPIPE and exits 141, and pipefail makes
#     THAT the pipeline's status -- so four checks reported "ok" precisely when
#     they had found a violation. Every check counts matches now.
#   * a flat `grep -A 12` for #3 could not tell a lock INSIDE the language-list
#     monitor from one three lines after it -- and the correct code is exactly
#     the latter, so it reported a violation against working code. It is
#     brace-aware now (nested_locks.py).
#
# Run this after changing invariants.sh. Needs git and python3.
set -u

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-invariant-selftest
K=app/src/main/java/com/sachinbaria/easyvoice

# EVERYTHING BELOW COMMITS AND RESETS, so it must never run in the real
# repository. It did, twice (2026-10-22 and 2026-11-04): an EV_WORK whose parent
# did not exist made the copy fail, the `cd` failed with it, and the script went
# on in the caller's directory -- `git add -A` and a "selftest base" commit on
# the working branch (undone each time with `git reset --soft HEAD~1`, nothing
# lost). The guard written after the first time was lost when the tree went
# back to build 981, so it is here again: the parent is made, a failed copy
# stops, and the script refuses to run anywhere but its own copy. The copy
# leaves out tools/.cache and build outputs (6.3 GB of the 6.6 GB tree), which
# no check reads.
rm -rf "$WORK"
mkdir -p "$WORK" || { echo "selftest: cannot make $WORK"; exit 1; }
# .git IS NOT COPIED, AND THE COPY GETS ITS OWN (2026-12-26). A WORKTREE's .git is not a directory, it is a
# 38-byte "gitdir: /path/.git/worktrees/<name>" pointer, and tar copied that pointer - so the copy's
# `git commit -m "selftest base"` wrote into the SAME repository, on the SAME branch, and moved the tip it was
# testing. It happened twice tonight: commit 0257b7c2 on landing/fixedSlots is that commit, a correct patch under a
# message that means nothing. The pwd guard above cannot see it, because the copy's directory really is different.
tar -C "$ROOT" --exclude=./tools/.cache --exclude=./app/build --exclude=./build \
    --exclude=./.gradle --exclude=./app/.cxx --exclude=./.git -cf - . | tar -C "$WORK" -xf - \
  || { echo "selftest: could not copy the tree to $WORK"; exit 1; }
cd "$WORK" || { echo "selftest: cannot enter $WORK"; exit 1; }
if [ "$(pwd -P)" = "$(cd "$ROOT" && pwd -P)" ]; then
  echo "selftest: refusing to run in the real repository"; exit 1
fi
git init -q . || { echo "selftest: cannot make $WORK its own repository"; exit 1; }
git add -A >/dev/null 2>&1
git -c user.name=selftest -c user.email=selftest@local commit -q -m "selftest base" >/dev/null 2>&1
# AND SAID OUT LOUD, BEFORE ANY CASE RUNS: the copy's repository must not be the one under test. Cheap, and it is
# the check that would have stopped tonight's two commits instead of the git log explaining them afterwards.
gitdir_of() { ( cd "$1" 2>/dev/null && cd "$(git rev-parse --git-dir 2>/dev/null)" 2>/dev/null && pwd -P ); }
here_git=$(gitdir_of "$PWD"); root_git=$(gitdir_of "$ROOT")
if [ -z "$here_git" ] || [ "$here_git" = "$root_git" ]; then
  echo "selftest: the copy shares the repository under test ($here_git) -- refusing before any case runs"
  exit 1
fi

# A BREAK THAT CHANGED NOTHING IS A BROKEN CASE, NOT A SLEEPING RULE (2026-12-28), and the tool that decides that has
# to be able to see a change it makes itself. Twice in one hour a case reported NOT CAUGHT while its rule was fine: #40
# matched `minFontSize = 6.sp` after the app raised it to 10.sp, #55 matched `info.size` after the app renamed it to
# `size`. Both breaks left the tree untouched, the check passed for the right reason, and the message blamed the rule.
# A content hash of the tree before and after the break answers the question the case is really asking.
#
# NOT `git status`: it answers from a stat cache, and in a freshly extracted tree that cache said "clean" about a file
# whose contents had changed - which is how the first version of this guard reported all three of its test cases as
# unchanged, including the one that had changed a line. The hash reads the bytes.
treehash() {  # "<file count> <hash of their contents>"
  # EVERY FILE IN THE COPY, not a list of extensions: the first version hashed only *.kt, *.xml, *.sh, *.py, *.json,
  # *.toml and *.md, so a break against .github/workflows/build.yml, app/build.gradle.kts or a .cpp file moved nothing
  # the guard could see, and four good cases were reported stale. The copy this runs in already excludes tools/.cache,
  # app/build, build and .gradle, so "everything but .git" is cheap here.
  local list
  list=$(find . -path ./.git -prune -o -type f -print 2>/dev/null)
  printf '%s\n' "$(printf '%s\n' "$list" | grep -c .) $(printf '%s\n' "$list" | sort | tr '\n' '\0' | xargs -0 sha256sum 2>/dev/null | sha256sum | cut -d' ' -f1)"
}
# THE GUARD PROVES ITSELF BEFORE IT JUDGES ANY CASE: one line added to one app file must move the hash, and putting the
# file back must return it. A measuring tool that cannot see its own edit would flag all 168 cases as stale.
guard_selftest() {
  local probe=app/src/main/java/com/sachinbaria/easyvoice/MainActivity.kt
  local backup="$WORK/.guard-probe" before after
  cp "$probe" "$backup" || { echo "guard: could not copy $probe"; return 1; }
  before=$(treehash)
  printf '\n' >> "$probe"
  after=$(treehash)
  cp "$backup" "$probe"
  [ "$before" != "$after" ] || { echo "guard: the tree hash did not move when a file changed (${before})"; return 1; }
  [ "$(treehash)" = "$before" ] || { echo "guard: the probe file was not restored"; return 1; }
  echo "guard: the tree hash sees an edit and the tree is back ($(echo "$before" | cut -d' ' -f1) files)"
}
guard_selftest || { echo "selftest: refusing to run - the guard cannot prove it sees a change"; exit 1; }

fail=0
bad=0
first_bad=""
run() {  # run <label> <expected FAIL tag> <command that breaks the rule>
  printf '  %-52s ' "$1"
  # A BREAK THAT CHANGED NOTHING IS A BROKEN CASE, NOT A SLEEPING RULE (2026-12-28). Every case is a sed or perl
  # against a line of the app, and a line that has been renamed or reindented since leaves the tree intact - after
  # which the check passes for the right reason and the case reports NOT CAUGHT, which reads as "the rule does not
  # fire" and costs a full run to disprove. It happened twice in one hour: #40 matched `minFontSize = 6.sp` after the
  # app raised it to 10.sp, and #55 matched `info.size` after the app renamed it to `size`. Neither was a defect.
  # So the tree is compared before and after the break: unchanged means the case no longer applies, and it says so in
  # those words rather than blaming the rule. `git status --porcelain` also sees the untracked res/layout that #26's
  # second case creates, which `git checkout` alone would not.
  _before=$(treehash)
  bash -c "$3" >/dev/null 2>&1
  _after=$(treehash)
  if [ "$_before" = "$_after" ]; then
    echo "THE BREAK CHANGED NOTHING -- this case no longer applies: the break matched no line in this tree"
    # A RED NOBODY CAN READ (2026-12-29). This job's whole subject is proving that cases fire, and its failure used to
    # arrive as one annotation: "Process completed with exit code 1". Run 52554333739 cost two messages and a
    # reproduction attempt that could not work without the whole tree. The first bad case is now named where a person
    # reading the run page can see it, and the count is in the same line.
    bad=$((bad + 1))
    [ -z "$first_bad" ] && first_bad="$1 -- THE BREAK CHANGED NOTHING (the break matched no line in this tree)"
    fail=1
    git checkout -q -- .
    git clean -qfd app/src/main/res 2>/dev/null || true
    return 0
  fi
  if bash tools/check/invariants.sh 2>&1 | grep -q "FAIL  $2"; then
    echo "caught"
  else
    echo "NOT CAUGHT -- the check for $2 does not fire"
    bad=$((bad + 1))
    [ -z "$first_bad" ] && first_bad="$1 -- NOT CAUGHT (the check for $2 does not fire)"
    fail=1
  fi
  git checkout -q -- .
  # ADDING a file is a way to break a rule too -- #26's second case creates
  # res/layout/leak.xml, and `git checkout` does not remove an UNTRACKED file,
  # so without this every later check would run against a tree that still has a
  # View layout in it. Scoped to res/ so nothing else in the scratch copy is
  # touched.
  git clean -qfd app/src/main/res 2>/dev/null || true
}

echo "first, the unbroken tree must be clean:"
# A RED NOBODY CAN READ, THE OTHER WAY THIS JOB FAILS (2027-01-01). The case failures below have published their
# first bad case as an annotation since 2026-12-29. This pre-flight did not: run 53073287696 (5bac2c7) exited 1
# here with the reason - "FAIL  #38 InAppVoices.isInApp does not name Piper" - printed to a log that needs admin,
# so the run page said "Process completed with exit code 1" and nothing else, and the whole job looked like a
# broken harness rather than one stale anchor. Same rule as the other one: the annotation carries the reason, on
# one line, and names the invariants that already fail.
if already=$(bash tools/check/invariants.sh 2>&1); then
  echo "  ok"
else
  fails=$(printf '%s\n' "$already" | grep 'FAIL ' | head -5 | sed 's/^ *//' | tr '\n' ' ' | sed 's/  */ /g;s/ $//')
  [ -n "$fails" ] || fails="invariants.sh failed without printing a FAIL line"
  echo "  the tree ALREADY fails a check -- fix that before trusting this"
  printf '%s\n' "$already" | grep 'FAIL ' || printf '%s\n' "$already" | tail -5
  echo "::error::selftest: the tree already fails a check before any case runs: $fails"
  exit 1
fi

echo
echo "then each rule, broken on purpose:"
run "#1  drop the push from ensureList" "#1" \
    "sed -i '/EasyVoiceTtsService.languageStateChanged(/d' $K/LangStore.kt"
run "#1  drop the push after reloading a missing list" "#1" \
    "perl -0pi -e 's{(this is that\.\n\s+)pushLanguageSets\(\)\n}{\$1\n}' $K/EasyVoiceTtsService.kt"
run "#1  drop the push after the service loads its list" "#1" \
    "sed -i '/try { ensureLanguageState(/d' $K/EasyVoiceTtsService.kt"
run "#1  load the stored list from a screen" "#1" \
    "perl -0pi -e 's/(LangStore\.ensureList\(context, modeIntOf\(mode\)\))/LangStore.loadLanguages(context); \$1/' $K/ModesScreen.kt"
run "#2  push hints from the synthesis path" "#2" \
    "perl -0pi -e 's/(synthesizingNow = true)/\$1\n        pushLanguageSets()/' $K/EasyVoiceTtsService.kt"
run "#3  nest a lock in the list monitor" "#3" \
    "perl -0pi -e 's/(val missing = synchronized\(LangStore\.languages\) \{)/\$1\n            synchronized(this) { }/' $K/EasyVoiceTtsService.kt"
run "#4  read the logging switch from storage while synthesising" "#4" \
    "perl -0pi -e 's/(val readingMode = when \(modeInt\))/val leak = LangStore.loggingEnabled(this)\n        \$1/' $K/EasyVoiceTtsService.kt"
run "#4  read the DataStore snapshot while synthesising" "#4" \
    "perl -0pi -e 's/(val readingMode = when \(modeInt\))/val leak = LangStore.prefs(this)\n        \$1/' $K/EasyVoiceTtsService.kt"
run "#4b read a setting's key from storage in a screen" "#4b" \
    "perl -0pi -e 's/(var phoneSpeaker by remember)/val leak = LangStore.prefs(context)[booleanPreferencesKey(\"speech_on_phone_speaker\")]\n    \$1/' $K/AdvancedScreen.kt"
run "#4c bring the old settings store back" "#4c" \
    "perl -0pi -e 's/(var phoneSpeaker by remember)/val leak = context.getSharedPreferences(\"x\", 0)\n    \$1/' $K/AdvancedScreen.kt"
run "#4c retry the settings read" "#4c" \
    "perl -0pi -e 's/(\n(\s+)\.catch \{ ex ->)/\n\$2.retry(1) { it is IOException }\$1/' $K/LangStore.kt"
run "#5  add an announceForAccessibility" "#5" \
    "echo 'fun x() { v.announceForAccessibility(\"hi\") }' >> $K/ModesScreen.kt"
run "#6  put state in a contentDescription" "#6" \
    "perl -0pi -e 's/contentDescription = /contentDescription = \"Speed, checked\" ?: /' $K/VoiceScreen.kt"
run "#8  put a LazyColumn in a DropdownMenu" "#8" \
    "perl -0pi -e 's/(DropdownMenu\(expanded = menuOpen[^\n]*\{)/\$1\n                                    LazyColumn { }/' $K/ConfigurationScreen.kt"
run "#26 add an AndroidView to a screen" "#26" \
    "perl -0pi -e 's/(fun ConfigurationScreen)/fun Leak() { AndroidView(factory = { c -> android.widget.TextView(c) }) }\\n\$1/' $K/ConfigurationScreen.kt"
run "#26 add a res/layout XML" "#26" \
    "mkdir -p app/src/main/res/layout && printf '<FrameLayout/>' > app/src/main/res/layout/leak.xml"
run "#26 put a Toast back" "#26" \
    "perl -0pi -e 's/(fun ConfigurationScreen)/fun Leak() { android.widget.Toast.makeText(null, \"x\", 0) }\\n\$1/' $K/ConfigurationScreen.kt"
run "#27 put a throwing call before the delegate" "#27" \
    "perl -0pi -e 's/(override fun onSynthesizeText\(request: SynthesisRequest\?, callback: SynthesisCallback\?\) \{\n)/\$1        riskyThingThatThrows()\n/' $K/EasyVoiceTtsService.kt"
run "#27 unwrap onSynthesizeText's guard" "#27" \
    "perl -0pi -e 's/onSynthesizeTextImpl\\(request, callback\\)/EasyVoiceLogger.debug(EasyVoiceLogger.TAG, \\"x\\")/' $K/EasyVoiceTtsService.kt"
# THE MONITOR'S FIRST LINE IS stoppedByClient NOW (2026-12-30). 0172 removed the stop counter this break used as its
# anchor (stopsSeen), so the break matched nothing and the case said so instead of passing - the third time a break has
# outlived the line it pointed at, and the rule is the one written two cases below: an invariant and the break that
# proves it are one artefact. The break still takes the finally off onStop's release, which is what #27 requires.
run "#27 take the finally off onStop's release" "#27" \
    "perl -0pi -e 's/\\} finally \\{((?:\\n *\\/\\/[^\\n]*)*\\n            synchronized\\(syncLock\\) \\{(?:\\n *\\/\\/[^\\n]*)*\\n                stoppedByClient = true)/} catch (_: Error) {\\1/' $K/EasyVoiceTtsService.kt"
# THE SERVICE CONNECTION IS GONE FROM THE APP, SO THE OLD MUTATION COULD NOT FIRE (2026-12-26). This case used
# to rewrite an existing `onNullBinding(...) { try {` into `{ run {`, which was a real edit while the service still
# bound its engines through a ServiceConnection. The handler is fed by the client's own answers now, so the file has
# no onNullBinding at all and perl matched nothing - the case printed NOT CAUGHT because it never ran, while the rule
# it guards (#27: no ServiceConnection callback may come back) was still being checked and still passing. The
# mutation therefore ADDS one of the four callbacks the rule forbids, inside the class, rather than editing one.
run "#27 bring a ServiceConnection callback back" "#27" \
    "sed -i '\$i\    override fun onNullBinding(name: android.content.ComponentName?) { }' $K/EasyVoiceTtsService.kt"
run "#18 contentDescription on a heading" "#18" \
    "perl -0pi -e 's/\\.semantics \\{ heading\\(\\) \\}/.semantics { heading(); contentDescription = title }/' $K/ModesScreen.kt"
run "#17 persist without loading" "#17" \
    "sed -i '/LangStore.ensureLoaded(this)/d' $K/LanguagesActivity.kt"
run "#16 bring a useCld3 flag back into the service" "#16" \
    "sed -i 's/var utteranceId = \"\"/var useCld3Flag = false/' $K/EasyVoiceTtsService.kt"
run "#14 log with a stray tag literal" "#14" \
    "perl -0pi -e 's/EasyVoiceLogger\\.debug\\(EasyVoiceLogger\\.TAG/EasyVoiceLogger.debug(\"TAG\"/' $K/LangStore.kt"
# THE ANCHOR IS THE FUNCTION, NOT TWO NEIGHBOURING LINES (2027-01-02, selftest #134 at 4e5395c). This case matched
# `currentVoiceKnown = true` followed on the NEXT line by `localeSet = false`. d0c14ca put rateFor and pitchFor between
# them ("rate and pitch go to the engine only when they change"), so the break matched no line in the tree and the case
# reported THE BREAK CHANGED NOTHING - a stale case, not a sleeping rule, and it sat unseen because this job only runs on
# tools/check/** (the nightly is the net that would have caught it). What the case means is the clearing itself, so it
# now deletes `localeSet = false` inside forgetClientState(), wherever in that function it sits.
run "#28 stop clearing localeSet on a client swap" "#28" \
    "sed -i '/fun forgetClientState() {/,/^        }/{/localeSet = false/d}' $K/EasyVoiceTtsService.kt"
run "#28 replace a client without forgetting its state" "#28" \
    "perl -0pi -e 's/wrapper\\.tts = initializingTts; wrapper\\.forgetClientState\\(\\)/wrapper.tts = initializingTts/' $K/EasyVoiceTtsService.kt"
run "#28 stop clearing the current voice" "#28" \
    "perl -0pi -e 's/        fun forgetClientState\\(\\) \\{\\n            currentVoice = null\\n/        fun forgetClientState() {\\n/' $K/EasyVoiceTtsService.kt"
run "#29 leave a failed construction at state 0" "#29" \
    "perl -0pi -e 's/if \\(myIndex < enginePool\\.size\\) enginePool\\[myIndex\\]\\.state = -1\\n                if \\(myIndex < enginePool\\.size\\) afterStartupFailure\\(enginePool\\[myIndex\\], \"its client could not be built\"\\)\\n                initFinished\\(\\)/initFinished()/' $K/EasyVoiceTtsService.kt"
run "#29 remove the init walk timeout" "#29" \
    "perl -0pi -e 's/mainHandler\\.postDelayed\\(\\{/run({/' $K/EasyVoiceTtsService.kt"
run "#29 drop the speak-time recovery" "#29" \
    "perl -0pi -e 's/; recoverEngineNotReady\\(if \\(pkg\\.isEmpty\\(\\)\\) lastEnginePkg else pkg\\)//g' $K/EasyVoiceTtsService.kt"
# THE BOUND IS A NAMED CONSTANT NOW, SO THE MUTATION NAMES IT (2026-12-26). This case rewrote
# `mainHandler.postDelayed(watchdog, 30000L)`, which is `mainHandler.postDelayed(watchdog,
# RESTORE_INIT_BOUND_MS)` since the 30 s became one named value; perl matched nothing and the case printed
# NOT CAUGHT without ever running. It targets the same call the check reads - `mainHandler.postDelayed(watchdog` -
# so a later rename of the constant cannot silence it again without the check going quiet too.
run "#29 remove the restore bind timeout" "#29" \
    "perl -0pi -e 's/mainHandler\\.postDelayed\\(watchdog, RESTORE_INIT_BOUND_MS\\)/watchdog.hashCode()/' $K/EasyVoiceTtsService.kt"
run "#29 bring a restore budget back" "#29" \
    "perl -0pi -e 's/(private fun rearmRestore\\(wrapper: EngineWrapper, why: String, viaSystem: Boolean = false\\) \\{)/\$1\\n        wrapper.restoreSpent = true/' $K/EasyVoiceTtsService.kt"
run "#29 drop an event that arrives mid-restore" "#29" \
    "perl -0pi -e 's/\\{ wrapper\\.restoreWanted = true; return \\}/{ return }/' $K/EasyVoiceTtsService.kt"
run "#29 restore from the death handler" "#29" \
    "sed -i 's/^            dead.forgetClientState()$/            dead.forgetClientState(); restoreEngine(normPkg, normPkg)/' $K/EasyVoiceTtsService.kt"
# THE SAME SHAPE AS THE #39 FOUR (2026-12-26): these two mutated death callbacks that no longer exist. The checks
# forbid a restore from the death path (invariants.sh #29), so the mutation ADDS the restore where it must not be:
# once inside onEngineProcessGone, once inside an onServiceDisconnected that only exists to carry it.
run "#29 restore from a death callback again" "#29" \
    "sed -i '\$i\    override fun onServiceDisconnected(name: android.content.ComponentName?) { restoreEngine(pkg, pkg) }' $K/EasyVoiceTtsService.kt"
run "#29 leave a dead process's wrapper selectable" "#29" \
    "perl -0pi -e 's/            if \\(dead\\.state == 2\\) dead\\.state = -1\\n//' $K/EasyVoiceTtsService.kt"
run "#29 never give a restore back in the listener" "#29" \
    "perl -0pi -e 's/            \\} finally \\{\\n                wrapper\\.restoring = false\\n                engineSettled\\(\\)\\n            \\}/            }/' $K/EasyVoiceTtsService.kt"
# THE STOP IS NOT COUNTED ANY MORE, SO THE BREAK IS ABOUT THE FACT THAT REPLACED IT (2026-12-30). stoppedBeforeStart was
# a count against a boundary; 0172 removed it and the app records one fact, stoppedByClient, so this case forgets THAT in
# finishCallback and the client that stopped us is told anyway. Same rule, same outcome, a line that exists.
run "#30 forget the client's stop when finishing a callback" "#30" \
    "perl -0pi -e 's/val stopped = stoppedByClient/val stopped = false/' $K/EasyVoiceTtsService.kt"
run "#30 commit a chunk without looking at the flags" "#30" \
    "perl -0pi -e 's/if \\(myGeneration != synthesisGeneration \\|\\| isStopped \\|\\| isFlushed\\) false/if (myGeneration != synthesisGeneration) false/' $K/EasyVoiceTtsService.kt"
run "#30 read speakingPkg outside onStop's release" "#30" \
    "perl -0pi -e 's/\n                speakingNow = speakingPkg\n/\n/; s/(override fun onStop\\(\\) \\{)/\\1\n        val speakingNow0 = speakingPkg/' $K/EasyVoiceTtsService.kt"
run "#30 leave a chunk playing when its stop came first" "#30" \
    "perl -0pi -e 's/if \\(isFlushed\\) \\{ wrapper.stop\\(myGeneration\\); return\\@Runnable \\}/if (isFlushed) { return\\@Runnable }/' $K/EasyVoiceTtsService.kt"
# THE SECOND READ OF THE SAME FACT, AND THE OTHER ANSWER (2026-12-30). answerDropped decides whether a dropped request
# gets an answer from the same stoppedByClient, and it must be proved on its own: breaking the first read leaves this one
# green, which is why the break is scoped to the function rather than to the line.
run "#30 forget the client's stop when answering a dropped request" "#30" \
    "perl -0pi -e 's/(fun answerDropped\\(why: String\\) \\{[\\s\\S]*?)val stopped = stoppedByClient/\$1val stopped = false/' $K/EasyVoiceTtsService.kt"
# RE-PLANTED (2026-12-29, run 52554333739). This case used to remove the first chunk's probe -
# `if (probe != TextToSpeech.SUCCESS) {`, the client asked whether it had stopped this utterance - and 0061 deleted
# that probe, so the break matched no line and the case reported THE BREAK CHANGED NOTHING while the rule was alive.
# The break now removes what replaced the probe: the generation comparison onStop records against the utterance's
# own. Same rule (#30, "an interrupt reaches the utterance it was meant for"), same outcome if it slips through -
# an utterance the reader stopped gets spoken anyway - proved against this tree: the rule prints "a stop before the
# utterance is not decided by generation at the first chunk" with the break and nothing without it.
# RE-PLANTED AGAIN (2026-12-29, run 52583699104, tip ea525cac). 0154 took the generation comparison out of the
# first chunk, so the break above matched no line and this case reported THE BREAK CHANGED NOTHING while the rule
# was alive - the second time tonight a break pointed at a line that no longer exists, 0061 being the first and its
# note just above. The selftest caught it on its own line instead of passing quietly, which is the job: a break that
# matches nothing must fail loudly, never succeed by finding nothing to break.
#   THE RULE THAT FOLLOWS: an invariant and the break that proves it are ONE artefact. When the rule changes the
#   break moves in the same commit, or the check has no proof and nobody notices, and the next reader reads a green
#   selftest as evidence it does not have.
#   THE BREAK NAMES THE INDENTED FIRST-CHUNK OCCURRENCE, not the first match: `if (stoppedBeforeStart) {` appears
#   twice in the service - once at the top where the counter is read, once at the first chunk where the decision is
#   made - and breaking the top proves a different rule while this one stays green.
# The break before this one, kept as the history of the choice:
#     perl -0pi -e 's/if \\(stopGenerationWhenThisBegan >= myGeneration\\) \\{/if (false) {/' $K/EasyVoiceTtsService.kt
# AND THE BRANCH ITSELF, NOT ONLY THE READ (2026-12-30). Reading stoppedByClient is worth nothing if the answer to it is
# not the one the rule states: with the branch gone a client that stopped us gets done() or error() - told about an
# interrupt it asked for - which is the second half of #30's own sentence. The check now requires the branch, so this
# break has something to fail.
run "#30 tell a client about a stop it asked for itself" "#30" \
    "perl -0pi -e 's/if \\(stopped\\) \\{/if (false) {/' $K/EasyVoiceTtsService.kt"
# THE SAME LINE EXISTS TWICE NOW (2026-12-27). Two sites answer a late error of an older utterance's chunk,
# and this break used to rewrite only the FIRST occurrence (no /g), so the rule - which asked whether a guarded
# form existed anywhere - still found the second and reported NOT CAUGHT while nothing had been proved. The
# break is global, and #30 in invariants.sh now requires EVERY call to be guarded, so a third site cannot slip
# in unguarded either.
run "#30 let a late error end the next utterance" "#30" \
    "perl -0pi -e 's/if \\(myGeneration == synthesisGeneration\\) endSynthesis\\(callback, n\\) else finishCallback\\(callback\\)/endSynthesis(callback, n)/g' $K/EasyVoiceTtsService.kt"
run "#31 scan from the main screen again" "#31" \
    "perl -0pi -e 's/(lifecycle\\.addObserver\\(EngineFinder\\.mainScreen\\))/\\1\\n        EngineFinder.scanIfOwed(this, javaClass.name)/' $K/MainActivity.kt"
run "#31 scan with nothing owed" "#31" \
    "perl -0pi -e 's/        if \\(!scanOwed\\(\\)\\) return\\n//' $K/EngineFinder.kt"
run "#32 find a named voice in the engine's list again" "#32" \
    "perl -0pi -e 's/val voiceObj = EngineFinder\\.knownVoice\\(wrapper\\.rawPkg, effectiveVariant\\)/val voiceObj = wrapper.tts?.voices?.firstOrNull { it.name.equals(effectiveVariant, ignoreCase = true) }/' $K/EasyVoiceTtsService.kt"
run "#32 keep a voice list per client again" "#32" \
    "perl -0pi -e 's/(\\n        \\@Volatile var refusedLasting: Boolean = false\\n)/\$1        \\@Volatile var voicesCache: MutableSet<android.speech.tts.Voice>? = null\\n/' $K/EasyVoiceTtsService.kt"
run "#33 ask Locale's ISO3 getter on the speaking path again" "#33" \
    "sed -i 's/IsoCodes.foldChinese(loc.cachedIso3Language())/IsoCodes.foldChinese(loc.isO3Language)/' $K/EngineFinder.kt"
# RE-PLANTED (2026-12-29, run 52564340998). This case removed the dual branch's tellCoreReading call by matching its
# whole argument list, and that call gained a trailing readingLocale argument, so the break matched nothing and the
# case reported THE BREAK CHANGED NOTHING while the rule was alive. It now matches the call's head and drops the whole
# line whatever it is given, and it is named for what it breaks: processDirect has not existed since 26b349c5, and the
# port's entry point is PortDirect.records. Proved against this tree: the rule prints "a PortDirect.records call with
# no tellCoreReading of its own before it" with the break and nothing without it. The escapes are written the way the
# line above writes them on purpose - \\ for what perl must see as an escape, \" for a quote bash must unescape.
# REPLANTED AGAIN (2026-12-30, run 52723850702). The break above removed the DUAL branch's tellCoreReading call, and
# d7a175e5 deleted dual mode, so the line it matched was gone and the case reported THE BREAK CHANGED NOTHING while the
# rule was alive - the same shape as its 2026-12-29 replant, one mode later. It now removes the MIX branch's call, which
# is the call every surviving path in this tree makes, and it is matched by its head so a further argument cannot
# outdate it again. The intent is unchanged: leave a PortDirect.records call with no tellCoreReading of its own.
run "#33 call PortDirect.records without telling the core its settings" "#33" \
    "perl -0pi -e 's/\\n *tellCoreReading\\(latinFallback, nonLatinFallback, \"mix\",[^\\n]*\\)//' $K/EasyVoiceTtsService.kt"
#84 the route the one switch decides, broken by name (2026-12-30: none of these clauses had a case before this commit,
# and the first case written for them matched no line at all - it reported THE BREAK CHANGED NOTHING, which is what a
# sleeping rule looks like. Run, not assumed.)
run "#84 the ON position stops asking for media" "#84" \
    "perl -0pi -e 's/setUsage\\(AudioAttributes\\.USAGE_MEDIA\\)/setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)/' $K/SpeechRoute.kt"
run "#84 hand-roll the media usage instead of naming the platform constant" "#84" \
    "perl -0pi -e 's/setUsage\\(AudioAttributes\\.USAGE_MEDIA\\)/setUsage(1)/' $K/SpeechRoute.kt"
run "#84 put our attributes back on the utterance" "#84" \
    "perl -0pi -e 's/val params = android\\.os\\.Bundle\\(requestParams \\?: android\\.os\\.Bundle\\(\\)\\)/val params = android.os.Bundle(requestParams ?: android.os.Bundle()); params.putParcelable(\\x22audioAttributes\\x22, accessibilitySpeech)/' $K/EasyVoiceTtsService.kt"
run "#84 stop removing the attributes a caller set" "#84" \
    "perl -0pi -e 's/\\n\\s*params\\.remove\\([^\\n]*audioAttributes[^\\n]*\\)//' $K/EasyVoiceTtsService.kt"
run "#84 stop letting the switch decide the route" "#84" \
    "perl -0pi -e 's/val pair = SpeechRoute\\.forStrip\\(stripAudioAttrFlag\\)/val pair = SpeechRoute.accessibility/' $K/EasyVoiceTtsService.kt"
run "#84 apply a fixed pair instead of the route the switch decides" "#84" \
    "perl -0pi -e 's/client\\?\\.setAudioAttributes\\(pair\\)/client?.setAudioAttributes(accessibilitySpeech)/' $K/EasyVoiceTtsService.kt"
run "#84 let the force switch come back" "#84" \
    "perl -0pi -e 's/    private fun inAppAttributes\\(\\): AudioAttributes = if/    private fun forceBack() = forceAccessibilityFlag\\n    private fun inAppAttributes(): AudioAttributes = if/' $K/EasyVoiceTtsService.kt"
run "#84 build the speech pair in a second file" "#84" \
    "printf '\\n// planted second copy\\nval plantedPair = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()\\n' >> $K/EasyVoiceTtsService.kt"
run "#33 hand the core its settings from somewhere else" "#33" \
    "perl -0pi -e 's/(        try \\{ loadAllSettings\\(settings\\) \\})/        setReadingSettings(arrayOf(), intArrayOf())\\n\\1/' $K/EasyVoiceTtsService.kt"
run "#17 Voice setup saves without loading" "#17" \
    "sed -i '/LangStore.ensureLoaded(this)/d' $K/VoiceSetupActivity.kt"
run "#34 persistAll writes Voice setup's rows again" "#34" \
    "sed -i 's/withVoiceRows: Boolean = false/withVoiceRows: Boolean = true/' $K/LangStore.kt"
run "#34 another screen saves Voice setup's rows" "#34" \
    "sed -i 's/LangStore.persistAll(this)/LangStore.persistAll(this, withVoiceRows = true)/' $K/MainActivity.kt"
run "#35 a voice row names its country through Locale" "#35" \
    "sed -i 's/LangStore.countryName(row.locale.country)/row.locale.getDisplayCountry()/' $K/VoiceRows.kt"
run "#35 the Languages search lowers and contains again" "#35" \
    "sed -i 's/val nameMatch = rememberNameMatch(labels, query)/val nameMatch = { i: Int -> labels[i].lowercase().contains(query.lowercase()) }/' $K/LanguagesActivity.kt"
run "#32 the engine's chosen voice is read without the once-per-language guard" "#32" \
    "sed -i 's/if (recordedDefault == null) {/if (true) {/' $K/EasyVoiceTtsService.kt"
# RE-AIMED 2026-12-30, TWICE IN ONE EVENING, and the second time is the owner's: "remove the whole Bluetooth thing
# first, take yesterday's build's function". The route file is restored byte-exact to the one builds 1364-1406 shipped
# (md5 1c1401b8), so every anchor below that named the removed per-sentence ask, the legacy call or the keeper had to
# move back with it. This case breaks the clause nothing else watches: the mode listener that asks for the route again
# when a call ends.
run "#36 a call does not take the route back" "#36" \
    "sed -i 's/drop(\"a call or voice chat took the route\", now)/Unit/' $K/PhoneSpeakerRoute.kt"
run "#36 nothing waits for another app's voice session to end" "#36" \
    "sed -i 's/watch?.waitForPlayback(sessionEnd = true)/Unit/' $K/PhoneSpeakerRoute.kt"
# The ask is the restored one - setCommunicationDevice with the built-in speaker, in sync33 and again in the re-ask - so
# this break removes BOTH occurrences, which is the shape #36 requires to exist at all.
run "#36 nothing asks for the speaker" "#36" \
    "sed -i 's/am[.]setCommunicationDevice(speaker)/Unit/' $K/PhoneSpeakerRoute.kt"
# RE-ANCHORED 2026-12-28. This case broke #36 by adding a second PhoneSpeakerRoute
# call after the service's "try { nativeRewarmTables() } catch" line, and the C++
# removal deleted that line: the sed matched nothing, the tree hash did not move,
# and the selftest reported "THE BREAK CHANGED NOTHING" on the 1328 build. The rule
# is alive and its other five cases caught; only the anchor went. It now hangs off
# the library-load line, which is what that class cannot lose.
run "#36 the speaking path calls the feature" "#36" \
    "sed -i 's/^        init { System.loadLibrary(\"easyvoice\") }$/&\\n        PhoneSpeakerRoute.sync(applicationContext)/' $K/EasyVoiceTtsService.kt"
# The two guards the re-ask carries - never during a call, never over another app's voice session - are the route-thief
# stop, and they are the same two guards the recheck in the restored file carries.
# RE-AIMED 2026-12-31 (CI health, invariant selftest 52822314549 at 5ced64f4). This case added a track to the route,
# because for one evening the rule said the route keeps no player of its own. The owner's working build had the keeper,
# so #36 REQUIRES it again, and adding one stopped being a violation: the case reported NOT CAUGHT. What the rule still
# refuses is the guard that rejected every good track on his phone - reading AudioTrack's state BEFORE write() has given
# it data - so the case adds that guard inside keeperUp() and is named for it.
run "#36 the pre-write state guard is back" "#36" \
    "sed -i 's/^    private fun keeperUp(): Boolean {$/&\\n        if (track.state != AudioTrack.STATE_INITIALIZED) { return false }/' $K/PhoneSpeakerRoute.kt"
run "#36 the re-ask fires during a call" "#36" \
    "sed -i 's/if (am.mode != AudioManager.MODE_NORMAL) {/if (false) {/' $K/PhoneSpeakerRoute.kt"
run "#36 the re-ask fires while another app talks" "#36" \
    "sed -i 's/if (inVoiceSession(am)) {/if (false) {/' $K/PhoneSpeakerRoute.kt"
# The refusal fix (2026-12-30): a refused ask must not disable the retry. This puts the old precondition back.
run "#36 a refusal disables the retry" "#36" \
    "sed -i 's/if (!watching || !EasyVoiceTtsService.phoneSpeakerFlag || !hasBluetoothMedia(am)) return/if (!requested || !watching || !EasyVoiceTtsService.phoneSpeakerFlag || !hasBluetoothMedia(am)) return/' $K/PhoneSpeakerRoute.kt"
# THE SENTENCE GATE'S OWN TWO RULES (2026-12-31). #36 now allows exactly one legacy ask, inside the fallback, and
# requires the gate to run before the callback starts. Each has a case, because a rule with no case is a rule nobody
# has seen fire: a second copy of the legacy ask anywhere in the file, and the gate call deleted from the service.
run "#36 a second copy of the legacy ask" "#36" \
    "sed -i 's/^    private fun askByType(am: AudioManager) { am.setSpeakerphoneOn(true) }$/&\n    private fun askAgain(am: AudioManager) { am.setSpeakerphoneOn(true) }/' $K/PhoneSpeakerRoute.kt"
run "#36 the sentence gate is not called" "#36" \
    "sed -i '/PhoneSpeakerRoute.recheckAtSentence(applicationContext)/d' $K/EasyVoiceTtsService.kt"
run "#38 the phone language's in-app voice becomes the first engine" "#38" \
    "sed -i 's/defaultEngine != \"Disable\" \&\& !InAppVoices.isInApp(defaultEngine))/defaultEngine != \"Disable\")/' $K/EasyVoiceTtsService.kt"
run "#38 a restore may take an in-app voice into the pool" "#38" \
    "sed -i '/^            if (InAppVoices.isInApp(rawPkg)) return$/d' $K/EasyVoiceTtsService.kt"
# ONE ENGINE NOW (2027-01-01, the owner's instruction: Phonon is out of the app), so the mutation puts the wrong name
# where the one comparison is. The second engine's half of this case went with the engine.
run "#38 Piper is no longer an in-app engine" "#38" \
    "sed -i 's/Boolean = pkg == PiperVoices.ENGINE$/Boolean = pkg == PiperVoices.ENGINE_NAME/' $K/InAppVoices.kt"
# THE KEEP-ALIVE IS DELETED, SO THESE FOUR CASES ADD THE FORBIDDEN THING (2026-12-26) instead of editing it. The
# old mutations deleted keepEngineStarted, engineServicesStarted.remove and the startService line - code that no
# longer exists - so perl and sed matched nothing and the cases printed NOT CAUGHT without running. The checks
# themselves are live and are the tripwires for that machinery coming back (invariants.sh #39, "REVERSED ON
# PURPOSE ... we no longer start it and no longer bind it"), so what had to change is the mutation.
run "#39 start another app's engine service again" "#39" \
    "sed -i '\$i\    val evStart = startService(android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setComponent(null))' $K/EasyVoiceTtsService.kt"
# THIS CASE USED TO INSERT A CALL TO keepEngineStarted, A FUNCTION DELETED WITH THE BINDING ON 2026-12-24, so the break
# it made was code that cannot exist and no clause of #39 looks for that name: it went in and #39 stayed "ok". A case
# that can never fire is the defect it exists to catch. It now starts the engine's service again on the accepted-speak
# path, which is what the deleted keep-alive did there and what #39 pins by name.
run "#39 an accepted speak asks to start the engine again" "#39" \
    "sed -i 's/^                        if (first) reportSynthesisWork(System.nanoTime() - workStart)$/&\\n                        startService(android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(wrapper.rawPkg))/' $K/EasyVoiceTtsService.kt"
run "#39 bring a ServiceConnection back" "#39" \
    "sed -i '\$i\    val evConn: ServiceConnection? = null' $K/EasyVoiceTtsService.kt"
# THE OLD BREAK REWROTE A PROPERTY THAT NO LONGER EXISTS (2026-12-27). It swapped `return wrapper.answered` for
# `wrapper.wedged`, and 23f796d7 deleted `answered`, so the sed matched nothing and this case printed "the check
# for #39 does not fire" ever since - a control that cannot apply, reporting as though the rule were asleep
# while the rule was fine. The break is now a shape that exists: starting another app's engine service, which
# is what #39 forbids. If this anchor disappears too, re-point the case rather than deleting it.
run "#39 refuse a cold engine on its failed builds again" "#39" \
    "perl -0pi -e 's/(override fun onStop\\(\\) \\{)/\$1\\n        val evStart = startService(android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setComponent(null))/' $K/EasyVoiceTtsService.kt"
run "#39 bind another app's engine again" "#39" \
    "sed -i '\$i\    val evBind = bindService(intent, conn, 0)' $K/EasyVoiceTtsService.kt"
run "#40 the tab row scrolls again" "#40" \
    "sed -i 's/^                PrimaryTabRow(selectedTabIndex = currentPage) {$/                PrimaryScrollableTabRow(selectedTabIndex = currentPage, edgePadding = 0.dp) {/' $K/MainActivity.kt"
run "#40 the tab's name clears before the selectable" "#40" \
    "sed -i 's/^            .clearAndSetSemantics { contentDescription = title }$/            .fillMaxWidth()/' $K/MainActivity.kt"
# THE BREAK DOES NOT NAME THE FONT SIZE (2026-12-28). This case used to match the auto-size line exactly, including
# `minFontSize = 6.sp`; the app raised that floor to 10.sp, the sed matched nothing, the tree stayed intact, #40 kept
# passing and the case printed NOT CAUGHT while the rule was fine - the seventh stale case in this suite and the same
# shape as the other six. Anchored on the call instead of its arguments, so a size that moves does not disarm it.
run "#40 the tab label is a fixed size again" "#40" \
    "sed -i 's/^\( *\)autoSize = WholeWordsAutoSize(.*)$/\1softWrap = true/' $K/MainActivity.kt"
run "#40 the auto-size lets a word break across lines" "#40" \
    "sed -i 's/ \&\& laid.multiParagraph.intrinsics.minIntrinsicWidth <= constraints.maxWidth$//' $K/MainActivity.kt"
run "#42 an unused engine is left unheld again" "#42" \
    "sed -i 's/        secondWave = (0 until count).filter { it !in first }/        secondWave = emptyList()/' $K/EasyVoiceTtsService.kt"
run "#42 the second wave is never started" "#42" \
    "sed -i 's/            for (myIndex in rest) startEngineClient(myIndex)$/            rest.size/' $K/EasyVoiceTtsService.kt"
run "#42 BIND_ABOVE_CLIENT is used" "#42" \
    "sed -i '\$i\    val evAbove = android.content.Context.BIND_ABOVE_CLIENT' $K/EasyVoiceTtsService.kt"
run "#42 the keep-alive gets capabilities again" "#42" \
    "sed -i '\$i\    val evCaps = android.content.Context.BIND_INCLUDE_CAPABILITIES' $K/EasyVoiceTtsService.kt"
run "#42 the Piper bridge binds nothing at load" "#42" \
    "sed -i 's/        if ((\*env)->RegisterNatives(env, cls, \&methods\[i\], 1) != JNI_OK) (\*env)->ExceptionClear(env);/        (void) methods;/' app/src/main/cpp/piper_bridge.c"
run "#43 a download installs a voice ONNX Runtime refuses" "#43" \
    "sed -i 's/if (PiperEngine.cannotOpen(modelFile(ctx, voice.key))) {/if (false) {/' $K/PiperVoices.kt"
run "#43 a Cancel during the open check still installs" "#43" \
    "sed -i '/kotlin.coroutines.coroutineContext.ensureActive()/d' $K/PiperVoices.kt"
run "#43 a voice on the phone is checked where speech waits" "#43" \
    "sed -i 's/splitThread.post { checkOpens(ctx, key) }/checkOpens(ctx, key)/' $K/PiperEngine.kt"
run "#43 a missing kernel is no refusal" "#43" \
    "sed -i '/OrtErrorCode.ORT_NOT_IMPLEMENTED/d' $K/PiperEngine.kt"
run "#43 the bundle ignores the smaller ONNX Runtime" "#43" \
    "sed -i 's/gradle-retry.sh :app:bundleRelease \$EV_ORT_ARG/gradle-retry.sh :app:bundleRelease/' .github/workflows/build.yml"
run "#43 ONNX Runtime's telemetry provider is back while its natives are gone" "#43" \
    "sed -i '/onnxruntime_telemetry_initializer/{n;s/tools:node=\"remove\"/tools:node=\"merge\"/}' app/src/main/AndroidManifest.xml"
run "#43 the app reads the core tables without XZ" "#43" \
    "sed -i 's/ZipInputStream(XZInputStream(ctx.assets.open(CORE_ASSET).buffered()).buffered(1 shl 16))/ZipInputStream(ctx.assets.open(CORE_ASSET).buffered())/' $K/PiperEngine.kt"
run "#43 the APK deflates the xz data again" "#43" \
    "sed -i '/androidResources { noCompress += \"xz\" }/d' app/build.gradle.kts"
run "#43 the whole eSpeak data could ship again" "#43" \
    "sed -i 's/the whole eSpeak NG data would ship again/whatever/' app/build.gradle.kts"
run "#44 unfinished Piper folders are never cleaned" "#44" \
    "sed -i '/PiperVoices.deleteUnfinished(ctx)/d' $K/InAppVoices.kt"
run "#44 the clean-up decides outside the lock" "#44" \
    "sed -i 's/^            synchronized(filesLock) {$/            run {/; s/return@synchronized/return@run/' $K/PiperVoices.kt"
run "#44 the clean-up may take a download" "#44" \
    "sed -i 's/if (downloadsFlow.value.containsKey(key) || jobs/if (jobs/' $K/PiperVoices.kt"
run "#44 a download registers outside the lock" "#44" \
    "sed -i 's/synchronized(filesLock) { downloadsFlow.update { it + (voice.key to Progress(0, voice.downloadSize)) } }/downloadsFlow.update { it + (voice.key to Progress(0, voice.downloadSize)) }/' $K/PiperVoices.kt"
run "#44 a deleted voice's folder goes beside its split" "#44" \
    "sed -i 's/splitThread.post { then() }/then()/' $K/PiperEngine.kt"
run "#45 the Test waits on the synthesis thread again" "#45" \
    "sed -i 's/^                if (chunkAppVoice != null) awaitAppEngineStarting(chunk.forcedEngine ?: \"\")\$/&\\n                else if (bypassed) awaitAppEngineStarting(chunk.forcedEngine ?: \"\", \" (Test)\")/' $K/EasyVoiceTtsService.kt"
run "#45 an engine's answer no longer reaches the screen" "#45" \
    "sed -i '/^        engineEventsFlow.update { it + 1 }\$/d' $K/EasyVoiceTtsService.kt"
run "#45 speakTest speaks without asking whenReady" "#45" \
    "sed -i 's/if (whenReady != null \&\& whenReady(row.pkg) {/if (whenReady != null \&\& false \&\& whenReady.toString().isEmpty() {/' $K/VoiceRows.kt"
run "#45 Voice setup passes no gate" "#45" \
    "sed -i 's/testWhenReady = { enginePkg, retry ->/testWhenReadyX = { enginePkg, retry ->/' $K/VoiceSetupActivity.kt"
run "#49 a compiled dictionary is not checked against the manifest" "#49" \
    "sed -i 's/made.length() != one.dictSize/false/' $K/PiperEngine.kt"
run "#49 the build does not compile eSpeak NG's sources first" "#49" \
    "sed -i \"s/compiled from eSpeak NG's own sources is not/compiled/\" tools/ci/espeak-data.py"
run "#49 a download is marked installed before its language is set up" "#49" \
    "sed -i '/PiperEngine.awaitLanguage(ctx/d' $K/PiperVoices.kt"
run "#49 English stops coming with every language" "#49" \
    "sed -i 's/private const val SHARED_LANGUAGE = \"en\"/private const val SHARED_LANGUAGE = \"xx\"/' $K/PiperEngine.kt"
run "#49 a downloaded file is not checked against the catalogue" "#49" \
    "sed -i 's/PiperVoices.hexDigest(local, MessageDigest.getInstance(\"SHA-256\")) == need.sha256/true/' $K/PiperEngine.kt"
run "#49 the language data comes from somewhere else" "#49" \
    "sed -i 's|raw.githubusercontent.com/espeak-ng/espeak-ng/|example.invalid/|' $K/PiperEngine.kt"
run "#49 a failed fetch deletes every language's sources again" "#49" \
    "sed -i '0,/^            deleteOwnSources(dir, one)$/s//            sources.deleteRecursively()/' $K/PiperEngine.kt"
run "#49 the clean-up deletes nothing" "#49" \
    "perl -0pi -e 's/(private fun deleteOwnSources\\(dir: File, one: LanguageData\\) \\{)\\n.*?\\n    \\}/\$1\\n    }/s' $K/PiperEngine.kt"
run "#49 the clean-up takes the whole dictsource directory" "#49" \
    "perl -0pi -e 's/(private fun deleteOwnSources\\(dir: File, one: LanguageData\\) \\{\\n)/\$1        File(dir, \"dictsource\").deleteRecursively()\\n/' $K/PiperEngine.kt"
run "#50 onDone ends the utterance without the hand-over mark" "#50" \
    "sed -i 's/synchronized(chunkQueue) { !handingAhead \&\& ahead.get() == null/synchronized(chunkQueue) { ahead.get() == null/' $K/EasyVoiceTtsService.kt"
run "#50 a queue-ahead pop does not mark the hand-over" "#50" \
    "sed -i 's/^                handingAhead = true\$//' $K/EasyVoiceTtsService.kt"
run "#50 cancelAhead clears ahead outside the queue monitor" "#50" \
    "sed -i 's/val queued = synchronized(chunkQueue) {\$/val queued = run {/' $K/EasyVoiceTtsService.kt"
run "#50 a retried chunk goes back after its utterance ended" "#50" \
    "sed -i '0,/synchronized(chunkQueue) { if (myGeneration == synthesisGeneration) chunkQueue.add(0, pair) }/s//synchronized(chunkQueue) { chunkQueue.add(0, pair) }/' $K/EasyVoiceTtsService.kt"
run "#51 the APK is replaced without comparing its bytes" "#51" \
    "sed -i 's/    assert a.read(n) == b.read(n), n + \": bytes changed\"/    pass/' tools/ci/zopfli-apks.sh"
run "#51 the APKs are recompressed after the signature check" "#51" \
    "perl -0pi -e 's/(      - name: Recompress the APKs with Zopfli and sign them again\n.*?\n.*?\n.*?\n.*?\n.*?\n)//s; s/(      - name: Publish APK to GitHub Release)/      - name: Recompress the APKs with Zopfli and sign them again\n        run: bash tools\/ci\/zopfli-apks.sh EasyVoice-x.apk\n\n\1/' .github/workflows/build.yml"
run "#56 the picked key is read without a bound" "#56" \
    "sed -i 's/ctx.contentResolver.openInputStream(uri)?.use { KeyBytes.readAtMost(it) }/ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }/' sender/src/main/java/com/sachinbaria/easyvoice/sender/SenderActivity.kt"
run "#56 Firebase starts with the process again" "#56" \
    "perl -0pi -e 's/(android:name=\"com.google.firebase.provider.FirebaseInitProvider\"\\s*android:authorities=\"[^\"]*\")\\s*tools:node=\"remove\"/\\1/' app/src/main/AndroidManifest.xml"
run "#56 the service starts announcements in onCreate too" "#56" \
    "sed -i 's/^    private fun startupScan() {$/    private fun x56() { Announcements.refresh(applicationContext, \"onCreate\") }\n    private fun startupScan() {/' $K/EasyVoiceTtsService.kt"
run "#56 Firebase starts though switched off" "#56" \
    "sed -i '/^        if (!want \&\& applied == APPLIED_OFF) return$/d' $K/Announcements.kt"
run "#56 the sender sends to another topic" "#56" \
    "sed -i 's/const val TOPIC = \"announcements\"/const val TOPIC = \"news\"/' sender/src/main/java/com/sachinbaria/easyvoice/sender/FcmSender.kt"
run "#56 shown without the notification permission" "#56" \
    "sed -i 's/ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED/false/' $K/Announcements.kt"
run "#56 the sender follows a redirect with a credential" "#56" \
    "sed -i '/connection.instanceFollowRedirects = false/d' sender/src/main/java/com/sachinbaria/easyvoice/sender/FcmSender.kt"
run "#57 the load path depends on logging again" "#57" \
    "sed -i 's/^            if (wrapper.voiceName.isNotEmpty() \&\& !wrapper.currentVoiceKnown) {$/            if (wrapper.voiceName.isNotEmpty() \&\& !wrapper.currentVoiceKnown \&\& !EasyVoiceLogger.loggingOn) {/' $K/EasyVoiceTtsService.kt"
run "#57 the retired first-sound timing comes back" "#57" \
    "sed -i 's/^    private fun loadVoiceImpl(pkg: String, locale: java.util.Locale, variant: String, dedicated: Boolean, exact: Boolean = false) {$/&\n        val firstSound = java.util.concurrent.atomic.AtomicLong()/' $K/EasyVoiceTtsService.kt"
run "#57 the routing listener drops the first sound" "#57" \
    "sed -i '/override fun onAudioAvailable(id: String?, audio: ByteArray?) { route(id).onAudioAvailable(id, audio) }/d' $K/EasyVoiceTtsService.kt"
run "#55 a download starts with no room check" "#55" \
    "sed -i 's/^                if (!roomFor(ctx, voice.downloadSize)) {$/                if (false) {/' $K/PiperVoices.kt"
# AND THE BREAK DOES NOT NAME THE VARIABLE EITHER (2026-12-28). It matched `info.size` exactly and stopped applying
# when the app renamed it to `size`, so the case printed NOT CAUGHT while the check was fine - the same shape as #40.
# Any `if (... received < ...) {` is the comparison #55 asserts, so that is what this breaks.
run "#55 a cut-short body said as damage" "#55" \
    "sed -i -E 's/^(\s*)if \([^)]*received < [^)]*\) \{/\1if (false) {/' $K/PiperVoices.kt"
run "#55 the stored names keep the old phone language" "#55" \
    "sed -i 's/^            val again = shownIn != storedNamesIn$/            val again = false/' $K/LangStore.kt"
run "#90 the message is not kept at all" "#90" \
    "sed -i '/AnnouncementInbox.record(ctx, title, body, messageId,/d' $K/Announcements.kt"
run "#90 a dialog message also posts a notification" "#90" \
    "sed -i 's/if (mode == MODE_DIALOG) {/if (false) {/' $K/Announcements.kt"
run "#90 a message with no mode stops being a notification" "#90" \
    "sed -i 's/?: MODE_NOTIFICATION/?: MODE_DIALOG/' $K/Announcements.kt"
run "#90 the answer is not per message" "#90" \
    "sed -i 's/onDismissForever = { AnnouncementInbox.dismissForever(context, entry.id) }/onDismissForever = { AnnouncementInbox.dismissForever(context, \"\") }/' $K/AnnouncementDialog.kt"
run "#89 the notice stops being drawn from the download map" "#89" \
    "sed -i 's/downloadsFlow.collect { map -> bestEffort { syncNotices(app, map) } }/downloadsFlow.collect { map -> bestEffort { } }/' $K/PiperVoices.kt"
run "#54 Cancel leaves the read blocked" "#54" \
    "sed -i 's/        scope.launch { conn.disconnect() }/        conn.hashCode()/' $K/PiperVoices.kt"
run "#54 the read's IOException after a Cancel said as a failure" "#54" \
    "sed -i '/^                if (!isActive) return@launch$/d' $K/PiperVoices.kt"
run "#54 a second download of a voice while the first lives" "#54" \
    "sed -i 's/^        if (jobs.putIfAbsent(voice.key, job) != null) { job.cancel(); return }$/        if (jobs[voice.key]?.isActive == true) { job.cancel(); return }; jobs[voice.key] = job/' $K/PiperVoices.kt"
run "#53 a screen opens without taking the saved scan" "#53" \
    "sed -i 's/^            if (restored != null) EngineFinder.applyMemory(restored)$//' $K/LangStore.kt"
run "#53 the service waits for the saved scan" "#53" \
    "sed -i 's/LangStore.ensureSettings(applicationContext, settings)/LangStore.ensureLoaded(applicationContext)/' $K/EasyVoiceTtsService.kt"
run "#53 the stored list shown without names" "#53" \
    "sed -i 's/if (again || entry.displayName.isEmpty()) entry.displayName = name/if (again || entry.displayName.isEmpty()) entry.toString()/' $K/LangStore.kt"
run "#52 dedicated engines read only by the service again" "#52" \
    "sed -i '/EasyVoiceTtsService.dedicatedEnginesFlag = (settings\\[booleanPreferencesKey(\"dedicated_engines\")\\] ?: false)/d' $K/LangStore.kt"
run "#52 the language list written though never held" "#52" \
    "sed -i 's/^        if (languagesKnown) putLanguages(editor, snapshot())\$/        putLanguages(editor, snapshot())/' $K/LangStore.kt"
# THE OLD ANCHOR IS GONE (2026-12-27). This deleted a line reading `if (!languagesKnown) return`, and the guard
# is now a block with the notice inside it, so the sed matched nothing and the case printed "the check for #52
# does not fire" while the rule was fine. The break now removes the guard in its current shape, and the case says
# to re-point it rather than delete it if that shape changes too.
run "#52 persistLanguages without its guard" "#52" \
    "sed -i 's/^        if (!languagesKnown) {$/        if (false) {/' $K/LangStore.kt"
run "#48 the telemetry provider is left in the manifest" "#48" \
    "perl -0pi -e 's/(android:name=\"ai.onnxruntime.TelemetryInitializer\"\\s*android:authorities=\"[^\"]*\")\\s*tools:node=\"remove\"/\\1/' app/src/main/AndroidManifest.xml"
run "#47 an engine missing before the walk is added to the pool" "#47" \
    "sed -i 's/if (!initDone || initializingIndex < walkList.size) return/if (initializingIndex < walkList.size) return/' $K/EasyVoiceTtsService.kt"
run "#47 the walk-begun flag is never set" "#47" \
    "sed -i 's/^        initDone = true\$//' $K/EasyVoiceTtsService.kt"
run "#46 the process start no longer sets the log file" "#46" \
    "sed -i '/^        EasyVoiceLogger.init(context)\$/d' $K/LangStore.kt"
run "#46 init replaces a file already set" "#46" \
    "sed -i '/^        if (logFile != null) return\$/d' $K/EasyVoiceLogger.kt"
run "#40 Configuration has no fixed row of its own two tabs" "#40" \
    "sed -i 's/SecondaryTabRow(selectedTabIndex = configTab) {/PrimaryScrollableTabRow(selectedTabIndex = configTab) {/' $K/MainActivity.kt"
run "#40 a swipe walks into Configuration's own tabs again" "#40" \
    "sed -i 's/                            onNext = { if (currentPage < pageTitles.lastIndex) currentPage++ },/                            onNext = { if (currentPage == 1 \&\& configTab == 0) configTab = 1 else if (currentPage < pageTitles.lastIndex) currentPage++ },/' $K/MainActivity.kt"
run "#41 the Piper chunk queued ahead is not held" "#41" \
    "sed -i 's/^                held = true)$/                held = false)/' $K/EasyVoiceTtsService.kt"
run "#41 promote never lets the held chunk play" "#41" \
    "sed -i 's/try { PiperEngine.startHeld(piper) }/try { piper.hashCode() }/' $K/EasyVoiceTtsService.kt"
run "#41 promote lets it play without the commit" "#41" \
    "sed -i 's/if (ok) speakingPkg = queued.wrapper.pkg/if (ok) piperAheadGeneration = -1/' $K/EasyVoiceTtsService.kt"
run "#41 a take-back leaves the Piper chunk in the player" "#41" \
    "sed -i 's/try { PiperEngine.cancel(piper) }/try { piper.hashCode() }/' $K/EasyVoiceTtsService.kt"
run "#41 an interrupt behind another engine does not stop Piper" "#41" \
    "sed -i 's/InAppVoices.stop(PiperVoices.ENGINE, orderOf(stoppingGeneration))/InAppVoices.isInApp(PiperVoices.ENGINE)/' $K/EasyVoiceTtsService.kt"
run "#41 the player starts a held chunk" "#41" \
    "sed -i '/^            if (!next.item.released) return$/d' $K/InAppPlayer.kt"
run "#41 the player plays a taken-back chunk" "#41" \
    "sed -i 's/private fun dead(item: Item) = stopped(item.order) || item.cancelled/private fun dead(item: Item) = stopped(item.order)/' $K/InAppPlayer.kt"
run "#37 opening the app recalls the reader before Easy Voice holds its engines" "#37" \
    "sed -i 's/EasyVoiceTtsService.recallWhenBound(this, \"app opened\")/EasyVoiceTtsService.recallScreenReader(this, \"app opened\")/' $K/MainActivity.kt"
run "#37 the update recalls the reader before the service starts" "#37" \
    "sed -i 's/^            recallWhenBound(app, \"Easy Voice was updated\")$/            recallScreenReader(app, \"Easy Voice was updated\")\\n&/' $K/EasyVoiceTtsService.kt"
run "#37 the recall no longer waits for the walk" "#37" \
    "sed -i 's/if (initializingIndex < walkList.size || enginePool.isEmpty()) {/if (false) {/' $K/EasyVoiceTtsService.kt"
run "#37 the empty walk recalls the reader with nothing held" "#37" \
    "sed -i 's/^            startupScan()$/            startupScan(); recallScreenReader(this, \"its engines are ready\")/' $K/EasyVoiceTtsService.kt"
run "#37 the asked-for recall is never made" "#37" \
    "sed -i 's/intent?.getStringExtra(EXTRA_RECALL)?.let { recallWhenEveryEngineIsHeld(it) }/intent?.getStringExtra(EXTRA_RECALL)/' $K/EasyVoiceTtsService.kt"
run "#37 a deferred recall drops its reason" "#37" \
    "sed -i 's/if (pendingRecallWhy == null) pendingRecallWhy = why/pendingRecallWhy = pendingRecallWhy/' $K/EasyVoiceTtsService.kt"
run "#37 the walk's end no longer recalls the reader" "#37" \
    "sed -i 's/recallScreenReader(this, recallWhy)/startupScan()/' $K/EasyVoiceTtsService.kt"
run "#12 grow build.yml past the ceiling" "#12" \
    "head -c 500000 /dev/zero | tr '\\0' '#' >> .github/workflows/build.yml"
run "put a CLD3 source back in CMakeLists" "a CLD3/protobuf build input" \
    "sed -i 's|    \${CLD2_DIR}/cldutil.cc|    \${CLD3_DIR}/nnet_language_identifier.cc\\n    \${CLD2_DIR}/cldutil.cc|' app/src/main/cpp/CMakeLists.txt"
# THE OLD ANCHOR WAS DELETED (2026-12-27). It rewrote `wrapper.answered = answered`, and 23f796d7 deleted
# `answered` outright, so like #39 this case had been reporting "the check does not fire" for a rule that is
# alive. The break now makes a keep/release decision read the scan's saved list, which is exactly what #60
# forbids.
run "#60 a keep/release decision reads the scan's saved list" "#60" \
    "perl -0pi -e 's/(private fun releaseHeldEngine\\(pkg: String, why: String\\): Boolean \\{)/\$1\\n        val evList = EngineFinder.knownVoices/' $K/EasyVoiceTtsService.kt"
run "#73 the synthesis thread is released before the client is answered" "#73" \
    "sed -i 's|^        finishCallback(callback, TextToSpeech.ERROR_SYNTHESIS, spoken = true)\$|        synchronized(syncLock) { endedByEngine = callback; isStopped = true; syncLock.notifyAll() }\\n&|' $K/EasyVoiceTtsService.kt"
run "#74 a clearing node is followed by a clickable" "#74" \
    "sed -i 's|^\( *\)\.clearAndSetSemantics { contentDescription = options\[index\] }$|\1.clearAndSetSemantics { contentDescription = options[index] }\n\1.clickable { }|' $K/ModesScreen.kt"
# AND WITH A COMMENT IN BETWEEN, which is how this code is actually written: a note between two links of a chain must
# not end the chain for the check, and a note that merely NAMES a modifier must not start a violation. Both directions
# are one case each, because the first version of #74 got both wrong.
run "#74 a comment between the clearing node and a selectable" "#74" \
    "perl -0pi -e 's{(\n(\s+)\.clearAndSetSemantics \{ contentDescription = options\[index\] \})}{\$1\n\$2// a note\n\$2.selectable(selected = true, role = Role.RadioButton) { }}' $K/ModesScreen.kt"
# THE OTHER DIRECTION, and it needs its own shape: a case that must NOT fire cannot go through run(), which asserts
# that it did. A comment naming a modifier is how this code explains itself, and it must stay legal.
printf '  %-52s ' "#74 a comment that only names a clickable is not a violation"
perl -0pi -e 's{(\n(\s+)\.clearAndSetSemantics \{ contentDescription = options\[index\] \})}{$1\n$2// .clickable would erase this, which is why it is not here}' $K/ModesScreen.kt
if [ "$(bash tools/check/invariants.sh 2>&1 | grep -c 'FAIL  #74')" = 0 ]; then
  echo "ok"
else
  echo "FIRED -- a comment alone is not a violation, and this check says it is"
  fail=1
fi
git checkout -q -- .
# #75's two shapes, because it pins two: a bare return on the flags, and a bare return on a failed commit. Either one
# is a request the client is never told about, which is the defect t4e found on seven of twelve API levels.
run "#75 a dropped request is left with no answer" "#75" \
    "perl -0pi -e 's/if \(isStopped \|\| isFlushed\) \{ answerDropped\(\"stopped before the in-app voice took the chunk\"\); return \}/if (isStopped || isFlushed) return/' $K/EasyVoiceTtsService.kt"
run "#75 a failed commit is left with no answer" "#75" \
    "perl -0pi -e 's/if \(!ownCommitted\) \{ answerDropped\(\"stopped before the in-app voice committed the chunk\"\); return \}/if (!ownCommitted) return/' $K/EasyVoiceTtsService.kt"
# #76's three ends: a stage the record no longer has, a stage the engine stops writing, and a stage the report stops
# carrying. The measurement is only worth having if all three still line up, and it is asserted because the one
# before it (the first-sound timing, invariants #57) quietly lost its consumer and went away with a log line.
run "#76 a stage is dropped from the record" "#76" \
    "perl -0pi -e 's/\n *\@Volatile var frameMs = 0\.0//' $K/PiperEngine.kt"
run "#76 the engine stops writing a stage" "#76" \
    "perl -0pi -e 's/\n *stage\.loadNs = System\.nanoTime\(\) - loadStart//' $K/PiperEngine.kt"
run "#76 the report stops carrying a stage" "#76" \
    "perl -0pi -e 's/\n *\.put\(\"firstChunkMs\", ms\(stage\.firstChunkNs\)\)//' app/src/androidTest/java/com/sachinbaria/easyvoice/TtsLatencyTest.kt"

# #77 has one shape because it is one line: a framework drawable put back as a notification's small icon.
run "#77 a framework drawable as the small icon" "#77" \
    "perl -0pi -e 's/setSmallIcon\(R\.drawable\.ic_launcher_monochrome\)/setSmallIcon(android.R.drawable.ic_media_play)/' $K/EasyVoiceTtsService.kt"

# #90's link half (2026-12-31). Two cases because there are two ways to lose it: the link is not kept with the message at
# all, or it is kept and OK answers without opening it. The second is the one a later rewrite is likeliest to do - move
# the answer out of the button and forget what the button also did.
run "#90 the message's link is not kept with it" "#90" \
    "perl -0pi -e 's/            acknowledged = mode != MODE_DIALOG,\n            link = link\.orEmpty\(\)\)/            acknowledged = mode != MODE_DIALOG)/' $K/Announcements.kt"
run "#90 OK answers without opening the link" "#90" \
    "sed -i 's/^                openLink(context, entry.link)$/                Unit/' $K/AnnouncementDialog.kt"

echo
if [ "$fail" = 0 ]; then
  echo "EVERY CHECK FIRES"
  exit 0
fi
# A NOT CAUGHT LINE IS A BROKEN CASE UNTIL PROVED OTHERWISE (2026-12-27). Six of six NOT CAUGHT lines found
# by hand that day were cases whose break no longer applied - an anchor a later commit deleted, a line that
# needed /g once it appeared twice, a guard that became a block, two whose inner quotes truncated the third
# argument run() was given. Every one of them reported "the check does not fire" about a rule that was fine.
# The failure message says so, because a job that fails without saying it teaches the next reader to delete
# the rule - which is the one outcome this suite exists to prevent.
# THE ANNOTATION CARRIES THE FIRST BAD CASE (2026-12-29), so a red here names what to fix instead of saying only
# that something failed. It is printed before the ASLEEP text so the explanation still reads last in the log, and the
# count makes a single stale case distinguishable from a systematic break.
echo "::error::selftest: $bad case(s) failed; first: $first_bad"
cat <<'ASLEEP'
AT LEAST ONE CHECK IS ASLEEP

A NOT CAUGHT line above means THE CASE IS BROKEN UNTIL PROVED OTHERWISE - not that its rule is dead.
Six of six on 2026-12-27 were stale cases, not sleeping rules.

So: fix the case, then re-break the rule to prove it is alive. Do not delete the rule to make this green.
ASLEEP
exit 1

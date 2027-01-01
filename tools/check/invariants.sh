#!/usr/bin/env bash
# Check the mechanically-checkable rules in docs/INVARIANTS.md.
#
#   tools/check/invariants.sh
#
# Every rule in that document is there because breaking it produced a bug that
# took days to find. Most of them are one grep. This runs those, so "did I break
# one of the rules" is a question with an answer instead of a memory test.
#
# Rules that need judgement rather than a grep (#7 merged Compose nodes, #10 the
# ripple, #11 not deleting an announcement, #13 the copied quirks) are listed at
# the end as a reminder, not checked.
# THIS FILE'S OWN EDITS START THE GATE THAT RUNS IT (2026-12-25): app-compile.yml lists tools/check/** in its
# push paths. Before that, the script that guards the tree was the one file in the repository that could be
# edited without the gate that runs it ever running - no red, no green, no run.
set -u
# A CHECK MUST NOT FAIL BECAUSE OF THE PIPE, NOT THE PATTERN (2026-12-24). The comment below says every check counts
# matches rather than testing an exit code; most of them do not - they still read `printf ... | grep -q X`, and
# grep -q exits at its FIRST match, so a writer still holding more than a pipe buffer gets EPIPE. Under pipefail -
# which tools/ci/gradle-retry.sh sets, and bash passes to its children through SHELLOPTS - the pipeline then fails
# although the pattern WAS found. Build 51542933532 failed three invariants that way on a tree where every one held,
# and the same race shows up as six on this tree: #27 #29 #37 #38 #39 #43, every time, with pipefail on.
# `hasp` is the same question asked without the trap: grep -c reads its input to the end, so the writer is never cut
# off, and the answer is the same 0 (found) or 1 (not found). pipefail stays ON, because a pipeline whose writer's
# failure genuinely matters keeps its own status.
hasp() {
  local flags=()
  while [ $# -gt 0 ] && [ "${1#-}" != "$1" ]; do flags+=("$1"); shift; done
  local pat=$1; shift
  grep -c "${flags[@]}" -e "$pat" "$@" >/dev/null
}
# NOT pipefail. `something | grep -q x` exits as soon as grep finds a match,
# the upstream gets SIGPIPE and exits 141, and with pipefail THAT becomes the
# pipeline's status -- so a check would report "ok" precisely when it had found
# a violation. Every check here therefore counts matches instead of testing an
# exit code, and the negative tests below the script prove each one fires.

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$ROOT"
KT=app/src/main/java/com/sachinbaria/easyvoice
SERVICE=$KT/EasyVoiceTtsService.kt

fail=0
ok()   { printf '  ok    %s\n' "$1"; }
bad()  { printf '  FAIL  %s\n' "$1"; fail=1; }

echo "invariants (docs/INVARIANTS.md)"

# --- 1. every language-list rebuild pushes the language sets ---------------
# BOTH SPELLINGS. Every rebuild site used to write `languages.addAll(...)`
# directly; since 2026-09-10 they all go through LangStore.replaceAll(), which
# is what puts the swap under the list's monitor. Matching only the old spelling
# left this check scanning NOTHING -- the one remaining addAll is inside
# replaceAll itself, in LangStore.kt, which the loop below skips -- and
# selftest.sh caught it as "#1 NOT CAUGHT". A refactor can blind a checker
# without touching it; that is what the selftest is for.
# SINCE 2026-11-20 THE REBUILD LIVES IN LangStore.kt. ensureList is the one
# place a screen or the scan rebuilds the list (from the scan, for a mode), and
# it pushes at its own end; loadLanguages (the stored list) is called at two
# places in the service, each followed by a push. The old loop skipped
# LangStore.kt, so it scanned nothing again -- selftest's #1 negative still
# deleted a push from ModesScreen, which no longer has one, and reported "#1 NOT
# CAUGHT". A file-wide grep for the service is no test either: the service
# DEFINES pushLanguageSets(), so "the file mentions it" is always true. So the
# order is checked inside the functions themselves:
#   ensureList                 replaceAll(...) then pushLanguageSets()
#   reloadLanguagesIfMissing   loadLanguages(...) then pushLanguageSets()
#   onCreate                   loadAllSettings(...) then pushLanguageSets()
# loadLanguages may be called only from loadAllSettings and
# reloadLanguagesIfMissing, and a rebuild written anywhere else outside
# LangStore.kt must push in its own file (a call, not the definition).
missing=$(python3 - "$KT" <<'PY'
import os, re, sys
kt = sys.argv[1]
def body(path, head):
    t = open(path, encoding="utf-8").read()
    i = t.find(head)
    if i < 0: return None
    j = t.index("{", i); d = 0
    while True:
        c = t[j]
        if c == "{": d += 1
        elif c == "}":
            d -= 1
            if d == 0: break
        j += 1
    return "\n".join(l for l in t[i:j].split("\n") if not l.strip().startswith("//"))
def after(b, first, then):
    if b is None: return False
    r = b.find(first)
    return r >= 0 and b.find(then, r + len(first)) >= 0
svc = os.path.join(kt, "EasyVoiceTtsService.kt"); ls = os.path.join(kt, "LangStore.kt")
miss = []
# 2026-12-29: a rebuild no longer pushes from the screen's thread. It asks the service to bring its language state up
# to date (languageStateChanged -> ensureLanguageState), which pushes the sets and the hints when listVersion really
# moved - and replaceAll only moves it when the content differs, so a rebuild that changed nothing pushes nothing.
# Either token satisfies the rule; what the rule is about is that no rebuild is left with nothing told.
PUSH = ("pushLanguageSets()", "languageStateChanged(", "ensureLanguageState(")
def pushed(b, first):
    return any(after(b, first, tok) for tok in PUSH)
if not pushed(body(ls, "fun ensureList("), "replaceAll("): miss.append("ensureList")
if not after(body(svc, "fun reloadLanguagesIfMissing("), "loadLanguages(", "pushLanguageSets()"): miss.append("reloadLanguagesIfMissing")
if not pushed(body(svc, "override fun onCreate("), "loadAllSettings("): miss.append("onCreate")
for name in sorted(os.listdir(kt)):
    if not name.endswith(".kt"): continue
    path = os.path.join(kt, name); text = open(path, encoding="utf-8").read()
    lines = [l for l in text.split("\n") if not l.strip().startswith("//")]
    code = "\n".join(lines)
    if "LangStore.loadLanguages(" in code:
        allowed = (body(svc, "fun loadAllSettings(") or "") + (body(svc, "fun reloadLanguagesIfMissing(") or "")
        if name != "EasyVoiceTtsService.kt" or code.count("LangStore.loadLanguages(") != allowed.count("LangStore.loadLanguages("):
            miss.append(name + ":loadLanguages")
    if name != "LangStore.kt" and re.search(r"languages\.addAll|LangStore\.replaceAll\(", code):
        if not any("pushLanguageSets()" in l and "fun pushLanguageSets" not in l for l in lines):
            miss.append(name)
print(" ".join(miss))
PY
)
[ -z "$missing" ] && ok "#1  every rebuild site pushes the language sets" \
                  || bad "#1  rebuild without pushLanguageSets(): $missing"

# --- 2. hints only on a rebuild, never per utterance -----------------------
n=$(awk '/\/\/  SYNTHESIS /,/\/\/  SHUTDOWN/' $SERVICE | grep -c "pushLanguageSets")
[ "$n" = 0 ] && ok "#2  the synthesis path pushes detect sets only" \
             || bad "#2  pushLanguageSets called from the synthesis path ($n times) -- must be pushDetectSetsOnly"

# --- 3. never hold LangStore.languages while taking another lock -----------
# Brace-aware, because a flat window cannot tell "inside the block" from "three
# lines after it" -- and the correct shape is exactly the latter.
if python3 tools/check/nested_locks.py; then
  ok "#3  no lock nested inside the language-list monitor"
else
  bad "#3  a lock nested inside the language-list monitor -- ABBA deadlock"
fi

# --- 4. no runtime preference read on the synthesis path -------------------
# Since 2026-10-07 the settings are DataStore, so a read can also be the
# snapshot itself -- LangStore.prefs( or settingsStore -- which the old
# `prefs.` pattern does not see.
stray=$(awk '/\/\/  SYNTHESIS /,/\/\/  SHUTDOWN/' $SERVICE |
        sed 's://.*::' |
        grep -oE "LangStore\.prefs\(|LangStore\.loggingEnabled\(|settingsStore" | sort -u || true)
[ -z "$stray" ] && ok "#4  synthesis path reads statics only" \
                || bad "#4  runtime preference read on the synthesis path: $stray"

# --- 4b. the SETTINGS UI reads and writes the statics, never the preferences --
# The other half of #4, and the owner asked for it in so many words on
# 2026-09-02: "sab kuchh static rakho ... static wala bahut andar hi andar apply
# ho jata hai". It is AutoTTS's own design: c3.k writes AutoTtsService's fields
# directly and c3.n.v() persists them later, at onPause.
#
# Why it matters, from the bug that produced the rule: preferences hold what was
# last PERSISTED, the statics hold what the user has just CHOSEN, and the two
# only converge when persistAll runs. A screen that reads a flag back out of
# preferences therefore shows the value from before the current edit, and the
# service keeps speaking with the one the user has already changed.
#
# THE RULE IS ON THE KEYS THEMSELVES (2026-10-08). The service loads through
# LangStore.loadModeLangs/loadMode/loadFlags as the screens do, so a screen that
# wanted a setting from storage would name its KEY on the DataStore snapshot.
# Only LangStore.kt (its loaders and persist functions) may name one -- the
# logging switch included, which LangStore reads and saves for the service and
# the screens (loggingEnabled / persistLogging).
settings_keys='auto_mode|auto_mode_language|dual_mode_language|mixed_mode_latin_language|mixed_mode_non_latin_language|number_mode_language|punc_mode_language|emoji_mode_language|number_specific_language|punc_specific_language|emoji_specific_language|locale_spans|strip_audio_attr|force_accessibility_stream|show_notification|disable_advanced_detection|quick_character_reading|punctuation_with_sentence|smart_number_reading|smart_number_reading_group_size|backup_languages|logging_enabled|last_exit_logged|speech_on_phone_speaker|per_app_voice|dedicated_engines'
uiread=$(for f in $KT/*.kt; do
           case "$f" in
             */LangStore.kt) continue ;;
           esac
           sed 's://.*::' "$f" | hasp -E "PreferencesKey\(\"($settings_keys)\"\)" && echo "$f"
         done)
[ -z "$uiread" ] && ok "#4b settings live in statics -- only LangStore's loaders read their keys" \
                 || bad "#4b a setting's key is read outside LangStore's loaders:$uiread"

# --- 4c. the settings are DataStore and nothing else ------------------------
# Owner, 2026-10-08: "shared preferences, retry ... kuchh bhi purana nahin
# rakhna". The old key-value store is gone from the app entirely -- no store of
# its own, no migration out of it -- and the settings read follows the DataStore
# guide exactly: catch the IOException, emit emptyPreferences(), and NO second
# read. Comments are stripped first; the history is allowed to name what went.
old_store=$(for f in $KT/*.kt "$ROOT"/app/src/androidTest/java/com/sachinbaria/easyvoice/*.kt; do
              sed 's://.*::' "$f" | hasp -E "SharedPreferences|getSharedPreferences|PreferenceManager|SharedPrefs" && echo "$f"
            done)
retry=$(sed 's://.*::' $KT/LangStore.kt | grep -nE "\.retry(When)?\(" || true)
[ -z "$old_store$retry" ] && ok "#4c settings are DataStore only -- no old store, no retried read" \
                          || bad "#4c the old settings store or a retried settings read is back:$old_store $retry"

# --- 5. announceForAccessibility is banned --------------------------------
n=$(grep -rc "announceForAccessibility" $KT | awk -F: '{s+=$2} END{print s+0}')
[ "$n" = 0 ] && ok "#5  no announceForAccessibility" \
             || bad "#5  announceForAccessibility is deprecated and banned ($n)"

# --- 6. an ACCESSIBLE NAME must not contain its own role word or its state --
# Only accessibility names count. Ordinary prose on screen may of course say
# "no voice is selected"; what must not happen is a contentDescription that
# names the role the service already appends, or that puts state in the name.
# Comments are stripped first -- several of them quote the very strings this
# looks for, because that is where the rule was written down.
#
# There is NO exemption any more. "Show selected" used to be carved out here:
# the Languages filter chip's visible label contained the state, and WCAG 2.5.3
# Label in Name meant it could not be fixed by editing the contentDescription
# alone. On 2026-09-02 the owner asked for the accessibility attributes to be
# put right everywhere, so the visible label and the name became "My languages"
# together and the carve-out went with them. Do not add another one: if a label
# genuinely has to carry a state word, that is a UI wording decision and belongs
# to the owner, not to a grep -v.
names=$(grep -rh "contentDescription *=\|stateDescription *=" $KT |
        sed 's://.*::' |
        grep -oE '"[^"]*"' |
        grep -iE '\b(button|checkbox|dropdown|radio|slider|tab)\b|\b(checked|unchecked|selected|unselected)\b' |
        sort -u || true)
[ -z "$names" ] \
  && ok "#6  no accessible name carries its own role word or state" \
  || bad "#6  accessible name carries a role word or state: $names"

# --- 8. no lazy list inside a DropdownMenu ---------------------------------
# Comments are stripped: VoiceScreen carries a banner that says in words why a
# LazyColumn must never come back here, and that is not a violation.
#
# `DropdownMenu(` is a SUBSTRING of `ExposedDropdownMenu(`, so this covers both
# the plain menu in ConfigurationScreen and the Material one VoiceScreen moved
# to on 2026-09-03. The NEGATIVE TEST used to patch VoiceScreen's plain
# DropdownMenu and stopped matching anything when that migration happened, which
# is why selftest reported "#8 NOT CAUGHT" -- the check was fine, the test had
# gone stale. It points at ConfigurationScreen now.
n=$(sed 's://.*::' $KT/*.kt | grep -A 25 "DropdownMenu(" | grep -c "LazyColumn\|LazyRow")
[ "$n" = 0 ] && ok "#8  no lazy list inside a DropdownMenu" \
             || bad "#8  a lazy list inside a DropdownMenu ($n) -- it cannot answer intrinsics and throws"

# --- 26. the user interface is PURE JETPACK COMPOSE ------------------------
# Owner, 2026-09-10: "full Jetpack Compose user interface chahie, koi XML
# Android view ya fir kuchh bhi nahin". It already IS -- this makes it a rule
# instead of a fact that happens to hold today, because the way it would come
# back is one AndroidView() in one screen, and nothing would look wrong.
#
# THREE THINGS ARE CHECKED, and each is a different way in:
#   * res/layout*/ -- an inflatable View layout. There is no such directory.
#   * android.view.*  -- ANY of it. There is currently not one reference in the
#     whole app, test sources included.
#   * android.widget.*  -- ANY of it. Toast used to be carved out here (it renders in the system
#     process since API 30, so it is a system call like a notification rather than a View this app
#     inflates). The carve-out went on 2026-12-26 with the last Toast in the app: a Toast cannot be
#     given more time than LENGTH_LONG, so a message could leave the screen before the person reading
#     it had read it, and the app's messages are its own Compose surface now (InAppMessage.kt). A
#     Toast coming back fails here.
#   * setContentView / findViewById / LayoutInflater / AndroidView / ComposeView
#     -- the four ways a View gets into a Compose tree or a Compose tree into a
#     View one.
#
# Comments are stripped first, and that is not optional: ComposeTheme.kt and
# MainActivity.kt explain in prose what the accessibility delegate writes into
# info.className, and the words "android.widget.Button" in a sentence are not a
# widget.
#
# WHAT IS NOT CHECKED, because it is not UI and cannot be Compose: the vector
# drawables under res/drawable (Google's OWN current guidance is to download
# icon XML from fonts.google.com and use it with Icon + painterResource --
# material-icons is "no longer maintained or recommended"), the adaptive
# launcher icon (read by the launcher, another process), values/styles.xml (the
# WINDOW theme, read by the framework before any composition exists), and
# res/xml/ (tts_engine, provider_paths and data_extraction_rules are each
# required by a platform component that reads them, not by us).
layoutdirs=$(ls -d app/src/main/res/layout* 2>/dev/null | wc -l)
uisrc="$KT/*.kt app/src/androidTest/java/com/sachinbaria/easyvoice/*.kt"
viewrefs=$(sed 's://.*::' $KT/*.kt app/src/androidTest/java/com/sachinbaria/easyvoice/*.kt 2>/dev/null \
  | grep -oE "setContentView\(|findViewById|LayoutInflater|AndroidView\(|ComposeView|android\.view\.[A-Za-z]+|android\.widget\.[A-Za-z]+" \
  | wc -l)
if [ "$layoutdirs" = 0 ] && [ "$viewrefs" = 0 ]; then
  ok "#26 the UI is pure Compose -- no layout XML, no android.view, no AndroidView"
else
  bad "#26 an Android View is back (res/layout dirs: $layoutdirs, view refs: $viewrefs)"
fi

# --- 27. nothing may escape a framework entry point on the speaking path ---
# Added 2026-09-11, after the owner reported "achanak se bolna band ho jata hai".
#
# The three places the framework calls into us on the synthesis path are the ONE
# place an escaped Throwable is fatal rather than annoying:
#   onSynthesizeText   AOSP calls it from SynthesisSpeechItem.playImpl() on
#                      SynthHandler, a plain HandlerThread with no catch above
#                      it -- an escape kills the process, and a dead TTS engine
#                      process is a screen reader with no voice
#   onStop             its last two lines are what unpark the screen reader's
#                      ONE synthesis thread; an escape above them leaves that
#                      thread with nothing that can wake it
#   onEngineProcessGone  THE SERVICE-CONNECTION CALLBACKS ARE GONE (2026-12-24): the keep-alive binding was deleted,
#                      so there is no onServiceConnected/Disconnected/BindingDied/NullBinding to guard. The death path
#                      is now the client's own answer (getVoices/getLanguage null, speakRefused, the scan) and it
#                      lands in onEngineProcessGone, which carries its own catch for the same reason: it runs on the
#                      main looper, and an escape there is a process death and a screen reader with no voice.
#
# Each is checked for its own guard shape, so a refactor that removes one is a
# red build rather than a device report weeks later.
guarded=1
# onSynthesizeText must be nothing but the wrapper: delegate + catch Throwable.
sig=$(grep -n "override fun onSynthesizeText(" "$KT/EasyVoiceTtsService.kt" | head -1 | cut -d: -f1)
if [ -z "$sig" ]; then guarded=0
else
  # THE GUARD IS LOOKED FOR WHEREVER IT SITS IN THE METHOD (2026-12-24). This read the ten lines after the
  # signature. The tracing layer added three lines at the top of onSynthesizeText - mayAwaitEngine.set(true),
  # Trace.beginUtterance() and a Trace.note block - so the delegate and the catch moved to 4285 and 4286, and the
  # check called a method that still guards itself unguarded: the tip's own gate went red on correct code. The body
  # is taken to its closing brace instead. A window is a bet on how long a method is, and this one lost.
  body=$(awk -v s="$sig" 'NR>=s { o+=gsub(/\{/,"{"); c+=gsub(/\}/,"}"); print; if (o>0 && c>=o) exit }' "$KT/EasyVoiceTtsService.kt")
  echo "$body" | hasp "onSynthesizeTextImpl" || guarded=0
  echo "$body" | hasp "catch (ex: Throwable)" || guarded=0
  # AND THE DELEGATE IS THE FIRST THING THAT CAN THROW (2026-12-24). Presence is not the property: onSynthesizeText
  # ran `boostSynthesisThread()` BEFORE the try, and a throw there kills the process on the one entry point where
  # that is fatal. The ten-line window this check used never saw it, because the delegate and the catch were both
  # inside the window. So the statements before the delegate are checked against a list, and the list is written out
  # here - each entry with the reason it cannot throw - rather than matched as a pattern that happens to pass:
  #
  #   mayAwaitEngine.set(true)      a ThreadLocal set: stores the value, allocates nothing, calls nothing
  #   Trace.beginUtterance()        the tracing layer's own contract is that it never throws (Trace.kt: "tracing
  #   Trace.note(...) { ... }        must not be the reason the phone has no voice"); its entry points read one
  #                                 volatile flag before they do anything
  #   synthesizingNow = true        a field assignment on this instance
  #
  # Anything else before onSynthesizeTextImpl is a statement that could escape the guard, and the check names it.
  guardwhy=""
  # Only what runs BEFORE THE TRY can escape the guard; a statement inside it is guarded, which is the whole point.
  before=$(echo "$body" | sed 's://.*::' | awk '/try \{/{exit} {print}')
  offenders=$(echo "$before" | grep -vE '^[[:space:]]*$' |
              grep -vE '^[[:space:]]*(override fun onSynthesizeText\(|mayAwaitEngine\.set\(true\)|synthesizingNow = true|try \{|\}|Trace\.beginUtterance\(\)|Trace\.note\(|")' || true)
  if [ -n "$offenders" ]; then
    guarded=0
    guardwhy=$(echo "$offenders" | head -1 | sed 's/^ *//')
  fi
fi
# onStop must release in a finally.
grep -A 200 "override fun onStop() {" "$KT/EasyVoiceTtsService.kt" \
  | sed -n '1,200p' | hasp "} finally {" || guarded=0
# the client-answer death handler carries its own catch, and nothing has brought a ServiceConnection back.
conncatch=$(grep -cE "override fun on(ServiceConnected|ServiceDisconnected|BindingDied|NullBinding)\(" "$KT/EasyVoiceTtsService.kt")
[ "$conncatch" = 0 ] || guarded=0
grep -q "private fun onEngineProcessGone(pkg: String) {" "$KT/EasyVoiceTtsService.kt" || guarded=0
sed -n '/private fun onEngineProcessGone(pkg: String) {/,/^    }/p' "$KT/EasyVoiceTtsService.kt" | hasp "catch (ex: Throwable)" || guarded=0
if [ "$guarded" = 1 ]; then
  ok "#27 the framework entry points on the speaking path cannot let a Throwable escape"
else
  bad "#27 a framework entry point on the speaking path lost its guard (a throw there silences the phone)${guardwhy:+ -- $guardwhy runs before the delegate, outside the guard}"
fi

# --- 18. a heading is a plain Text; never give a Text a contentDescription ---
# The documented shape is exactly `Text(..., Modifier.semantics { heading() })`
# -- it is the example on developer.android.com's semantics page. A Text is a
# LEAF, so the delegate already sets info.text from it and it is already
# focusable; merging it buys nothing.
#
# contentDescription must not go on it. The api-defaults page: it "is mainly
# meant to be used for graphic elements, such as images. Material components,
# like Button or Text ... come with other predefined semantics" -- and in the
# View API contentDescription OVERRIDES the text, so on a Text it can only
# replace a label that was already correct.
#
# The opposite case is INVARIANTS #7 and is not this: a node that merges
# descendants AND has children has its contentDescription moved to a fake leaf
# child and its info.text taken from an empty unmerged config, so there the
# explicit name is required. Both were got wrong here on 2026-08-27, in the same
# change, in opposite directions.
n=$(sed 's://.*::' $KT/*.kt | python3 -c "
import re,sys
text = sys.stdin.read()
bad = 0
for m in re.finditer(r'semantics\s*(\([^)]*\))?\s*\{', text):
    depth, at = 0, m.end() - 1
    while at < len(text):
        if text[at] == '{': depth += 1
        elif text[at] == '}':
            depth -= 1
            if depth == 0: break
        at += 1
    body = text[m.end():at]
    if 'heading()' in body and 'contentDescription' in body:
        bad += 1
print(bad)
")
[ "$n" = 0 ] && ok "#18 headings are plain Texts, with no contentDescription" \
             || bad "#18 a heading also sets contentDescription ($n) -- a Text is a leaf and already named; that only overrides its own text"

# --- 17. an activity that PERSISTS must also LOAD ---------------------------
# AutoTTS has one settings screen and it does both (onCreate loads, onPause ->
# n.t persists). We split it into four activities that all persist, and Android
# restores only the TOP activity of a task after the process is killed -- so any
# of them can come back with statics at their declared defaults and write those
# over the user's real settings. Loading must be guarded, not unconditional:
# reloading over a live edit is its own bug. LangStore.ensureLoaded does both.
# Comments are stripped and matches are COUNTED, not tested by exit code. The
# first version of this check did neither and the selftest caught it asleep: the
# line above each call says "see LangStore.ensureLoaded", so deleting the call
# left the comment matching and the check still reported ok. Same trap as #6.
missing=""
for f in $(grep -rlnE "LangStore\.persist(All|VoiceSetup)" $KT); do
  case "$f" in */LangStore.kt|*/EngineFinder.kt) continue ;;   # not activities
  esac
  # named only in a comment (VoiceRows.kt describes Voice setup's save): no caller
  [ "$(sed 's://.*::' "$f" | grep -cE 'LangStore\.persist(All|VoiceSetup)\(')" = 0 ] && continue
  n=$(sed 's://.*::' "$f" | grep -c "LangStore\.ensureLoaded\|LangStore\.loadMode(")
  [ "$n" = 0 ] && missing="$missing $(basename $f)"
done
[ -z "$missing" ] && ok "#17 every activity that persists also loads first" \
                  || bad "#17 persists in onPause but never loads:$missing -- a fresh process would write defaults over real settings"

# --- 16. there is ONE detector, and it must stay that way ------------------
# CLD3 was removed on 2026-09-02 at the owner's instruction. Its arm had grown
# three guards of its own -- a reliability flag, a wrong-script rejection and a
# squeeze gate -- and all three are gone with it, so this checks that none of it
# comes back by accident: no CLD3 symbol, no second detector, no useCld3 flag.
# See CLAUDE.md, "CLD3 IS GONE", for why, and for the measurements that decided
# it. Comments are stripped, because that section quotes these very names.
strays=$(sed 's://.*::' $KT/*.kt |
         grep -oE '\b(cld3[A-Za-z]*|useCld3[A-Za-z]*|NNetLanguageIdentifier|isRomanisedTag)\b' |
         sort -u || true)
[ -z "$strays" ] \
  && ok "#16 CLD2 is the only detector -- no CLD3 symbol anywhere" \
  || bad "#16 CLD3 has come back: $strays"

# --- 14. a log tag is EasyVoiceLogger.TAG, or "TTS" at AutoTTS's own sites --
# AutoTTS logs under exactly two tags: "AutoTTS" everywhere (133 calls) and
# "TTS" at six -- the three audio-focus lines, the focus request, and the two
# notification-permission lines. Ours keeps the last two (the audio focus
# request went on 2026-10-15). EasyVoiceLogger.TAG is our "AutoTTS". Any
# OTHER literal is a mistake: `debug("TAG", ...)` shipped in localeFor and
# variantFor, which put the string "TAG" in the log file the owner attaches
# when reporting a problem. Comments are stripped so prose about tags is fine.
badtags=$(sed 's://.*::' $KT/*.kt |
          grep -oE 'EasyVoiceLogger\.[a-z]+\("[^"]*"' |
          grep -oE '"[^"]*"$' | grep -v '^"TTS"$' | sort -u || true)
[ -z "$badtags" ] \
  && ok "#14 every log tag is EasyVoiceLogger.TAG or AutoTTS's \"TTS\"" \
  || bad "#14 log call with a stray tag literal: $badtags"

# --- 28. a client-describing flag must not outlive the client --------------
# EngineWrapper carries fields that describe THE TextToSpeech OBJECT in `tts`
# rather than the engine package: currentVoice, currentVoiceKnown, audioAttrSet
# and localeSet (voicesCache was the fifth until 2026-11-19, when named voices
# began coming from the scan's memory and the per-client voice list went).
# Replace `tts` and every one of them becomes a statement about a client that
# no longer exists.
#
# Each of the three that were missed cost a real bug. audioAttrSet stale-true
# made "Force accessibility stream" dead on that engine for the life of the
# process (2026-09-03). voicesCache stale meant the wrong voice list
# (2026-09-02). localeSet stale-true was the worst: loadVoiceDedicated returns
# on it BEFORE calling setLanguage or setVoice, so with "Use dedicated engines"
# on, a restored engine was never given a language AND could never discover
# that its client was dead -- the failure branch that calls restoreEngine was
# unreachable. Permanent silence, clearable only by force-stopping (2026-09-16).
#
# The rule that prevents a fourth: `tts` is assigned NOWHERE without
# forgetClientState() beside it, and forgetClientState() clears all of them.
# Comments are stripped, since the prose above those sites names the fields.
body=$(sed 's://.*::' $KT/EasyVoiceTtsService.kt)
assigns=$(printf '%s\n' "$body" | grep -cE '\.tts = ' || true)
paired=$(printf '%s\n' "$body" | grep -E '\.tts = ' | grep -c 'forgetClientState()' || true)
cleared=$(printf '%s\n' "$body" |
          sed -n '/fun forgetClientState()/,/^        }/p' |
          grep -cE 'currentVoice = null|currentVoiceKnown = true|localeSet = false' || true)
# A PROCESS DEATH IS ALSO THE CLIENT GOING AWAY, even though `tts` still holds the
# same (now dead) object. Without this the cached currentVoice survived the death and
# loadVoice's "Do nothing!" short-circuit answered from it and never touched the
# engine -- which the 2026-09-11 caching change introduced, because that test used to
# be a LIVE tts.voice read that answers null on a dead connection.
gone=$(printf '%s\n' "$body" | sed -n '/fun onEngineProcessGone/,/^    }/p' | grep -c 'forgetClientState()' || true)
[ "$gone" -ge 1 ] || paired="$paired(onEngineProcessGone-does-not-forget)"
if [ "$assigns" -gt 0 ] && [ "$assigns" = "$paired" ] && [ "$cleared" = 3 ]; then
  ok "#28 every replacement of a wrapper's TextToSpeech forgets the old client's state"
else
  bad "#28 a wrapper's TextToSpeech is replaced without forgetClientState(), or that function stopped clearing all four fields ($paired/$assigns paired, $cleared/4 cleared)"
fi

# --- 29. every unusable engine wrapper must be REACHABLE BY RECOVERY -------
# The app has exactly ONE recovery path for a broken engine -- onEngineProcessBack,
# which fires on the keep-alive reconnect and acts on `state == -1`. So -1 must be
# what "this wrapper has no usable client" MEANS, everywhere, or the wrapper is
# invisible to it and that engine is silent until the app is force-stopped. Three
# real ways in were found on 2026-09-16, all of them permanent:
#
#   a failed TextToSpeech construction left the wrapper at state 0
#   the old ten-try cap ran out while the wrapper sat at state 2
#   the old global restore slot was never cleared, so NO engine could be restored
#
# The last one was hidden behind a false claim in a comment: AOSP's initTts returns
# SUCCESS as soon as bindService does, WITHOUT dispatching, so a bind that succeeds
# against a process that never starts means onInit never fires. The restore
# therefore needs the same bind timeout EngineFinder already has.
#
# Since 2026-09-23 the restore is ONE PER EPISODE, per engine (owner: "restore wala
# baar-baar try mat karaya karo"): `restoring` is taken once and given back on every
# way out, `restoreSpent` is handed back by the process coming back whatever the
# wrapper's state, a death marks the wrapper -1 and waits instead of restoring from
# the death callback (the restore it made there was always made a second time from
# onServiceConnected).
fail29=""
# Comments stripped AND the blank lines they leave behind removed -- otherwise a
# long explanatory comment inside a catch pushes the assignment out of grep's -A
# window and the check fails on a clean tree.
svc=$(sed 's://.*::' $SERVICE | grep -v '^[[:space:]]*$')
# every engine-construction catch marks the wrapper dead rather than leaving it at 0
# -A2 because one of the two catches is a multi-line block, so the assignment is
# not on the log line itself; grouping markers are stripped so the count is clean.
inits=$(printf '%s\n' "$svc" | grep -c 'Error when initializing' || true)
initsdead=$(printf '%s\n' "$svc" | grep -A2 'Error when initializing' | grep -c 'state = -1' || true)
# (One site since 2026-09-23: startNextInitEngine, which now starts every engine at once.)
[ "$inits" -ge 1 ] && [ "$initsdead" = "$inits" ] || fail29="$fail29 construction-catch($initsdead/$inits marks state=-1);"
# every startup init is bounded too: an onInit that never arrives would leave
# that engine at state 0, invisible to every recovery path
# (Since the two-wave start, 2026-10-01, every client is built in startEngineClient.)
printf '%s\n' "$svc" | sed -n '/fun startEngineClient/,/^    }/p' | hasp 'mainHandler.postDelayed' \
  || fail29="$fail29 no-init-walk-timeout;"
# a configured engine that is not ready asks for itself back
printf '%s\n' "$svc" | hasp 'recoverEngineNotReady(if' \
  || fail29="$fail29 no-speak-time-recovery;"
# a restore is taken once and has every way out giving it back: the watchdog,
# the constructor's catch and the listener's finally
takes=$(printf '%s\n' "$svc" | grep -c 'wrapper.restoring = true' || true)
frees=$(printf '%s\n' "$svc" | sed -n '/fun restoreEngineMain/,/^    }/p' | grep -c 'wrapper.restoring = false' || true)
[ "$takes" = 1 ] || fail29="$fail29 restoring-taken-$takes-times;"
[ "$frees" -ge 2 ] || fail29="$fail29 watchdog-or-constructor-catch-keeps-the-restore($frees);"
printf '%s\n' "$svc" | sed -n '/inner class RestoreInitListener/,/^    }/p' | grep -A1 'finally {' | hasp 'restoring = false' \
  || fail29="$fail29 the-listener-does-not-give-the-restore-back-in-finally;"
# and the bind that can never answer is bounded
printf '%s\n' "$svc" | hasp 'mainHandler.postDelayed(watchdog' \
  || fail29="$fail29 no-restore-bind-timeout;"
# the process coming back refreshes whatever state the wrapper is in (through
# rearmRestore, the one event path), and an event that arrives mid-restore is
# remembered rather than dropped. There is NO budget to hand back any more (owner,
# 2026-12-23: "the client should restore again, meaning refresh again"), so this
# check keeps the coalescing and stops a budget coming back.
# THE RECONNECT PATH IS GONE (2026-12-24): onEngineProcessBack existed to answer a keep-alive connect, and the
# binding is deleted. What replaces it is the death handler below (the wrapper goes to -1, so every later ask is a
# new question) plus rearmRestore, which every event still reaches.
back=$(printf '%s\n' "$svc" | sed -n '/fun onEngineProcessGone/,/^    }/p')
printf '%s\n' "$back" | hasp 'forgetClientState()' || fail29="$fail29 a-death-leaves-a-stale-cached-voice;"
rearm=$(printf '%s\n' "$svc" | sed -n '/private fun rearmRestore/,/^    }/p')
printf '%s\n' "$rearm" | hasp 'restoreWanted = true' || fail29="$fail29 event-during-restore-is-dropped;"
printf '%s\n' "$svc" | hasp 'restoreSpent' && fail29="$fail29 a-restore-budget-is-back;"
printf '%s\n' "$svc" | hasp 'restoreSpentSecond' && fail29="$fail29 a-second-restore-budget-is-back;"
# a process death takes the wrapper out of use (-1), so recovery can see it ...
printf '%s\n' "$svc" | sed -n '/fun onEngineProcessGone/,/^    }/p' | hasp 'state = -1' \
  || fail29="$fail29 a-dead-process-leaves-its-wrapper-selectable;"
# ... and the death callbacks themselves never restore: that is onServiceConnected's
printf '%s\n' "$svc" | grep -E 'override fun (onServiceDisconnected|onBindingDied)' | hasp 'restoreEngine(' \
  && fail29="$fail29 a-death-callback-restores;"
# (the death handler, 2026-12-24, may not either: a death is not a licence to retry in place)
printf '%s\n' "$svc" | sed -n '/private fun onEngineProcessGone/,/^    }/p' | hasp 'restoreEngine(' \
  && fail29="$fail29 a-death-handler-restores;"
[ -z "$fail29" ] \
  && ok "#29 every unusable engine wrapper can still be recovered" \
  || bad "#29 an engine can reach a state no recovery path sees:$fail29"

# --- 30. an interrupt must reach the utterance it was meant for -----------
# Owner, 2026-11-04: "jaldi-jaldi swipe karta hai to ... pahla wala text bolna
# jari rakhta hai fir dusra wala text bolata hi nahin hai jab tak pahla wala
# text band nahin ho jata." Read in AOSP: stopImpl runs our onStop() as soon as
# an utterance's callback is set, which is BEFORE our onSynthesizeText's first
# line -- and that line reset the flags, so the stop was lost and the next
# utterance waited behind the whole old one. tools/verify/speakpipe proves the
# protocol; this keeps its shape:
#   * the reset takes the generation and asks about a stop that came before it,
#     in one syncLock entry; such a stop is answered by the callback (start());
#   * onStop counts, sets the flags and reads speakingPkg in ONE syncLock entry;
#   * every speak first commits under syncLock (flags + generation, then
#     speakingPkg), and stops its engine again if an interrupt came meanwhile;
#   * a late error of an older utterance's chunk does not end the current one.
fail30=$(python3 - "$SERVICE" <<'EOF'
import re, sys
src = open(sys.argv[1], encoding="utf-8").read()
code = "\n".join(re.sub(r"//.*", "", l) for l in src.split("\n"))
def blocks(text, head):
    out = []; i = 0
    while True:
        i = text.find(head, i)
        if i < 0: return out
        j = text.index("{", i); d = 0; k = j
        while True:
            c = text[k]
            if c == "{": d += 1
            elif c == "}":
                d -= 1
                if d == 0: break
            k += 1
        out.append(text[j:k + 1]); i = k
fails = []
reset = [b for b in blocks(code, "synchronized(syncLock) {") if "++synthesisGeneration" in b]
if not (reset and "stoppedByClient = false" in reset[0] and "isStopped = false; isFlushed = false" in reset[0]):
    fails.append("the reset does not clear the one fact a stop leaves (stoppedByClient)")
# NOTHING DECIDES WHOSE STOP IT WAS, BECAUSE NOTHING HAS TO (owner, 2026-12-30, through main: "वो ड्रॉप वाला हटा ही दो.
# मैंने हटाने के लिए बोला है तो चाहे एक मिले या फिर दो मिले, जो भी मिले हटाओ."). The history this check guarded, in order:
# the first chunk asked the CLIENT (callback.start() with a silent format, its return read as the verdict), then it
# compared the generation onStop had recorded, then it counted stops against a boundary and dropped the utterance that
# followed. All three are gone. What is left is the platform's own rule - a stop stops what is running - and one fact
# kept for one purpose: stoppedByClient, which says only "the client itself stopped this utterance", so the client is
# not told about an interrupt it asked for. A count, a boundary or a generation that comes back to decide whose stop it
# was is the thing this check exists to catch now.
for banned in ("stopsSeen", "stopsAtLastEnd", "stopsAtUtteranceStart", "stoppedBeforeStart",
               "lastStoppedGeneration", "stopGenerationWhenThisBegan"):
    if banned in code:
        fails.append("a stop is decided by counting or by generation again: " + banned)
fc = blocks(code, "private fun finishCallback(")
if not (fc and "val stopped = stoppedByClient" in fc[0]
        and "outcome = \"no-op the client stopped us\"" in fc[0]):
    fails.append("finishCallback does not answer a client that stopped us from stoppedByClient")
# READING THE FACT IS NOT ANSWERING IT (2026-12-30). A client that stopped us must be told nothing - its own onStop is
# its answer - so the branch on `stopped` has to be there. Without this, a break that deletes only the branch left the
# two strings above in place and no check fired, which is a rule half-proved.
if not (fc and re.search(r"if \(stopped\) \{", fc[0])):
    fails.append("finishCallback reads stoppedByClient and does not branch on it, so a client that stopped us would be told about its own interrupt")
ad = blocks(code, "fun answerDropped(why: String)")
if not (ad and "val stopped = stoppedByClient" in ad[0]):
    fails.append("answerDropped does not read stoppedByClient")
stop = blocks(code, "override fun onStop() {")
inner = [b for b in blocks(stop[0], "synchronized(syncLock) {")] if stop else []
if not (inner and all(s in inner[0] for s in ("stoppedByClient = true", "isStopped = true; isFlushed = true", "speakingNow = speakingPkg"))):
    fails.append("onStop does not record the client's stop, release and read speakingPkg in one monitor entry")
if code.count("speakingPkg = pkg") != 1 or not re.search(
        r"synchronized\(syncLock\) \{\s*if \(myGeneration != synthesisGeneration \|\| isStopped \|\| isFlushed\) false\s*else \{ speakingPkg = pkg; true \}", code):
    fails.append("a chunk is spoken without the commit")
if "if (isFlushed) { wrapper.stop(myGeneration); return@Runnable }" not in code:
    fails.append("a chunk whose stop came first is not stopped again")
if not re.search(r"myGeneration == synthesisGeneration && !isStopped && !isFlushed && speakingPkg == wrapper\.pkg", code) \
        or "if (isFlushed) { wrapper.stop(myGeneration); return }" not in code:
    fails.append("the chunk queued ahead skips the commit or the second stop")
if "if (myGeneration == synthesisGeneration) endSynthesis(callback, n) else finishCallback(callback)" not in code:
    fails.append("a late error of an older utterance can end the current one")
print("; ".join(fails))
EOF
)
[ -z "$fail30" ] \
  && ok "#30 a stop ends its own utterance, the client is not told about an interrupt it asked for, and nothing decides a stop by counting" \
  || bad "#30 a stop is decided by counting, lost, or answered wrong: $fail30"

# --- 31. one scan, in the background (owner, 2026-11-19) -------------------
# "sirf ek hi jagah per scanning honi chahie": only EngineFinder.scanIfOwed may
# start the scan, only when a change is owed, and no screen starts one (the main
# screen used to scan in every onCreate). docs/INVARIANTS.md #36.
fail31=$(python3 - <<'EOF'
import re, glob
def code(path):
    return "\n".join(re.sub(r"//.*", "", l) for l in open(path, encoding="utf-8").read().split("\n"))
fails = []
src = "app/src/main/java/com/sachinbaria/easyvoice/"
ef = code(src + "EngineFinder.kt")
if not re.search(r"\n    private fun runScan\(", ef):
    fails.append("runScan is not EngineFinder's own private function")
if len(re.findall(r"\brunScan\(", ef)) != 2:
    fails.append("runScan is started from somewhere other than scanIfOwed")
m = re.search(r"fun scanIfOwed\([^)]*\) \{(.*?)\n    \}", ef, re.S)
if not m or "if (!scanOwed()) return" not in m.group(1) or "runScan(" not in m.group(1):
    fails.append("scanIfOwed starts the scan without asking whether one is owed")
for f in sorted(glob.glob(src + "*.kt")):
    name = f.rsplit("/", 1)[1]
    t = code(f)
    if re.search(r"\bscanLanguages\(", t):
        fails.append(name + " has a scan of its own")
    if name != "EngineFinder.kt" and re.search(r"\brunScan\(", t):
        fails.append(name + " starts the scan itself")
    if name.endswith("Activity.kt") and "scanIfOwed(" in t:
        fails.append(name + " (a screen) asks for a scan")
print("; ".join(fails))
EOF
) || fail31="the check itself did not run (python exited non-zero)"
[ -z "$fail31" ] \
  && ok "#31 one scan, started only by EngineFinder.scanIfOwed when a change is owed; no screen scans" \
  || bad "#31 a second way into the scan: $fail31"

# --- 32. a named voice comes from the scan's memory (owner, 2026-11-19) -----
# "Ram mein le jaane layak ... purana wala kuchh nahin rakhna hai": an engine's
# whole voice list (TextToSpeech.getVoices(), hundreds of voices on Google TTS,
# marshalled across a binder) is no longer fetched to find one voice by name.
# The voice loads take it from EngineFinder.knownVoice -- the scan's own read,
# kept in memory and saved with the scan -- and there is no per-client copy of
# the list. The only getVoices() left in the service are the liveness probes of
# three failure handlers. docs/INVARIANTS.md #37.
fail32=$(python3 - <<'EOF'
import re
def code(path):
    return "\n".join(re.sub(r"//.*", "", l) for l in open(path, encoding="utf-8").read().split("\n"))
svc = code("app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt")
def body(name):
    m = re.search(r"^[ \t]*(?:private )?fun " + name + r"\(", svc, re.M)
    if not m: return None
    j = svc.index("{", m.start()); d = 0
    while True:
        c = svc[j]
        if c == "{": d += 1
        elif c == "}":
            d -= 1
            if d == 0: return svc[m.start():j+1]
        j += 1
fails = []
for n in ("loadVoiceImpl", "loadVoiceOriginal", "loadVoiceDedicated"):
    b = body(n)
    if b is None: fails.append(n + " not found"); continue
    if re.search(r"\.voices\b", b): fails.append(n + " reads an engine's voice list")
    if n != "loadVoiceOriginal" and "EngineFinder.knownVoice(" not in b:
        fails.append(n + " does not take a named voice from memory")
for m in re.finditer(r"\.voices\b", svc):
    owner = re.findall(r"\bfun (\w+)\(", svc[:m.start()])
    # clientListsNoVoices IS THE ONE ALLOWED EXCEPTION (G2, 2026-12-23): one named function whose whole job is
    # that question, guarded so it fires once per client and never per utterance. INVARIANTS.md says why beside
    # #32. Every other read of .voices in this file is still a failure.
    # pollVoices IS THE SECOND ALLOWED EXCEPTION (2026-12-23): the restore's own readiness check, bounded to sixteen
    # reads and stopping at the first voice or at COLD_WAIT_MS. INVARIANTS.md says why beside #37.
    # voicesOf IS THE THIRD ALLOWED EXCEPTION (2026-12-24, patch 08): one helper that reads the list ONCE and
    # answers for the callers that each used to read it themselves - setLanguageFailed, setVoiceFailed and
    # clientListsNoVoices. It is allowed because it STRENGTHENS what this check protects: three reads on the
    # speaking path became one, on the same client, through the same API, at the same moment in the load. This
    # check counts SITES (every .voices occurrence, attributed to the function that contains it), so the site
    # count is what fell - the check can still tell one read from three, and a fourth caller that reads the list
    # itself is still a failure.
    if not owner or owner[-1] not in ("setLanguageFailed", "setVoiceFailed", "speakRefused", "clientListsNoVoices", "pollVoices", "voicesOf"):
        fails.append("an engine's voice list is read in " + (owner[-1] if owner else "?"))
if re.search(r"\bvoicesCache\b", svc): fails.append("a per-client voice list is back (voicesCache)")
# THE ONE BOUNDED EXCEPTION ON THE LOAD PATH (2026-12-23, setVoice with the engine's own default name).
# TextToSpeech.getVoice() marshals the engine's whole list in AOSP (it calls service.getVoices() to find the
# one Voice), so it is a voice-list read in everything but spelling - #32 above only forbids `.voices`. The
# name it answers is the only way a client can learn which voice setLanguage chose, and it is asked ONCE per
# engine and language, guarded by the name not being recorded yet, inside a load that has already made a
# binder call. So: at most one voiceNow() in the *Default branch, and it must sit inside that guard.
defaults_branch = re.search(r'if \(effectiveVariant == "\*Default"\) \{', svc)
if not defaults_branch:
    fails.append("the *Default branch is gone; this check cannot see the load path")
else:
    j = svc.index("{", defaults_branch.start()); d = 0; k = j
    while True:
        c = svc[k]
        if c == "{": d += 1
        elif c == "}":
            d -= 1
            if d == 0: break
        k += 1
    branch = svc[j:k + 1]
    if branch.count("voiceNow()") > 1:
        fails.append("the load path asks an engine for its voice more than once per language")
    if "voiceNow()" in branch:
        guard = re.search(r"if \(recordedDefault == null\) \{\s*wrapper\.currentVoiceKnown = false\s*val chosen = wrapper\.voiceNow\(\)", branch)
        if not guard:
            fails.append("the engine's chosen voice is read without the once-per-language guard")

print("; ".join(sorted(set(fails))))
EOF
) || fail32="the check itself did not run (python exited non-zero)"
[ -z "$fail32" ] \
  && ok "#32 a named voice comes from the scan's memory; voice lists are read only to see a failed engine is alive" \
  || bad "#32 a voice list read on the speaking path: $fail32"

# --- 33. a Locale's ISO3 codes come from the cache; the core keeps its settings ---
# (owner, 2026-11-20). Locale.getISO3Language / getISO3Country are native ICU
# calls on Android for a two-letter code; the app asks them through IsoCodes'
# Locale cache (cachedIso3Language / cachedIso3Country). Only the cache itself
# and the three one-time tables built from Locale.getISOLanguages/Countries
# (IsoCodes' maps and iso3OfCodeUncached, LangStore.twoLetterOf, VoiceRows'
# country map) call the getters. And processDirect takes the text alone: the
# segmenter's settings reach the core only through tellCoreReading, when they
# changed. docs/INVARIANTS.md #40.
fail33=$(python3 - <<'EOF'
import re, glob
fails = []
allowed = {
    "IsoCodes.kt": None,   # the cache and the code tables
    "LangStore.kt": "localeOf(iso2).isO3Language",
    "VoiceRows.kt": 'localeOf("", all[position]).isO3Country',
}
for path in sorted(glob.glob("app/src/main/java/com/sachinbaria/easyvoice/*.kt")):
    name = path.rsplit("/", 1)[1]
    for n, line in enumerate(open(path, encoding="utf-8"), 1):
        code = re.sub(r"//.*", "", line)
        if not re.search(r"\.isO3(Language|Country)\b", code): continue
        if name in allowed and (allowed[name] is None or allowed[name] in code): continue
        fails.append("%s:%d asks Locale's ISO3 getter itself" % (name, n))
svc = "\n".join(re.sub(r"//.*", "", l) for l in open("app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt", encoding="utf-8").read().split("\n"))
# THE DETECTOR SEAM IS KOTLIN, AND THIS GUARDS THE BEHAVIOUR RATHER THAN THE SHAPE (2026-12-25). It used
# to assert that `external fun processDirect(text: String)` was still declared - a shape 26b349c5 retired
# on purpose when the port took the detector over - so a correct change turned this invariant red and the
# invariant was the thing that was wrong. What it says now: nothing in the app names the native detector,
# and the seam that replaced it takes the text alone. A re-introduced native path fails here by name.
if re.search(r"external fun (processDirect|nativeFoldAndDetect|detectWindowOrSpans)\b", svc):
    fails.append("a native detector external is back in the service")
port = open("app/src/main/java/com/sachinbaria/easyvoice/PortDirect.kt", encoding="utf-8").read()
if not re.search(r"fun records\(text: String\): Array<String>", port):
    fails.append("PortDirect.records does not take the text alone")
for m in re.finditer(r"\bsetReadingSettings\(", svc):
    if svc[max(0, m.start() - 30):m.start()].rstrip().endswith("external fun"): continue
    owner = re.findall(r"\bfun (\w+)\(", svc[:m.start()])
    if not owner or owner[-1] != "tellCoreReading":
        fails.append("setReadingSettings called from " + (owner[-1] if owner else "?"))
# each records call has a tellCoreReading after the call before it (the branch's
# own): mix, multilingual and dual each tell the core their settings. THE PATTERN WAS processDirect AND IT
# MEASURED NOTHING AFTER 26b349c5 (2026-12-25) - no such call exists any more, so the loop ran zero times
# and the invariant passed by having nothing to look at. It now follows the port's entry point, which is
# where those three calls went.
prev = svc.find("fun onSynthesizeTextImpl(")
# A LOOP THAT FINDS NOTHING PASSES (2026-12-25): that is how this check went quiet when the call it followed
# was renamed, so the count is asserted before the loop can be satisfied by an empty match.
if not re.search(r"PortDirect\.records\(", svc):
    fails.append("no PortDirect.records call in the service: this check measured nothing")
for m in re.finditer(r"PortDirect\.records\(", svc):
    if prev < 0 or m.start() < prev: fails.append("a PortDirect.records call outside onSynthesizeTextImpl"); continue
    if "tellCoreReading(" not in svc[prev:m.start()]:
        fails.append("a PortDirect.records call with no tellCoreReading of its own before it")
    prev = m.start()
print("; ".join(sorted(set(fails))))
EOF
) || fail33="the check itself did not run (python exited non-zero)"
[ -z "$fail33" ] \
  && ok "#33 Locale ISO3 codes come from the cache; the detector seam is Kotlin and takes the text alone; the reading settings are told only when they change" \
  || bad "#33 $fail33"

# --- 34. Voice setup's rows are written by Voice setup alone ---------------
# (owner, 2026-11-20: "prasist all yah Baki Kyon Rakha"). currentVoiceRows holds
# the language last open on Voice setup and stays in memory after that screen is
# gone; while persistAll wrote it, every later save -- leaving the main screen,
# Languages, Mode settings, the scan's publish -- wrote that language's voice
# again over a Delete configuration, an Invert TTS move or the scan's move made
# since, and read the stored copy each time only for those rows. So: the whole
# save defaults to withVoiceRows = false, putVoiceRows has its one call behind
# that flag, and the flag is asked for by VoiceSetupActivity alone. Comments are
# stripped, as everywhere here.
#
# ONE NAME SINCE 2026-12-31 (owner through main: "whether they are used or not,
# there should not be double things"): persistAll and persistVoiceSetup differed
# only by that flag, so they are one function with the flag as its parameter. The
# property is unchanged and is what this pins: the default leaves Voice setup's
# rows out, and only Voice setup asks for them.
f34=""
ls34=$(sed 's://.*::' $KT/LangStore.kt)
[ "$(printf '%s\n' "$ls34" | grep -c 'fun persistAll(ctx: Context, withVoiceRows: Boolean = false) { persistEverything(ctx, withVoiceRows) }')" = 1 ] \
  || f34="$f34 persistAll is not the one whole save, or no longer leaves Voice setup's rows out by default;"
[ "$(printf '%s\n' "$ls34" | grep -c 'putVoiceRows(ctx, editor)')" = 1 ] \
  && [ "$(printf '%s\n' "$ls34" | grep -c 'if (withVoiceRows) putVoiceRows(ctx, editor)')" = 1 ] \
  || f34="$f34 putVoiceRows is called outside Voice setup's save;"
callers34=""
for f in $KT/*.kt; do
  case "$f" in */LangStore.kt) continue ;; esac
  [ "$(sed 's://.*::' "$f" | grep -c 'withVoiceRows = true')" = 0 ] || callers34="$callers34 $(basename "$f")"
done
[ "$callers34" = " VoiceSetupActivity.kt" ] || f34="$f34 Voice setup's rows are asked for by:${callers34:- nowhere};"
[ -z "$f34" ] \
  && ok "#34 Voice setup's rows are written by Voice setup alone; persistAll reads nothing" \
  || bad "#34$f34"

# --- 35. names and searches go through the platform's classes --------------
# (owner, 2026-11-20: "aur bhi aise classes ... sab kar do"). A language's or a
# country's name is LangStore.languageName / countryName (LocaleDisplayNames,
# list/menu capitals) -- nothing else asks Locale for a display name -- and the
# two lists' searches are rememberNameMatch (NameSearch, the phone language's
# Collator letter by letter), not a lowercase + contains of their own.
# Comments are stripped.
f35=""
for f in $KT/*.kt; do
  n=$(sed 's://.*::' "$f" | grep -cE 'getDisplayLanguage\(|getDisplayCountry\(|\.displayLanguage\b|\.displayCountry\b' || true)
  [ "$n" = 0 ] || f35="$f35 $(basename "$f") asks Locale for a display name;"
done
for f in LanguagesActivity.kt PerAppScreens.kt; do
  [ "$(sed 's://.*::' "$KT/$f" | grep -c 'val nameMatch = rememberNameMatch(labels, query)')" = 1 ] || f35="$f35 $f searches without NameSearch;"
done
[ -z "$f35" ] \
  && ok "#35 names come from LocaleDisplayNames, searches from NameSearch" \
  || bad "#35$f35"

# --- 36. the phone speaker route asks Android and answers its events --------
# Owner, 2026-11-24: no silent sound ("lagatar awaaz bahane na pade") and no
# calls from the speaking path ("Kahin per bhi call mat karo"). The empty player
# that used to hold the request open is GONE (owner, 2026-12-23, twice: "there
# is no need for it"); AudioDeviceBroker honours an idle app's request at once and
# re-checks it after 6 s (addCommunicationRouteClient ->
# setForceCommunicationClientStateAndDelayedCheck, isActive() = privileged ||
# recording || playing), so while we speak the route holds and the request is
# made again on Android's own events. This check now keeps the player OUT, so it
# cannot come back as a "cleanup". TWO places call the feature - the switch
# (AdvancedScreen) and the service's onCreate - and nothing that speaks does.
f36=""
psr=$(sed 's://.*::' "$KT/PhoneSpeakerRoute.kt")
# THE KEEPER TRACK IS THE MECHANISM (owner, 2026-12-31: the switch is a state, not a lease). The route is held by a static
# track of silence that keeps our uid a playing client, so the broker's six-second check never takes the route back. It
# was removed on 2026-12-30 because it "could never be created - AudioTrack state 2 on every attempt"; that state 2 was
# OUR OWN pre-write guard (a MODE_STATIC track is STATE_NO_STATIC_DATA until write() has given it data), not the platform.
# So this rule now REQUIRES the track and checks the properties that make it safe, and the pre-write state guard is banned
# by name so the same bug cannot come back. See docs/INVARIANTS.md #36 for who lost that argument and why.
echo "$psr" | hasp 'private fun keeperUp(): Boolean' || f36="$f36 there is no keeper track;"
echo "$psr" | hasp 'AudioTrack.MODE_STATIC' || f36="$f36 the keeper is not a static track;"
# THE PAIR IS TAKEN FROM SpeechRoute, NOT BUILT AGAIN (#84 keeps a second copy out of the tree), so what is checked is
# that the keeper uses that pair and that sonification cannot come back.
echo "$psr" | hasp 'SpeechRoute.forStrip(false)' || f36="$f36 the keeper is not on the reader's accessibility pair;"
echo "$psr" | hasp 'USAGE_ASSISTANCE_SONIFICATION' && f36="$f36 the keeper is on sonification, which the platform may suppress;"
echo "$psr" | hasp 'setLoopPoints(0, KEEPER_FRAMES, -1)' || f36="$f36 the keeper does not loop forever;"
echo "$psr" | hasp 'val written = track.write(ByteArray(bytes), 0, bytes)' || f36="$f36 the keeper does not test the write;"
echo "$psr" | hasp 'if (written != bytes || track.state != AudioTrack.STATE_INITIALIZED) {' || f36="$f36 the keeper does not read the state AFTER the write;"
echo "$psr" | hasp 'if (track.state != AudioTrack.STATE_INITIALIZED) {' && f36="$f36 the pre-write state guard is back - that is what rejected every good track;"
[ "$(echo "$psr" | grep -c 'keeperDown()')" = 3 ] || f36="$f36 the keeper is not released at both give-back sites;"
# NOTHING DECIDES THE ROUTE FROM THE REQUESTED DEVICE (2026-12-31, through main): with a client permanently in the stack,
# getCommunicationDevice() and isSpeakerphoneOn() report what was REQUESTED, so a gate built on them answers "already
# right" and never asks - 1415 with extra steps. Every judgement goes through getAudioDevicesForAttributes.
echo "$psr" | hasp 'communicationDevice' && f36="$f36 a judgement still reads the requested device;"
echo "$psr" | hasp 'isSpeakerphoneOn' && f36="$f36 a judgement still reads the speakerphone flag;"
[ "$(echo "$psr" | grep -c 'strategyDevice(am)')" -ge 3 ] || f36="$f36 the applied route is not what the gates read;"
# THE ASK IS THE ONE HIS BUILD USED (restored 2026-12-30, owner: "yesterday's build ... take yesterday's build's function").
# Builds 1364 to 1406 all carry this exact file, and 1404 was the build he reported working at 14:07 ("अच्छा चल रहा है, बहुत
# बढ़िया चल रहा है"). It asks with setCommunicationDevice and names the built-in speaker; the legacy setSpeakerphoneOn call
# that replaced it for one evening is out again, so it cannot come back beside this.
ask=$(echo "$psr" | grep -c 'am.setCommunicationDevice(speaker)')
[ "$ask" -ge 1 ] || f36="$f36 nothing asks for the speaker;"
# THE ONE LEGACY ASK THE OWNER ORDERED (2026-12-31, through main: gate AND fallback ship). setSpeakerphoneOn is allowed
# in exactly one place - askByType - and askByType is reached only inside `if (!accepted)`, i.e. only where
# setCommunicationDevice has already been refused. Anywhere else, or a second copy, is the old design coming back.
[ "$(echo "$psr" | grep -c 'setSpeakerphoneOn')" = 1 ] || f36="$f36 the legacy ask is not exactly the one fallback;"
echo "$psr" | hasp 'private fun askByType(am: AudioManager) { am.setSpeakerphoneOn(true) }' || f36="$f36 the legacy ask is not the type-only fallback;"
echo "$psr" | hasp 'if (!accepted) {' || f36="$f36 the fallback is not reached on a refusal;"
fallback=$(echo "$psr" | sed -n '/if (!accepted) {/,/^        }$/p')
echo "$fallback" | hasp 'askByType(am)' || f36="$f36 a refused port id does not fall back to the type ask;"
# THE ROUTE MOVED, SO WE ASK AGAIN - ON THE EVENT (owner, 2026-12-10: only the newest request is honoured, so another
# app's later one hid ours). Four clauses: the listener exists, it is removed when the switch goes off, a device change
# only ARMS the wait instead of answering at once (answering at once took another app's voice route 3136 times in the
# measured run), and the ask it leads to is guarded by the mode and by another app's voice session.
echo "$psr" | hasp 'addOnCommunicationDeviceChangedListener' || f36="$f36 nothing answers a route that moved;"
echo "$psr" | hasp 'removeOnCommunicationDeviceChangedListener' || f36="$f36 the communication listener is never removed;"
echo "$psr" | hasp 'immediate = false' || f36="$f36 a device change is answered at once;"
echo "$psr" | hasp 'watch?.waitForPlayback(sessionEnd = false)' || f36="$f36 nothing waits for the next playback;"
echo "$psr" | hasp 'am.registerAudioPlaybackCallback(playback, handler)' || f36="$f36 nothing waits for the next playback;"
# THE RE-ASK AND ITS TWO GUARDS ARE THE ROUTE-THIEF STOP (2026-12-30). A re-ask that runs during a call, or over another
# app's voice session, is exactly the steal the owner refused. The state follows what the platform answered, because the
# ask is a setCommunicationDevice call whose return is stored, not an intention recorded before it.
echo "$psr" | hasp 'private fun recheck(app: Context, knownType: Int?, why: String, immediate: Boolean)' || f36="$f36 there is no guarded re-ask;"
echo "$psr" | hasp 'if (am.mode != AudioManager.MODE_NORMAL) {' || f36="$f36 the re-ask runs during a call;"
echo "$psr" | hasp 'if (inVoiceSession(am)) {' || f36="$f36 the re-ask runs while another app talks;"
# A CALL ENDS AND THE ROUTE COMES BACK (owner, 2026-12-30, through main: "it must drop back the instant one starts"). The
# mode listener is the only thing that answers a call: it gives the route back the moment the mode leaves MODE_NORMAL,
# and on the way back it runs one more sync, which is what asks again. While a call is up the recheck returns without
# asking, so the two together are the guard in both directions.
echo "$psr" | hasp 'am.addOnModeChangedListener(executor, mode)' || f36="$f36 nothing listens for the end of a call;"
echo "$psr" | hasp 'drop("a call or voice chat took the route", now)' || f36="$f36 a call does not take the route back;"
echo "$psr" | hasp 'else appContext?.let { sync(it) }' || f36="$f36 the route is not asked for again when a call ends;"
# A REFUSAL IS NOT REMEMBERED AS DONE (owner, 2026-12-30, through main: "occasionally the voice still goes to the
# Bluetooth speaker; fix only that"). The recheck used to return when !requested, so one refused ask disabled the path
# that would retry it and the route stayed on Bluetooth until an unrelated event. Two clauses: the retry does not depend
# on a previous request, and it still refuses to ask when no Bluetooth media output is connected (that is what keeps a
# wired-headset user's voice on their headphones).
rc=$(echo "$psr" | sed -n '/private fun recheck(/,/^    }$/p')
echo "$rc" | hasp '!requested' && f36="$f36 a refusal still disables the retry;"
echo "$rc" | hasp '!hasBluetoothMedia(am)' || f36="$f36 the retry asks with no Bluetooth output connected;"
# ANOTHER APP'S VOICE SESSION ENDS AND WE ASK AGAIN (restored 2026-12-30 with yesterday's recheck: this is the piece
# every build after 1407 was missing). Without it a route taken by a voice note or a VoIP call stayed taken, because the
# playback change that follows a session ending was never armed.
echo "$psr" | hasp 'watch?.waitForPlayback(sessionEnd = true)' || f36="$f36 nothing waits for another app's voice session to end;"
callers=$(grep -rln 'PhoneSpeakerRoute\.' "$KT" | xargs -n1 basename | grep -v '^PhoneSpeakerRoute.kt$' | sort | tr '\n' ' ')
[ "$callers" = "AdvancedScreen.kt EasyVoiceTtsService.kt " ] || f36="$f36 called from: $callers;"
# NO ASK AT THE SENTENCE AND NO WAIT (restored 2026-12-30, owner: "remove the whole Bluetooth thing first, take
# yesterday's build's function"). The ask at onSynthesizeText, its 1500 ms wait and the re-ask that replaced it all
# arrived in build 1407 and were the only route changes between the build that worked and the ones that did not. The
# service calls the route from exactly ONE place - onCreate, because Android drops the request with the process that
# made it.
# TWO CALLS, AND THE SECOND MAY NOT ASK (owner, 2026-12-31: "हर वाक्य पे कुछ भी माँगना नहीं चाहिए"). One sync from
# onCreate, because Android drops the request with the process that made it, and one READ ONLY note per utterance that
# says where the strategy actually was. The note is checked for a read and nothing else: an ask there is the per-sentence
# ask the owner refused, coming back through the side door.
# THE THIRD CALL ASKS, ONCE, AND ONLY WHEN THE APPLIED ROUTE IS WRONG (owner, 2026-12-31, through main: "the route is
# right before the first buffer of a sentence leaves"). It is the sentence gate, and the difference from the note is
# what the gate reads: strategyDevice, the applied route, so the common case is one read and no ask at all. The rule
# above still stands for the note - a read that asks is still the side door - and the gate is the one place allowed to
# ask, bounded by SENTENCE_GATE_MS.
# THREE CALLS SINCE 2026-12-31 (owner, through main: the route is right before the first buffer of a sentence leaves).
# The third is the sentence gate, and WHERE it runs is the whole point: immediately before cb.start(), which is what
# enqueues the item whose run() creates the platform's AudioTrack. A gate that drifted after start() would be the repair
# behind the sound again, which is what that change exists to end.
svc36=$(sed 's://.*::' "$KT/EasyVoiceTtsService.kt" | grep -c 'PhoneSpeakerRoute\.')
[ "$svc36" = 3 ] || f36="$f36 the service calls it $svc36 time(s) (onCreate, the read-only note and the sentence gate);"
echo "$(sed 's://.*::' "$KT/EasyVoiceTtsService.kt")" | hasp 'PhoneSpeakerRoute.recheckAtSentence(applicationContext)' || f36="$f36 the sentence gate is gone;"
gate_at=$(sed 's://.*::' "$KT/EasyVoiceTtsService.kt" | grep -n 'PhoneSpeakerRoute.recheckAtSentence(applicationContext)' | head -1 | cut -d: -f1)
start_at=$(sed 's://.*::' "$KT/EasyVoiceTtsService.kt" | grep -n 'cb.start(rate' | head -1 | cut -d: -f1)
{ [ -n "$gate_at" ] && [ -n "$start_at" ] && [ "$gate_at" -lt "$start_at" ]; } || f36="$f36 the sentence gate does not run before the callback starts;"
echo "$(sed 's://.*::' "$KT/EasyVoiceTtsService.kt")" | hasp 'PhoneSpeakerRoute.noteUtteranceStart(applicationContext)' || f36="$f36 the per-utterance read is gone;"
note=$(echo "$psr" | sed -n '/fun noteUtteranceStart(/,/^    }$/p')
echo "$note" | hasp 'setCommunicationDevice' && f36="$f36 the per-utterance read asks for the route;"
echo "$note" | hasp 'strategyDevice(am)' || f36="$f36 the per-utterance read does not read the strategy;"=
for gone in speakNow waitForSpeaker WAIT_MS 'fun reask'; do
  echo "$psr" | hasp "$gone" && f36="$f36 the removed fix is back: $gone;"
done
# ONE SLEEP, AND IT IS THE SENTENCE GATE'S BOUND (2026-12-31). The gate waits for the APPLIED route, so a wait is its
# mechanism - but only inside that loop, in 5 ms steps, up to 120 ms. A sleep anywhere else is the old fix back.
[ "$(echo "$psr" | grep -c 'Thread.sleep')" = 1 ] || f36="$f36 there are $(echo "$psr" | grep -c 'Thread.sleep') sleeps in the route, not the one bounded wait;"
echo "$psr" | hasp 'while (android.os.SystemClock.elapsedRealtime() - start < SENTENCE_GATE_MS) {' || f36="$f36 the sentence gate is not bounded;"
echo "$psr" | hasp 'Thread.sleep(SENTENCE_GATE_STEP_MS)' || f36="$f36 the sentence gate does not wait in steps;"
[ -z "$f36" ] \
  && ok "#36 the route asks with setCommunicationDevice, answers its own events, and asks at a sentence only through the bounded gate, with the legacy ask kept to the one fallback" \
  || bad "#36$f36"

# --- 37. the screen reader is recalled only once Easy Voice holds its engines --
# Owner's log, 2026-11-25: after an update Google TTS refused Hindi and never
# answered until its process was killed. The recall made TalkBack shut its
# failed-over Google client at once (FailoverTextToSpeech.setTtsEngine ->
# attemptTtsShutdown) while nothing of ours was bound to Google yet, so Google's
# service was destroyed mid-sentence and re-created by our bind. Every recall
# is made by the service itself (`this`). Screens and the update receiver go
# through recallWhenBound, which starts the service.
#
# Owner, 2026-12-23: "jaise hi main application ko update karta hun ... turant
# Google TTS mar jata hai". A start used to recall straight from onStartCommand,
# which runs right after onCreate -- and onCreate binds only the first wave, so
# every engine outside it had no binding and no started service at that instant
# and the recall tore it down. A start now asks recallWhenEveryEngineIsHeld,
# which recalls only once the walk has held every engine (its end does), and the
# empty-walk branch no longer recalls either: it holds nothing. Comments are
# stripped.
f37=""
for f in $KT/*.kt; do
  [ "$(basename "$f")" = EasyVoiceTtsService.kt ] && continue
  sed 's://.*::' "$f" | hasp 'recallScreenReader(' && f37="$f37 $(basename "$f") recalls the reader itself;"
done
svc=$(sed 's://.*::' "$KT/EasyVoiceTtsService.kt")
other=$(echo "$svc" | grep 'recallScreenReader(' | grep -v 'fun recallScreenReader(' | grep -v 'recallScreenReader(this, ' || true)
[ -z "$other" ] || f37="$f37 a recall from outside the running service: $(echo "$other" | head -1 | sed 's/^ *//');"
# onStartCommand ASKS for the recall; it does not make it. The walk's end does.
echo "$svc" | hasp 'intent?.getStringExtra(EXTRA_RECALL)?.let { recallWhenEveryEngineIsHeld(it) }' \
  || f37="$f37 onStartCommand does not ask for the recall it is asked for;"
osc=$(echo "$svc" | sed -n '/override fun onStartCommand/,/^    }/p')
printf '%s\n' "$osc" | hasp 'recallScreenReader(' \
  && f37="$f37 onStartCommand-recalls-the-reader-before-the-engines-are-held;"
# The gate itself: nothing before the walk has held every engine, nothing for an empty pool.
echo "$svc" | sed -n '/private fun recallWhenEveryEngineIsHeld/,/^    }/p' \
  | hasp 'if (initializingIndex < walkList.size || enginePool.isEmpty())' \
  || f37="$f37 the-recall-does-not-wait-for-the-walk;"
# And the walk's own end is still where it is made, with the reason a start could not
# recall itself (2026-12-23): the line names the event, not only the moment.
echo "$svc" | hasp 'recallScreenReader(this, recallWhy)' \
  || f37="$f37 the-walk's-end-does-not-recall-the-reader;"
echo "$svc" | sed -n '/private fun recallWhenEveryEngineIsHeld/,/^    }/p' \
  | hasp 'if (pendingRecallWhy == null) pendingRecallWhy = why' \
  || f37="$f37 a-deferred-recall-drops-its-reason;"
# The empty walk recalls nothing: it holds nothing.
echo "$svc" | sed -n '/if (count == 0) {/,/^        }/p' | hasp 'recallScreenReader(' \
  && f37="$f37 the-empty-walk-still-recalls-the-reader;"
[ -z "$f37" ] \
  && ok "#37 the screen reader is recalled only after Easy Voice has bound its engines" \
  || bad "#37$f37"

# --- 38. an in-app voice is never an engine client ---------------------------
# 2026-11-25: the inbuilt Piper voices are spoken in this process (PiperEngine),
# under the engine name PiperVoices.ENGINE, which is no installed package
# (Supertonic stood beside it 2026-11-25 to 26, Ninada and Meta MMS 2026-11-26
# to 2026-12-02; since 2026-12-03 Piper is the only one, and since 2027-01-01
# Phonon stands beside it - both are names, neither is a package). A TextToSpeech client
# built for one would bind the DEFAULT engine -- Easy Voice itself (AOSP
# initTts) -- so it must never reach the engine list (the one source of
# clients: buildEngineList, both the stored engines and the phone language's
# engine), a restore or bind (recoverEngineNotReadyMain), or the saved scan; and
# InAppVoices.isInApp, which every one of those asks, must name EVERY in-app
# engine - a name it does not name is a name that reaches a client.
# docs/INVARIANTS.md #46. Comments are stripped.
svc=$(sed 's://.*::' "$KT/EasyVoiceTtsService.kt")
ef=$(sed 's://.*::' "$KT/EngineFinder.kt")
iav=$(sed 's://.*::' "$KT/InAppVoices.kt")
f38=""
echo "$svc" | hasp 'if (pkg != defaultEngine && !InAppVoices.isInApp(pkg)) rebuiltEngineList.add(pkg)' \
  || f38="$f38 a stored in-app engine can reach the engine list;"
echo "$svc" | hasp 'defaultEngine != "Disable" && !InAppVoices.isInApp(defaultEngine))' \
  || f38="$f38 the phone language's in-app voice can become the first engine;"
echo "$svc" | hasp 'if (InAppVoices.isInApp(rawPkg)) return$' \
  || f38="$f38 recoverEngineNotReadyMain can add or restore an in-app voice;"
echo "$ef" | hasp 'lastScanVoices.filter { !InAppVoices.isInApp(it.pkg) }' \
  || f38="$f38 the saved scan can carry in-app rows;"
# THE LINE IS NOT THE RULE (2027-01-01). This anchor has now been rewritten twice by hand - once for Piper alone,
# once, on 5bac2c7, when Phonon became a second in-app engine - and each time the fix was the new literal line, which
# is the shape that breaks again the moment that line moves. It cost two runs: 5bac2c7 failed this whole job in its
# pre-flight ("the tree ALREADY fails a check") before a single case ran, and the red named nothing. So the rule is
# stated as what it is: isInApp must recognise EVERY in-app engine. The set comes from the sibling that already has
# to list them all - engineName's `when`, where each in-app engine gets its display name. An engine added to one and
# not the other fails here, and nobody edits this check to make it pass. Each name is matched with a boundary so that
# PiperVoices.ENGINE_NAME cannot stand in for PiperVoices.ENGINE; the substring is what a looser match would accept.
isline=$(printf '%s\n' "$iav" | grep -m1 'fun isInApp(pkg: String?): Boolean =' || true)
inapp=$(printf '%s\n' "$iav" | sed -n '/fun engineName(pkg: String?): String? = when (pkg) {/,/^    }/p' \
          | sed -n 's/^ *\([A-Za-z][A-Za-z0-9]*Voices\.ENGINE\) ->.*/\1/p' | sort -u)
[ -n "$isline" ] || f38="$f38 InAppVoices has no isInApp(pkg: String?): Boolean = line;"
# A SCAN THAT FOUND NOTHING FAILS, rather than passing because it looked at nothing.
[ -n "$inapp" ] || f38="$f38 InAppVoices.engineName names no in-app engine, so isInApp cannot be judged;"
for e in $inapp; do
  printf '%s\n' "$isline" | hasp -E "${e//./\\.}([^A-Za-z_]|$)" || f38="$f38 InAppVoices.isInApp does not name $e;"
done
[ -z "$f38" ] \
  && ok "#38 an in-app voice (Piper or Phonon) never becomes a TextToSpeech client" \
  || bad "#38$f38"

# --- 39. nothing of ours holds another app's engine alive --------------------
# REVERSED ON PURPOSE (2026-12-24, the documented path). This invariant used to
# require the opposite: every engine we bound was also STARTED, so that our death
# could not take its service down mid-sentence. That start is what made a wedged
# engine permanent - his 1217 log has the same binder (158767986) before and after
# a release, because a started service is never destroyed, and onDestroy is where
# an engine tears its own synthesis down. AOSP's own words: "When the last client
# unbinds from the service, the system destroys the service, unless the service
# was started using startService()". We no longer start it and no longer bind it,
# so the platform destroys it when our last client unbinds, and the next client's
# constructor is what asks for a fresh engine ("This will also initialize the
# associated TextToSpeech engine if it isn't already running", TextToSpeech.java).
# WHAT CARRIES THE GUARANTEE NOW: the client's own answers (onEngineProcessGone,
# fed by getVoices/getLanguage null, speakRefused and the scan), the failed-build
# counter that marks an engine wedged after three clients that cannot answer, and
# the log line that says so. docs/INVARIANTS.md #49.
f39=""
svc=$(cat app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt)
code=$(printf '%s\n' "$svc" | grep -v '^ *//')
# nothing of ours starts another app's engine service
printf '%s\n' "$code" | hasp 'startService(android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)' \
  && f39="$f39 an-engine-service-is-started-again;"
# nothing of ours binds another app's engine
printf '%s\n' "$code" | hasp -E 'bindService\(intent, conn' && f39="$f39 the-keep-alive-binding-is-back;"
printf '%s\n' "$code" | hasp 'ServiceConnection' && f39="$f39 a-service-connection-is-back;"
# the death path exists and takes the wrapper out of use
printf '%s\n' "$svc" | sed -n '/private fun onEngineProcessGone/,/^    }/p' | hasp 'state = -1' \
  || f39="$f39 the-death-handler-leaves-its-wrapper-selectable;"
printf '%s\n' "$svc" | sed -n '/private fun onEngineProcessGone/,/^    }/p' | hasp 'catch (ex: Throwable)' \
  || f39="$f39 the-death-handler-is-unguarded;"
# the backstop: three clients that cannot answer is a wedged engine, said in the log
printf '%s\n' "$code" | hasp 'private const val FAILED_BUILDS_MAX = 3' || f39="$f39 no-failed-build-limit;"
printf '%s\n' "$code" | hasp 'w.failedBuilds++' || f39="$f39 a-failed-client-is-not-counted;"
# THE GUARD IS GONE (2026-12-27), and this pins its absence. `releasedEngineRefusesRebuild` was to refuse a rebuild
# only for an engine that had ANSWERED since a release - a voice list, or a setLanguage SUCCESS, recorded as
# `wrapper.answered` - because a cold engine is exactly when the rebuild is the ask (owner, 2026-12-24, his 1227
# log: 21 restores refused on an engine that had listed 0 voices for forty minutes). It could never do even that:
# its only marker, `releasedInstance`, was written nowhere in the tree, so it returned false on every call and its
# `answered` clause never ran in a build. Deleted rather than re-armed, because a writer would re-arm the refusal
# path above with a replacement clause nobody has ever seen work. What is pinned instead is the protection that
# actually exists, three lines up: FAILED_BUILDS_MAX and `w.failedBuilds++`, i.e. three releases, then the wedged
# mark and the language moved. Bounded, not prevented.
printf '%s\n' "$code" | hasp 'releasedEngineRefusesRebuild' && f39="$f39 the-refusing-guard-is-back;"
printf '%s\n' "$code" | hasp 'if (wrapper.wedged) return true' && f39="$f39 a-cold-engine-is-refused-on-its-failed-builds;"
printf '%s\n' "$code" | hasp 'the engine itself is wedged' || f39="$f39 the-wedged-engine-is-not-reported;"
[ -z "$f39" ] \
  && ok "#39 nothing of ours holds another app's engine alive; a failed engine is replaced and then reported" \
  || bad "#39$f39"

# --- 40. the main screen's tabs are all on screen ----------------------------
# Owner, 2026-12-03 (five tabs then; four since 2026-12-08, About and help being
# back in the three-dot menu): "screen per 5 tab completely dikhni chahie Kyunki
# Yahan per screen reader user hai" -- explore by touch finds a tab only where it is drawn,
# so the row is FIXED (PrimaryTabRow: every tab an equal share of the width on
# any screen), never scrollable; each label is sized by Compose's text auto-size
# (MainTab, WholeWordsAutoSize), and the tab's name is its clearing node AFTER
# the selectable, so the Tab role lands on the one focused node. Owner,
# 2026-12-09: the Configuration tab holds System voice configuration and App
# voice configuration as its own two tabs at its top -- a fixed SecondaryTabRow
# of the same MainTab, never scrollable either. docs/INVARIANTS.md #50.
f40=""
main=$(cat app/src/main/java/com/sachinbaria/easyvoice/MainActivity.kt)
printf '%s\n' "$main" | hasp 'PrimaryTabRow(selectedTabIndex = currentPage) {' \
  || f40="$f40 the-main-screen-has-no-fixed-PrimaryTabRow;"
printf '%s\n' "$main" | sed -n '/SecondaryTabRow(selectedTabIndex = configTab) {/,/^ *}$/p' | hasp 'MainTab(' \
  || f40="$f40 Configuration-has-no-fixed-row-of-its-own-two-tabs;"
printf '%s\n' "$main" | grep -v '^ *//' | hasp 'ScrollableTabRow' \
  && f40="$f40 a-scrollable-tab-row-is-back;"
# Owner, 2026-12-10: "configuration Mein Jaate Hain FIR Jo donon system voice
# Mein bich mein jo swiping Hoti Hai vah swiping nahin rakhni hai" -- a swipe
# moves between the four main tabs only; Configuration's own two tabs are
# chosen on their own row.
# THE SLICE MUST BE FOUND BEFORE IT IS SEARCHED (2026-12-31). This read the drag body, which the swipe stopped having
# when it moved into .swipeBetweenPages - so the slice matched NOTHING, `hasp 'configTab'` on an empty string found
# nothing, and the check passed by measuring nothing at all. The invariant selftest's own case is what noticed: its
# break stopped applying to the same line for the same reason. Both are re-aimed at the call site now, and an empty
# slice is a named failure rather than a green.
sw40=$(printf '%s\n' "$main" | sed -n '/\.swipeBetweenPages(/,/^ *)$/p')
[ -n "$sw40" ] || f40="$f40 the-swipe-is-not-where-this-looks-for-it;"
printf '%s\n' "$sw40" | grep -v '^ *//' | hasp 'configTab' \
  && f40="$f40 a-swipe-walks-into-Configuration's-own-tabs;"
tab=$(printf '%s\n' "$main" | sed -n '/private fun MainTab/,/^}/p')
printf '%s\n' "$tab" | hasp 'role = Role.Tab' || f40="$f40 MainTab-is-not-a-Tab;"
printf '%s\n' "$tab" | tr -d '\n' | hasp 'onClick = onClick *) *\.clearAndSetSemantics { contentDescription = title }' \
  || f40="$f40 the-tab-name-is-not-the-clearing-node-after-the-selectable;"
printf '%s\n' "$tab" | hasp 'autoSize = WholeWordsAutoSize(' || f40="$f40 the-tab-label-has-no-auto-size;"
printf '%s\n' "$main" | sed -n '/private fun TextAutoSizeLayoutScope.fits/,/^    }/p' \
  | hasp 'minIntrinsicWidth <= constraints.maxWidth' || f40="$f40 the-auto-size-lets-a-word-break;"
[ -z "$f40" ] \
  && ok "#40 every tab is on screen, each label sized to its tab, one node per tab" \
  || bad "#40$f40"

# --- 41. a Piper chunk queued ahead waits for its turn ---------------------
# Owner, 2026-12-08: "paper voices ki bhi apni speak wali aur Hamara speakpipe
# wala ... speak wala Jo system Hai vah Ek Hi Jagah ka use Karen". A Piper chunk
# is queued ahead like an engine's (queuePiperAhead): made at once and HELD in
# the player until promote lets it play (startHeld) -- after the commit that
# names Piper as speaking, so an interrupt from then on stops it -- taken back
# alone when the chunk in front fails (PiperEngine.cancel), and stopped with its
# utterance by an interrupt that comes while another engine's chunk speaks
# (piperAheadGeneration). In the player a held item never starts and a taken-back
# one is dropped. docs/INVARIANTS.md #51; tools/verify/speakpipe (EV_PIPER) and
# tools/verify/inappplayer prove the behaviour.
f41=""
svc=$(cat app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt)
printf '%s\n' "$svc" | sed -n '/^        fun queuePiperAhead(/,/^        }/p' | hasp '^ *held = true)$' \
  || f41="$f41 the-chunk-queued-ahead-is-not-held;"
promote=$(printf '%s\n' "$svc" | sed -n '/^        fun promote(queued: AheadChunk) {/,/^        }/p')
printf '%s\n' "$promote" | hasp 'PiperEngine.startHeld(piper)' || f41="$f41 promote-never-lets-it-play;"
printf '%s\n' "$promote" | awk '/if \(ok\) speakingPkg = queued.wrapper.pkg/ { c = 1 } /PiperEngine.startHeld\(piper\)/ { if (!c) b = 1 } END { exit b }' \
  || f41="$f41 it-may-play-before-the-commit;"
printf '%s\n' "$svc" | sed -n '/^        fun cancelAhead(stopEngine: Boolean) {/,/^        }/p' | hasp 'PiperEngine.cancel(piper)' \
  || f41="$f41 a-take-back-leaves-it-in-the-player;"
stopper=$(printf '%s\n' "$svc" | sed -n '/^    override fun onStop() {/,/^    }/p')
printf '%s\n' "$stopper" | hasp 'piperAhead = piperAheadGeneration == stoppingGeneration' || f41="$f41 an-interrupt-does-not-see-it;"
printf '%s\n' "$stopper" | hasp 'InAppVoices.stop(PiperVoices.ENGINE, orderOf(stoppingGeneration))' || f41="$f41 an-interrupt-does-not-stop-it;"
player=$(cat app/src/main/java/com/sachinbaria/easyvoice/InAppPlayer.kt)
printf '%s\n' "$player" | sed -n '/    private fun startNext() {/,/^    }/p' | hasp 'if (!next.item.released) return' \
  || f41="$f41 the-player-starts-a-held-chunk;"
printf '%s\n' "$player" | hasp 'private fun dead(item: Item) = stopped(item.order) || item.cancelled' \
  || f41="$f41 the-player-plays-a-taken-back-chunk;"
[ -z "$f41" ] \
  && ok "#41 a Piper chunk queued ahead is held until its turn, and taken back or stopped with it" \
  || bad "#41$f41"

# --- 42. every engine is held, and none of them by a binding of ours --------
# Owner, 2026-12-10: "binding wala jo hai vah sahi tarike se nahin hua hai ...
# application update ke bad Google TTS kam kar raha tha but ab ... fir se
# gadbadi". Build 1042 left the engines no language used unheld (no client, no
# keep-alive, no start) and gave the keep-alive BIND_INCLUDE_CAPABILITIES and its
# own callback thread; Google went silent after an update again in the two
# updates whose OLD process ran that code. All three are undone: the walk starts
# the engines in use, then every other one (the second wave), each bound,
# built and started (keepEngineStarted); the keep-alive binding is
# The binding is deleted outright (2026-12-24, invariant #39): what remains of
# this rule is that every engine the app knows about has a CLIENT of ours, built
# through the system, and that nothing of ours binds or starts another app's
# engine service. The Piper bridge still binds its three entry points in its own
# JNI_OnLoad.
# docs/INVARIANTS.md #52.
f42=""
svc=$(cat app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt)
code=$(printf '%s\n' "$svc" | grep -v '^ *//')
walk=$(printf '%s\n' "$svc" | sed -n '/    private fun startNextInitEngine() {/,/^    }/p')
printf '%s\n' "$walk" | hasp 'secondWave = (0 until count).filter { it !in first }' \
  || f42="$f42 the-unused-engines-are-not-the-second-wave;"
printf '%s\n' "$svc" | sed -n '/    private fun initFinished() {/,/^    }/p' | hasp 'for (myIndex in rest) startEngineClient(myIndex)' \
  || f42="$f42 the-second-wave-is-never-started;"
printf '%s\n' "$code" | hasp -E '\bdormant\b|wakeIfDormant|wakeDormantMain' && f42="$f42 an-engine-is-left-unheld-again;"
# THE BINDING ITSELF IS GONE (2026-12-24, invariant #39): there is no keep-alive to be plain or otherwise. What this
# invariant still owns is that EVERY engine the app knows about is held by a client of ours - the walk builds the
# engines in use, then the second wave for the rest - so no engine is left dormant for want of a client.
printf '%s\n' "$code" | hasp 'bindService(intent, conn' && f42="$f42 the-keep-alive-binding-is-back;"
printf '%s\n' "$code" | hasp -E 'BIND_INCLUDE_CAPABILITIES|keepAliveExecutor' && f42="$f42 the-keep-alive-has-capabilities-or-its-own-thread-again;"
printf '%s\n' "$code" | hasp 'BIND_ABOVE_CLIENT' && f42="$f42 BIND_ABOVE_CLIENT-is-used;"
bridge=$(cat app/src/main/cpp/piper_bridge.c)
printf '%s\n' "$bridge" | sed -n '/JNIEXPORT jint JNICALL JNI_OnLoad(/,/^}/p' | hasp 'RegisterNatives(env, cls, &methods\[i\], 1)' \
  || f42="$f42 the-Piper-bridge-binds-nothing-at-load;"
grep -q '^    JNI_OnLoad;$' app/src/main/cpp/piper_exports.map || f42="$f42 the-Piper-bridge-hides-JNI_OnLoad;"
[ -z "$f42" ] \
  && ok "#42 every engine is held by a client of ours; nothing binds another app's engine; Piper binds at load" \
  || bad "#42$f42"

# --- 43. a Piper voice ONNX Runtime cannot open is never installed; the
# smaller ONNX Runtime goes into every release build, and each APK says which.
# The download asks ONNX Runtime to open the model before the voice is marked
# installed (a refused voice failed at every word), honours a Cancel pressed
# meanwhile, and counts exactly the refusals that are a verdict on the model.
# A voice already on the phone is asked on the split thread, never on the one
# speech waits on. The release build takes ONNX Runtime from the repository CI
# built when there is one (APKs and bundle alike), only from there, and checks
# what each APK carries. docs/INVARIANTS.md #53.
f43=""
# THE SUBJECT MOVED AND THE SLICE MOVES WITH IT (2026-12-24). The download is start() -> downloadInPlace()
# with the shared tail in finishInstall(); the two things this asserts - the model opened before the voice
# is marked installed, and a Cancel honoured in between - both live in finishInstall.
dl=$(sed -n '/    private suspend fun finishInstall(/,/^    }/p' app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt)
[ -n "$dl" ] || f43="$f43 the-install-path-is-not-where-this-looks-for-it;"
printf '%s\n' "$dl" | awk '/PiperEngine.cannotOpen\(modelFile/{c=NR} !m && /voice.json.part/{m=NR} END{exit !(c && m && c<m)}' \
  || f43="$f43 a-download-installs-a-voice-unopened;"
# TWO CANCELS MATTER AND THEY ARE TWO ASSERTIONS, NOT ONE (2026-12-24). Opening the model takes up to a second,
# so a Cancel pressed there must be honoured before the language set-up starts; and the language set-up waits
# on the network now, so a Cancel arriving during it must be honoured before "Downloaded" is ever said. A
# single presence check cannot tell which of the two calls it found - that was 0104's finding, and it stays.
d43c=$(printf '%s\n' "$dl" | grep -v '^ *//')
read -r c43 a43 m43 e431 e432 <<EOPOS
$(printf '%s\n' "$d43c" | awk '/PiperEngine.cannotOpen\(modelFile/{c=NR} /PiperEngine.awaitLanguage\(ctx/{a=NR} !m && /voice.json.part/{m=NR} /ensureActive\(\)/ { if (c && !a) e1=NR; else if (a && !m) e2=NR } END{ printf "%s %s %s %s %s\n", c, a, m, e1, e2 }')
EOPOS
{ [ -n "$e431" ] && [ -n "$e432" ]; } \
  || f43="$f43 a-cancel-during-the-check-installs-it(open-check-to-language=${e431:-none},language-to-marker=${e432:-none});"
pe=$(cat app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt)
printf '%s\n' "$pe" | sed -n '/    @JvmStatic fun prepare(/,/^    }/p' | hasp 'splitThread.post { checkOpens(ctx, key) }' \
  || f43="$f43 a-voice-on-the-phone-is-unchecked-or-checked-where-speech-waits;"
opens=$(printf '%s\n' "$pe" | sed -n '/    private fun opens(/,/^    }/p')
for code in ORT_INVALID_GRAPH ORT_NOT_IMPLEMENTED ORT_INVALID_PROTOBUF ORT_NO_MODEL; do
  printf '%s\n' "$opens" | hasp "OrtErrorCode.$code" || f43="$f43 $code-is-no-refusal;"
done
wf=$(grep -v '^ *#' .github/workflows/build.yml)
printf '%s\n' "$wf" | hasp 'gradle-retry.sh assembleRelease -PevAbiSplit \$EV_ORT_ARG' || f43="$f43 the-APKs-ignore-the-smaller-ONNX-Runtime;"
printf '%s\n' "$wf" | hasp 'gradle-retry.sh :app:bundleRelease \$EV_ORT_ARG' || f43="$f43 the-bundle-ignores-the-smaller-ONNX-Runtime;"
printf '%s\n' "$wf" | hasp 'tools/check/ort-inside.sh "\$apk" "\$EV_ORT_KIND"' || f43="$f43 nothing-checks-which-ONNX-Runtime-is-inside;"
grep -q 'includeModule("com.microsoft.onnxruntime", "onnxruntime-android")' settings.gradle.kts \
  || f43="$f43 the-smaller-ONNX-Runtime-is-not-the-only-source;"
grep -q -- '--include_ops_by_config "$ROOT/tools/ci/ort/ops.config"' tools/ci/ort/build.sh || f43="$f43 the-build-keeps-every-operator;"
# Without telemetry the library has no ai.onnxruntime.telemetry.HttpClient
# natives; their one caller is ONNX Runtime's TelemetryInitializer provider, which
# the manifest must keep removing, or the app would fail at its start.
if grep -q -- '--no_telemetry' tools/ci/ort/build.sh; then
  grep -A3 'android:name="ai.onnxruntime.TelemetryInitializer"' app/src/main/AndroidManifest.xml | hasp 'tools:node="remove"' \
    || f43="$f43 the-telemetry-provider-is-back-but-its-natives-are-gone;"
fi
# The eSpeak NG tables ship as a stored zip compressed with xz (2026-12-22), stored
# in the APK as it is, read through XZInputStream; the whole-data archives of the
# builds before never ship beside it.
grep -q 'zipfile.ZipFile(stored, "w", zipfile.ZIP_STORED)' tools/ci/espeak-data.py && grep -q -- '--check=crc64' tools/ci/espeak-data.py && grep -q -- '"-T1"' tools/ci/espeak-data.py \
  || f43="$f43 the-eSpeak-tables-are-not-a-stored-zip-in-xz;"
printf '%s\n' "$pe" | hasp 'ZipInputStream(XZInputStream(ctx.assets.open(CORE_ASSET)' || f43="$f43 the-app-does-not-read-the-core-xz;"
grep -q 'noCompress += "xz"' app/build.gradle.kts || f43="$f43 the-APK-deflates-the-xz-data-again;"
grep -q 'the whole eSpeak NG data would ship again' app/build.gradle.kts || f43="$f43 the-whole-eSpeak-data-could-ship-again;"
[ -z "$f43" ] \
  && ok "#43 a Piper voice ONNX Runtime cannot open is never installed; the smaller ONNX Runtime ships, checked" \
  || bad "#43$f43"

# --- 44. Piper's voice folders: nothing unfinished stays, nothing half-deleted -
# (2026-12-11) A download the process died in left its folder (a config and up
# to 60 MB of model, no voice.json) listed nowhere and never removed; a split
# still writing while the voice was deleted left one too. The service's start
# deletes every folder no voice will be read from, after the sherpa-onnx
# take-back and never one being downloaded (the download registers under
# filesLock, the clean-up decides and deletes under it); a deleted voice's
# folder goes on the split thread, after any split of it in flight.
# docs/INVARIANTS.md #54, tools/verify/piperfiles.
f44=""
pv=$(sed 's://.*::' "$KT/PiperVoices.kt")
ia=$(sed 's://.*::' "$KT/InAppVoices.kt")
del=$(printf '%s\n' "$ia" | sed -n '/fun deleteRemovedFiles(/,/^    }/p')
adopt=$(printf '%s\n' "$del" | grep -n 'PiperVoices.adoptSherpaVoices(ctx)' | head -1 | cut -d: -f1)
clean=$(printf '%s\n' "$del" | grep -n 'PiperVoices.deleteUnfinished(ctx)' | head -1 | cut -d: -f1)
{ [ -n "$adopt" ] && [ -n "$clean" ] && [ "$adopt" -lt "$clean" ]; } || f44="$f44 unfinished-folders-are-not-cleaned-after-the-take-back;"
du=$(printf '%s\n' "$pv" | sed -n '/fun deleteUnfinished(/,/^    }/p')
printf '%s\n' "$du" | hasp 'synchronized(filesLock) {' || f44="$f44 the-clean-up-decides-outside-the-lock;"
printf '%s\n' "$du" | hasp 'downloadsFlow.value.containsKey(key) || jobs.containsKey(key) || finished(ctx, key)' || f44="$f44 the-clean-up-may-take-a-download-or-a-voice;"
# THE SLICE, NOT THE WHOLE FILE (2026-12-31). The whole-file form passed only because the pattern is long: the day a
# second site writes that exact line, deleting the real one at downloadInPlace would leave this green - the trap the
# 2026-12-31 transport change named in its own comment. Sliced to the function that registers the download, and the
# slice is asserted before it is searched, so "the function moved" and "the call is missing" cannot look the same.
dip44=$(printf '%s\n' "$pv" | sed -n '/private fun downloadInPlace(/,/^    }/p')
[ -n "$dip44" ] || f44="$f44 the-in-place-fetch-is-not-where-this-looks-for-it;"
printf '%s\n' "$dip44" | hasp 'synchronized(filesLock) { downloadsFlow.update' || f44="$f44 a-download-registers-outside-the-lock;"
printf '%s\n' "$pv" | sed -n '/private fun readInstalled(/,/^    }/p' | hasp 'if (!finished(ctx, key)) continue' || f44="$f44 the-list-and-the-clean-up-ask-different-questions;"
# THE RANGE MUST BE FOUND BEFORE IT IS READ (2026-12-24). This opened on the literal parameter list, and the junk
# audit's patch 0004 added `onDone: (Boolean) -> Unit = {}` to it, so the range matched NOTHING and the check went
# red on an empty body - a red that says "the call is missing" when what is missing is the pattern. A range that
# matches nothing and a body that genuinely lacks the call must not look the same: this asserts the function is
# there FIRST, and the property second.
delrange=$(printf '%s\n' "$pv" | sed -n '/fun delete(context: Context, key: String/,/^    }/p')
[ -n "$delrange" ] || f44="$f44 the-delete-function-was-not-found-so-nothing-was-checked;"
printf '%s\n' "$delrange" | hasp 'PiperEngine.forget(key) {' || f44="$f44 a-deleted-voice-s-folder-goes-beside-a-split;"
sed 's://.*::' "$KT/PiperEngine.kt" | sed -n '/fun forget(key: String, then: () -> Unit) {/,/^    }/p' | hasp 'splitThread.post { then() }' \
  || f44="$f44 the-folder-is-not-deleted-on-the-split-thread;"
[ -z "$f44" ] \
  && ok "#44 Piper's unfinished voice folders are deleted, never one being downloaded; a deleted voice waits for its split" \
  || bad "#44$f44"

# --- 45. the Test button never waits on the synthesis thread (2026-12-11) ---
# That thread is the screen reader's too, and AOSP stops only the CALLER's own
# current item on a flush (TextToSpeechService.stopForApp), so a Test -- Easy
# Voice's own request -- waiting there for a starting engine held the screen
# reader's speech behind it, up to that engine's 30 s init watchdog (28.8 s
# measured on the JVM). The wait is Voice setup's: speakTest asks whenReady
# before it speaks, VoiceSetupActivity waits on engineEvents with coroutines,
# and engineSettled ticks engineEvents.
f45=""
svc45=$(sed 's://.*::' "$KT/EasyVoiceTtsService.kt")
printf '%s\n' "$svc45" | hasp -E 'bypassed.*await|await[A-Za-z]*\([^)]*\(Test\)' \
  && f45="$f45 the-Test-waits-on-the-synthesis-thread-again;"
printf '%s\n' "$svc45" | sed -n '/private fun engineSettled() {/,/^    }/p' | hasp 'engineEventsFlow.update' \
  || f45="$f45 engineSettled-does-not-tick-engineEvents;"
sed 's://.*::' "$KT/VoiceRows.kt" | sed -n '/fun speakTest(/,/^    }/p' | hasp 'whenReady(row.pkg)' \
  || f45="$f45 speakTest-speaks-without-asking-whenReady;"
vsa45=$(sed 's://.*::' "$KT/VoiceSetupActivity.kt")
printf '%s\n' "$vsa45" | hasp 'EasyVoiceTtsService.engineEvents.first' || f45="$f45 Voice-setup-does-not-wait-on-engineEvents;"
printf '%s\n' "$vsa45" | hasp 'testWhenReady = ' || f45="$f45 Voice-setup-does-not-pass-the-gate;"
printf '%s\n' "$vsa45" | hasp 'pendingTest?.cancel(); pendingTest = null' || f45="$f45 a-kept-Test-is-never-dropped;"
[ -z "$f45" ] \
  && ok "#45 the Test waits for its engine on Voice setup, never on the synthesis thread" \
  || bad "#45$f45"

# --- 46. the log file is set as the process starts (2026-12-11) -------------
# Only the TTS service's onCreate set it, so in a process a SCREEN started every
# line the screens logged was dropped and Share logs answered "No log file to
# share" with logging on (reproduced on the JVM, Robolectric). App Startup's
# SettingsPreload runs first in every process; init keeps a file already set.
f46=""
sed 's://.*::' "$KT/LangStore.kt" | sed -n '/^class SettingsPreload /,/^}/p' | hasp 'EasyVoiceLogger.init(context)' \
  || f46="$f46 the-process-start-does-not-set-the-log-file;"
sed 's://.*::' "$KT/EasyVoiceLogger.kt" | sed -n '/fun init(ctx: Context) {/,/^    }/p' | hasp 'if (logFile != null) return' \
  || f46="$f46 init-does-not-keep-a-file-already-set;"
[ -z "$f46" ] \
  && ok "#46 the log file is set as the process starts, whichever component starts it" \
  || bad "#46$f46"

# --- 47. no engine is added to the pool before the startup walk (2026-12-15) --
# AOSP's TextToSpeechService.onCreate loads the default language inside our
# super.onCreate(), before initAllEngines builds the pool. With the language
# list already loaded, that load added the engine with a restore, and the walk's
# pool.clear() then orphaned the restore's client: never shut down, one more per
# service start (found running the real service on the JVM with fake engines).
f47=""
sed 's://.*::' "$KT/EasyVoiceTtsService.kt" | sed -n '/private fun recoverEngineNotReadyMain(/,/^    }/p' \
  | hasp 'if (!initDone || initializingIndex < walkList.size) return' \
  || f47="$f47 an-engine-missing-before-the-walk-is-added;"
sed 's://.*::' "$KT/EasyVoiceTtsService.kt" | sed -n '/override fun onCreate() {/,/^    }/p' \
  | awk '/initDone = true/{d=NR} /initAllEngines\(\)/{if(!d){print "early"}; if(d){print "ok"}; exit}' | hasp '^ok$' \
  || f47="$f47 initDone-is-not-set-before-the-walk;"
[ -z "$f47" ] \
  && ok "#47 no engine is added to the pool before the startup walk has built it" \
  || bad "#47$f47"

# --- 48. ONNX Runtime's dead telemetry classes are not kept (2026-12-15) ------
# proguard-rules.pro keeps ONNX Runtime's Java API but not its telemetry
# (TelemetryInitializer and ai.onnxruntime.telemetry.*), and the aar's own five
# telemetry keep lines are ignored. That is only safe while the manifest removes
# the TelemetryInitializer provider: a provider left in the manifest with its
# class stripped is a crash at every process start.
f48=""
grep -q '^-keep class !ai.onnxruntime.telemetry.\*\*, !ai.onnxruntime.TelemetryInitializer, ai.onnxruntime.\*\* { \*; }' app/proguard-rules.pro \
  || f48="$f48 the-ort-keep-rule-changed;"
grep -q 'keepRules { ignoreFrom("com.microsoft.onnxruntime:onnxruntime-android") }' app/build.gradle.kts \
  || f48="$f48 the-aar-telemetry-rules-are-not-ignored;"
python3 - "$(cat app/src/main/AndroidManifest.xml)" <<'EOP' || f48="$f48 the-manifest-keeps-the-telemetry-provider;"
import re, sys
xml = re.sub(r'<!--.*?-->', '', sys.argv[1], flags=re.S)
m = re.search(r'<provider\b[^>]*android:name="ai\.onnxruntime\.TelemetryInitializer"[^>]*>', xml, re.S)
sys.exit(0 if m and 'tools:node="remove"' in m.group(0) else 1)
EOP
[ -z "$f48" ] \
  && ok "#48 ONNX Runtime's telemetry classes are not kept, and its provider stays out of the manifest" \
  || bad "#48$f48"

# --- 49. eSpeak NG's data: the tables ship, a language comes with its voice ----
# 2026-12-22, owner: "नहीं नहीं नहीं, डेटा हमें ऐप में नहीं रखना है". The APK keeps only
# the tables every language shares (eSpeak's build products, not in its repository);
# a voice download fetches its language's file and dictionary sources from eSpeak
# NG's own repository at the pinned commit, checks every file against the build's
# catalogue, compiles the dictionary with eSpeak NG's own compiler and checks it
# against the manifest's SHA-256 and size. English comes with every language, or an
# English word inside another language is dropped. What keeps it true is checked
# here, and both build-time proofs are checked by name.
f49=""
grep -q "compiled from eSpeak NG's own sources is not" tools/ci/espeak-data.py \
  || f49="$f49 the-build-does-not-compile-eSpeak.s-sources-before-it-ships;"
grep -q 'do not speak with their own' tools/ci/espeak-data.py \
  || f49="$f49 the-build-does-not-speak-every-language-with-its-own-files;"
grep -q 'ALWAYS = "en"' tools/ci/espeak-data.py || f49="$f49 English-does-not-come-with-every-language;"
grep -q 'private const val SHARED_LANGUAGE = "en"' app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt \
  || f49="$f49 the-phone-does-not-add-English-to-every-language;"
grep -q 'raw.githubusercontent.com/espeak-ng/espeak-ng/' app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt \
  || f49="$f49 the-language-data-does-not-come-from-eSpeak-NG.s-own-repository;"
# THE SETUP IS TWO HALVES SINCE 2026-12-24, and each is checked where it lives: the files
# (fetchLanguage) talk to the network and must call nothing of eSpeak NG's, which is why they
# are off its thread; the compile (compileLanguage) IS eSpeak NG's work and must stay on it.
# An extraction that finds nothing is a failure here, not a pass: the "nothing of eSpeak's"
# line below is true of an empty string, so the two halves are proved present first.
# THE EXTRACTION DOES NOT NAME THE ANSWER'S TYPE (2026-12-24). It was `: Boolean {` in both
# anchors, and the day the halves started answering with a reason (PiperEngine.SetupFailure)
# both extractions came back empty and EVERY check below it failed for that one reason -- a
# check reporting a fault it did not have. The signature is asserted on its own line instead,
# so a change of answer is one named failure and not eight.
fl=$(sed -n '/    private fun fetchLanguage(ctx: Context, dir: File, one: LanguageData, cat: Catalog):[^{]*{/,/^    }/p' app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt)
cl=$(sed -n '/    private fun compileLanguage(dir: File, one: LanguageData):[^{]*{/,/^    }/p' app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt)
[ -n "$fl" ] || f49="$f49 the-half-that-fetches-is-not-there;"
[ -n "$cl" ] || f49="$f49 the-half-that-compiles-is-not-there;"
printf '%s\n' "$fl" | head -1 | hasp ': Setup? {' || f49="$f49 the-half-that-fetches-does-not-answer-with-a-reason;"
printf '%s\n' "$cl" | head -1 | hasp ': Setup? {' || f49="$f49 the-half-that-compiles-does-not-answer-with-a-reason;"
# THE NUMBER THAT SAYS WHY (2026-12-24): the compiler's refusal carries its status, the bytes it compiled carry
# their size, and what reaches the record is label() - "COMPILE:8" - so the code is still the index and the number
# is what a reader gets. A refusal that carried no detail would read as the bare code, which is where this started.
printf '%s\n' "$cl" | tr -d '\n' | hasp 'SetupReason(SetupFailure.COMPILE, status.toString()' \
  || f49="$f49 the-compiler's-refusal-does-not-say-what-it-refused-with;"
printf '%s\n' "$cl" | tr -d '\n' | hasp 'SetupReason(SetupFailure.COMPILE_BYTES, made.length().toString()' \
  || f49="$f49 the-dictionary-that-came-out-wrong-does-not-say-its-size;"
grep -q 'voice.key to why.label()' app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt \
  || f49="$f49 the-record-keeps-the-code-and-throws-the-number-away;"
# A DOWNLOAD THAT ENDS WITH NEITHER OUTCOME MUST SAY WHY (2026-12-24, run 51619355590), AND THE WITNESS WENT WITH
# THE TRANSPORT (2026-12-31): the downloader's own state record went with the downloader, so the test's timeout reads the
# progress map the fetch writes - a voice with an entry there got as far as fetching, one without never started. The
# three checks that pinned the downloader's states (WATCHING, QUERY_EMPTY, TERMINAL_STATUS) went with their subject.
grep -q 'last progress: \$state bytes' app/src/androidTest/java/com/sachinbaria/easyvoice/EngineCompatTest.kt \
  || f49="$f49 the-timeout-does-not-say-what-the-download-was-doing;"
printf '%s\n' "$fl" | hasp 'PiperVoices.hexDigest(local, MessageDigest.getInstance("SHA-256")) == need.sha256' \
  || f49="$f49 a-downloaded-file-is-not-checked-against-the-catalogue;"
grep -q 'not the bytes the build wrote' app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt || f49="$f49 the-fetch-does-not-check-what-it-received;"
printf '%s\n' "$fl" | hasp 'PiperNative\.' && f49="$f49 eSpeak-NG-is-called-where-the-bytes-are-fetched;"
# espeakVoiceSet is a plain var, written only on Piper's own thread and read there by the
# speak path; a write from the half that runs on Dispatchers.IO would be a data race with no
# happens-before, and the next word could skip a voice reload. Every write must be in the
# compile half or in ensureLanguage, both reached only from the posted lambda.
printf '%s\n' "$fl" | hasp 'espeakVoiceSet *=' && f49="$f49 espeakVoiceSet-is-written-off-Piper's-thread;"
# TWO WAYS THE COMPILE CAN BE WRONG, AND BOTH ARE STILL CHECKED (2026-12-24): the compiler
# refusing (its status) and the compiler finishing with something that is not what the build
# compiled (size and SHA-256). They used to share one `if`; they answer with different reasons
# now, so they are asserted separately -- one line instead of two would let half the rule go.
printf '%s\n' "$cl" | tr -d '\n' | hasp 'if (status != 0)' \
  || f49="$f49 a-compile-that-refused-is-not-checked;"
printf '%s\n' "$cl" | tr -d '\n' | hasp 'if (made.length() != one.dictSize || *PiperVoices.hexDigest(made, MessageDigest.getInstance("SHA-256")) != one.dictSha256)' \
  || f49="$f49 a-dictionary-is-not-checked-against-the-manifest;"
# SCOPED, NOT DIRECTORY-WIDE (2026-12-24). Both halves still clean up after themselves, and what they
# delete is one language's own sources - never the whole dictsource directory, which took every other
# language's sources with it and turned one failed fetch into a language that could not compile. The
# check follows the app here because the rule itself changed; the old form asserted the directory-wide
# delete and would now assert the defect.
printf '%s\n' "$fl" | tr -d '\n' | hasp 'deleteOwnSources(dir, one)' || f49="$f49 a-failed-fetch-leaves-its-sources;"
printf '%s\n' "$cl" | tr -d '\n' | hasp 'deleteOwnSources(dir, one)' || f49="$f49 a-failed-compile-leaves-its-sources;"
# THE HELPER IS CHECKED, NOT ONLY ITS NAME (2026-12-24). The two lines above say the call is there in both
# halves; they say nothing about what the call does. A helper emptied to a no-op keeps both of them green while
# a failed language leaves every source it fetched behind - the green that measured nothing, which is the fault
# this whole file exists to make impossible. So the rule is asserted where it lives: the language's own sources
# and their .part files go, and the directory-wide delete does not come back in either half or in the helper.
os=$(sed -n '/    private fun deleteOwnSources(dir: File, one: LanguageData) {/,/^    }/p' app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt)
[ -n "$os" ] || f49="$f49 the-clean-up-that-takes-one-language's-sources-is-not-there;"
printf '%s\n' "$os" | tr -d '\n' | hasp 'for (path in one.sources)' \
  || f49="$f49 the-clean-up-does-not-walk-this-language's-own-sources;"
printf '%s\n' "$os" | tr -d '\n' | hasp 'local.delete()' \
  || f49="$f49 the-clean-up-leaves-a-source-of-the-failed-language-behind;"
printf '%s\n' "$os" | tr -d '\n' | hasp 'local.name + ".part").delete()' \
  || f49="$f49 the-clean-up-leaves-a-half-downloaded-file-behind;"
printf '%s\n' "$os" | tr -d '\n' | hasp 'deleteRecursively' \
  && f49="$f49 the-clean-up-deletes-more-than-this-language's-sources;"
printf '%s\n' "$fl$cl" | tr -d '\n' | hasp 'sources.deleteRecursively()' \
  && f49="$f49 a-failure-still-deletes-every-language's-sources;"
# The marker is written only after the dictionary has been checked, so a language
# that did not finish is never taken for one that did.
# THE LITERAL MOVED, THE ASSERTION DID NOT (2026-12-29): the marker stopped being written in place by
# File.writeText -- which truncated a file a reader on Dispatchers.IO could be reading -- and became
# writeReadyMarker, which writes a .part file and moves it onto the marker's name. The line this reads is
# therefore the call, and it is still required to sit AFTER the dictionary's own check.
printf '%s\n' "$cl" | awk '/made\.length\(\) != one\.dictSize/ {a=NR} /writeReadyMarker\(dir, one\)/ {m=NR} END{exit !(a && m && a<m)}' \
  || f49="$f49 a-language-is-marked-ready-before-its-dictionary-is-checked;"
# A phone that already has the data keeps it: the setup never deletes the directory.
ee=$(sed -n '/    private fun ensureEspeak(ctx: Context): Boolean {/,/^    }/p' app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt)
printf '%s\n' "$ee" | hasp 'deleteRecursively' && f49="$f49 an-upgrade-wipes-the-data-a-voice-already-speaks-with;"
printf '%s\n' "$ee" | tr -d '\n' | hasp 'unpackCore(ctx, dir) *stamp.writeText(wanted)' || f49="$f49 the-version-is-written-before-the-tables-are-there;"
# The tables are set up after a download, not at the voice's first word.
sed -n '/    @JvmStatic fun prepare(/,/^    }/p' app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt | hasp 'ensureEspeak(ctx)' \
  || f49="$f49 the-first-word-waits-for-the-tables;"
br=$(sed -n '/^Java_com_sachinbaria_easyvoice_PiperNative_espeakCompile(/,/^}/p' app/src/main/cpp/piper_bridge.c)
printf '%s\n' "$br" | hasp 'espeak_ng_SetVoiceByName(dict)' && printf '%s\n' "$br" | hasp 'espeak_ng_SetVoiceByProperties(&select)' \
  && printf '%s\n' "$br" | hasp 'espeak_ng_CompileDictionary(source, NULL, NULL, 0, &context)' || f49="$f49 the-bridge-compiles-unlike-the-cli;"
grep -q '{"espeakCompile", "(\[B\[B)I", (void \*) Java_com_sachinbaria_easyvoice_PiperNative_espeakCompile}' app/src/main/cpp/piper_bridge.c \
  || f49="$f49 espeakCompile-is-not-registered;"
# A download marks its voice installed only once its language's data is set up (the
# fetch off Piper's thread, the compile on it -- checked below).
dl49=$(sed -n '/    private suspend fun finishInstall(/,/^    }/p' app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt)
[ -n "$dl49" ] || f49="$f49 the-install-path-is-not-where-this-looks-for-it;"
read -r a49 m49 <<EOPOS49
$(printf '%s\n' "$dl49" | awk '/PiperEngine.awaitLanguage\(ctx/{a=NR} !m && /voice.json.part/{m=NR} END{ printf "%s %s\n", a, m }')
EOPOS49
{ [ -n "$a49" ] && [ -n "$m49" ] && [ "$a49" -lt "$m49" ]; } \
  || f49="$f49 a-voice-is-marked-installed-before-its-language-is-set-up(awaitLanguage-at=${a49:-none},voice.json.part-at=${m49:-none});"
# The bytes are fetched on the IO dispatcher, then the compile is posted to Piper's own
# thread -- in that order, inside the one lock that keeps two downloads of a language that
# they share (English) from writing the same files.
sed -n '/    suspend fun awaitLanguage(context: Context, espeakVoice: String):[^{]*{/,/^    }/p' app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt \
  | tr -d '\n' | hasp 'installLock.withLock {.*withContext(Dispatchers.IO) { fetchLanguages(ctx, espeakVoice) }.*synthHandler.post {.*ensureLanguage(ctx, espeakVoice)' \
  || f49="$f49 the-fetch-or-the-compile-is-on-the-wrong-thread;"
[ -z "$f49" ] \
  && ok "#49 the eSpeak NG dictionaries ship as sources, compiled on the phone as built and checked against the manifest" \
  || bad "#49$f49"

# --- 50. a chunk on its way to an engine is always somewhere ---------------
# queueNextAhead and queuePiperAhead take the next chunk off chunkQueue and
# publish it in `ahead` only after building its listener; onDone's binder-thread
# ending reads "queue empty, nothing ahead" as the end of the text. So the
# hand-over is marked (handingAhead) from the pop to the publish under the
# queue's monitor, that ending reads the mark, `ahead` and the queue under the
# same monitor, cancelAhead takes the chunk out of `ahead` and puts it back in
# one step, and a chunk goes back on the shared queue only while its utterance
# is the current one. docs/INVARIANTS.md #60.
S50=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
f50=""
grep -qF 'synchronized(chunkQueue) { !handingAhead && ahead.get() == null && chunkQueue.isEmpty() }' $S50 \
  || f50="$f50 onDone-ends-without-the-hand-over-mark;"
[ "$(grep -A1 -F 'chunkQueue.removeAt(0)' $S50 | grep -c '^ *handingAhead = true$')" = 2 ] \
  || f50="$f50 a-queue-ahead-pop-does-not-mark-the-hand-over;"
[ "$(grep -c 'ahead\.set(' $S50)" = 2 ] && [ "$(grep -cF 'synchronized(chunkQueue) { ahead.set(queued); handingAhead = false }' $S50)" = 2 ] \
  || f50="$f50 ahead-is-published-outside-the-queue-monitor;"
grep -B1 -F 'ahead.getAndSet(null)?.also {' $S50 | hasp -F 'val queued = synchronized(chunkQueue) {' \
  || f50="$f50 cancelAhead-clears-ahead-outside-the-queue-monitor;"
[ "$(grep -c 'chunkQueue\.add(0' $S50)" = 3 ] && [ "$(grep 'chunkQueue\.add(0' $S50 | grep -vc 'if (myGeneration == synthesisGeneration)')" = 0 ] \
  || f50="$f50 a-chunk-goes-back-on-the-shared-queue-after-its-utterance-ended;"
[ -z "$f50" ] \
  && ok "#50 a chunk queued ahead is never in neither place, and none goes back into the next utterance" \
  || bad "#50$f50"

# --- 51. the GitHub APKs are recompressed by the SDK's zipalign -z ---------
# Same deflate format, fewer bytes; the phone inflates the same bytes. The step
# runs before every APK check (so they check the final files), the script
# compares every entry (names, methods, bytes) before it replaces an APK,
# verifies the new signature, and signs with every scheme. docs/INVARIANTS.md #61.
f51=""
Z51=tools/ci/zopfli-apks.sh
awk '/tools\/ci\/zopfli-apks.sh EasyVoice-/{z=NR} /tools\/check\/native-exports.sh "EasyVoice-/{e=NR} /tools\/check\/release-signature.sh EasyVoice-/{r=NR} END{exit !(z && e && r && z<e && z<r)}' .github/workflows/build.yml \
  || f51="$f51 the-APKs-are-not-recompressed-before-their-checks;"
grep -qF '"$BT/zipalign" -f -P 16 -z 4' $Z51 || f51="$f51 not-the-SDK-zipalign--z;"
grep -qF 'assert a.read(n) == b.read(n), n + ": bytes changed"' $Z51 && grep -qF 'assert i.compress_type == ib[n].compress_type, n + ": method changed"' $Z51 \
  || f51="$f51 an-APK-is-replaced-without-the-entry-by-entry-comparison;"
grep -qF -- '--v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled true' $Z51 \
  || f51="$f51 not-signed-with-every-scheme;"
grep -qF '"$BT/apksigner" verify --min-sdk-version 23 "$signed"' $Z51 || f51="$f51 the-new-signature-is-not-verified;"
[ -z "$f51" ] \
  && ok "#51 the GitHub APKs are recompressed by zipalign -z, compared entry by entry and signed again before their checks" \
  || bad "#51$f51"

# --- 52. what a restart loads is what was saved (2026-12-16) ----------------
# A round-trip test (every setting set, saved, the process restarted three ways,
# loaded again) found two losses, both in a process a screen started:
#  - "Use dedicated engines" was read only by the service's voice-list loader, so
#    such a process showed it OFF and its first save wrote false over true. It is
#    loaded by LangStore.loadFlags (ensureSettings, every process) and only there.
#  - the language list was written whether or not the process held one, so a
#    screen left before any list existed emptied the stored one. It is written
#    only once replaceAll has given the process a list (languagesKnown).
# docs/INVARIANTS.md #62.
f52=""
L52=app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt
S52=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
awk '/fun loadFlags\(/{f=1} f && /^    }/{f=0} f' $L52 | hasp -F 'EasyVoiceTtsService.dedicatedEnginesFlag = (settings[booleanPreferencesKey("dedicated_engines")] ?: false)' \
  || f52="$f52 dedicated-engines-not-loaded-by-loadFlags;"
grep -q 'dedicated_engines' $S52 && f52="$f52 the-service-reads-dedicated-engines-itself;"
[ "$(grep -c 'booleanPreferencesKey("dedicated_engines")' $L52)" = 2 ] || f52="$f52 dedicated-engines-read-or-written-elsewhere;"
awk '/fun replaceAll\(/{f=1} f && /^    }/{f=0} f' $L52 | hasp '^        languagesKnown = true$' || f52="$f52 replaceAll-does-not-mark-the-list-held;"
# THE GUARD MAY CARRY A STATEMENT, AND IT MUST STILL BE THE GUARD (2026-12-26). The branch below it makes the write
# silently do nothing, so the integrator puts a once-only notice INSIDE it - the same defect class as the failed-read
# silence at :243. That reds a pattern that demanded the literal `if (!languagesKnown) return` as the function's
# second line. What this pins has not changed: the guard is the SECOND LINE of persistLanguages, and it RETURNS -
# on that line, or inside the block it opens. It is deliberately not "somewhere near the top": a line that runs
# before the guard, or a branch that falls through without returning, still fails, and the four negative controls
# beside this check prove each of those.
guard52=$(python3 - "$L52" <<'PYEOF'
import re, sys
src = open(sys.argv[1], encoding="utf-8").read().split("\n")
i = next((k for k, l in enumerate(src) if "fun persistLanguages(" in l), None)
if i is None:
    print("writes-a-list-never-held"); raise SystemExit
body = src[i+1:]
first = body[0] if body else ""
if not first.startswith("        if (!languagesKnown)"):
    print("writes-a-list-never-held"); raise SystemExit
if re.match(r"^        if \(!languagesKnown\) return$", first):
    raise SystemExit
if re.match(r"^        if \(!languagesKnown\) \{", first):
    for l in body[1:]:
        if re.match(r"^        \}", l):
            break
        if re.match(r"^            return$", l):
            raise SystemExit
    print("has-a-branch-that-falls-through"); raise SystemExit
print("writes-a-list-never-held")
PYEOF
)
[ -z "$guard52" ] || f52="$f52 persistLanguages-$guard52;"
grep -q '^        if (languagesKnown) putLanguages(editor, snapshot())$' $L52 || f52="$f52 persistAll-writes-a-list-never-held;"
[ "$(grep -c 'putLanguages(' $L52)" = 3 ] || f52="$f52 putLanguages-called-somewhere-new;"
[ -z "$f52" ] \
  && ok "#52 dedicated engines loaded with every setting; the language list written only once the process holds one" \
  || bad "#52$f52"

# --- 53. a screen brought back into a new process shows what was saved ----
# (2026-12-16) Android recreates the screen the user was on in a new process. The
# saved scan's apply came after the screen's onCreate, so the screen built nothing:
# Voice setup "This mode has no voice settings.", the Languages list empty, Mode
# settings' preferred languages blank, a voice "not found in the last scan". A
# screen (LangStore.ensureLoaded) waits for this process's read of the saved scan
# and applies it itself; with no scan at all it holds the stored list, named. The
# service loads with ensureSettings and never waits for the scan. applyMemory
# changes nothing once a scan is applied. docs/INVARIANTS.md #63.
f53=""
L53=app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt
S53=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
E53=app/src/main/java/com/sachinbaria/easyvoice/EngineFinder.kt
b53=$(awk '/fun ensureLoaded\(ctx: Context\) \{/{f=1} f && /^    }/{f=0} f' $L53)
echo "$b53" | hasp '^        ensureSettings(ctx)$' || f53="$f53 the-screen-load-skips-the-settings;"
echo "$b53" | hasp -F 'runBlocking { read.await() }' || f53="$f53 the-screen-does-not-wait-for-the-saved-scan;"
echo "$b53" | hasp '^            if (restored != null) EngineFinder.applyMemory(restored)$' || f53="$f53 the-screen-does-not-apply-the-saved-scan;"
echo "$b53" | hasp '^            if (empty) loadLanguages(prefs(ctx))$' || f53="$f53 no-stored-list-without-a-scan;"
echo "$b53" | hasp -F 'entry.displayName = name' || f53="$f53 the-stored-list-left-without-names;"
grep -q 'LangStore\.ensureSettings(applicationContext, settings)' $S53 || f53="$f53 the-service-does-not-load-its-settings;"
grep -q 'LangStore\.ensureLoaded(' $S53 && f53="$f53 the-service-waits-for-the-saved-scan;"
awk '/fun applyMemory\(/{f=1;n=0} f{n++} f && n==2' $E53 | hasp '^        if (scanFlow.value.applied > 0) return$' || f53="$f53 applyMemory-overwrites-an-applied-scan;"
[ -z "$f53" ] \
  && ok "#53 a screen takes the saved scan before it draws; with none, the stored list, named; the service never waits for it" \
  || bad "#53$f53"

# --- 54. a cancelled Piper download ends at once, and never meets another ---
# (2026-12-16) Cancel did not touch the connection, so a download blocked on a
# stalled network lived on until its read timed out (30 s); Download pressed again
# meanwhile started a second download of the voice into the same folder, which the
# first then deleted when it woke -- a voice said "Downloaded" and gone. Now one
# job per voice from before it runs until its own finally removes it (only
# itself); Cancel closes the read connection off the caller's thread; the read's
# IOException after a Cancel is no failure. docs/INVARIANTS.md #64.
f54=""
P54=app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt
grep -q 'val job = scope.launch(start = CoroutineStart.LAZY) {' $P54 || f54="$f54 the-job-runs-before-it-is-registered;"
grep -q '^        if (jobs.putIfAbsent(voice.key, job) != null) { job.cancel(); return }$' $P54 || f54="$f54 a-second-download-of-a-voice-can-start;"
grep -q '^                jobs.remove(voice.key, coroutineContext\[Job\])$' $P54 || f54="$f54 a-download-removes-another-ones-job;"
grep -q '^                if (!isActive) return@launch$' $P54 || f54="$f54 a-cancel-is-taken-for-a-failure;"
awk '/fun cancel\(key: String\)/{f=1} f && /^    }/{f=0} f' $P54 | hasp 'scope.launch { conn.disconnect() }' || f54="$f54 cancel-leaves-the-read-blocked;"
grep -q '^        connections\[key\] = conn$' $P54 || f54="$f54 the-read-connection-is-not-registered;"
grep -q 'finally { connections.remove(key, conn); conn.disconnect() }' $P54 || f54="$f54 the-read-connection-stays-registered;"
[ -z "$f54" ] \
  && ok "#54 one download per voice until it ends; Cancel closes its connection; a Cancel is no failure" \
  || bad "#54$f54"

# --- 55. what a failure or an empty screen says is what is true -----------
# (2026-12-16) A Piper download on a phone without room failed at its end with
# "Check the internet connection"; a body the network cut short said "damaged";
# Voice setup at a place no language holds said "This mode has no voice settings";
# the stored list's names stayed in the old phone language with no scan known.
# Now: a pre-flight room check (StorageManager.getAllocatableBytes/allocateBytes,
# usableSpace below API 26) before anything is fetched, ENOSPC said as storage,
# fewer bytes than published said as the connection, the missing language said as
# such, the names given again when the phone language changes. docs/INVARIANTS.md #65.
f55=""
P55=app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt
V55=app/src/main/java/com/sachinbaria/easyvoice/VoiceScreen.kt
L55=app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt
# THE SLICE IS downloadInPlace, AND THAT MATTERS: start() has its own roomFor for the fallback's
# twice-the-space, so a slice that contained both would let the room check pass on start()'s line even
# with downloadInPlace's deleted - an assertion that cannot fail. That was 0101's finding.
d55=$(awk '/private fun downloadInPlace\(ctx: Context, voice: Voice\)/{f=1} f && /^    }/{f=0} f' $P55)
[ -n "$d55" ] || f55="$f55 the-download-path-is-not-where-this-looks-for-it;"
r=$(printf '%s\n' "$d55" | grep -n 'if (!roomFor(ctx, voice.downloadSize)) {' | head -1 | cut -d: -f1)
c=$(printf '%s\n' "$d55" | grep -n 'fetch(voice, config' | head -1 | cut -d: -f1)
{ [ -n "$r" ] && [ -n "$c" ] && [ "$r" -lt "$c" ]; } || f55="$f55 no-room-check-before-the-first-file;"
grep -q 'if (storage.getAllocatableBytes(uuid) < bytes) return false' $P55 || f55="$f55 the-room-check-is-not-the-platforms;"
# THE MAPPING LIVES IN ONE PLACE SINCE 2026-12-24 (failureKey), so it is checked there --
# and checked as a whole, because the point of #55 is that each cause says its own thing:
# a full disk is storage, a body cut short is the connection, a status code from the host
# is the host's, and a phone with no network is its own line. An extraction that finds
# nothing is a failure, not a pass: every assertion below is true of an empty string.
fk=$(awk '/fun failureKey\(ex: Throwable\): Int = when \{/{f=1} f{print} f && /^    \}$/{f=0}' $P55)
[ -n "$fk" ] || f55="$f55 the-failure-mapping-is-not-there;"
printf '%s\n' "$fk" | hasp 'noSpace(ex) -> R.string.piper_failed_storage' || f55="$f55 a-full-disk-said-as-the-network;"
printf '%s\n' "$fk" | hasp 'ex is ShortBodyException -> R.string.piper_failed_partway' || f55="$f55 a-cut-short-body-said-as-damage;"
printf '%s\n' "$fk" | hasp 'ex is HttpStatusException -> R.string.piper_failed_status' || f55="$f55 a-status-code-said-as-the-users-connection;"
# No network is answered before the folder is made and before the first byte, so the
# answer arrives at once instead of at the end of a connect timeout.
n55=$(printf '%s\n' "$d55" | grep -n 'if (!online(ctx)) {' | head -1 | cut -d: -f1)
m55=$(printf '%s\n' "$d55" | grep -n 'dir.mkdirs()' | head -1 | cut -d: -f1)
{ [ -n "$n55" ] && [ -n "$m55" ] && [ "$n55" -lt "$m55" ]; } || f55="$f55 no-network-answered-after-the-folder-is-made;"
# THE COMPARISON AND THE THROW, NOT ONE SPELLED-OUT LINE (2026-12-28). This read `if (info.size >= 0 && received <
# info.size) {` and went red on a tree whose app says `if (size >= 0 && received < size) {` and throws ShortBodyException
# from it - the behaviour the check exists for, under a renamed variable. What #55 cares about is that a body that
# ended early is compared against the published size and answered with ShortBodyException (which maps to "partway",
# asserted above); it does not care what the size is called. Both halves are still required, so dropping either the
# comparison or the throw is still a failure.
{ grep -qE '^ +if \(.*received < .*\) \{$' $P55 && grep -q 'throw ShortBodyException(' $P55; } || f55="$f55 a-cut-short-body-said-as-damage;"
# THE MISSING-LANGUAGE TEXT SAYS ONE THING NOW (2026-12-30). This read the old conditional
# `if (appPkg == null && readingMode == "none") R.string.voices_none else R.string.voices_language_gone`, which named a
# mode that has since been deleted (owner, through main) together with its string. The behaviour the check exists for is
# unchanged - a voice screen with no entry for this language says the LANGUAGE is gone, not that the mode has no
# settings - so the clause asserts that sentence and that nothing in the screen still branches on the deleted mode.
# Both halves are required: restoring the old conditional, or dropping the string, is a failure again.
{ grep -q 'text = stringResource(R.string.voices_language_gone)' $V55 && ! grep -q 'readingMode == "none"' $V55 && ! grep -q 'voices_none' $V55; } || f55="$f55 voice-setup-misnames-a-missing-language;"
grep -q '^            val again = shownIn != storedNamesIn$' $L55 || f55="$f55 stored-names-keep-the-old-phone-language;"
[ -z "$f55" ] \
  && ok "#55 a full phone, a cut-short body, a missing language and stored names each say what is true" \
  || bad "#55$f55"

# --- 56. announcements: Firebase never starts with the process --------------
# (2026-12-16) The owner sends announcements from their own app (the :sender module)
# through Firebase Cloud Messaging to the topic "announcements"; Easy Voice shows
# them as notifications (Announcements.kt, AnnouncementService.kt). Firebase's
# FirebaseInitProvider would start FirebaseApp -- and the eager FirebaseMessaging --
# on the main thread at every process start, in front of the first word a screen
# reader asks for: the manifest removes it, and Firebase starts only in
# Announcements, on a background-priority thread, from the service's startupScan
# (never onCreate), the main screen and the switch. Switched off with the topic
# left, Firebase does not start at all. The topic state is recorded only after the
# call, and only while the switch still agrees. show() obeys the switch, the
# notification permission, opens https links only, and tags its notifications so
# none replaces the persistent one. google-services is applied only when the
# owner's file is there. The sender sends a HIGH-priority data message to the SAME
# topic, and keeps its key out of every backup. docs/INVARIANTS.md #66.
f56=""
M56=app/src/main/AndroidManifest.xml
A56=app/src/main/java/com/sachinbaria/easyvoice/Announcements.kt
S56=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
B56=app/build.gradle.kts
F56=sender/src/main/java/com/sachinbaria/easyvoice/sender/FcmSender.kt
SA56=sender/src/main/java/com/sachinbaria/easyvoice/sender/SenderActivity.kt
SM56=sender/src/main/AndroidManifest.xml
{ grep -q 'KeyBytes.readAtMost(it)' $SA56 && ! grep -q 'openInputStream(uri)?.use { it.readBytes() }' $SA56; } || f56="$f56 the-picked-key-is-read-without-a-bound;"
grep -A2 'android:name="com.google.firebase.provider.FirebaseInitProvider"' $M56 | hasp 'tools:node="remove"' || f56="$f56 firebase-starts-with-the-process;"
grep -A3 'android:name=".AnnouncementService"' $M56 | hasp 'com.google.firebase.MESSAGING_EVENT' || f56="$f56 no-announcement-service;"
grep -q 'android:name="firebase_messaging_installation_id_enabled" android:value="true"' $M56 || f56="$f56 not-registered-by-installation-id;"
[ "$(grep -rl 'FirebaseApp.initializeApp' app/src/main/java | wc -l)" = 1 ] && grep -q 'FirebaseApp.initializeApp' $A56 || f56="$f56 firebase-started-outside-Announcements;"
awk '/private fun startupScan\(\) \{/{f=1} f && /^    }/{f=0} f' $S56 | hasp 'Announcements.refresh(applicationContext, "the service is ready")' || f56="$f56 the-service-does-not-start-announcements-when-ready;"
[ "$(grep -c 'Announcements.refresh(' $S56)" = 1 ] || f56="$f56 the-service-starts-announcements-elsewhere;"
grep -q 'Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)' $A56 || f56="$f56 not-on-a-background-priority-thread;"
grep -q '^        if (!want && applied == APPLIED_OFF) return$' $A56 || f56="$f56 firebase-starts-though-switched-off;"
a56=$(awk '/internal suspend fun applyChoice\(/{f=1} f && /^    }/{f=0} f' $A56)
t=$(printf '%s\n' "$a56" | grep -n '^            topic(want)$' | head -1 | cut -d: -f1)
w=$(printf '%s\n' "$a56" | grep -n 'if (LangStore.announcementsWanted(app) == want) LangStore.setAnnouncementsApplied(app, state)' | head -1 | cut -d: -f1)
{ [ -n "$t" ] && [ -n "$w" ] && [ "$t" -lt "$w" ]; } || f56="$f56 the-topic-state-recorded-before-or-against-the-call;"
grep -q '^        if (!LangStore.announcementsWanted(ctx)) {$' $A56 || f56="$f56 shown-though-switched-off;"
grep -q 'ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED' $A56 || f56="$f56 shown-without-the-permission;"
grep -q 'manager.notify(NOTIFICATION_TAG, id, notification)' $A56 || f56="$f56 announcements-not-tagged;"
grep -q 'NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH)' $A56 || f56="$f56 announcements-channel-not-high-importance;"
# THE BUILDER'S PRIORITY IS NOT CHECKED ANY MORE (2026-12-30): minSdk is 26, so the announcement has a channel on
# every device that can install the app, and the channel's IMPORTANCE_HIGH (checked above) is what makes it a
# heads-up. The builder's priority was a no-op there and was removed with its comment; #87 keeps it out.
grep -q 'takeIf { it.startsWith("https://") }' $A56 || f56="$f56 a-link-not-https;"
grep -q '^if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")$' $B56 || f56="$f56 google-services-applied-without-the-file;"
t1=$(sed -n 's/^ *const val TOPIC = "\([^"]*\)".*/\1/p' $A56); t2=$(sed -n 's/^ *const val TOPIC = "\([^"]*\)".*/\1/p' $F56)
{ [ -n "$t1" ] && [ "$t1" = "$t2" ]; } || f56="$f56 the-sender-sends-to-another-topic;"
grep -q 'put("android", JSONObject().put("priority", "HIGH"))' $F56 || f56="$f56 the-sender-sends-at-normal-priority;"
[ "$(grep -c 'instanceFollowRedirects = false' $F56)" = 1 ] || f56="$f56 the-sender-follows-a-redirect-with-a-credential;"
grep -q 'put("notification"' $F56 && f56="$f56 the-sender-sends-a-notification-message;"
{ grep -q 'android:allowBackup="false"' $SM56 && grep -q 'android:dataExtractionRules="@xml/data_extraction_rules"' $SM56; } || f56="$f56 the-senders-key-can-be-backed-up;"
[ -z "$f56" ] \
  && ok "#56 announcements: Firebase never starts with the process; the topic follows the switch; the sender reaches the same topic" \
  || bad "#56$f56"

# --- 57. logging never changes which voice is loaded (2026-12-17) ----------
# loadVoiceImpl kept a voice-set marshal for logging on only (the old read, so
# the log could name the voice): every *Default switch on a shared engine then
# read the engine's whole voice list -- in the state the owner's delay reports
# are taken in. The load decides the same way whatever any logging flag says; the
# first-sound timing that used to sit beside it retired with the logging (below).
SVC57=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
f57=""
lv57=$(awk '/^    private fun loadVoiceImpl\(/{on=1} on&&/^    \/\/ THE CONFIGURED ENGINE IS NOT READY/{on=0} on' $SVC57)
[ -n "$lv57" ] || f57="$f57 loadVoiceImpl-not-found;"
printf '%s\n' "$lv57" | grep -v '^ *//' | hasp -E 'loggingOn|isLoggingEnabled' && f57="$f57 the-load-path-depends-on-logging;"
# THE FIRST-SOUND TIMING RETIRED WITH THE LOGGING (2026-12-24). This asserted that the engine's first sound
# was stamped at the speak and read by the listener, gated on the logging switch. What left, in full: the engine's
# first sound used to be timed for one log line ("first sound from <engine>: N ms after speak <id>"); the log line
# is gone, so the timing had a writer, a reader and a discard and nothing else - the listener read the stamp and
# threw the value away, which the app's own comment said in as many words. The app no longer allocates it, no longer
# passes it and no longer stamps it, and there is nothing left for a harness to observe, because there was never
# anything for the app to observe. The latency workstream reintroduces the measurement together with a consumer and
# its own assertion (todo-01MAGHCW7P8SD78GTCAZMDC10N), and that assertion belongs to it, not to this file.
# What is asserted here is the half that survived and still matters: the load path decides the same way whatever
# any logging flag says, and the listener hands the engine's own audio through to the caller unchanged.
printf '%s\n' "$lv57" | grep -v '^ *//' | hasp -E 'firstSound' && f57="$f57 the-retired-first-sound-timing-is-back;"
grep -q 'override fun onAudioAvailable(id: String?, audio: ByteArray?) { route(id).onAudioAvailable(id, audio) }' $SVC57 || f57="$f57 the-routing-listener-drops-the-audio;"
[ -z "$f57" ] \
  && ok "#57 no logging flag changes which voice is loaded; the listener hands the engine's own audio through (the first-sound timing retired with the logging, 2026-12-24)" \
  || bad "#57$f57"

# --- 12. the workflow file must stay far under 512,000 bytes ---------------
size=$(wc -c < .github/workflows/build.yml)
[ "$size" -lt 400000 ] && ok "#12 build.yml is $size bytes" \
                       || bad "#12 build.yml is $size bytes -- at 512,000 a run is never parsed"

# --- the detector's build inputs stay CLD2-only -----------------------------
# CMakeLists carried nineteen CLD3 sources, three generated protobufs and the
# whole protobuf runtime; build.yml cloned cld3 and protobuf and ran protoc.
# All of it went with the detector. If any of those names reappear the APK has
# grown a dependency nobody asked for.
# Comment lines are stripped first in BOTH files -- CMakeLists and build.yml
# each carry a note saying these names must not come back, and a check that
# fires on its own warning is a check nobody keeps.
buildstray=$(cat app/src/main/cpp/CMakeLists.txt .github/workflows/build.yml |
             sed 's:#.*::' |
             grep -oiE 'cld3|protobuf|protoc' | sort -u || true)
[ -z "$buildstray" ] \
  && ok "no CLD3 or protobuf input in CMakeLists or build.yml" \
  || bad "a CLD3/protobuf build input is back: $buildstray"
# --- 62. turning a language back on goes through ONE function -----------------
# "A language is off" has two carriers: `disabled`, written by the Languages screen and the Home screen, and the
# "Disable" sentinel in `enginePkg`, written by the voice setup screen's Disable row (VoiceRows). The ON paths used
# to clear `disabled` only, so a language switched off from that row and on anywhere else kept enginePkg =
# "Disable" and never spoke again - every consumer returns early on that string. One fact, one place: every ON path
# calls LangStore.setLanguageOn, and no ON path clears the flag inline. A fourth ON path added later that clears it
# by hand goes red here, which is the failure mode that produced the bug.
LS62=app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt
f62=""
grep -q 'fun setLanguageOn(iso3: String)' $LS62 || f62="$f62 the-one-on-function-is-gone;"
grep -q 'const val DISABLED_ENGINE = "Disable"' $LS62 || f62="$f62 the-sentinel-has-no-name;"
# the function itself clears BOTH carriers
awk '/fun setLanguageOn\(iso3: String\)/,/^    }$/' $LS62 | grep -q 'entry.disabled = false' \
  || f62="$f62 the-on-function-does-not-clear-disabled;"
awk '/fun setLanguageOn\(iso3: String\)/,/^    }$/' $LS62 | grep -q 'DISABLED_ENGINE' \
  || f62="$f62 the-on-function-leaves-the-sentinel-behind;"
# no ON path clears the flag by hand any more
for f in $LS62 app/src/main/java/com/sachinbaria/easyvoice/ModesScreen.kt app/src/main/java/com/sachinbaria/easyvoice/LanguagesActivity.kt; do
  n=$(grep -c 'entry.disabled = false' "$f" || true)
  case "$f" in
    # TWO are allowed in LangStore: the one inside setLanguageOn, and the LOADER's (rebuildFromScan clears the flag
    # for a required language as it fills a fresh list, before any sentinel can exist). Every other file: none.
    *LangStore.kt) [ "$n" -le 2 ] || f62="$f62 langstore-clears-the-flag-inline-$n-times;";;
    *) [ "$n" -eq 0 ] || f62="$f62 $(basename $f)-clears-the-flag-inline;";;
  esac
done
# and the three ON paths call it
grep -q 'LangStore.setLanguageOn(iso3)' app/src/main/java/com/sachinbaria/easyvoice/ModesScreen.kt || f62="$f62 the-home-screen-does-not-call-it;"
grep -q 'LangStore.setLanguageOn(entry.iso3)' app/src/main/java/com/sachinbaria/easyvoice/LanguagesActivity.kt || f62="$f62 the-languages-screen-does-not-call-it;"
grep -q 'LangStore.setLanguageOn(code)' app/src/main/java/com/sachinbaria/easyvoice/LanguagesActivity.kt || f62="$f62 the-languages-row-toggle-does-not-call-it;"
awk '/fun checkedStatesFor\(/,/^    }$/' $LS62 | grep -q 'setLanguageOn(entry.iso3)' || f62="$f62 the-checked-states-do-not-call-it;"
# AN ON PATH WRITTEN AS ANYTHING BUT THE LITERAL false IS STILL AN ON PATH (2026-12-25). The check above greps for
# `entry.disabled = false` and so it passed while LanguagesActivity:321 wrote `entry.disabled = !isChecked` - an ON
# path that skipped the sentinel clearing, which is the bug the owner reported coming back through a spelling the
# gate could not see. Only `= true` is unambiguously the OFF path; every other right-hand side is an ON path or an
# expression this check cannot classify, and both belong behind setLanguageOn.
for f in app/src/main/java/com/sachinbaria/easyvoice/ModesScreen.kt app/src/main/java/com/sachinbaria/easyvoice/LanguagesActivity.kt; do
  # `[^t ]` and not `[^t]`: with a plain [^t] the space after the equals satisfies the class and `= true` matches,
  # which is how the first version of this check reported three OFF paths as ON ones. Comments are stripped first,
  # the way the rest of this file does it - the sentence explaining the bug names the code it removed.
  n=$(sed 's://.*::' "$f" | grep -cE 'entry\.disabled *= *[^t ]' || true)
  [ "$n" -eq 0 ] || f62="$f62 $(basename $f)-writes-disabled-without-setLanguageOn-$n-times;"
done
[ -z "$f62" ] \
  && ok "#62 a language is turned back on in one place, and that place clears both carriers" \
  || bad "#62$f62"

# --- 61. the advanced-detection flag starts where the store says it starts ------
# Owner, 2026-09-02: "already by default off hona chahie, hamare mein on rahata hai". LangStore's loadFlags reads
# the key with `?: false` and says in as many words not to restore it to true. The service's own field initializer
# said `true`, so a fresh process ran the CRUDER detection path - the detector's first answer with no check that
# the language is one the user enabled - until a stored value arrived to correct it. Two places state the same
# default, so the check is that they AGREE, in either direction: change one and this goes red.
SVC61=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
LS61=app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt
f61=""
init61=$(grep -oE 'var disableAdvancedFlag = (true|false)' $SVC61 | head -1 | awk '{print $NF}')
load61=$(grep -oE 'booleanPreferencesKey\("disable_advanced_detection"\)\] \?: (true|false)' $LS61 | head -1 | awk '{print $NF}')
[ -n "$init61" ] || f61="$f61 the-field-initializer-is-gone;"
[ -n "$load61" ] || f61="$f61 the-load-default-is-gone;"
[ -z "$f61" ] && [ "$init61" != "$load61" ] && f61="$f61 the-field-starts-$init61-and-the-store-starts-$load61;"
[ -z "$f61" ] && [ "$init61" != "false" ] && f61="$f61 advanced-detection-starts-ON-against-the-owner-s-instruction;"
[ -z "$f61" ] \
  && ok "#61 the advanced-detection flag starts OFF, where the store starts it and where the owner asked" \
  || bad "#61$f61"
# --- 63. every field the scan saves survives the round trip -------------------
# ScanMemory.Saved is what a scan writes, EngineFinder.Restored is what a new process reads it back into, and
# applyMemory puts it on the statics. Three lists that must name the same fields. Nothing checked that they did:
# the logging removal dropped `unread` from Restored's constructor and left a reader behind, and only the compiler
# noticed because that reader happened to sit in the same file. A field dropped from applyMemory instead compiles
# and silently never reaches a screen.
if python3 tools/check/restored-fields.py; then
  ok "#63 every field a scan saves is carried back and applied"
else
  bad "#63 a saved field does not survive the round trip"
fi

# --- 58. no deprecated API without a reason on record -----------------------
# The compiler catches a deprecated call UNLESS it is suppressed, and
# @Suppress("DEPRECATION") is exactly how one stays in the tree with a clean
# build (owner, 2026-12-23: "never use a deprecated API; use the current one
# everywhere"). tools/check/deprecated.sh fails on a suppression the allowlist
# does not name, and on a file with more than its entry allows; fewer is a note,
# so fixing one never waits on the allowlist. Its own header says what may be on
# that list and why.
if dep=$(bash tools/check/deprecated.sh 2>&1); then
  ok "#58 $(echo "$dep" | tail -1 | sed 's/^  //')"
else
  bad "#58 a deprecated API is in the tree without a reason on record"
  # The whole report, indented: the file and line of every suppression is the
  # only thing that makes this fixable from the invariants output alone.
  echo "$dep" | sed 's/^/        /'
fi

# --- 59. no numbered copy of a file in the tree -----------------------------
# "EasyVoiceTtsService (2).kt" compiles BESIDE the original: the copy declares the
# same class and the build stops on the redeclaration, while the real file keeps
# the old body -- so the change looks made and is not. It has cost three red runs
# (AudioFocus (2)/(3).kt, then EasyVoiceTtsService (2).kt and PiperText (2).kt on
# 2026-12-23). tools/check/stray-copies.sh reads TRACKED files only, so build
# output and harness downloads cannot trip it; an untracked copy cannot break a
# build either.
if copies=$(bash tools/check/stray-copies.sh 2>&1); then
  ok "#59 $(echo "$copies" | tail -1 | sed 's/^  //')"
else
  bad "#59 a numbered copy of a file is in the tree -- it compiles beside the original"
  echo "$copies" | sed 's/^/        /'
fi

# --- 60. the scan's saved lists are DATA, never proof that an engine is alive (owner, 2026-12-24) -----
# The owner's design, in his words: read the engines when one is installed, updated or removed, keep the whole
# picture from that moment, and never read it back as evidence that an engine is alive. The decisions that KEEP,
# RELEASE or RESTORE a client are a closed set, so the rule is mechanical: not one of them may mention any of the
# scan's lists. What those lists are for is elsewhere and is allowed - which voice NAME to try (loadVoiceImpl,
# loadVoiceDedicated), which engine a language was set up on (LangStore.engineFor), the language list and every
# screen - because each of those ends in a call the engine itself answers. The engine's own two proofs are a voice
# list and a setLanguage SUCCESS. (EngineWrapper.answered, which recorded them, was deleted on 2026-12-27 with its
# only reader; the decisions act on the answer itself.) Since 2026-12-27 nothing
# in this file READS that field (its one reader was the guard deleted that day), so the decisions above act on the
# answers directly rather than on the record.
fail60=$(python3 - <<'EOF'
import re
svc = open("app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt", encoding="utf-8").read()
svc = "\n".join(re.sub(r"//.*", "", l) for l in svc.split("\n"))
def body(name):
    m = re.search(r"^[ \t]*(?:private )?fun " + name + r"\(", svc, re.M)
    if not m: return None
    j = svc.index("{", m.start()); d = 0
    while True:
        c = svc[j]
        if c == "{": d += 1
        elif c == "}":
            d -= 1
            if d == 0: return svc[m.start():j+1]
        j += 1
LISTS = ("lastScanVoices", "lastScanEngines", "knownVoices", "knownVoice(", "knownDefaultVoice(",
         "defaultVoiceNames", "voiceList", "ScanMemory")
DECIDERS = ("restoreEngineMain", "releaseHeldEngine", "clientIsDead",
            "setLanguageFailed", "setVoiceFailed", "clientListsNoVoices", "speakRefused", "onEngineProcessGone",
            "recoverEngineNotReadyMain", "afterStartupFailure")
fails = []
for n in DECIDERS:
    b = body(n)
    if b is None: fails.append(n + " not found"); continue
    for name in LISTS:
        if name in b: fails.append(n + " reads " + name)
print("; ".join(fails))
EOF
) || fail60="the check itself did not run (python exited non-zero)"
[ -z "$fail60" ] \
  && ok "#60 the scan's saved lists are data: no keep/release/restore decision reads them" \
  || bad "#60 a saved list is treated as evidence of a live engine: $fail60"

# THE NOTIFICATION SWITCH TELLS THE TRUTH, AND ITS DEFAULT HAS ONE SOURCE (2026-12-24). It used to be drawn
# from the stored setting alone, and a refused startForeground() was a log line: with the logging gone, the
# one screen that could have said the foreground service was not up drew ON while none existed. What is
# drawn is the stored choice AND the refusal the service publishes. The notification permission is NOT in it since
# 2026-12-27: it decides whether a notification is DRAWN, not whether the service runs, so a switch drawn OFF for a
# missing permission would be a control that cannot fix what it displays. The default used to come from
# notificationDefaultOn() (ON from API 37); the owner removed it on 2027-01-01, so the default is a literal false
# in one place and the checks below hold that it stays one.
fail64=$(python3 - <<'EOF'
import re
adv = open("app/src/main/java/com/sachinbaria/easyvoice/AdvancedScreen.kt", encoding="utf-8").read()
ls  = open("app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt", encoding="utf-8").read()
svc = open("app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt", encoding="utf-8").read()
fails = []
m = re.search(r"SettingOption\(\s*stringResource\(R\.string\.persistent_notification\),\s*"
              r"stringResource\(R\.string\.persistent_notification_description\),\s*([^\n]*?)\s*\)", adv)
if not m:
    fails.append("the persistent-notification switch is not in the shape this gate reads")
else:
    drawn = m.group(1)
    for part in ("showNotification", "foregroundRefused"):
        if part not in drawn:
            fails.append("drawn as [" + drawn.strip() + "] without " + part)
    if "notificationsAllowed" in drawn:
        fails.append("drawn as [" + drawn.strip() + "]: the notification permission is back, and the service does not depend on it")
if "EasyVoiceTtsService.foregroundRefusedState.collectAsStateWithLifecycle()" not in adv:
    fails.append("the screen does not read the published refusal")
if not re.search(r'show_notification"\)\]\s*\?:\s*false', ls):
    fails.append("the stored default is not the literal false the owner asked for (2027-01-01)")
if "notificationDefaultOn" in svc or "notificationDefaultOn" in ls:
    fails.append("a platform-dependent notification default is back")
print("; ".join(fails))
EOF
) || fail64="the check itself did not run (python exited non-zero)"
[ -z "$fail64" ] \
  && ok "#64 the notification switch is drawn from the choice and the refusal, and the permission is not its subject" \
  || bad "#64 the notification switch can claim ON without a foreground service: $fail64"

# THE BASELINES ARE PART OF THE GATE, SO THEY ARE CHECKED (2026-12-24). A baseline row is what lets a red stay red
# without mailing anyone, which makes it the most abusable file in tools/ci: a malformed row could excuse a harness
# nobody runs, a row with no owner is an excuse with no one behind it, and a row for a harness that has left the
# push list is a dead number reading as a recorded state. Five fields, a numeric value, an owner, a way to zero,
# and a harness that is actually on the list.
if [ -f tools/ci/harness-baselines.tsv ]; then
  # SEVEN FIELDS SINCE 2026-12-25: the direction, and what the figure counts, joined the row. This check can see the
  # SHAPE of a row and nothing about whether its number is right - it always could only see the shape - but the shape is
  # what stops a row becoming an excuse: a figure, a direction that is one of the three the mechanism understands, a
  # number, an owner, what the figure counts, and what would bring it to zero. A row with no direction is the defect
  # this replaced, so it is checked for here as well as in harness-run.sh.
  bl_bad=$(awk -F'\t' '/^#/ {next} NF == 0 {next} { if (NF != 7 || $3 !~ /^(up|down|exact)$/ || $4 !~ /^[0-9]+$/ || $5 == "" || $6 == "" || $7 == "") printf "%s(%s) ", $1, $2 }' tools/ci/harness-baselines.tsv)
  pset=$(sed -n 's/^PUSH_SET="\(.*\)"$/\1/p' tools/ci/harness-run.sh)
  for bl_h in $(awk -F'\t' '!/^#/ && NF { print $1 }' tools/ci/harness-baselines.tsv | sort -u); do
    printf '%s\n' $pset | grep -qx "$bl_h" || bl_bad="$bl_bad $bl_h(not-on-the-push-list)"
  done
  [ -z "$bl_bad" ] \
    && ok "#65 every baseline row is a figure, a direction (up, down or exact), a number, an owner, what it counts and a way to zero, for a harness the push list runs" \
    || bad "#65 a baseline excuses something it cannot: $(printf '%s' "$bl_bad" | tr -s ' ')"
else
  bad "#65 the baseline file tools/ci/harness-baselines.tsv is gone, and harness-run.sh reads it"
fi

# --- 73. the client is answered before the synthesis thread is released ----
# THE ORDER IS THE FIX (2026-12-27, piper #82). For a file client, AOSP's SynthesisToFileOutputStreamSpeechItem
# closes its FileOutputStream as the last statement of playImpl, i.e. the moment onSynthesizeText returns, and
# FileSynthesisCallback.closeFile only drops its own reference. done() writes the WAV header AFTER it sets mDone, so
# a channel closed first makes that write throw ClosedChannelException: the framework returns ERROR without
# dispatchOnSuccess and the client waits for an onDone that never comes. endSynthesis therefore answers first and
# releases second. Comments are stripped before the two are compared, so a comment cannot satisfy this check -- the
# one thing a comment cannot do is run in the other order.
fail73=$(python3 - <<'EOF'
import sys
svc = open("app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt", encoding="utf-8").read()
i = svc.find("private fun endSynthesis(")
if i < 0:
    print("endSynthesis is gone or renamed; point this gate at wherever it moved")
    sys.exit(0)
j = svc.find("private fun unlockSynthesis(", i)
body = svc[i:(j if j > 0 else len(svc))]
code = "\n".join(line.split("//")[0] for line in body.splitlines())
ans = code.find("finishCallback(")
rel = code.find("endedByEngine =")
if ans < 0:
    print("endSynthesis no longer calls finishCallback( itself; if the answer moved into a helper, this gate must read"
          " the helper, or it is checking nothing")
elif rel < 0:
    print("endSynthesis no longer releases the synthesis thread with `endedByEngine =`; if the release moved, this"
          " gate must follow it, or it is checking nothing")
elif rel < ans:
    print("the synthesis thread is released BEFORE the client is answered -- finishCallback( must come first, because"
          " the framework closes the file channel the moment onSynthesizeText returns and done() writes the WAV header"
          " after it sets mDone (piper #82: ClosedChannelException, no dispatchOnSuccess, a client that waits forever)"
          ". Answer first, release second: the synthesis thread cannot return while the answer is still running on it")
EOF
) || fail73="the check itself did not run (python exited non-zero)"
[ -z "$fail73" ] \
  && ok "#73 the client is answered before the synthesis thread is released" \
  || bad "#73 the order in endSynthesis is reversed: $fail73"

# --- 74. a clearing node is the LAST semantics modifier in its chain ----------
# WHY THE ORDER IS LOAD-BEARING (2026-12-27, read in compose-ui 1.13.1). LayoutNode.calculateSemanticsConfiguration walks
# the modifier chain tail-to-head and does `if (it.shouldClearDescendantSemantics) { config = SemanticsConfiguration();
# config.isClearingSemantics = true }` at the moment it reaches the clearing node. So a clearing node placed FIRST in the
# chain is reached LAST, and it resets the config that selectable/toggleable/clickable have already filled: the control
# keeps its name and loses its role, its selected state and, worse, its click action for a screen reader. Placed LAST it
# is reached FIRST, resets an empty config, and everything applied after it in the walk survives - which is why the
# app's rows announce "English, United States, selected, radio button" and why they pass the one-node check.
# A CONTROL THAT READS CORRECTLY AND SAYS NOTHING ABOUT BEING CHOSEN IS THE FAILURE THIS CATCHES.
fail74=$(python3 - <<'EOF'
import pathlib, re
# Modifiers that contribute semantics to the SAME node. Matched WITHOUT requiring a parenthesis: a trailing-lambda call
# (`.clickable { }`) has none, and the first version of this check missed exactly that - the selftest case caught it.
# \b keeps `selectable` from matching `selectableGroup`, which is matched in its own right because it writes collection
# info onto the node it is applied to.
AFTER = re.compile(r"\.(selectableGroup|selectable|triStateToggleable|toggleable|combinedClickable|clickable|semantics)\b")
bad = []
for root in ("app/src/main/java", "sender/src/main/java"):
    for path in sorted(pathlib.Path(root).rglob("*.kt")):
        try:
            lines = path.read_text(encoding="utf-8").splitlines()
        except OSError:
            continue
        for i, line in enumerate(lines):
            if "clearAndSetSemantics" not in line:
                continue
            # The chain's tail: what follows the clearing node on its own line, then every following line that
            # continues the chain (starts with a dot).
            tail = [(i + 1, line.split("clearAndSetSemantics", 1)[1])]
            j = i + 1
            while j < len(lines):
                nxt = lines[j].strip()
                # A COMMENT BETWEEN TWO LINKS OF THE CHAIN NEITHER CONTINUES IT NOR ENDS IT. Skipping it matters both
                # ways: stopping at one would switch the check off for that chain (the style here does put a note
                # between modifiers), and scanning one would fire on a comment that merely names `.clickable`.
                if nxt.startswith("//") or nxt.startswith("/*") or nxt.startswith("*"):
                    j += 1
                    continue
                if not nxt.startswith("."):
                    break
                tail.append((j + 1, nxt))
                j += 1
            for lineno, text in tail:
                hit = AFTER.search(text)
                if hit:
                    bad.append(path.as_posix() + ":" + str(i + 1) + ": clearAndSetSemantics is followed by ." +
                               hit.group(1) + " at :" + str(lineno) +
                               " - MOVE THE CLEARING NODE TO THE END OF THE CHAIN: it resets the node's config when "
                               "the chain is folded, so anything after it is erased (role, selected, and the click "
                               "action a screen reader needs)")
                    break
print("; ".join(bad))
EOF
) || fail74="the check itself did not run (python exited non-zero)"
[ -z "$fail74" ] \
  && ok "#74 a clearing node is the last semantics modifier in its chain" \
  || bad "#74 a clearing node erases what comes after it: $fail74"

# #75 A REQUEST THAT IS DROPPED IS STILL ANSWERED (2026-12-27). The speak path used to leave a request on the floor at
# five places - `if (isStopped || isFlushed) return`, and the two commit checks - and a client that reached one got no
# onStart, no onDone and no onError while the app's log said nothing for that request at all. Silence is the one answer
# this app may not give: a client told nothing cannot retry, fail over or fall back, and t4e found it on seven of twelve
# API levels as a thirty-second wait. The shape is mechanical, so it is pinned mechanically: a bare return on those
# conditions fails, and a place that genuinely has no client waiting says so on the line with `no-client`.
fail75=$(python3 - <<'EOF'
import pathlib, re
# A bare return on either condition. `answerDropped(...)`/`finishCallback(...)` before the return, or a `no-client`
# marker on the line, is what makes it legal - and the marker is deliberate: the prefetch has no client, and pretending
# otherwise would put a done() on a request nobody made.
BARE = (re.compile(r"if \(isStopped \|\| isFlushed\) return$"),
        re.compile(r"if \(![A-Za-z_]*ommitted\) return(@Runnable)?$"))
bad = []
for root in ("app/src/main/java", "sender/src/main/java"):
    for path in sorted(pathlib.Path(root).rglob("*.kt")):
        try:
            lines = path.read_text(encoding="utf-8").splitlines()
        except OSError:
            continue
        for i, line in enumerate(lines):
            if "no-client" in line:
                continue
            code = line.split("//")[0].rstrip()
            for pat in BARE:
                if pat.search(code):
                    bad.append(path.as_posix() + ":" + str(i + 1) + ": a request is dropped here without an answer (" +
                               code.strip() + ") - the client gets no onStart, no onDone and no onError: call "
                               "finishCallback through answerDropped before returning, or mark the line no-client if "
                               "nothing is waiting on it")
                    break
print("; ".join(bad))
EOF
) || fail75="the check itself did not run (python exited non-zero)"
[ -z "$fail75" ] \
  && ok "#75 a dropped request is answered, never left silent" \
  || bad "#75 a request is left with no answer at all: $fail75"

# --- 76. every per-stage mark is written, read and printed (2026-12-28) ------
# This todo owns the measurement the logging used to carry, and invariants #57 records why it has to be asserted
# rather than trusted: the first-sound timing had a writer, a reader and a discard, and it went away with the log line
# that used it. PiperEngine.Stages is the measurement now - where an utterance's time went, in milliseconds, per
# request - TtsLatencyTest puts it in the report JSON, and report.py prints it as its own table. The check fails if
# any field of Stages stops being written on the speak path, stops being reported, or the report stops reading it.
f76=""
PE76=app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt
TT76=app/src/androidTest/java/com/sachinbaria/easyvoice/TtsLatencyTest.kt
RP76=tools/verify/ttslatency/report.py
st76=$(awk '/^    class Stages \{/{f=1;next} f&&/^    \}$/{f=0} f' $PE76 | sed -n 's/^ *@Volatile var \([A-Za-z]*\).*/\1/p')
for core in order loadNs phonemesNs pieces encoderNs firstChunkNs decodeNs deliverNs chunks ownFrames contextFrames frameMs; do
  grep -qx "$core" <<<"$st76" || f76="$f76 the-$core-stage-is-gone;"
done
grep -q 'fun lastStages(): Stages = stages' $PE76 || f76="$f76 nothing-reads-the-stages;"
for fld in $st76; do
  grep -q "stage\.$fld\b" $PE76 || f76="$f76 $fld-is-never-written;"
  grep -q "stage\.$fld\b" $TT76 || f76="$f76 $fld-never-reaches-the-report;"
done
grep -q 'PiperEngine.lastStages()' $TT76 || f76="$f76 the-latency-test-reads-no-stages;"
grep -q 'row.get("stages")' $RP76 || f76="$f76 report.py-does-not-print-them;"
[ -z "$f76" ] \
  && ok "#76 every per-stage mark is written on the speak path, reported per row and printed (load, phonemes, pieces, encoder, first chunk, decode, deliver, chunks, own/context frames, frameMs)" \
  || bad "#76 the per-stage marks are not end to end:$f76"

# --- 77. a notification's small icon is the app's own drawable (2026-12-29) ---
# Android draws a notification's small icon as a silhouette: it masks the drawable to a single colour and scales it,
# so a framework resource (android.R.drawable.*) arrives as whatever shape and padding that resource was drawn for -
# and it is the one part of a notification the app cannot restyle. The persistent notification shipped
# android.R.drawable.ic_media_play until 2026-12-29. The app already ships ic_launcher_monochrome for exactly this,
# and every notification in the tree now uses an app drawable.
#
# AN ICON CANNOT HAVE A HARNESS CASE, and this says so rather than pretending otherwise: this grep is the mechanical
# half of the proof and the shade on a real device is the other half. If the icon reads too small in the shade the fix
# is a drawable drawn for 24dp, not a different API.
f77=$(grep -rn --include='*.kt' -e 'setSmallIcon(android\.R\.drawable\.' app/src/main sender/src/main 2>/dev/null | head -5 || true)
[ -z "$f77" ] \
  && ok "#77 every notification's small icon is the app's own drawable, never a framework one" \
  || bad "#77 a notification uses a framework drawable as its small icon: $f77"

# --- 78. no language, ISO-map or notification work in the utterance (2026-12-29) ---
# The owner, twice: "the notification list, ISO maps, all these things should not come in the utterance ... the user
# has already added the languages, enabled the language, and set the TTS in the language list". What used to run in
# onSynthesizeText - reloadLanguagesIfMissing, awaitFirstScan, initIsoMaps, refreshEnabledLangs - now runs from
# ensureLanguageState, anchored at the moment the user's setup changes (LangStore.ensureList, via listVersion) and,
# for a new process, once at start. The utterance waits on a latch and does nothing else.
#
# A CHECK MUST NOT PRINT ITS OWN NOISE INTO A RED'S FIRST LINE (2026-12-31). These five reads piped a string into
# `grep -q`, and grep -q exits the moment it matches: printf then writes to a closed pipe and bash prints
# "write error: Broken pipe" to stderr. Nothing here failed - the message is noise - but why-failed.sh publishes the
# last error line it finds as the reason a job went red, and on run 52975452260 it published this one, titling a red
# in the invariant-numbering step as a compile error. A here-string cannot raise it: nothing is being written to a pipe.
# THIS IS THE POINT OF THE CHECK: a gate that passed because the work was fast would be worthless, and the work
# coming back is invisible in a green build - it only shows as a pause on a phone. The mutation that proves it: put
# reloadLanguagesIfMissing() back into onSynthesizeTextImpl and this fails by name.
f78=""
SV78=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
body78=$(awk '/private fun onSynthesizeTextImpl\(/{f=1} f{print} /"onSynthesizeText ended"/{if(f){exit}}' $SV78 | sed 's://.*::')
for tok in 'reloadLanguagesIfMissing(' 'awaitFirstScan(' 'initIsoMaps(' 'refreshEnabledLangs(' 'pushLanguageSets(' 'pushDetectSetsOnly(' 'LangStore.loadLanguages(' 'LangStore.prefs(' 'LangStore.ensureList('; do
  grep -qF "$tok" <<<"$body78" && f78="$f78 ${tok%(}-is-back-in-the-utterance;"
done
# The notification's foreground retry may stay, but only behind the one-shot latch that settles it.
grep -qF 'startForegroundIfPossible(' <<<"$body78" && ! grep -qF '!notificationSettled' <<<"$body78" \
  && f78="$f78 the-notification-retry-is-not-behind-its-latch;"
[ -z "$f78" ] \
  && ok "#78 the utterance does no language, ISO-map or notification work: it waits on one latch, and the notification retry is one-shot" \
  || bad "#78 the utterance path has work back on it:$f78"

# --- 79. nothing asks the client, nothing counts, nothing records a generation (2026-12-30) ---
# This check has now forbidden three ways of answering "whose stop was that", in the order the owner removed them:
# asking the CLIENT (callback.start() with a silent format, probeTrackRate), then comparing the generation onStop had
# recorded (stopGenerationWhenThisBegan, lastStoppedGeneration), and finally counting stops against a boundary
# (stopsSeen, stopsAtLastEnd, stopsAtUtteranceStart, stoppedBeforeStart), which dropped the utterance that followed a
# stop. His words on the last one: "वो ड्रॉप वाला हटा ही दो ... जो भी मिले हटाओ. उसके बाद देखा जाएगा, कोई प्रॉब्लम
# आएगा तो." The rule the check enforces now: the question is not answered at all, because the platform answers it - a
# stop stops what is running - and the only thing kept is stoppedByClient, for the client's own answer.
#
# The mutation that proves it: put probeTrackRate back, or a counter, or a generation record, and this fails by name.
f79=""
SV79=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
# THE COMMENTS ARE STRIPPED FIRST, AND THAT IS NOT A LOOPHOLE (2026-12-30). The service carries a removal note that NAMES
# what was deleted - stopsSeen, stopsAtLastEnd, stopsAtUtteranceStart, lastStoppedGeneration - because a hole teaches
# nothing and the next person must be told what left and why. A check that forbids a name cannot read prose that records
# its removal, so it reads the CODE only, exactly as the settings-key check above reads it (sed 's://.*::'). A counter
# that comes back comes back as code, and that is what this catches.
SV79C=$(sed 's://.*::' $SV79)
# PIPED, NOT SPLIT INTO FILENAMES (2026-12-30). This read `grep -q 'probeTrackRate' $SV79C` unquoted, so the file's
# CONTENT was word-split into filenames and grep answered "No such file or directory" about twenty times a run; the
# check could not have found the probe and the noise hid real failures. Quoting would be worse - grep would treat the
# whole content as one filename - so it goes through the pipe the banned-name loop below already uses. Same assertion,
# and now it can actually see the file.
printf '%s\n' "$SV79C" | grep -q 'probeTrackRate' && f79="$f79 the-late-stop-probe-is-back;"
for banned79 in stopsSeen stopsAtLastEnd stopsAtUtteranceStart stoppedBeforeStart stopGenerationWhenThisBegan; do
  printf '%s\n' "$SV79C" | grep -q "$banned79" && f79="$f79 a-counter-or-generation-decides-the-stop-again($banned79);"
done
printf '%s\n' "$SV79C" | grep -q 'private var lastStoppedGeneration' && f79="$f79 the-generation-record-is-back;"
# AND THE ONE FACT THAT IS KEPT MUST BE ALL THREE THINGS: declared, set where the stop arrives, and read where the
# client is answered. A flag declared and never set is a rule that reads green and answers nothing.
grep -q 'private var stoppedByClient = false' $SV79 || f79="$f79 the-clients-stop-is-not-declared;"
grep -q 'stoppedByClient = true' $SV79 || f79="$f79 nothing-records-the-clients-stop;"
grep -q 'val stopped = stoppedByClient' $SV79 || f79="$f79 nothing-reads-the-clients-stop;"
[ -z "$f79" ] \
  && ok "#79 no stop is answered by asking the client, by counting, or by a generation: only stoppedByClient is kept" \
  || bad "#79 the stop's owner is being decided again:$f79"
# --- 80. the engine says what it can do offline, the platform's way (2026-12-29) ---
# KEY_FEATURE_EMBEDDED_SYNTHESIS is how an engine tells the platform - and the screen reader - that a language can be
# spoken on the device. TalkBack's needsFallbackLocale() reads exactly this set. Until 2026-12-29 this engine answered
# nothing: no onGetFeaturesForLanguage at all, and every Voice it published carried an EMPTY feature set, so it looked
# like an engine that cannot answer the question. The rule the check keeps: the override exists, it answers with the
# embedded flag, and the voices carry the same flag rather than an empty set.
#
# The mutation that proves it: put HashSet<String>() back into onGetVoices and this fails by name.
f80=""
SV80=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
grep -q 'override fun onGetFeaturesForLanguage' $SV80 || f80="$f80 the-features-override-is-gone;"
grep -q 'KEY_FEATURE_EMBEDDED_SYNTHESIS' $SV80 || f80="$f80 nothing-says-it-is-embedded;"
grep -q 'HashSet(features)' $SV80 || f80="$f80 the-voices-carry-an-empty-feature-set;"
[ -z "$f80" ] \
  && ok "#80 the engine advertises embedded synthesis through onGetFeaturesForLanguage and through every Voice" \
  || bad "#80 the engine does not tell the platform it can speak offline:$f80"

# --- 81. whether we are in the foreground is asked, not remembered (2026-12-29) ---
# Service.getForegroundServiceType() (API 29+) is the system's answer; foregroundStarted was ours - a record of the last
# call we made, wrong the moment Android refuses one. The pre-29 path keeps the flag, and the check requires both: the
# API-29 branch asks, and the flag is still there for the versions that cannot be asked.
#
# The mutation that proves it: make isForegroundActive() return foregroundStarted again and this fails by name.
f81=""
SV81=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
fg81=$(grep -A 4 'private fun isForegroundActive()' $SV81)
grep -q 'getForegroundServiceType()' <<<"$fg81" || f81="$f81 the-foreground-state-is-remembered-not-asked;"
grep -q 'foregroundStarted' <<<"$fg81" || f81="$f81 the-pre-29-path-is-gone;"
[ -z "$f81" ] \
  && ok "#81 whether the service is in the foreground is asked of the system on 29+, and the flag still answers below" \
  || bad "#81 the foreground state is not asked of the platform:$f81"

# --- 82. the app in front is the usage history, and the caller is not asked (REVERSED 2026-12-30) ---
# App voice needs to know which app is in front. From 2026-12-29 to 2026-12-30 the caller's uid answered it for an
# ordinary caller, and only a reader's caller went to UsageStats. The owner made it a rule the other way, knowingly:
# "पर वॉइस सेट हो तब भी. कोई ज़रूरत नहीं है. यह नियम होना चाहिए." - NO caller read on the utterance path, not even when
# App voice is set up. So the app in front is the usage history and nothing else, and the trade he accepted is that an
# ordinary app that is not a screen reader gets the app in front's configuration instead of its own.
# CODE_NOTES, "the caller is not asked"; #84's reader record was reversed with it.
#
# The mutation that proves it: put any caller read back on the utterance path - the uid, the accessibility switch or
# the services list - and this fails by name.
f82=""
SV82=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
grep -Fq 'foregroundAppPackage(this)?.let { perAppSetups[it] }' $SV82 || f82="$f82 the-app-in-front-is-not-the-usage-history;"
grep -q 'fun callerPackageOf\|fun callerIsEnabledReader\|fun appInFrontForVoice' $SV82 && f82="$f82 a-caller-read-is-back-on-the-utterance-path;"
grep -q 'getPackagesForUid' $SV82 && f82="$f82 the-callers-uid-is-read-again;"
grep -q 'ACCESSIBILITY_ENABLED\|ENABLED_ACCESSIBILITY_SERVICES' $SV82 && f82="$f82 the-accessibility-record-is-read-again;"
grep -q 'if (!bypassPrefix && perAppVoiceFlag' $SV82 || f82="$f82 the-test-sentence-is-no-longer-excluded;"
[ -z "$f82" ] \
  && ok "#82 the app in front is the usage history, and no caller read runs on the utterance path (reversed 2026-12-30)" \
  || bad "#82 a caller read is back on the utterance path, or the app in front is not the usage history:$f82"

# --- 83. the reading key is built from the caller's language, not the phone's (2026-12-29) ---
# tellCoreReading's key carries a "device locale" that becomes neutralType, and it was java.util.Locale.getDefault() -
# the phone's setting, not the one the caller asked for. SynthesisRequest carries language/country/variant, which is the
# platform's answer to "what is this utterance in". The phone's locale stays as the fallback for a caller that names
# nothing, and every call site passes the request's.
#
# The mutation that proves it: drop readingLocale from a tellCoreReading call and this fails by name.
f83=""
SV83=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
grep -q 'fun requestLocaleOf(request: SynthesisRequest?)' $SV83 || f83="$f83 the-callers-locale-is-never-read;"
# THE PROPERTY, NOT THE POPULATION (2026-12-30). This used to require four occurrences, which was a count of the
# tree as it stood when the check was written: the declaration plus three call sites. Deleting a mode deletes a call
# site, and a check that goes red for a deletion it should welcome is a check that punishes the change it exists to
# protect. What the rule actually says is that EVERY call passes readingLocale, so that is what is asserted, over the
# whole file with newlines folded away so a call split across lines is still seen as one call.
# The only floor left is "there is a call site at all" - one occurrence would mean the declaration and nothing else,
# and a rule about call sites that no longer has one is measuring nothing.
fold83=$(tr '\n' ' ' < "$SV83")
calls83=$(printf '%s' "$fold83" | grep -o 'tellCoreReading(' | wc -l | tr -d ' ')
with83=$(printf '%s' "$fold83" | grep -oE 'tellCoreReading\([^)]*readingLocale' | wc -l | tr -d ' ')
[ "$calls83" -ge 2 ] && [ "$((calls83 - 1))" -eq "$with83" ] || f83="$f83 a-reading-key-is-built-from-the-phones-locale;"
[ -z "$f83" ] \
  && ok "#83 every reading key is built from the language the caller asked for, with the phone's as the fallback" \
  || bad "#83 the reading key is built from the wrong locale:$f83"

# --- 84. the route the one switch decides is the platform's; the reader record it held was REVERSED 2026-12-30 ---
# THIS GROUP'S READER HALF IS REVERSED. From 0064 to 2026-12-30, "is the caller a screen reader" was answered from
# Settings.Secure.ACCESSIBILITY_ENABLED plus ENABLED_ACCESSIBILITY_SERVICES, so a wrong "no" could not switch App voice
# off silently. The owner then made it a rule that the caller is not asked at all - "पर वॉइस सेट हो तब भी. कोई ज़रूरत
# नहीं है. यह नियम होना चाहिए." - and the three caller reads are deleted; #82 checks that none comes back. What is left
# in this group is the pair rule below, which has nothing to do with the caller and everything to do with the route.
#
# The mutations that prove the remaining clauses, each failing by name: inverting the switch, dropping the put of our
# attributes, dropping the removal of the caller's, handing the legacy stream key a value that is not the
# accessibility one, replacing a platform constant with a number, or letting the force switch come back.
# Each has its own case in selftest.sh.
f84=""
SV84=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
# THE ROUTE, DECIDED BY ONE SWITCH AND APPLIED WHERE THE PAIR LIVES (2026-12-30, owner through main: "if the switch is on
# then absolutely media, if it is off then accessibility, just that much", and "nothing extra on the utterance"). The
# utterance carries nothing of ours in either state; the client is given the platform's pair for the state the switch is
# in, and replacing it is a call the platform has. BOTH DIRECTIONS ARE CHECKED, because a switch whose ON position does
# not reach media is a switch that lies, and this group had NO case for any of it until the same commit.
grep -q 'private fun applyAudioAttributes(wrapper: EngineWrapper, client: TextToSpeech?)' $SV84 || f84="$f84 the-switch-is-not-applied-to-the-client;"
grep -q 'val pair = SpeechRoute.forStrip(stripAudioAttrFlag)' $SV84 || f84="$f84 the-switch-does-not-decide-the-route;"
grep -q 'if (wrapper.audioAttrFor == stripAudioAttrFlag) return' $SV84 || f84="$f84 the-client-is-told-again-on-every-utterance;"
grep -q 'client?.setAudioAttributes(pair)' $SV84 || f84="$f84 the-route-is-not-what-is-applied;"
SR84=app/src/main/java/com/sachinbaria/easyvoice/SpeechRoute.kt
grep -q 'setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)' $SR84 || f84="$f84 the-usage-is-not-the-platforms-constant;"
grep -q 'setUsage(AudioAttributes.USAGE_MEDIA)' $SR84 || f84="$f84 the-media-route-is-not-named;"
grep -q 'setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)' $SR84 || f84="$f84 the-content-type-is-not-the-platforms-constant;"
grep -q 'fun forStrip(stripOn: Boolean): AudioAttributes' $SR84 || f84="$f84 there-is-no-single-place-that-answers-for-the-switch;"
grep -q 'params.remove("audioAttributes")' $SV84 || f84="$f84 the-callers-attributes-are-not-removed;"
# the utterance itself must stay clean
grep -q 'params.putParcelable("audioAttributes"' $SV84 && f84="$f84 the-attributes-are-back-on-the-utterance;"
grep -q 'params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM' $SV84 && f84="$f84 the-stream-key-is-back-on-the-utterance;"
# and the force switch stays gone
grep -q 'forceAccessibilityFlag' $SV84 && f84="$f84 the-force-switch-is-back;"
# ONE OWNER FOR THE PAIR (2026-12-30). It was built in two files - the service and AppSpeech - agreeing only because
# nobody had changed either. With the switch deciding which pair is applied, a second copy is how the Test sentence gets
# routed differently from the reader's own speech and nobody hears it as a bug. Every build site must be SpeechRoute.kt.
pair_sites=$(grep -rn 'setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)\|setUsage(AudioAttributes.USAGE_MEDIA)\|setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)' $KT/*.kt | grep -v '/SpeechRoute.kt:' || true)
[ -z "$pair_sites" ] || f84="$f84 the-speech-pair-is-built-in-a-second-file:$pair_sites;"
# THE SWITCH IS APPLIED TO THE CLIENT, ONCE (2026-12-30, his decision through main: "everything through the platform,
# nothing of ours in between", and "once per engine client"). A client told again on every utterance is the per-utterance
# reconfigure this rule exists to prevent, so the guard is checked rather than assumed.
grep -q 'private fun applyAudioAttributes(wrapper: EngineWrapper, client: TextToSpeech?)' $SV84 || f84="$f84 the-switch-is-not-applied-to-the-client;"
# a real reference, not a sentence in a comment
grep -Eq 'android\.view\.[A-Za-z]|import android\.view\.' $SV84 && f84="$f84 an-android-view-reference-came-back;"
[ -z "$f84" ] \
  && ok "#84 the route the one switch decides is the platform's, and no caller read is back (the reader record was reversed 2026-12-30)" \
  || bad "#84 the reader is guessed from the attributes, or the route the one switch decides is not the platform's:$f84"

# 86. THE PACKAGE MANAGER'S FLAGS CALLS GO THROUGH ONE PLACE (2026-12-30).
# On API 33 the int-flags overloads of resolveActivity, queryIntentActivities, queryIntentServices and
# getApplicationInfo were deprecated, and each gained a typed-flags one. The typed form does not exist on 26, so the
# call is the typed one from 33 and the old one below it - in PackageQueries.kt and nowhere else. THIS IS A GREP
# BECAUSE THE COMPILER IS SILENT HERE: those calls build with no warning and no @Suppress today, so a seventh site
# would be green and invisible.
f86=""
PQ=app/src/main/java/com/sachinbaria/easyvoice/PackageQueries.kt
[ -f "$PQ" ] || f86="$f86 there-is-no-PackageQueries;"
grep -q 'fun resolveActivity(pm: PackageManager, intent: Intent)' $PQ || f86="$f86 resolveActivity-is-not-in-the-one-place;"
grep -q 'fun queryActivities(pm: PackageManager, intent: Intent)' $PQ || f86="$f86 queryActivities-is-not-in-the-one-place;"
grep -q 'fun queryServices(pm: PackageManager, intent: Intent, flags: Int)' $PQ || f86="$f86 queryServices-is-not-in-the-one-place;"
grep -q 'fun applicationInfo(pm: PackageManager, pkg: String)' $PQ || f86="$f86 applicationInfo-is-not-in-the-one-place;"
grep -q 'PackageManager.ResolveInfoFlags.of' $PQ || f86="$f86 the-resolve-flags-type-is-not-used;"
grep -q 'PackageManager.ApplicationInfoFlags.of' $PQ || f86="$f86 the-application-info-flags-type-is-not-used;"
grep -q 'Build.VERSION_CODES.TIRAMISU' $PQ || f86="$f86 the-typed-form-is-not-guarded-by-the-level-it-needs;"
# every call site of the four, outside PackageQueries.kt, must be the helper's own name
# ANY call of the five, not only the one-line shape: the tree had a queryIntentServices whose flags were on the next
# line, and a regex that wants the flag beside the name would have let exactly that shape back in. The one call that is
# not deprecated and stays where it is: Intent.resolveActivity(PackageManager), which takes one argument.
flag_sites=$(grep -rnE --include='*.kt' --include='*.java' '\b(queryIntentServices|queryIntentActivities|resolveActivity|getApplicationInfo|getPackageInfo)\(' $KT | grep -v '/PackageQueries.kt:' | grep -v 'PackageQueries.resolveActivity(' | grep -vE '\.resolveActivity\([^,()]*\)' || true)
[ -z "$flag_sites" ] || f86="$f86 the-int-flags-overload-is-called-outside-PackageQueries:$flag_sites;"
[ -z "$f86" ] \
  && ok "#86 the package manager's flags calls go through one place, in the form the level they run on has" \
  || bad "#86 a package-manager flags call is outside PackageQueries, or the one place is not what it was:$f86"

# 87. A NOTIFICATION'S LEVEL AND SOUND ARE THE CHANNEL'S (2026-12-30).
# minSdk is 26, so every notification this app posts has a channel and the channel decides its importance and its
# sound. A priority or a set of defaults on the builder is a no-op there; Announcements carried both for Android 7 and
# older, which this app can no longer install on.
f87=""
AN87=app/src/main/java/com/sachinbaria/easyvoice/Announcements.kt
# THE SEARCH IS THE WHOLE TREE UNDER THE PACKAGE, NOT ONE DIRECTORY'S GLOB (2026-12-31): $KT/*.kt stops at a
# subdirectory, so a setPriority in a subpackage would be green and invisible - the same shape as the flag-on-the-next-
# line miss in #86. Both now walk $KT with --include, so a new subpackage is covered the day it appears.
prio=$(grep -rnE --include='*.kt' --include='*.java' 'setPriority\(|setDefaults\(' $KT || true)
[ -z "$prio" ] || f87="$f87 a-notification-sets-its-own-priority-or-defaults:$prio;"
grep -q 'NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH)' $AN87 || f87="$f87 the-announcement-channel-is-not-important;"
grep -q 'setSound(' $AN87 || f87="$f87 the-announcement-channel-has-no-sound;"
[ -z "$f87" ] \
  && ok "#87 no notification sets its own priority or defaults; the channel decides both" \
  || bad "#87 a notification sets its own priority or defaults, or the announcement channel lost its level or sound:$f87"

# 88. A THREAD-SAFE COLLECTION IS THE PLATFORM'S CONCURRENT ONE (2026-12-31).
# Collections.synchronizedSet wraps a plain set and locks the whole of it; ConcurrentHashMap.newKeySet() is the
# platform's own concurrent set, needs no wrapper, and was already the idiom in EngineFinder.kt:209 while three other
# places built the wrapper. Nothing about the behaviour changes: both are thread-safe sets of non-null elements.
f88=""
sync_colls=$(grep -rnE --include='*.kt' --include='*.java' 'Collections\.synchronized(Set|Map|List|Collection)\(' $KT || true)
[ -z "$sync_colls" ] || f88="$f88 a-synchronized-collection-wrapper-is-built:$sync_colls;"
grep -rq --include='*.kt' 'ConcurrentHashMap.newKeySet' $KT || f88="$f88 the-platforms-concurrent-set-is-not-in-use;"
[ -z "$f88" ] \
  && ok "#88 a thread-safe collection is the platform's concurrent one, not a synchronized wrapper" \
  || bad "#88 a synchronized wrapper is built, or the platform's concurrent set is gone:$f88"

# 89. THE DOWNLOAD NOTICE IS DRAWN FROM THE DOWNLOAD MAP (2026-12-31).
# syncNotices takes the map of downloads and draws a notice per entry, and the ONLY thing that feeds it is the collect
# on downloadsFlow. The notices harness calls syncNotices directly with its own maps, so it stays green if that collect
# is deleted - the notice would simply never fire again, with every harness passing and nothing on screen to say so.
# Both ends are asserted here: the wire, and the function it feeds.
f89=""
P89=app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt
grep -qF 'downloadsFlow.collect { map -> bestEffort { syncNotices(app, map) } }' $P89 \
  || f89="$f89 the-download-map-is-no-longer-wired-to-the-notice;"
grep -q 'private fun syncNotices(ctx: Context, map: Map<String, Progress>)' $P89 \
  || f89="$f89 syncNotices-is-not-where-the-wire-feeds-it;"
[ -z "$f89" ] \
  && ok "#89 the download notice is drawn from the download map, through the one collect on it" \
  || bad "#89 the wire from downloadsFlow to syncNotices is gone, or the function moved:$f89"

# 90. AN ANNOUNCEMENT IS KEPT BEFORE IT IS ANNOUNCED, AND THE ANSWER IS PER MESSAGE (2026-12-31).
# The dialog is the second way a message reaches a person and it needs no notification permission, so the record is
# written where the message arrives, before the notification is attempted: an announcement that cannot be posted is
# still one that can be read. And "don't show again" is keyed by the message's own id - a global silence would swallow
# his NEXT announcement, which is the one thing this must not do.
f90=""
AN90=app/src/main/java/com/sachinbaria/easyvoice/Announcements.kt
IB90=app/src/main/java/com/sachinbaria/easyvoice/AnnouncementInbox.kt
DL90=app/src/main/java/com/sachinbaria/easyvoice/AnnouncementDialog.kt
rec90=$(grep -n 'AnnouncementInbox.record(ctx, title, body, messageId' $AN90 | cut -d: -f1 | head -1)
perm90=$(grep -n 'POST_NOTIFICATIONS' $AN90 | cut -d: -f1 | head -1)
[ -n "$rec90" ] || f90="$f90 the-message-is-not-kept;"
{ [ -n "$rec90" ] && [ -n "$perm90" ] && [ "$rec90" -lt "$perm90" ]; } || f90="$f90 the-record-is-written-after-the-notification-is-attempted;"
grep -q 'fun dismissForever(ctx: Context, id: String)' $IB90 || f90="$f90 the-answer-is-not-per-message;"
grep -qF 'onDismissForever = { AnnouncementInbox.dismissForever(context, entry.id) }' $DL90 || f90="$f90 the-dialog-answers-for-something-other-than-this-message;"
grep -q 'fun dismissAll\|announcementsSilenced' $IB90 && f90="$f90 a-global-silence-exists;"
grep -q 'delay(OPEN_DELAY_MS)' $DL90 || f90="$f90 the-dialog-does-not-wait-for-the-reader-to-hear-where-they-are;"
grep -q 'OPEN_DELAY_MS = 2500L' $DL90 || f90="$f90 the-wait-is-not-the-two-to-three-seconds-the-owner-asked-for;"
grep -qE 'fontSize|textSize' $DL90 && f90="$f90 the-dialog-sets-its-own-text-size;"
# THE WAY IT REACHES PEOPLE IS HIS CHOICE PER MESSAGE, AND THE DEFAULT IS WHAT HIS SENDER ALREADY SENDS (2026-12-31):
# a message with no mode key is a notification, a dialog message posts no notification at all, and both are recorded -
# the dialog one unanswered, the notification one read, so the dialog does not repeat what the shade already said.
mode90=$(grep -n 'if (mode == MODE_DIALOG) {' $AN90 | cut -d: -f1 | head -1)
{ [ -n "$rec90" ] && [ -n "$mode90" ] && [ "$rec90" -lt "$mode90" ]; } || f90="$f90 a-dialog-message-is-not-kept-before-the-choice-is-made;"
grep -qF 'val mode = data[MODE]?.trim()?.lowercase() ?: MODE_NOTIFICATION' $AN90 || f90="$f90 the-default-mode-is-not-the-notification;"
grep -qF 'if (mode == MODE_DIALOG) {' $AN90 || f90="$f90 a-dialog-message-can-still-post-a-notification;"
grep -qF 'acknowledged = mode != MODE_DIALOG' $AN90 || f90="$f90 the-dialog-would-repeat-what-the-notification-already-said;"
# THE LINK IS PART OF THE MESSAGE (owner, 2026-12-31, through main): "if a link is there, the OK button should bring the
# link", and with no link nothing about OK changes. It is kept with the record because the dialog is where the person is
# when they answer, and it is opened from OK and from nowhere else - Cancel does not take them out of the app.
grep -qF 'val link: String = ""' $IB90 || f90="$f90 the-record-does-not-keep-the-message-link;"
grep -qF 'link = link.orEmpty())' $AN90 || f90="$f90 the-link-is-not-recorded-with-the-message;"
grep -qF 'openLink(context, entry.link)' $DL90 || f90="$f90 the-ok-button-does-not-open-the-message-link;"
[ "$(grep -c 'openLink(' $DL90)" = 2 ] || f90="$f90 the-link-is-opened-from-somewhere-other-than-ok;"
grep -qF 'if (!link.startsWith("https://")) return' $DL90 || f90="$f90 a-link-that-is-not-https-is-opened;"
grep -qF 'AnnouncementInbox.unacknowledge(ctx, recorded)' $AN90 || f90="$f90 a-notification-that-could-not-be-posted-is-treated-as-arrived;"
FM90=sender/src/main/java/com/sachinbaria/easyvoice/sender/FcmSender.kt
SA90=sender/src/main/java/com/sachinbaria/easyvoice/sender/SenderActivity.kt
grep -qF 'mode: String = MODE_NOTIFICATION' $FM90 || f90="$f90 the-sender-defaults-to-something-other-than-a-notification;"
grep -qF 'put("mode", mode)' $FM90 || f90="$f90 the-way-it-reaches-people-is-not-sent;"
grep -qF 'mutableStateOf(FcmSender.MODE_NOTIFICATION)' $SA90 || f90="$f90 the-senders-screen-defaults-to-something-other-than-a-notification;"
[ -z "$f90" ] \
  && ok "#90 an announcement is kept before it is announced, the answer is per message, and the sender chooses the way" \
  || bad "#90 the record, the per-message answer or the wait is gone:$f90"

echo
echo "not checkable by grep -- read docs/INVARIANTS.md #7, #9, #10, #11, #13, #85"
[ "$fail" = 0 ] && echo "ALL MECHANICAL INVARIANTS HOLD" || echo "SOMETHING IS BROKEN"
exit $fail

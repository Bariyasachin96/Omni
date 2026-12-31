# Lifts the REAL persist functions out of LangStore.kt (old commit and working
# tree) into Check.kt, with the statics they read stubbed. A side written for
# DataStore runs against the real library; a side from before it (an old ref)
# runs against Driver.kt's stand-in of the old key-value store.
import re, sys
old_ls, new_ls, driver, out = sys.argv[1:5]
def lift(path, name):
    text = open(path, encoding="utf-8").read()
    m = re.search(r"^[ \t]*(?:@JvmStatic[ \t]*\n?[ \t]*)?(?:private )?fun " + name + r"\(", text, re.M)
    if not m: sys.exit("no %s in %s" % (name, path))
    i = text.index("fun " + name + "(", m.start())
    j = text.index("{", i); depth = 0
    while True:
        c = text[j]
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: break
        elif c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\": j += 1
                j += 1
        j += 1
    return text[i:j+1]
# A side lifts the names its file has: persistVoiceRows went on 2026-11-20 (Voice
# setup's rows are written by the voice-setup save alone, through persistEverything).
# THE TWO SAVES ARE ONE FUNCTION AT THE TIP (2026-12-31, 39d6d15 'lang store: one name for the whole save'):
# persistAll(ctx, withVoiceRows) is the merged entry and persistVoiceSetup no longer exists. A side lifts the
# names its file has, so the old ref still lifts persistAll alone and the tip lifts persistAll +
# persistEverything; the harness's voice-setup arm calls persistAll(ctx, withVoiceRows = true).
# A GREEN HERE DOES NOT COVER: seedIfNeverConfigured, markNotificationChosen, loggingEnabled, persistLogging,
# lastExitLogged, persistLastExitLogged. These have never been lifted, so this harness has never compiled them.
# If you add a function to the app file below and want this harness to see it, add its name here AND ITS WHOLE
# CLOSURE - adding a name alone will not compile: seedIfNeverConfigured needed Context, Preferences,
# booleanPreferencesKey, SEEDED_KEY and ensureList before it would build (tried 2026-12-26; the six unresolved
# references are the reason it is not in the list). Until then a green here is silent about them, and a green
# here must never be cited as evidence about seeding or about the logging switch.
FUNS = ["persistLanguages", "persistDisabled", "persistEngines", "persistVoiceList", "persistVoiceRows", "voiceRowKey",
        "persistAll", "persistEverything", "persistModeLangs", "persistMode", "persistFlags"]
HELPERS = ["putLanguages", "putEngines", "putVoiceList", "putModeLangs", "putMode", "putFlags", "putVoiceRows", "publishEngines", "publishVoices",
           "enginesToWrite", "voicesToWrite"]
def body(path):
    text = open(path, encoding="utf-8").read()
    parts = []
    # A DECLARATION THE LIFT NEEDS MUST BE FOUND, NOT SKIPPED (2026-12-24). These three were `if m: parts.append`,
    # which omits the declaration when the text moves and lets the harness compile against less of the app than it
    # says it lifts. That usually fails at compile because something refers to the missing name - but "usually" is
    # the word that let four harnesses go red under a gate nobody was reading. So a miss stops the generator and
    # names what it could not find.
    def need(pat, why, required=True):
        m = re.search(pat, text, re.M)
        if m: return m.group(0).strip()
        if required:
            sys.exit("gen.py: " + why + " is not where this lift reads it (" + pat + ") - update the lift, and say "
                     "what changed in the app, rather than lifting around it")
        return None
    # DataStore (2026-10-07): the new file names its settings key once.
    # Required on the ref, GONE FROM THE TREE (removed after 7d8649e): the old side's code reads it and the tree no
    # longer declares it. Stated per side rather than skipped, so if it ever comes back - or disappears from the ref
    # too - this stops instead of quietly lifting one declaration less.
    _ef = need(r"^[ \t]*private val ENGINE_FALLBACK = .*$", "ENGINE_FALLBACK", required=(path == old_ls))
    if _ef: parts.append(_ef.replace("private ", ""))
    # THE KEY THE ANNOUNCEMENTS FLAG IS WRITTEN UNDER (2026-12-23): persistFlags began
    # writing it, and the lift copied the writer without the constant it names.
    # Required on the tree, absent from the ref by history: the ref 7d8649e predates the key (added 2026-12-23),
    # so the old side legitimately has no such declaration. That is stated here rather than skipped quietly, and the
    # new side still stops if it moves.
    _ak = need(r"^[ \t]*const val ANNOUNCEMENTS_KEY = .*$", "ANNOUNCEMENTS_KEY", required=(path != old_ls))
    if _ak: parts.append(_ak)
    parts.append(need(r"^[ \t]*private class Persisted\(.*$", "the Persisted class").replace("private ", ""))
    names = [n for n in FUNS if n == "voiceRowKey" or ("fun " + n + "(") in text] \
        + (["snapshot"] if "fun snapshot(" in text else []) + [h for h in HELPERS if ("fun " + h + "(") in text]
    for n in names:
        if n == "voiceRowKey":
            m = re.search(r"fun voiceRowKey\(.*\n.*\n", text)
            parts.append(m.group(0)); continue
        parts.append(lift(path, n))
    old_store = "Shared" + "Preferences"
    out = "\n".join(parts).replace(old_store + ".Editor", "Prefs.Ed").replace(old_store, "Prefs")
    # A DataStore body reads and writes the REAL library (Driver.kt's dsPrefs /
    # dsWrite over a real PreferenceDataStoreFactory store).
    if "MutablePreferences" in out:
        # writeLater (2026-11-11: a tap's write is queued, not waited for) is the
        # same edit through the same queue; here it is written at once, so the
        # store can be compared right after the call.
        out = out.replace("prefs(ctx)", "dsPrefs(ctx)").replace("writeLater(ctx)", "dsWrite(ctx)").replace("write(ctx)", "dsWrite(ctx)")
    return out
def is_datastore(path):
    return "MutablePreferences" in open(path, encoding="utf-8").read()
drv = open(driver, encoding="utf-8").read().split("\n")
imports = [l for l in drv if l.startswith("import ")]
drv_text = "\n".join(l for l in drv if not l.startswith("import "))
with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "NAME_SHADOWING", "unused")\n')
    f.write("\n".join(imports) + "\n")
    f.write("const val OLD_DS = " + ("true" if is_datastore(old_ls) else "false") + "\n")
    # The list is written only once the process holds one (2026-12-16,
    # languagesKnown); every comparison below holds one, so both sides start
    # "known" -- a side from before the guard simply never reads the field.
    # THE ONCE-ONLY NOTICE'S OWN FIELD (2026-12-26, run 51977379455). persistLanguages now carries a notice inside
    # its `if (!languagesKnown)` branch, said once through a class field. The lift carries the functions, not the
    # class body, so the field has to be carried here beside languagesKnown - as the app declares it, minus
    # `private`, with the app's own initial value.
    known = " @Volatile var languagesKnown = true\n @Volatile var persistSkippedNoted = false\n"
    f.write("object OldP {\n val languages get() = Lists.languages\n" + known + body(old_ls) + "\n}\n")
    new_body = body(new_ls)
    # EV_NEG=noguard: the list written whatever the process holds (before 2026-12-16).
    if __import__("os").environ.get("EV_NEG") == "noguard":
        # THE GUARD HAS TWO SHAPES (2026-12-26). It was one line, `if (!languagesKnown) return`; since the once-only
        # notice it is a block that carries that notice and then returns. This negative used to assert the one-line
        # text, so on today's tree it would have died on its own assert - a control that stops controlling while
        # still being run. It now strips whichever shape is there and says so if neither is.
        if "if (!languagesKnown) return" in new_body:
            new_body = new_body.replace("if (!languagesKnown) return", "")
        elif "        if (!languagesKnown) {" in new_body:
            lines = new_body.split("\n")
            start = next(i for i, l in enumerate(lines) if l == "        if (!languagesKnown) {")
            depth = 0
            end = None
            for i in range(start, len(lines)):
                depth += lines[i].count("{") - lines[i].count("}")
                if depth == 0:
                    end = i
                    break
            assert end is not None, "EV_NEG=noguard: the guard block has no closing brace"
            del lines[start:end + 1]
            new_body = "\n".join(lines)
        else:
            raise SystemExit("EV_NEG=noguard: the persistLanguages guard is neither shape this negative knows")
        assert "if (languagesKnown) putLanguages" in new_body
        new_body = new_body.replace("if (languagesKnown) putLanguages", "putLanguages")
    f.write("object NewP {\n val languages get() = Lists.languages\n" + known + new_body + "\n}\n")
    f.write(drv_text)

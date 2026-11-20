# Lifts the per-app voice's foreground-app lookup (foregroundAppPackage and its
# helpers, with their fields and constants) out of two versions of
# EasyVoiceTtsService.kt into Check.kt, with UsageStatsManager replaced by a
# fake whose events reach its store late, as AOSP's do. See run.sh.
import re, sys, os
old_svc, new_svc, driver, out = sys.argv[1:5]
def block(text, start):
    j = text.index("{", start); depth = 0
    while True:
        c = text[j]
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: return text[start:j+1]
        elif c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\": j += 1
                j += 1
        j += 1
def fun(text, name):
    m = re.search(r"^[ \t]*(?:@androidx\.annotation\.RequiresApi\([^)]*\)\s*\n)?[ \t]*(?:private )?fun " + name + r"\(", text, re.M)
    if not m: sys.exit("no fun " + name)
    i = text.index("fun " + name + "(", m.start())
    head = text[i:text.index("\n", i)]
    if "{" not in head and "=" in head:
        # an expression body over the following lines indented past the fun's
        line_start = text.rindex("\n", 0, i) + 1
        indent = len(text[line_start:i]) - len(text[line_start:i].lstrip())
        j = text.index("\n", i)
        while True:
            k = text.index("\n", j + 1)
            line = text[j+1:k]
            if line.strip() == "" or len(line) - len(line.lstrip()) <= indent: break
            j = k
        return text[i:j]
    return block(text, i)
def lift(path):
    text = open(path, encoding="utf-8").read()
    parts = []
    # the lookup's own fields: fg* (2026-11-11) and resumedQueryAnswered (2026-11-19)
    for m in re.finditer(r"^[ \t]*@Volatile private var (?:fg\w+|resumedQueryAnswered\b).*$|^[ \t]*private const val FG_\w+.*$", text, re.M):
        parts.append(m.group(0).strip())
    for n in ["foregroundAppPackage", "lastResumedPackage", "queryResumed35", "lastResumedIn"]:
        parts.append(fun(text, n))
    # every field back to its declared value, so each history starts fresh in
    # both arms whatever fields a version has (2026-11-19: the old arm's
    # fgQueriedTo and resumedQueryAnswered were never reset)
    resets = []
    for m in re.finditer(r"@Volatile private var (\w+)(?::[^=]*)?= *(.+)$", "\n".join(parts), re.M):
        resets.append(m.group(1) + " = " + m.group(2).strip())
    parts.append("fun resetFields() { " + "; ".join(resets) + " }")
    body = "\n".join(parts)
    for a, b in [("@androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.VANILLA_ICE_CREAM)", ""),
                 ("ctx.getSystemService<android.app.usage.UsageStatsManager>()", "Fake.usm"),
                 ("android.app.usage.UsageStatsManager.INTERVAL_BEST", "0"),
                 ("android.app.usage.UsageStatsManager", "FUsm"),
                 ("android.app.usage.UsageEventsQuery", "FQuery"),
                 ("android.app.usage.UsageEvents.Event", "FEvent"),
                 ("android.app.usage.UsageEvents", "FEvents"),
                 ("android.os.SystemClock.uptimeMillis()", "Fake.uptime"),
                 ("System.currentTimeMillis()", "Fake.wall"),
                 ("android.os.Build.VERSION.SDK_INT", "Fake.sdk"),
                 ("android.os.Build.VERSION_CODES.VANILLA_ICE_CREAM", "35"),
                 ("private fun", "fun"), ("@Volatile private var", "@Volatile var")]:
        body = body.replace(a, b)
    return body
newb = lift(new_svc)
NEG = {"noslack": ("private const val FG_REPORT_SLACK_MS = 5000L", "const val FG_REPORT_SLACK_MS = 0L"),
       "nokeep": ("if (found == null && incremental) found = cached", ""),
       # trust an empty filtered answer before the filtered query ever found a resume
       "unproven": ("if (answered && resumedQueryAnswered) return null", "if (answered) return null"),
       # trust it even when it threw
       "throwtrust": ("if (answered && resumedQueryAnswered) return null", "if (resumedQueryAnswered) return null")}
neg = os.environ.get("EV_NEG", "")
if neg:
    a, b = NEG[neg]
    a = a.replace("private const val", "const val")
    if a not in newb: sys.exit("negative " + neg + ": pattern not found")
    newb = newb.replace(a, b)
with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "NAME_SHADOWING", "unused", "UNUSED_VALUE")\n')
    d = open(driver, encoding="utf-8").read()
    f.write(d.replace("//OLD//", lift(old_svc)).replace("//NEW//", newb))

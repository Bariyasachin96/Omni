# Lifts the REAL usage-access answer (the watch, the cache, hasUsageAccess) out
# of EasyVoiceTtsService.kt's companion, with AppOps and the Context faked. See run.sh.
import os, re, sys
svc, driver, out = sys.argv[1:4]
text = open(svc, encoding="utf-8").read()
start = text.index("        @Volatile private var usageAccessKnown: Boolean? = null")
i = text.index("        fun hasUsageAccess(ctx: Context): Boolean {", start)
j = text.index("{", i); depth = 0
while True:
    c = text[j]
    if c == "{": depth += 1
    elif c == "}":
        depth -= 1
        if depth == 0: break
    j += 1
body = text[start:j+1]
for old, new in (("android.app.AppOpsManager.OnOpChangedListener", "OnOpChangedListener"),
                 ("android.app.AppOpsManager", "AppOpsManager"), ("android.os.Process", "Process"),
                 ("android.Manifest.permission", "ManifestPermission"),
                 ("android.content.pm.PackageManager", "PackageManager")):
    body = body.replace(old, new)
neg = os.environ.get("EV_NEG", "")
negs = {
    "nogen":   ("if (usageAccessWatched && usageAccessChanges.get() == before) usageAccessKnown = answer", "if (usageAccessWatched) usageAccessKnown = answer"),
    "noclear": ("            usageAccessKnown = null\n        }", "        }"),
    "refused": ("if (usageAccessWatched && usageAccessChanges.get() == before)", "if (usageAccessChanges.get() == before)"),
    "nowatch": ("                ops.startWatchingMode(AppOpsManager.OPSTR_GET_USAGE_STATS, pkg, usageAccessWatcher)\n", ""),
}
if neg:
    if neg not in negs: sys.exit("unknown EV_NEG " + neg)
    a, b = negs[neg]
    if a not in body: sys.exit("EV_NEG=" + neg + " found nothing to change")
    body = body.replace(a, b, 1)
with open(out, "w", encoding="utf-8") as f:
    f.write(open(driver, encoding="utf-8").read().replace("//LIFTED//", body))

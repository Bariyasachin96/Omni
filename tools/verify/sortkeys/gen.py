# Lifts sortedByName out of the working tree's LangStore.kt (2026-11-19: it sorts
# by the Collator's own CollationKeys; the hand fold -- NFD and every combining
# mark removed -- is gone). The driver checks it against the library's own
# Collator.compare, and the old fold is kept there only as the negative.
import sys
ls, driver, out = sys.argv[1:4]
t = open(ls, encoding="utf-8").read()
i = t.index("fun <T> sortedByName(")
j = t.index("\n    }\n", i)
open(out, "w", encoding="utf-8").write(t[i:j+6] + open(driver, encoding="utf-8").read())

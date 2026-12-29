# LIFTFIELDS-WHOLE-FILE: this harness compiles IsoCodes.kt itself, whole, with the two JVM shims named below and
# nothing else changed, so every field it reads is the app's own declaration and there is no named field set here
# to fall behind. That is a fact about this harness, and it is why tools/ci/liftfields.py has nothing to ask it.
# LIFT THE REAL IsoCodes.kt FOR THE JVM, MECHANICALLY, AND SAY WHAT WAS CHANGED.
#
#   gen.py <IsoCodes.kt> <UnicodeTables.kt> <out.kt>
#
# Two shims, both the same ones tools/verify/toiso3 and runlang use and for the
# same reason (the harness runs on the JDK, the app runs on Android):
#
#   Locale.of(...)      the factory that replaced the constructors (Java 19+;
#                       Android from API 36). The gate's floor is JDK 17, where it
#                       does not exist. Locale.of's own javadoc says it is
#                       equivalent to the three-argument constructor, so the call
#                       is routed to the constructor -- the branch under test is
#                       unchanged.
#   the SDK_INT test    asks the phone's Android version, which a JVM does not
#                       have; it is replaced by true, so the JVM takes the branch a
#                       phone on Android 16+ takes.
#
# NOTHING ELSE IS TOUCHED: the object, its init block, its maps, normalizeTag,
# toIso2 and toIso3 are the app's own, and an assertion here fails the harness if
# either shim stops applying or if any other Android reference appears (a new one
# would not compile on the JVM, and the reason would arrive as a kotlinc error
# about a package nobody can see).
import sys

iso_path, tables_path, out = sys.argv[1:4]
iso = open(iso_path, encoding="utf-8").read()
tables = open(tables_path, encoding="utf-8").read()

pkg = "package com.sachinbaria.easyvoice\n"
assert iso.startswith(pkg), "IsoCodes.kt no longer starts with its package line"
assert tables.startswith(pkg), "UnicodeTables.kt no longer starts with its package line"
iso = iso[len(pkg):]
tables = tables[len(pkg):]

a = "Locale.of(language, country, variant)"
assert a in iso, "gen.py: IsoCodes.kt's localeOf no longer calls Locale.of that way"
iso = iso.replace(a, "Locale(language, country, variant)")

b = "android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.BAKLAVA"
assert b in iso, "gen.py: IsoCodes.kt's localeOf no longer tests the Android version that way"
iso = iso.replace(b, "true")

for name, text in (("IsoCodes.kt", iso), ("UnicodeTables.kt", tables)):
    assert "android." not in text, "gen.py: %s now reaches Android somewhere else; teach gen.py that shim" % name
assert "Locale.of(" not in iso, "gen.py: IsoCodes.kt reaches Locale.of somewhere else"

open(out, "w", encoding="utf-8").write(iso + "\n" + tables + "\n")
print("     lifted IsoCodes.kt and UnicodeTables.kt (2 shims: Locale.of, the SDK_INT test)")

# IS THE REFERENCE STILL THE REFERENCE? (run.sh step 2)
#
#   pin.py <decompiled c3 dir> <ref/AutoTtsCodes.java> <codes.txt> <cld2 clone or ->
#
# sha256 says the decompiled classes have not changed. This says the TRANSCRIPTION
# has not drifted from them, and that the sweep is still CLD2's own table:
#
#   1. every string literal in the reference is one c3/e.java has, and vice versa
#      (comments stripped, ISO-code-shaped tokens only) -- so a literal changed on
#      either side fails here, in a message that names it;
#   2. the four tables are 20, 20, 9 and 10 entries long, as c3/e.java's are;
#   3. the statements that build the maps appear in c3/e.java in the order the
#      reference performs them -- the d loop before the c loop, the four deprecated
#      spellings, the Chinese fold, the no-iso2 codes, the two unmodifiableMap
#      calls -- because a reordering changes which entry wins;
#   4. c3/e.java's a, b and c bodies still read as transcribed;
#   5. c3/n.java still passes a THREE-letter code through verbatim, which is the
#      one rule this harness does not compare and therefore has to keep stating;
#   6. codes.txt is still the list CLD2's generated_language.cc yields, when the
#      clone is on this box (it is gitignored, so often it is not; then the list is
#      pinned by its own sha256 and the CLD2 commit written in its header, and that
#      is said out loud rather than passed over).
import re, sys, hashlib

refdir, reffile, codesfile, cld2 = sys.argv[1:5]

def read(p):
    try:
        return open(p, encoding="utf-8", errors="replace").read()
    except OSError:
        return None

def strip_comments(t):
    t = re.sub(r"/\*.*?\*/", "", t, flags=re.S)
    return re.sub(r"//[^\n]*", "", t)

def norm(t):
    return re.sub(r"\s+", "", t)

bad = []

e = read(refdir + "/e.java")
n = read(refdir + "/n.java")
ref = read(reffile)
if e is None or n is None or ref is None:
    print("     FAILED: the reference is not where reference.sha256 says it is")
    print("     (%s/e.java, %s/n.java, or %s)" % (refdir, refdir, reffile))
    sys.exit(1)

# 1. the literals, both directions
def code_tokens(text):
    return set(x for x in re.findall(r'"([^"]*)"', strip_comments(text))
               if re.fullmatch(r"[a-z]{2,5}(-[A-Za-z]+)?", x))
te, tr = code_tokens(e), code_tokens(ref)
if te != tr:
    for x in sorted(te - tr):
        bad.append("c3/e.java has the literal %r and the reference does not" % x)
    for x in sorted(tr - te):
        bad.append("the reference has the literal %r and c3/e.java does not" % x)

# 2. the table sizes
for name, size in (("C", 20), ("D", 20), ("E", 9), ("F", 10)):
    m = re.search(r"String(?:\[\])+\s+%s\s*=\s*\{(.*?)\};" % name, ref, re.S)
    if not m:
        bad.append("the reference has no table %s" % name)
        continue
    got = len(re.findall(r'"[a-z]{2,5}"', m.group(1))) if name in ("E", "F") else len(re.findall(r'\{"', m.group(1)))
    if got != size:
        bad.append("the reference's table %s has %d entries; c3/e.java's has %d" % (name, got, size))

# 3. the statements, in order
en = norm(e)
ordered = [
    'String[]stringArray13=Locale.getISOLanguages();',
    'object3=newLocale(string);object3=((Locale)object3).getISO3Language();',
    'for(String[]stringArray14:d){object.put(stringArray14[0],stringArray14[1]);object2.put(stringArray14[1],stringArray14[0]);}',
    'for(String[]stringArray15:c){object3=(String)object2.get(stringArray15[1]);if(object3==null)continue;object2.put(stringArray15[0],object3);}',
    'object.put("iw","heb");object.put("he","heb");object.put("in","ind");object.put("id","ind");',
    'object.put("ji","yid");object.put("yi","yid");',
    'object2.put("heb","he");object2.put("ind","id");object2.put("yid","yi");',
    'object2.put(stringArray16[n5],"zh");',
    'object2.put("zho","zh");object2.put("yue","yue");',
    # the decompiled loop tests its exit first and assigns there, so the text order
    # is: the two unmodifiableMap calls, then the put that fills the last table.
    'a=Collections.unmodifiableMap(object);b=Collections.unmodifiableMap(object2);',
    'object2.put(string,string);object.put(string,string);',
]
at = -1
for frag in ordered:
    i = en.find(frag, at + 1)
    if i < 0:
        bad.append("c3/e.java no longer builds its maps in the order the reference does; missing after "
                   "the previous statement: %s" % frag[:60])
        break
    at = i

# 4. the three methods
for frag in ['if(n3==45||n3==95)break;',
             'returnstring.substring(0,n3).toLowerCase(Locale.ROOT);',
             'if(string2.length()==2&&a.containsKey(string2)){returnstring2;}',
             'if(string.length()==3&&(string2=(String)b.get(string))!=null){'
             'if((object=(String)object.get(string2))!=null){returnobject;}returnstring;}']:
    if frag not in en:
        bad.append("c3/e.java no longer reads as transcribed: %s" % frag[:60])

# 5. the rule this harness does NOT compare, kept true
nn = norm(n)
if 'if(((String)object).length()!=3){object=c3.e.c((String)object);string=object;' \
   'if(object==null){returnBoolean.FALSE;}}' not in nn:
    bad.append("c3/n.java's n.n no longer passes a three-letter code through verbatim, so the caveat "
               "this harness states about routability is stale")

# 6. the sweep
codes = [l.strip() for l in read(codesfile).splitlines() if l.strip() and not l.startswith("#")]
if cld2 != "-" and read(cld2) is not None:
    src = read(cld2)
    i = src.index("kLanguageToCode[kLanguageToCodeSize] = {")
    j = src.index("};", i)
    got = sorted(set(c for c in re.findall(r'"([^"]*)"', src[i:j]) if c))
    if got != sorted(codes):
        bad.append("codes.txt is not the list %s yields: %d codes there, %d here"
                   % (cld2, len(got), len(codes)))
    else:
        print("     codes.txt is CLD2's own table (%d codes, from the clone on this box)" % len(codes))
else:
    print("     the CLD2 clone is not on this box (gitignored), so codes.txt is pinned by its sha256")
    print("     and by the commit in its header (%d codes)" % len(codes))

if bad:
    for b in bad:
        print("     FAILED: " + b)
    sys.exit(1)
print("     the reference is c3/e.java and c3/n.java, statement for statement")

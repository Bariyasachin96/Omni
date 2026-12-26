#!/usr/bin/env python3
"""The Hebrew voice's sentences, and what the frontend must make of each.

    python3 texts.py            the sentences, one per line, for Driver.kt

THREE GROUPS, and the difference between them is what the harness may compare.

  PLAIN    unpointed Hebrew, which is how Hebrew is written: Nakdimon must
           restore the niqqud before the rules can read a vowel. These are the
           port's own test sentences and a few longer ones with punctuation.
  POINTED  already pointed, which Piper's frontend (and ours) leaves alone: the
           check is that neither frontend re-points what it was given.
  SPELLED  a digit and a percentage. PIPER'S FRONTEND DROPS A DIGIT (it becomes
           the model token "5" and comes back as nothing) and this app spells it
           instead (HebrewNumbers.kt). So these are NOT compared with Piper -
           there is nothing of ours to compare them to - and each carries the
           piece of IPA it must contain: Piper's own IPA for the Hebrew word the
           number is spelled as.
"""

PLAIN = [
    "שלום, מה שלומך היום?",
    "אני גר בישראל",
    "יש לי שלושה תפוחים",
    "זה חמישה אחוז מהמחיר",
    "אבא שלי עובד בבית חולים",
    "מה השם שלך?",
    "תודה רבה על העזרה",
    "הספר הזה מאוד מעניין",
    "אנחנו הולכים לים מחר",
    "היא לומדת באוניברסיטה",
    "הכל בסדר תודה",
    "צריך לקנות לחם וחלב",
    "החתול ישן על הספה",
    "אני אוהב מוזיקה",
    "המחשב לא עובד",
    "נפגש בשמונה בערב",
    "זה טעים מאוד",
]

POINTED = [
    "שָׁלוֹם, מָה שְׁלוֹמֵךְ הַיּוֹם?",
    "אֲנִי גָּר בְּיִשְׂרָאֵל",
]

SPELLED = [
    "יש לי 3 תפוחים",
    "המחיר הוא 25 אחוז הנחה",
]

# What each SPELLED text must contain, and why. The substring is Piper's own IPA
# for the Hebrew word the spelling produces (שלושה "three", עשרים וחמישה
# "twenty-five", recorded by record.py from the word itself), so a frontend that
# dropped the digit again fails here by name rather than by a count.
EXPECT_CONTAINS = {
    19: "ʃeloʃ",   # 3 -> שלושה
    20: "χamiʃ",   # 25 -> עשרים וחמישה
}

# How many texts are compared with Piper: everything that is not spelled.
COMPARED = len(PLAIN) + len(POINTED)


def texts():
    return PLAIN + POINTED + SPELLED


if __name__ == "__main__":
    print("\n".join(texts()))

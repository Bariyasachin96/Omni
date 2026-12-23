package com.sachinbaria.easyvoice

import org.junit.Assert.assertEquals
import org.junit.Test

// THE CHINESE NUMERALS THE PINYIN VOICES SPEAK, AS A TABLE OF CASES.
//
// The first version of this frontend called android.icu.text.RuleBasedNumberFormat,
// which is @hide in AOSP: it compiled on the host against ICU4J and could never compile
// in the app, so the numbers were spelled by hand in Pinyin.kt instead. This is the test
// that makes the hand-written part a claim rather than an opinion -- every case below is
// a rule that a plain digit-by-digit table gets wrong, which is exactly why the first
// version dropped digits silently instead of saying them.
class PinyinNumbersTest {

    private fun spell(text: String) = Pinyin.spellNumbers(text)

    @Test fun singleDigitsAndZero() {
        assertEquals("零", spell("0"))
        assertEquals("三", spell("3"))
        assertEquals("我有三个苹果。", spell("我有3个苹果。"))
        assertEquals("七", spell("007"))
    }

    @Test fun theTeensBoundary() {
        // 10 is 十, not 一十; 15 is 十五, not 一十五; 20 is back to 二十.
        assertEquals("十", spell("10"))
        assertEquals("十一", spell("11"))
        assertEquals("十五", spell("15"))
        assertEquals("十九", spell("19"))
        assertEquals("二十", spell("20"))
        assertEquals("二十一", spell("21"))
    }

    @Test fun aLeadingYiShiLosesItsYi() {
        // 十万 and not 一十万, and the same after a group: 十万零一十.
        assertEquals("一百", spell("100"))
        assertEquals("一千", spell("1000"))
        assertEquals("一万", spell("10000"))
        assertEquals("十万", spell("100000"))
        assertEquals("十万零一十", spell("100010"))
        assertEquals("十一万", spell("110000"))
        assertEquals("一百万", spell("1000000"))
    }

    @Test fun zeroRunsCollapseToOneLing() {
        assertEquals("一百零一", spell("101"))
        assertEquals("一百零五", spell("105"))
        assertEquals("一百一十", spell("110"))
        assertEquals("一百一十五", spell("115"))
        assertEquals("一千零五", spell("1005"))
        assertEquals("一千零一十", spell("1010"))
        assertEquals("一千一百", spell("1100"))
        assertEquals("三百零五", spell("305"))
    }

    @Test fun aGroupStartingBelowAThousandTakesALing() {
        assertEquals("一万零五", spell("10005"))
        assertEquals("一亿零一万", spell("100010000"))
        assertEquals("一亿零一", spell("100000001"))
        assertEquals("一亿一千万", spell("110000000"))
        assertEquals("一亿", spell("100000000"))
        assertEquals("一万二千三百四十五", spell("12345"))
    }

    @Test fun twoIsErAndNeverLiang() {
        // The written form, and what ICU's own Chinese rules produce: 二百, not 两百.
        assertEquals("二百", spell("200"))
        assertEquals("二千", spell("2000"))
        assertEquals("二十", spell("20"))
    }

    @Test fun decimalsAreReadDigitByDigitAfterDian() {
        assertEquals("三点五", spell("3.5"))
        assertEquals("零点零五", spell("0.05"))
        assertEquals("十二点三四", spell("12.34"))
    }

    @Test fun aPercentageIsBaiFenZhiFirst() {
        assertEquals("百分之五", spell("5%"))
        assertEquals("百分之十二点五", spell("12.5%"))
        assertEquals("价格是百分之五", spell("价格是5%"))
    }

    @Test fun textWithoutDigitsIsUntouched() {
        assertEquals("银行在哪里？", spell("银行在哪里？"))
        assertEquals("", spell(""))
    }
}

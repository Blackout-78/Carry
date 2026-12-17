package com.blackout78.carry.core

import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    @Test fun validNumbers() {
        assertTrue(Rules.numberOk("555-0101"))
        assertTrue(Rules.numberOk("+1 (602) 555-0101"))
        assertTrue(Rules.numberOk("911"))
    }

    @Test fun invalidNumbers() {
        assertFalse(Rules.numberOk(""))
        assertFalse(Rules.numberOk("   "))
        assertFalse(Rules.numberOk("12"))
        assertFalse(Rules.numberOk("call me"))
        assertFalse(Rules.numberOk("555+0101"))
        assertFalse(Rules.numberOk("1234567890123456"))
    }

    @Test fun nameNeedsALetter() {
        assertTrue(Rules.nameOk("Alex Rivera"))
        assertFalse(Rules.nameOk(""))
        assertFalse(Rules.nameOk("555-0104"))
    }

    @Test fun sameNumberIgnoresFormatting() {
        assertTrue(Rules.sameNumber("+1 (602) 555-0101", "6025550101"))
        assertFalse(Rules.sameNumber("555-0101", "555-0102"))
        assertFalse(Rules.sameNumber("", ""))
    }

    @Test fun safeFileNameStripsPathsAndOddChars() {
        assertEquals("passwd", Rules.safeFileName("../../etc/passwd"))
        assertEquals("Harbor Bell.mp3", Rules.safeFileName("Harbor Bell.mp3"))
        assertEquals("a_b.mp3", Rules.safeFileName("a:b.mp3"))
        assertEquals("ringtone", Rules.safeFileName(".."))
    }

    @Test fun vcfRoundTrip() {
        val list = listOf(Contact("Alex Rivera", "555-0101"), Contact("Lee, Jordan; Jr", "555-0102"))
        assertEquals(list, Vcf.read(Vcf.write(list)))
    }

    @Test fun vcfMissingPartsComeBackEmpty() {
        val text = "BEGIN:VCARD\nVERSION:3.0\nFN:No Number\nEND:VCARD\nBEGIN:VCARD\nTEL:555-0103\nEND:VCARD\n"
        val got = Vcf.read(text)
        assertEquals(2, got.size)
        assertEquals(Contact("No Number", ""), got[0])
        assertEquals(Contact("", "555-0103"), got[1])
    }

    @Test fun vcfNameFromStructuredNameAndFoldedLines() {
        val text = "BEGIN:VCARD\r\nN:Rivera;Alex;;;\r\nTEL;TYPE=CELL:555-\r\n 0101\r\nEND:VCARD\r\n"
        assertEquals(listOf(Contact("Alex Rivera", "555-0101")), Vcf.read(text))
    }

    @Test fun ringMapRoundTripAndPick() {
        val e = listOf(MapEntry(0, "555-0101", "r0_a.mp3"), MapEntry(2, "555-0103", "r2_c.mp3"))
        val back = RingMap.read(RingMap.write(e))
        assertEquals(e, back)
        assertEquals("r2_c.mp3", RingMap.pick(back, 2, "555-0103")?.file)
        // vcf was reordered: still found by number
        assertEquals("r2_c.mp3", RingMap.pick(back, 1, "5550103")?.file)
        assertNull(RingMap.pick(back, 1, "555-0199"))
    }

    @Test fun checkIsCompleteOnlyWhenAllThree() {
        assertTrue(Check(true, true, true).complete)
        assertFalse(Check(true, true, false).complete)
        assertFalse(Check(false, true, true).complete)
    }

    @Test fun severalNumbersSurviveTheVcf() {
        val back = Vcf.read(Vcf.write(listOf(Contact("Alex Rivera", "555-0101", listOf("555-0199", "+1 602 555 0123")))))
        assertEquals(1, back.size)
        assertEquals("555-0101", back[0].number)
        assertEquals(listOf("555-0199", "+1 602 555 0123"), back[0].more)
    }

    @Test fun repeatedNumberIsNotAnExtra() {
        val text = "BEGIN:VCARD\r\nFN:Jo\r\nTEL:555-0101\r\nTEL:(555) 0101\r\nEND:VCARD\r\n"
        val back = Vcf.read(text)
        assertEquals(emptyList<String>(), back[0].more)
    }

    @Test fun oneNumberStillWorks() {
        val back = Vcf.read(Vcf.write(listOf(Contact("Jo", "555-0102"))))
        assertEquals("555-0102", back[0].number)
        assertTrue(back[0].more.isEmpty())
    }

    @Test fun sameNameIgnoresCaseAndSpaces() {
        assertTrue(Rules.sameName(" alex rivera ", "Alex Rivera"))
        assertFalse(Rules.sameName("Alex", "Alex Rivera"))
    }
}


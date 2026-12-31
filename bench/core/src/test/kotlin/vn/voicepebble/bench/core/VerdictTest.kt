package vn.voicepebble.bench.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** Every "at Stop" text here is made up for the test ("mô phỏng"). None is a recorded device output. */
class VerdictTest {
    private val gold = "Happy New Year"
    private fun outcome(atStop: String, later: String, reference: String = gold) = judge(reference, atStop, later).outcome

    @Test fun lostHead() {
        assertEquals(Outcome.LostHead, outcome("Happy New Year", "New Year"))
        assertEquals(Outcome.LostHead, outcome("happy new year", "year."))
        assertEquals(Outcome.LostHead, outcome("không gửi bản cũ", "gửi bản cũ", "không gửi bản cũ"))
    }

    @Test fun rightToWrong() {
        assertEquals(Outcome.RightToWrong, outcome("Happy New Year", "Helpi New Year"))
        assertEquals(Outcome.RightToWrong, outcome("Happy New Year", "Happy New"))
    }

    @Test fun wrongToRight() {
        assertEquals(Outcome.WrongToRight, outcome("Helpi New Year", "Happy New Year."))
        // Dropping an invented first word is a repair, not a lost head.
        assertEquals(Outcome.WrongToRight, outcome("ừ Happy New Year", "Happy New Year"))
    }

    @Test fun empty() {
        assertEquals(Outcome.Empty, outcome("Happy New Year", " "))
        assertEquals(Outcome.Empty, outcome("sai hết", ""))
    }

    @Test fun same() {
        assertEquals(Verdict(Outcome.Same, 0, 0, false), judge(gold, "Happy New Year", "Happy New Year"))
        assertEquals(Verdict(Outcome.Same, 0, 0, true), judge(gold, "happy new year", "Happy New Year."))
        assertEquals(Verdict(Outcome.Same, 1, 1, false), judge(gold, "Helpi New Year", "Helpi New Year"))
        assertEquals(Outcome.Same, outcome("", ""))
    }

    @Test fun otherIsDescribedByCounts() {
        assertEquals(Verdict(Outcome.Other, 1, 1, false), judge(gold, "Helpi New Year", "Hay New Year"))
        assertEquals(Verdict(Outcome.Other, 2, 1, false), judge(gold, "Helpi New Ear", "Helpi New Year"))
        assertEquals(Verdict(Outcome.Other, 1, 2, false), judge(gold, "Helpi New Year", "Helpi New Ear"))
    }

    /** All made up. Kept away for nothing means: right about the words the rule looks at, whatever else is wrong. */
    @Test fun whatTheReferenceSaysAboutATextThatWasKeptAway() {
        fun check(needless: Boolean, exact: Boolean, gold: String, before: String, after: String) = assertEquals("$before > $after | $gold", Kept(needless, exact), kept(gold, before, after))
        check(true, true, "Lan lúc 8 không đi", "Lan lúc 8", "Lan lúc 8 không")
        check(false, false, "Lan lúc 8 có đi", "Lan lúc 8", "Lan lúc 8 không")
        check(true, false, "sáng nay Lan lúc 9 không đi", "Lan lúc 8", "Lan lúc 8 không")
        check(false, false, "không gửi tệp", "không gửi", "không gửi tệp chưa")
        check(false, false, "Không gửi tệp", "Không gửi tệp", "gửi tệp")
        check(true, true, "gửi tệp", "không gửi tệp", "gửi tệp")
        check(false, false, "sáng mai gửi tệp", "Sáng mai gửi tệp", "gửi tệp")
        check(true, true, "gửi tệp", "ừ thì gửi tệp", "gửi tệp")
        check(true, true, "please do not wait", "please do now wait", "please do not wait")
        check(false, false, "please do now wait", "please do now wait", "please do not wait")
        check(false, false, "", "Lan", "Lan không")
        assertEquals("the best place in the reference", 1 to setOf(0, 2), fit(listOf("x", "a", "b", "c", "y"), listOf("a", "z", "c")).run { errors to found })
    }

    @Test fun editDistance() {
        assertEquals(0, edits(emptyList(), emptyList()))
        assertEquals(3, edits(listOf("a", "b", "c"), emptyList()))
        assertEquals(1, edits(listOf("a", "b", "c"), listOf("a", "c")))
        assertEquals(2, edits(listOf("a", "b"), listOf("b", "a")))
    }
}

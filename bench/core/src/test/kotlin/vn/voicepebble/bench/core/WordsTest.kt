package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test

class WordsTest {
    private fun words(a: String, b: String) = difference(a, b).filter { it.kind == Kind.Word }.map { it.before to it.after }

    @Test fun oneWordReplaced() {
        val part = difference("mai gửi bản thử", "mai gởi bản thử").single()
        assertEquals("gửi" to "gởi", part.before to part.after)
        assertEquals(listOf(4, 7, 4, 7), listOf(part.beforeStart, part.beforeEnd, part.afterStart, part.afterEnd))
        assertEquals(Kind.Word, part.kind)
    }

    @Test fun headTailAndMiddle() {
        assertEquals(listOf("không" to ""), words("không gửi bản cũ", "gửi bản cũ"))
        assertEquals(listOf("" to "không"), words("gửi bản cũ", "không gửi bản cũ"))
        assertEquals(listOf("hai ba" to "năm"), words("một hai ba bốn", "một năm bốn"))
        assertEquals(listOf("a" to "x", "c" to "y"), words("a b c d", "x b y d"))
        assertEquals(listOf("một hai" to ""), words("một hai", ""))
        assertTrue(difference("một hai", "một hai").isEmpty())
    }

    /** The table in docs/v0.2/ui-ux/INTERACTION.md at 7461fce. */
    @Test fun countsFollowTheInteractionContract() {
        for ((case, count) in listOf(
            ("Keep the pen" to "Keep the pen here.") to 0,
            ("Keep a pen" to "Keep the pen here.") to 1,
            ("Please keep the pen" to "Keep the pen") to 1,
            ("Keep the pen" to "Please keep the pen") to 1,
            ("Keep the pen" to "Keep pen") to 1,
            ("Keep pen" to "Keep the pen") to 1,
            ("Keep the pen" to "Keep the") to 1,
            ("Keep the" to "Keep the pen") to 0,
            ("MUA QUÝT!" to "mua quýt") to 0,
            ("MUA QUÝT!" to "mua quyt") to 1,
            ("A B C D" to "A X Y D") to 1,
            ("A B C D" to "X B Y D") to 2,
            ("a b c d e f g h i j k l m" to "x b x d x f x h x j x l x") to 7,
            ("" to "đoạn cuối mới") to 0,
        )) assertEquals("$case", count, difference(case.first, case.second).changes)
    }

    @Test fun replacedAndContinuedMarksOnlyWhatWasSeen() {
        val parts = difference("Keep a pen", "Keep the pen here.")
        assertEquals(listOf(Kind.Word to "the", Kind.Append to "here."), parts.map { it.kind to it.after })
        assertEquals(listOf(Kind.Word to "the", Kind.Append to "pen here"), difference("Keep a", "Keep the pen here").map { it.kind to it.after })
        assertEquals(listOf(Kind.Word to "y", Kind.Append to "b a"), difference("x a", "y a b a").map { it.kind to it.after })
    }

    @Test fun rangesPointIntoTheOriginalTexts() {
        val a = "  a  b\nc d  e "
        val b = "a x c, D f e g"
        for (part in difference(a, b)) {
            assertEquals(part.before, a.substring(part.beforeStart, part.beforeEnd))
            assertEquals(part.after, b.substring(part.afterStart, part.afterEnd))
        }
    }

    @Test fun formatIsNotAWordChange() {
        val parts = difference("xin chào các bạn", "Xin chào, các bạn.")
        assertTrue(parts.all { it.kind == Kind.Format })
        assertEquals(3, parts.size)
    }

    @Test fun meaningOfNumbersIsKept() {
        assertEquals(1, words("giảm 3,5 điểm", "giảm 35 điểm").size)
        assertEquals(1, words("lúc 10:30", "lúc 1030").size)
        assertEquals(1, words("còn -5 độ", "còn 5 độ").size)
        assertEquals(1, words("tăng 5% nhé", "tăng 5 nhé").size)
    }

    @Test fun composedAndDecomposedVietnameseAreEqual() {
        val decomposed = java.text.Normalizer.normalize("tiếng Việt", java.text.Normalizer.Form.NFD)
        assertTrue(difference("tiếng Việt", decomposed).isEmpty())
    }

    @Test fun hugeRewriteStaysOnePart() {
        val a = (0 until 3000).joinToString(" ") { "a$it" }
        val b = (0 until 3000).joinToString(" ") { "b$it" }
        assertEquals(1, difference("đầu $a cuối", "đầu $b cuối").size)
    }

    @Test fun applyingThePartsGivesTheNewText() {
        val random = java.util.Random(7)
        repeat(2000) {
            fun text() = List(random.nextInt(9)) { "abcde"[random.nextInt(5)].toString() }.joinToString(" ")
            val a = text()
            val b = text()
            val changed = difference(a, b)
            val kept = StringBuilder(a)
            for (part in changed.asReversed()) kept.replace(part.beforeStart, part.beforeEnd, " ${part.after} ")
            assertEquals("$a -> $b", b.split(" ").filter { it.isNotEmpty() }, kept.split(" ").filter { it.isNotEmpty() })
        }
    }
}

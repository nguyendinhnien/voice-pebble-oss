package vn.voicepebble.bench.core

/**
 * Not a translator. It goes through the ways an engine can behave, one after another: normal, slow, fails, slow until it is
 * told to stop, empty. For trying the app before there is a model. Nothing measured with it says anything about translation.
 */
class FakeEngines(private val sleep: (Long) -> Unit = Thread::sleep) : Engines {
    override val name = "fake"
    override val real = false
    private var calls = 0

    override fun open(direction: Direction) = object : Translator {
        override fun translate(text: String, stop: () -> Boolean): Translation? {
            val turn = calls++ % 5
            val steps = when (turn) { 1 -> 150; 3 -> 400; else -> 5 }
            repeat(steps) { if (stop()) return null; sleep(20) }
            check(turn != 2) { "NATIVE" }
            return Translation(if (turn == 4) "" else "[giả ${direction.target}] $text", 1_000_000, steps * 20_000_000L, 1_000_000)
        }
        override fun close() = Unit
    }
}

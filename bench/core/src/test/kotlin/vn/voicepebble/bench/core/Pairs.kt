package vn.voicepebble.bench.core

import java.io.File

/** With -Dpairs=FILE: every text before and after a change, to be translated twice. The texts come from public clips only. */
internal object Pairs {
    private val file = System.getProperty("pairs")?.let(::File)

    @Synchronized fun add(lang: String, pass: String, clip: String, why: String, before: String, after: String, gold: String?) {
        file?.appendText(listOf(lang, pass, clip, why, before, after, gold.orEmpty()).joinToString("\t") { it.replace(Regex("\\s+"), " ") } + "\n")
    }
}

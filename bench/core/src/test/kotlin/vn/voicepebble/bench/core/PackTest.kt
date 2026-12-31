package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PackTest {
    @get:Rule val folder = TemporaryFolder()
    private val target by lazy { File(folder.root, "pack") }
    private val sound = ByteArray(3200) { (it % 7).toByte() }
    private val quiet = ByteArray(640)
    private fun sha(bytes: ByteArray) = Packs.hash(bytes.inputStream())

    private fun row(key: String, bytes: ByteArray, from: Int = 100, to: Int = 1500, file: String = "audio/$key.pcm", sha: String = sha(bytes),
        size: Int = bytes.size, lang: String = "vi", license: String = "CC0") = "$key\t$lang\t$file\t$size\t$sha\t$from\t$to\ttự tạo\t$license\t"
    private val good = listOf(row("a", sound), row("im-lang", quiet, 0, 0))
    private fun table(rows: List<String> = good) =
        (listOf("voice-pebble-pack\t1", "key\tlang\tfile\tbytes\tsha256\tspeech_start\tspeech_end\tsource\tlicense\treference") + rows).joinToString("\n", postfix = "\n")
    private fun zip(vararg files: Pair<String, ByteArray>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> for ((name, bytes) in files) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } }
    }.toByteArray()
    private fun pack(table: String = table(), a: ByteArray = sound) =
        zip("pack.tsv" to table.toByteArray(), "audio/a.pcm" to a, "audio/im-lang.pcm" to quiet)

    @Test fun goodPack() {
        val pack = Packs.install(pack().inputStream(), target)
        assertEquals(listOf("a", "im-lang"), pack.clips.map { it.key })
        assertTrue(pack.clips[1].silent)
        assertEquals(sha(table().toByteArray()), pack.digest)
        assertEquals(pack, Packs.open(target))
        assertEquals(listOf("pack"), folder.root.list()!!.toList())
    }

    @Test fun badPacksAreRefusedAndTheOldOneStays() {
        val before = Packs.install(pack().inputStream(), target)
        val whole = pack()
        val cases = mapOf(
            "empty" to ByteArray(0), "no zip" to "xin chào".toByteArray(),
            "no table" to zip("audio/a.pcm" to sound),
            "missing file" to zip("pack.tsv" to table().toByteArray(), "audio/a.pcm" to sound),
            "extra file" to zip("pack.tsv" to table(good.take(1)).toByteArray(), "audio/a.pcm" to sound, "audio/im-lang.pcm" to quiet),
            "foreign name" to zip("pack.tsv" to table().toByteArray(), "run.sh" to sound),
            "climbs out" to zip("pack.tsv" to table().toByteArray(), "audio/../../x.pcm" to sound),
            "absolute" to zip("/pack.tsv" to table().toByteArray()),
            "backslash" to zip("audio\\a.pcm" to sound),
            "one bit off" to pack(a = sound.clone().also { it[9] = 1 }),
            "wrong size" to pack(table(listOf(row("a", sound, size = 3202), good[1]))),
            "odd bytes" to pack(table(listOf(row("a", sound.copyOf(3199)), good[1])), sound.copyOf(3199)),
            "wrong hash" to pack(table(listOf(row("a", sound, sha = "0".repeat(64)), good[1]))),
            "same key" to pack(table(good + row("a", sound, file = "audio/b.pcm"))),
            "same file" to pack(table(good + row("b", sound, file = "audio/a.pcm"))),
            "key with a slash" to pack(table(listOf(row("../a", sound, file = "audio/a.pcm"), good[1]))),
            "speech outside" to pack(table(listOf(row("a", sound, 100, 1601), good[1]))),
            "speech backwards" to pack(table(listOf(row("a", sound, 900, 100), good[1]))),
            "no licence" to pack(table(listOf(row("a", sound, license = " "), good[1]))),
            "other language" to pack(table(listOf(row("a", sound, lang = "fr"), good[1]))),
            "cut table" to pack(table().dropLast(1)),
            "other version" to pack(table().replace("pack\t1", "pack\t2")),
        ) + listOf(40, whole.size / 3, whole.size / 2).associate { "cut at $it" to whole.copyOf(it) }
        for ((name, bytes) in cases) {
            assertThrows(name, IOException::class.java) { Packs.install(bytes.inputStream(), target) }
            assertEquals(name, before, Packs.open(target))
            assertEquals(name, listOf("pack"), folder.root.list()!!.toList())
        }
    }

    /** A small archive that unpacks into a lot. The size written in it is not trusted. */
    @Test fun bombIsStoppedWhileUnpacking() {
        val big = ByteArray(4 * 1024 * 1024 + 2)
        val one = zip("pack.tsv" to table().toByteArray(), "audio/a.pcm" to big)
        assertTrue(one.size < 20_000)
        assertEquals("too large", assertThrows(BadPack::class.java) { Packs.install(one.inputStream(), target) }.message)
        val full = ByteArray(4 * 1024 * 1024)
        val many = zip(*Array(17) { "audio/a$it.pcm" to full })
        assertEquals("too large", assertThrows(BadPack::class.java) { Packs.install(many.inputStream(), target) }.message)
        assertFalse(target.exists())
    }

    @Test fun processDeathBetweenTheTwoRenames() {
        val before = Packs.install(pack().inputStream(), target)
        assertTrue(target.renameTo(File(target.path + ".old")))
        File(target.path + ".new").mkdirs()
        assertEquals(before, Packs.open(target))
    }

    @Test fun damageAfterInstallIsNoticed() {
        Packs.install(pack().inputStream(), target)
        File(target, "audio/a.pcm").appendBytes(byteArrayOf(0, 0))
        assertThrows(BadPack::class.java) { Packs.open(target) }
    }
}

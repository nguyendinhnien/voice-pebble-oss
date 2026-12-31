package vn.voicepebble.bench.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** One recording. [from] and [to] bound the speech in samples, both 0 for silence. */
data class Clip(
    val key: String, val lang: String, val file: String, val bytes: Long, val sha256: String,
    val from: Long, val to: Long, val source: String, val license: String, val reference: String,
) {
    val samples get() = bytes / 2
    val silent get() = to == 0L
}

/** [digest] is the SHA256 of pack.tsv. The table names the hash of every file, so it stands for the whole pack. */
data class Pack(val folder: File, val digest: String, val clips: List<Clip>)

class BadPack(message: String) : IOException(message)

/** Format and rules: docs/v0.2/benchmark/PACK.md. The archive is untrusted: sizes are counted, not believed. */
object Packs {
    const val TABLE = "pack.tsv"
    private const val HEAD = "voice-pebble-pack\t1"
    private val COLUMNS = listOf("key", "lang", "file", "bytes", "sha256", "speech_start", "speech_end", "source", "license", "reference")
    private val NAME = Regex("[a-z0-9][a-z0-9-]{0,39}")
    private val FILE = Regex("audio/[a-z0-9][a-z0-9-]{0,39}\\.pcm")
    private val HASH = Regex("[0-9a-f]{64}")
    private const val FILES = 200
    private const val TABLE_BYTES = 256L * 1024
    private const val FILE_BYTES = 4L * 1024 * 1024
    private const val ALL_BYTES = 64L * 1024 * 1024

    /** Checks everything in a temporary folder next to [target], then swaps. On any failure the old pack stays. */
    fun install(zip: InputStream, target: File): Pack {
        val fresh = File(target.path + ".new")
        val old = File(target.path + ".old")
        fresh.deleteRecursively()
        try {
            unpack(zip, fresh)
            val pack = check(fresh)
            old.deleteRecursively()
            if (target.exists() && !target.renameTo(old)) throw IOException("rename")
            if (!fresh.renameTo(target)) { old.renameTo(target); throw IOException("rename") }
            old.deleteRecursively()
            return pack.copy(folder = target)
        } finally {
            fresh.deleteRecursively()
        }
    }

    /** The installed pack, or the one before if the process died between the two renames. */
    fun open(target: File): Pack? {
        val old = File(target.path + ".old")
        if (!target.exists() && old.exists()) old.renameTo(target)
        return if (target.exists()) check(target) else null
    }

    private fun unpack(zip: InputStream, folder: File) {
        if (!File(folder, "audio").mkdirs()) throw IOException("mkdir")
        val seen = HashSet<String>()
        var all = 0L
        val input = ZipInputStream(zip)
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val entry = try { input.nextEntry ?: break } catch (e: IllegalArgumentException) { throw BadPack("entry name") }
            if (entry.name == "audio/") continue
            if (entry.name != TABLE && !FILE.matches(entry.name)) throw BadPack("unexpected entry")
            if (!seen.add(entry.name)) throw BadPack("entry twice")
            if (seen.size > FILES + 1) throw BadPack("too many files")
            val limit = if (entry.name == TABLE) TABLE_BYTES else FILE_BYTES
            var size = 0L
            File(folder, entry.name).outputStream().use { out ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    size += count
                    all += count
                    if (size > limit || all > ALL_BYTES) throw BadPack("too large")
                    out.write(buffer, 0, count)
                }
                out.fd.sync()
            }
        }
        if (TABLE !in seen) throw BadPack("no $TABLE")
    }

    /** Also used for the clips inside the APK and again before each run. */
    fun check(folder: File): Pack {
        val table = File(folder, TABLE).readBytes()
        val lines = table.toString(Charsets.UTF_8).split("\n")
        if (lines.last().isNotEmpty() || lines.size < 4) throw BadPack("table is cut or empty")
        if (lines[0] != HEAD || lines[1].split("\t") != COLUMNS) throw BadPack("table head")
        val clips = lines.subList(2, lines.size - 1).map(::clip)
        if (clips.map { it.key }.toSet().size < clips.size || clips.map { it.file }.toSet().size < clips.size) throw BadPack("key or file twice")
        val files = File(folder, "audio").list().orEmpty().map { "audio/$it" }.toSet()
        if (files != clips.map { it.file }.toSet()) throw BadPack("files and table differ")
        for (clip in clips) {
            val file = File(folder, clip.file)
            if (file.length() != clip.bytes) throw BadPack("size of ${clip.key}")
            if (file.inputStream().use(::hash) != clip.sha256) throw BadPack("hash of ${clip.key}")
        }
        return Pack(folder, hash(table.inputStream()), clips)
    }

    private fun clip(line: String): Clip {
        val cells = line.split("\t")
        if (cells.size != COLUMNS.size) throw BadPack("columns")
        val key = cells[0]
        fun bad(what: String): Nothing = throw BadPack("$what of ${if (NAME.matches(key)) key else "a clip"}")
        fun number(at: Int) = cells[at].takeIf { it.matches(Regex("0|[1-9][0-9]{0,9}")) }?.toLong() ?: bad("number")
        if (!NAME.matches(key)) bad("key")
        val clip = Clip(key, cells[1], cells[2], number(3), cells[4], number(5), number(6), cells[7], cells[8], cells[9])
        if (Direction.entries.none { it.source == clip.lang }) bad("language")
        if (!FILE.matches(clip.file)) bad("file")
        if (!HASH.matches(clip.sha256)) bad("hash")
        if (clip.bytes == 0L || clip.bytes % 2 != 0L || clip.bytes > FILE_BYTES) bad("size")
        if (if (clip.silent) clip.from != 0L else clip.from >= clip.to || clip.to > clip.samples) bad("speech")
        if (clip.source.isBlank() || clip.license.isBlank()) bad("source or licence")
        return clip
    }

    fun hash(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 16)
        while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

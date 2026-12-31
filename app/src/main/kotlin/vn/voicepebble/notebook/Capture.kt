package vn.voicepebble.notebook

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean


internal interface Microphone : AutoCloseable {
    fun start()
    fun read(buffer: ShortArray, offset: Int): Int
    fun interrupted(): Boolean
}

@SuppressLint("MissingPermission") // The foreground Activity checks on each explicit start/resume.
internal class AndroidMic : Microphone {
    private val record: AudioRecord

    init {
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, channel, encoding)
        check(minimum > 0)
        record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, channel, encoding,
            maxOf(minimum * 2, SAMPLE_RATE),
        )
    }

    override fun start() {
        check(record.state == AudioRecord.STATE_INITIALIZED)
        record.startRecording()
        check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
    }

    override fun read(buffer: ShortArray, offset: Int) =
        record.read(buffer, offset, buffer.size - offset, AudioRecord.READ_NON_BLOCKING)

    override fun interrupted() =
        record.recordingState != AudioRecord.RECORDSTATE_RECORDING ||
            (Build.VERSION.SDK_INT >= 29 && record.activeRecordingConfiguration?.isClientSilenced == true)

    override fun close() {
        try {
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
        } finally {
            record.release()
        }
    }
}

internal data class Closed(val samples: Long, val error: String?, val released: Boolean)

// A take owns one mic and appends to its draft. No unbounded in-memory PCM queue.
internal class Capture(
    val key: Take,
    private val file: File,
    private val microphone: () -> Microphone = ::AndroidMic,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private val stopped = AtomicBoolean()
    fun stop() = stopped.set(true)

    fun run(started: () -> Unit, progress: (Long, Reading) -> Unit): Closed {
        var released = true
        var problem: String? = null
        try {
            RandomAccessFile(file, "rw").use { out ->
                // Only drop an incomplete trailing byte left by an interrupted write.
                out.setLength(out.length() and -2L)
                out.seek(out.length())
                if (stopped.get()) return@use
                val mic = microphone()
                released = false
                try {
                    if (stopped.get()) return@use
                    mic.start()
                    var first = true
                    val meter = Meter()
                    val pcm = ShortArray(FRAME)
                    val bytes = ByteArray(FRAME * 2)
                    var lastRead = clock()
                    var lastSync = lastRead
                    var lastCheck = lastRead
                    var missing = false
                    while (!stopped.get()) {
                        val count = mic.read(pcm, 0)
                        val now = clock()
                        if (now - lastCheck >= 200) {
                            check(!mic.interrupted())
                            lastCheck = now
                        }
                        check(count >= 0)
                        if (now - lastRead > 120 && !missing) {
                            progress(out.filePointer / 2, meter.missing(now))
                            missing = true
                        }
                        if (count == 0) {
                            Thread.sleep(4)
                            continue
                        }
                        if (first) {
                            started()
                            first = false
                        }
                        lastRead = now
                        missing = false
                        for (i in 0 until count) {
                            val value = pcm[i].toInt()
                            bytes[i * 2] = value.toByte()
                            bytes[i * 2 + 1] = (value shr 8).toByte()
                        }
                        out.write(bytes, 0, count * 2)
                        meter.accept(pcm, count, now)?.let { progress(out.filePointer / 2, it) }
                        if (now - lastSync >= 1000) {
                            out.fd.sync()
                            lastSync = now
                        }
                    }
                } finally {
                    try {
                        mic.close()
                        released = true
                    } finally {
                        out.fd.sync()
                    }
                }
            }
        } catch (_: SecurityException) {
            problem = "Chưa có quyền dùng mic. Hãy cấp quyền rồi thử lại."
        } catch (e: IOException) {
            problem = storageMessage(e)
        } catch (_: Exception) {
            problem = "Thu âm bị gián đoạn. Kiểm tra mic rồi thử lại."
        }
        return Closed(file.length() / 2, problem, released)
    }
}

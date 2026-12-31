package vn.voicepebble.notebook

import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.system.ErrnoException
import android.system.OsConstants
import java.io.IOException

const val SAMPLE_RATE = 16_000
const val FRAME = SAMPLE_RATE / 50

data class Take(val session: String, val generation: Long)
data class Pass(val session: String, val generation: Long, val revision: Long)

internal fun storageMessage(error: Throwable): String {
    val full = generateSequence(error) { it.cause }.any {
        it is SQLiteFullException || (it is ErrnoException && it.errno == OsConstants.ENOSPC) ||
            it.message?.contains("ENOSPC") == true
    }
    return when {
        full -> "Hết chỗ lưu. Hãy giải phóng dung lượng rồi thử lại."
        error is IOException || error is SQLiteDiskIOException -> "Không thể ghi dữ liệu. Kiểm tra dung lượng rồi thử lại."
        else -> "Không thể truy cập bộ nhớ. Vui lòng thử lại."
    }
}

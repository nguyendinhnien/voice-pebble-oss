package vn.voicepebble.notebook

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.util.UUID
import java.text.Normalizer

fun String.normalized() = Normalizer.normalize(this, Normalizer.Form.NFC)

const val PRIVACY = "Chỉ lưu văn bản, không giữ âm thanh"
data class Note(val id: String, val title: String, val text: String, val date: Long) {
    val label get() = title.ifBlank { text.lineSequence().firstOrNull { it.isNotBlank() }?.take(80).orEmpty() }
    fun matches(query: String) = title.normalized().contains(query.trim().normalized(), ignoreCase = true) ||
        text.normalized().contains(query.trim().normalized(), ignoreCase = true)
}

data class Draft(
    val id: String = UUID.randomUUID().toString(),
    val original: String? = null,
    val title: TextFieldValue = TextFieldValue(),
    val body: TextFieldValue = TextFieldValue(),
    val editing: Boolean = false,
    val revision: Long = 0,
) {
    fun note(now: Long) = Note(original ?: id, title.text, body.text, now)
    fun transcript(text: String) = copy(body = TextFieldValue(text, TextRange(text.length)))
    fun interact(title: TextFieldValue = this.title, body: TextFieldValue = this.body) =
        copy(title = title, body = body, revision = revision + 1)
}

enum class Page { Loading, Ready, Opening, Recording, Pausing, Paused, Editor, Library, ReadError }
enum class Prompt { SaveEarly, SaveVisible, Discard, Delete }

data class Notebook(
    val page: Page = Page.Loading,
    val notes: List<Note> = emptyList(),
    val draft: Draft? = null,
    val take: Take? = null,
    val pass: Pass? = null,
    val comparison: String? = null,
    val provisional: String? = null,
    val closingMic: Boolean = false,
    val samples: Long = 0,
    val reading: Reading? = null,
    val busy: Boolean = false,
    val prompt: Prompt? = null,
    val message: String? = null,
    val storageError: String? = null,
) {
    val canSave get() = page == Page.Editor && !busy && !closingMic && draft?.body?.text?.isNotBlank() == true

    fun open(d: Draft, generation: Long) = copy(
        draft = d, page = Page.Opening, take = Take(d.id, generation),
        reading = null, message = null, busy = false,
    )

    fun started(key: Take) =
        if (take == key && page == Page.Opening) copy(page = Page.Recording) else this

    fun level(key: Take, count: Long, value: Reading, now: Long): Notebook {
        if (take != key || page != Page.Recording || value.index <= (reading?.index ?: 0L)) return this
        val fresh = now - value.receivedMs in 0L..120L
        return copy(samples = count, reading = if (fresh) value else value.copy(sound = Sound.Waiting, amplitude = 0.0))
    }

    fun partial(key: Take, text: String) =
        if (take == key && page == Page.Recording && draft?.id == key.session)
            copy(draft = draft.transcript(text)) else this

    // Immediately retire the take, even if AudioRecord.release has not returned yet.
    fun pause(reason: String? = null) =
        if (take == null) this else copy(
            page = Page.Pausing, take = null, closingMic = true, reading = null, message = reason,
        )

    fun edit(generation: Long): Notebook {
        val d = draft ?: return this
        if (page !in listOf(Page.Recording, Page.Paused, Page.Pausing)) return this
        return copy(
            page = Page.Editor, draft = d.copy(editing = true), closingMic = closingMic || take != null,
            take = null, reading = null, pass = Pass(d.id, generation, d.revision), message = null,
        )
    }

    fun interact(title: TextFieldValue? = null, body: TextFieldValue? = null): Notebook {
        val d = draft ?: return this
        if (page != Page.Editor || busy || prompt != null) return this
        val changed = (title != null && title.text != d.title.text) || (body != null && body.text != d.body.text)
        return copy(draft = d.interact(title ?: d.title, body ?: d.body),
            provisional = if (changed) null else provisional)
    }

    fun result(key: Pass, text: String?, complete: Boolean, error: String? = null): Notebook {
        val d = draft ?: return this
        if (page != Page.Editor || pass != key || key.session != d.id) return this
        val next = copy(pass = if (complete) null else pass, message = error ?: message)
        if (text.isNullOrBlank()) {
            if (!complete || error != null) return next
            return next.copy(message = "Lượt hai chưa nhận dạng được. Bạn vẫn có thể sửa hoặc nhập văn bản.")
        }
        if (!complete && (d.revision != 0L || busy || prompt != null)) return next
        if (busy || prompt != null || d.revision != 0L || d.revision != key.revision) {
            return next.copy(comparison = text.takeUnless { it == d.body.text })
        }
        return next.copy(draft = d.transcript(text),
            provisional = d.body.text.takeIf { complete && it.isNotBlank() && it != text })
    }

    fun requestSave(fromIme: Boolean = false) = when {
        !canSave || prompt != null -> this
        pass != null -> interact().copy(prompt = Prompt.SaveEarly)
        // Freeze both TextFieldValues before the dialog takes focus and hides the IME.
        fromIme -> interact().copy(prompt = Prompt.SaveVisible)
        else -> copy(busy = true)
    }

    fun confirmSave() =
        if (canSave && (prompt == Prompt.SaveEarly || prompt == Prompt.SaveVisible))
            copy(prompt = null, busy = true) else this

    fun failed(reason: String) = copy(busy = false, prompt = null, storageError = reason)
}

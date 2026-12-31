package vn.voicepebble.bench.core

enum class Direction(val code: String, val source: String, val target: String) {
    ViEn("vi-en", "vi", "en"),
    EnVi("en-vi", "en", "vi");

    companion object { fun of(code: String?) = entries.firstOrNull { it.code == code } }
}

/** Unknown: a stored translation without a word about its origin. It is protected like one by a person. */
enum class Author { Machine, Person, Unknown }

/**
 * Heard: the whole segment as it was on screen before a heard word went, kept only if the change lasted. Stop: on screen when Stop was pressed, the baseline afterwards. Finish: end of the live pass. Second: the
 * full-context pass. Person: typed by hand. Cut: on screen right before a close took its first words away. Base: what the machine had written when a person took over
 * a segment that was still being spoken. [bit] is stored and must never change.
 */
enum class Role(internal val bit: Int) { Heard(1), Stop(2), Finish(4), Second(8), Person(16), Cut(32), Base(64) }

/** Settling waits for typing to end. Deferred is stored and waits for room in the bounded queue. */
enum class Wait { None, Settling, Queued, Running, Deferred, Failed, NoModel }

enum class Phase { Recording, Paused, Stopped }

/** Identity of one translation. A result counts only while all four still match something that is wanted. */
data class Key(val session: String, val segment: Int, val version: Int, val direction: Direction)

data class Target(val text: String, val author: Author = Author.Machine)

/** One text of a segment. The version stands for the text, so two passes that agree share version and translation. */
data class Reading(val version: Int, val text: String, val target: Target? = null, val pinned: Boolean = false)

/** Owned by the editor. The model stores it and no machine result may change it. */
data class Caret(val start: Int, val end: Int, val composing: IntRange? = null)

/** Everything a person can do to a draft. All but scrolling protect the whole draft from the machine, see [Transcript.hold]. */
enum class Act(val holds: Boolean) {
    Scroll(false), Select(true), Caret(true), Compose(true), Edit(true), Compare(true), Copy(true), Share(true), Save(true)
}

/** Where a segment was spoken, in milliseconds from the start of the recording. */
data class Time(val from: Long, val to: Long)

data class Visible(val text: String, val author: Author, val stale: Boolean)

/** Differences to draw, and what they were measured against. A label shows [places], [count] and [tones] are for measuring. */
data class Marks(val since: Role, val parts: List<Part>) {
    val places get() = parts.places
    val count get() = parts.changes
    val tones get() = parts.tones
}

/** When a later result is only a suggestion. Risk: it changes a negation, a number or a word with a capital, see [risks]. */
enum class Ask {
    Never, Negation, Risk, Always;

    /** [why]: see [doubts]. A text that only lost its beginning never replaces what was seen, whatever the policy. */
    fun holds(why: Set<Doubt>) = Doubt.Lost in why || when (this) { Never -> false; Negation -> Doubt.Negation in why; Risk -> why.isNotEmpty(); Always -> true }
}

/** The defaults are the Producer's decision of 31/12/2026 for the measuring app only. */
data class Caution(
    /** The end of the live pass, for words that were on screen at Stop. Words behind them are only added, unless one of them is a negation. */
    val finish: Ask = Ask.Negation,
    /** The second pass, anywhere. */
    val second: Ask = Ask.Always,
    /**
     * The end of the live pass may cut the segment that was open at Stop in two, so that words seen in it begin the next one. Then the end
     * comes in as a whole or stays out as a whole. Otherwise such words would be in the draft twice, or gone. Off in the measuring app.
     */
    val whole: Boolean = false,
)

data class Line(
    val segment: Int,
    val direction: Direction?,
    val readings: List<Reading>,
    val shown: Int,
    val issued: Int = shown,
    val roles: Map<Role, Int> = emptyMap(),
    val closed: Boolean = false,
    /** Closed before Stop, so its marks against [Role.Heard] were already visible. */
    val early: Boolean = false,
    /** Word history of an open segment. Gone once it closes, never stored. */
    val slots: List<Slot> = emptyList(),
    /** Heard words that the close replaced or lost, by word position. */
    val heard: List<Net> = emptyList(),
    val time: Time? = null,
    /** Machine results are kept for the comparison and no longer change the screen. */
    val held: Boolean = false,
    /**
     * The draft was already protected when the last machine result came. Then that alone is why it is not on screen, and
     * nothing has to be explained. False if the protection came later, for example by opening the comparison.
     */
    val guarded: Boolean = false,
    /** Words or the translation were changed by hand here, by typing or pasting. Selecting, copying and comparing do not count. */
    val typed: Boolean = false,
    /** Newest words of the recognizer for an open segment in which someone is writing. They are not on screen. */
    val live: String? = null,
    /** Only as stored: the live pass was not over yet or had failed, see [Rest]. */
    val unfinished: Boolean = false,
    /** The live pass ended with words behind the last one on screen and was not applied, see [missing]. */
    val behind: Boolean = false,
    /** Who put the current text on screen, by typing or by choosing a reading. */
    val author: Author = Author.Machine,
    val caret: Caret? = null,
    val previous: Target? = null,
    val wait: Wait = Wait.None,
    val tries: Int = 0,
) {
    val current get() = readings.first { it.version == shown }
    val text get() = current.text
    val wants get() = wants(shown)

    fun version(number: Int) = readings.firstOrNull { it.version == number }
    fun reading(role: Role) = roles[role]?.let(::version)
    fun key(session: String, version: Int = shown) = direction?.let { Key(session, segment, version, it) }
    fun wants(version: Int) = direction != null && version(version).let { it != null && it.text.isNotBlank() && it.target == null }

    /** The translation to draw. Stale until the version on screen has its own. */
    val translation get() = current.target?.let { Visible(it.text, it.author, false) }
        ?: previous?.let { Visible(it.text, it.author, true) }

    /** Nothing while the segment is provisional or once a person chose the text. The two baselines never add up. */
    val marks: Marks? get() {
        if (!closed || author == Author.Person) return null
        val stop = compareShown(Role.Stop)
        if (stop != null && stop.parts.replaced) return stop
        // Without such a change since Stop, the words are still where they were when the segment closed.
        return if (stop != null && quietAtStop) null else Marks(Role.Heard, heard.on(text)).takeIf { it.parts.replaced }
    }

    /** What the machine wrote last and did not put on screen. */
    val suggestion get() = (reading(Role.Second) ?: reading(Role.Finish))?.takeIf { it.version != shown }
    /**
     * What speaks against it. Empty when it is on screen, and when the second pass never replaces words and nothing special is
     * wrong with this one. Held is added to the other reasons and never hides them, see [guarded] for what came first.
     */
    val doubts: Set<Doubt> get() = suggestion?.let { danger(it) + listOfNotNull(Doubt.Held.takeIf { held }) }.orEmpty()
    private fun danger(new: Reading) = doubts(text, new.text, if (roles[Role.Second] == new.version) Role.Second else Role.Finish)

    /**
     * The one place for this rule: a segment that was still open at Stop and closed with the same words shows no
     * change, even if it differs from what was first heard. Pending an answer from UI/UX, see INTERACTION.md at 7461fce.
     */
    private val quietAtStop get() = !early

    private fun compareShown(since: Role) = reading(since)?.let { Marks(since, difference(it.text, text)) }

    /**
     * The first words that were on screen and that the close took away while recording or paused. The close applies all the
     * same. So this is a fault to show and to count, and nobody approved it for the product. After Stop it cannot happen.
     */
    val cut: String? get() {
        if (Role.Finish !in roles || Role.Stop in roles && !early) return null
        return reading(Role.Cut)?.let { beginning(it.text, reading(Role.Finish)!!.text) }
            ?: heard.firstOrNull()?.takeIf { it.at == 0 && it.size == 0 }?.before // Already gone before the close, but it had been read.
    }
    /** "Đã bỏ phần đầu" belongs next to the text on screen. */
    val headless get() = cut != null && shown == roles[Role.Finish]
    /**
     * What the end of the live pass did, or would have done, to the words on screen before it. Lost and Negation are faults
     * to count, whether they were applied or kept away. Empty without such an end or if nobody had seen anything of the segment.
     */
    val ending: Set<Doubt> get() {
        val end = reading(Role.Finish) ?: return emptySet()
        val stopped = Role.Stop in roles && !early
        val before = (if (stopped) reading(Role.Stop) else reading(Role.Cut) ?: reading(Role.Heard))?.takeIf { it.text.isNotBlank() } ?: return emptySet()
        return doubts(before.text, end.text, Role.Finish, spoken = !stopped) + listOfNotNull(Doubt.Lost.takeIf { cut != null })
    }

    /**
     * Words the live pass heard behind the last one that was on screen and that are not in the draft. Somebody wrote in this
     * segment, or the draft was protected at Stop, or the end may alter the meaning. They are never added by themselves,
     * and never lost without a word, see [Transcript.rest]. Null once the text ends with them. The same for a segment that
     * only the second pass has heard. More words of the second pass in any other segment are a suggestion like all others.
     */
    val missing: String? get() {
        val end = live ?: (reading(Role.Finish) ?: reading(Role.Second))?.text?.takeIf { behind && shown != roles[Role.Finish] && !(unseen && shown == roles[Role.Second]) } ?: return null
        val more = beyond(end) ?: return null
        val keys = words(more).map { it.key }
        return more.takeIf { words(text).map { it.key }.takeLast(keys.size) != keys }
    }
    /** Nothing of it was on screen at Stop. */
    private val unseen get() = version(0) != null
    /** The second pass came first, the live pass had nothing here, and nothing was put on screen. */
    internal val onlySecond get() = shown == 0 && Role.Second in roles
    private fun beyond(end: String) = difference((reading(Role.Base) ?: reading(Role.Stop))?.text ?: version(0)?.text ?: text, end).lastOrNull { it.kind == Kind.Append }?.after

    /** Data for the comparison panel. Leaves the screen alone. */
    fun compare(role: Role, since: Role = Role.Stop): Marks? {
        val base = reading(since) ?: return null
        return Marks(since, difference(base.text, (reading(role) ?: return null).text))
    }

    private fun put(value: String, role: Role?, pin: Int? = null): Pair<Line, Int> {
        val known = readings.firstOrNull { it.text.nfc() == value.nfc() }
        val version = known?.version ?: (issued + 1)
        val list = if (known != null) readings else readings + Reading(version, value)
        return copy(
            readings = list.map { if (it.version == pin) it.copy(pinned = true) else it },
            issued = maxOf(issued, version),
            roles = if (role == null) roles else roles + (role to version),
        ) to version
    }

    private fun display(version: Int, by: Author): Line {
        if (version == shown) return copy(author = by).prune()
        return copy(shown = version, author = by, previous = current.target ?: previous, tries = 0, wait = Wait.None).prune()
    }

    // Keep every reading the person can go back to, and anything translated by hand.
    private fun prune() = copy(readings = readings.filter {
        it.version == shown || it.version in roles.values || it.pinned || it.target.let { t -> t != null && t.author != Author.Machine }
    })

    internal fun partial(value: String, at: Long, rule: Stability): Line {
        if (closed || value.isBlank()) return this
        if (held) return copy(live = value)
        if (value == text) return this
        val (next, version) = copy(slots = slots.advance(text, value, at, rule)).put(value, null)
        return next.display(version, Author.Machine)
    }

    /** Decide what the person had heard differently. The older text is offered only as it once stood on screen. */
    private fun settled(final: String, at: Long, rule: Stability): Line {
        if (closed) return this
        val last = slots.advance(text, final, at, rule)
        val next = copy(slots = emptyList(), heard = last.net(), closed = true, live = null)
        val marked = last.screenBefore()?.takeIf { next.heard.isNotEmpty() }?.let { next.put(it.text, Role.Heard).first } ?: next
        if (beginning(text, final) == null) return marked
        // Evidence, even if it stood there for a moment only. Without an earlier screen it is also what was first heard.
        return marked.put(text, Role.Cut).first.let { if (Role.Heard in it.roles) it else it.put(text, Role.Heard).first }
    }

    /**
     * [role] is Finish or Second. An empty end of the live pass closes the segment and keeps the words already on screen, an
     * empty second pass says nothing. The value is only a suggestion, and always as a whole, if the draft is held or if
     * [caution] finds that it may alter the meaning. An end that comes after the second pass is only there to compare.
     */
    internal fun machine(value: String, role: Role, at: Long, rule: Stability, caution: Caution): Line {
        if (value.isBlank()) return if (role == Role.Finish) close(at, rule) else this
        val late = role == Role.Finish && closed
        val keep = held || late || doubts(text, value, role).let { why -> when {
            role == Role.Second -> caution.second.holds(why)
            Role.Stop in roles -> caution.finish.holds(why)
            else -> false // Still recording or paused: the close always applies, with a mark.
        } }
        // A kept screen has its own words, so they are what the person heard.
        val (next, version) = settled(if (keep) text else value, at, rule).put(value, role)
        return if (keep) next.copy(guarded = held, behind = behind || role == Role.Finish && beyond(value) != null).prune() else next.display(version, Author.Machine)
    }

    /** No end came. If someone was writing here, the newest words of the recognizer take its place in the comparison. */
    internal fun close(at: Long, rule: Stability): Line {
        val end = live ?: return settled(text, at, rule)
        return settled(text, at, rule).put(end, Role.Finish).first.copy(guarded = true, behind = beyond(end) != null)
    }

    internal fun stopped() = if (Role.Stop in roles) this else copy(roles = roles + (Role.Stop to shown), early = closed)

    internal fun hold() = if (held) this else copy(held = true)
    internal fun touch(at: Caret?) = copy(held = true, caret = at ?: caret, roles = if (closed || held || Role.Stop in roles) roles else roles + (Role.Base to shown))

    internal fun edit(value: String, at: Caret?): Line {
        val held = touch(at)
        if (value == text) return held
        // Typing on replaces the same draft. Typing over another reading first pins the earlier draft.
        val mine = roles[Role.Person]
        val branch = mine != null && mine != shown
        val (next, version) = held.copy(typed = true).put(value, Role.Person, if (branch) mine else null)
        return next.display(version, Author.Person)
    }

    internal fun use(version: Int) = touch(null).display(version, Author.Person)
    /** Back to what was on screen at Stop, if only the machine has written since. Its end waits, see [missing]. */
    internal fun asSeen() = if (author == Author.Person || shown != roles[Role.Finish]) this else display(roles.getValue(Role.Stop), Author.Machine).copy(behind = true)
    internal fun translatedByHand(value: String) = touch(null).copy(typed = true).translated(shown, Target(value, Author.Person))

    internal fun turn(to: Direction?) = if (closed || to == direction) this else copy(
        direction = to, readings = readings.map { it.copy(target = null) }, previous = null, tries = 0, wait = Wait.None,
    )

    /** The first words of this open segment that stood on screen since [at] or longer, as they are written now. */
    internal fun steady(at: Long): String {
        val words = words(text)
        val count = slots.filter { it.now != null }.takeWhile { it.since <= at }.size.coerceAtMost(words.size)
        return if (count == 0) "" else text.substring(0, words[count - 1].end)
    }
    /** The translation of the first words. It stands there as an older one until the whole text has its own. */
    internal fun led(value: Target) = copy(previous = value)

    internal fun translated(version: Int, value: Target): Line {
        val list = readings.map { if (it.version == version) it.copy(target = value) else it }
        return if (version != shown) copy(readings = list) else copy(readings = list, previous = null, wait = Wait.None, tries = 0)
    }
}

/**
 * What is known about the end of what was said. Working: there is sound the live pass has not worked through. Nobody can tell
 * whether someone speaks in it, so it counts even if it is silence. Unapplied: there are words that are not in the draft, see
 * [Line.missing]. Failed: the live pass broke off or the process died before it was over, so words may be gone for good.
 */
enum class Rest { Nothing, Working, Unapplied, Failed }

/** What a person sees before saving: exactly these texts, and what will not be in the note. Two are equal only if nothing moved. */
data class Preview(val session: String, val shown: Map<Int, Int>, val text: String, val rest: Rest, val missing: Map<Int, String>)

sealed interface Saving {
    /** Nothing can be missing, or the person has seen this very preview and wants it. The app stores [preview] and nothing else. */
    data class Go(val preview: Preview) : Saving
    /** Nothing may be stored yet. Show this and ask: wait or compare, or save what is there. */
    data class Ask(val preview: Preview) : Saving
    /** The input method holds a part of the text. */
    data object Composing : Saving
}

data class Transcript(
    val session: String,
    val direction: Direction?,
    val phase: Phase = Phase.Recording,
    val take: Int = 1,
    val lines: List<Line> = emptyList(),
    val stability: Stability = Stability(),
    /** Parts of the second pass that could not be placed for certain. Only shown in the comparison. */
    val loose: List<Suggestion> = emptyList(),
    val caution: Caution = Caution(),
    /** A person has read, copied or changed something. See [hold]. */
    val touched: Boolean = false,
    /** The same, also while there was nothing to protect yet. After Stop it keeps every new segment out, see [open]. */
    val acted: Boolean = touched,
    /** The live pass has worked through all the sound, or nothing will come any more. */
    val over: Boolean = false,
    /** It did not get to the end of the sound. */
    val broken: Boolean = false,
) {
    val missing get() = lines.mapNotNull { l -> l.missing?.let { l.segment to it } }.toMap()
    val rest get() = when { !over -> Rest.Working; broken -> Rest.Failed; missing.isNotEmpty() -> Rest.Unapplied; else -> Rest.Nothing }
    fun preview() = Preview(session, lines.associate { it.segment to it.shown }, lines.export(Content.Source).orEmpty(), rest, missing)

    /**
     * May this draft be stored now? An open suggestion or a translation still on its way is no reason to ask. [seen] is the
     * preview the person said yes to. If a word or the state has moved since, they are asked again.
     */
    fun save(seen: Preview? = null): Saving = preview().let { now -> when {
        lines.any { it.caret?.composing != null } -> Saving.Composing
        now.rest == Rest.Nothing || now == seen -> Saving.Go(now)
        else -> Saving.Ask(now)
    } }

    fun line(segment: Int) = lines.firstOrNull { it.segment == segment }

    internal fun change(segment: Int, edit: (Line) -> Line): Transcript {
        val old = line(segment) ?: return this
        val new = edit(old)
        return if (new == old) this else copy(lines = lines.map { if (it.segment == segment) new else it })
    }

    /**
     * The whole draft. Segments cannot be protected one by one, because the second pass may cut them differently. The segment
     * that is still being spoken goes on and is protected once it closes, or at Stop. Otherwise reading an old sentence
     * would cut off the one being spoken. Writing in it protects it at once, see [Line.touch].
     */
    internal fun hold() = copy(acted = true, touched = touched || lines.isNotEmpty()).guard()
    private fun guard() = if (!touched || lines.all { it.held || !it.closed && phase != Phase.Stopped }) this else
        copy(lines = lines.map { if (it.closed || phase == Phase.Stopped) it.hold() else it })

    /**
     * May the person put this reading back on screen? The one place for this rule, for buttons and for calls that come late.
     * After a change by hand anywhere in the draft, what the machine wrote can be read and copied and is never put back, in
     * no segment, because a second pass may cut the segments differently. Earlier texts of the person can be. Nothing moves
     * while an input method is composing.
     */
    fun offers(segment: Int, version: Int): Boolean {
        val line = line(segment) ?: return false
        val reading = line.version(version) ?: return false
        if (lines.any { it.caret?.composing != null }) return false
        // Cut and Base are evidence for the comparison and no texts of their own to go back to.
        return if (lines.any { it.typed }) reading.pinned || line.roles[Role.Person] == version
        else reading.pinned || line.roles.any { it.value == version && it.key != Role.Cut && it.key != Role.Base }
    }

    internal fun use(segment: Int, version: Int) = if (!offers(segment, version)) this else
        together(segment, version).entries.fold(hold()) { now, (one, its) -> now.change(one) { it.use(its) } }

    /** The segment that was open at Stop, if there were words on screen behind the last one of its end. They begin the next segment. */
    private val parted get() = lines.lastOrNull { Role.Stop in it.roles && !it.early && it.reading(Role.Stop)!!.text.isNotBlank() }?.takeIf { line ->
        line.reading(Role.Finish)?.let { end -> difference(end.text, line.reading(Role.Stop)!!.text).any { it.kind == Kind.Append } } == true
    }.takeIf { caution.whole && phase == Phase.Stopped }

    /** What to put on screen with this reading, see [Caution.whole]. */
    private fun together(segment: Int, version: Int): Map<Int, Int> {
        val first = parted?.takeIf { segment >= it.segment && it.shown != it.roles[Role.Finish] && line(segment)?.roles?.get(Role.Finish) == version }
        return if (first == null) mapOf(segment to version) else lines.filter { it.segment >= first.segment && Role.Finish in it.roles }.associate { it.segment to it.roles.getValue(Role.Finish) }
    }

    /** If one part of an end that was cut has to wait, all of it does, and what was on screen at Stop stands there again. */
    private fun apart(): Transcript {
        val first = parted ?: return this
        val end = lines.filter { it.segment >= first.segment && Role.Finish in it.roles }
        return if (end.size < 2 || end.all { it.shown == it.roles[Role.Finish] }) this else copy(lines = lines.map { if (it in end) it.asSeen() else it })
    }

    private fun open(segment: Int, value: String, role: Role?, at: Long, time: Time?): Transcript {
        // Nothing was on screen for a segment that first appears after Stop. Its baseline is an empty reading, version 0.
        val late = phase == Phase.Stopped
        // Once somebody has done anything to the draft, even to an empty one, nothing comes in by itself after Stop. Otherwise
        // such a segment is added like speech that went on. One with a negation may turn around what the draft says, so all of
        // it goes to the comparison. Only the very first words cannot, if the draft is empty.
        // The second pass has no such right. An end that comes after it finds an empty draft and leaves it empty.
        val own = late && acted
        val away = when (role) {
            Role.Second -> own || caution.second.holds(doubts("", value, role))
            Role.Finish -> own || late && lines.isNotEmpty() && (lines.all { it.onlySecond } || caution.finish.holds(doubts("", value, role)))
            else -> false
        }
        val line = Line(segment, direction, listOfNotNull(Reading(0, "").takeIf { late || away }, Reading(1, value)), if (away) 0 else 1, issued = 1, behind = away, held = own, guarded = own,
            roles = listOfNotNull((Role.Stop to 0).takeIf { late }, role?.let { it to 1 }).toMap(), closed = role != null, time = time,
            slots = if (role == null) emptyList<Slot>().advance("", value, at, stability) else emptyList())
        return copy(lines = (lines + line).sortedBy { it.segment }).guard()
    }

    /** Words of an older take are repeated by the next snapshot or by the final, so they may be dropped. */
    fun partial(take: Int, segment: Int, value: String, at: Long): Transcript {
        val clean = value.trim().nfc()
        if (phase != Phase.Recording || take != this.take) return this
        if (line(segment) == null) return if (clean.isEmpty()) this else open(segment, clean, null, at, null)
        return change(segment) { it.partial(clean, at, stability) }
    }

    /**
     * Is there something this result belongs to? The one place for a wrong key, which leaves no trace and stands in the way of
     * nothing. The end of the live pass may bring a segment nobody saw yet, and it closes a segment once. After the second
     * pass it may still come to be compared. [stop]: the version at Stop it was made for, if the recognizer says so.
     */
    fun expects(segment: Int, role: Role, stop: Int? = null): Boolean {
        val line = line(segment)
        if (stop != null && line?.roles?.get(Role.Stop) != stop) return false
        return if (role == Role.Second) line != null else line == null || !line.closed || Role.Second in line.roles && Role.Finish !in line.roles
    }

    /** Finals are speech already spoken. They count in every phase, also after Pause and Stop. See [expects]. */
    fun machine(segment: Int, value: String, role: Role, at: Long, time: Time? = null): Transcript {
        require(role == Role.Finish || role == Role.Second)
        return if (!expects(segment, role)) this else take(segment, value, role, at, time).let { if (role == Role.Finish) it.apart() else it }
    }

    private fun take(segment: Int, value: String, role: Role, at: Long, time: Time?): Transcript {
        val clean = value.trim().nfc()
        if (line(segment) == null) return if (clean.isEmpty()) this else open(segment, clean, role, at, time)
        return change(segment) { it.machine(clean, role, at, stability, caution).let { new -> if (time == null) new else new.copy(time = time) } }.guard()
    }

    /**
     * The whole second pass at once, so that the screen changes in one frame. Only words that surely belong to a segment
     * go there. If the live pass left nothing, its pieces become segments to compare, and the draft stays empty.
     */
    fun passed(pieces: List<List<Spoken>>, at: Long): Transcript {
        val said = pieces.filter { it.isNotEmpty() }
        if (said.isEmpty()) return this
        if (lines.isEmpty()) return said.foldIndexed(this) { i, now, piece ->
            now.take(i, piece.sentence(), Role.Second, at, Time(piece.first().from, piece.last().to))
        }
        val placed = lines.filter { it.time != null && it.closed }
        if (placed.size < lines.size) return copy(loose = listOf(Suggestion(lines.map { it.segment }, said.flatten().sentence(), setOf(Doubt.Unplaced))))
        val result = align(placed.map { Span(it.segment, (it.reading(Role.Finish) ?: it.current.takeIf { r -> r.text.isNotBlank() } ?: it.reading(Role.Second) ?: it.current).text, it.time!!.from, it.time.to) }, said.flatten())
        return result.certain.entries.fold(copy(loose = result.doubtful)) { now, (segment, text) -> now.machine(segment, text, Role.Second, at) }
    }

    fun pause() = if (phase == Phase.Recording) copy(phase = Phase.Paused, take = take + 1) else this
    fun resume() = if (phase == Phase.Paused) copy(phase = Phase.Recording, take = take + 1) else this

    /** The snapshot is taken once. A second Stop must not move the baseline. */
    fun stop() = if (phase == Phase.Stopped) this else
        copy(phase = Phase.Stopped, take = take + 1, lines = lines.map { it.stopped() }).guard()

    /** The live pass is over or has [failed]. What is on screen is all there will be for open segments. */
    fun ended(at: Long, failed: Boolean = false) = if (phase != Phase.Stopped || over) this else
        copy(lines = lines.map { it.close(at, stability) }, over = true, broken = failed).guard()

    /** For the open segment and later ones. Closed segments were spoken in their own direction. */
    fun turn(to: Direction?) = if (phase == Phase.Stopped) this else
        copy(direction = to, lines = lines.map { it.turn(to) })
}

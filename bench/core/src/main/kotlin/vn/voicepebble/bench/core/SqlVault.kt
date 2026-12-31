package vn.voicepebble.bench.core

/** Pairs in the tables of [Schema]. An owner is a note id or a draft id and must exist, so nothing deleted comes back. */
class SqlVault(private val db: Db) : Vault {
    /** The draft row gets the same words in the same transaction. If they differ later, v0.1 wrote them. */
    override fun save(owner: String, lines: List<Line>) = db.transaction {
        claim(owner)
        val saved = db.rows("SELECT 1 FROM sessions WHERE owner=? AND stamp IS NOT NULL", owner) { true }.isNotEmpty()
        if (saved) return@transaction lines.forEach { fill(owner, it) }
        write(owner, lines)
        mirror(owner)
    }

    /**
     * A saved note is finished, and a first recording keeps its id when it becomes one. So a pass that ends after saving must
     * not write here again. Only a translation still on its way joins the text it belongs to.
     */
    private fun fill(note: String, line: Line) {
        db.run("UPDATE segments SET tries=? WHERE owner=? AND segment=?", line.tries, note, line.segment)
        line.current.target?.let { db.run("UPDATE readings SET target=?,flags=? WHERE owner=? AND segment=? AND text=? AND target IS NULL", it.text, origin(it), note, line.segment, line.text) }
    }

    private fun mirror(draft: String) {
        val body = load(draft).body()
        db.run("UPDATE drafts SET body=? WHERE id=? AND body IS NOT ?", body, draft, body)
    }

    private fun write(owner: String, lines: List<Line>) {
        for (line in lines) {
            db.run("INSERT OR REPLACE INTO segments VALUES(?,?,?,?,?,?,?,?,?,?,?)", owner, line.segment, line.direction?.code,
                line.shown, line.issued, line.flags(), line.tries, line.previous?.text, pack(line.heard), line.time?.from, line.time?.to)
            db.run("DELETE FROM readings WHERE owner=? AND segment=?", owner, line.segment)
            for (reading in line.readings) {
                val roles = line.roles.entries.filter { it.value == reading.version }.sumOf { it.key.bit }
                db.run("INSERT INTO readings VALUES(?,?,?,?,?,?,?)", owner, line.segment, reading.version, reading.text,
                    roles, bit(PINNED, reading.pinned) or origin(reading.target), reading.target?.text)
            }
        }
    }

    private fun claim(owner: String) {
        val known = db.rows("SELECT 1 FROM notes WHERE id=? UNION ALL SELECT 1 FROM drafts WHERE id=?", owner, owner) { it.long(0) }
        check(known.isNotEmpty()) { "no such note or draft" }
        db.run("INSERT OR IGNORE INTO sessions VALUES(?,NULL)", owner)
    }

    override fun load(owner: String): List<Line> {
        val readings = db.rows("SELECT segment,version,text,roles,flags,target FROM readings WHERE owner=? ORDER BY segment,version", owner) {
            val flags = it.long(4)
            Stored(it.long(0).toInt(), it.long(3).toInt(), Reading(it.long(1).toInt(), it.text(2)!!, target(it.text(5), flags), flags has PINNED))
        }.groupBy { it.segment }
        return db.rows("SELECT segment,direction,shown,issued,flags,tries,previous,heard,starts,ends FROM segments WHERE owner=? ORDER BY segment", owner) {
            val segment = it.long(0).toInt()
            val flags = it.long(4)
            val stored = readings[segment].orEmpty()
            Line(segment, Direction.of(it.text(1)), stored.map { s -> s.reading }, it.long(2).toInt(), it.long(3).toInt(),
                roles = Role.entries.mapNotNull { role ->
                    stored.firstOrNull { s -> s.roles and role.bit != 0 }?.let { s -> role to s.reading.version }
                }.toMap(),
                closed = flags has CLOSED, early = flags has EARLY, held = flags has HELD, guarded = flags has GUARDED, typed = flags has TYPED, behind = flags has BEHIND, unfinished = flags has UNFINISHED,
                author = author(flags has PERSON),
                previous = it.text(6)?.let { text -> Target(text, author(flags has PREVIOUS_PERSON)) }, tries = it.long(5).toInt(),
                heard = unpack(it.text(7)), time = if (it.text(8) == null) null else Time(it.long(8), it.long(9)))
        }
    }

    /** Translations of sentences that v0.1 changed, by item. Shown apart, until the person deletes them or the note. */
    fun former(owner: String): Map<Int, Former> = db.rows("SELECT item,direction,target,flags FROM former WHERE owner=? ORDER BY item", owner) {
        it.long(0).toInt() to Former(Direction.of(it.text(1)), target(it.text(2), it.long(3))!!, it.long(3) has UNSURE)
    }.toMap()

    fun forget(owner: String, item: Int) {
        db.run("DELETE FROM former WHERE owner=? AND item=?", owner, item)
        Schema.scrub(db)
    }

    override fun drop(owner: String) {
        db.run("DELETE FROM sessions WHERE owner=?", owner)
        Schema.scrub(db)
    }

    /**
     * Part of the transaction that saves draft [from] as note [to], after the note is written and before the draft is
     * deleted. [stamp] is notes.stamp. [Schema.scrub] has to follow that transaction.
     */
    fun keep(from: String, to: String, stamp: Long) = db.transaction {
        if (from != to) copy(from, to)
        settle(to, stamp)
    }

    /** A note keeps the chosen text and its translation and nothing else that was heard. */
    private fun settle(note: String, stamp: Long) {
        db.run("DELETE FROM readings WHERE owner=? AND version<>(SELECT shown FROM segments s WHERE s.owner=readings.owner AND s.segment=readings.segment)", note)
        db.run("UPDATE readings SET roles=0,flags=flags&${TARGET_PERSON or TARGET_MACHINE} WHERE owner=?", note)
        db.run("UPDATE segments SET issued=shown,flags=flags&${CLOSED or PERSON},previous=NULL,heard=NULL,starts=NULL,ends=NULL WHERE owner=?", note)
        db.run("UPDATE sessions SET stamp=? WHERE owner=?", stamp, note)
    }

    /** Pairs of note [from] for the draft [to] that edits it. */
    fun copy(from: String, to: String) = db.transaction {
        db.run("DELETE FROM sessions WHERE owner=?", to)
        db.run("INSERT INTO sessions SELECT ?,NULL FROM sessions WHERE owner=?", to, from)
        db.run("INSERT INTO segments SELECT ?,segment,direction,shown,issued,flags,tries,previous,heard,starts,ends FROM segments WHERE owner=?", to, from)
        db.run("INSERT INTO readings SELECT ?,segment,version,text,roles,flags,target FROM readings WHERE owner=?", to, from)
        db.run("INSERT INTO former SELECT ?,item,direction,target,flags FROM former WHERE owner=?", to, from)
        mirror(to)
    }

    /**
     * On every start, before anything is shown or translated. Removes pairs without an owner and settles notes and drafts
     * that v0.1 wrote meanwhile. All of it is one transaction: a translation goes only if what replaces it is stored.
     * Returns how many notes and drafts say something else now.
     */
    fun sweep(): Int = db.transaction {
        db.run("DELETE FROM sessions WHERE NOT EXISTS(SELECT 1 FROM notes WHERE id=owner) AND NOT EXISTS(SELECT 1 FROM drafts WHERE id=owner)")
        val notes = db.rows("SELECT id,body,n.stamp FROM notes n JOIN sessions s ON s.owner=n.id WHERE s.stamp IS NOT n.stamp") {
            Triple(it.text(0)!!, it.text(1).orEmpty(), it.long(2) as Long?)
        }
        val drafts = db.rows("SELECT id,body FROM drafts JOIN sessions ON owner=id WHERE NOT EXISTS(SELECT 1 FROM notes n WHERE n.id=owner)") {
            Triple(it.text(0)!!, it.text(1).orEmpty(), null)
        }
        (notes + drafts).count { (id, body, stamp) ->
            val changed = follow(id, body, held = stamp == null)
            if (stamp != null) settle(id, stamp)
            changed
        }
    }.also { Schema.scrub(db) }

    /** See [rejoin]. A draft is protected afterwards, so that nothing the machine still finds replaces what v0.1 wrote. */
    private fun follow(owner: String, body: String, held: Boolean): Boolean {
        val old = load(owner)
        if (old.body() == body || body.isBlank() && old.body().isEmpty()) return false
        val new = rejoin(old, body)
        db.run("DELETE FROM segments WHERE owner=?", owner)
        db.run("DELETE FROM readings WHERE owner=?", owner)
        write(owner, new.lines.map { it.copy(held = held) })
        val known = former(owner)
        var item = known.keys.maxOrNull() ?: -1
        for (one in new.former - known.values.toSet()) db.run("INSERT INTO former VALUES(?,?,?,?,?)", owner, ++item, one.direction?.code,
            one.target.text, origin(one.target) or bit(UNSURE, one.unsure))
        if (new.lines.isEmpty() && item < 0) db.run("DELETE FROM sessions WHERE owner=?", owner)
        return true
    }

    // A heard word has no line break or tab of its own, see words().
    private fun pack(heard: List<Net>) = if (heard.isEmpty()) null else
        heard.joinToString("\n") { "${if (it.kind == Kind.Tone) "T" else "W"}\t${it.at}\t${it.size}\t${it.before}" }
    private fun unpack(text: String?) = text?.split("\n").orEmpty().map {
        val (kind, at, size, before) = it.split("\t", limit = 4)
        Net(if (kind == "T") Kind.Tone else Kind.Word, before, at.toInt(), size.toInt())
    }

    private class Stored(val segment: Int, val roles: Int, val reading: Reading)
    private infix fun Long.has(flag: Int) = this and flag.toLong() != 0L
    private fun bit(flag: Int, on: Boolean) = if (on) flag else 0
    private fun author(person: Boolean) = if (person) Author.Person else Author.Machine
    private fun origin(target: Target?) = when (target?.author) {
        Author.Person -> TARGET_PERSON
        Author.Machine -> TARGET_MACHINE
        else -> 0
    }
    private fun target(text: String?, flags: Long) = text?.let {
        Target(it, if (flags has TARGET_PERSON) Author.Person else if (flags has TARGET_MACHINE) Author.Machine else Author.Unknown)
    }
    private fun Line.flags() = bit(CLOSED, closed) or bit(EARLY, early) or bit(HELD, held) or bit(GUARDED, guarded) or bit(TYPED, typed) or bit(BEHIND, behind) or bit(UNFINISHED, unfinished) or
        bit(PERSON, author == Author.Person) or bit(PREVIOUS_PERSON, previous?.author == Author.Person)

    private companion object {
        const val CLOSED = 1
        const val EARLY = 2
        const val HELD = 4
        const val PERSON = 8
        const val PREVIOUS_PERSON = 16
        const val GUARDED = 32
        const val TYPED = 64
        const val BEHIND = 128
        const val UNFINISHED = 256
        const val PINNED = 1
        const val TARGET_PERSON = 2
        const val TARGET_MACHINE = 4
        const val UNSURE = 8
    }
}

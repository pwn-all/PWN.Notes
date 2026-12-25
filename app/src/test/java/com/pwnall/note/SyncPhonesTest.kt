package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Два и три телефона с неверными часами правят и сверяют одни и те же заметки. Пакет, оба плана и запись — теми же
 * функциями, что и в приложении ([planSend], [planApply], [publishedTo], [laidOver]); на устройстве остаётся одна база.
 *
 * Зёрна можно менять. У двух телефонов правило держится на любых; у трёх на тысячи прогонов приходятся единицы, где на
 * двух сделали одно и то же (закрепили), и для третьего эти две правки — одна: заменённый текст тогда — в истории.
 */
class SyncPhonesTest {

    /**
     * Заметка, номера правок, которыми она получена, и всех, что были до них: [Note.past] помнит лишь часть, а сверяем
     * мы с правдой. Одинаковый текст, набранный на двух телефонах, — две правки, пока телефоны не сверились. [texts] —
     * все тексты по дороге к этому, вместе с ним, [salts] — и соли.
     */
    private class Held(val note: Note, val edits: Set<Int>, val made: Set<Int>, val texts: Set<String>, val salts: Set<String>) {
        val text get() = text(note)
    }

    private var edits = 0

    private inner class Phone(val name: String, var clock: Long) {
        val notes = mutableMapOf<String, Held>()
        val history = mutableMapOf<String, MutableSet<String>>()

        val live get() = notes.values.map { it.note }.filter { it.deletedAt == 0L }

        /** Правка этого телефона — как в [Db.write]. */
        fun write(id: String, revision: Boolean = false, edit: (Note) -> Note) {
            val old = notes.getValue(id)
            val next = edit(old.note).laidOver(old.note, foreign = false)
            if (old.note.keptUnder(next, old.note.updatedAt, revision)) keep(old.note)
            notes[id] = if (next.hashed() == old.note.hashed()) Held(next, old.edits, old.made, old.texts, old.salts)
            else Held(next, setOf(++edits), old.made + old.edits, old.texts + text(next), old.salts + next.salt)
        }

        fun keep(note: Note) {
            history.getOrPut(note.id) { mutableSetOf() } += note.title + note.body
        }

        /** [Db.publish]: до описи другого телефона или с ней. */
        fun publish(theirs: SyncManifest? = null) = live.forEach { note ->
            val entry = theirs?.entries?.find { it.id == note.id }
            notes[note.id] = notes.getValue(note.id).run { Held(note.publishedTo(entry).laidOver(note, foreign = true), edits, made, texts, salts) }
        }
    }

    private val key = newSessionKeys().public

    /** Один проход: [from] отдаёт, [to] принимает в режиме по умолчанию. */
    private fun sync(from: Phone, to: Phone) {
        to.publish()
        val manifest = manifestOf(to.live, to.name, key, emptyList())
        from.publish(manifest)
        val sent = planSend(from.live, manifest, emptyMap())
        // Обе стороны увидели, что заметка на них одна: две одинаковые правки дальше — одна.
        for (id in from.live.map { it.id }.filter { it in to.notes && it !in sent.notes.map(Note::id) }) {
            val same = from.notes.getValue(id).edits + to.notes.getValue(id).edits
            listOf(from, to).forEach { it.notes[id] = it.notes.getValue(id).run { Held(note, same, made, texts, salts) } }
        }
        val received = readPackage(packageOf(sent.notes, from.name, emptyList()) { error(it) })!!
        assertTrue(verifyPackage(received))
        val plan = planApply(to.live, received.payload, MergeMode.NEWER) { it }
        val seen = plan.replaced.associateBy { it.id }
        for (note in plan.writes) {
            val old = to.notes[note.id]
            // Строка, которой план не видел (она в корзине), остаётся как есть — как в [NotesVm.applySync].
            if (old?.note != seen[note.id]) continue
            val theirs = from.notes.getValue(note.id)
            if (old != null) accept(old, theirs, note, plan, to)
            to.notes[note.id] = Held(
                note.laidOver(old?.note, foreign = true), theirs.edits,
                old?.run { made + edits }.orEmpty() + theirs.made,
                old?.texts.orEmpty() + theirs.texts, old?.salts.orEmpty() + theirs.salts,
            )
        }
    }

    /** Чем решение приёмки не вправе быть. */
    private fun accept(old: Held, theirs: Held, note: Note, plan: ApplyPlan, to: Phone) {
        val aware = old.edits.any { it in theirs.made }
        assertFalse(
            "правку сменил текст, из которого она сделана: ${old.note} ← $note",
            old.made.containsAll(theirs.edits) && !aware,
        )
        // Тот же пароль, что снят там, мог уцелеть здесь под другой меткой: снял его человек, а не синхронизация.
        assertFalse("защиту никто не снимал: ${old.note} ← $note", old.note.encrypted && !note.encrypted && old.note.salt !in theirs.salts)
        val kept = when {
            old.note.encrypted && !note.encrypted -> false
            !old.note.encrypted && note.encrypted -> note.id in plan.unseen
            else -> old.note.keptUnder(note, seen = null, revision = true)
        }
        if (kept) to.keep(old.note)
        // Текст, которого там не знали, остаётся в истории.
        if (!aware && old.text !in theirs.texts) {
            assertTrue("текст пропал: ${old.note} ← $note", old.note.title + old.note.body in to.history[note.id].orEmpty())
        }
    }

    private fun agree(a: Phone, b: Phone) {
        for (id in a.live.map { it.id } intersect b.live.map { it.id }.toSet()) {
            assertEquals(a.notes.getValue(id).note.hashed(), b.notes.getValue(id).note.hashed())
        }
    }

    /** Насколько врут часы: отстали, спешат на минуты, на годы. */
    private val offsets = listOf(-400 * DAY, -HOUR, -5 * MINUTE, 0, 0, 5 * MINUTE, HOUR, 30 * HOUR, 5 * 365 * DAY)

    private fun Random.act(phone: Phone, now: Long, step: Int) {
        val note = phone.notes.values.map { it.note }.sortedBy { it.id }.random(this)
        val at = now + phone.clock
        when (nextInt(12)) {
            // Правка текста; иногда — возврат того, что уже было: из истории или набранного заново.
            0, 1, 2, 3 -> phone.write(note.id, revision = nextBoolean()) {
                val text = if (nextInt(4) == 0) "было" else "правка $step с ${phone.name}"
                it.copy(body = if (it.encrypted) "${it.salt}/$text" else "[$text", updatedAt = at)
            }
            // Напоминание и фон не сверяются, но редактор пишет их со своим временем.
            4, 5 -> phone.write(note.id) { it.copy(remindAt = at + step, bgColour = step, updatedAt = at) }
            6 -> phone.write(note.id) { it.copy(favorite = !it.favorite) }
            7 -> phone.write(note.id) { it.copy(pinned = !it.pinned) }
            // Поставить, сменить или снять пароль.
            8, 9 -> phone.write(note.id, revision = !note.encrypted) {
                val text = text(it)
                val salt = "соль $step с ${phone.name}"
                if (it.encrypted && nextInt(3) > 0) it.copy(encrypted = false, salt = "", body = "[$text", updatedAt = at)
                else it.copy(encrypted = true, salt = salt, body = "$salt/$text", updatedAt = at)
            }
            10 -> phone.write(note.id) { it.copy(deletedAt = if (it.deletedAt == 0L) at else 0) }
            // Часы перевели.
            else -> phone.clock = offsets.random(this)
        }
    }

    private fun run(seed: Int, count: Int) = with(Random(seed)) {
        val phones = List(count) { Phone("телефон $it", offsets.random(this)) }
        var now = NOW
        // Осталось от 4.0.4: текст один, а даты разные.
        repeat(3) { n ->
            val note = Note(id = "n$n", title = "Заметка $n", body = "[было")
            phones.forEach { it.notes[note.id] = Held(note.copy(updatedAt = now - nextLong(DAY) + offsets.random(this)), setOf(0), emptySet(), setOf(text(note)), emptySet()) }
        }
        repeat(STEPS) { step ->
            now += nextLong(1, if (nextInt(3) == 0) HOUR else MINUTE)
            if (nextInt(5) > 0) {
                act(phones.random(this), now, step)
            } else {
                val (a, b) = phones.shuffled(this)
                sync(a, b)
                if (nextBoolean()) {
                    sync(b, a)
                    agree(a, b)
                }
            }
        }
        // По кругу и обратно: дальше все заметки, живые у всех, одинаковы у всех.
        repeat(2) { for (i in phones.indices) for (j in 0 until i) { sync(phones[i], phones[j]); sync(phones[j], phones[i]) } }
        for (a in phones) for (b in phones) agree(a, b)
    }

    @Test
    fun `телефоны с неверными часами сходятся, и ни правка, ни защита не пропадает`() {
        for (count in 2..3) for (seed in 0 until 400) {
            try {
                run(seed, count)
            } catch (e: AssertionError) {
                throw AssertionError("телефонов $count, зерно $seed: ${e.message}", e)
            }
        }
    }

    private companion object {
        /** Текст под любой защитой: здесь она лишь подписана солью впереди. */
        fun text(note: Note) = note.body.substringAfter('/').removePrefix("[")

        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR
        const val NOW = 1_800_000_000_000L
        const val STEPS = 80
    }
}

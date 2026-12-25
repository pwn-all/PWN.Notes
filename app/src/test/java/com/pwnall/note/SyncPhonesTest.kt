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
 * Ключ защищённого тела подписан впереди ([seal]) и к соли не привязан: перевод соли его не меняет. Прочесть тело можно
 * только паролем самой заметки, и версию в её истории — тоже: своей соли у версии нет.
 *
 * Зёрна можно менять. У трёх телефонов на тысячи прогонов бывают единицы, где на двух сделали одно и то же (закрепили), и
 * для третьего эти две правки — одна: заменённый текст тогда — в истории.
 */
class SyncPhonesTest {

    /**
     * Заметка с её ключом ("" — открытая), номера правок, которыми она получена, и всех, что были до них: [Note.past] помнит лишь часть, а сверяем
     * мы с правдой. Одинаковый текст, набранный на двух телефонах, — две правки, пока телефоны не сверились. [texts] —
     * все тексты по дороге к этому, вместе с ним, [keys] — и ключи.
     */
    private data class Held(val note: Note, val key: String, val edits: Set<Int>, val made: Set<Int>, val texts: Set<String>, val keys: Set<String>) {
        val text get() = text(note.body)
    }

    private var edits = 0

    private fun seal(key: String, text: String) = "$key#${++edits}/$text"

    private inner class Phone(val name: String, var clock: Long) {
        val notes = mutableMapOf<String, Held>()

        /** Тела версий. */
        val history = mutableMapOf<String, Set<String>>()

        val live get() = notes.values.map { it.note }.filter { it.deletedAt == 0L }

        /** Правка этого телефона — как в [Db.write]; история переходит под ключ [key], как в [NotesVm.rekey]. */
        fun write(id: String, revision: Boolean = false, key: String = notes.getValue(id).key, edit: (Note) -> Note) {
            val old = notes.getValue(id)
            val next = edit(old.note).laidOver(old.note, foreign = false)
            if (old.note.keptUnder(next, old.note.updatedAt, revision)) keep(old.note)
            // Открытая версия защищённой заметки закрывается при первом же её открытии ([NotesVm.seal]).
            history[id] = history[id].orEmpty().map {
                if (!opens(it, old.key) || it.startsWith(if (key == "") "[" else "$key#")) it
                else if (key == "") "[${text(it)}" else seal(key, text(it))
            }.toSet()
            notes[id] = if (next.hashed() == old.note.hashed()) old.copy(note = next)
            else Held(next, key, setOf(++edits), old.made + old.edits, old.texts + text(next.body), old.keys + key)
        }

        fun keep(note: Note) {
            history[note.id] = history[note.id].orEmpty() + note.body
        }

        /** Тексты заметки и её истории, которые открывает нынешний пароль. */
        fun readable(id: String): Set<String> = notes[id]?.let { held ->
            assertTrue("заметка не под своим ключом: ${held.note}", opens(held.note.body, held.key))
            (history[id].orEmpty() + held.note.body).filter { opens(it, held.key) }.map(::text).toSet()
        }.orEmpty()

        /** [Db.publish]: до описи другого телефона или с ней. */
        fun publish(theirs: SyncManifest? = null) = live.forEach { note ->
            val entry = theirs?.entries?.find { it.id == note.id }
            notes[note.id] = notes.getValue(note.id).run { copy(note = note.publishedTo(entry).laidOver(note, foreign = true)) }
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
            listOf(from, to).forEach { it.notes[id] = it.notes.getValue(id).copy(edits = same) }
        }
        val received = readPackage(packageOf(sent.notes, from.name, emptyList()) { error(it) })!!
        assertTrue(verifyPackage(received))
        val plan = planApply(to.live, received.payload, MergeMode.NEWER) { it }
        val seen = plan.replaced.associateBy { it.id }
        // Наша версия отдельной заметкой — та же версия под другим id.
        val own = plan.aside.entries.associate { (id, own) -> own to to.notes.getValue(id) } - (plan.added + plan.updated).map { it.id }.toSet()
        for (note in plan.writes) {
            val old = to.notes[note.id]
            // Строка, которой план не видел (она в корзине), остаётся как есть — как в [NotesVm.applySync].
            if (old?.note != seen[note.id]) continue
            val ours = own[note.id]
            if (ours != null) {
                to.notes[note.id] = ours.copy(note = note.laidOver(null, foreign = true))
                continue
            }
            val theirs = from.notes.getValue(note.id)
            if (old != null) accept(old, theirs, note, plan, to)
            to.notes[note.id] = Held(
                note.laidOver(old?.note, foreign = true), theirs.key, theirs.edits,
                old?.run { made + edits }.orEmpty() + theirs.made,
                old?.texts.orEmpty() + theirs.texts, old?.keys.orEmpty() + theirs.keys,
            )
        }
        owed.forEach { (id, texts) ->
            // Бывает, что такая заметка уже есть — с другого телефона, и там её правили дальше. Заведённая здесь открывает всё сама.
            val aside = plan.aside[id].orEmpty()
            val left = to.readable(id) + to.readable(aside) + to.notes[aside]?.texts?.takeIf { aside !in own }.orEmpty()
            assertTrue("не открыть ${texts - left}: ${plan.replaced.find { it.id == id }} ← ${to.notes[id]?.note}", left.containsAll(texts))
        }
        owed.clear()
    }

    /** Что после приёмки обязано открываться паролем, который для этого текста был верным: id заметки → тексты. */
    private val owed = mutableMapOf<String, Set<String>>()

    /** Чем решение приёмки не вправе быть. */
    private fun accept(old: Held, theirs: Held, note: Note, plan: ApplyPlan, to: Phone) {
        val aware = old.edits.any { it in theirs.made }
        assertFalse(
            "правку сменил текст, из которого она сделана: ${old.note} ← $note",
            old.made.containsAll(theirs.edits) && !aware,
        )
        // Тот же пароль, что снят там, мог уцелеть здесь под другой меткой: снял его человек, а не синхронизация.
        assertFalse("защиту никто не снимал: ${old.note} ← $note", old.note.encrypted && !note.encrypted && old.key !in theirs.keys)
        // Текст, которого там не знали, открывается и дальше, а у защищённой заметки — и всё, что открывалось в её истории.
        if (!aware && old.text !in theirs.texts) owed[note.id] = if (old.note.encrypted) to.readable(note.id) else setOf(old.text)
        val aside = plan.aside[note.id]
        when {
            aside != null -> to.history[aside] = to.history[aside].orEmpty() + to.history.remove(note.id).orEmpty()
            !old.note.encrypted && note.encrypted -> {
                to.history[note.id] = to.history[note.id].orEmpty().filterNot { it.startsWith("[") }.toSet()
                if (note.id in plan.unseen) to.keep(old.note)
            }
            old.note.encrypted == note.encrypted && old.note.keptUnder(note, seen = null, revision = true) -> to.keep(old.note)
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
        val key = phone.notes.getValue(note.id).key
        val at = now + phone.clock
        when (nextInt(13)) {
            // Правка текста; иногда — возврат того, что уже было: из истории или набранного заново.
            0, 1, 2, 3 -> phone.write(note.id, revision = nextBoolean()) {
                val text = if (nextInt(4) == 0) "было" else "правка $step с ${phone.name}"
                it.copy(body = if (it.encrypted) seal(key, text) else "[$text", updatedAt = at)
            }
            // Напоминание и фон не сверяются, но редактор пишет их со своим временем.
            4, 5 -> phone.write(note.id) { it.copy(remindAt = at + step, bgColour = step, updatedAt = at) }
            6 -> phone.write(note.id) { it.copy(favorite = !it.favorite) }
            7 -> phone.write(note.id) { it.copy(pinned = !it.pinned) }
            // Поставить, сменить или снять пароль.
            8, 9 -> {
                val next = if (note.encrypted && nextInt(3) > 0) "" else "ключ $step с ${phone.name}"
                phone.write(note.id, revision = true, key = next) {
                    if (next == "") it.copy(encrypted = false, salt = "", body = "[${text(it.body)}", updatedAt = at)
                    else it.copy(encrypted = true, salt = "соль $step", body = seal(next, text(it.body)), updatedAt = at)
                }
            }
            // Соль перевели на новый формат: ключ и тело прежние ([NotesVm.upgradeSalt]).
            12 -> phone.write(note.id) { if (it.encrypted) it.copy(salt = "конверт $step") else it }
            10 -> phone.write(note.id) { it.copy(deletedAt = if (it.deletedAt == 0L) at else 0) }
            // Часы перевели.
            else -> phone.clock = offsets.random(this)
        }
    }

    private fun run(seed: Int, count: Int) = with(Random(seed)) {
        val phones = List(count) { Phone("телефон $it", offsets.random(this)) }
        var now = NOW
        edits = 0
        owed.clear()
        // Осталось от 4.0.4: текст один, а даты разные.
        repeat(3) { n ->
            val note = Note(id = "n$n", title = "Заметка $n", body = "[было")
            phones.forEach { it.notes[note.id] = Held(note.copy(updatedAt = now - nextLong(DAY) + offsets.random(this)), "", setOf(0), emptySet(), setOf(text(note.body)), emptySet()) }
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
        fun round() { for (i in phones.indices) for (j in 0 until i) { sync(phones[i], phones[j]); sync(phones[j], phones[i]) } }
        repeat(2) { round() }
        for (a in phones) for (b in phones) {
            agree(a, b)
            assertTrue("доехали не все", b.notes.keys.containsAll(a.live.map { it.id }))
        }
        // Сошлись — и больше ничего не меняется: заметка, которой осталась наша версия, приезжает один раз.
        fun settled() = phones.map { phone -> phone.notes.mapValues { it.value.note.hashed() } }
        val before = settled()
        round()
        assertEquals(before, settled())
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
        /** Что набрано в теле — для сверки с правдой; телефону его открывает только ключ ([opens]). */
        fun text(body: String) = body.substringAfter('/').removePrefix("[")

        fun opens(body: String, key: String) = body.startsWith("[") || key != "" && body.startsWith("$key#")

        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR
        const val NOW = 1_800_000_000_000L
        const val STEPS = 80
    }
}

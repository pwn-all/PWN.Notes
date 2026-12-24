package com.pwnall.note

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Заметки, чьё напоминание сработало, — наверху списка ([Alert]). Откуда флажок берётся: будильник открытого
 * пространства, открытие пространства после пропущенного, обход пространства без фоновых напоминаний, вход в
 * геозону, карточка, оставшаяся в шторке, касание уведомления. Что его снимает: открытая заметка и корзина. Где он
 * живёт: в записи самой заметки, внутри своего пространства. Без интерфейса — приёмники, вьюмодель и база.
 */
@RunWith(AndroidJUnit4::class)
class AttentionDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** После переоткрытия база другая: только через геттер. */
    private val db get() = Vault.db()

    @Before fun clean() = runBlocking {
        TestVault.ensure(context)
        db.clearAllTables()
        assertTrue(Vault.current!!.persist.flush())
    }

    @After fun restore() {
        TestVault.ensure(context)
    }

    @Test fun alarm_of_the_open_space_raises_its_note_and_the_flag_survives_reopening() = runBlocking {
        val session = Vault.current!!
        val id = newId("time")
        val token = session.token(id)
        val tokens = tokensOf(session, id)
        val at = System.currentTimeMillis() + 600_000
        try {
            db.notes().put(Note(id = id, title = "Call", remindAt = at))
            Remind.fire(context, token, now = at)
            assertEquals(0L, db.note(id)!!.remindAt)
            // Флажок — на время, на которое стояло напоминание: по нему порядок наверху списка.
            assertEquals(Alert(id, at, place = false), db.alerts().of(id))
            // Карточку — прочь: оставшуюся в шторке открытие подняло бы флажком само (Remind.noticed), и он пережил
            // бы закрытие и без записи.
            notifications.cancel(token.hashCode())
            assertTrue(eventually { !shown(token) })
            assertTrue(session.persist.flush())
            TestVault.reopen(context)
            assertEquals(Alert(id, at, place = false), db.alerts().of(id))
            // Лежит он в записи самой заметки, под ключами пространства.
            val stored = Vault.current!!.space.get(Records.note(id))!!.decodeToString()
            val record = json.decodeFromString<NoteRecord>(stored)
            assertEquals(at, record.alertAt)
            assertFalse(record.alertPlace)
        } finally {
            cleanUp(listOf(id), tokens)
        }
    }

    @Test fun reminder_missed_while_closed_raises_its_note_when_a_background_space_opens() = runBlocking {
        val session = Vault.current!!
        val id = newId("missed")
        val tokens = tokensOf(session, id)
        val at = System.currentTimeMillis() - 60_000
        // Пространство нулевого уровня напоминает при закрытом приложении — по умолчанию.
        session.prefs["background_reminders"] = null
        try {
            db.notes().put(Note(id = id, title = "Missed", remindAt = at))
            assertTrue(session.persist.flush())
            TestVault.reopen(context)
            // Карточка — дело будильника или загрузки (Remind.fire, Remind.restoreAll), а была она или нет, открытие
            // ставит отметку и флажок (Remind.sync → Db.fired).
            assertEquals(0L, db.note(id)!!.remindAt)
            assertEquals(Alert(id, at, place = false), db.alerts().of(id))
        } finally {
            Vault.current?.prefs?.set("background_reminders", null)
            cleanUp(listOf(id), tokens)
        }
    }

    @Test fun due_reminder_of_a_space_without_background_reminders_raises_its_note() = runBlocking {
        val session = Vault.current!!
        val id = newId("due")
        val tokens = tokensOf(session, id)
        val at = System.currentTimeMillis() - 60_000
        session.prefs["background_reminders"] = "false"
        try {
            db.notes().put(Note(id = id, title = "Due", remindAt = at))
            // Будильника у такого пространства нет: напоминание показывает обход, пока пространство открыто. Обход
            // сеанса (Remind.watch) может успеть первым — итог тот же.
            Remind.fireDue(context, Vault.current!!)
            assertEquals(0L, db.note(id)!!.remindAt)
            assertEquals(Alert(id, at, place = false), db.alerts().of(id))
        } finally {
            Vault.current?.prefs?.set("background_reminders", null)
            cleanUp(listOf(id), tokens)
        }
    }

    @Test fun rescheduled_reminder_is_neither_marked_nor_raised() = runBlocking {
        val id = newId("moved")
        val old = System.currentTimeMillis() + 600_000
        val moved = old + 3_600_000
        // Будильник принёс прежнее время, а напоминание тем временем переставили: оно ещё не сработало.
        db.notes().put(Note(id = id, title = "Moved", remindAt = moved))
        db.fired(id, old)
        assertNull(db.alerts().of(id))
        assertEquals(moved, db.note(id)!!.remindAt)
        // Своё время — и отметка, и флажок.
        db.fired(id, moved)
        assertEquals(0L, db.note(id)!!.remindAt)
        assertEquals(Alert(id, moved, place = false), db.alerts().of(id))
    }

    /** Будильник уже летел, а напоминание переставили: заметку он не показывает и новое время не снимает. */
    @Test fun late_alarm_does_not_consume_a_rescheduled_reminder() = runBlocking {
        val session = Vault.current!!
        val id = newId("late")
        val token = session.token(id)
        val tomorrow = System.currentTimeMillis() + 86_400_000
        try {
            db.notes().put(Note(id = id, title = "Moved", remindAt = tomorrow))
            assertTrue(Alarms.put(context, Alarms.Entry(token, at = tomorrow)))
            Remind.fire(context, token)
            assertEquals(tomorrow, db.note(id)!!.remindAt)
            assertNull(db.alerts().of(id))
            assertEquals(tomorrow, Alarms.get(context, token)?.at)
        } finally {
            cleanUp(listOf(id), tokensOf(session, id))
        }
    }

    @Test fun entering_a_place_raises_its_note_and_keeps_the_reminder() = runBlocking {
        val session = Vault.current!!
        val shop = newId("shop")
        val removed = newId("removed")
        val trashed = newId("trashed")
        val tokens = tokensOf(session, shop, removed, trashed)
        val spot = Note(placeLat = 1.0, placeLon = 2.0, placeRadius = 150f)
        try {
            db.notes().put(spot.copy(id = shop, title = "Shop"))
            // Напоминание по месту сняли, а геозона его пережила; заметку с местом выбросили в корзину.
            db.notes().put(Note(id = removed, title = "Removed"))
            db.notes().put(spot.copy(id = trashed, title = "Trashed", deletedAt = System.currentTimeMillis()))
            for (id in listOf(shop, removed)) {
                val entry = Alarms.Entry(session.placeToken(id), lat = 1.0, lon = 2.0, radius = 150f)
                assertTrue(Alarms.put(context, entry))
            }
            val before = System.currentTimeMillis()
            // Разрешение на местоположение не нужно: вход в зону — сразу в приёмник.
            Place.entered(context, session.placeToken(shop))
            val alert = db.alerts().of(shop)
            assertNotNull(alert)
            assertTrue(alert!!.place)
            assertTrue(alert.at >= before)
            // Напоминание по месту нужно каждый раз: срабатывание его не снимает — ни с заметки, ни из очереди.
            assertEquals(150f, db.note(shop)!!.placeRadius, 0f)
            assertNotNull(Alarms.get(context, session.placeToken(shop)))
            // Геозона, пережившая своё напоминание, флажка не ставит и снимается.
            Place.entered(context, session.placeToken(removed))
            Place.entered(context, session.placeToken(trashed))
            assertNull(db.alerts().of(removed))
            assertNull(db.alerts().of(trashed))
            assertNull(Alarms.get(context, session.placeToken(removed)))
        } finally {
            cleanUp(listOf(shop, removed, trashed), tokens)
        }
    }

    @Test fun opening_or_trashing_the_note_drops_the_flag_and_a_card_tap_raises_it() = runBlocking {
        allowNotifications()
        val session = Vault.current!!
        val seen = newId("seen")
        val trashed = newId("trashed")
        val tapped = newId("tapped")
        val tokens = tokensOf(session, seen, trashed, tapped)
        val vm = NotesVm(app).also { it.startup.join() }
        try {
            listOf(seen, trashed, tapped).forEach { db.notes().put(Note(id = it, title = it)) }
            db.alerts().put(Alert(seen, 1_000, place = false))
            db.alerts().put(Alert(trashed, 2_000, place = true))
            assertTrue(session.persist.flush())

            // Касание карточки напоминания: заметка — наверх списка.
            vm.attend(tapped, place = true)
            assertTrue(eventually { db.alerts().of(tapped)?.place == true })

            // Заметку в корзине наверху списка уже никто не ждёт.
            vm.delete(db.note(trashed)!!).join()
            assertNull(db.alerts().of(trashed))

            // Заметку открыли — редактор наверху стопки: флажок снят, карточка из шторки убрана. Карточку сначала
            // дожидаемся, чтобы снятие не обогнало показ. Без композиции snapshotFlow узнаёт о записи в стопку только
            // из уведомления о применении снимка — в приложении его посылает сам Compose.
            val card = session.token(seen)
            Remind.show(context, card, null)
            eventually { shown(card) }
            // Увиденной заметка становится, только пока окно на экране: в свёрнутом приложении флажок ждёт.
            vm.stack.value = listOf(Screen.Notes, Screen.Editor(seen, null))
            Snapshot.sendApplyNotifications()
            delay(500)
            assertNotNull("заметку в свёрнутом приложении сочли увиденной", db.alerts().of(seen))
            Remind.windowShown(true)
            try {
                assertTrue(eventually { db.alerts().of(seen) == null })
                assertTrue(eventually { !shown(card) })
                // И флажок, поставленный, пока она на экране, — тоже снимается: человек её как раз читает.
                db.alerts().put(Alert(seen, 3_000, place = true))
                assertTrue(eventually { db.alerts().of(seen) == null })
            } finally {
                Remind.windowShown(false)
            }

            // Снятое не возвращается при открытии — ни из записи, ни из шторки (Remind.noticed); поставленное —
            // на месте.
            assertTrue(Vault.current!!.persist.flush())
            TestVault.reopen(context)
            assertNull(db.alerts().of(seen))
            assertNull(db.alerts().of(trashed))
            assertEquals(true, db.alerts().of(tapped)?.place)
        } finally {
            cleanUp(listOf(seen, trashed, tapped), tokens)
        }
    }

    @Test fun cards_left_in_the_shade_raise_only_notes_of_this_space() = runBlocking {
        allowNotifications()
        val session = Vault.current!!
        val place = newId("place")
        val time = newId("time")
        val kept = newId("kept")
        val trashed = newId("trashed")
        val absent = newId("absent")
        val tokens = tokensOf(session, place, time, kept, trashed, absent)
        try {
            db.notes().put(Note(id = place, title = "Place"))
            db.notes().put(Note(id = time, title = "Time"))
            db.notes().put(Note(id = kept, title = "Kept"))
            db.notes().put(Note(id = trashed, title = "Trashed", deletedAt = System.currentTimeMillis()))
            db.alerts().put(Alert(kept, 1_000, place = false))

            // Карточка токена, которого не знает ни одна заметка пространства, и карточка заметки из корзины.
            val strayCard = session.placeToken(absent)
            val trashCard = session.token(trashed)
            Remind.show(context, strayCard, null)
            Remind.show(context, trashCard, null)
            assumeTrue("уведомления здесь не показываются", eventually { shown(strayCard) && shown(trashCard) })
            Remind.noticed(context, Vault.current!!)
            assertEquals(listOf(Alert(kept, 1_000, place = false)), db.alerts().all().first())

            // Геозона, сработавшая при закрытом хранилище, оставила только карточку под токеном места; будильник —
            // под токеном времени.
            val placeCard = session.placeToken(place)
            val timeCard = session.token(time)
            val keptCard = session.placeToken(kept)
            listOf(placeCard, timeCard, keptCard).forEach { Remind.show(context, it, null) }
            assertTrue(eventually { shown(placeCard) && shown(timeCard) && shown(keptCard) })
            Remind.noticed(context, Vault.current!!)
            assertEquals(true, db.alerts().of(place)?.place)
            assertEquals(false, db.alerts().of(time)?.place)
            // Флажок, который уже есть, не переставляется.
            assertEquals(Alert(kept, 1_000, place = false), db.alerts().of(kept))
            assertNull(db.alerts().of(trashed))
            assertEquals(3, db.alerts().all().first().size)
        } finally {
            cleanUp(listOf(place, time, kept, trashed, absent), tokens)
        }
    }

    @Test fun flags_stay_in_their_own_space() = runBlocking {
        val secret = "attention-space-" + UUID.randomUUID()
        val own = newId("own")
        val hidden = newId("hidden")
        db.notes().put(Note(id = own, title = "Own"))
        db.alerts().put(Alert(own, 1_000, place = false))
        // Записанное до нового пространства оно знает и не затрёт.
        assertTrue(Vault.current!!.persist.flush())
        var created = false
        try {
            Vault.createSpace(context, secret.toCharArray(), emptyList())
            created = true
            Vault.lock()
            assertNotNull(Vault.unlock(context, secret.toCharArray()))
            assertEquals(1, Vault.current!!.level)
            assertTrue(db.alerts().all().first().isEmpty())
            db.notes().put(Note(id = hidden, title = "Hidden"))
            db.alerts().put(Alert(hidden, 2_000, place = true))
            assertTrue(Vault.current!!.persist.flush())

            Vault.lock()
            assertNotNull(Vault.unlock(context, TestVault.SECRET.toCharArray()))
            assertEquals(listOf(Alert(own, 1_000, place = false)), db.alerts().all().first())
            assertNull(db.note(hidden))

            // И у второго пространства его флажок на месте.
            Vault.lock()
            assertNotNull(Vault.unlock(context, secret.toCharArray()))
            assertEquals(listOf(Alert(hidden, 2_000, place = true)), db.alerts().all().first())
            Vault.deleteSpace(context)
            created = false
        } finally {
            // Второе пространство — прочь, в каком бы месте ни упала проверка; тестовое — снова открыто.
            if (created && Vault.unlock(context, secret.toCharArray()) != null) Vault.deleteSpace(context)
            TestVault.ensure(context)
        }
        assertEquals(Alert(own, 1_000, place = false), db.alerts().of(own))
    }

    /** Свой идентификатор на каждый прогон: карточка или запись очереди, оставшаяся от прошлого, не вмешается. */
    private fun newId(name: String) = "attention-$name-${UUID.randomUUID()}"

    /** Оба токена заметок — по времени и по месту. Считать, пока пространство открыто. */
    private fun tokensOf(session: Vault, vararg ids: String): List<String> =
        ids.flatMap { listOf(session.token(it), session.placeToken(it)) }

    /**
     * Уборка в finally: карточки — по токенам, посчитанным заранее (хранилище к этому моменту могло закрыться), —
     * будильники и геозоны заметок, очередь и подписи.
     */
    private fun cleanUp(ids: List<String>, tokens: List<String>) {
        tokens.forEach { notifications.cancel(it.hashCode()) }
        Remind.cancelNotes(context, ids)
        Alarms.save(context, emptyList())
        Alarms.titles(context) { it.clear() }
    }

    /** Шторка и вьюмодель отвечают не сразу: условие ждём до пяти секунд. */
    private suspend fun eventually(condition: suspend () -> Boolean): Boolean =
        withTimeoutOrNull(5_000) { while (!condition()) delay(50); true } ?: false

    private val notifications get() = context.getSystemService(NotificationManager::class.java)

    private fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun shown(token: String) = notifications.activeNotifications.any { it.id == token.hashCode() }
}

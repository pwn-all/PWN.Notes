package com.pwnall.note

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultTripTest {
    private val grace = 300_000L

    @Test
    fun камера_из_ответа_разрешения_не_снимает_флаг_своим_же_возвращением() {
        val trip = ResultTrip()
        trip.awaiting = true // запрос разрешения
        trip.paused(1_000) // окно разрешения поверх
        trip.awaiting = true // ответ пришёл до ON_RESUME — и сразу камера
        assertFalse(trip.resumed(2_000, grace)) // ON_RESUME того же возвращения
        assertTrue("уход в камеру — всё ещё за ответом", trip.awaiting)
        trip.paused(3_000) // камера на экране
        assertFalse(trip.resumed(60_000, grace)) // вернулись со снимком
        assertFalse(trip.awaiting)
    }

    @Test
    fun затянувшаяся_отлучка_и_погасший_экран_запирают() {
        val trip = ResultTrip()
        trip.awaiting = true
        trip.paused(0)
        assertTrue(trip.resumed(grace + 1, grace))

        trip.awaiting = true
        trip.paused(0)
        assertFalse(trip.screenOff(5))
        assertTrue(trip.resumed(10, grace))
    }

    @Test
    fun обычный_уход_флага_не_ставит() {
        val trip = ResultTrip()
        trip.paused(0)
        assertFalse(trip.resumed(grace * 10, grace))
        assertFalse(trip.awaiting)
    }

    @Test fun a_trip_during_which_the_phone_slept_locks_even_if_short() {
        val trip = ResultTrip()
        trip.awaiting = true
        trip.paused(0, awake = 0)
        // 10 секунд по часам, из них 8 — сон: экран гас, а SCREEN_OFF закэшированному процессу ещё не доставили.
        assertTrue(trip.resumed(10_000, grace, awake = 2_000))
    }

    /** С Android 14 весть о погасшем экране приходит вслед за возвращением. */
    @Test fun a_late_word_of_a_dark_screen_locks_once() {
        val trip = ResultTrip()
        trip.awaiting = true
        trip.paused(0, awake = 0)
        assertFalse(trip.resumed(10_000, grace, awake = 9_900))
        assertTrue(trip.screenOff(10_200))
        assertFalse(trip.screenOff(10_300))
        // Экран погас потом, уже дома: это обычный уход.
        trip.awaiting = true
        trip.paused(20_000, awake = 20_000)
        assertFalse(trip.resumed(21_000, grace, awake = 21_000))
        assertFalse(trip.screenOff(60_000))
    }

    @Test fun a_short_awake_trip_does_not_lock() {
        val trip = ResultTrip()
        trip.awaiting = true
        trip.paused(0, awake = 0)
        assertFalse(trip.resumed(10_000, grace, awake = 9_900))
    }
}

package com.pwnall.note

import com.pwnall.note.ui.Fit
import com.pwnall.note.ui.PHOTO_PIXELS
import com.pwnall.note.ui.clear
import com.pwnall.note.ui.fit
import com.pwnall.note.ui.shownPixels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** До каких размеров ужимается картинка: заметка хранит только ужатое, и потерянного здесь уже не вернуть. */
class PictureSizeTest {
    private val room = 16L * 1024 * 1024

    private fun stored(width: Int, height: Int) = fit(width, height, PHOTO_PIXELS, room = room)

    @Test
    fun `скриншот хранится как есть, длинный остаётся читаемым, фото ужимается ровно до предела`() {
        assertEquals(Fit(1, 1080, 2400), stored(1080, 2400))
        assertEquals(Fit(1, 1440, 2912), stored(1440, 2912))
        assertEquals(Fit(1, 752, 5574), stored(1080, 8000))
        assertEquals(Fit(1, 2365, 1774), stored(4000, 3000))
        // Снимок в 108 мегапикселей читается сразу реже, но не мельче того, до чего ужмётся.
        assertEquals(Fit(4, 2365, 1774), stored(12000, 9000))
        assertEquals(Fit(1, 300, 200), stored(300, 200))
        assertEquals(Fit(1, 2048, 2048), stored(2048, 2048))
    }

    @Test
    fun `на экране картинка шириной с окно, какой бы длинной ни была`() {
        fun shown(width: Int, height: Int, pixels: Int = PHOTO_PIXELS, side: Int = Int.MAX_VALUE) =
            fit(width, height, pixels, maxWidth = 1080, maxSide = side, room = room)
        assertEquals(Fit(1, 1080, 2400), shown(1080, 2400))
        assertEquals(Fit(2, 1080, 810), shown(4000, 3000))
        assertEquals(Fit(1, 540, 1200), shown(540, 1200))
        assertEquals(Fit(1, 752, 5574), shown(1080, 8000))
        // Слабый телефон: меньше точек на картинку и предел текстуры.
        assertEquals(Fit(1, 971, 2159), shown(1080, 2400, pixels = PHOTO_PIXELS / 2))
        assertEquals(Fit(1, 553, 4096), shown(1080, 8000, side = 4096))
    }

    /** Заметка складывается целиком: сорок скриншотов по 10 МБ не поместились бы в память слабого телефона. */
    @Test
    fun `все картинки заметки вместе занимают не больше половины кучи`() {
        for (mb in listOf(96L, 128L, 192L, 256L, 512L, 1024L)) {
            val heap = mb * 1024 * 1024
            for (count in 1..500) {
                val total = 4L * count * shownPixels(count, heap)
                assertTrue("$count картинок при куче $mb МБ: $total", total <= heap / 2)
            }
            // Пока картинок немного, каждая так же чётка, как одна.
            assertEquals(shownPixels(1, heap), shownPixels(8, heap))
        }
        assertEquals(PHOTO_PIXELS, shownPixels(1, 256L * 1024 * 1024))
    }

    @Test
    fun `крайние стороны не дают ни нуля, ни переполнения`() {
        assertEquals(Fit(1, 1, 1), stored(1, 1))
        assertEquals(Fit(1, 1, 65000), stored(1, 65000))
        assertEquals(Fit(2, 1, 1080), fit(2, 60_000, PHOTO_PIXELS, maxSide = 1080, room = room).copy(sample = 2))
        val (_, width, height) = stored(65_000, 65_000)
        assertEquals(2048 to 2048, width to height)
        assertEquals(1080, fit(65_000, 10, PHOTO_PIXELS, maxWidth = 1080, room = room).width)
    }

    @Test
    fun `прочитанное не больше отведённой памяти и не мельче итога`() {
        for (width in listOf(1, 90, 720, 1081, 3000, 4608, 12000, 65000)) for (height in listOf(1, 100, 2400, 3456, 9000, 65000)) {
            for (memory in listOf(room, room / 4)) {
                val fit = fit(width, height, PHOTO_PIXELS, room = memory)
                val read = width.toLong() / fit.sample * (height / fit.sample)
                assertTrue("$width×$height: $fit", read <= memory)
                assertTrue("$width×$height: $fit", fit.width <= maxOf(1, width / fit.sample) && fit.height <= maxOf(1, height / fit.sample))
                assertTrue("$width×$height: $fit", fit.width.toLong() * fit.height <= PHOTO_PIXELS * 1.01)
            }
        }
        // Памяти мало: фото читается вдвое реже, и это почти тот же снимок.
        assertEquals(Fit(2, 2000, 1500), fit(4000, 3000, PHOTO_PIXELS, room = room / 2))
    }

    /** PNG ради прозрачности — только если сквозь картинку правда видно: у непрозрачного скриншота он в разы больше JPEG. */
    @Test
    fun `прозрачной картинку делают точки, а не формат`() {
        assertFalse(clear(intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt())))
        assertTrue(clear(intArrayOf(0xFF000000.toInt(), 0x00FFFFFF)))
        assertTrue(clear(intArrayOf(0xFE000000.toInt())))
    }
}

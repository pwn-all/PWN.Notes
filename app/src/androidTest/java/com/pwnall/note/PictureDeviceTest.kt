package com.pwnall.note

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pwnall.note.ui.PHOTO_PIXELS
import com.pwnall.note.ui.decodeFitted
import com.pwnall.note.ui.reencodedJpeg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** Картинка по дороге в заметку и на экран — настоящими разбором и сжатием Android. */
@RunWith(AndroidJUnit4::class)
class PictureDeviceTest {
    private fun Bitmap.bytes(format: Bitmap.CompressFormat) =
        ByteArrayOutputStream().also { compress(format, 95, it) }.toByteArray()

    /** Четыре четверти: красная, зелёная, синяя, белая. */
    private fun quarters(width: Int, height: Int): Bitmap = createBitmap(width, height).also { bitmap ->
        val canvas = Canvas(bitmap)
        listOf(Color.RED, Color.GREEN, Color.BLUE, Color.WHITE).forEachIndexed { index, colour ->
            val left = width / 2f * (index % 2)
            val top = height / 2f * (index / 2)
            canvas.drawRect(left, top, left + width / 2f, top + height / 2f, Paint().apply { color = colour })
        }
    }

    /** Цвета четвертей по буквам: сжатие сдвигает оттенок, а не цвет. */
    private fun Bitmap.quarters(): String = listOf(1 to 1, 3 to 1, 1 to 3, 3 to 3).joinToString("") { (x, y) ->
        val pixel = getPixel(width * x / 4, height * y / 4)
        val (r, g, b) = Triple(Color.red(pixel) > 128, Color.green(pixel) > 128, Color.blue(pixel) > 128)
        if (r && g && b) "W" else if (r) "R" else if (g) "G" else if (b) "B" else "-"
    }

    private fun size(bytes: ByteArray) = BitmapFactory.decodeByteArray(bytes, 0, bytes.size).let { it.width to it.height }

    @Test
    fun скриншот_не_теряет_точек_ни_в_хранилище_ни_на_экране() {
        val stored = reencodedJpeg(quarters(1080, 2400).bytes(Bitmap.CompressFormat.PNG))!!
        assertEquals(1080 to 2400, size(stored))
        val shown = decodeFitted(stored, PHOTO_PIXELS, maxWidth = 1080)!!
        assertEquals(1080 to 2400, shown.width to shown.height)
        assertEquals("RGBW", shown.quarters())
        assertEquals(752 to 5574, size(reencodedJpeg(quarters(1080, 8000).bytes(Bitmap.CompressFormat.JPEG))!!))
        assertNull(reencodedJpeg("не картинка".toByteArray()))
    }
}

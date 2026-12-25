package com.pwnall.note

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.PHOTO_PIXELS
import com.pwnall.note.ui.decodeFitted
import com.pwnall.note.ui.reencoded
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Картинка по дороге в заметку и на экран — настоящими разбором и сжатием Android. */
@RunWith(AndroidJUnit4::class)
class PictureDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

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
        val (type, stored) = reencoded(quarters(1080, 2400).bytes(Bitmap.CompressFormat.PNG))!!
        // Непрозрачный PNG сжимается в JPEG, хотя формат его прозрачность и допускает.
        assertEquals("jpg", type)
        assertEquals(1080 to 2400, size(stored))
        val shown = decodeFitted(stored, PHOTO_PIXELS, maxWidth = 1080)!!
        assertEquals(1080 to 2400, shown.width to shown.height)
        assertEquals("RGBW", shown.quarters())
        assertEquals(752 to 5574, size(reencoded(quarters(1080, 8000).bytes(Bitmap.CompressFormat.JPEG))!!.second))
        assertNull(reencoded("не картинка".toByteArray()))
    }

    @Test
    fun прозрачная_картинка_не_чернеет() {
        val lines = createBitmap(400, 300).also { Canvas(it).drawLine(0f, 150f, 400f, 150f, Paint().apply { strokeWidth = 20f }) }
        val (type, stored) = reencoded(lines.bytes(Bitmap.CompressFormat.PNG))!!
        assertEquals("png", type)
        val back = BitmapFactory.decodeByteArray(stored, 0, stored.size)
        assertEquals(0, Color.alpha(back.getPixel(200, 20)))
        assertEquals(Color.BLACK, back.getPixel(200, 150))
    }

    /** Ввоз кладёт WebP и GIF как есть: по имени файла их прозрачность не видна. */
    @Test
    fun в_PDF_прозрачный_webp_уходит_прозрачным_а_непрозрачный_png_снимком() {
        val lines = createBitmap(400, 300).also { Canvas(it).drawLine(0f, 150f, 400f, 150f, Paint().apply { strokeWidth = 20f }) }
        @Suppress("DEPRECATION")
        val printed = printedImage(lines.bytes(Bitmap.CompressFormat.WEBP))!!
        assertEquals("data:image/png;base64", printed.substringBefore(','))
        val bytes = Base64.decode(printed.substringAfter(','), Base64.DEFAULT)
        val back = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertEquals(0, Color.alpha(back.getPixel(200, 20)))
        assertEquals(255, Color.alpha(back.getPixel(200, 150)))

        val solid = printedImage(quarters(400, 300).bytes(Bitmap.CompressFormat.PNG))!!
        assertEquals("data:image/jpeg;base64", solid.substringBefore(','))
    }

    @Test
    fun снимок_встаёт_прямо_при_любой_отметке_EXIF() {
        val upright = listOf("RGBW", "GRWB", "WBGR", "BWRG", "RBGW", "BRWG", "WGBR", "GWRB")
        val file = File(context.cacheDir, "exif.jpg")
        try {
            upright.forEachIndexed { index, expected ->
                file.writeBytes(quarters(400, 200).bytes(Bitmap.CompressFormat.JPEG))
                ExifInterface(file).run {
                    setAttribute(ExifInterface.TAG_ORIENTATION, "${index + 1}")
                    saveAttributes()
                }
                val bitmap = decodeFitted(file.readBytes(), PHOTO_PIXELS, maxWidth = 100)!!
                assertEquals("отметка ${index + 1}", expected, bitmap.quarters())
                assertEquals("отметка ${index + 1}", if (index < 4) 100 to 50 else 100 to 200, bitmap.width to bitmap.height)
            }
        } finally {
            file.delete()
        }
    }

    /** Каждое из тысяч значений — весь сегмент. На компьютере такое стирание незаметно, на телефоне — минуты на снимок. */
    @Test(timeout = 20_000)
    fun место_записанное_тысячи_раз_стирается_за_один_проход() {
        val entries = 2_600
        val tiff = ByteBuffer.allocate(65_500).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("II".toByteArray()).putShort(0x2A).putInt(8)
            putShort(1).putShort(0x8825.toShort()).putShort(4).putInt(1).putInt(26).putInt(0)
            putShort(entries.toShort())
            val values = position() + entries * 12 + 4
            repeat(entries) { putShort(1).putShort(1).putInt(capacity() - values).putInt(values) }
            while (hasRemaining()) put(7)
        }.array()
        val segment = ByteBuffer.allocate(10 + tiff.size)
            .putShort(0xFFE1.toShort()).putShort((8 + tiff.size).toShort()).put("Exif\u0000\u0000".toByteArray()).put(tiff).array()
        val photo = ByteArrayOutputStream().apply {
            write(byteArrayOf(-1, 0xD8.toByte()))
            repeat(300) { write(segment) }
            write(byteArrayOf(-1, 0xD9.toByte()))
        }.toByteArray()
        assertEquals(0, stripExifLocation(photo).count { it == 7.toByte() })
    }
}

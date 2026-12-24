package com.pwnall.note

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/** Место съёмки снимается прямо в байтах JPEG: GPS-подкаталог обнуляется, XMP с местом гасится, поворот остаётся. */
class ExifTest {
    /**
     * Минимальный JPEG: EXIF (поворот + GPS), XMP с координатами, начало данных и конец. [fill] —
     * сколько заполнителей 0xFF стоит перед маркером каждого сегмента APP1.
     */
    private fun jpeg(fill: Int = 0): ByteArray {
        val tiff = ByteBuffer.allocate(120).order(ByteOrder.LITTLE_ENDIAN)
        tiff.put('I'.code.toByte()).put('I'.code.toByte()).putShort(0x2A).putInt(8)
        // IFD0: поворот и указатель на GPS.
        tiff.putShort(2)
        tiff.putShort(0x0112).putShort(3).putInt(1).putShort(6).putShort(0)
        tiff.putShort(0x8825.toShort()).putShort(4).putInt(1).putInt(38)
        tiff.putInt(0)
        // GPS IFD по смещению 38: полушарие и широта (три дроби по смещению 68).
        assertEquals(38, tiff.position())
        tiff.putShort(2)
        tiff.putShort(0x0001).putShort(2).putInt(2).put('N'.code.toByte()).put(0).putShort(0)
        tiff.putShort(0x0002).putShort(5).putInt(3).putInt(68)
        tiff.putInt(0)
        assertEquals(68, tiff.position())
        repeat(3) { tiff.putInt(55 + it).putInt(1) }
        val exif = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff.array().copyOf(tiff.position())
        val xmp = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1) +
            "<x:xmpmeta><exif:GPSLatitude>55,45N</exif:GPSLatitude></x:xmpmeta>".toByteArray()
        fun segment(marker: Int, body: ByteArray) = ByteArray(fill) { 0xFF.toByte() } + byteArrayOf(0xFF.toByte(), marker.toByte()) +
            byteArrayOf(((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) + body
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + segment(0xE1, exif) + segment(0xE1, xmp) +
            byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2, 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
    }

    @Test
    fun `координаты обнуляются, поворот остаётся, длина не меняется`() {
        val original = jpeg()
        val stripped = stripExifLocation(original.copyOf())
        assertEquals(original.size, stripped.size)
        val text = String(stripped, Charsets.ISO_8859_1)
        assertTrue("XMP с местом остался", "GPSLatitude" !in text)
        assertTrue("данные снимка не тронуты", stripped.copyOfRange(stripped.size - 9, stripped.size).contentEquals(original.copyOfRange(original.size - 9, original.size)))
        // SOI (2) + маркер и длина APP1 (4) + «Exif\0\0» (6) — дальше TIFF.
        val tiff = ByteBuffer.wrap(stripped, 12, 92).slice().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(6, tiff.getShort(8 + 2 + 8).toInt()) // поворот
        assertEquals(0, tiff.getShort(38).toInt()) // GPS-подкаталог пуст
        assertTrue((68 until 92).all { tiff.get(it) == 0.toByte() }) // дроби широты — нули
        val exifLength = ((original[4].toInt() and 0xFF) shl 8) or (original[5].toInt() and 0xFF)
        assertEquals(0xFE, stripped[2 + 2 + exifLength + 1].toInt() and 0xFF) // XMP стал комментарием
    }

    /** T.81, B.1.1.2: перед маркером бывают заполнители 0xFF. Прежде они читались как маркер с длиной, и GPS оставался. */
    @Test
    fun `заполнители 0xFF перед маркером не мешают снять место`() {
        val original = jpeg(fill = 3)
        val stripped = stripExifLocation(original.copyOf())
        assertEquals(original.size, stripped.size)
        assertTrue("заполнители на месте", (2 until 5).all { stripped[it] == 0xFF.toByte() })
        // SOI (2) + заполнители (3) + маркер и длина APP1 (4) + «Exif\0\0» (6) — дальше TIFF.
        val tiff = ByteBuffer.wrap(stripped, 15, 92).slice().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(6, tiff.getShort(8 + 2 + 8).toInt()) // поворот
        assertEquals(0, tiff.getShort(38).toInt()) // GPS-подкаталог пуст
        assertTrue((68 until 92).all { tiff.get(it) == 0.toByte() }) // дроби широты — нули
        assertTrue("XMP с местом остался", "GPSLatitude" !in String(stripped, Charsets.ISO_8859_1))
    }

    @Test
    fun `не JPEG и JPEG без места возвращаются как есть`() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)
        assertArrayEquals(png, stripExifLocation(png.copyOf()))
        val plain = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDA.toByte(), 0, 2, 7, 0xFF.toByte(), 0xD9.toByte())
        assertArrayEquals(plain, stripExifLocation(plain.copyOf()))
    }

    /**
     * JPEG из одного APP1 с «Exif\0\0» и TIFF little-endian, которому [tiff] пишет всё после сигнатуры
     * «II». Ниже им собраны подделки: такой снимок должен вернуться как есть — прежде он ронял разбор,
     * а с ним ввоз всего архива.
     */
    private fun exifJpeg(size: Int, tiff: ByteBuffer.() -> Unit): ByteArray {
        val buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put('I'.code.toByte()).put('I'.code.toByte()).tiff()
        val body = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + buffer.array()
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) +
            body + byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2, 0xFF.toByte(), 0xD9.toByte())
    }

    @Test
    fun `смещение IFD0 у края Int не роняет разбор`() {
        // `ifd0 + 2` переполнялось, проверка пропускала смещение, и чтение уходило за край.
        val crafted = exifJpeg(16) { putShort(0x2A).putInt(0x7FFFFFFF) }
        assertArrayEquals(crafted, stripExifLocation(crafted.copyOf()))
    }

    @Test
    fun `смещение GPS-подкаталога у края Int не роняет разбор`() {
        // IFD0 по смещению 8 с одной записью — указателем на GPS у края Int.
        val crafted = exifJpeg(26) {
            putShort(0x2A).putInt(8)
            putShort(1).putShort(0x8825.toShort()).putShort(4).putInt(1).putInt(0x7FFFFFFE).putInt(0)
        }
        assertArrayEquals(crafted, stripExifLocation(crafted.copyOf()))
    }

    @Test
    fun `место стирается и там, где запись о нём накрыта чужим значением`() {
        // Значение первой записи — сама вторая запись. Прежде она стиралась раньше, чем читалась, и её значение оставалось.
        val crafted = exifJpeg(100) {
            putShort(0x2A).putInt(8)
            putShort(2)
            putShort(0x0112).putShort(3).putInt(1).putShort(6).putShort(0)
            putShort(0x8825.toShort()).putShort(4).putInt(1).putInt(38)
            putInt(0)
            putShort(2)
            putShort(1).putShort(1).putInt(12).putInt(52)
            putShort(2).putShort(5).putInt(3).putInt(68)
            putInt(0)
            while (hasRemaining()) put(7)
        }
        val tiff = ByteBuffer.wrap(stripExifLocation(crafted), 12, 100).slice().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("поворот", 6, tiff.getShort(8 + 2 + 8).toInt())
        assertEquals("место", listOf<Byte>(0), (38 until 92).map { tiff.get(it) }.distinct())
        assertEquals("лишнего не стёрто", listOf<Byte>(7), (92 until 100).map { tiff.get(it) }.distinct())
    }

    @Test
    fun `испорченный снимок не роняет разбор и не меняет длины`() {
        val sources = listOf(jpeg(), jpeg(fill = 2))
        for (seed in 1..3) {
            val random = Random(seed)
            repeat(20_000) {
                val bad = sources.random(random).copyOf()
                repeat(1 + random.nextInt(6)) {
                    // Чаще — у края: так портятся длины и смещения.
                    val byte = listOf(0, 1, 0x7F, 0xFF, random.nextInt(256)).random(random)
                    bad[random.nextInt(bad.size)] = byte.toByte()
                }
                val shown = "зерно $seed, снимок ${bad.toList()}"
                val stripped = runCatching { stripExifLocation(bad.copyOf()) }.getOrElse { throw AssertionError(shown, it) }
                assertEquals(shown, bad.size, stripped.size)
                val oriented = runCatching { withOrientation(bad.copyOf(), 90) }.getOrElse { throw AssertionError(shown, it) }
                assertTrue(shown, oriented.size <= bad.size + 36)
            }
        }
    }

    @Test
    fun `APP1 короче сигнатуры XMP не роняет разбор`() {
        // Пустой APP1, сразу за ним — байты сигнатуры XMP: сверка шла до конца файла, а не сегмента,
        // и длина текста XMP выходила отрицательной.
        val crafted = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0, 2) +
            "http://ns.adobe.com/xap/1.0/\u0000GPS".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        assertArrayEquals(crafted, stripExifLocation(crafted.copyOf()))
    }

    /** Значение Orientation из сегмента, который [withOrientation] ставит сразу за SOI. */
    private fun orientationOf(jpeg: ByteArray): Int {
        val segment = ByteBuffer.wrap(jpeg, 2, 36).slice().order(ByteOrder.BIG_ENDIAN)
        assertEquals(0xFFE1, segment.getShort(0).toInt() and 0xFFFF)
        assertEquals(34, segment.getShort(2).toInt())
        assertArrayEquals("Exif\u0000\u0000MM".toByteArray(Charsets.ISO_8859_1), jpeg.copyOfRange(6, 14))
        assertEquals(0x0112, segment.getShort(4 + 6 + 8 + 2).toInt())
        return segment.getShort(4 + 6 + 8 + 2 + 8).toInt()
    }

    @Test
    fun `поворот кадра встаёт в EXIF значением Orientation`() {
        val plain = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDA.toByte(), 0, 2, 7, 0xFF.toByte(), 0xD9.toByte())
        mapOf(0 to 1, 90 to 6, 180 to 3, 270 to 8, -90 to 8, 360 to 1, 450 to 6, 45 to 1).forEach { (degrees, expected) ->
            assertEquals("$degrees°", expected, orientationOf(withOrientation(plain, degrees)))
        }
    }

    @Test
    fun `прежний EXIF уходит, остальное — байт в байт`() {
        val source = jpeg()
        val oriented = withOrientation(source.copyOf(), 90)
        assertEquals(6, orientationOf(oriented))
        // Без своего сегмента — то же, что исходник без EXIF: XMP и данные снимка на месте, порядок тот же.
        val rest = oriented.copyOfRange(2 + 36, oriented.size)
        val exifEnd = 2 + 4 + (((source[4].toInt() and 0xFF) shl 8) or (source[5].toInt() and 0xFF)) - 2
        assertArrayEquals(source.copyOfRange(exifEnd, source.size), rest)
        // EXIF-сегмент один — свой: прежний поворот и GPS ушли вместе с ним.
        val text = String(oriented, Charsets.ISO_8859_1)
        assertEquals(1, Regex("Exif\u0000\u0000").findAll(text).count())
    }

    @Test
    fun `заполнители перед маркерами и обрывок не роняют разбор`() {
        val source = jpeg(fill = 3)
        val oriented = withOrientation(source, 180)
        assertEquals(3, orientationOf(oriented))
        assertTrue(String(oriented, Charsets.ISO_8859_1).contains("GPSLatitude"))
        // Длина сегмента за краем файла: всё, что дальше, — как есть, без падения.
        val broken = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x7F, 0x7F, 1, 2, 3)
        val repaired = withOrientation(broken, 270)
        assertEquals(8, orientationOf(repaired))
        assertArrayEquals(broken.copyOfRange(2, broken.size), repaired.copyOfRange(2 + 36, repaired.size))
    }

    @Test
    fun `не JPEG возвращается как есть`() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2)
        assertTrue(png === withOrientation(png, 90))
        val tiny = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
        assertTrue(tiny === withOrientation(tiny, 90))
    }
}

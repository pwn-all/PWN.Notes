package com.pwnall.note

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Снимает с JPEG место съёмки прямо в байтах: GPS-подкаталог EXIF обнуляется, XMP с местом
 * становится комментарием. Поворот и остальное остаются — без поворота снимок лёг бы на бок.
 * Нужно там, где файл пишется как есть, без пережатия [com.pwnall.note.ui.importImage]:
 * «Поделиться» и ввоз архивов. Без ExifInterface: та пишет открытую копию во временный файл.
 *
 * Не JPEG или места нет — массив возвращается как есть. Правка идёт на месте, длины не меняются,
 * поэтому все смещения в файле остаются верными. Подделанные длины и смещения разбор не роняют: что
 * не сходится с файлом, пропускается — иначе один такой снимок срывал бы ввоз всего архива.
 *
 * shortcut: HEIC, AVIF и PNG не разбираются, место у них остаётся. Снять его можно лишь пережатием.
 */
fun stripExifLocation(bytes: ByteArray): ByteArray {
    if (bytes.size < 4 || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return bytes
    var at = 2
    while (at + 4 <= bytes.size && bytes[at] == 0xFF.toByte()) {
        // Перед маркером может стоять сколько угодно заполнителей 0xFF (T.81, B.1.1.2). Идём до последнего:
        // тогда `at + 1` — сам маркер, и его правка ниже попадает куда надо.
        if (bytes[at + 1] == 0xFF.toByte()) {
            at++
            continue
        }
        val marker = bytes[at + 1].toInt() and 0xFF
        if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) {
            at += 2
            continue
        }
        if (marker == 0xDA || marker == 0xD9) break
        val length = ((bytes[at + 2].toInt() and 0xFF) shl 8) or (bytes[at + 3].toInt() and 0xFF)
        if (length < 2 || at + 2 + length > bytes.size) break
        val start = at + 4
        val end = at + 2 + length
        if (marker == 0xE1) {
            when {
                startsWith(bytes, start, end, EXIF) -> stripGps(bytes, start + EXIF.size, end)
                startsWith(bytes, start, end, XMP) && hasLocation(bytes, start + XMP.size, end) -> {
                    // Комментарий той же длины: содержимое затирается, разметка файла не трогается.
                    bytes[at + 1] = 0xFE.toByte()
                    bytes.fill(' '.code.toByte(), start, end)
                }
            }
        }
        at = end
    }
    return bytes
}

/**
 * JPEG с поворотом [degrees] (по часовой, кратно 90) в EXIF — и без прочего EXIF: свой сегмент с одной записью
 * Orientation ложится сразу за SOI, прежние EXIF-сегменты уходят, остальное — байт в байт. Для кадра своей камеры
 * ([com.pwnall.note.ui.InAppCamera]): CameraX отдаёт его в память, а поворот — отдельно, и записать его в EXIF сама умеет
 * только через открытый временный файл. Прочий EXIF (модель телефона, время, выдержка) снимку в заметке ни к чему: его
 * всё равно пережимают ([com.pwnall.note.ui.importImage]). Без ExifInterface — по той же причине. Не JPEG — как есть.
 */
fun withOrientation(bytes: ByteArray, degrees: Int): ByteArray {
    if (bytes.size < 4 || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return bytes
    val orientation = when (Math.floorMod(degrees, 360)) {
        90 -> 6
        180 -> 3
        270 -> 8
        else -> 1
    }
    val out = ByteArrayOutputStream(bytes.size + 36)
    out.write(bytes, 0, 2)
    out.write(orientedExif(orientation))
    var at = 2
    // Разбор — как в [stripExifLocation]; что не сходится с файлом, дописывается как есть.
    while (at + 4 <= bytes.size && bytes[at] == 0xFF.toByte()) {
        if (bytes[at + 1] == 0xFF.toByte()) {
            at++
            continue
        }
        val marker = bytes[at + 1].toInt() and 0xFF
        if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) {
            out.write(bytes, at, 2)
            at += 2
            continue
        }
        if (marker == 0xDA || marker == 0xD9) break
        val length = ((bytes[at + 2].toInt() and 0xFF) shl 8) or (bytes[at + 3].toInt() and 0xFF)
        if (length < 2 || at + 2 + length > bytes.size) break
        val end = at + 2 + length
        if (marker != 0xE1 || !startsWith(bytes, at + 4, end, EXIF)) out.write(bytes, at, end - at)
        at = end
    }
    out.write(bytes, at, bytes.size - at)
    return out.toByteArray()
}

/** APP1 с EXIF из одной записи IFD0: Orientation (0x0112, SHORT) = [orientation]. */
private fun orientedExif(orientation: Int): ByteArray = ByteBuffer.allocate(36).order(ByteOrder.BIG_ENDIAN).apply {
    putShort(0xFFE1.toShort())
    putShort(34)
    put(EXIF)
    put('M'.code.toByte()).put('M'.code.toByte()).putShort(0x2A).putInt(8)
    putShort(1)
    putShort(0x0112).putShort(3).putInt(1).putShort(orientation.toShort()).putShort(0)
    putInt(0)
}.array()

private val EXIF = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
private val XMP = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1)
private const val GPS_IFD = 0x8825
private val TYPE_SIZES = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8)

/** Сигнатура внутри сегмента: у APP1 короче её байты следующего сегмента сигнатурой не считаются. */
private fun startsWith(bytes: ByteArray, at: Int, end: Int, prefix: ByteArray): Boolean =
    at + prefix.size <= end && prefix.indices.all { bytes[at + it] == prefix[it] }

private fun hasLocation(bytes: ByteArray, from: Int, to: Int): Boolean {
    val text = String(bytes, from, to - from, Charsets.ISO_8859_1)
    return "GPS" in text || "Location" in text
}

/** TIFF внутри EXIF: IFD0 → запись GPS-подкаталога → его записи и значения — в нули, счётчик — в ноль. */
private fun stripGps(bytes: ByteArray, tiff: Int, end: Int) {
    if (tiff + 8 > end) return
    val order = when {
        bytes[tiff] == 'I'.code.toByte() && bytes[tiff + 1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
        bytes[tiff] == 'M'.code.toByte() && bytes[tiff + 1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
        else -> return
    }
    val buffer = ByteBuffer.wrap(bytes, tiff, end - tiff).slice().order(order)
    if (buffer.getShort(2).toInt() != 0x2A) return
    val ifd0 = buffer.getInt(4)
    // Смещения — из файла, любые: у края Int `ifd0 + 2` переполнилось бы и прошло проверку.
    if (ifd0 < 0 || ifd0 > buffer.limit() - 2) return
    val count = buffer.getShort(ifd0).toInt() and 0xFFFF
    for (index in 0 until count) {
        val entry = ifd0 + 2 + index * 12
        if (entry + 12 > buffer.limit()) return
        if ((buffer.getShort(entry).toInt() and 0xFFFF) != GPS_IFD) continue
        val gps = buffer.getInt(entry + 8)
        if (gps < 0 || gps > buffer.limit() - 2) return
        val entries = buffer.getShort(gps).toInt() and 0xFFFF
        // Края стираемых кусков: +1 в начале, −1 в конце. В чужом снимке тысячи значений лежат друг на друге по всему
        // сегменту, и стирать каждое отдельно — работа в тысячи размеров файла.
        val edges = IntArray(buffer.limit() + 1)
        for (i in 0 until entries) {
            val at = gps + 2 + i * 12
            if (at + 12 > buffer.limit()) break
            val type = buffer.getShort(at + 2).toInt() and 0xFFFF
            val items = buffer.getInt(at + 4)
            val size = TYPE_SIZES.getOrElse(type) { 0 }.toLong() * items
            if (size > 4) {
                val offset = buffer.getInt(at + 8)
                if (offset >= 0 && offset + size <= buffer.limit()) {
                    edges[offset]++
                    edges[offset + size.toInt()]--
                }
            }
        }
        edges[gps]++
        edges[minOf(buffer.limit(), gps + 2 + entries * 12 + 4)]--
        var open = 0
        for (z in 0 until buffer.limit()) {
            open += edges[z]
            if (open > 0) buffer.put(z, 0)
        }
        return
    }
}

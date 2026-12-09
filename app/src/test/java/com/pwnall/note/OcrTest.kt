package com.pwnall.note

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrTest {
    @Test
    fun словарь_из_yml_с_кавычками_paddlex() {
        val yml = """
            PostProcess:
              name: CTCLabelDecode
              character_dict:
              - '!'
              - ''''
              - '"'
              - \
              - я
              - '0'
            Other: 1
        """.trimIndent()
        assertEquals(listOf("!", "'", "\"", "\\", "я", "0"), ocrDictionary(yml))
        assertEquals("CTCLabelDecode", Regex("name: (\\S+)").find(yml)?.groupValues?.get(1))
    }

    @Test
    fun имя_модели_и_пороги_из_yml() {
        val det = """
            Global:
              model_name: PP-OCRv6_tiny_det
            PostProcess:
              box_thresh: 0.4
              max_candidates: 3000
              name: DBPostProcess
              thresh: 0.2
              unclip_ratio: 1.4
        """.trimIndent()
        assertEquals("PP-OCRv6_tiny_det", ocrModelName(det))
        assertEquals(DetParams(thresh = 0.2f, boxThresh = 0.4f, unclip = 1.4f, maxCandidates = 3000), ocrDetParams(det))
        // Нет файла или числа мимо разумного — как у PP-OCRv5.
        assertEquals(DetParams(), ocrDetParams(null))
        assertEquals(DetParams(), ocrDetParams("thresh: 7\nunclip_ratio: 99\nmax_candidates: 0"))
    }

    @Test
    fun ctc_пропуски_повторы_и_пробел_в_конце_словаря() {
        val chars = listOf("a", "b", "c")
        // 0 — пропуск; повтор подряд — один знак; пропуск между повторами — два знака.
        assertEquals("abba", ctcText(intArrayOf(0, 1, 1, 2, 0, 2, 1, 0), classes = 4, chars = chars))
        // Классов на два больше словаря — последний из них пробел.
        assertEquals("a b", ctcText(intArrayOf(1, 4, 2), classes = 5, chars = chars))
        // Номер мимо словаря не роняет.
        assertEquals("a", ctcText(intArrayOf(1, 9), classes = 4, chars = chars))
    }

    private fun map(width: Int, height: Int, vararg rects: IntArray, value: Float = 0.9f) = FloatArray(width * height).also { prob ->
        rects.forEach { (l, t, r, b) -> for (y in t until b) for (x in l until r) prob[y * width + x] = value }
    }

    @Test
    fun рамки_строк_раздвигаются_а_соринки_отбрасываются() {
        val prob = map(100, 40, intArrayOf(10, 10, 60, 20), intArrayOf(80, 30, 82, 32))
        val boxes = textBoxes(prob, 100, 40, DetParams())
        assertEquals(1, boxes.size)
        val box = boxes.single()
        // 50×10, unclip 1.5: на 50·10·1.5 / (2·60) = 6,25 точки в каждую сторону, но не за край.
        assertEquals(3.75f, box.left, 0.01f)
        assertEquals(3.75f, box.top, 0.01f)
        assertEquals(66.25f, box.right, 0.01f)
        assertEquals(26.25f, box.bottom, 0.01f)
    }

    @Test
    fun бледное_пятно_строкой_не_считается() {
        val prob = map(60, 20, intArrayOf(5, 5, 50, 15), value = 0.4f)
        assertTrue(textBoxes(prob, 60, 20, DetParams()).isEmpty())
        assertEquals(1, textBoxes(prob, 60, 20, DetParams(boxThresh = 0.35f)).size)
    }

    @Test
    fun порядок_чтения_сверху_вниз_и_слева_направо() {
        val a = TextBox(50f, 10f, 90f, 30f)
        val b = TextBox(0f, 12f, 40f, 32f)
        val c = TextBox(0f, 50f, 40f, 70f)
        assertEquals(listOf(listOf(b, a), listOf(c)), readingOrder(listOf(c, a, b)))
    }

    @Test
    fun куски_строки_справа_налево_у_арабского() {
        assertEquals("one two", rowText(listOf("one", "two")))
        assertEquals("ب أ", rowText(listOf("أ", "ب")))
        assertEquals("x", rowText(listOf("", "x", " ")))
    }

    @Test
    fun тензор_каналы_bgr_и_нули_справа() {
        // Один пиксель: R = 255, G = 0, B = 51 — и поле шириной 2.
        val pixel = (0xFF shl 24) or (255 shl 16) or (0 shl 8) or 51
        val out = chw(intArrayOf(pixel), 1, 1, floatArrayOf(0f, 0f, 0f), floatArrayOf(1f, 1f, 1f), outWidth = 2)
        assertArrayEquals(floatArrayOf(0.2f, 0f, 0f, 0f, 1f, 0f), out, 1e-6f)
    }
}

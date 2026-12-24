package com.pwnall.note

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GrammarTest {
    /** Вставленная запятая — правка нулевой длины, заменённое слово — само слово. */
    @Test
    fun diffFindsInsertionsAndReplacements() {
        assertEquals(
            listOf(Fix(9, 9, ","), Fix(14, 20, "завтра")),
            diff("Мы решили что завтро поедем", "Мы решили, что завтра поедем"),
        )
        // Иероглифы — по одному: пробелов между словами нет, и правка — это один знак.
        assertEquals(listOf(Fix(2, 3, "心")), diff("今天新情很好", "今天心情很好"))
    }

    @Test
    fun fixesAreInBlockOffsetsWithoutNoise() {
        val answers = mapOf(
            "я пошол в магазин." to "Я пошёл в магазин.",
            "Купил хлеп" to "Купил хлеб.",
        )
        // Заглавная в первом слове блока и точка в конце — не правки для заметки.
        assertEquals(
            listOf(Fix(2, 7, "пошёл"), Fix(25, 29, "хлеб")),
            fixesOf("я пошол в магазин. Купил хлеп") { answers[it] },
        )
        // «…» против «...» — это нормализация токенизатора, а не ошибка человека.
        assertEquals(emptyList<Fix>(), fixesOf("Wait… what") { "Wait... what" })
    }

    /** Переписанное предложение — галлюцинация: его не трогаем совсем. */
    @Test
    fun rewrittenSentenceIsSkipped() {
        assertEquals(
            emptyList<Fix>(),
            fixesOf("This are a test of the checker today") { "Posted in some other words entirely here" },
        )
    }

    @Test
    fun tailStaysWithTheWriter() {
        assertEquals("Купил хлеб", keepTail("купил хлеп", "Купил хлеб."))
        assertEquals("Как дела?", keepTail("Как дела?", "Как дела?."))
        assertEquals("Привет!", keepTail("Привет.", "Привет!"))
        assertEquals("Ура!", keepTail("Ура!", "Ура"))
    }

    @Test
    fun sentencesSplitOnStopsAndLines() {
        val text = "Первое. Второе!\n  Третье  "
        assertEquals(listOf("Первое.", "Второе!", "Третье"), sentences(text).map { text.substring(it) })
    }

    @Test
    fun rolesByFileName() {
        assertEquals("encoder.onnx", grammarRole("encoder_model_quantized.onnx"))
        assertEquals("decoder.onnx", grammarRole("decoder_model (1).onnx"))
        assertEquals("decoder_past.onnx", grammarRole("decoder_with_past_model.onnx"))
        assertEquals("model.onnx", grammarRole("model_int8.onnx"))
        assertEquals("spm.model", grammarRole("sentencepiece.bpe.model"))
        assertEquals("tokenizer.json", grammarRole("tokenizer (2).json"))
        assertNull(grammarRole("decoder_model_merged_quantized.onnx"))
        assertNull(grammarRole("tokenizer_config.json"))
        assertNull(grammarRole("README.md"))
    }

    /**
     * Каталог ставится: каждый файл строки кому-то нужен, вместе они — целая модель, а главный
     * файл у всех разного веса — по нему установленная модель и узнаётся.
     */
    @Test
    fun catalogIsInstallable() {
        assertEquals(GRAMMAR_MODELS.size, GRAMMAR_MODELS.map { it.repo }.toSet().size)
        GRAMMAR_MODELS.forEach { model ->
            val roles = model.files.map { grammarRole(it.path.substringAfterLast('/')) }
            assertTrue(model.repo, null !in roles)
            assertTrue(model.repo, grammarComplete(roles.filterNotNull().toSet()))
            assertTrue(model.repo, model.languages.isNotEmpty() && model.files.all { it.bytes > 0 })
        }
        val main = GRAMMAR_MODELS.map { model ->
            model.files.first { grammarRole(it.path.substringAfterLast('/')) in listOf("encoder.onnx", "model.onnx") }.bytes
        }
        assertEquals(main.size, main.toSet().size)
    }

    @Test
    fun `раздутый ответ отбрасывается до сравнения`() {
        // Таблица сравнения на таком ответе заняла бы гигабайты.
        val sentence = "а б ".repeat(1_000).trim()
        assertEquals(emptyList<Fix>(), fixesOf(sentence) { "в г ".repeat(200_000).trim() })
    }

    @Test
    fun `номер слова из чужого словаря не заказывает память`() {
        assertArrayEquals(arrayOf("а", null, "б"), piecesById(mapOf("а" to 0, "б" to 2)))
        assertThrows(IllegalArgumentException::class.java) { piecesById(mapOf("а" to Int.MAX_VALUE - 8)) }
        assertThrows(IllegalArgumentException::class.java) { piecesById(mapOf("а" to -1)) }
    }
}

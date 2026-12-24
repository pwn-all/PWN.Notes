package com.pwnall.note

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class TokenizerTest {
    private fun resource(name: String): Tokenizer =
        Tokenizer.fromJson(javaClass.getResource("/tokenizer/$name")!!.readText())

    /**
     * Крошечные токенизаторы, собранные библиотекой HuggingFace; ожидаемые номера — её же.
     * Unigram: Metaspace, «</s>» в конце, неизвестные знаки склеиваются в один «<unk>», а
     * Replace со строкой (не регуляркой) « {2,}» ничего не находит — буквальный шаблон.
     */
    @Test
    fun `регулярка Replace — только та, что у моделей каталога`() {
        val json = javaClass.getResource("/tokenizer/unigram.json")!!.readText()
        val regex = json.replace(""""pattern":{"String":" {2,}"}""", """"pattern":{"Regex":" {2,}"}""")
        assertEquals(listOf(6, 13, 14, 1), Tokenizer.fromJson(regex).encode("hello  world!").toList())
        // Катастрофический шаблон из чужой модели вешал бы проверку текста: такую модель не берём.
        val evil = json.replace(""""pattern":{"String":" {2,}"}""", """"pattern":{"Regex":"(a+)+$"}""")
        assertThrows(IllegalArgumentException::class.java) { Tokenizer.fromJson(evil) }
    }

    /** Замены подряд, каждая вдвое длиннее: без предела короткое предложение раздулось бы на всю память. */
    @Test
    fun `раздувающая нормализация — отказ`() {
        val json = Json.parseToJsonElement(javaClass.getResource("/tokenizer/unigram.json")!!.readText()).jsonObject
        fun with(steps: List<String>) = Tokenizer.fromJson(
            JsonObject(json + ("normalizer" to Json.parseToJsonElement("""{"type":"Sequence","normalizers":[${steps.joinToString()}]}"""))).toString(),
        )
        fun replace(to: String) = """{"type":"Replace","pattern":{"String":"a"},"content":"$to"}"""
        assertThrows(IllegalArgumentException::class.java) { with(List(17) { replace("aa") }).encode("a") }
        assertThrows(IllegalArgumentException::class.java) { with(listOf(replace("b".repeat(1_000)))) }
    }

    @Test
    fun unigramLikeT5() {
        val t5 = resource("unigram.json")
        assertEquals(listOf(6, 13, 14, 1), t5.encode("hello world!").toList())
        assertEquals(listOf(6, 3, 15, 2, 12, 1), t5.encode("hello  wörld").toList())
        assertEquals(listOf(3, 7, 2, 10, 1), t5.encode("hwo").toList())
        // Служебное слово в тексте режется до модели и остаётся самим собой.
        assertEquals(listOf(1, 6, 1), t5.encode("</s>hello").toList())
        assertEquals("hello world!", t5.decode(intArrayOf(6, 13, 14, 1)))
    }

    /** BPE по байтам с обёрткой RoBERTa: буква вне словаря распадается на свои байты. */
    @Test
    fun byteLevelBpeLikeBart() {
        val bart = resource("bpe.json")
        assertEquals(listOf(265, 256, 261, 264), bart.encode("hi there").toList())
        assertEquals(listOf(265, 256, 220, 261, 127, 102, 264), bart.encode("hi  thereé").toList())
        assertEquals(listOf(265, 141, 239, 264), bart.encode("ё").toList())
        assertEquals("hi  thereé", bart.decode(intArrayOf(265, 256, 220, 261, 127, 102, 264)))
    }

    /**
     * Сверка с HuggingFace на настоящих файлах моделей. Их в репозитории нет — тест идёт, если
     * `GEC_MODELS` указывает на папку с моделями, где рядом с файлами токенизатора лежит
     * `reference.json`: `[{"text": …, "ids": […]}]`, номера от библиотеки tokenizers.
     */
    @Test
    fun matchesHuggingFaceOnRealModels() {
        val root = System.getenv("GEC_MODELS")?.let(::File)
        assumeTrue("GEC_MODELS не задан", root != null && root.isDirectory)
        var checked = 0
        val wrong = ArrayList<String>()
        for (dir in root!!.listFiles().orEmpty().sortedBy { it.name }) {
            val reference = File(dir, "reference.json").takeIf { it.isFile } ?: continue
            val tokenizer = load(dir)
            for (case in Json.parseToJsonElement(reference.readText()).jsonArray) {
                val text = case.jsonObject.getValue("text").jsonPrimitive.content
                val ids = case.jsonObject.getValue("ids").jsonArray.map { it.jsonPrimitive.int }
                val got = tokenizer.encode(text).toList()
                if (got != ids) wrong += "${dir.name}: «$text»\n  hf  $ids\n  our $got"
                checked++
            }
        }
        assumeTrue("нет ни одного reference.json", checked > 0)
        assertEquals("из $checked не совпали:\n" + wrong.joinToString("\n"), 0, wrong.size)
    }

    /** Токенизатор из папки с файлами под их исходными именами — как они лежат в репозитории. */
    private fun load(dir: File): Tokenizer {
        val json = File(dir, "tokenizer.json")
        if (json.isFile) return Tokenizer.fromJson(json.readText())
        val vocab = File(dir, "vocab.json")
        if (vocab.isFile) return Tokenizer.fromBpeFiles(vocab.readText(), File(dir, "merges.txt").readText())
        val model = dir.listFiles().orEmpty().first { it.name.endsWith(".model") }
        return Tokenizer.fromSentencePiece(model.readBytes(), File(dir, "dict.txt").takeIf { it.isFile }?.readLines())
    }
}

package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightTest {

    /** Куски исходника, помеченные заданной ролью. */
    private fun parts(code: String, lang: String, token: Token): List<String> =
        highlight(code, lang).filter { it.token == token }.map { code.substring(it.start, it.end) }

    private fun assertNoOverlap(code: String, lang: String) {
        val spans = highlight(code, lang).sortedBy { it.start }
        spans.zipWithNext { a, b ->
            assertTrue("пересечение $a и $b", a.end <= b.start)
        }
        spans.forEach {
            assertTrue("границы $it вне текста длиной ${code.length}", it.start in 0..code.length)
            assertTrue("границы $it вне текста длиной ${code.length}", it.end in it.start..code.length)
        }
    }

    @Test
    fun `неизвестный язык не подсвечивается`() {
        assertTrue(highlight("fun main() {}", "brainfuck").isEmpty())
    }

    @Test
    fun `все языки на месте`() {
        assertEquals(
            // mermaid и math — не языки программирования, но живут тем же блоком кода:
            // схема и формула выбираются в том же меню и рисуются в просмотре разметки.
            listOf("kotlin", "rust", "python", "php", "json", "csharp", "mermaid", "math"),
            LANGS.map { it.key },
        )
    }

    @Test
    fun `kotlin - ключевые слова, типы и подписи`() {
        val code = "@Composable\nprivate fun greet(name: String): Int = 42"
        assertTrue("fun" in parts(code, "kotlin", Token.KEYWORD))
        assertTrue("private" in parts(code, "kotlin", Token.KEYWORD))
        assertTrue("String" in parts(code, "kotlin", Token.TYPE))
        assertEquals(listOf("@Composable"), parts(code, "kotlin", Token.META))
        assertEquals(listOf("42"), parts(code, "kotlin", Token.NUMBER))
        assertNoOverlap(code, "kotlin")
    }

    @Test
    fun `kotlin - тройные кавычки переживают перевод строки`() {
        val code = "val x = \"\"\"первая\nвторая\"\"\"\nval y = 1"
        assertEquals(listOf("\"\"\"первая\nвторая\"\"\""), parts(code, "kotlin", Token.STRING))
        assertNoOverlap(code, "kotlin")
    }

    @Test
    fun `ключевое слово внутри строки не подсвечивается`() {
        val code = "s = \"fun class val\""
        assertTrue(parts(code, "kotlin", Token.KEYWORD).isEmpty())
        assertEquals(listOf("\"fun class val\""), parts(code, "kotlin", Token.STRING))
    }

    @Test
    fun `экранированная кавычка не закрывает строку`() {
        val code = "\"a\\\"b\" fun"
        assertEquals(listOf("\"a\\\"b\""), parts(code, "kotlin", Token.STRING))
        assertEquals(listOf("fun"), parts(code, "kotlin", Token.KEYWORD))
    }

    @Test
    fun `блочный комментарий поглощает всё внутри`() {
        val code = "/* fun class */ fun"
        assertEquals(listOf("/* fun class */"), parts(code, "kotlin", Token.COMMENT))
        assertEquals(listOf("fun"), parts(code, "kotlin", Token.KEYWORD))
    }

    @Test
    fun `незакрытый блочный комментарий тянется до конца`() {
        val code = "code /* хвост"
        assertEquals(listOf("/* хвост"), parts(code, "kotlin", Token.COMMENT))
        assertNoOverlap(code, "kotlin")
    }

    @Test
    fun `rust - атрибут и типы`() {
        val code = "#[derive(Debug)]\nfn main() { let v: Vec<u8> = Vec::new(); }"
        assertEquals(listOf("#[derive(Debug)]"), parts(code, "rust", Token.META))
        assertTrue("fn" in parts(code, "rust", Token.KEYWORD))
        assertTrue("u8" in parts(code, "rust", Token.TYPE))
        assertNoOverlap(code, "rust")
    }

    @Test
    fun `python - решётка это комментарий, а не атрибут`() {
        val code = "# заметка\n@cache\ndef f(x: int) -> str: return 'ok'"
        assertEquals(listOf("# заметка"), parts(code, "python", Token.COMMENT))
        assertEquals(listOf("@cache"), parts(code, "python", Token.META))
        assertTrue("def" in parts(code, "python", Token.KEYWORD))
        assertTrue("int" in parts(code, "python", Token.TYPE))
        assertEquals(listOf("'ok'"), parts(code, "python", Token.STRING))
    }

    @Test
    fun `python - у блочных комментариев нет, косые черты остаются текстом`() {
        val code = "a = 1 / 2  // не комментарий"
        assertTrue(parts(code, "python", Token.COMMENT).isEmpty())
    }

    @Test
    fun `php - переменные и обе формы комментария`() {
        val code = "<?php\n// один\n# два\n\$name = 'Аня';"
        assertEquals(listOf("// один", "# два"), parts(code, "php", Token.COMMENT))
        assertEquals(listOf("\$name"), parts(code, "php", Token.META))
        assertEquals(listOf("'Аня'"), parts(code, "php", Token.STRING))
    }

    @Test
    fun `json - только строки, числа и три литерала`() {
        val code = """{"on": true, "n": 3.14, "s": "текст", "z": null}"""
        assertEquals(listOf("true", "null"), parts(code, "json", Token.KEYWORD))
        assertEquals(listOf("3.14"), parts(code, "json", Token.NUMBER))
        assertEquals(listOf("\"on\"", "\"n\"", "\"s\"", "\"текст\"", "\"z\""), parts(code, "json", Token.STRING))
        assertNoOverlap(code, "json")
    }

    @Test
    fun `json - апостроф строкой не считается`() {
        val code = """{"it's": 1}"""
        assertEquals(listOf("\"it's\""), parts(code, "json", Token.STRING))
    }

    @Test
    fun `csharp - атрибут в начале строки, индексация нет`() {
        val code = "[Serializable]\npublic class A { int x = arr[0]; }"
        assertEquals(listOf("[Serializable]"), parts(code, "csharp", Token.META))
        assertTrue("public" in parts(code, "csharp", Token.KEYWORD))
        assertTrue("class" in parts(code, "csharp", Token.KEYWORD))
        assertTrue("int" in parts(code, "csharp", Token.TYPE))
        assertNoOverlap(code, "csharp")
    }

    @Test
    fun `пустой код не даёт спанов`() {
        LANGS.forEach { assertTrue(it.key, highlight("", it.key).isEmpty()) }
    }

    @Test
    fun `спаны не пересекаются ни в одном языке`() {
        val samples = mapOf(
            "kotlin" to "fun f() { val s = \"a\"; /* c */ } // хвост",
            "rust" to "fn main() { let s = \"a\"; /* c */ } // хвост",
            "python" to "def f():\n    s = 'a'  # хвост",
            "php" to "<?php \$x = \"a\"; /* c */ // хвост",
            "json" to "{\"a\": [1, 2, true]}",
            "csharp" to "[Attr]\nvoid F() { var s = \"a\"; /* c */ } // хвост",
        )
        samples.forEach { (lang, code) -> assertNoOverlap(code, lang) }
    }

    @Test
    fun `незакрытая одинарная кавычка не съедает остаток файла`() {
        val code = "val s = 'a\nfun next() = 1"
        // Первый `val` — настоящее ключевое слово; важно, что `fun` за оборванной кавычкой уцелел.
        assertEquals(listOf("val", "fun"), parts(code, "kotlin", Token.KEYWORD))
    }
}

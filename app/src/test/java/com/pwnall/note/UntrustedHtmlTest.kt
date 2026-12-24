package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Чужой HTML. Печать в PDF берёт из блока только разметку по списку: свои теги редактора доезжают
 * как есть, чужие печатаются текстом, а незакрытое не перетекает на соседние заметки. Разбор
 * ввоза и выгрузки на тысячах незакрытых тегов не уходит в квадрат.
 */
class UntrustedHtmlTest {

    /** PDF защищённой заметки: картинка ищется по здешнему имени, наружу идёт имя без суффикса, пропавшая — названа. */
    @Test
    fun `печать берёт картинки защищённой заметки и называет непрочитанные`() {
        val blocks = listOf(
            Block(type = BlockType.IMAGE, file = "scan.jpg.enc"),
            Block(type = BlockType.IMAGE, file = "lost.jpg.enc"),
            Block(type = BlockType.FILE, file = "акт.pdf.enc"),
        )
        val missing = mutableListOf<String>()
        val html = notesToPrintHtml(listOf(Note(body = blocks.encode())), { missing += it }) { name ->
            "data:image/jpeg;base64,AA".takeIf { name == "scan.jpg.enc" }
        }
        assertEquals(1, Regex("<img src=\"data:").findAll(html).count())
        assertEquals(listOf("lost.jpg.enc"), missing)
        assertTrue(html, "<p>акт.pdf</p>" in html)
    }

    /** Страница печати лежит в памяти целиком: сотни снимков её кончали, и PDF не выходил вовсе. */
    @Test
    fun `картинки сверх предела в печать не идут и названы, а текст остаётся`() {
        val notes = (1..4).map { Note(body = listOf(Block(html = "текст $it"), Block(type = BlockType.IMAGE, file = "$it.jpg")).encode()) }
        val missing = mutableListOf<String>()
        val read = mutableListOf<String>()
        val html = notesToPrintHtml(notes, { missing += it }, room = 250) { name -> read += name; "data:".padEnd(100, 'A') }
        assertEquals(2, Regex("<img src=\"data:").findAll(html).count())
        assertEquals(listOf("3.jpg", "4.jpg"), missing)
        assertTrue(html, (1..4).all { "<p>текст $it</p>" in html })
        // После первой не вошедшей остальные не читаются: каждая — это расшифровка и сжатие впустую.
        assertEquals(listOf("1.jpg", "2.jpg", "3.jpg"), read)
        // Предел по умолчанию — от кучи: обычную заметку он не трогает.
        assertEquals(4, Regex("<img ").findAll(notesToPrintHtml(notes, { missing += it }) { "data:" }).count())
    }

    @Test
    fun `разметка редактора печатается как есть`() {
        val html = "<b>b</b> <i>i</i> <u>u</u> <tt>m</tt> x<sup>2</sup>y<sub>3</sub><br>" +
            "<span style=\"background-color:#FFF59D;\"><span style=\"color:#1C1B1F;\">h</span></span>"
        assertEquals(
            "<b>b</b> <i>i</i> <u>u</u> <tt>m</tt> x<sup>2</sup>y<sub>3</sub><br>" +
                "<span style=\"background-color:#fff59d\"><span style=\"color:#1c1b1f\">h</span></span>",
            printableHtml(html),
        )
        assertEquals("<s>s</s>", printableHtml("<span style=\"text-decoration:line-through;\">s</span>"))
    }

    @Test
    fun `ссылки только на сеть, почту и телефон`() {
        assertEquals(
            "<a href=\"https://x.org/?a=1&amp;b=2\">l</a> <a href=\"mailto:a@b.c\">m</a>",
            printableHtml("<a href=\"https://x.org/?a=1&amp;b=2\">l</a> <a href=\"mailto:a@b.c\">m</a>"),
        )
        // Другая схема или адрес без неё — только подпись, без ссылки.
        assertEquals("l", printableHtml("<a href=\"&#106;avascript:x\">l</a>"))
        assertEquals("l", printableHtml("<a href=\"example.com\">l</a>"))
    }

    @Test
    fun `чужие теги печатаются текстом`() {
        assertEquals(
            "&lt;style&gt;.note{display:none}&lt;/style&gt;&lt;img src=\"content://x\"&gt;",
            printableHtml("<style>.note{display:none}</style><img src=\"content://x\">"),
        )
        // Из стиля вставленного текста остаётся только цвет, обёртки абзацев пропадают.
        assertEquals("x", printableHtml("<span style=\"font-size:9em\">x</span>"))
        assertEquals(
            "<span style=\"color:#ff0000\">x</span>",
            printableHtml("<p dir=\"ltr\"><span style=\"font-size:1.50em;color:#FF0000;\">x</span></p>"),
        )
        assertEquals("a &lt; b &gt; c, d &lt; e", printableHtml("a < b > c, d < e"))
    }

    @Test
    fun `незакрытое закрывается в конце блока`() {
        assertEquals("<a href=\"https://x\"><b>y</b></a>", printableHtml("<a href=\"https://x\"><b>y"))
        assertEquals("<b><i>x</i></b>", printableHtml("<b><i>x</b></i>"))
    }

    @Test
    fun `тысячи незакрытых тегов разбираются быстро`() {
        val started = System.nanoTime()
        printableHtml("<".repeat(200_000))
        printableHtml("<b>".repeat(100_000) + "</i>".repeat(100_000))
        inlineToMarkdown("<a href=\"x\">".repeat(40_000))
        htmlToBlocks("<table><tr><td>".repeat(20_000) + "<pre>".repeat(20_000))
        htmlToBlocks("<en-media".repeat(40_000) + "<img".repeat(40_000) + "<b".repeat(40_000) + ">")
        parseNotionPage("<title>".repeat(40_000), "x.html") { null }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("разбор шёл $ms мс", ms < 5_000)
    }
}

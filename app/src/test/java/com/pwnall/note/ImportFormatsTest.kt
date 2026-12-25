package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException

class ImportFormatsTest {

    private fun text(note: ImportedNote) = note.blocks.map { it.html.htmlToPlainText() }

    // ------------------------------------------------------------------ HTML

    @Test
    fun `оставляет только наш набор пометок`() {
        assertEquals("а <b>б</b> <i>в</i> г", keepInline("""<span style="x">а <strong>б</strong> <em>в</em> г</span>"""))
        val cases = mapOf(
            "<u>а</u> <ins>б</ins>" to "<u>а</u> <u>б</u>",
            "<s>а</s> <strike>б</strike> <del>в</del>" to "<s>а</s> <s>б</s> <s>в</s>",
            "H<sub>2</sub>O и x<SUP>2</SUP>" to "H<sub>2</sub>O и x<sup>2</sup>",
            "<mark>а</mark>" to highlightHtml("а"),
            "<mark class=\"highlight-red\">а</mark>" to "а",
            "<mark class=\"highlight-yellow_background\">а</mark>" to highlightHtml("а"),
            "<font color=\"red\">а</font> <samp>б</samp>" to "а б",
        )
        assertEquals(cases.values.toList(), cases.keys.map { keepInline(it) })
    }

    /** Стили — как их пишут сами: Keep, Evernote (старый и новый), Google Docs и Notion. */
    @Test
    fun `оформление из стиля остаётся оформлением`() {
        val cases = mapOf(
            """<span style="font-size:7.2pt;font-family:'Google Sans';font-weight:700;font-style:normal;text-decoration:none;">а</span>""" to "<b>а</b>",
            """<span style="font-size:7.2pt;font-weight:400;font-style:italic;text-decoration:none;">а</span>""" to "<i>а</i>",
            """<span style="font-weight:400;font-style:normal;text-decoration:underline;">а</span>""" to "<u>а</u>",
            """<span style="text-decoration: line-through; color: rgb(1, 2, 3);">а</span>""" to "<s>а</s>",
            """<span style="background-color: rgb(255, 250, 165);-evernote-highlight:true;">а</span>""" to highlightHtml("а"),
            """<span style="--en-highlight:yellow;background-color: #ffef9e;">а</span>""" to highlightHtml("а"),
            """<span style="background-color: rgb(255, 255, 255);">а</span>""" to "а",
            """<span style="border-bottom:0.05em solid">а</span>""" to "<u>а</u>",
            """<b style="font-weight:normal;" id="docs-internal-guid-1"><span style="font-weight:700">а</span> б</b>""" to "<b>а</b> б",
        )
        assertEquals(cases.values.toList(), cases.keys.map { keepInline(it) })
    }

    /** Пометка чужого HTML живёт за границей строки, а у нас строка — отдельный блок. */
    @Test
    fun `пометка на несколько строк есть в каждой и нигде не остаётся открытой`() {
        fun lines(html: String) = htmlToBlocks(html).first.map { it.html }
        assertEquals(listOf("<b>а</b>", "<b>б</b>", "в"), lines("<div><b>а<br/><br/>б<br/></b></div><div>в</div>"))
        assertEquals(listOf("<b><i>а</i></b>", "<i>б</i>"), lines("<div><b><i>а</b></div><div>б</i></div>"))
        assertEquals(listOf("а", "<b>б</b>"), lines("</b></span><p>а</p><p><b>б"))
        assertEquals(
            listOf("<b>а </b><a href=\"https://e.org\"><b>б</b></a><b> в</b>"),
            lines("<b>а <a href=\"https://e.org\">б</a> в</b>"),
        )
    }

    @Test
    fun `отметка в ячейке таблицы и флажок HTML не пропадают`() {
        val cells = """<table><caption>Дела</caption><tr><td><en-todo checked="true"/>а</td><td><en-todo/>б</td></tr>
            <tr><td><div class="checkbox checkbox-on"></div></td><td><div class="checkbox checkbox-off"></div></td></tr></table>"""
        val (blocks, lost) = htmlToBlocks(cells)
        assertEquals(listOf(BlockType.TEXT, BlockType.TABLE), blocks.map { it.type })
        assertEquals("Дела", blocks[0].html)
        assertEquals(listOf(listOf("☑ а", "☐ б"), listOf("☑", "☐")), blocks[1].rows)
        assertEquals(emptyList<Loss>(), lost)
        val list = """<ul><li><input type="checkbox" checked="">а</li><li><input disabled="" type="checkbox">б</li><li>в</li></ul>"""
        assertEquals(
            listOf(BlockType.CHECK to true, BlockType.CHECK to false, BlockType.BULLET to false),
            htmlToBlocks(list).first.map { it.type to it.done },
        )
    }

    @Test
    fun `строки прочих блочных тегов не слипаются`() {
        val html = "<dl><dt>слово</dt><dd>значение</dd></dl><figure>раз</figure><figure>два</figure><center>три</center>"
        assertEquals(listOf("слово", "значение", "раз", "два", "три"), htmlToBlocks(html).first.map { it.html })
    }

    @Test
    fun `язык блока кода остаётся, если мы его знаем`() {
        fun lang(html: String) = htmlToBlocks(html).first.single().let { it.lang to it.html }
        assertEquals("python" to "x = 1", lang("""<pre class="code"><code class="language-Python" style="white-space:pre-wrap">x = 1</code></pre>"""))
        assertEquals("" to "x = 1", lang("""<pre class="code"><code class="language-Plain Text">x = 1</code></pre>"""))
        assertEquals("json" to "{}\n1", lang("""<pre class="language-json">{}<br/>1</pre>"""))
        assertEquals("" to "", htmlToBlocks("<pre></pre>").first.single().let { it.lang to it.html })
    }

    @Test
    fun `сущности раскрываются`() {
        assertEquals("<a> & \"б\" —", "&lt;a&gt; &amp; &quot;б&quot; &#8212;".decodeEntities())
        assertEquals("À propos — «é», ¼ m², ÿ…", "&Agrave; propos &mdash; &laquo;&eacute;&raquo;, &frac14;&nbsp;m&sup2;, &yuml;&hellip;".decodeEntities())
        // Раскрытое второй раз не раскрывается, незнакомое остаётся как было.
        assertEquals("&lt; &lt; &неизвестная; &foo; &#x110000; & б", "&amp;lt; &#38;lt; &неизвестная; &foo; &#x110000; & б".decodeEntities())
    }

    @Test
    fun `таблица становится блоком таблицы`() {
        val html = "<table><tr><th>Имя</th><th>Возраст</th></tr><tr><td>Аня</td><td>30</td></tr></table>"
        val (blocks, _) = htmlToBlocks(html)
        assertEquals(1, blocks.size)
        assertEquals(BlockType.TABLE, blocks[0].type)
        assertEquals(listOf(listOf("Имя", "Возраст"), listOf("Аня", "30")), blocks[0].rows)
    }

    @Test
    fun `блок кода сохраняет переводы строк`() {
        val (blocks, _) = htmlToBlocks("<pre>fun main() {\n    println(1)\n}</pre>")
        assertEquals(BlockType.CODE, blocks.single().type)
        assertEquals("fun main() {\n    println(1)\n}", blocks.single().html.htmlToPlainText())
    }

    /** Строки кода записывают и тегами: `<br>` или `<div>` на каждую. Прежде такие строки слипались в одну. */
    @Test
    fun `блок кода сохраняет строки, разделённые тегами`() {
        val cases = mapOf(
            "a<br>b<br/>c" to "a\nb\nc",
            "a<br><br>  b" to "a\n\n  b",
            "<code>if (a &lt; b)<br>\treturn</code>" to "if (a < b)\n\treturn",
            "<div>a</div><div>  b</div><div><br></div><div>c</div>" to "a\n  b\n\nc",
            "<p>a<br></p><p>b</p>" to "a\nb",
            "<ol><li>a</li><li>b</li></ol>" to "a\nb",
            // Перевод строки между тегами — вёрстка: строка от него одна, а не две.
            "\n  <div>a</div>\n  <div>b</div>\n" to "a\nb",
            "<div>a</div>\n<div><br></div>\n<div>b</div>" to "a\n\nb",
            "<div>a</div>\n\n<div>b</div>" to "a\n\nb",
            // Как было: строки делит сам текст.
            "a\n\n  b\n" to "a\n\n  b\n",
            "<span>a</span>\n<span>b</span>" to "a\nb",
            "&lt;br&gt;&lt;div&gt;" to "<br><div>",
        )
        cases.forEach { (html, code) ->
            val block = htmlToBlocks("<pre>$html</pre>").first.single()
            assertEquals(html, BlockType.CODE to code, block.type to block.html.htmlToPlainText())
        }
    }

    @Test
    fun `чек-бокс Evernote читается вместе с состоянием`() {
        val html = """<div><en-todo checked="true"/>готово</div><div><en-todo/>нет</div>"""
        val (blocks, _) = htmlToBlocks(html)
        assertEquals(listOf(BlockType.CHECK, BlockType.CHECK), blocks.map { it.type })
        assertEquals(listOf(true, false), blocks.map { it.done })
        assertEquals(listOf("готово", "нет"), blocks.map { it.html })
    }

    /** Строки как есть в HTML: вид (у заголовка — с уровнем, у сделанного — с отметкой) и текст. */
    private fun lines(blocks: List<Block>) = blocks.map { block ->
        block.type.name + (if (block.level > 0) "${block.level}" else "") + (if (block.done) "+" else "") + " " + block.html
    }

    @Test
    fun `заголовки, списки и цитаты остаются собой`() {
        val cases = listOf(
            "<h1>План</h1><p>а</p><h3 style=\"x\"><b>Шаг</b></h3>б" to listOf("HEAD1 План", "TEXT а", "HEAD3 <b>Шаг</b>", "TEXT б"),
            "<ul><li>а</li><li>б</li></ul><p>в</p>" to listOf("BULLET а", "BULLET б", "TEXT в"),
            "<OL><LI>а</LI><LI>б</LI></OL>в" to listOf("NUMBER а", "NUMBER б", "TEXT в"),
            // Так пишет Evernote: строка пункта — в своём теге, и абзацев в пункте бывает несколько.
            "<ul>\n<li>\n<div>а</div>\n</li><li><p>б</p><p>ещё</p></li></ul>" to listOf("BULLET а", "BULLET б", "TEXT ещё"),
            // Пункты без закрытия и без списка.
            "<ul><li>а<li>б<li></ul><p>в</p>" to listOf("BULLET а", "BULLET б", "TEXT в"),
            "<li>а</li>б" to listOf("BULLET а", "TEXT б"),
            "<blockquote><p>а</p><ul><li>б</li></ul>в</blockquote>г" to listOf("QUOTE а", "BULLET б", "QUOTE в", "TEXT г"),
            "<ul><li><h2>а</h2>б</li></ul>" to listOf("HEAD2 а", "TEXT б"),
            // Похожие имена строку не начинают.
            "а<link rel=\"x\">б" to listOf("TEXT аб"),
        )
        cases.forEach { (html, expected) ->
            val (blocks, lost) = htmlToBlocks(html)
            assertEquals(html, expected, lines(blocks))
            assertEquals(html, emptyList<Loss>(), lost)
        }
    }

    @Test
    fun `вложенный список становится плоским, и отчёт это называет`() {
        val (blocks, lost) = htmlToBlocks("<ol><li>а<ul><li>б</li><li><div>в</div></li></ul></li><li>г</li></ol><p>д</p>")
        assertEquals(listOf("NUMBER а", "BULLET б", "BULLET в", "NUMBER г", "TEXT д"), lines(blocks))
        assertEquals(listOf(Loss(R.string.import_lost_levels)), lost)
    }

    @Test
    fun `список дел читается вместе с состоянием в любой записи`() {
        val expected = listOf("CHECK+ а", "CHECK б", "TEXT в")
        listOf(
            // Прежний Evernote, он же в списке, нынешний Evernote и Notion.
            "<div><en-todo checked=\"true\"/>а</div><div><en-todo checked=\"false\"/>б</div>в",
            "<ul><li><div><en-todo checked=\"true\"/>а</div></li><li><en-todo/>б</li></ul>в",
            """<ul style="--en-todo:true;"><li style="--en-checked:true;"><div>а</div></li><li style="--en-checked:false;"><div>б</div></li></ul>в""",
            """<ul class="to-do-list"><li><div class="checkbox checkbox-on"></div><span class="to-do-children-checked">а</span></li></ul>""" +
                """<ul class="to-do-list"><li><div class="checkbox checkbox-off"></div><span>б</span><div class="indented"></div></li></ul>в""",
        ).forEach { assertEquals(it, expected, lines(htmlToBlocks(it).first)) }
    }

    @Test
    fun `картинка в пункте и в заголовке не отнимает у текста его вида`() {
        val (blocks, _) = htmlToBlocks("<h2><img src=\"a.png\">а</h2><ol><li><div><img src=\"b.png\"></div><div>б</div></li></ol>") { it }
        assertEquals(listOf("IMAGE ", "HEAD2 а", "IMAGE ", "NUMBER б"), lines(blocks))
    }

    @Test
    fun `enex и notion доносят заголовки и списки`() {
        val body = "<h1>План</h1><ol><li><div>Билеты</div></li><li><div>Оплата</div></li></ol><ul><li>Паспорт</li></ul>"
        val expected = listOf("HEAD1 План", "NUMBER Билеты", "NUMBER Оплата", "BULLET Паспорт")
        val enex = "<en-export><note><title>Поездка</title><content><![CDATA[<en-note>$body</en-note>]]></content></note></en-export>"
        val notion = "<title>Поездка</title><article><div class=\"page-body\">$body</div></article>"
        assertEquals(expected, lines(parseEnex(enex.toByteArray()).single().blocks))
        assertEquals(expected, lines(parseNotionPage(notion, "Поездка.html") { null }.blocks))
    }

    @Test
    fun `ненайденное вложение попадает в потери`() {
        val (blocks, lost) = htmlToBlocks("""<div><en-media hash="abc" type="image/png"/></div>""")
        assertTrue(blocks.isEmpty())
        assertEquals(listOf(Loss(R.string.import_lost_attachment, "abc")), lost)
    }

    @Test
    fun `найденное вложение становится картинкой`() {
        val (blocks, lost) = htmlToBlocks("""<div><en-media hash="abc"/></div>""") { "abc.png" }
        assertEquals(BlockType.IMAGE, blocks.single().type)
        assertEquals("abc.png", blocks.single().file)
        assertTrue(lost.isEmpty())
    }

    @Test
    fun `ссылки остаются ссылками, а чужие адреса попадают в потери`() {
        val (blocks, lost) = htmlToBlocks(
            """<div>см. <a rel="x" href="https://e.org/?a=1&amp;b=2" class="y"><b>Договор</b></a> и <A HREF='mailto:a@b.c'>почта</A></div>
            <div><a href="tel:+123">звонок</a>, <a href="evernote:///view/1/">заметка</a>, <a name="z">якорь</a></div>""",
        )
        assertEquals(
            listOf(
                "см. <a href=\"https://e.org/?a=1&amp;b=2\"><b>Договор</b></a> и <a href=\"mailto:a@b.c\">почта</a>",
                "<a href=\"tel:+123\">звонок</a>, заметка, якорь",
            ),
            blocks.map { it.html },
        )
        assertEquals(listOf(Loss(R.string.import_lost_links, "1 (evernote:///view/1/)")), lost)
    }

    @Test
    fun `враждебный адрес не становится ссылкой и не дописывает атрибутов`() {
        val hostile = listOf(
            "<a href=\"javascript:alert(1)\">x</a>",
            "<a href=\"&#106;avascript:alert(1)\">x</a>",
            "<a href=\" JaVaScRiPt:alert(1)\">x</a>",
            "<a href=\"data:text/html,&lt;script&gt;\">x</a>",
            "<a href=\"file:///sdcard/a\">x</a>",
            "<a href=\"intent://a#Intent;end\">x</a>",
        )
        hostile.forEach { html ->
            val (blocks, lost) = htmlToBlocks("<p>$html</p>")
            assertEquals(html, listOf("x"), blocks.map { it.html })
            assertEquals(html, 1, lost.size)
        }
        // Кавычка и скобки из адреса остаются в адресе: сущностью в кавычках, буквой в одинарных.
        listOf(
            "<a href=\"https://e.org/&quot; onclick=&quot;x&lt;b&gt;\">x</a>",
            "<a href='https://e.org/\" onclick=\"x&lt;b&gt;'>x</a>",
        ).forEach { html ->
            assertEquals(
                "<a href=\"https://e.org/&quot; onclick=&quot;x&lt;b&gt;\">x</a>",
                htmlToBlocks("<p>$html</p>").first.single().html,
            )
        }
        // Незакрытая ссылка кончается вместе со строкой.
        assertEquals(
            listOf("<a href=\"https://e.org\">x</a>", "y"),
            htmlToBlocks("<p><a href=\"https://e.org\">x</p><p>y</p>").first.map { it.html },
        )
    }

    @Test
    fun `ссылка вокруг строк, картинки и в ячейке не теряет адреса`() {
        val card = htmlToBlocks("<a href=\"https://e.org\"><div>Сайт</div><div><i>описание</i></div></a>")
        assertEquals(
            listOf("<a href=\"https://e.org\">Сайт</a>", "<a href=\"https://e.org\"><i>описание</i></a>"),
            card.first.map { it.html },
        )
        val picture = htmlToBlocks("<p><a href=\"https://e.org\"><img src=\"a.png\"></a></p>") { it }.first
        assertEquals(listOf("a.png" to "", "" to "<a href=\"https://e.org\">https://e.org</a>"), picture.map { it.file to it.html })
        // Ячейка — чистый текст: адрес стоит рядом, теги в неё не попадают, строки не слипаются.
        val table = htmlToBlocks(
            "<table><tr><td><b>Сайт</b></td><td><a href=\"https://e.org\">тут</a><br><a href=\"mailto:a@b.c\">a@b.c</a></td></tr></table>",
        ).first.single()
        assertEquals(listOf(listOf("Сайт", "тут (https://e.org)\na@b.c")), table.rows)
    }

    // ------------------------------------------------------------------ ENEX

    @Test
    fun `enex - ссылка сохраняет адрес, а непереносимая названа`() {
        val xml = """<en-export><note><title>Ссылки</title>
            <content><![CDATA[<en-note><div><a href="https://e.org/a?b=1&amp;c=2">Договор</a></div>
            <div><a href="javascript:alert(1)">кнопка</a></div></en-note>]]></content></note></en-export>"""
        val note = parseEnex(xml.toByteArray()).single()
        assertEquals(listOf("<a href=\"https://e.org/a?b=1&amp;c=2\">Договор</a>", "кнопка"), note.blocks.map { it.html })
        assertEquals(listOf(Loss(R.string.import_lost_links, "1 (javascript:alert(1))")), note.lost)
    }

    private val enex = """<?xml version="1.0" encoding="UTF-8"?>
        <en-export export-date="20260101T000000Z">
          <note>
            <title>Первая</title>
            <content><![CDATA[<en-note><div>текст <b>жирный</b></div><div><en-todo checked="true"/>дело</div></en-note>]]></content>
            <created>20240115T101500Z</created>
            <updated>20240116T101500Z</updated>
            <tag>работа</tag>
            <tag>личное</tag>
            <task><title>задача</title></task>
          </note>
          <note>
            <title>Вторая</title>
            <content><![CDATA[<en-note><div>ещё</div></en-note>]]></content>
            <created>20240117T101500Z</created>
          </note>
        </en-export>"""

    @Test
    fun `enex - две заметки, метки, даты`() {
        val notes = parseEnex(enex.toByteArray(), notebook = "Блокнот")
        assertEquals(listOf("Первая", "Вторая"), notes.map { it.title })
        // Метки переносятся все: раньше вторая пропадала и попадала в список потерь.
        assertEquals("работа, личное", notes[0].tag)
        assertEquals("Блокнот", notes[0].folder)
        assertEquals(parseEnexDate("20240115T101500Z"), notes[0].createdAt)
        assertEquals(parseEnexDate("20240116T101500Z"), notes[0].updatedAt)
        // Без <updated> время правки берётся от создания.
        assertEquals(notes[1].createdAt, notes[1].updatedAt)
    }

    @Test
    fun `enex - название и даты задачи не становятся заметкиными`() {
        val task = """<task><title>дело</title><created>20240501T000000Z</created><updated>20240502T000000Z</updated>
            <reminder><created>20240503T000000Z</created><updated>20240504T000000Z</updated></reminder></task>"""
        val note = parseEnex(
            """<en-export><note><title></title><content><![CDATA[<en-note><div>текст</div></en-note>]]></content>
            <created>20190115T101500Z</created><updated>20190116T101500Z</updated>$task</note></en-export>""".toByteArray(),
        ).single()
        assertEquals("", note.title)
        assertEquals(parseEnexDate("20190115T101500Z"), note.createdAt)
        assertEquals(parseEnexDate("20190116T101500Z"), note.updatedAt)
    }

    @Test
    fun `enex - тело разбирается в блоки`() {
        val note = parseEnex(enex.toByteArray()).first()
        assertEquals(listOf(BlockType.TEXT, BlockType.CHECK), note.blocks.map { it.type })
        assertEquals("текст <b>жирный</b>", note.blocks[0].html)
        assertTrue(note.blocks[1].done)
    }

    @Test
    fun `enex - потери названы поимённо`() {
        val note = parseEnex(enex.toByteArray()).first()
        assertEquals(listOf(Loss(R.string.import_lost_task)), note.lost)
    }

    @Test
    fun `enex - вложение склеивается с телом по md5`() {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val hash = md5Hex(bytes)
        val b64 = java.util.Base64.getEncoder().encodeToString(bytes)
        val xml = """<en-export><note><title>С картинкой</title>
            <content><![CDATA[<en-note><div><en-media hash="$hash" type="image/png"/></div></en-note>]]></content>
            <resource><data encoding="base64">$b64</data><mime>image/png</mime>
            <resource-attributes><file-name>кот.png</file-name></resource-attributes></resource>
            </note></en-export>"""
        val note = parseEnex(xml.toByteArray()).single()
        assertEquals(BlockType.IMAGE, note.blocks.single().type)
        assertEquals("$hash.png", note.blocks.single().file)
        assertTrue(note.attachments.containsKey("$hash.png"))
        assertTrue(note.lost.isEmpty())
    }

    /** Заметка целиком, как её пишет Evernote 10: атрибуты, блок кода, шифр, картинка в таблице и адреса в двух местах. */
    @Test
    fun `enex - атрибуты, код, шифр и картинка в таблице не пропадают молча`() {
        val png = java.util.Base64.getMimeEncoder().encodeToString(ByteArray(120) { it.toByte() })
        val hash = md5Hex(ByteArray(120) { it.toByte() })
        fun note(attributes: String) = parseEnex(
            ("""<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE en-export SYSTEM "http://xml.evernote.com/pub/evernote-export4.dtd">
<en-export export-date="20260112T090807Z" application="Evernote" version="10.101.2">
  <note>
    <title>Сервер</title>
    <created>20230510T101500Z</created>
    <updated>20240611T121314Z</updated>
    <note-attributes>
      <latitude>59.93</latitude>
      <longitude>30.31</longitude>
      <author>me@example.org</author>
      <source>desktop.win</source>
      $attributes
    </note-attributes>
    <content>
      <![CDATA[<?xml version="1.0" encoding="UTF-8" standalone="no"?><!DOCTYPE en-note SYSTEM "http://xml.evernote.com/pub/enml2.dtd"><en-note><div>До</div>""" +
                """<div style="--en-codeblock:true;--en-codeblockLanguage:python;box-sizing: border-box; padding: 8px;"><div>def f():</div><div>    return 1</div><div><br/></div><div>f()</div></div>""" +
                """<div>Пароль: <en-crypt hint="как обычно" cipher="AES" length="128">RU5DMCR2SQ/8U0qVD+xGDzmnMy6oAqeGr8h/g31V3E8g</en-crypt></div>""" +
                """<table><tr><td><en-media hash="$hash" type="image/png"/></td><td>схема</td></tr></table></en-note>]]>
    </content>
    <resource>
      <data encoding="base64">$png</data>
      <mime>image/png</mime>
      <resource-attributes>
        <source-url>https://example.org/pic.png</source-url>
        <file-name>схема.png?width=120&amp;crop=1</file-name>
      </resource-attributes>
    </resource>
  </note>
</en-export>""").toByteArray(),
        ).single()
        val plain = note("")
        assertEquals(
            listOf("TEXT До", "CODE def f():\n    return 1\n\nf()", "TEXT Пароль:", "TABLE ", "IMAGE "),
            lines(plain.blocks),
        )
        assertEquals("python", plain.blocks[1].lang)
        assertEquals("$hash.png", plain.blocks.last().file)
        assertEquals(listOf(Loss(R.string.import_lost_encrypted)), plain.lost)
        assertEquals(parseEnexDate("20240611T121314Z"), plain.updatedAt)
        assertTrue(Loss(R.string.import_lost_source) in note("<source-url>https://example.org/</source-url>").lost)
        val reminder = Loss(R.string.import_lost_reminder)
        assertTrue(reminder in note("<reminder-order>20220119T194010Z</reminder-order><reminder-time>20260301T080000Z</reminder-time>").lost)
        assertTrue(reminder in note("<reminder-order>1642621210467</reminder-order>").lost)
        assertFalse(reminder in note("<reminder-order>0</reminder-order>").lost)
        assertFalse(
            reminder in note("<reminder-time>20260301T080000Z</reminder-time><reminder-done-time>20260302T080000Z</reminder-done-time>").lost
        )
    }

    /** Замок ждёт ввоза: остановленный бросает разбор на месте, а не дочитывает блокнот — и битым файл из-за этого не числится. */
    @Test
    fun `остановленный ввоз бросает разбор посреди файла`() {
        fun parsed(stopAt: Int, parse: (() -> Unit) -> Unit): Int {
            var asked = 0
            assertThrows(CancellationException::class.java) { parse { if (++asked == stopAt) throw CancellationException() } }
            return asked
        }
        val enex = "<en-export>" + "<note><title>раз</title><content>x</content></note>".repeat(100) + "</en-export>"
        assertEquals(5, parsed(5) { alive -> parseEnex(enex.toByteArray(), alive = alive) { error("файл не битый") } })
        val standard = """{"items":[${List(100) { """{"content_type":"Note","uuid":"$it","content":{"text":"x"}}""" }.joinToString(",")}]}"""
        assertEquals(5, parsed(5) { alive -> parseStandardNotes(standard, alive) })
        assertEquals(100, parseStandardNotes(standard).size)
    }

    @Test
    fun `enex - битый xml не роняет разбор`() {
        assertTrue(parseEnex("<en-export><note><title>обрыв".toByteArray()).isEmpty())
    }

    // ------------------------------------------------------------------ Keep

    @Test
    fun `keep - текстовая заметка`() {
        val src = """{"title":"Покупки","textContent":"хлеб\nмолоко","isPinned":true,"isArchived":false,
            "createdTimestampUsec":1690514572858000,"userEditedTimestampUsec":1690866236591000,
            "labels":[{"name":"дом"}],"color":"BLUE"}"""
        val note = parseKeep(src) { null }!!
        assertEquals("Покупки", note.title)
        assertEquals(listOf("хлеб", "молоко"), text(note))
        assertTrue(note.pinned)
        assertEquals("дом", note.tag)
        assertEquals(1690514572858L, note.createdAt)
        assertTrue(Loss(R.string.import_lost_colour, "BLUE") in note.lost)
    }

    @Test
    fun `keep - список с состоянием и честной потерей вложенности`() {
        val src = """{"title":"Дела","listContent":[{"text":"раз","isChecked":true},{"text":"два","isChecked":false}]}"""
        val note = parseKeep(src) { null }!!
        assertEquals(listOf(BlockType.CHECK, BlockType.CHECK), note.blocks.map { it.type })
        assertEquals(listOf(true, false), note.blocks.map { it.done })
        assertTrue(Loss(R.string.import_lost_nesting) in note.lost)
    }

    @Test
    fun `keep - вложение находится по имени файла`() {
        val src = """{"title":"Фото","attachments":[{"filePath":"1690.png","mimetype":"image/png"}]}"""
        val note = parseKeep(src) { if (it == "1690.png") "media-1.png" else null }!!
        assertEquals("media-1.png", note.blocks.single().file)
        assertTrue(note.lost.isEmpty())
    }

    /** Поля и стили — как их кладёт Takeout; пустая строка есть только в чистом тексте. */
    @Test
    fun `keep - оформление, напоминание и сохранённая страница`() {
        fun p(style: String, text: String) = "<p dir=\\\"ltr\\\" style=\\\"line-height:1.38;margin-top:0.0pt;\\\"><span style=\\\"font-size:7.2pt;" +
            "font-family:'Google Sans';$style\\\">$text</span></p>"
        val html = "<h1 dir=\\\"ltr\\\"><span style=\\\"font-size:12.0pt;font-weight:400;\\\">План</span></h1>" +
            p("font-weight:700;font-style:normal;text-decoration:none;", "Хлеб &amp; соль") +
            p("font-weight:400;font-style:italic;text-decoration:underline;", "до  пятницы")
        fun note(text: String) = parseKeep(
            """{"color":"DEFAULT","isTrashed":false,"isPinned":false,"isArchived":false,"textContent":"$text",
            "textContentHtml":"$html","title":"","userEditedTimestampUsec":0,"createdTimestampUsec":1690514572858000,
            "tasks":[{"id":"task-1"}],"annotations":[
            {"description":"Описание","source":"WEBLINK","title":"Сайт <1>","url":"https://e.org/?a=1&b=2"},
            {"description":"","source":"WEBLINK","title":"Из текста","url":"https://a.b"},
            {"source":"WEBLINK","title":"Х","url":"javascript:x"}]}"""
        ) { null }!!
        val note = note("План\\nХлеб & соль\\n\\nдо пятницы\\nhttps://a.b")
        val site = "TEXT <a href=\"https://e.org/?a=1&amp;b=2\">Сайт &lt;1&gt;</a> — Описание"
        assertEquals(
            listOf("HEAD1 План", "TEXT <b>Хлеб &amp; соль</b>", "TEXT ", "TEXT <i><u>до пятницы</u></i>", "TEXT https://a.b", site),
            lines(note.blocks),
        )
        assertEquals(
            listOf(Loss(R.string.import_lost_reminder), Loss(R.string.import_lost_links, "1 (javascript:x)")), note.lost,
        )
        // Записи разошлись: оформление не теряется.
        assertEquals(
            listOf("HEAD1 План", "TEXT <b>Хлеб &amp; соль</b>", "TEXT <i><u>до пятницы</u></i>"),
            lines(note("https://a.b другое").blocks).dropLast(1),
        )
        val list = parseKeep(
            """{"listContent":[{"text":"раз","textHtml":"${p("font-weight:700;", "раз")}","isChecked":true},{"text":"два","isChecked":false}]}"""
        ) { null }!!
        assertEquals(listOf("CHECK+ <b>раз</b>", "CHECK два"), lines(list.blocks))
        // Пробелы подряд в строке без оформления — набранные: их хранит чистый текст.
        val spaces = parseKeep("""{"title":"","textContent":"a   b","textContentHtml":"${p("", "a   b")}"}""") { null }!!
        assertEquals(listOf("TEXT a   b"), lines(spaces.blocks))
    }

    /** Две большие части одного файла, которые сверяются друг с другом: строка за строкой это шло бы часами. */
    @Test(timeout = 20_000)
    fun `чужой файл не сверяет каждое с каждым`() {
        val keep = parseKeep("""{"textContent":"${"a\\n".repeat(200_000)}","textContentHtml":"<p>${"b ".repeat(200_000)}</p>"}""") { null }!!
        assertEquals(1, keep.blocks.size)
        val pages = """{"url":"${"h".repeat(100_000)}x"},""".repeat(50)
        val linked = parseKeep("""{"textContent":"${"h".repeat(1_000_000)}","annotations":[$pages{}]}""") { null }!!
        assertEquals(50, linked.lost.size)

        fun tag(id: Int, references: String) = """{"uuid":"t$id","content_type":"Tag","content":{"title":"м$id","references":[$references]}}"""
        val top = tag(0, """{"uuid":"n"},""".repeat(200_000) + """{"uuid":"n"}""")
        val children = (1..20_000).joinToString(",") { tag(it, """{"uuid":"t0","reference_type":"TagToParentTag"}""") }
        val note = """{"uuid":"n","content_type":"Note","content":{"title":"З","text":"т"}}"""
        assertEquals("м0", parseStandardNotes("""{"items":[$top,$children,$note]}""").single().tag)
    }

    /** Замок ждёт ввоза, а заметка бывает в десятки мегабайт: остановленный разбор бросает её посередине. */
    @Test
    fun `остановленный ввоз бросает заметку посередине`() {
        var seen = 0
        importAlive.set { if (++seen > 3) throw CancellationException() }
        try {
            assertThrows(CancellationException::class.java) { htmlToBlocks("<p>а</p>".repeat(1_000)) }
        } finally {
            importAlive.remove()
        }
        assertEquals(1_000, htmlToBlocks("<p>а</p>".repeat(1_000)).first.size)
    }

    @Test
    fun `keep - не json возвращает null`() {
        assertNull(parseKeep("совсем не json") { null })
    }

    // ------------------------------------------------------------------ Joplin

    /** Хвост заметки ровно в том виде и порядке, в каком его пишет `BaseItem.serialize`: дата — строкой, пустая — пустой. */
    private fun joplin(
        created: String = "2026-03-12T06:09:12.420Z", updated: String = "2026-03-14T21:40:01.007Z",
        userCreated: String = "2024-01-15T10:15:00.000Z", userUpdated: String = "2024-01-16T10:15:00.250Z",
        due: Long = 0, deleted: Long = 0, locked: Int = 0, encrypted: Int = 0, source: String = "", body: String = "# Тело\n- пункт",
        title: String = "Заголовок",
    ) = parseJoplinItem(
        """$title

$body

id: 1b175bb38bba47baac22b0b47f778113
parent_id: 5de8bd0b7a1b4bb0a2d3c4e5f6071829
created_time: $created
updated_time: $updated
is_conflict: 0
latitude: 59.93428020
longitude: 30.33509860
altitude: 0.0000
author: 
source_url: $source
is_todo: 0
todo_due: $due
todo_completed: 0
source: joplin-desktop
source_application: net.cozic.joplin-desktop
application_data: 
order: 0
user_created_time: $userCreated
user_updated_time: $userUpdated
encryption_cipher_text: 
encryption_applied: $encrypted
markup_language: 1
is_shared: 0
share_id: 
conflict_original_id: 
master_key_id: 
user_data: 
deleted_time: $deleted
is_locked: $locked
type_: 1"""
    )!!

    @Test
    fun `joplin - заметка с хвостом свойств`() {
        val note = joplin(source = "https://example.org")
        assertEquals("Заголовок", note.title)
        assertEquals("1b175bb38bba47baac22b0b47f778113", note.sourceId)
        assertEquals(isoToMillis("2024-01-15T10:15:00Z") to isoToMillis("2024-01-16T10:15:00Z") + 250, note.createdAt to note.updatedAt)
        assertEquals(listOf(BlockType.HEAD, BlockType.BULLET), note.blocks.map { it.type })
        assertEquals(listOf(Loss(R.string.import_lost_source)), note.lost)
        assertEquals(false to false, note.trashed to note.encrypted)
        assertEquals("C:\\new и ещё строка", joplin(title = "C:\\\\new и ещё\\nстрока").title)
    }

    @Test
    fun `joplin - даты, корзина и шифр читаются из своих полей`() {
        val bare = joplin(userCreated = "", userUpdated = "")
        assertEquals(isoToMillis("2026-03-12T06:09:12Z") + 420, bare.createdAt)
        assertEquals(isoToMillis("2026-03-14T21:40:01Z") + 7, bare.updatedAt)
        // Выгрузка старого Joplin и чужих программ — числом.
        assertEquals(1700000001000, joplin(userUpdated = "1700000001000").updatedAt)
        assertEquals(0L, joplin("", "", "", "").updatedAt)
        assertEquals(listOf(Loss(R.string.import_lost_due)), joplin(due = 1767261600000).lost)
        assertTrue(joplin(deleted = 1767261600000).trashed)
        assertTrue(joplin(locked = 1, body = "JED01000022057e2a1f…").encrypted)
        assertTrue(joplin(encrypted = 1, body = "").encrypted)
    }

    @Test
    fun `joplin - папка заметкой не считается`() {
        assertNull(parseJoplinItem("Папка\n\nid: x\ntype_: 2"))
    }

    @Test
    fun `joplin - блокноты, метки и отметка задачи при любом порядке объектов`() {
        val items = listOf(
            "Купить <хлеб>\n\nбелый\n\nid: n1\nparent_id: f2\nis_todo: 1\ntodo_completed: 1700000000000\ntype_: 1",
            "Позвонить\n\nid: n2\nparent_id: f1\nis_todo: 1\ntodo_completed: 0\ntype_: 1",
            "Просто\n\nтекст\n\nid: n3\nparent_id: \nis_todo: 0\ntype_: 1",
            "Дом\n\nid: f1\nparent_id: \ntype_: 2",
            "Покупки\n\nid: f2\nparent_id: f1\ntype_: 2",
            "срочно\n\nid: t1\nparent_id: \ntype_: 5",
            "еда\n\nid: t2\nparent_id: \ntype_: 5",
            "id: l1\nnote_id: n1\ntag_id: t2\ntype_: 6",
            "id: l2\nnote_id: n1\ntag_id: t1\ntype_: 6",
            "id: l3\nnote_id: n1\ntag_id: нет\ntype_: 6",
        )
        for (order in listOf(items, items.reversed())) {
            val shelf = JoplinShelf(order.asSequence())
            val notes = order.mapNotNull { parseJoplinItem(it, shelf) }.associateBy { it.sourceId }
            assertEquals(setOf("n1", "n2", "n3"), notes.keys)
            assertEquals(listOf("Дом") to "Покупки", notes.getValue("n1").let { it.parents to it.folder })
            assertEquals(emptyList<String>() to "Дом", notes.getValue("n2").let { it.parents to it.folder })
            assertEquals("", notes.getValue("n3").folder)
            assertEquals(setOf("еда", "срочно"), notes.getValue("n1").tag.toTagList().toSet())
            assertEquals("", notes.getValue("n2").tag)
            assertEquals(
                listOf(Triple(BlockType.CHECK, "Купить &lt;хлеб&gt;", true), Triple(BlockType.TEXT, "белый", false)),
                notes.getValue("n1").blocks.map { Triple(it.type, it.html, it.done) },
            )
            assertEquals(listOf(BlockType.CHECK to false), notes.getValue("n2").blocks.map { it.type to it.done })
            assertEquals(listOf(BlockType.TEXT), notes.getValue("n3").blocks.map { it.type })
        }
    }

    /** `MarkupLanguage.Html` в исходниках Joplin: так хранятся страницы веб-клиппера и письма. */
    @Test
    fun `joplin - заметка в HTML разбирается как HTML`() {
        val (picture, file) = "1b175bb38bba47baac22b0b47f778113" to "2b175bb38bba47baac22b0b47f778113"
        val shelf = JoplinShelf(sequenceOf("счёт.pdf\n\nid: $file\nmime: application/pdf\ntype_: 4"))
        fun note(language: String) = parseJoplinItem(
            "Страница\n\n<style>p { color: red }</style><h2>План</h2>\n<p>раз <b>два</b> * три *</p>\n<ul><li>пункт</li></ul>" +
                "<pre>a<br>b</pre><img src=\":/$picture\" alt=\"x\"/><a href=\":/$file\" >счёт.pdf</a><a href=\":/нет\">дальше</a>" +
                "\n\nid: n\nis_todo: 1\nmarkup_language: $language\ntype_: 1",
            shelf,
        ) { ref -> mapOf(":/$picture" to "imp-1.png", ":/$file" to "imp-2.pdf")[ref] }!!
        val note = note("2")
        assertEquals(
            listOf("CHECK Страница", "HEAD2 План", "TEXT раз <b>два</b> * три *", "BULLET пункт", "CODE a\nb", "IMAGE ", "FILE счёт.pdf", "TEXT счёт.pdfдальше"),
            lines(note.blocks),
        )
        assertEquals(listOf("imp-1.png", "imp-2.pdf"), note.blocks.map { it.file }.filter { it.isNotEmpty() })
        assertEquals(listOf(Loss(R.string.import_lost_links, "1 (:/нет)")), note.lost)
        // Страница сети — сотня вложенных меню: отчёт называет их раз, а рисунок прямо в адресе — не целиком.
        val menu = "<ul><li>а<ul><li>б</li></ul></li></ul>"
        val page = parseJoplinItem("X\n\n$menu$menu<img src=\"data:image/svg+xml,${"x".repeat(5_000)}\">\n\nid: n\nmarkup_language: 2\ntype_: 1")!!
        assertEquals(listOf(R.string.import_lost_levels, R.string.import_lost_attachment), page.lost.map { it.text })
        assertTrue(page.lost.all { it.name.length <= LINK_NAMED })
        // Markdown — как прежде, указан он или нет.
        assertEquals(note("1").blocks.map { it.html }, note("").blocks.map { it.html })
        assertTrue(note("1").blocks.any { "&lt;ul&gt;" in it.html })
    }

    @Test
    fun `joplin - блокноты, замкнутые в кольцо, разбор не подвешивают`() {
        val shelf = JoplinShelf(sequenceOf("А\n\nid: a\nparent_id: b\ntype_: 2", "Б\n\nid: b\nparent_id: a\ntype_: 2"))
        val note = parseJoplinItem("X\n\nid: n\nparent_id: a\ntype_: 1", shelf)!!
        assertEquals(listOf("Б") to "А", note.parents to note.folder)
    }

    @Test(timeout = 20_000)
    fun `joplin - цепочка из тысяч блокнотов не проходится целиком для каждой заметки`() {
        val shelf = JoplinShelf((0 until 5_000).asSequence().map { "Б$it\n\nid: b$it\nparent_id: b${it + 1}\ntype_: 2" })
        repeat(20_000) { assertTrue(shelf.path("b0").size < 100) }
        assertEquals(listOf("Б1", "Б0"), shelf.path("b0").takeLast(2))
    }

    // ------------------------------------------------------------------ Standard Notes

    @Test
    fun `standard notes - заметки, метки через references и флаги`() {
        val src = """{"version":"004","items":[
            {"uuid":"n1","content_type":"Note","created_at":"2024-03-01T10:00:00.000Z",
             "updated_at":"2024-03-02T10:00:00.000Z",
             "content":{"title":"Идея","text":"первая строка\nвторая","appData":{"org.standardnotes.sn":{"pinned":true}}}},
            {"uuid":"t1","content_type":"Tag","content":{"title":"мысли","references":[{"uuid":"n1"}]}}]}"""
        val notes = parseStandardNotes(src)
        assertEquals(1, notes.size)
        assertEquals("Идея", notes[0].title)
        assertEquals("мысли", notes[0].tag)
        assertTrue(notes[0].pinned)
        assertEquals(listOf("первая строка", "вторая"), text(notes[0]))
        assertEquals(false to false, notes[0].archived to notes[0].trashed)
    }

    /** Где что лежит — по исходникам Standard Notes: корзина в самой заметке, прочее — в данных приложения. */
    @Test
    fun `standard notes - корзина и архив узнаются`() {
        fun note(content: String) = parseStandardNotes(
            """{"items":[{"uuid":"n","content_type":"Note","content":{"title":"X","text":"y",$content}}]}"""
        ).single()
        assertTrue(note(""""trashed":true""").trashed)
        val archived = note(""""trashed":false,"appData":{"org.standardnotes.sn":{"archived":true,"client_updated_at":"2024-03-02"}}""")
        assertEquals(Triple(false, true, false), Triple(archived.trashed, archived.archived, archived.pinned))
        assertEquals(false, note(""""appData":{"org.standardnotes.sn":"мусор"}""").pinned)
    }

    /** Поля — как в `SNNote`, `SNTag` и `FileItem`; время сервера у всех заметок одно, от последней синхронизации. */
    @Test
    fun `standard notes - даты человека, звезда, вложенные метки, файлы и виды заметок`() {
        fun item(uuid: String, type: String, content: String) = """{"uuid":"$uuid","content_type":"$type",
            "created_at":"2021-05-05T19:01:08.414Z","updated_at":"2026-12-01T00:00:00.000Z","created_at_timestamp":1620241268414000,
            "deleted":false,"content":$content}"""
        fun note(uuid: String, text: String, edited: String, more: String = "") = item(
            uuid, "Note",
            """{"title":"$uuid","text":"$text","references":[],"appData":{"org.standardnotes.sn":{"client_updated_at":"$edited"}},"preview_plain":"x"$more}""",
        )
        fun ref(uuid: String, type: String, kind: String) = """{"uuid":"$uuid","content_type":"$type","reference_type":"$kind"}"""
        val notes = parseStandardNotes(
            """{"version":"004","items":[""" + listOf(
                item("t2", "Tag", """{"title":"ремонт","references":[{"uuid":"a","content_type":"Note"},${ref("t1", "Tag", "TagToParentTag")}]}"""),
                item("t1", "Tag", """{"title":"дом","references":[]}"""),
                // Кольцо родителей разбор не подвешивает.
                item("t3", "Tag", """{"title":"х","references":[{"uuid":"b","content_type":"Note"},${ref("t4", "Tag", "TagToParentTag")}]}"""),
                item("t4", "Tag", """{"title":"у","references":[${ref("t3", "Tag", "TagToParentTag")}]}"""),
                item("f", "File", """{"name":"смета.pdf","remoteIdentifier":"r","mimeType":"application/pdf","references":[${ref("a", "Note", "FileToNote")}]}"""),
                item("p", "SN|UserPreferences", "{}"),
                note("a", "раз", "2024-03-02T10:00:00.250Z", ""","starred":true"""),
                note("b", "<p>два <strong>три</strong></p>", "Sat Mar 02 2024 13:00:00 GMT+0300 (Moscow Standard Time)", ""","noteType":"rich-text""""),
                note("c", "a * b * c\\n#include", "", ""","noteType":"code""""),
                note("d", "{\\\"groups\\\":[]}", "", ""","noteType":"task""""),
                note("e", "x", "").replace("\"references\":[]", "\"references\":[${ref("a", "Note", "NoteToNote")}]"),
                """{"uuid":"s","content_type":"Note","content":"004:f1d2:c2VjcmV0:e30="}""",
                """{"uuid":"z","content_type":"Note","content":null,"deleted":true}""",
            ).joinToString(",") + "]}"
        )
        assertEquals(listOf("a", "b", "c", "d", "e", ""), notes.map { it.title })
        val at = isoToMillis("2024-03-02T10:00:00Z")
        assertEquals(listOf(at + 250, at) + List(3) { isoToMillis("2026-12-01T00:00:00Z") } + 0L, notes.map { it.updatedAt })
        assertEquals(listOf("дом/ремонт", "у/х", "", "", "", ""), notes.map { it.tag })
        assertEquals(listOf(true) + List(5) { false }, notes.map { it.favorite })
        assertEquals(List(5) { false } + true, notes.map { it.encrypted })
        assertEquals(
            listOf("TEXT раз", "TEXT два <b>три</b>", "CODE a * b * c\n#include", "CODE {\"groups\":[]}", "TEXT x"),
            notes.flatMap { lines(it.blocks) },
        )
        assertEquals(
            listOf(Loss(R.string.import_lost_attachment, "смета.pdf"), Loss(R.string.import_lost_links, "1 (a)")),
            notes.flatMap { it.lost },
        )
    }

    @Test
    fun `standard notes - super-заметка помечена как потеря форматирования`() {
        val src = """{"items":[{"uuid":"n1","content_type":"Note",
            "content":{"title":"Super","text":"{\"root\":{\"children\":[]}}","noteType":"super"}}]}"""
        val note = parseStandardNotes(src).single()
        assertTrue(Loss(R.string.import_lost_super) in note.lost)
        // Дерево блоков не разбирается в Markdown, а кладётся текстом — чтобы ничего не потерять молча.
        assertEquals(1, note.blocks.size)
    }

    // ------------------------------------------------------------------ Bear

    @Test
    fun `bear - info json читает даты и флаги`() {
        // Так его пишет сам Bear; `trashedDate` остаётся и у заметки, которую из корзины вернули.
        fun info(flags: String) = parseTextBundleInfo(
            """{"creatorIdentifier":"net.shinyfrog.bear","version":2,"net.shinyfrog.bear":{"uniqueIdentifier":"A",
            "creationDate":"2024-05-01T12:00:00Z","modificationDate":"2024-05-02T12:00:00Z","trashedDate":"2024-05-02T12:00:00Z",
            "pinnedDate":null,"archivedDate":null,$flags}}"""
        )
        val plain = BundleInfo("", isoToMillis("2024-05-01T12:00:00"), isoToMillis("2024-05-02T12:00:00"))
        assertEquals(plain, info(""""pinned":0,"archived":0,"trashed":0"""))
        assertEquals(plain.copy(pinned = true), info(""""pinned":1,"archived":0,"trashed":0"""))
        assertEquals(plain.copy(archived = true), info(""""archived":"1""""))
        assertEquals(plain.copy(trashed = true, encrypted = true), info(""""trashed":1,"encrypted":1"""))
        // Запертая едет без текста, как и зашифрованная; имя папки у неё — уже без косой черты.
        assertEquals(plain.copy(encrypted = true, title = "Дом/дача"), info(""""locked":1,"title":"Дом/дача""""))
        assertEquals(BundleInfo(), parseTextBundleInfo("не json"))
        // Так пишет стандарт TextBundle: адрес источника — свойство самой папки, а не приложения.
        assertEquals(
            BundleInfo(sourced = true),
            parseTextBundleInfo("""{"version":2,"type":"net.daringfireball.markdown","transient":false,"sourceURL":"https://e.org/a"}"""),
        )
    }

    @Test
    fun `папка с text md - заметка TextBundle, только если об этом сказано`() {
        val entries = listOf(
            "Bear.bear2bk/Дом.textbundle/text.md", "Bear.bear2bk/Дом.textbundle/info.json", "Ulysses/Лист.TextBundle/text.txt",
            "Другое/text.markdown", "Другое/info.json", "Хранилище/text.md", "text.md", "info.json",
        ).associateWith { ByteArray(0) }
        assertEquals(
            listOf("Bear.bear2bk/Дом.textbundle", null, "Ulysses/Лист.TextBundle", "Другое", null, null, null, null),
            entries.keys.map { bundleOf(it, entries) },
        )
    }

    @Test
    fun `bear - тильда это подчёркивание, а не зачёркивание`() {
        val (out, lost) = bearToMarkdown("текст ~важно~ дальше")
        // Тильда Bear — это подчёркивание, и у нас оно теперь есть: терять нечего.
        assertEquals("текст <u>важно</u> дальше", out)
        assertTrue(lost.isEmpty())
    }

    /** Тильда и решётка в коде — путь и `#include`, а не разметка. Правка вокруг кода при этом работает. */
    @Test
    fun `bear - код остаётся как был и меток не даёт`() {
        val code = listOf(
            "```", "cp ~/a ~/b", "#include <stdio.h>", "![](a.png)<!-- {\"width\":3} -->", "```",
            "~~~ sh", "cp ~/a ~/b", "```", "#нет", "~~~~", "`cp ~/a ~/b` и ``x ` ~y~ #z``", "\\`~не код~ #метка",
        )
        val (out, lost) = bearToMarkdown((code + "~под `~чертой~` тоже~").joinToString("\n"))
        assertEquals(code.dropLast(1) + "\\`<u>не код</u> #метка" + "<u>под `~чертой~` тоже</u>", out.split('\n'))
        assertEquals(emptyList<Loss>(), lost)
        assertEquals("метка", bearTags(code.joinToString("\n")))
        assertEquals("![](a.png)" to listOf(Loss(R.string.import_lost_sizes)), bearToMarkdown("![](a.png)<!-- {\"width\":3} -->"))
        // У файла в том же примечании — только показ: терять нечего, а текстом оно остаться не должно.
        assertEquals("[a.pdf](assets/a.pdf)" to emptyList<Loss>(), bearToMarkdown("[a.pdf](assets/a.pdf)<!-- {\"embed\":\"true\"} -->"))
    }

    @Test
    fun `bear - все теги становятся метками`() {
        assertEquals("проект/дом, другое", bearTags("Заметка #проект/дом# и #другое"))
        assertEquals("две решётки, 项目 计划", bearTags("#две решётки# #项目 计划#"))
        assertEquals("to-do, дом-2/кухня, हिन्दी, 🐻", bearTags("#to-do #дом-2/кухня, #हिन्दी #🐻"))
        assertEquals("中文, bad, раз, два", bearTags("#中文，标签 #bad!tag\n#раз и текст #два"))
        assertEquals("", bearTags("# Заголовок\n## Ещё # один\nhttps://e.org/#якорь и C# x"))
    }

    // ------------------------------------------------------------------ Notion

    @Test
    fun `notion - идентификатор снимается с имени файла`() {
        assertEquals("Моя страница.html", stripNotionId("Моя страница 1590080aa5a3802488c2e857dea7aa7e.html"))
        assertEquals("1590080aa5a3802488c2e857dea7aa7e", notionId("Моя страница 1590080aa5a3802488c2e857dea7aa7e.html"))
    }

    @Test
    fun `notion - заголовок берётся из title, а не из обрезанного имени`() {
        val html = """<html><head><title>Полное название страницы</title></head><body>
            <article id="x" class="page sans"><header><h1 class="page-title">Полное название страницы</h1>
            <table class="properties"><tbody>
            <tr class="property-row property-row-select"><th>Статус</th><td><span>В работе</span></td></tr>
            <tr class="property-row property-row-formula"><th>Итог</th><td>42</td></tr>
            </tbody></table></header>
            <div class="page-body"><p>Первый абзац</p><p>Второй</p></div></article></body></html>"""
        val note = parseNotionPage(html, "Полное назв 1590080aa5a3802488c2e857dea7aa7e.html") { null }
        assertEquals("Полное название страницы", note.title)
        assertEquals("В работе", note.tag)
        assertTrue(note.lost.any { it.text == R.string.import_lost_formula })
        assertTrue(text(note).any { it == "Первый абзац" })
    }

    @Test
    fun `notion - ссылки, свойства с адресом и файлы страницы`() {
        val html = """<html><head><title>Проект</title></head><body><article><table class="properties"><tbody>
            <tr class="property-row property-row-url"><th>Сайт</th><td><a href="https://e.org" class="url-value">https://e.org</a></td></tr>
            <tr class="property-row property-row-email"><th>Почта</th><td><a href="mailto:a@b.c" class="url-value">a@b.c</a></td></tr>
            </tbody></table><div class="page-body"><p>См. <a href="https://e.org/x">тут</a> и <a href="Sub%20page.html">там</a></p>
            <figure class="image"><a href="Page/a.png"><img src="Page/a.png"/></a></figure>
            <div class="source"><a href="Page/%D1%81%D1%87%D1%91%D1%82.pdf">счёт.pdf</a></div></div></article></body></html>"""
        val files = mapOf("Page/a.png" to "imp-1.png", "Page/счёт.pdf" to "imp-2.pdf")
        val note = parseNotionPage(html, "Проект.html") { ref -> attachmentFor(files, "Проект.html", ref) }
        assertEquals(listOf("Сайт: https://e.org", "Почта: a@b.c", ""), note.blocks.take(3).map { it.html })
        assertEquals(
            listOf(
                "" to "См. <a href=\"https://e.org/x\">тут</a> и там",
                "imp-1.png" to "", "imp-2.pdf" to "счёт.pdf", "" to "счёт.pdf",
            ),
            note.blocks.drop(3).map { it.file to it.html },
        )
        assertEquals(listOf(Loss(R.string.import_lost_links, "1 (Sub%20page.html)")), note.lost)
    }

    @Test
    fun `notion - значения списка остаются отдельными метками`() {
        val values = """<span class="selected-value select-value-color-blue">дом</span><span class="selected-value select-value-color-pink">срочно</span>"""
        val html = """<title>Дело</title><article><table class="properties"><tbody>
            <tr class="property-row property-row-multi_select"><th><span class="icon"></span>Метки</th><td>$values</td></tr></tbody></table>
            <div class="page-body"><table class="collection-content"><tr><td>$values</td></tr></table></div></article>"""
        val note = parseNotionPage(html, "Дело.html") { null }
        assertEquals("дом, срочно", note.tag)
        assertEquals("Метки: дом, срочно", text(note).first())
        assertEquals(listOf(listOf("дом, срочно")), note.blocks.last().rows)
    }

    /** Страница ровно в том виде, в каком её выгружает Notion: классы, вложенность и тройная запись формул — оттуда. */
    @Test
    fun `notion - дела, формулы, сворачиваемые заголовки, описание и файлы свойств`() {
        fun katex(tex: String, mathMl: String) = """<span class="katex"><span class="katex-mathml"><math xmlns="http://www.w3.org/1998/Math/MathML">""" +
            """<semantics><mrow>$mathMl</mrow><annotation encoding="application/x-tex">$tex</annotation></semantics></math></span>""" +
            """<span class="katex-html" aria-hidden="true"><span class="base"><span class="strut" style="height:1em;"></span><span class="mord">$mathMl</span></span></span></span>"""
        val page = """<html><head><title>Физика</title><style>.checkbox { width: 1em }</style></head><body><article id="1" class="page sans">
            <header><img class="page-cover-image" src="https://images.example.org/a.jpg"/><h1 class="page-title">Физика</h1>
            <p class="page-description">Конспект <strong>лекций</strong></p><table class="properties"><tbody>
            <tr class="property-row property-row-checkbox"><th><span class="icon property-icon"></span>Сдано</th><td><div class="checkbox checkbox-on"></div></td></tr>
            <tr class="property-row property-row-file"><th>Файл</th><td><span style="margin-right:6px"><a href="Page/%D0%B0.pdf">а.pdf</a></span></td></tr>
            <tr class="property-row property-row-file"><th>Снимок</th><td><span><a href="Page/b.png"><img src="Page/b.png" style="width:20px" class="user-icon"/></a></span></td></tr>
            </tbody></table></header><div class="page-body">""" +
            """<ul id="2" class="to-do-list"><li><div class="checkbox checkbox-on"></div><span class="to-do-children-checked">раз<div class="indented"></div></span></li></ul>""" +
            """<ul id="3" class="to-do-list"><li><div class="checkbox checkbox-off"></div><span class="to-do-children-unchecked">два<div class="indented"></div></span></li></ul>""" +
            """<details open=""><summary style="font-weight:600;font-size:1.5em;line-height:1.3;margin:0">Волны</summary><div class="indented"><p id="4" class="">Период <span class="notion-text-equation-token" contenteditable="false">""" +
            katex("T &lt; \\frac{1}\n{f}\\ ", "<mi>T</mi>") + "<span>\uFEFF</span></span> мал</p></div></details>" +
            """<ul id="5" class="toggle"><li><details open=""><summary>Строка</summary></details></li></ul>""" +
            """<figure id="6" class="equation"><style>@import url('katex.min.css')</style><div class="equation-container"><span class="katex-display">""" +
            katex("\\begin{cases}\na &amp; b\n\\end{cases}", "<mi>a</mi>") + "</span></div></figure>" +
            """<figure class="block-color-default callout" style="display:flex"><div style="font-size:1.5em"><img class="icon" src="https://www.notion.so/icons/info_green.svg"/></div><div style="width:100%"><p id="7">Выноска</p></div></figure>""" +
            """<figure id="8" class="link-to-page"><a href="https://e.org/1">Первая</a></figure><figure id="9" class="link-to-page"><a href="https://e.org/2">Вторая</a></figure>""" +
            """<table class="simple-table"><tbody><tr><td><a href="Page/%D0%B2.csv">в.csv</a></td><td><img src="Page/b2.png"/></td></tr></tbody></table></div></article></body></html>"""
        val files = listOf("Page/а.pdf", "Page/b.png", "Page/b2.png", "Page/в.csv").associateWith { "imp-" + it.substringAfterLast('/') }
        val note = parseNotionPage(page, "Физика.html") { attachmentFor(files, "Физика.html", it) }
        assertEquals(
            listOf(
                "TEXT Конспект <b>лекций</b>", "TEXT Сдано: ☑", "TEXT Файл: а.pdf", "FILE а.pdf", "TEXT Снимок: ", "IMAGE ", "TEXT ",
                "CHECK+ раз", "CHECK два", "HEAD2 Волны", "TEXT Период \$T &lt; \\frac{1} {f}\$ мал", "BULLET Строка",
                "CODE \\begin{cases}\na &amp; b\n\\end{cases}", "TEXT Выноска",
                "TEXT <a href=\"https://e.org/1\">Первая</a>", "TEXT <a href=\"https://e.org/2\">Вторая</a>",
                "TABLE ", "FILE в.csv", "IMAGE ",
            ),
            lines(note.blocks),
        )
        assertEquals(MATH_LANG, note.blocks.single { it.type == BlockType.CODE }.lang)
        assertEquals(emptyList<Loss>(), note.lost)
    }

    @Test
    fun `notion - без title берётся очищенное имя файла`() {
        val note = parseNotionPage("<html><body><div class=\"page-body\"><p>тело</p></div></body></html>",
            "Запасное имя 1590080aa5a3802488c2e857dea7aa7e.html") { null }
        assertEquals("Запасное имя", note.title)
    }

    /** Вёрстка в 80 колонок: перевод строки в исходнике — пробел, а не строка заметки. */
    @Test
    fun `переводы строк и отступы исходника - один пробел`() {
        val html = """<p>Позвонить
            сантехнику  <b>про
            раковину </b> и&nbsp;&nbsp;кран
            </p><ul><li>раз
            два</li></ul><table><tr><td>
              Имя
              и адрес<br>дом
            </td></tr></table><p>a <font>  </font> b</p><pre>x
  y</pre>"""
        val blocks = htmlToBlocks(html).first
        assertEquals(
            listOf("Позвонить сантехнику <b>про раковину </b>и  кран", "раз два", "", "a b", "x\n  y"), blocks.map { it.html },
        )
        assertEquals(listOf(listOf("Имя и адрес\nдом")), blocks[2].rows)
        assertEquals("Сайт о ремонте", parseNotionPage("<title>\n  Сайт\n  о ремонте\n</title><p>x</p>", "x.html") { null }.title)
        // Жирное через перевод строки записывается разметкой и возвращается.
        assertEquals("Позвонить сантехнику **про раковину** и  кран", inlineToMarkdown(blocks[0].html))
    }

    @Test
    fun `примечания страницы в текст не идут`() {
        fun seen(html: String) = htmlToBlocks(html).first.map { it.html }
        assertEquals(listOf("раз", "два"), seen("<p>раз</p><!-- <p>старый черновик</p> --><p>два</p>"))
        assertEquals(
            listOf("текст", "показано", "да"),
            seen("<!--[if mso]><table><tr><td>Outlook</td></tr></table><![endif]--><p>текст</p>" +
                "<!--[if !mso]><!--><p>показано</p><!--<![endif]--><!-->да<!-- нет -->"),
        )
        // Скрипт в примечании — не скрипт, а знак примечания в скрипте — не примечание.
        assertEquals(listOf("раз", "два"), seen("<!-- <script> --><p>раз</p><script>let a = '<!--'</script><p>два</p><!-- x -->"))
        // Незакрытое и набранное буквами остаётся текстом.
        assertEquals(listOf("&lt;!-- x --&gt;", "&lt;!-- y"), seen("<p>&lt;!-- x --&gt;</p><p><!-- y</p>"))
        val enex = "<en-export><note><title>x</title><content><![CDATA[<en-note><!-- <div>нет</div> --><div>да</div></en-note>]]></content></note></en-export>"
        assertEquals(listOf("да"), parseEnex(enex.toByteArray()).single().blocks.map { it.html })
    }

    /** Кавычки у атрибута бывают любые, а сборщики страниц их и вовсе снимают. */
    @Test
    fun `атрибуты читаются в любых кавычках и без них`() {
        for (quote in listOf("\"", "'", "")) {
            val html = """<p>a <a href=${quote}https://e.org/$quote>b</a> <span style=${quote}font-weight:700$quote>c</span></p><img alt=x src=${quote}chart.png$quote>
                <img src = ${quote}missing.png$quote><p><input type=${quote}checkbox$quote checked>дело</p><p><input type=${quote}checkbox$quote checked=${quote}false$quote>нет</p>
                <pre class=${quote}language-json$quote>{}</pre>"""
            val (blocks, lost) = htmlToBlocks(html) { "imp-1.png".takeIf { _ -> it == "chart.png" } }
            assertEquals("a <a href=\"https://e.org/\">b</a> <b>c</b>", blocks[0].html)
            assertEquals("imp-1.png", blocks[1].file)
            assertEquals(listOf(Loss(R.string.import_lost_attachment, "missing.png")), lost)
            assertEquals(listOf("дело" to true, "нет" to false), blocks.filter { it.type == BlockType.CHECK }.map { it.html to it.done })
            assertEquals("json", blocks.single { it.type == BlockType.CODE }.lang)
            // Такое же слово внутри самого адреса — не атрибут.
            val proxied = htmlToBlocks("<img src=${quote}https://e.org/i?src=a.png$quote><img data-src=${quote}b.png$quote>").second
            assertEquals(listOf("i?src=a.png", "b.png"), proxied.map { it.name })
            val formula = "<p>x <span class=${quote}katex$quote><math><annotation encoding=${quote}application/x-tex$quote>a^2</annotation></math><i>a2</i></span></p>"
            assertEquals("x \$a^2\$", parseNotionPage(formula, "x.html") { null }.blocks.single().html)
            val enex = "<en-export><note><title>x</title><content><![CDATA[<en-note><en-media type=${quote}image/png$quote hash=${quote}d41d8cd98f00b204e9800998ecf8427e$quote/></en-note>]]></content></note></en-export>"
            assertEquals(1, parseEnex(enex.toByteArray()).single().lost.size)
        }
    }

    @Test
    fun `чужая страница о потере примечаний не говорит`() {
        val comments = "<div class=\"comments\"><p>Отличная статья</p></div>"
        val page = parseNotionPage("<title>x</title><p>статья</p>$comments", "x.html") { null }
        assertEquals(listOf("статья", "Отличная статья"), text(page))
        assertEquals(emptyList<Loss>(), page.lost)
        val notion = parseNotionPage("<article><div class=\"page-body\"><p>текст</p></div></article>$comments", "x.html") { null }
        assertEquals(listOf(Loss(R.string.import_lost_comments)), notion.lost)
    }

    @Test
    fun `стили, скрипты и заголовок страницы в текст не идут`() {
        val style = "<style type=\"text/css\">\np { color: red }\n</style>"
        val pages = listOf(
            "<html><HEAD lang=\"ru\"><title>Рецепт</title>$style</HEAD><body><header>Шапка</header><script>let a = 1 < 2;</script><p>Борщ</p></body></html>",
            "<title>Рецепт</title>$style<header>Шапка</header><p>Борщ</p>",
            "<title>Рецепт</title><article><div class=\"page-body\"><p>Шапка</p><figure>$style<div>Борщ</div></figure></div></article>",
        )
        pages.forEach { page ->
            val note = parseNotionPage(page, "Файл.html") { null }
            assertEquals(page, listOf("Рецепт", "Шапка", "Борщ"), listOf(note.title) + text(note))
        }
    }

    // ------------------------------------------------------------------ архив

    @Test
    fun `файлы архива - csv и чужой json кладутся вложениями, заметки и их описания - нет`() {
        val keep = """{"title":"Список","textContent":"x"}"""
        val entries = mapOf(
            "Проект.md" to "", "Страница.HTML" to "", "блокнот.enex" to "", "заметки.txt" to "",
            "База.csv" to "a,b", "files/a.png" to "x", "files/config.json" to "{\"a\":1}", "files/info.json" to "{}",
            "Список.textbundle/text.md" to "x", "Список.textbundle/info.json" to "{}", "Список.textbundle/assets/data.json" to "{}",
            "Takeout/Keep/Список.json" to keep, "Takeout/Keep/служебное.json" to "{\"a\":1}", "Takeout/Другое.json" to keep,
        ).mapValues { it.value.toByteArray() }
        assertEquals(
            listOf(
                "База.csv", "files/a.png", "files/config.json", "files/info.json", "Список.textbundle/assets/data.json",
                "Takeout/Keep/служебное.json", "Takeout/Другое.json",
            ),
            entries.keys.filter { isAttachment(it, entries) },
        )
    }

    @Test
    fun `страница Keep рядом со своим json - та же заметка, а без него - сама заметка`() {
        val keep = """{"title":"Кот","textContent":"мяу"}"""
        val entries = mapOf(
            "Takeout/Keep/Кот.json" to keep, "Takeout/Keep/Кот.html" to "", "Takeout/Keep/Пёс.html" to "",
            // В корзине Keep — такая же пара.
            "Takeout/Keep/Старое.json" to """{"title":"Старое","textContent":"x","isTrashed":true}""", "Takeout/Keep/Старое.html" to "",
            // Пара — по пути, а не по имени; и json рядом бывает не заметкой.
            "Другое/Keep/Кот.html" to "", "Takeout/Keep/Сводка.json" to "{\"a\":1}", "Takeout/Keep/Сводка.html" to "",
            "Notion/Страница.json" to keep, "Notion/Страница.html" to "",
        ).mapValues { it.value.toByteArray() }
        assertEquals(
            listOf("Takeout/Keep/Кот.html", "Takeout/Keep/Старое.html"),
            entries.keys.filter { it.endsWith(".html") && isKeepTwin(it, entries) },
        )
    }

    @Test
    fun `оглавление Notion не ввозится, а index-html чужого архива - обычная страница`() {
        val page = "Export/Дом 0123456789abcdef0123456789abcdef.html"
        val list = """<a href="%D0%94%D0%BE%D0%BC%200123456789abcdef0123456789abcdef.html">Дом</a>"""
        fun contents(vararg files: Pair<String, String>) = notionContents(files.associate { it.first to it.second.toByteArray() })
        // Рядом с выгрузкой — и чужая страница с тем же именем: на страницы Notion она не ссылается.
        assertEquals(
            setOf("Export/index.html"),
            contents("Export/index.html" to list, page to "", "Export/index.md" to list, "Сайт/index.html" to "<p>Добро пожаловать"),
        )
        assertEquals(emptySet<String>(), contents("Сайт/index.html" to list, "Сайт/о нас.html" to "", "0123456789abcdef0123456789abcdef.png" to ""))
    }

    @Test
    fun `вложение собственной выгрузки остаётся вложением, на что бы ни было похоже`() {
        val id = "0b1c2d3e-4f50-4a6b-8c7d-9e0f1a2b3c4d"
        val own = listOf("media/$id.txt", "Папка/media/imp-$id.zip", "media/0123456789abcdef0123456789abcdef.md", "media/$id.html")
        val entries = (own + listOf("media/мысли.md", "$id.txt", "media/папка/$id.md")).associateWith { ByteArray(0) }
        assertEquals(own, entries.keys.filter { isOwnMedia(it) })
        assertTrue(own.all { isAttachment(it, entries) })
        assertFalse(isAttachment("media/мысли.md", entries))
    }

    @Test
    fun `повтор отличается от другой заметки и отступами кода, и ячейками, и адресами`() {
        fun code(text: String) = listOf(Block(type = BlockType.CODE, html = text))
        assertNotEquals(exactOf(code("if x:\n    a()\nb()")), exactOf(code("if x:\n    a()\n    b()")))
        fun table(vararg cells: String) = listOf(Block(type = BlockType.TABLE, rows = listOf(cells.toList())))
        assertNotEquals(exactOf(table("a b", "c")), exactOf(table("a", "b c")))
        fun link(to: String) = listOf(Block(html = """см. <a href="$to">сюда</a>"""), Block(html = "просто текст"))
        assertNotEquals(exactOf(link("https://a.b")), exactOf(link("https://a.c")))
        assertEquals(exactOf(link("https://a.b")), exactOf(link("https://a.b") + Block(html = "ещё текст")))
    }

    @Test
    fun `заметка из корзины Keep помечена`() {
        assertTrue(parseKeep("""{"title":"Старое","isTrashed":true}""") { null }!!.trashed)
        assertFalse(parseKeep("""{"title":"Живая","isTrashed":false}""") { null }!!.trashed)
        assertFalse(parseKeep("""{"title":"Живая"}""") { null }!!.trashed)
    }

    // ------------------------------------------------------------------ отчёт

    @Test
    fun `отчёты складываются`() {
        val a = ImportReport(added = 2, lost = listOf(LostItem("A", Loss(R.string.import_lost_task))))
        val b = ImportReport(added = 3, failed = 1, lost = listOf(LostItem("B", Loss(R.string.import_lost_attachment, "x"))))
        val sum = a + b
        assertEquals(5, sum.added)
        assertEquals(1, sum.failed)
        assertEquals(2, sum.lost.size)
        assertTrue(!sum.clean)
        assertTrue(ImportReport(added = 1).clean)
        val obsidian = ImportReport(added = 1, properties = listOf("created")) + ImportReport(added = 1, properties = listOf("created", "url"))
        assertEquals(listOf("created", "created", "url"), obsidian.properties)
        assertFalse(obsidian.clean)
    }

    @Test
    fun `дата enex разбирается в utc`() {
        assertEquals(1705313700000L, parseEnexDate("20240115T101500Z"))
        assertEquals(0L, parseEnexDate("мусор"))
    }

    @Test
    fun `непустой разбор enex не теряет вложения без имени файла`() {
        val bytes = byteArrayOf(9, 9)
        val b64 = java.util.Base64.getEncoder().encodeToString(bytes)
        val xml = """<en-export><note><title>X</title>
            <content><![CDATA[<en-note><div><en-media hash="${md5Hex(bytes)}"/></div></en-note>]]></content>
            <resource><data encoding="base64">$b64</data><mime>application/pdf</mime></resource>
            </note></en-export>"""
        val note = parseEnex(xml.toByteArray()).single()
        assertNotNull(note.attachments.keys.firstOrNull { it.endsWith(".pdf") })
    }

    @Test
    fun `две картинки на строке - два вложения, а pdf - файл под своим именем`() {
        val (blocks, lost) = htmlToBlocks("""<p>до<img src="Page/a%20b.png"><img src="c.png">после</p>""") { ref -> "imp-$ref" }
        assertEquals(listOf("imp-Page/a%20b.png", "imp-c.png", ""), blocks.map { it.file })
        assertEquals("допосле", blocks.last().html)
        assertTrue(lost.isEmpty())

        val pdf = byteArrayOf(9, 9)
        val b64 = java.util.Base64.getEncoder().encodeToString(pdf)
        val xml = """<en-export><note><title>X</title>
            <content><![CDATA[<en-note><div><en-media hash="${md5Hex(pdf)}"/></div></en-note>]]></content>
            <resource><data encoding="base64">$b64</data><mime>application/pdf</mime>
            <resource-attributes><file-name>Счёт за что?.pdf</file-name></resource-attributes></resource>
            </note></en-export>"""
        val file = parseEnex(xml.toByteArray()).single().blocks.single()
        assertEquals(BlockType.FILE to "Счёт за что?.pdf", file.type to file.html)
    }

    // ------------------------------------------------------------------ вложения Markdown

    /** Архив: путь — наше имя. */
    private val stored = mapOf(
        "vault/img/кот на окне.png" to "imp-1.png",
        "vault/files/doc.pdf" to "imp-2.pdf",
        "doc.pdf" to "imp-2.pdf",
        "media/x.jpg" to "imp-3.jpg",
        "x.jpg" to "imp-3.jpg",
        "other/x.jpg" to "imp-4.jpg",
    )

    @Test
    fun `вложение ищется от файла, от корня архива и по имени`() {
        assertEquals("imp-1.png", attachmentFor(stored, "vault/notes/a.md", "../img/%D0%BA%D0%BE%D1%82%20%D0%BD%D0%B0%20%D0%BE%D0%BA%D0%BD%D0%B5.png"))
        assertEquals("imp-4.jpg", attachmentFor(stored, "other/a.md", "./x.jpg"))
        assertEquals("imp-3.jpg", attachmentFor(stored, "deep/a.md", "media/x.jpg"))
        assertEquals("imp-2.pdf", attachmentFor(stored, "vault/a.md", "куда-то/doc.pdf"))
        assertNull(attachmentFor(stored, "a.md", "https://example.org/x.jpg"))
        assertNull(attachmentFor(stored, "a.md", "../../нет.png"))
        // Битая процентная запись — не повод срывать ввоз заметки.
        assertNull(attachmentFor(stored, "a.md", "100%.png"))
    }

    @Test
    fun `ссылки markdown на файлы архива становятся вложениями`() {
        val text = """
            |**Вид** ![кот](<img/кот на окне.png>) и ![](/media/x.jpg "Фото")
            |- см. [Договор](files/doc.pdf)
            |![[doc.pdf|300]]
            |![чужое](https://example.org/x.jpg)
            |```
            |![](media/x.jpg)
            |```
        """.trimMargin()
        val blocks = markdownToBlocks(text) { ref -> attachmentFor(stored, "vault/a.md", ref) }

        assertEquals(
            listOf(
                BlockType.TEXT to "", BlockType.IMAGE to "imp-1.png", BlockType.IMAGE to "imp-3.jpg",
                BlockType.BULLET to "", BlockType.FILE to "imp-2.pdf",
                BlockType.FILE to "imp-2.pdf",
                BlockType.TEXT to "", BlockType.CODE to "",
            ),
            blocks.map { it.type to it.file },
        )
        assertEquals("<b>Вид</b>  и", blocks[0].html)
        assertEquals("см.", blocks[3].html)
        assertEquals("Договор", blocks[4].html)
        assertEquals("![чужое](https://example.org/x.jpg)", blocks[6].html)
        assertEquals("![](media/x.jpg)", blocks[7].html)
        // Имя своего вложения в коде строки — буквы.
        assertEquals("<tt>![](media/imp-0.jpg)</tt> код", markdownToBlocks("`![](media/imp-0.jpg)` код") { null }.single().html)
        // Правке разметки в редакторе вложения чужого архива ни к чему: строка остаётся строкой.
        assertEquals("![](media/x.jpg)", markdownToBlocks("![](media/x.jpg)").single().html)
    }

    @Test
    fun `картинка и файл, записанные в markdown тегом, становятся вложениями`() {
        val text = """
            |до <img src="img/кот%20на%20окне.png" alt="Кот" width="300"> после
            |<IMG width=10 src=/media/x.jpg>
            |<a href='files/doc.pdf'>Счёт &amp; акт</a>, <a href="files/doc.pdf"><b>он же</b></a>
            |<video src="files/doc.pdf" controls></video>
            |<a href="files/doc.pdf">где src = x</a>
        """.trimMargin()
        val blocks = importedMarkdown(text) { ref -> attachmentFor(stored, "vault/a.md", ref) }
        assertEquals(
            listOf(
                Triple(BlockType.TEXT, "", "до  после"), Triple(BlockType.IMAGE, "imp-1.png", ""),
                Triple(BlockType.IMAGE, "imp-3.jpg", ""),
                Triple(BlockType.FILE, "imp-2.pdf", "Счёт & акт"), Triple(BlockType.FILE, "imp-2.pdf", "doc.pdf"),
                Triple(BlockType.TEXT, "", ", &lt;b&gt;он же&lt;/b&gt;&lt;/a&gt;"),
                Triple(BlockType.FILE, "imp-2.pdf", "doc.pdf"),
                Triple(BlockType.FILE, "imp-2.pdf", "где src = x"),
            ),
            blocks.map { Triple(it.type, it.file, it.html) },
        )

        val table = importedMarkdown("| <img src='doc.pdf' alt='Счёт'> &amp; | \\<img src='doc.pdf'> |") { "imp-2.pdf" }
        assertEquals(listOf(listOf("Счёт &", "<img src='doc.pdf'>")), table.first().rows)
        assertEquals(listOf("", "imp-2.pdf"), table.map { it.file })

        // Код, снятое чертой, сеть, ненайденное и `data-src` остаются текстом.
        val kept = listOf(
            "`<img src=\"doc.pdf\">`", "```\n<img src=\"doc.pdf\"> &nbsp; <br>\n```", "\\<img src=\"doc.pdf\">",
            "<img src=\"https://e.org/doc.pdf\">", "<img src=\"нет.pdf\">", "<img data-src=\"doc.pdf\">", "<span title=\"doc.pdf\">",
        )
        for (line in kept) {
            val block = importedMarkdown(line) { ref -> attachmentFor(stored, "vault/a.md", ref) }.single()
            assertEquals(line, "", block.file)
            assertEquals(line, line.trim('`', '\n').removePrefix("\\"), block.html.htmlToPlainText())
        }
    }

    @Test
    fun `вложения из ячеек таблицы встают под ней`() {
        val text = """
            || Что | Файл |
            ||---|---|
            || ![кот](img/кот%20на%20окне.png) | [Договор](files/doc.pdf) от 5 мая |
            || ![[x.jpg\|50]] | ![[doc.pdf\|300]] |
            || `![](doc.pdf)` | ![нет](нет.png) |
            |после
        """.trimMargin()
        val blocks = markdownToBlocks(text) { ref -> attachmentFor(stored, "vault/a.md", ref) }
        assertEquals(
            listOf(listOf("Что", "Файл"), listOf("кот", "Договор от 5 мая"), listOf("x.jpg", "doc.pdf"), listOf("`![](doc.pdf)`", "![нет](нет.png)")),
            blocks.first().rows,
        )
        assertEquals(
            listOf("" to "", "imp-1.png" to "", "imp-2.pdf" to "Договор", "imp-3.jpg" to "", "imp-2.pdf" to "doc.pdf", "" to "после"),
            blocks.map { it.file to it.html },
        )
    }

    @Test
    fun `сущности и br в чужом markdown - знаки и конец строки, а не буквы`() {
        fun lines(text: String) = importedMarkdown(text).map { "${it.type} ${it.html}" }
        assertEquals(listOf("TEXT 10 кг — <b>всё</b>"), lines("10&nbsp;кг &mdash; **всё**"))
        assertEquals(listOf("TEXT раз", "TEXT два", "TEXT три"), lines("раз<br>два<BR />  три<br>"))
        assertEquals(listOf("QUOTE раз", "QUOTE два"), lines("> раз<br/>два"))
        // Знак из сущности — текст: ни пометкой, ни тегом он не становится.
        assertEquals(listOf("TEXT *а* &lt;u&gt;б&lt;/u&gt; &amp;nbsp;"), lines("&#42;а&#42; &lt;u&gt;б&lt;/u&gt; &amp;nbsp;"))
        // Незнакомая сущность, снятая чертой и та, что в коде, — как есть.
        assertEquals(listOf("TEXT &amp;foo; &amp;nbsp; &lt;br&gt; <tt>&amp;nbsp;&lt;br&gt;</tt>"), lines("&foo; \\&nbsp; \\<br> `&nbsp;<br>`"))
        assertEquals(
            listOf(listOf("а | б", "в\nг", "&nbsp;")),
            importedMarkdown("| а &#124; б | в<br>г | \\&nbsp; |").single().rows,
        )
        // Тег перевода, набранный сущностями, — его буквы, а не перевод: порознь его скобки сложились бы в него.
        assertEquals(
            listOf(listOf("<br>", "a <br/> b", "<br>", "<br >", "<br>\nв", "&lt;br&gt;", "б  в")),
            importedMarkdown("| &lt;br&gt; | a &#60;BR/&#x3E; b | &lt;br> | &#x3c;br &gt; | &lt;br&gt;<br>в | \\&lt;br&gt; | б&#13;&#10;в |")
                .single().rows.map { row -> row.map { it.replace("BR", "br") } },
        )
        // Сущность не подделает нашу метку отложенного куска.
        assertEquals(listOf("TEXT &amp;#xE020;7&amp;#57377; <tt>к</tt>"), lines("&#xE020;7&#57377; `к`"))

        // Чужой файл — это `.md`, Joplin и Markdown из Standard Notes, а `.txt` и режим разметки человек набирает сам.
        val text = "а&nbsp;б<br>в"
        assertEquals(listOf("а б", "в"), parseMarkdownFile(text, "a.md")!!.blocks.map { it.html })
        assertEquals(listOf("а б", "в"), parseJoplinItem("Т\n\n$text\n\nid: 1\ntype_: 1")!!.blocks.map { it.html })
        assertEquals(listOf("а&amp;nbsp;б&lt;br&gt;в"), parseMarkdownFile(text, "a.txt")!!.blocks.map { it.html })
        assertEquals(listOf("а&amp;nbsp;б&lt;br&gt;в"), markdownToNoteBlocks(text, emptyList()).map { it.html })
    }

    @Test
    fun `joplin - картинка, которой задали размер, остаётся в заметке`() {
        val id = "1b175bb38bba47baac22b0b47f778113"
        val raw = "Т\n\n<img src=\":/$id\" alt=\"\" width=\"300\" height=\"200\" class=\"jop-noMdConv\">\n\nid: a\ntype_: 1"
        val note = parseJoplinItem(raw) { ref -> "imp-1.png".takeIf { ref == ":/$id" } }!!
        assertEquals(listOf(BlockType.IMAGE to "imp-1.png"), note.blocks.map { it.type to it.file })
    }

    @Test
    fun `joplin - перевод строки в конце файла и вложение не картинкой`() {
        val id = "1b175bb38bba47baac22b0b47f778113"
        for (end in listOf("", "\n", "\r\n", "\n\n")) {
            val raw = "Счёт\n\n[scan.pdf](:/$id) и ![](:/$id)\n\nid: a\ntype_: 1$end"
            val note = parseJoplinItem(raw) { ref -> "imp-7.pdf".takeIf { ref == ":/$id" } }!!
            assertEquals(listOf("scan.pdf", "imp-7.pdf", "и"), note.blocks.map { it.html })
            assertEquals(listOf("imp-7.pdf", "imp-7.pdf", ""), note.blocks.map { it.file })
        }
    }

    @Test
    fun `заголовок длиннее предела уходит в текст целиком`() {
        val long = "а<" + "б".repeat(TITLE_MAX - 3) + "\uD83D\uDE00 хвост"
        val note = parseMarkdownFile("# " + long.replace("<", "&lt;") + "\n\nтекст", "n.md")!!
        assertEquals(long, note.title)

        val (title, blocks) = shortTitle(note.title, note.blocks)
        // Смайлик на самой границе не разрезан.
        assertEquals(long.take(TITLE_MAX - 1), title)
        assertEquals(listOf(long.take(TITLE_MAX - 1), "\uD83D\uDE00 хвост", "текст"), text(note.copy(blocks = blocks)))
        assertSame(blocks, shortTitle(title, blocks).second)
    }

    @Test
    fun `дата iso учитывает пояс`() {
        val utc = isoToMillis("2024-01-15T10:15:00Z")
        assertEquals(1705313700000L, utc)
        assertEquals(utc, isoToMillis("2024-01-15T13:15:00+03:00"))
        assertEquals(utc, isoToMillis("2024-01-15T02:15:00-0800"))
        assertEquals(utc + 250, isoToMillis("2024-01-15T10:15:00.250Z"))
        // Без пояса — UTC, как и раньше.
        assertEquals(utc, isoToMillis("2024-01-15T10:15:00"))
        assertEquals(0L, isoToMillis(""))
        assertEquals(0L, isoToMillis("вчера"))
    }
}

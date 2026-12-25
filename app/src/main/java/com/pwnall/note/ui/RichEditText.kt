package com.pwnall.note.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.CharacterStyle
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.URLSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.ActionMode
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.text.HtmlCompat
import androidx.core.text.toHtml
import androidx.core.view.ViewCompat
import com.pwnall.note.Align
import com.pwnall.note.Block
import com.pwnall.note.BlockType
import com.pwnall.note.HIGHLIGHT_BG
import com.pwnall.note.HIGHLIGHT_FG
import com.pwnall.note.LinkTarget
import com.pwnall.note.MD_INDENT
import com.pwnall.note.R
import com.pwnall.note.linkAt

// Пометки — Long: восемь бит флагов, над ними цвет выделения, ещё выше — цвет букв.
// В Int два цвета по 24 бита не влезают, а оба должны переживать перепечатку слова.
const val BOLD = Typeface.BOLD.toLong()
const val ITALIC = Typeface.ITALIC.toLong()

/**
 * Пометки, которых у [Typeface] нет: его собственные заняли два младших бита, дальше наши.
 * Выделение — это сразу две пометки, фон и цвет букв поверх него, но переключается как одна.
 */
const val UNDERLINE = 1L shl 2
const val STRIKE = 1L shl 3
const val HIGHLIGHT = 1L shl 4
/** Буквы своего цвета — он лежит в пометке над цветом выделения. */
const val COLOURED = 1L shl 5

/**
 * Цвет выделения едет в той же пометке, над флагами: так его сохраняют и перепечатка слова
 * клавиатурой ([typedRuns]), и склейка одинаковых кусков. Без этого выделение любого цвета
 * с первой же набранной в нём буквы становилось бы жёлтым.
 */
private const val COLOR_SHIFT = 8
private const val HIGHLIGHT_RGB = 0xFFFFFFL shl COLOR_SHIFT
private const val INK_SHIFT = 32
private const val INK_RGB = 0xFFFFFFL shl INK_SHIFT

/** Непрозрачность: в html цвета едут без альфы, а спану она нужна целиком. */
private const val OPAQUE = 0xFF shl 24

private const val MENU_BOLD = 1
private const val MENU_ITALIC = 2
private const val MENU_HEAD = 3
private const val MENU_ALIGN_START = 4
private const val MENU_ALIGN_CENTER = 5
private const val MENU_ALIGN_END = 6
private const val MENU_DICTATE = 7
private const val MENU_HIGHLIGHT = 8
private const val MENU_HIGHLIGHT_COLOR = 9

/** Пометка «выделено цветом [rgb]». */
internal fun highlighted(rgb: Int): Long = HIGHLIGHT or ((rgb.toLong() and 0xFFFFFF) shl COLOR_SHIFT)

/** Цвет выделения из пометки — без альфы, как он и лежит в html. */
internal fun highlightRgb(marks: Long): Int = ((marks and HIGHLIGHT_RGB) ushr COLOR_SHIFT).toInt()

/** Пометки с цветом букв [rgb]; null — буквы снова цвета темы. */
internal fun inked(marks: Long, rgb: Int?): Long {
    val plain = marks and COLOURED.inv() and INK_RGB.inv()
    return if (rgb == null) plain else plain or COLOURED or ((rgb.toLong() and 0xFFFFFF) shl INK_SHIFT)
}

/** Цвет букв из пометки. null — своего цвета нет, буквы цвета темы. */
internal fun inkRgb(marks: Long): Int? =
    if (marks and COLOURED == 0L) null else ((marks and INK_RGB) ushr INK_SHIFT).toInt()

/** Пометки с переключённой [style]. Выделение ставится жёлтым, а снимается вместе с цветом. */
internal fun toggleMark(marks: Long, style: Long): Long = when {
    marks and style == 0L -> marks or (if (style == HIGHLIGHT) highlighted(HIGHLIGHT_BG) else style)
    style == HIGHLIGHT -> marks and HIGHLIGHT_RGB.inv() and HIGHLIGHT.inv()
    else -> marks and style.inv()
}

/** Цвет букв поверх выделения: тёмный на светлом, белый на тёмном — читается на любом. */
internal fun highlightInk(rgb: Int): Int =
    if (Color(rgb or OPAQUE).luminance() > 0.2f) HIGHLIGHT_FG else 0xFFFFFF

/** Inline HTML for one line — `Html.toHtml` always wraps in `<p>`, which we do not need. */
fun CharSequence.toStoredHtml(): String {
    if (isEmpty()) return ""
    val spanned = this as? Spanned ?: SpannableString(this)
    // Обрезаются только переводы строк вокруг тега абзаца: пробел на конце строки поставил
    // человек, и терять его нельзя — следующее слово приклеится к предыдущему.
    return spanned.toHtml(HtmlCompat.TO_HTML_PARAGRAPH_LINES_CONSECUTIVE)
        .trim('\n')
        .replace(Regex("^<p[^>]*>"), "")
        .replace(Regex("</p>$"), "")
        .trim('\n')
}

fun String.toSpanned(): Spanned {
    if (isEmpty()) return SpannableString("")
    // Разбор html выбрасывает табуляцию и пробел в начале строки, а поставил их человек: табуляция едет через
    // разбор другим знаком, пробел возвращается на место.
    val tab = if ("&#9;" in this) tabStandIn() else null
    val parsed = HtmlCompat.fromHtml(if (tab == null) this else replace("&#9;", "$tab"), HtmlCompat.FROM_HTML_MODE_COMPACT)
    var end = parsed.length
    while (end > 0 && parsed[end - 1] == '\n') end--
    val out = SpannableStringBuilder(parsed, 0, end)
    if (tab != null) for (i in out.indices) if (out[i] == tab) out.replace(i, i + 1, "\t")
    if (LEADING_SPACE.containsMatchIn(this) && !out.startsWith(" ")) out.insert(0, " ")
    return out
}

/** Знак из области частного использования, которого в этой строке нет ни самого, ни кодом: значок иконочного шрифта — тоже текст. */
private fun String.tabStandIn(): Char = ('\uE000'..'\uE0FF').firstOrNull {
    it !in this && "&#${it.code};" !in this && !contains("&#x${it.code.toString(16)};", ignoreCase = true)
} ?: '\uE009'

/** Пробел раньше первой буквы, в том числе внутри пометки. После переноса строки это уже не начало. */
private val LEADING_SPACE = Regex("^(?:<(?!br)[^>]+>){0,64} ")

fun String.htmlToPlain(): String = toSpanned().toString()

/** Кусок набранного со своей пометкой: `[from, to)` внутри нового текста. */
internal data class Painted(val from: Int, val to: Int, val marks: Long)

/**
 * Чем красить только что набранное. Клавиатура ведёт слово целиком и на каждую букву
 * переписывает всё слово, поэтому «что изменилось» приходится считать самим: совпавшее
 * начало остаётся при прежних пометках [oldMarks], а [styles] получает только дописанное.
 *
 * Без этого пометка из тулбара растекалась бы на всё слово, а снятая — стирала бы его целиком.
 * Одинаковые подряд знаки отдаются одним куском: иначе в html копилось бы `<b>л</b><b>ю</b>`.
 */
internal fun typedRuns(
    old: CharSequence,
    new: CharSequence,
    oldMarks: LongArray,
    styles: Long,
): List<Painted> {
    var head = 0
    while (head < old.length && head < new.length && old[head] == new[head]) head++
    // Совпала лишь половина эмодзи — оно новое целиком: пометка, оборванная посреди пары, стёрла бы его из html.
    if (head > 0 && old[head - 1].isHighSurrogate()) head--
    // Хвост считается отдельно: правят и середину слова, и тогда неизменным остаётся конец,
    // а не только начало. Без этого буква посреди «любви» снимала бы пометку со всего хвоста.
    var tail = 0
    val room = minOf(old.length, new.length) - head
    while (tail < room && old[old.length - 1 - tail] == new[new.length - 1 - tail]) tail++
    if (tail > 0 && new[new.length - tail].isLowSurrogate()) tail--
    fun markAt(index: Int): Long {
        val from = when {
            index < head -> index
            index >= new.length - tail -> old.length - (new.length - index)
            else -> return styles
        }
        return if (from in oldMarks.indices) oldMarks[from] else styles
    }
    val out = mutableListOf<Painted>()
    var from = 0
    while (from < new.length) {
        val mark = markAt(from)
        var to = from + 1
        while (to < new.length && markAt(to) == mark) to++
        out += Painted(from, to, mark)
        from = to
    }
    return out
}

/**
 * Кусок заметки одним полем ввода. Пометки — настоящие спаны, поэтому текст оформляется прямо
 * при наборе.
 *
 * Подряд идущая проза живёт в одном поле целиком: абзацы разделены переводом строки, и тогда
 * выделение, удаление и ходьба курсором через абзацы достаются от системы даром. Строка со
 * своим значком сбоку — заголовок, список, галочка, цитата — остаётся в поле одна, и там Enter
 * по-прежнему приходит действием клавиатуры и означает «раздели блок».
 */
class RichEditText(context: Context) : EditText(context) {

    /** Абзацы поля как inline-html, по одному на абзац. У одиночной строки он один. */
    var onParagraphs: ((List<String>) -> Unit)? = null
    var onSplit: ((List<String>) -> Unit)? = null
    var onBackspaceAtStart: (() -> Unit)? = null
    var onFocusGained: ((RichEditText) -> Unit)? = null
    /** Набор пометок под курсором — тулбар подсвечивает по нему свои кнопки. */
    var onStyleState: ((styles: Long) -> Unit)? = null

    /** В каком абзаце сейчас курсор: по нему экран понимает, к какому блоку относятся кнопки. */
    var onCaretParagraph: ((Int) -> Unit)? = null

    /** Двойное нажатие по ссылке. Открывать её решает редактор, а не строка текста. */
    var onLinkTap: ((LinkTarget) -> Unit)? = null

    /** «Заголовок» из меню выделения: заголовком становится вся строка, а не выделенные слова. */
    var onHeading: (() -> Unit)? = null

    /** Выравнивание из меню выделения: как и заголовок, оно у всей строки, а не у слов. */
    var onAlign: ((Align) -> Unit)? = null

    /** Кружок цвета из меню выделения: выбор начинают с того цвета, что у выделенного сейчас. */
    var onHighlightColor: ((rgb: Int) -> Unit)? = null

    /** «Диктовать» из меню курсора: надиктованное пойдёт ровно туда, где курсор и стоит. */
    var onDictate: (() -> Unit)? = null

    /** Styles applied to text typed next — mirrors the cursor position, or a toolbar toggle. */
    var styles = 0L
        private set

    /**
     * Текст защищённой заметки: клавиатура не учится на набранном ([NoImeLearning]). Флаг она читает
     * только при новом соединении — поле в фокусе переподключаем сразу.
     */
    var noLearning = false
        set(value) {
            if (field == value) return
            field = value
            if (hasFocus()) context.getSystemService(InputMethodManager::class.java)?.restartInput(this)
        }

    /**
     * Копия из защищённой заметки уходит в буфер сразу с пометкой «секрет» ([markSensitive]). Пометить после
     * системной нельзя: та уже побывала бы в превью буфера и в истории клавиатуры.
     */
    override fun onTextContextMenuItem(id: Int): Boolean {
        val start = minOf(selectionStart, selectionEnd)
        val end = maxOf(selectionStart, selectionEnd)
        if (!noLearning || (id != android.R.id.copy && id != android.R.id.cut) || start < 0 || start == end) {
            return super.onTextContextMenuItem(id)
        }
        val clip = ClipData.newPlainText(null, text.subSequence(start, end)).markSensitive()
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
        // Свёрнутое выделение закрывает и меню выделения — как у системного «Копировать».
        if (id == android.R.id.cut) text.delete(start, end) else setSelection(end)
        return true
    }

    /** Поле держит несколько абзацев: перевод строки в нём — обычный знак, а не новый блок. */
    private var multiline = false

    /** Что поле в последний раз отдало наружу — по нему видно, своё ли это эхо вернулось. */
    private var emitted: List<String> = emptyList()

    private var muted = false
    private var insertStart = 0
    private var insertCount = 0
    private var typing = false
    /** Что клавиатура сейчас переписывает и какими пометками это было помечено до правки. */
    private var replaced: CharSequence = ""
    private var replacedMarks = LongArray(0)
    private var ready = false
    private var cursorColor = 0

    /** «Открыть ссылку» в действиях TalkBack, пока курсор на ссылке. NO_ID — действия сейчас нет. */
    private var linkAction = NO_ID

    // Двойное нажатие: обычное выделение слова системе оставляем, ссылку разбираем сами.
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            val target = linkUnder(offsetAt(e.x, e.y)) ?: return false
            onLinkTap?.invoke(target)
            return true
        }
    })

    /** Ссылка на позиции [at]. */
    private fun linkUnder(at: Int): LinkTarget? {
        if (at < 0) return null
        // У ссылки с текстом адреса в буквах нет — он живёт пометкой, её и спрашиваем первой.
        val marked = (text as? Spanned)?.getSpans(at, at, URLSpan::class.java)?.firstOrNull()
        return marked?.let { LinkTarget(it.url, external = true) } ?: linkAt(text?.toString().orEmpty(), at)
    }

    /**
     * Двойное нажатие TalkBack — это нажатие на поле, а не жест по ссылке: ему ссылка открывается
     * действием, и только пока курсор на ней, — иначе пункт в меню действий ничего бы не делал.
     */
    private fun updateLinkAction() {
        val onLink = linkUnder(selectionStart) != null
        if (onLink == (linkAction != NO_ID)) return
        if (onLink) {
            linkAction = ViewCompat.addAccessibilityAction(this, context.getString(R.string.open_link)) { _, _ ->
                val target = linkUnder(selectionStart)
                target?.let { onLinkTap?.invoke(it) }
                target != null
            }
        } else {
            ViewCompat.removeAccessibilityAction(this, linkAction)
            linkAction = NO_ID
        }
    }

    init {
        background = null
        setPadding(0, 0, 0, 0)
        imeOptions = EditorInfo.IME_ACTION_NEXT
        // Однострочному полю Android сам ставит предел в 5000 знаков и обрезает по нему текст — если своего нет.
        filters = arrayOf(InputFilter.LengthFilter(Int.MAX_VALUE))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setHorizontallyScrolling(false)
        maxLines = Integer.MAX_VALUE
        setOnEditorActionListener { _, actionId, event ->
            // Настоящая клавиша Enter приходит сюда же, на прежних Android — без действия; в прозе она сама
            // ставит перевод строки.
            val key = actionId == EditorInfo.IME_NULL && event?.keyCode == KeyEvent.KEYCODE_ENTER && !multiline
            if (actionId == EditorInfo.IME_ACTION_NEXT || key) {
                // Клавишу отпустили — второй раз не режем.
                if (event == null || event.action == KeyEvent.ACTION_DOWN) {
                    if (multiline) text?.replace(selectionFrom(), selectionTo(), "\n") else splitAt(selectionFrom(), 0)
                }
                true
            } else {
                false
            }
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                // Hold the current typing styles while the text changes: the selection moves first
                // on some IMEs and would otherwise reset them before the span is applied.
                if (muted) return
                typing = true
                // Клавиатура ведёт слово целиком: на каждую букву она переписывает всё слово,
                // а не дописывает знак. Поэтому запоминаем, что было и как оно было помечено, —
                // иначе новая пометка растеклась бы на всё слово, а снятая стёрла бы его целиком.
                replaced = s?.subSequence(start, start + count)?.toString().orEmpty()
                replacedMarks = LongArray(count) { stylesIn(start + it, start + it + 1) }
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (muted) return
                insertStart = start
                insertCount = count
            }

            override fun afterTextChanged(s: Editable) {
                if (muted) {
                    typing = false
                    return
                }
                if (insertCount > 0) paintTyped(insertStart, insertCount)
                // Вставка из Windows: строки в ней кончаются на \r\n, и \r остался бы в сохранённом знаком «&#13;».
                muted = true
                for (i in (insertStart + insertCount).coerceAtMost(s.length) - 1 downTo insertStart) {
                    if (s[i] == '\r') s.replace(i, i + 1, if (s.getOrNull(i + 1) == '\n') "" else "\n")
                }
                muted = false
                insertCount = 0
                typing = false
                // В одиночной строке перевод строки означает «раздели блок» — так приезжает
                // вставка из нескольких строк. В прозе он свой, обычный знак между абзацами.
                if (!multiline) {
                    val newline = s.indexOf('\n')
                    if (newline >= 0) {
                        splitAt(newline, 1)
                        return
                    }
                }
                emit()
            }
        })
        setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onFocusGained?.invoke(this) }
        // Меню выделения — системное: свои пункты дописываются к «Вырезать/Копировать/Вставить».
        customSelectionActionModeCallback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.add(Menu.NONE, MENU_BOLD, Menu.NONE, R.string.bold)
                menu.add(Menu.NONE, MENU_ITALIC, Menu.NONE, R.string.italic)
                menu.add(Menu.NONE, MENU_HIGHLIGHT, Menu.NONE, R.string.highlight_text)
                // Показывать ли кружок и каким цветом — решает onPrepareActionMode.
                menu.add(Menu.NONE, MENU_HIGHLIGHT_COLOR, Menu.NONE, "")
                    .setVisible(false)
                    .setContentDescription(context.getString(R.string.highlight_colour))
                menu.add(Menu.NONE, MENU_HEAD, Menu.NONE, R.string.heading)
                menu.add(Menu.NONE, MENU_ALIGN_START, Menu.NONE, R.string.align_start)
                menu.add(Menu.NONE, MENU_ALIGN_CENTER, Menu.NONE, R.string.align_center)
                menu.add(Menu.NONE, MENU_ALIGN_END, Menu.NONE, R.string.align_end)
                return true
            }

            // Система зовёт это сразу после создания меню и снова, когда отпускают ручку
            // выделения: кружок есть, только пока всё выделенное подсвечено.
            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                val marks = stylesIn(selectionFrom(), selectionTo())
                val swatch = menu.findItem(MENU_HIGHLIGHT_COLOR) ?: return false
                swatch.isVisible = marks and HIGHLIGHT != 0L
                swatch.title = colorDot(highlightRgb(marks))
                return true
            }

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean =
                when (item.itemId) {
                    MENU_BOLD -> { toggleStyle(BOLD); true }
                    MENU_ITALIC -> { toggleStyle(ITALIC); true }
                    MENU_HIGHLIGHT -> { toggleStyle(HIGHLIGHT); mode.invalidate(); true }
                    // Меню не закрываем: окно выбора само спрячет его, сохранив выделенное, —
                    // новый цвет ляжет на него же, а меню вернётся уже с новым кружком.
                    MENU_HIGHLIGHT_COLOR -> {
                        onHighlightColor?.invoke(highlightRgb(stylesIn(selectionFrom(), selectionTo())))
                        true
                    }
                    MENU_HEAD -> { onHeading?.invoke(); mode.finish(); true }
                    MENU_ALIGN_START -> { onAlign?.invoke(Align.START); mode.finish(); true }
                    MENU_ALIGN_CENTER -> { onAlign?.invoke(Align.CENTER); mode.finish(); true }
                    MENU_ALIGN_END -> { onAlign?.invoke(Align.END); mode.finish(); true }
                    else -> false
                }

            override fun onDestroyActionMode(mode: ActionMode) = Unit
        }
        // Меню курсора — то, где «Выделить всё» и «Вставить». Диктовка тут именно вставка:
        // текст ложится в то место, куда человек только что ткнул, а не в конец заметки.
        customInsertionActionModeCallback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.add(Menu.NONE, MENU_DICTATE, Menu.NONE, R.string.dictate)
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean =
                if (item.itemId == MENU_DICTATE) {
                    // Меню закрываем сами: пока оно висит, курсора на экране не видно, а
                    // диктовка пишет именно к нему.
                    mode.finish()
                    onDictate?.invoke()
                    true
                } else {
                    false
                }

            override fun onDestroyActionMode(mode: ActionMode) = Unit
        }
        ready = true
    }

    /** Кладёт в поле готовые абзацы: между ними перевод строки, пометки каждого при нём. */
    fun setParagraphs(htmls: List<String>) {
        emitted = htmls
        muted = true
        val text = SpannableStringBuilder()
        htmls.forEachIndexed { index, html ->
            if (index > 0) text.append('\n')
            text.append(html.toSpanned())
        }
        setText(text)
        muted = false
    }

    /**
     * Переключает поле между «одна строка» и «проза с абзацами». Тип ввода трогается только
     * при смене: его переустановка сбрасывает соединение с клавиатурой и позицию курсора.
     */
    fun setMultiline(on: Boolean) {
        if (multiline == on) return
        multiline = on
        val base = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        // setInputType сразу вызывает restartInput: действие Enter должно быть готово
        // до этого, иначе клавиатура получит старое UNSPECIFIED и покажет «Готово».
        // setImeOptions сам соединение не обновляет — повторный фокус лишь скрывал ошибку.
        imeOptions = if (on) EditorInfo.IME_ACTION_UNSPECIFIED else EditorInfo.IME_ACTION_NEXT
        // Смена типа переставляет текст заново: это не набор, и резать по переводам строк или отдавать нечего.
        muted = true
        inputType = if (on) base or InputType.TYPE_TEXT_FLAG_MULTI_LINE else base
        muted = false
        // setInputType без флага многострочности делает поле однострочным: текст перестаёт
        // переноситься и уезжает вбок. Возвращаем перенос — строка списка и заголовок должны
        // разворачиваться на сколько нужно, просто Enter у них означает другое.
        setHorizontallyScrolling(false)
        maxLines = Integer.MAX_VALUE
    }

    /** Где стоит курсор внутри своего абзаца: смещение от начала абзаца, а не поля. */
    fun caretInParagraph(): Int {
        val at = selectionStart.coerceAtLeast(0)
        return at - paragraphStart(paragraphAt(at))
    }

    /** Знак прямо перед курсором. Пусто — курсор в начале поля или абзаца. */
    fun charBeforeCaret(): Char? {
        val editable = text ?: return null
        val at = selectionEnd.coerceIn(0, editable.length)
        return if (at == 0) null else editable[at - 1]
    }

    /** Абзацы поля как html. Границы — переводы строки, пометки режутся вместе с текстом. */
    fun paragraphs(): List<String> {
        val editable = text ?: return listOf("")
        val out = mutableListOf<String>()
        var from = 0
        while (true) {
            val cut = indexOfNewline(editable, from)
            val end = if (cut < 0) editable.length else cut
            out += htmlOf(editable, from, end)
            if (cut < 0) break
            from = cut + 1
        }
        return out
    }

    /** Кусок поля как html — без подчёркивания слова, которое клавиатура ещё набирает: это не пометка человека. */
    private fun htmlOf(source: Editable, from: Int, to: Int): String {
        val part = SpannableStringBuilder(source, from, to)
        part.getSpans(0, part.length, Any::class.java).filter { part.composing(it) }.forEach(part::removeSpan)
        return part.toStoredHtml()
    }

    /** Подсветка набираемого слова: её ставит и снимает клавиатура. */
    private fun Spanned.composing(span: Any): Boolean = getSpanFlags(span) and Spanned.SPAN_COMPOSING != 0

    /** Края выделения: тянули его и справа налево. Без выделения — оба на курсоре. */
    private fun selectionFrom(): Int = minOf(selectionStart, selectionEnd).coerceAtLeast(0)

    private fun selectionTo(): Int = maxOf(selectionStart, selectionEnd).coerceAtLeast(0)

    /** Номер абзаца, в котором стоит смещение [offset]. */
    fun paragraphAt(offset: Int): Int {
        val editable = text ?: return 0
        val at = offset.coerceIn(0, editable.length)
        var count = 0
        for (i in 0 until at) if (editable[i] == '\n') count++
        return count
    }

    /** Смещение начала абзаца [index]. За последним абзацем — конец поля. */
    fun paragraphStart(index: Int): Int {
        val editable = text ?: return 0
        if (index <= 0) return 0
        var seen = 0
        for (i in 0 until editable.length) {
            if (editable[i] != '\n') continue
            seen++
            if (seen == index) return i + 1
        }
        return editable.length
    }

    /** Смещение конца абзаца [index] — до перевода строки, а не после него. */
    fun paragraphEnd(index: Int): Int {
        val editable = text ?: return 0
        val cut = indexOfNewline(editable, paragraphStart(index))
        return if (cut < 0) editable.length else cut
    }

    private fun indexOfNewline(text: CharSequence, from: Int): Int {
        for (i in from until text.length) if (text[i] == '\n') return i
        return -1
    }

    /**
     * Абзацы, пришедшие снаружи. Своё же эхо игнорируется — иначе поле переписывало бы себя
     * на каждой букве, теряя курсор и составной набор клавиатуры. А вот чужая правка (строка
     * стала заголовком, вернулось удалённое, приехала разметка) до экрана обязана дойти.
     */
    fun syncParagraphs(htmls: List<String>) {
        if (htmls == emitted) return
        val caret = selectionStart
        setParagraphs(htmls)
        setSelection(caret.coerceIn(0, length()))
    }

    private fun emit() {
        emitted = paragraphs()
        onParagraphs?.invoke(emitted)
    }

    fun setAlign(align: Align) {
        textAlignment = when (align) {
            Align.START -> TEXT_ALIGNMENT_TEXT_START
            Align.CENTER -> TEXT_ALIGNMENT_CENTER
            Align.END -> TEXT_ALIGNMENT_TEXT_END
        }
    }

    fun setStruckThrough(on: Boolean) {
        paintFlags = if (on) paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        else paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
    }

    /** Цвет ссылок из темы: на фоне заметки он может не читаться, и тогда его сдвигают ([LocalNoteInk]). */
    val themeLink = linkTextColors.defaultColor

    fun applyStyle(style: TextStyle, hintColor: Int) {
        setTextColor(style.color.toArgb())
        setHintTextColor(hintColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, style.fontSize.value)
        setTypeface(null, if ((style.fontWeight?.weight ?: 0) >= 600) Typeface.BOLD else Typeface.NORMAL)
        setLineSpacing(0f, 1.15f)
        val color = style.color.toArgb()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && cursorColor != color) {
            cursorColor = color
            textCursorDrawable = GradientDrawable().apply {
                setSize((resources.displayMetrics.density * 2).toInt(), 0)
                setColor(color)
            }
        }
    }

    /** Снимает пометку, только когда она стоит на всём выделенном, иначе ставит там, где её нет. Прочие не трогает. */
    fun toggleStyle(style: Long) {
        val partly = runs(selectionFrom(), selectionTo()).any { it.marks and style == 0L }
        restyle { if (partly && it and style != 0L) it else toggleMark(it, style) }
    }

    /** Перекрашивает выделенное. Прочие пометки под ним — жирный, курсив — остаются как были. */
    fun recolorHighlight(rgb: Int) = restyle { it and HIGHLIGHT_RGB.inv() or highlighted(rgb) }

    /** Цвет букв выделенного, а без выделения — того, что наберут дальше. null — цвет темы. */
    fun recolorInk(rgb: Int?) = restyle { inked(it, rgb) }

    /**
     * Правит пометки выделенного кусками: у каждого куска они свои — жирный, выделение, —
     * и [change] меняет в них только своё. Без выделения правится то, чем будут печатать.
     */
    private fun restyle(change: (Long) -> Long) {
        val start = selectionFrom()
        val end = selectionTo()
        if (end > start) {
            muted = true
            runs(start, end).forEach { applyExact(change(it.marks), it.from, it.to) }
            muted = false
            styles = stylesIn(start, end)
            emit()
        } else {
            styles = change(styles)
        }
        onStyleState?.invoke(styles)
    }

    /** Куски `[start, end)` с одинаковыми пометками. */
    private fun runs(start: Int, end: Int): List<Painted> {
        val editable = text ?: return emptyList()
        val out = mutableListOf<Painted>()
        var from = start
        while (from < end) {
            val marks = stylesIn(from, from + 1)
            var to = from
            do to = editable.nextSpanTransition(to, end, CharacterStyle::class.java)
            while (to < end && stylesIn(to, to + 1) == marks)
            out += Painted(from, to, marks)
            from = to
        }
        return out
    }

    /**
     * Кружок цвета для меню выделения. Значков меню не показывает, только текст, поэтому кружок —
     * картинка поверх знака «●». Обводка — чтобы бледный цвет не растворился в светлом меню.
     */
    private fun colorDot(rgb: Int): CharSequence {
        val size = (18 * resources.displayMetrics.density).toInt()
        val dot = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(rgb or OPAQUE)
            setStroke(resources.displayMetrics.density.toInt().coerceAtLeast(1), currentHintTextColor)
            setBounds(0, 0, size, size)
        }
        return SpannableString("●").apply { setSpan(ImageSpan(dot), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    }

    /**
     * Сдвиг строки на одну ступень. Правится само поле, а не блок: текст в поле живёт своей
     * жизнью с момента создания, и подменять его снаружи значило бы терять позицию курсора.
     */
    fun shiftIndent(deeper: Boolean) {
        val editable = text ?: return
        val start = paragraphStart(paragraphAt(selectionStart))
        muted = true
        if (deeper) {
            editable.insert(start, MD_INDENT)
        } else {
            var width = 0
            // Обычный пробел тоже считается: отступ мог приехать из разметки, а не отсюда.
            while (width < MD_INDENT.length && start + width < editable.length &&
                (editable[start + width] == MD_INDENT[0] || editable[start + width] == ' ')
            ) width++
            if (width > 0) editable.delete(start, start + width)
        }
        muted = false
        emit()
    }

    /** Вставляет готовый текст по курсору: как напечатанный, но без пометок под ним. */
    fun appendPlain(addition: String) {
        val editable = text ?: return
        val at = selectionEnd.coerceIn(0, editable.length)
        muted = true
        editable.insert(at, addition)
        muted = false
        setSelection(at + addition.length)
        emit()
    }

    /**
     * Дописывает в конец строки готовый html и оставляет курсор на шве. Так склеиваются две
     * строки: пометки обеих остаются при себе, потому что переносится не текст, а разметка,
     * а шов известен точно — это длина строки до приписки, а не пересчёт html в буквы.
     */
    fun appendHtml(html: String) {
        val editable = text ?: return
        val seam = editable.length
        muted = true
        editable.append(html.toSpanned())
        muted = false
        setSelection(seam)
        emit()
    }

    /** Дописывает ссылку: на экране виден текст, адрес живёт пометкой и уезжает в html. */
    fun appendLink(label: String, url: String) {
        val editable = text ?: return
        val at = selectionEnd.coerceIn(0, editable.length)
        muted = true
        editable.insert(at, label)
        editable.setSpan(URLSpan(url), at, at + label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        muted = false
        setSelection(at + label.length)
        emit()
    }

    /** Красит только что набранное — что каким, решает [typedRuns]. */
    private fun paintTyped(start: Int, count: Int) {
        val editable = text ?: return
        if (start < 0 || start + count > editable.length) return
        val typed = editable.subSequence(start, start + count)
        typedRuns(replaced, typed, replacedMarks, styles).forEach { run ->
            applyExact(run.marks, start + run.from, start + run.to)
        }
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (!ready) return
        updateLinkAction()
        // Текст, поставленный снаружи, тоже двигает курсор — но это не человек, и тулбару
        // с экраном об этом знать незачем: иначе кнопки начнут править чужую строку.
        if (muted || !hasFocus()) return
        if (!typing) styles = stylesIn(selectionFrom(), selectionTo())
        onStyleState?.invoke(styles)
        onCaretParagraph?.invoke(paragraphAt(selStart))
    }

    // Нажатие целиком остаётся за EditText: он сам зовёт performClick, сам ставит курсор и
    // сам выделяет слово. Мы только подсматриваем за событиями ради двойного тапа по ссылке.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val handled = super.onTouchEvent(event)
        taps.onTouchEvent(event)
        return handled
    }

    /** Позиция в тексте под пальцем. Нет разметки — нет и позиции. */
    private fun offsetAt(x: Float, y: Float): Int {
        val laidOut = layout ?: return -1
        val line = laidOut.getLineForVertical((y - totalPaddingTop + scrollY).toInt())
        return laidOut.getOffsetForHorizontal(line, x - totalPaddingLeft + scrollX)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        if (noLearning) outAttrs.imeOptions = outAttrs.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        return object : InputConnectionWrapper(base, true) {
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
                beforeLength > 0 && backspaceAtStart() || super.deleteSurroundingText(beforeLength, afterLength)

            // Клавиатуры шлют и так: счёт идёт знаками, а не половинками эмодзи.
            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
                beforeLength > 0 && backspaceAtStart() || super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DEL && backspaceAtStart()) {
                    return true
                }
                return super.sendKeyEvent(event)
            }
        }
    }

    /** Настоящая клавиатура идёт мимо [onCreateInputConnection]. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        keyCode == KeyEvent.KEYCODE_DEL && backspaceAtStart() || super.onKeyDown(keyCode, event)

    /** Стирать в начале поля нечего: склеить строку с предыдущей — дело экрана. false — курсор не там. */
    private fun backspaceAtStart(): Boolean {
        if (selectionStart != 0 || selectionEnd != 0) return false
        onBackspaceAtStart?.invoke()
        return true
    }

    private fun splitAt(cut: Int, skip: Int) {
        val editable = text ?: return
        val at = cut.coerceIn(0, editable.length)
        val from = (at + skip).coerceAtMost(editable.length)
        // Хвост уезжает не одной строкой, а по абзацам: вставка из трёх строк должна дать
        // три строки заметки, а не одну с переводами строки внутри html.
        val tail = SpannableStringBuilder(editable, from, editable.length)
        val pieces = mutableListOf<String>()
        var start = 0
        while (true) {
            val newline = indexOfNewline(tail, start)
            val end = if (newline < 0) tail.length else newline
            pieces += htmlOf(tail, start, end)
            if (newline < 0) break
            start = newline + 1
        }
        muted = true
        editable.delete(at, editable.length)
        muted = false
        emit()
        onSplit?.invoke(pieces)
    }

    private fun stylesIn(start: Int, end: Int): Long {
        val editable = text ?: return 0
        val from = if (start == end) (start - 1).coerceAtLeast(0) else start
        val to = if (start == end) start else end
        if (from >= to) return 0
        var result = 0L
        var ink: Int? = null
        // Один проход по всем пометкам: чужие (подсказки клавиатуры, выделение) дают ноль.
        for (span in editable.getSpans(from, to, Any::class.java)) {
            if (editable.getSpanStart(span) > from || editable.getSpanEnd(span) < to || editable.composing(span)) continue
            result = when (span) {
                is StyleSpan -> result or span.style.toLong()
                is UnderlineSpan -> result or UNDERLINE
                is StrikethroughSpan -> result or STRIKE
                // Два фона внахлёст приезжают вставкой: берём цвет одного, а не смесь битов.
                is BackgroundColorSpan -> result and HIGHLIGHT_RGB.inv() or highlighted(span.backgroundColor)
                else -> result
            }
            if (span is ForegroundColorSpan) ink = span.foregroundColor and 0xFFFFFF
        }
        // Цвет букв поверх выделения ставится сам — своим он считается, только если его меняли.
        val auto = if (result and HIGHLIGHT != 0L) highlightInk(highlightRgb(result)) else null
        return if (ink != null && ink != auto) inked(result, ink) else result
    }

    private fun applyExact(target: Long, start: Int, end: Int) {
        val editable = text ?: return
        if (end <= start || end > editable.length) return
        for (style in intArrayOf(Typeface.BOLD, Typeface.ITALIC)) {
            dropStyle(editable, style, start, end)
            if (target and style.toLong() != 0L) {
                editable.join(StyleSpan(style), start, end) { it.style == style }
            }
        }
        setMark(editable, target and UNDERLINE != 0L, UnderlineSpan::class.java, start, end) { UnderlineSpan() }
        setMark(editable, target and STRIKE != 0L, StrikethroughSpan::class.java, start, end) { StrikethroughSpan() }
        paintColours(editable, target, start, end)
    }

    /**
     * Фон выделения и цвет букв. Буквы — своего цвета, если его выбрали, а иначе поверх
     * выделения подбираются сами: жёлтая подсветка под светлым текстом нечитаема.
     */
    private fun paintColours(editable: Editable, marks: Long, start: Int, end: Int) {
        val lit = marks and HIGHLIGHT != 0L
        val rgb = highlightRgb(marks)
        setMark(editable, lit, BackgroundColorSpan::class.java, start, end) {
            BackgroundColorSpan(it?.backgroundColor ?: (rgb or OPAQUE))
        }
        val ink = inkRgb(marks) ?: if (lit) highlightInk(rgb) else null
        setMark(editable, ink != null, ForegroundColorSpan::class.java, start, end) {
            ForegroundColorSpan(it?.foregroundColor ?: ((ink ?: 0) or OPAQUE))
        }
    }

    /**
     * Ставит или снимает одну пометку на куске текста, сохраняя её хвосты слева и справа:
     * пометка могла начинаться до выделения и кончаться после него. Хвост [make] лепит по
     * прежнему спану, новую пометку — по null: у выделения свой цвет, и хвосту нужен тот же.
     */
    private fun <T : Any> setMark(
        editable: Editable,
        on: Boolean,
        type: Class<T>,
        start: Int,
        end: Int,
        make: (T?) -> Any,
    ) {
        for (span in editable.getSpans(start, end, type)) {
            if (editable.composing(span)) continue
            val from = editable.getSpanStart(span)
            val to = editable.getSpanEnd(span)
            editable.removeSpan(span)
            if (from < start) editable.setSpan(make(span), from, start, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (to > end) editable.setSpan(make(span), end, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (on) editable.join(make(null), start, end) { sameMark(it, make(null)) }
    }

    /**
     * Ставит [span], сливая его с такими же вплотную слева и справа: клавиатура отдаёт слово за словом, и у
     * каждого был бы свой тег.
     */
    private fun <T : Any> Editable.join(span: T, start: Int, end: Int, same: (T) -> Boolean) {
        var from = start
        var to = end
        for (other in getSpans((start - 1).coerceAtLeast(0), (end + 1).coerceAtMost(length), span.javaClass)) {
            if (composing(other) || !same(other)) continue
            from = minOf(from, getSpanStart(other))
            to = maxOf(to, getSpanEnd(other))
            removeSpan(other)
        }
        setSpan(span, from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** Одного ли цвета две цветные пометки; у подчёркивания и зачёркивания цвета нет. */
    private fun sameMark(a: Any, b: Any): Boolean = when (a) {
        is BackgroundColorSpan -> a.backgroundColor == (b as? BackgroundColorSpan)?.backgroundColor
        is ForegroundColorSpan -> a.foregroundColor == (b as? ForegroundColorSpan)?.foregroundColor
        else -> true
    }

    private fun dropStyle(editable: Editable, style: Int, start: Int, end: Int) {
        for (span in editable.getSpans(start, end, StyleSpan::class.java)) {
            if (span.style and style == 0) continue
            val spanStart = editable.getSpanStart(span)
            val spanEnd = editable.getSpanEnd(span)
            val leftover = span.style and style.inv()
            editable.removeSpan(span)
            if (leftover != 0) editable.setSpan(StyleSpan(leftover), spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (spanStart < start) editable.setSpan(StyleSpan(style), spanStart, start, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (spanEnd > end) editable.setSpan(StyleSpan(style), end, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}

/**
 * Поле ввода для куска заметки. [paragraphs] — html абзацев: у прозы их сколько угодно,
 * у строки со значком сбоку ровно один. Текст в поле после создания живёт своей жизнью:
 * наружу он ходит через [onParagraphs], а не перечитывается из блоков, — иначе на каждой
 * букве терялись бы курсор и составной набор клавиатуры.
 */
@Composable
fun RichEditor(
    block: Block,
    paragraphs: List<String>,
    hint: String,
    style: TextStyle,
    hintColor: Int,
    modifier: Modifier = Modifier,
    onParagraphs: (List<String>) -> Unit,
    onSplit: (List<String>) -> Unit,
    onBackspace: () -> Unit,
    onFocus: (RichEditText) -> Unit,
    onStyleState: (Long) -> Unit,
    onCaretParagraph: (Int) -> Unit,
    onHeading: () -> Unit,
    onAlign: (Align) -> Unit,
    onHighlightColor: (Int) -> Unit,
    onDictate: () -> Unit,
    onLinkTap: (LinkTarget) -> Unit,
    bind: (RichEditText) -> Unit,
    unbind: (RichEditText) -> Unit,
) {
    val noLearning = LocalNoImeLearning.current
    val ink = LocalNoteInk.current
    AndroidView(
        modifier = modifier,
        factory = { context ->
            RichEditText(context).apply {
                // До первого соединения с клавиатурой: оно уже должно просить не учиться.
                this.noLearning = noLearning
                setMultiline(block.type == BlockType.TEXT)
                setParagraphs(paragraphs)
                hint.let { this.hint = it }
            }
        },
        onRelease = { view ->
            // Поле уходит с экрана: обрываем все его нити наружу. Иначе оно ещё успеет
            // отдать свой прежний текст и перепишет им чужой прогон.
            view.onParagraphs = null
            view.onSplit = null
            view.onBackspaceAtStart = null
            view.onFocusGained = null
            view.onCaretParagraph = null
            view.onDictate = null
            unbind(view)
        },
        update = { view ->
            // Callbacks are re-bound every recomposition so they always see the current block index.
            view.onParagraphs = onParagraphs
            view.onCaretParagraph = onCaretParagraph
            view.setMultiline(block.type == BlockType.TEXT)
            view.onSplit = onSplit
            view.onBackspaceAtStart = onBackspace
            view.onFocusGained = onFocus
            view.onStyleState = onStyleState
            view.onHeading = onHeading
            view.onAlign = onAlign
            view.onHighlightColor = onHighlightColor
            view.onDictate = onDictate
            view.onLinkTap = onLinkTap
            view.noLearning = noLearning
            view.hint = hint
            view.applyStyle(style, hintColor)
            view.setLinkTextColor(ink(Color(view.themeLink)).toArgb())
            view.setAlign(block.align)
            view.setStruckThrough(block.done)
            // Строка-заголовок — заголовок и для TalkBack: по ним прыгают жестом «к следующему заголовку».
            ViewCompat.setAccessibilityHeading(view, block.type == BlockType.HEAD)
            // Правка, пришедшая не от самого поля, должна доехать до экрана.
            view.syncParagraphs(paragraphs)
            bind(view)
        },
    )
}

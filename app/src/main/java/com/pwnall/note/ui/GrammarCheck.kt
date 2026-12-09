package com.pwnall.note.ui

import android.text.SpannableStringBuilder
import android.text.style.URLSpan
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pwnall.note.Block
import com.pwnall.note.Fix
import com.pwnall.note.Prefs
import com.pwnall.note.R
import com.pwnall.note.fixesOf
import com.pwnall.note.openCorrector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Правка проверки: в каком блоке, что стояло на её месте и что вокруг — для показа. */
data class Suggestion(val block: String, val fix: Fix, val was: String, val before: String, val after: String)

/**
 * Правка в html блока. Меняется только то, что отличается: у «хлеп» → «хлеб» это одна буква,
 * и пометки слова (жирный, цвет, ссылка) остаются на месте. Пометка, покрывавшая заменённое,
 * покрывает и новое — иначе исправленное слово выпадало бы из своего жирного. null — блок с
 * тех пор поменялся, и на этом месте уже не то, что проверяли.
 */
internal fun applyFix(html: String, fix: Fix, was: String): String? {
    val text = SpannableStringBuilder(html.toSpanned())
    if (fix.end > text.length || text.substring(fix.start, fix.end) != was) return null
    var head = 0
    while (head < was.length && head < fix.text.length && was[head] == fix.text[head]) head++
    var tail = 0
    while (tail < was.length - head && tail < fix.text.length - head &&
        was[was.length - 1 - tail] == fix.text[fix.text.length - 1 - tail]
    ) tail++
    val from = fix.start + head
    val to = fix.end - tail
    val insert = fix.text.substring(head, fix.text.length - tail)
    // Вставка встаёт в пометку слова перед ней — как буква, набранная в его конце. Ссылку
    // так не тянем: запятая после ссылки частью адреса не становится.
    val covering = text.getSpans(from, to, Any::class.java).filter { span ->
        val start = text.getSpanStart(span)
        val end = text.getSpanEnd(span)
        if (from < to) start <= from && end >= to else start < from && end >= from && (span !is URLSpan || end > from)
    }.map { Triple(it, text.getSpanStart(it), text.getSpanEnd(it)) to text.getSpanFlags(it) }
    text.replace(from, to, insert)
    val shift = insert.length - (to - from)
    for ((bounds, flags) in covering) {
        val (span, start, end) = bounds
        text.setSpan(span, start, end + shift, flags)
    }
    return text.toStoredHtml()
}

/**
 * Проверка заметки: модель идёт по текстовым блокам, правки появляются по мере нахождения,
 * каждую можно принять или пропустить. Код, таблицы и расшифровки не трогаем: код — не проза,
 * а у остального своя правка.
 *
 * Модель открывается на время проверки и закрывается, как только окно закрыли: она держит в
 * памяти сотни мегабайт.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("DEPRECATION")
fun GrammarSheet(
    prefs: Prefs,
    blocks: List<Block>,
    onApply: (Suggestion) -> Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val found = remember { mutableStateListOf<Suggestion>() }
    // null — модель ещё открывается; дальше доля проверенных блоков.
    var progress by remember { mutableStateOf<Float?>(null) }
    var finished by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<String?>(null) }
    // Сколько правок нашлось всего: разобрали все — окну больше нечего показывать.
    var total by remember { mutableIntStateOf(0) }
    val snapshot = remember { blocks.filter { it.isText && it.html.isNotBlank() } }

    LaunchedEffect(Unit) {
        if (snapshot.isNotEmpty()) withContext(GrammarThread) {
            try {
                val corrector = openCorrector(context, prefs) ?: throw IllegalStateException()
                corrector.use {
                    snapshot.forEachIndexed { index, block ->
                        val text = block.html.htmlToPlain()
                        val fixes = fixesOf(text, { isActive }) { sentence -> corrector.correct(sentence) }
                        val suggestions = fixes.map { fix ->
                            Suggestion(block.id, fix, text.substring(fix.start, fix.end), text.before(fix.start), text.after(fix.end))
                        }
                        withContext(Dispatchers.Main) {
                            found += suggestions
                            total += suggestions.size
                            progress = (index + 1f) / snapshot.size
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Модель не открылась или ORT отказал посреди проверки: сказать, а не упасть.
                // Throwable, а не Exception: файлы модели чужие, и вложенный без меры
                // tokenizer.json или огромный словарь дают StackOverflowError и OutOfMemoryError.
                failed = e.message.orEmpty()
            }
        }
        finished = true
    }
    // «Ошибок не нашлось» — только если их и не было: после разбора всех правок это неправда.
    LaunchedEffect(finished, found.isEmpty()) {
        if (finished && total > 0 && found.isEmpty()) onDismiss()
    }

    /** Приняли правку — у следующих в том же блоке сдвигаются смещения. */
    fun accept(suggestion: Suggestion) {
        found.remove(suggestion)
        if (!onApply(suggestion)) return
        val fix = suggestion.fix
        val shift = fix.text.length - (fix.end - fix.start)
        for (i in found.indices) {
            val other = found[i]
            if (other.block == suggestion.block && other.fix.start >= fix.end) {
                found[i] = other.copy(fix = other.fix.copy(start = other.fix.start + shift, end = other.fix.end + shift))
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text(
                stringResource(R.string.check_text),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 12.dp).headingText(),
            )
            val problem = failed
            when {
                problem != null -> Text(
                    if (problem.isEmpty()) stringResource(R.string.grammar_open_failed)
                    else stringResource(R.string.grammar_open_failed) + "\n" + problem,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 14.sp,
                    modifier = Modifier.liveStatus(),
                )
                !finished -> {
                    val share = progress
                    if (share == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator({ share }, Modifier.fillMaxWidth())
                    Text(
                        stringResource(R.string.grammar_checking),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp, bottom = 8.dp).liveStatus(),
                    )
                }
                found.isEmpty() -> Text(
                    stringResource(R.string.grammar_clean),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // Проверка кончилась без правок — TalkBack должен это сказать сам, окно ведь не меняется.
                    modifier = Modifier.liveStatus(),
                )
            }
            LazyColumn(
                Modifier.heightIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(found, key = { "${it.block}:${it.fix.start}:${it.fix.text}" }) { suggestion ->
                    SuggestionCard(
                        suggestion,
                        onSkip = { found.remove(suggestion) },
                        onFix = { accept(suggestion) },
                    )
                }
            }
            if (finished && found.size > 1) {
                FilledTonalButton(
                    // По одной с головы: каждая сдвигает следующие, копия списка их бы не увидела.
                    onClick = { while (found.isNotEmpty()) accept(found.first()) },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                ) { Text(stringResource(R.string.grammar_fix_all)) }
            }
        }
    }
}

@Composable
private fun SuggestionCard(suggestion: Suggestion, onSkip: () -> Unit, onFix: () -> Unit) {
    val removed = MaterialTheme.colorScheme.error
    val added = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val shown = buildAnnotatedString {
        append(suggestion.before)
        // Пробел, который убирают, зачёркнутым не видно — показываем его знаком.
        val was = if (suggestion.was.isBlank()) "␣" else suggestion.was
        val now = suggestion.fix.text
        if (suggestion.was.isNotEmpty()) {
            withStyle(SpanStyle(color = removed, textDecoration = TextDecoration.LineThrough)) { append(was) }
        }
        // Замена — через стрелку, иначе «завтро» и «завтра» слипаются в одно слово.
        if (suggestion.was.isNotEmpty() && now.isNotEmpty()) withStyle(SpanStyle(color = muted)) { append(" → ") }
        // Вставленная запятая мала — подложка делает её заметной.
        withStyle(SpanStyle(color = added, fontWeight = FontWeight.Bold, background = added.copy(alpha = 0.14f))) {
            append(now)
        }
        append(suggestion.after)
    }
    // Зачёркнутое и выделенное TalkBack не читает — ему словами: что было и что станет.
    val spoken = "${suggestion.before}${suggestion.was} → ${suggestion.fix.text}${suggestion.after}"
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            .padding(start = 14.dp, end = 6.dp, top = 12.dp),
    ) {
        Text(shown, fontSize = 15.sp, modifier = Modifier.semantics { contentDescription = spoken })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onSkip) { Text(stringResource(R.string.grammar_skip)) }
            TextButton(onClick = onFix) { Text(stringResource(R.string.grammar_fix)) }
        }
    }
}

/** Кусок перед правкой — сколько влезет в строку, с целого слова. */
private fun String.before(at: Int): String {
    if (at <= CONTEXT) return substring(0, at)
    val cut = indexOf(' ', at - CONTEXT).takeIf { it in (at - CONTEXT) until at } ?: (at - CONTEXT)
    return "…" + substring(cut, at).trimStart()
}

/** Кусок после правки — до целого слова. */
private fun String.after(at: Int): String {
    if (length - at <= CONTEXT) return substring(at)
    val cut = lastIndexOf(' ', at + CONTEXT).takeIf { it > at } ?: (at + CONTEXT)
    return substring(at, cut).trimEnd() + "…"
}

private const val CONTEXT = 32

/**
 * Модель — чужой файл, и граф ONNX с бесконечным Loop не прервать: Run идёт без отмены и поток не отдаёт.
 * Свой поток на всё приложение: зависшая проверка держит только его, следующие ждут за ней, а
 * Dispatchers.Default — сохранение заметок и сеанс хранилища — свободен.
 *
 * shortcut: сама зависшая проверка крутится до конца процесса. Мешать начнёт — RunOptionsSetTerminate (ORT API
 * 46) по отмене.
 */
private val GrammarThread = Dispatchers.IO.limitedParallelism(1)

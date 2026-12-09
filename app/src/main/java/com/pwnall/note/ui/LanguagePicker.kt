package com.pwnall.note.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pwnall.note.R
import java.util.Locale

/**
 * Название языка на языке интерфейса. Система знает не все коды, которыми оперирует модель
 * («yue», «haw», «nn»), поэтому есть запасное — английское, приходит от самой модели.
 */
fun languageName(code: String, fallback: String): String {
    val shown = Locale.forLanguageTag(code).getDisplayLanguage(Locale.getDefault())
    val known = shown.isNotBlank() && !shown.equals(code, ignoreCase = true)
    return (if (known) shown else fallback).replaceFirstChar(Char::uppercase)
}

/**
 * Выбор языка списком с поиском. Списки тут длинные — девяносто девять языков модели или
 * все голоса движка, — поэтому поиск сверху, а не прокрутка до нужного.
 *
 * [selected] помечается галочкой, как выбранная модель в каталоге: из сотни строк выбранную
 * иначе не найти, а знать, что стоит сейчас, нужно прежде, чем менять.
 */
@Composable
fun LanguagePicker(
    title: String,
    languages: List<Pair<String, String>>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    top: Pair<String, String>? = null,
    selected: String? = null,
) {
    var query by remember { mutableStateOf("") }
    val sorted = remember(languages) { languages.sortedBy { it.second } }
    val found = remember(query, sorted) {
        val ask = query.trim()
        if (ask.isEmpty()) sorted
        else sorted.filter { (code, name) -> name.contains(ask, true) || code.contains(ask, true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                // Особая строка сверху — она не про язык, и в сортировку с поиском не идёт.
                if (top != null) {
                    LanguageRow(onClick = { onPick(top.first) }, label = top.second, on = selected == top.first)
                }
                val searchLabel = stringResource(R.string.search_language)
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    // Подсказка — в одну строку: перенесённая, она раздувала бы поле в высоту.
                    placeholder = { Text(searchLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    // Подсказку TalkBack не читает как имя поля — даём его явно.
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = searchLabel },
                )
                // shortcut: обычная прокрутка, не ленивый список — сотня строк текста дешевле,
                // чем LazyColumn внутри диалога с его собственной высотой.
                Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                    found.forEach { (code, name) ->
                        LanguageRow(onClick = { onPick(code) }, label = name, on = code == selected)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/**
 * Строка списка: название и галочка у выбранного.
 *
 * Галочка нарисована без подписи, поэтому выбор объявляется отдельно: иначе из сотни языков
 * TalkBack прочтёт сто одинаковых строк, ни одна из которых не отмечена.
 */
@Composable
private fun LanguageRow(onClick: () -> Unit, label: String, on: Boolean) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics { selected = on },
    ) {
        Text(
            label,
            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        if (on) {
            Icon(
                painterResource(R.drawable.ic_check),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

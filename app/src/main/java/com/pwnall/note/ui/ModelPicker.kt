package com.pwnall.note.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pwnall.note.GRAMMAR_MODELS
import com.pwnall.note.GrammarModelInfo
import com.pwnall.note.ModelZip
import com.pwnall.note.OCR_DETECTOR_TINY
import com.pwnall.note.detectorInfo
import com.pwnall.note.OCR_READERS
import com.pwnall.note.OcrModelInfo
import com.pwnall.note.modelName
import com.pwnall.note.page
import com.pwnall.note.R
import com.pwnall.note.STT_MODELS
import com.pwnall.note.SttModelInfo
import com.pwnall.note.asSize
import com.pwnall.note.bytes
import com.pwnall.note.filesPage
import com.pwnall.note.folder
import com.pwnall.note.installedStt
import com.pwnall.note.single
import com.pwnall.note.fileName
import com.pwnall.note.url
import com.pwnall.note.zip
import com.pwnall.note.streaming
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Рекомендуемые модели списком с поиском. Нажатие отдаёт браузеру ссылку: у большинства это
 * архив одним файлом, у остальных — страница со списком файлов. Качать приложение не умеет
 * и не должно: разрешения на сеть у него нет.
 *
 * Ищем по названию языка на языке интерфейса, по коду языка и по имени папки: человек приходит
 * сюда либо за своим языком, либо за конкретной моделью, о которой уже слышал.
 *
 * Установленная модель из каталога стоит первой, помечена и отсюда же удаляется: место, где её
 * видно, и место, где от неё избавляются, должны совпадать.
 */
@Composable
fun ModelPicker(
    installed: String?,
    onPick: (SttModelInfo) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    // «Скачано» — только у модели, чьи SHA-256 сошлись с каталогом при установке: папка с тем же
    // именем, но другими файлами — своя модель, а не рекомендованная. Хэши лежат на диске.
    val verified by produceState<String?>(null, installed) {
        value = withContext(Dispatchers.IO) { installedStt(context, installed)?.folder }
    }
    val rows = remember(verified) {
        STT_MODELS
            .sortedByDescending { it.folder == verified }
            .map { model -> model to model.languages.joinToString(", ") { languageName(it, it) } }
    }
    val found = remember(query, rows) {
        val ask = query.trim()
        if (ask.isEmpty()) rows
        else rows.filter { (model, names) ->
            names.contains(ask, true) ||
                model.folder.contains(ask, true) ||
                model.note.contains(ask, true) ||
                model.languages.any { it.equals(ask, true) }
        }
    }
    val offline = stringResource(R.string.stt_model_offline)
    val searchLabel = stringResource(R.string.search_model)
    val downloaded = stringResource(R.string.stt_model_downloaded)

    ChoiceDialog(
        icon = R.drawable.ic_mic,
        title = stringResource(R.string.stt_models_recommended),
        message = stringResource(R.string.stt_models_desc),
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            leadingIcon = {
                Icon(painterResource(R.drawable.ic_search), contentDescription = null)
            },
            // Подсказка — в одну строку и именем поля для TalkBack, как в выборе языка.
            placeholder = { Text(searchLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).semantics { contentDescription = searchLabel },
        )
        // shortcut: обычная прокрутка, как в выборе языка, — три десятка карточек дешевле,
        // чем LazyColumn внутри окна со своей высотой.
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            found.forEach { (model, names) ->
                val here = model.folder == verified
                ChoiceRow(
                    title = names,
                    onClick = { onPick(model) },
                    // Кружка с кодом языка нет: название языка и так стоит заголовком карточки.
                    // Сразу видно, что придёт по нажатию: один архив или страница со списком
                    // файлов, — и сколько скачается на самом деле.
                    meta = buildString {
                        append(model.bytes.asSize(context))
                        append(" · ")
                        append(
                            when {
                                model.zip != null -> "zip"
                                model.single -> "tar.bz2"
                                else -> "huggingface.co"
                            }
                        )
                        append(" · ")
                        append(model.note)
                        if (!model.streaming) {
                            append(" · ")
                            append(offline)
                        }
                    },
                    // Имя файла или папки — то, что придётся узнать у себя в «Загрузках».
                    subtitle = model.zip?.fileName ?: model.folder,
                    selected = here,
                    selectedLabel = downloaded,
                    onDelete = if (here) onDelete else null,
                )
            }
        }
    }
}

/**
 * Рекомендуемые модели проверки текста. Их файлы лежат на HuggingFace россыпью, поэтому нажатие
 * показывает ссылку на страницу модели и список того, что с неё скачать, а последней строкой
 * там же — выбор скачанного, чтобы не искать его в настройках.
 *
 * Поиска нет: моделей десяток, и все видны сразу.
 */
@Composable
fun GrammarPicker(
    installed: String?,
    onOpen: (String) -> Unit,
    onInstall: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var chosen by remember { mutableStateOf<GrammarModelInfo?>(null) }
    val downloaded = stringResource(R.string.stt_model_downloaded)
    val names: (GrammarModelInfo) -> String = { model ->
        model.languages.joinToString(", ") { languageName(it, it) }
    }
    val model = chosen
    if (model != null) {
        val zip = model.zip
        ChoiceDialog(
            icon = R.drawable.ic_spellcheck,
            title = names(model),
            message = zip?.let { stringResource(R.string.model_zip_hint, it.fileName) }
                ?: stringResource(R.string.grammar_files_hint),
            onDismiss = { chosen = null },
        ) {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                if (zip != null) {
                    ZipRow(zip, onOpen)
                    ChoiceRow(title = stringResource(R.string.grammar_model_pick), icon = R.drawable.ic_folder, onClick = onInstall)
                    return@Column
                }
                ChoiceRow(
                    title = "Hugging Face",
                    // Адрес целиком: его можно набрать и на компьютере.
                    subtitle = model.filesPage.removePrefix("https://"),
                    icon = R.drawable.ic_link,
                    onClick = { onOpen(model.filesPage) },
                )
                // Что взять со страницы. Путь целиком: у части моделей файлы лежат в папке onnx.
                model.files.forEach { file ->
                    Text(
                        "${file.path} · ${file.bytes.asSize(context)}",
                        style = MaterialTheme.typography.bodyMedium,
                        // Окно — не Surface: без цвета текст чёрный и в тёмной теме.
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
                ChoiceRow(
                    title = stringResource(R.string.grammar_model_pick),
                    icon = R.drawable.ic_folder,
                    onClick = onInstall,
                )
            }
        }
        return
    }
    ChoiceDialog(
        icon = R.drawable.ic_spellcheck,
        title = stringResource(R.string.stt_models_recommended),
        message = stringResource(R.string.grammar_models_desc),
        onDismiss = onDismiss,
    ) {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            GRAMMAR_MODELS.sortedByDescending { it.repo == installed }.forEach { entry ->
                val here = entry.repo == installed
                ChoiceRow(
                    title = names(entry),
                    onClick = { chosen = entry },
                    meta = "${entry.bytes.asSize(context)} · ${entry.note}",
                    subtitle = entry.repo,
                    selected = here,
                    selectedLabel = downloaded,
                    onDelete = if (here) onDelete else null,
                )
            }
        }
    }
}

/**
 * Модели чтения текста на снимках. Список — языки; у выбранного — две страницы (поиск строк один на все языки,
 * чтение — под письменность), что с них взять и выбор скачанного. Последней строкой выбор и без каталога: своя
 * модель PaddleOCR узнаётся по файлам. Поиска нет: моделей дюжина.
 */
@Composable
fun OcrPicker(
    installed: String?,
    onOpen: (String) -> Unit,
    onInstall: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var chosen by remember { mutableStateOf<OcrModelInfo?>(null) }
    val downloaded = stringResource(R.string.stt_model_downloaded)
    val names: (OcrModelInfo) -> String = { model -> model.languages.joinToString(", ") { languageName(it, it) } }
    val model = chosen
    if (model != null) {
        val zip = model.zip
        ChoiceDialog(
            icon = R.drawable.ic_text_scan,
            title = names(model),
            message = zip?.let { stringResource(R.string.model_zip_hint, it.fileName) }
                ?: stringResource(R.string.ocr_files_hint),
            onDismiss = { chosen = null },
        ) {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                if (zip != null) {
                    ZipRow(zip, onOpen)
                    ChoiceRow(title = stringResource(R.string.grammar_model_pick), icon = R.drawable.ic_folder, onClick = onInstall)
                    return@Column
                }
                listOf(model.detectorInfo, model).forEach { part ->
                    ChoiceRow(
                        title = part.modelName,
                        // Адрес целиком: его можно набрать и на компьютере.
                        subtitle = part.page.removePrefix("https://"),
                        icon = R.drawable.ic_link,
                        onClick = { onOpen(part.page) },
                    )
                    Text(
                        "inference.onnx, inference.yml · ${part.bytes.asSize(context)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
                ChoiceRow(title = stringResource(R.string.grammar_model_pick), icon = R.drawable.ic_folder, onClick = onInstall)
            }
        }
        return
    }
    ChoiceDialog(
        icon = R.drawable.ic_text_scan,
        title = stringResource(R.string.stt_models_recommended),
        message = stringResource(R.string.ocr_models_desc),
        onDismiss = onDismiss,
    ) {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            OCR_READERS.sortedByDescending { it.repo == installed }.forEach { entry ->
                val here = entry.repo == installed
                ChoiceRow(
                    title = names(entry),
                    onClick = { chosen = entry },
                    meta = "${(entry.zip?.bytes ?: (entry.bytes + entry.detectorInfo.bytes)).asSize(context)} · " +
                        (if (entry.detectorInfo == OCR_DETECTOR_TINY) "PP-OCRv6 tiny" else "PP-OCRv5") + " · Apache-2.0",
                    subtitle = entry.modelName,
                    selected = here,
                    selectedLabel = downloaded,
                    onDelete = if (here) onDelete else null,
                )
            }
            // Своя модель, не из каталога: её тоже видно и можно удалить.
            if (installed != null && OCR_READERS.none { it.repo == installed }) {
                ChoiceRow(
                    title = installed,
                    onClick = {},
                    selected = true,
                    selectedLabel = downloaded,
                    titleSingleLine = true,
                    onDelete = onDelete,
                )
            }
            ChoiceRow(title = stringResource(R.string.grammar_model_pick), icon = R.drawable.ic_folder, onClick = onInstall)
        }
    }
}

/** Модель одним файлом из нашего репозитория моделей: имя файла — то, что потом искать в «Загрузках». */
@Composable
private fun ZipRow(zip: ModelZip, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    ChoiceRow(
        title = stringResource(R.string.model_zip_download),
        subtitle = zip.fileName,
        meta = zip.bytes.asSize(context),
        icon = R.drawable.ic_archive,
        onClick = { onOpen(zip.url) },
    )
}

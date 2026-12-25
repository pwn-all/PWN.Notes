package com.pwnall.note.ui

import com.pwnall.note.dropDocument
import com.pwnall.note.dropEmpty
import com.pwnall.note.writeDocument
import androidx.compose.foundation.layout.width
import androidx.annotation.DrawableRes
import androidx.compose.runtime.key
import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.core.net.toUri
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import android.app.KeyguardManager
import android.content.Context
import android.content.res.Resources
import android.provider.Settings
import android.os.Build
import android.net.Uri
import android.content.Intent
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.pwnall.note.Note
import com.pwnall.note.Vault
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pwnall.note.NotesVm
import androidx.fragment.app.FragmentActivity
import com.pwnall.note.MODEL
import com.pwnall.note.ON_DEVICE
import com.pwnall.note.SYSTEM
import com.pwnall.note.grammarName
import com.pwnall.note.installGrammar
import com.pwnall.note.installOcr
import com.pwnall.note.PackInstalled
import com.pwnall.note.PackType
import com.pwnall.note.installModelPack
import com.pwnall.note.installModel
import com.pwnall.note.onDeviceReady
import com.pwnall.note.recognizers
import com.pwnall.note.removeGrammar
import com.pwnall.note.ocrName
import com.pwnall.note.removeOcr
import com.pwnall.note.removeModel
import com.pwnall.note.url
import com.pwnall.note.R
import com.pwnall.note.exportFileName
import com.pwnall.note.exportMarkdown
import com.pwnall.note.backupOf
import com.pwnall.note.exportNotes
import com.pwnall.note.exportPdf
import com.pwnall.note.counted
import com.pwnall.note.importBackup
import com.pwnall.note.fileName
import com.pwnall.note.isLockedBackup
import com.pwnall.note.verifyBackup
import com.pwnall.note.importFiles
import com.pwnall.note.sttName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale

private const val DEVELOPER_SITE = "https://pwn-all.com"
private const val DEVELOPER_PLAY = "https://play.google.com/store/apps/dev?id=6593387784883255644"
private const val PRIVACY_POLICY = "https://pwn-all.com/app/notes/privacy"

@Composable
fun SettingsScreen(
    vm: NotesVm,
    activity: FragmentActivity,
    onSync: () -> Unit,
    onTrash: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = vm.prefs
    var exportDialog by remember { mutableStateOf(false) }
    var formatDialog by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    // Итог выгрузки, восстановления или ввоза: заголовок окна — чей он — и текст.
    var message by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var restoreDialog by remember { mutableStateOf(false) }
    var engineDialog by remember { mutableStateOf(false) }
    var langDialog by remember { mutableStateOf(false) }
    var engine by remember { mutableStateOf(prefs.recognizer) }
    var dictationLang by remember { mutableStateOf(prefs.dictationLanguage) }
    var model by remember { mutableStateOf(sttName(context, prefs)) }
    var modelDialog by remember { mutableStateOf(false) }
    var modelHelp by remember { mutableStateOf(false) }
    var licenses by remember { mutableStateOf(false) }
    var modelsDialog by remember { mutableStateOf(false) }
    var modelDeleting by remember { mutableStateOf(false) }
    var modelBad by remember { mutableStateOf(false) }
    // Архив модели больше предела распаковки: это не «модели нет», и человеку говорится именно так.
    var modelTooBig by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    // null — размер файла провайдер не сказал, и полоске остаётся только крутиться.
    var installed by remember { mutableStateOf<Float?>(null) }
    var installJob by remember { mutableStateOf<Job?>(null) }
    // Модель проверки текста — тот же путь, что у модели распознавания, только файлы
    // выбираются пачкой: их три-семь, и складывать их в папку незачем.
    var grammar by remember { mutableStateOf(grammarName(context, prefs)) }
    var grammarDialog by remember { mutableStateOf(false) }
    var grammarHelp by remember { mutableStateOf(false) }
    var grammarModels by remember { mutableStateOf(false) }
    var grammarDeleting by remember { mutableStateOf(false) }
    var grammarBad by remember { mutableStateOf(false) }
    var grammarInstalling by remember { mutableStateOf(false) }
    var grammarCopied by remember { mutableStateOf<Float?>(null) }
    var grammarJob by remember { mutableStateOf<Job?>(null) }
    var ocr by remember { mutableStateOf(ocrName(context, prefs)) }
    var ocrModels by remember { mutableStateOf(false) }
    var ocrDeleting by remember { mutableStateOf(false) }
    var ocrBad by remember { mutableStateOf(false) }
    var ocrCopied by remember { mutableStateOf<Float?>(null) }
    var ocrJob by remember { mutableStateOf<Job?>(null) }
    // Движки распознавания на устройстве: своей модели у приложения нет, слушает чужой.
    val engines = remember { recognizers(context) }
    // Resources из LocalResources пересобираются при смене конфигурации, в отличие от context.resources
    val resources = LocalResources.current
    val shortError = stringResource(R.string.auth_password_too_short)
    val mismatchError = stringResource(R.string.passwords_differ)
    val scope = rememberCoroutineScope()
    var backgroundDialog by remember { mutableStateOf(false) }
    var listBackground by remember { mutableStateOf(prefs.listBackground) }
    fun setBackground(changed: Note) {
        listBackground = changed
        prefs.listBackground = changed
    }
    // Раздел настроек, открытый своим экраном; null — список разделов. «Назад» сначала возвращает к списку.
    var page by remember { mutableStateOf<SettingsPage?>(null) }
    BackHandler(enabled = page != null) { page = null }
    // Язык приложения — системным экраном (Android 13+).
    fun openLanguage() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        // Без awaitingResult: уход к чужому приложению запирает защищённую заметку.
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null))
            )
        }
    }

    // Снимок фона — вложением этого пространства, как снимок фона заметки; прежний подберёт уборка вложений.
    val pickBackground = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val saved = importImage(context, uri, null) ?: return@launch
            setBackground(listBackground.copy(bgPhoto = saved.file))
        }
    }
    val notes by vm.notes.collectAsStateWithLifecycle()
    var deviceWarning by remember { mutableStateOf(if (prefs.deviceWarningSeen) null else weakDevice(context, resources)) }

    /** Что уходит в PDF и Markdown: живые заметки открытого пространства и только они. */
    fun exportable() = notes

    // Погасший посреди выгрузки экран увёл бы приложение в фон, а замок её оборвал бы.
    if (exporting) KeepScreenOn()

    /** Вложение по имени — из хранилища открытого пространства. */
    val attachment: (String) -> java.io.InputStream? = { name -> Vault.current?.openAttachment(name) }
    // Восстановление и ввоз: оба берут файл через системный выбор, своего доступа к диску нет.
    // Выбранная копия — имя видно в диалоге — и зашифрована ли она, как прочли по метке.
    var restoreFile by remember { mutableStateOf<Pair<Uri, String>?>(null) }
    var restoreLocked by remember { mutableStateOf(false) }
    // Своя модель распознавания: копируем её файлы внутрь приложения — движку нужны обычные
    // пути. Выбирается папка целиком: модель это всегда несколько файлов, а её тип написан
    // в названии папки.
    // Модель одним файлом: так её отдают k2-fsa, так проще всего и человеку — распаковку
    // приложение берёт на себя.
    // Папкой или архивом — установка кончается одинаково: именем модели, отказом или отменой.
    // Отмена сама сотрёт недособранное, поэтому здесь про неё знать нечего. Имя записывает сама установка, вместе с
    // заменой модели, — и отменённая в последний миг: здесь его только перечитывают.
    val install: (suspend () -> String?) -> Unit = { work ->
        installing = true
        installed = null
        installJob = scope.launch {
            val name = try {
                work()
            } catch (_: com.pwnall.note.ArchiveTooBig) {
                modelTooBig = true
                null
            } finally {
                installing = false
                model = sttName(context, prefs)
                engine = prefs.recognizer
            }
            if (name == null) modelBad = true
        }
    }
    // Архив модели — из любого раздела: какой это вид, скажет его model.json, и встаёт он сам. Полоса — того
    // раздела, откуда выбрали ([progress]).
    var packDone by remember { mutableStateOf<PackInstalled?>(null) }
    // Чем не подошёл: строка для человека.
    var packBad by remember { mutableStateOf<Int?>(null) }
    fun installPack(uri: Uri, progress: (Float?) -> Unit, started: (Job) -> Unit) {
        progress(0f)
        started(scope.launch {
            val pack = try {
                installModelPack(context, uri) { progress(it) }
            } catch (_: com.pwnall.note.ArchiveTooBig) {
                packBad = R.string.model_archive_too_big
                return@launch
            } finally {
                progress(null)
                model = sttName(context, prefs)
                engine = prefs.recognizer
                grammar = grammarName(context, prefs)
                ocr = ocrName(context, prefs)
            }
            if (pack == null) packBad = R.string.model_pack_bad
            packDone = pack
        })
    }
    val sttProgress: (Float?) -> Unit = { installing = it != null; installed = it }
    val grammarProgress: (Float?) -> Unit = { grammarInstalling = it != null; grammarCopied = it }
    val pickArchive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) installPack(uri, sttProgress) { installJob = it }
    }
    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) install { installModel(context, uri) { installed = it } }
    }
    val pickGrammar = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        // Один файл — архив модели: модель одним файлом не бывает.
        uris.singleOrNull()?.let { uri ->
            installPack(uri, grammarProgress) { grammarJob = it }
            return@rememberLauncherForActivityResult
        }
        grammarInstalling = true
        grammarCopied = null
        grammarJob = scope.launch {
            val name = try {
                installGrammar(context, uris) { grammarCopied = it }
            } finally {
                grammarInstalling = false
                grammar = grammarName(context, prefs)
            }
            if (name == null) grammarBad = true
        }
    }
    val pickOcr = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        uris.singleOrNull()?.let { uri ->
            installPack(uri, { ocrCopied = it }) { ocrJob = it }
            return@rememberLauncherForActivityResult
        }
        ocrCopied = 0f
        ocrJob = scope.launch {
            val name = try {
                installOcr(context, uris) { ocrCopied = it }
            } finally {
                ocrCopied = null
                ocr = ocrName(context, prefs)
            }
            if (name == null) ocrBad = true
        }
    }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val (name, locked) = withContext(Dispatchers.IO) {
                fileName(context, uri) to (runCatching {
                    context.contentResolver.openInputStream(uri)?.use(::isLockedBackup)
                }.getOrNull() == true)
            }
            restoreFile = uri to name
            restoreLocked = locked
        }
    }
    fun restore(uri: Uri, password: String?) {
        exporting = true
        scope.launch {
            var kept = emptyList<String>()
            var folders = emptyList<String>()
            var damaged = 0
            val restored = runCatching {
                // Поток открывается и закрывается тоже на диске, а не только читается:
                // держать это на главном потоке незачем.
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use {
                        importBackup(context, it, password, onFolders = { names -> folders = names }, onNotes = { count -> damaged = count }) {
                            names -> kept = names
                        }
                    }
                }
            }
            val added = restored.getOrNull()
            exporting = false
            message = R.string.restore_backup to when {
                // Предел распаковки — не «копия не читается»: человеку говорится настоящая причина.
                restored.exceptionOrNull() is com.pwnall.note.ArchiveTooBig ->
                    resources.getString(R.string.archive_too_big)
                restored.exceptionOrNull() is com.pwnall.note.vault.Space.NoSpaceException ->
                    resources.getString(R.string.vault_reserve_full)
                restored.exceptionOrNull() is com.pwnall.note.UnsavedException ->
                    resources.getString(R.string.vault_save_failed)
                added == null -> resources.getString(R.string.restore_failed)
                else -> listOfNotNull(
                    resources.getString(R.string.restore_done, added),
                    damaged.takeIf { it > 0 }?.let { resources.getString(R.string.restore_notes_damaged, it) },
                    folders.takeIf { it.isNotEmpty() }?.let { resources.getString(R.string.restore_folders_damaged, listed(it)) },
                    kept.takeIf { it.isNotEmpty() }?.let { resources.getString(R.string.restore_kept, listed(it)) },
                ).joinToString("\n\n")
            }
        }
    }
    val openText = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        exporting = true
        scope.launch {
            val report = runCatching { importFiles(context, uris) }
                .getOrElse { com.pwnall.note.ImportReport(failed = uris.size) }
            exporting = false
            message = R.string.import_notes to importSummary(resources, report)
        }
    }
    // Имена файлов считаются один раз: пересчитывать дату на каждую перерисовку незачем.
    val markdownFileName = remember { "notes-${LocalDate.now()}-markdown.zip" }
    val pdfFileName = remember { "notes-${LocalDate.now()}.pdf" }
    /**
     * Итог выгрузки в чужой формат: сколько заметок ушло, сколько защищённых не вошло и каких вложений в файле нет;
     * [count] null — не вышло.
     */
    fun exported(count: Int?, missing: List<String>, notes: List<Note>): String =
        if (count == null) resources.getString(R.string.export_failed)
        else listOfNotNull(
            resources.getString(R.string.export_markdown_done, count),
            notes.count { it.encrypted }.takeIf { it > 0 }?.let { resources.getString(R.string.export_protected_left, it) },
            leftOut(resources, missing, notes),
        ).joinToString("\n\n")

    /** Выгружать нечего — файла не заводим: пустой сошёл бы за выгрузку. */
    fun exportTo(file: String, picker: ActivityResultLauncher<String>) {
        formatDialog = false
        if (exportable().all { it.encrypted }) {
            message = R.string.export to exported(0, emptyList(), exportable())
            return
        }
        vm.awaitingResult = true
        picker.launch(file)
    }

    val saveMarkdown = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        exporting = true
        val list = exportable()
        scope.launch {
            var missing = emptyList<String>()
            val count = runCatching {
                writeDocument(context, uri) { exportMarkdown(it, list, resources.getString(R.string.untitled), attachment) { names -> missing = names } }
            }.getOrNull()
            exporting = false
            message = R.string.export to exported(count, missing, list)
        }
    }
    val savePdf = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        exporting = true
        val list = exportable()
        scope.launch {
            var missing = emptyList<String>()
            val count = runCatching {
                writeDocument(context, uri) { out -> exportPdf(context, out, list) { missing = it } }
            }.getOrNull()
            exporting = false
            message = R.string.export to exported(count, missing, list)
        }
    }
    // Пароль — во вьюмодели: окно, пересозданное, пока открыт системный выбор файла, иначе забыло бы его. Окно,
    // которое система уничтожила, теряет и вьюмодель, а ответ выбора приходит: помним, что копия обещана
    // зашифрованной, — без пароля под именем .notes лёг бы открытый zip.
    var encrypted by rememberSaveable { mutableStateOf(false) }
    val saveFile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        exporting = true
        val password = vm.exportPassword
        scope.launch {
            val result = runCatching {
                val session = Vault.current ?: throw com.pwnall.note.LockedException()
                // Собирается до записи: сорвалось — прежняя копия под тем же именем цела.
                val content = runCatching {
                    check(password != null || !encrypted) { "пароль копии не пережил окна" }
                    backupOf(session)
                }.onFailure { dropEmpty(context, uri) }.getOrThrow()
                // Вложения — из этого же сеанса: запертый посреди выгрузки отвечает ошибкой, а не «вложения нет».
                val manifest = content.use { writeDocument(context, uri) { exportNotes(it, content, password, session::openAttachment) } }
                // «Выгружено» — только если записанное читается заново и сходится с описью до байта.
                val verified = withContext(Dispatchers.IO) {
                    // И не открылась заново — тоже не вышло: сказав «не сохранено», файл не оставляют.
                    runCatching { context.contentResolver.openInputStream(uri)?.use { verifyBackup(it, password, manifest) } == true }
                        .getOrDefault(false)
                        .also { if (!it) dropDocument(context, uri) }
                }
                check(verified) { "копия не сошлась" }
                content to manifest
            }
            exporting = false
            message = R.string.export to result.fold(
                onSuccess = { (content, manifest) ->
                    listOfNotNull(
                        resources.getString(R.string.export_done, manifest.notes) +
                            if (password != null) " " + resources.getString(R.string.export_encrypted_note) else "",
                        manifest.missing.takeIf { it.isNotEmpty() }?.let { names ->
                            // Имя файла случайное и человеку ничего не говорит: рядом — заметка, из которой он.
                            resources.getString(R.string.export_missing, listed(names.map { name -> named(name, content.notes) }))
                        },
                        content.damaged.takeIf { it > 0 }?.let { resources.getString(R.string.export_damaged, it) },
                        manifest.unsealed.takeIf { it.isNotEmpty() }?.let { titles ->
                            resources.getString(R.string.export_unsealed, listed(titles.map { it.ifBlank { resources.getString(R.string.untitled) } }))
                        },
                    ).joinToString("\n\n")
                },
                onFailure = {
                    val full = it is com.pwnall.note.vault.Space.NoSpaceException
                    resources.getString(if (full) R.string.vault_reserve_full else R.string.export_failed)
                },
            )
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .navigationBarsPadding(),
    ) {
        ScreenBar(
            stringResource(page?.title ?: R.string.settings),
            onBack = { if (page != null) page = null else onBack() },
            modifier = Modifier.statusBarsPadding(),
        )

        // Разделы — своими экранами: одним списком настройки листались бы без конца. Одиночные пункты (фон, язык,
        // синхронизация, корзина) открываются прямо отсюда.
        Column(Modifier.verticalScroll(key(page) { rememberScrollState() }).padding(horizontal = 16.dp)) {
            when (page) {
                null -> {
                    deviceWarning?.let { text ->
                        WarningCard(text) {
                            prefs.deviceWarningSeen = true
                            deviceWarning = null
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Card {
                        PageRow(R.string.security, R.drawable.ic_lock) { page = SettingsPage.Security }
                        Divider()
                        PageRow(R.string.spaces, R.drawable.ic_view_grid) { page = SettingsPage.Spaces }
                    }
                    Spacer(Modifier.height(12.dp))
                    Card {
                        SettingRow(
                            title = stringResource(R.string.background),
                            subtitle = stringResource(R.string.space_change_password_desc),
                            icon = R.drawable.ic_photo,
                            onClick = { backgroundDialog = true },
                        )
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            Divider()
                            SettingRow(
                                title = stringResource(R.string.language),
                                subtitle = stringResource(R.string.language_desc),
                                icon = R.drawable.ic_text,
                                onClick = ::openLanguage,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Card {
                        PageRow(R.string.speech, R.drawable.ic_mic) { page = SettingsPage.Speech }
                        Divider()
                        PageRow(R.string.grammar, R.drawable.ic_spellcheck) { page = SettingsPage.Grammar }
                    }
                    Spacer(Modifier.height(12.dp))
                    Card {
                        SettingRow(
                            title = stringResource(R.string.sync_qr),
                            help = stringResource(R.string.sync_qr_desc),
                            icon = R.drawable.ic_share,
                            onClick = onSync,
                        )
                        Divider()
                        PageRow(R.string.import_export, R.drawable.ic_export) { page = SettingsPage.ImportExport }
                        Divider()
                        SettingRow(
                            title = stringResource(R.string.trash),
                            subtitle = stringResource(R.string.trash_hint),
                            icon = R.drawable.ic_trash,
                            onClick = onTrash,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Card {
                        PageRow(R.string.about, R.drawable.ic_feather) { page = SettingsPage.About }
                    }
                }
                SettingsPage.Security -> {
                    Spacer(Modifier.height(8.dp))
                    Card {
                        SettingSwitch(
                            title = stringResource(R.string.hide_recents),
                            help = stringResource(R.string.hide_recents_desc),
                            checked = vm.hideInRecents,
                            onChange = { vm.hideInRecents = it },
                        )
                        Divider()
                        AppLockSwitch(vm)
                    }
                }
                SettingsPage.Spaces -> SpacesSection(vm, activity)
                SettingsPage.Speech -> {
                    Spacer(Modifier.height(8.dp))
                    Card {
                        SettingRow(
                            title = stringResource(R.string.recognizer_engine),
                            subtitle = when (engine) {
                                MODEL -> stringResource(R.string.recognizer_model)
                                ON_DEVICE -> stringResource(R.string.recognizer_on_device)
                                SYSTEM -> stringResource(R.string.recognizer_default)
                                null, "" -> stringResource(R.string.recognizer_none)
                                else -> engines.firstOrNull { it.first == engine }?.second
                                    ?: stringResource(R.string.recognizer_none)
                            },
                            help = stringResource(R.string.recognizer_note),
                            onClick = { engineDialog = true },
                        )
                        Divider()
                        SettingRow(
                            title = stringResource(R.string.stt_model),
                            subtitle = when {
                                // Проценты прямо в подписи: полоску TalkBack не читает, а строку — да.
                                installing -> stringResource(R.string.stt_model_installing) +
                                    (installed?.let { " ${(it * 100).toInt()}%" } ?: "")
                                else -> model ?: stringResource(R.string.recognizer_none)
                            },
                            onHelp = { modelHelp = true },
                            onClick = { if (!installing) modelDialog = true },
                        )
                        if (installing) Copying(installed) { installJob?.cancel() }
                        Divider()
                        SettingRow(
                            title = stringResource(R.string.stt_models_recommended),
                            help = stringResource(R.string.stt_models_desc),
                            onClick = { modelsDialog = true },
                        )
                        Divider()
                        SettingRow(
                            title = stringResource(R.string.dictation_language),
                            subtitle = dictationLang?.let { languageName(it, it) }
                                ?: stringResource(R.string.language_system),
                            onClick = { langDialog = true },
                        )
                    }
                }
                SettingsPage.Grammar -> {
                    Spacer(Modifier.height(8.dp))
                    Card {
                        SettingRow(
                            title = stringResource(R.string.grammar_model),
                            subtitle = when {
                                grammarInstalling -> stringResource(R.string.stt_model_installing) +
                                    (grammarCopied?.let { " ${(it * 100).toInt()}%" } ?: "")
                                else -> grammar ?: stringResource(R.string.recognizer_none)
                            },
                            onHelp = { grammarHelp = true },
                            onClick = { if (!grammarInstalling) grammarDialog = true },
                        )
                        if (grammarInstalling) Copying(grammarCopied) { grammarJob?.cancel() }
                        Divider()
                        SettingRow(
                            title = stringResource(R.string.stt_models_recommended),
                            help = stringResource(R.string.grammar_models_desc),
                            onClick = { grammarModels = true },
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    // Текст на снимках: своя модель, как у проверки, и включается значком на самом снимке или файле.
                    Card {
                        SettingRow(
                            title = stringResource(R.string.ocr_model),
                            subtitle = ocrCopied?.let { stringResource(R.string.stt_model_installing) + " ${(it * 100).toInt()}%" }
                                ?: ocr ?: stringResource(R.string.recognizer_none),
                            help = stringResource(R.string.ocr_models_desc),
                            onClick = { if (ocrCopied == null) ocrModels = true },
                        )
                        ocrCopied?.let { copied -> Copying(copied) { ocrJob?.cancel() } }
                    }
                }
                SettingsPage.ImportExport -> {
                    Spacer(Modifier.height(8.dp))
                    // Выгрузка, восстановление и ввоз идут не мгновенно: полоса над группой, пока любой из них работает.
                    // У полосы нет текста: без подписи TalkBack не сказал бы, что работа идёт.
                    val working = stringResource(R.string.working)
                    if (exporting) {
                        LinearProgressIndicator(
                            Modifier.fillMaxWidth().padding(bottom = 8.dp).semantics { contentDescription = working }.liveStatus(),
                        )
                    }
                    Card {
                        // Одна кнопка «Экспорт» вместо трёх строк на три формата: формат
                        // спрашивается после нажатия, когда уже понятно, что именно делают.
                        SettingRow(
                            title = stringResource(R.string.export_notes),
                            help = stringResource(R.string.export_desc),
                            onClick = { if (!exporting) formatDialog = true },
                        )
                        Divider()
                        SettingRow(
                            title = stringResource(R.string.restore_backup),
                            help = stringResource(R.string.restore_desc),
                            onClick = { if (!exporting) { restoreFile = null; restoreLocked = false; restoreDialog = true } },
                        )
                        Divider()
                        SettingRow(
                            title = stringResource(R.string.import_notes),
                            // Имена приложений не переводятся ни на один язык.
                            subtitle = "Markdown · Evernote · Google Keep · Joplin · Notion · Obsidian · Bear · Standard Notes",
                            // Тип не ограничен: облако зовёт архив и `application/x-zip-compressed`, а выгрузку узнаёт имя.
                            onClick = {
                                // Одна работа за раз: первая же оконченная погасила бы полосу, а с ней и экран — под другой.
                                if (exporting) return@SettingRow
                                // Системный выбор файла — это чужой экран поверх нашего: без этой пометки
                                // ON_STOP считает уход настоящим, вешает замок и снимает экран настроек
                                // вместе с приёмником результата — выбранный файл возвращать уже некуда.
                                vm.awaitingResult = true
                                openText.launch(arrayOf("*/*"))
                            },
                        )
                    }
                }
                SettingsPage.About -> {
                    Spacer(Modifier.height(8.dp))
                    Card {
                        // Как устроено хранение — коротким абзацем за «?», а не стеной текста на экране.
                        var aboutShown by remember { mutableStateOf(false) }
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.about_version, appVersion(context)),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            HelpButton(stringResource(R.string.about)) { aboutShown = true }
                        }
                        if (aboutShown) {
                            NoticeDialog(
                                title = stringResource(R.string.about),
                                message = stringResource(R.string.about_desc),
                                icon = R.drawable.ic_feather,
                            ) { aboutShown = false }
                        }
                        Divider()
                        SettingRow(
                            title = stringResource(R.string.licenses),
                            subtitle = stringResource(R.string.licenses_summary),
                            onClick = { licenses = true },
                        )
                        Divider()
                        LinkRow(stringResource(R.string.developer_site), DEVELOPER_SITE)
                        Divider()
                        LinkRow(stringResource(R.string.developer_apps), DEVELOPER_PLAY)
                        Divider()
                        LinkRow(stringResource(R.string.about_privacy_policy), PRIVACY_POLICY)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (restoreDialog) {
        var password by remember { mutableStateOf("") }
        AppDialog(
            onDismissRequest = { restoreDialog = false },
            // Здесь набирают пароль копии: окну диалога запрет снимков экрана ставим явно, сам он его не наследует.
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text(stringResource(R.string.restore_backup)) },
            text = {
                // Изнутри содержимого: пароль копии — тоже пароль, чужое окно поверх не ловит его и не жмёт за нас.
                GuardScreen(secure = true, noOverlay = true)
                Column {
                    OutlinedButton(
                        onClick = {
                            vm.awaitingResult = true
                            pickBackup.launch(arrayOf("*/*"))
                        },
                        shape = RoundedCornerShape(14.dp),
                        // Рамка — как у поля пароля под ней: у OutlinedButton она почти не видна.
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(painterResource(R.drawable.ic_archive), contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(
                            restoreFile?.second ?: stringResource(R.string.choose_file),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp)
                            .toggleable(value = restoreLocked, role = Role.Switch) { restoreLocked = it }
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.backup_encrypted), Modifier.weight(1f))
                        Switch(checked = restoreLocked, onCheckedChange = null)
                    }
                    if (restoreLocked) {
                        Spacer(Modifier.height(8.dp))
                        PasswordField(password, { password = it }, stringResource(R.string.archive_password))
                    }
                }
            },
            confirmButton = {
                val file = restoreFile
                TextButton(
                    enabled = file != null && (!restoreLocked || password.isNotEmpty()),
                    onClick = {
                        restoreDialog = false
                        restore(file!!.first, password.takeIf { restoreLocked })
                    },
                ) { Text(stringResource(R.string.restore)) }
            },
            dismissButton = {
                TextButton(onClick = { restoreDialog = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (engineDialog) {
        // Список короткий и разнородный — своя модель, режим системы, чужие службы, — поэтому
        // карточками с пояснением, а не строчками, как выбирают язык из сотни.
        val chosen = engine
        ChoiceDialog(
            icon = R.drawable.ic_mic,
            title = stringResource(R.string.recognizer_engine),
            message = stringResource(R.string.recognizer_note),
            onDismiss = { engineDialog = false },
        ) {
            fun pick(choice: String) {
                engine = choice
                prefs.recognizer = choice
                engineDialog = false
            }
            ChoiceRow(
                title = stringResource(R.string.recognizer_model),
                onClick = { pick(MODEL) },
                icon = R.drawable.ic_mic,
                subtitle = model ?: stringResource(R.string.recognizer_none),
                selected = chosen == MODEL,
            )
            if (onDeviceReady(context)) {
                ChoiceRow(
                    title = stringResource(R.string.recognizer_on_device),
                    onClick = { pick(ON_DEVICE) },
                    icon = R.drawable.ic_lock,
                    selected = chosen == ON_DEVICE,
                )
            }
            ChoiceRow(
                title = stringResource(R.string.recognizer_default),
                onClick = { pick(SYSTEM) },
                icon = R.drawable.ic_settings,
                selected = chosen == SYSTEM,
            )
            engines.forEach { (component, label) ->
                ChoiceRow(
                    title = label,
                    onClick = { pick(component) },
                    icon = R.drawable.ic_settings,
                    subtitle = component.substringBefore('/'),
                    selected = chosen == component,
                )
            }
        }
    }

    if (langDialog) {
        // Языки берём у самой системы: движок распознаёт то, что в ней установлено.
        val languages = remember {
            Locale.getAvailableLocales()
                .filter { it.language.isNotEmpty() }
                .distinctBy { it.language }
                .map { it.language to languageName(it.language, it.language) }
        }
        LanguagePicker(
            title = stringResource(R.string.dictation_language),
            languages = languages,
            top = "" to stringResource(R.string.language_system),
            selected = dictationLang.orEmpty(),
            onPick = { code ->
                dictationLang = code.ifEmpty { null }
                prefs.dictationLanguage = dictationLang
                langDialog = false
            },
            onDismiss = { langDialog = false },
        )
    }

    if (modelDialog) {
        ChoiceDialog(
            icon = R.drawable.ic_folder,
            title = stringResource(R.string.stt_model),
            message = stringResource(R.string.stt_model_hint),
            onDismiss = { modelDialog = false },
        ) {
            // Два пути, и первый — обычный: скачали один файл, указали его.
            ChoiceRow(
                title = stringResource(R.string.stt_model_archive),
                onClick = {
                    modelDialog = false
                    vm.awaitingResult = true
                    pickArchive.launch(arrayOf("*/*"))
                },
                icon = R.drawable.ic_archive,
            )
            ChoiceRow(
                title = stringResource(R.string.stt_model_pick),
                onClick = {
                    modelDialog = false
                    vm.awaitingResult = true
                    pickModel.launch(null)
                },
                icon = R.drawable.ic_folder,
            )
            // Удаление живёт и здесь: в каталоге его видно только у своих моделей, а поставить
            // можно любую.
            model?.let { installed ->
                ChoiceRow(
                    title = installed,
                    onClick = { modelDialog = false },
                    selected = true,
                    titleSingleLine = true,
                    onDelete = { modelDeleting = true },
                )
            }
        }
    }

    if (modelDeleting) {
        ConfirmDialog(
            icon = R.drawable.ic_trash,
            title = stringResource(R.string.stt_model_delete_q),
            message = stringResource(R.string.stt_model_delete_msg),
            confirmLabel = stringResource(R.string.delete),
            onConfirm = {
                modelDeleting = false
                // Сначала снимаем выбор, потом стираем файлы — и стираем в стороне от
                // главного потока: модель это сотни мегабайт, и рекурсивное удаление
                // прямо здесь вешало бы экран до конца работы с диском.
                // Порядок важен: уйди человек с экрана посреди удаления, область
                // оборвётся, и запись «модель выбрана» пережила бы саму модель.
                prefs.sttModel = null
                model = null
                scope.launch { withContext(Dispatchers.IO) { removeModel(context) } }
            },
            onDismiss = { modelDeleting = false },
        )
    }

    if (licenses) {
        AppDialog(
            onDismissRequest = { licenses = false },
            title = { Text(stringResource(R.string.licenses)) },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.licenses_libraries), fontSize = 13.sp)
                    Text(
                        stringResource(R.string.licenses_models),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp).headingText(),
                    )
                    Text(stringResource(R.string.licenses_model_list), fontSize = 13.sp)
                    // MIT и BSD велят показать не только имя, но и сам текст.
                    Text(stringResource(R.string.licenses_texts), fontSize = 11.sp, modifier = Modifier.padding(top = 12.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = { licenses = false }) { Text(stringResource(R.string.got_it)) }
            },
        )
    }

    if (modelHelp) {
        NoticeDialog(stringResource(R.string.stt_model), stringResource(R.string.stt_model_help), R.drawable.ic_help) { modelHelp = false }
    }

    if (grammarHelp) {
        NoticeDialog(stringResource(R.string.grammar_model), stringResource(R.string.grammar_model_help), R.drawable.ic_help) {
            grammarHelp = false
        }
    }

    if (grammarDialog) {
        ChoiceDialog(
            icon = R.drawable.ic_spellcheck,
            title = stringResource(R.string.grammar_model),
            message = stringResource(R.string.grammar_model_hint),
            onDismiss = { grammarDialog = false },
        ) {
            ChoiceRow(
                title = stringResource(R.string.grammar_model_pick),
                onClick = {
                    grammarDialog = false
                    vm.awaitingResult = true
                    pickGrammar.launch(arrayOf("*/*"))
                },
                icon = R.drawable.ic_folder,
            )
            grammar?.let { installed ->
                ChoiceRow(
                    title = installed,
                    onClick = { grammarDialog = false },
                    selected = true,
                    titleSingleLine = true,
                    onDelete = { grammarDeleting = true },
                )
            }
        }
    }

    if (grammarModels) {
        GrammarPicker(
            installed = grammar,
            onOpen = { url ->
                // Без awaitingResult: уход к чужому приложению запирает защищённую заметку.
                // Качает браузер: разрешения выходить в сеть у приложения нет и не будет.
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
            },
            onInstall = {
                grammarModels = false
                vm.awaitingResult = true
                pickGrammar.launch(arrayOf("*/*"))
            },
            onDelete = { grammarDeleting = true },
            onDismiss = { grammarModels = false },
        )
    }

    if (ocrModels) {
        OcrPicker(
            installed = ocr,
            // Качает браузер: разрешения выходить в сеть у приложения нет и не будет.
            onOpen = { url -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) } },
            onInstall = {
                ocrModels = false
                vm.awaitingResult = true
                pickOcr.launch(arrayOf("*/*"))
            },
            onDelete = { ocrDeleting = true },
            onDismiss = { ocrModels = false },
        )
    }

    if (ocrDeleting) {
        ConfirmDialog(
            icon = R.drawable.ic_trash,
            title = stringResource(R.string.stt_model_delete_q),
            message = stringResource(R.string.stt_model_delete_msg),
            confirmLabel = stringResource(R.string.delete),
            onConfirm = {
                ocrDeleting = false
                prefs.ocrModel = null
                ocr = null
                scope.launch { withContext(Dispatchers.IO) { removeOcr(context) } }
            },
            onDismiss = { ocrDeleting = false },
        )
    }

    packDone?.let { pack ->
        val kind = stringResource(
            when (pack.type) {
                PackType.DICTATION -> R.string.stt_model
                PackType.OCR -> R.string.ocr_model
                PackType.SPELLCHECK -> R.string.grammar_model
            }
        )
        NoticeDialog(
            title = stringResource(R.string.model_pack_done),
            message = "$kind: ${pack.name}" + if (pack.known) "" else "\n\n" + stringResource(R.string.model_pack_own),
            icon = R.drawable.ic_check,
        ) { packDone = null }
    }

    packBad?.let { reason ->
        NoticeDialog(
            title = stringResource(R.string.model_pack_failed),
            message = stringResource(reason),
            icon = R.drawable.ic_archive,
            tint = MaterialTheme.colorScheme.error,
        ) { packBad = null }
    }

    if (ocrBad) {
        NoticeDialog(stringResource(R.string.ocr_model), stringResource(R.string.ocr_bad), R.drawable.ic_text_scan) { ocrBad = false }
    }

    if (grammarDeleting) {
        ConfirmDialog(
            icon = R.drawable.ic_trash,
            title = stringResource(R.string.stt_model_delete_q),
            message = stringResource(R.string.stt_model_delete_msg),
            confirmLabel = stringResource(R.string.delete),
            onConfirm = {
                grammarDeleting = false
                // Как у модели распознавания: сначала снимаем выбор, потом стираем файлы.
                prefs.grammarModel = null
                grammar = null
                scope.launch { withContext(Dispatchers.IO) { removeGrammar(context) } }
            },
            onDismiss = { grammarDeleting = false },
        )
    }

    if (grammarBad) {
        NoticeDialog(
            title = stringResource(R.string.grammar_model),
            message = stringResource(R.string.grammar_model_bad),
            icon = R.drawable.ic_spellcheck,
            tint = MaterialTheme.colorScheme.error,
            onDismiss = { grammarBad = false },
        )
    }

    if (modelsDialog) {
        ModelPicker(
            installed = model,
            onDelete = { modelDeleting = true },
            onPick = { chosen ->
                modelsDialog = false
                // Без awaitingResult: уход к чужому приложению запирает защищённую заметку.
                // Качает браузер: разрешения выходить в сеть у приложения нет и не будет.
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, chosen.url.toUri())) }
            },
            onDismiss = { modelsDialog = false },
        )
    }

    if (modelBad) {
        NoticeDialog(
            title = stringResource(R.string.stt_model),
            // У модели свой предел распаковки (MODEL_UNPACK_MAX_BYTES), не как у ввоза и копий.
            message = stringResource(if (modelTooBig) R.string.model_archive_too_big else R.string.stt_model_bad),
            icon = R.drawable.ic_mic,
            tint = MaterialTheme.colorScheme.error,
            onDismiss = {
                modelBad = false
                modelTooBig = false
            },
        )
    }

    if (backgroundDialog) {
        BackgroundDialog(
            note = listBackground,
            onChange = ::setBackground,
            onPhoto = {
                vm.awaitingResult = true
                pickBackground.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onDismiss = { backgroundDialog = false },
            scope = stringResource(R.string.space_change_password_desc),
        )
    }

    if (exportDialog) {
        var encrypt by remember { mutableStateOf(true) }
        var password by remember { mutableStateOf("") }
        var repeat by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        val trashed by vm.trash.collectAsStateWithLifecycle()
        AppDialog(
            onDismissRequest = { exportDialog = false },
            // Пароль копии — тоже пароль: окну диалога запрет снимков экрана ставим явно.
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text(stringResource(R.string.export_notes)) },
            text = {
                // Изнутри содержимого: пароль копии — тоже пароль, чужое окно поверх не ловит его и не жмёт за нас.
                GuardScreen(secure = true, noOverlay = true)
                Column {
                    // Число — ровно то, что уйдёт в архив ([backupOf]): всё открытое пространство, и корзина тоже. О ней —
                    // отдельно: незашифрованную копию отдают другому, а удалённое в ней осталось.
                    Text(
                        stringResource(R.string.export_dialog_msg, notes.size + trashed.size) +
                            if (trashed.isEmpty()) "" else "\n" + stringResource(R.string.trash) + ": " + trashed.size,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // Подпись и переключатель — один узел: у одинокого Switch TalkBack не назвал бы, что он включает.
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp)
                            .toggleable(value = encrypt, role = Role.Switch) { encrypt = it; error = null }
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.encrypt_archive), Modifier.weight(1f))
                        Switch(checked = encrypt, onCheckedChange = null)
                    }
                    if (encrypt) {
                        Spacer(Modifier.height(8.dp))
                        PasswordField(password, { password = it; error = null }, stringResource(R.string.archive_password))
                        Spacer(Modifier.height(10.dp))
                        PasswordField(repeat, { repeat = it; error = null }, stringResource(R.string.repeat))
                    }
                    error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.liveStatus())
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    error = when {
                        !encrypt -> null
                        password.length < MIN_NEW_PASSWORD -> shortError
                        password != repeat -> mismatchError
                        else -> null
                    }
                    if (error != null) return@TextButton
                    vm.exportPassword = if (encrypt) password else null
                    encrypted = encrypt
                    exportDialog = false
                    vm.awaitingResult = true
                    saveFile.launch(exportFileName(LocalDate.now().toString(), encrypt))
                }) { Text(stringResource(R.string.export)) }
            },
            dismissButton = { TextButton(onClick = { exportDialog = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    message?.let { (title, text) ->
        NoticeDialog(
            title = stringResource(title),
            message = text,
            icon = if (title == R.string.export) R.drawable.ic_export else R.drawable.ic_archive,
            label = stringResource(R.string.done),
            onDismiss = { message = null },
        )
    }

    if (formatDialog) {
        ExportFormatDialog(
            // Резервная копия предлагается только для всех заметок: она нужна, чтобы вернуть
            // всё обратно, а копия из одной заметки такой цели не служит.
            onBackup = { formatDialog = false; exportDialog = true },
            onMarkdown = { exportTo(markdownFileName, saveMarkdown) },
            onPdf = { exportTo(pdfFileName, savePdf) },
            onDismiss = { formatDialog = false },
        )
    }

}

/**
 * Чем телефон подводит защиту приложения: обновления безопасности старше года или нет блокировки
 * экрана — тогда кто возьмёт телефон в руки, откроет и заметки, если в них не включён замок.
 * null — ничем.
 */
private fun weakDevice(context: Context, resources: Resources): String? {
    val patch = runCatching { LocalDate.parse(Build.VERSION.SECURITY_PATCH) }.getOrNull()
        ?.takeIf { it.isBefore(LocalDate.now().minusMonths(12)) }
    val noLock = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == false
    return listOfNotNull(
        patch?.let {
            resources.getString(R.string.device_warning_patch, it.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)))
        },
        if (noLock) resources.getString(R.string.device_warning_no_lock) else null,
    ).joinToString("\n\n").ifEmpty { null }
}

/**
 * Замок при уходе. В обычном режиме запирать нечем: секрет знает телефон, и хранилище тут же открылось бы само, —
 * поэтому сначала пароль, а замок включается вместе с ним.
 */
@Composable
private fun AppLockSwitch(vm: NotesVm) {
    var plain by remember { mutableStateOf(Vault.current?.level == 0 && vm.prefs.plainSecret != null) }
    var protect by remember { mutableStateOf(false) }
    SettingSwitch(
        title = stringResource(R.string.app_lock),
        help = stringResource(R.string.app_lock_desc),
        checked = vm.appLock && !plain,
        onChange = { if (it && plain) protect = true else vm.appLock = it },
    )
    if (protect) ChangePasswordDialog(onProtected = { vm.appLock = true; plain = false }) { protect = false }
}

/** Имена через запятую; длинный список обрывается: окно не для сотни строк. */
private fun listed(names: List<String>): String =
    names.take(LISTED).joinToString(", ") + if (names.size > LISTED) " … (${names.size})" else ""

private const val LISTED = 10

/** «Вложений не вошло: N» и какие это — для выгрузок, где файл названий не держит. */
internal fun leftOut(resources: Resources, names: List<String>, notes: List<Note>): String? =
    if (names.isEmpty()) null
    else resources.getString(R.string.export_note_attachments, names.size) + "\n" + listed(names.map { named(it, notes) })

/** Имя вложения с заголовком заметки, где оно лежит, — если такая есть и заголовок у неё есть. */
private fun named(file: String, notes: List<Note>): String =
    notes.firstOrNull { file in it.media }?.title?.takeIf { it.isNotBlank() }?.let { "$it ($file)" } ?: file

/** Разовое предупреждение над настройками безопасности: закрыли — больше не показывается. */
@Composable
private fun WarningCard(text: String, onDismiss: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(start = 16.dp, top = 16.dp, end = 8.dp),
    ) {
        Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(end = 8.dp))
        TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.got_it)) }
    }
}

/** Ссылка наружу: браузер открывается интентом, разрешение INTERNET приложению не нужно. */
@Composable
private fun LinkRow(title: String, url: String) {
    val context = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { }
            .clickable(role = Role.Button) {
                // Без awaitingResult: уход к чужому приложению запирает защищённую заметку.
                // BROWSABLE — только тем, кто открывает ссылки из браузера. Нет такого — ничего не делаем
                // (ActivityNotFoundException ловит runCatching).
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
                }
            }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(
                url.removePrefix("https://").substringBefore('/'),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Icon(
            painterResource(R.drawable.ic_back),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp).rotate(180f),
        )
    }
}

/** Полоска копирования модели с отменой. [fraction] null — размер неизвестен, полоска крутится. */
@Composable
private fun Copying(fraction: Float?, onCancel: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Подпись полосы — как в строке над ней: без неё TalkBack читает голые проценты.
        val label = stringResource(R.string.stt_model_installing)
        val bar = Modifier.weight(1f).semantics { contentDescription = label }
        if (fraction == null) LinearProgressIndicator(bar) else LinearProgressIndicator({ fraction }, bar)
        TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
    }
}

/** Строка настройки: название, нынешнее значение и переход к выбору. */
/** Разделы настроек, у каждого — свой экран. */
private enum class SettingsPage(@StringRes val title: Int) {
    Security(R.string.security),
    Spaces(R.string.spaces),
    Speech(R.string.speech),
    Grammar(R.string.grammar),
    ImportExport(R.string.import_export),
    About(R.string.about),
}

/** Строка списка разделов: значок, название и стрелка «дальше». */
@Composable
private fun PageRow(@StringRes title: Int, @DrawableRes icon: Int, onClick: () -> Unit) =
    SettingRow(title = stringResource(title), icon = icon, onClick = onClick)

/**
 * Строка настройки. [subtitle] — коротко: значение или одна фраза; объяснение длиннее — в [help], за значком «?»
 * (окно с ним открывает сама строка) или своим окном через [onHelp]. [icon] — у строк списка разделов.
 * [destructive] — опасное действие: цветом ошибки и без стрелки.
 */
@Composable
internal fun SettingRow(
    title: String,
    subtitle: String? = null,
    help: String? = null,
    @DrawableRes icon: Int? = null,
    destructive: Boolean = false,
    onHelp: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    var helpShown by remember { mutableStateOf(false) }
    val showHelp: (() -> Unit)? = onHelp ?: help?.let { { helpShown = true } }
    val colors = MaterialTheme.colorScheme
    // Справка — отдельная кнопка вне нажимаемой части строки: внутри она слилась бы со строкой
    // в один элемент, и TalkBack не смог бы нажать её отдельно.
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .weight(1f)
                .semantics(mergeDescendants = true) { }
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon?.let {
                Icon(painterResource(it), contentDescription = null, tint = if (destructive) colors.error else colors.onSurfaceVariant, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(16.dp))
            }
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = if (destructive) colors.error else colors.onSurface,
                )
                subtitle?.takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                }
            }
            if (!destructive) Chevron()
        }
        if (showHelp != null) HelpButton(title, showHelp)
    }
    if (helpShown && help != null) NoticeDialog(title = title, message = help, icon = R.drawable.ic_help) { helpShown = false }
}

/** Стрелка «дальше»: «назад» наоборот; в письменностях справа налево её отражает сам значок (autoMirrored). */
@Composable
private fun Chevron() {
    Icon(
        painterResource(R.drawable.ic_back),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(18.dp).rotate(180f),
    )
}

/**
 * Значок «?»: объяснение — по касанию, а не абзацем под каждой строкой. [topic] — что он объясняет: в списке
 * «?» стоят у многих строк, и одно «Справка» TalkBack не различил бы.
 */
@Composable
internal fun HelpButton(topic: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.padding(end = 4.dp)) {
        Icon(painterResource(R.drawable.ic_help), contentDescription = stringResource(R.string.help_about, topic), tint = MaterialTheme.colorScheme.primary)
    }
}

/**
 * Версия так, как её знает система. Раньше номер лежал прямо в строке «О приложении» —
 * и во всех переводах сразу: 2.6 приложение уже было, а показывало 2.5, потому что
 * поднять номер в двадцати пяти файлах никто не вспомнил.
 */
private fun appVersion(context: android.content.Context): String = runCatching {
    val manager = context.packageManager
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        manager.getPackageInfo(context.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        manager.getPackageInfo(context.packageName, 0)
    }
    info.versionName.orEmpty()
}.getOrDefault("")

@Composable
internal fun SectionTitle(text: String) {
    Text(
        text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp).headingText(),
    )
}

/** Группа строк настроек: один скруглённый контейнер на смысловую группу (Material 3 Expressive). */
@Composable
internal fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surface),
    ) { content() }
}

/** Разделитель внутри группы — с отступами, чтобы группа читалась целым, а не таблицей. */
@Composable
internal fun Divider() {
    androidx.compose.material3.HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
}

/** Переключатель настройки: [subtitle] — коротко, объяснение — в [help] за значком «?». */
@Composable
internal fun SettingSwitch(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    help: String? = null,
    onChange: (Boolean) -> Unit,
) {
    var helpShown by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .weight(1f)
                // Переключается вся строка: TalkBack видит один элемент с ролью Switch,
                // а палец попадает по нему без прицеливания в сам переключатель.
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
                .padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = if (help != null) 4.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                subtitle?.takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                }
            }
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
        if (help != null) HelpButton(title) { helpShown = true }
    }
    if (helpShown && help != null) NoticeDialog(title = title, message = help, icon = R.drawable.ic_help) { helpShown = false }
}

/**
 * Ведомость потерь после ввоза. Не «готово», а перечень: сколько добавлено, сколько пропущено
 * и что именно не перенеслось — с именем каждой пострадавшей заметки и на языке приложения.
 */
internal fun importSummary(resources: android.content.res.Resources, report: com.pwnall.note.ImportReport): String {
    val lines = mutableListOf(resources.getString(R.string.import_done, report.added))
    if (report.attachments > 0) lines += resources.getString(R.string.import_attachments, report.attachments)
    if (report.skipped > 0) lines += resources.getString(R.string.import_skipped, report.skipped)
    if (report.failed > 0) lines += resources.getString(R.string.import_failed, report.failed)
    // Хранилище Obsidian — сотни файлов с одними и теми же свойствами: о них — по строке на весь ввоз, частые первыми.
    val overall = listOfNotNull(
        report.textless.takeIf { it.isNotEmpty() }?.let { "${it.singleOrNull() ?: it.counted()}: ${resources.getString(R.string.import_lost_textless)}" },
        report.properties.groupingBy { it }.eachCount().takeIf { it.isNotEmpty() }?.let { keys ->
            val names = keys.entries.sortedByDescending { it.value }.map { it.key }
            resources.getString(R.string.import_lost_properties, names.counted(IMPORT_LOST_SHOWN))
        },
    )
    if (report.lost.isNotEmpty() || overall.isNotEmpty()) {
        lines += ""
        lines += resources.getString(R.string.import_lost_title)
        overall.forEach { lines += "• $it" }
        // Список ограничен: диалог должен помещаться на экране телефона.
        report.lost.take(IMPORT_LOST_SHOWN).forEach {
            lines += "• ${it.note.ifBlank { resources.getString(R.string.untitled) }}: ${resources.getString(it.what.text, it.what.name)}"
        }
        val rest = report.lost.size - IMPORT_LOST_SHOWN
        if (rest > 0) lines += resources.getString(R.string.import_lost_more, rest)
    }
    return lines.joinToString("\n")
}

/** Сколько строк ведомости и имён свойств показываем в диалоге. */
private const val IMPORT_LOST_SHOWN = 12

/**
 * Выбор формата выгрузки. Один список и в настройках, и в самой заметке: человек нажимает
 * «Экспорт», а уже потом решает, во что — а не выбирает из трёх одинаковых строк меню,
 * не понимая, чем они отличаются.
 *
 * [onBackup] равен null там, где резервная копия не имеет смысла, — то есть при выгрузке
 * одной заметки. [withFiles] — переключатель «С файлами» под форматами; null там, где его нет:
 * выгрузка всех заметок и так кладёт вложения в архив.
 */
@Composable
fun ExportFormatDialog(
    onBackup: (() -> Unit)? = null,
    onMarkdown: () -> Unit,
    onPdf: () -> Unit,
    onDismiss: () -> Unit,
    withFiles: Boolean? = null,
    onWithFiles: (Boolean) -> Unit = {},
) {
    ChoiceDialog(
        icon = R.drawable.ic_export,
        title = stringResource(R.string.export_format),
        onDismiss = onDismiss,
    ) {
        if (onBackup != null) {
            ChoiceRow(
                title = stringResource(R.string.export_backup),
                onClick = onBackup,
                icon = R.drawable.ic_archive,
                subtitle = stringResource(R.string.export_desc),
            )
        }
        ChoiceRow(
            title = stringResource(R.string.export_markdown),
            onClick = onMarkdown,
            icon = R.drawable.ic_text,
            subtitle = stringResource(R.string.export_markdown_desc),
        )
        ChoiceRow(
            title = stringResource(R.string.export_pdf),
            onClick = onPdf,
            icon = R.drawable.ic_export,
            subtitle = stringResource(R.string.export_pdf_desc),
        )
        if (withFiles != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(value = withFiles, role = Role.Switch, onValueChange = onWithFiles)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.export_with_files),
                    Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Switch(checked = withFiles, onCheckedChange = null)
            }
        }
    }
}


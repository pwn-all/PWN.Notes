package com.pwnall.note.ui

import kotlinx.coroutines.CancellationException
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Size
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.pwnall.note.ApplyPlan
import com.pwnall.note.FrameCollector
import com.pwnall.note.FrameStream
import com.pwnall.note.MANIFEST_LIMIT
import com.pwnall.note.MergeMode
import com.pwnall.note.Note
import com.pwnall.note.NAME_MAX
import com.pwnall.note.NotesVm
import com.pwnall.note.PACKAGE_LIMIT
import com.pwnall.note.QR_FRAME_MS
import com.pwnall.note.R
import com.pwnall.note.SendPlan
import com.pwnall.note.SYNC_VERSION
import com.pwnall.note.SyncManifest
import com.pwnall.note.SyncPackage
import com.pwnall.note.asSize
import com.pwnall.note.decodePublicKey
import com.pwnall.note.decodeQr
import com.pwnall.note.fitsFrames
import com.pwnall.note.json
import com.pwnall.note.Vault
import com.pwnall.note.manifestOf
import com.pwnall.note.namesOf
import com.pwnall.note.newSessionKeys
import com.pwnall.note.openPackage
import com.pwnall.note.packStream
import com.pwnall.note.sealPackage
import com.pwnall.note.packageOf
import com.pwnall.note.parseFrame
import com.pwnall.note.planApply
import com.pwnall.note.planSend
import com.pwnall.note.qrMatrix
import com.pwnall.note.readPackage
import com.pwnall.note.unpackStream
import com.pwnall.note.verifyPackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.security.KeyPair
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Синхронизация двух телефонов через камеру. Протокол и его проверки — в `Sync.kt`,
 * кадры канала — в `QrStream.kt`, здесь только экран.
 *
 * Один проход переносит заметки в одну сторону. Обратная сторона — это второй проход с
 * поменянными ролями: так на экране всегда понятно, чью базу сейчас меняют.
 */
private sealed interface Step {
    /** Выбор роли. */
    data object Role : Step

    /** Разбор собранного пакета: секунда-другая на распаковку и сверку хэшей. */
    data object Busy : Step

    /** Получатель показывает опись своих заметок и ключ сеанса. */
    @Immutable
    class Offer(val key: KeyPair, val frames: FrameStream) : Step

    /** Получатель читает пакет. */
    @Immutable
    class Receive(val key: KeyPair) : Step

    /** Получатель решает, что делать с расхождениями. */
    @Immutable
    class Review(val received: SyncPackage) : Step

    /** Отправитель читает опись. */
    data object Read : Step

    /** Отправитель видит, что уйдёт. */
    @Immutable
    class Ready(val plan: SendPlan, val frames: FrameStream?, val bytes: Int) : Step

    /** Отправитель показывает пакет. */
    @Immutable
    class Show(val frames: FrameStream) : Step

    /** Итог: что записано и сошлись ли хэши. */
    @Immutable
    class Done(val text: String, val ok: Boolean) : Step
}

@Composable
fun SyncScreen(vm: NotesVm, activity: Activity, onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val notes by vm.notes.collectAsStateWithLifecycle()
    var step by remember { mutableStateOf<Step>(Step.Role) }
    var mode by remember { mutableStateOf(MergeMode.NEWER) }
    var cameraDenied by remember { mutableStateOf(false) }
    val device = remember { Build.MODEL.orEmpty() }
    val untitled = stringResource(R.string.untitled)
    val copyTitle: (String) -> String = { title ->
        resources.getString(R.string.sync_copy_title, title.ifBlank { untitled })
    }
    /** Свои заметки для этого прохода: всё открытое пространство и только оно — границу пространства синхронизация не пересекает. */
    fun mine() = notes

    /** Другая версия протокола: обновляться тому, у кого она старше. */
    fun otherVersion(version: Int) = Step.Done(
        resources.getString(if (version < SYNC_VERSION) R.string.sync_update_other else R.string.sync_update_this),
        ok = false,
    )

    fun offer() = scope.launch {
        val key = newSessionKeys()
        val shown = mine()
        step = try {
            val frames = withContext(Dispatchers.IO) {
                vm.publish(shown)
                // Только файлы заметок, которые мы и показываем: брошенный файл уборка может стереть,
                // а отправитель, увидев его в описи, его не пришлёт. По той же причине без потерянного: целое приедет.
                // shortcut: потери — только замеченные ([Vault.attachmentKnownLost]); читать ради описи все вложения
                // долго. Среди них — и уже возвращённые с тех пор: их проверяет чтение.
                val vault = Vault.current
                val stored = vault?.attachmentNames().orEmpty().toSet()
                val have = namesOf(shown.map { it.media }, stored).filter {
                    it in stored && (vault?.attachmentKnownLost(it) != true || vault.attachmentReads(it))
                }
                FrameStream(packStream(json.encodeToString(manifestOf(shown, device, key.public, have)).toByteArray(), null))
            }
            Step.Offer(key, frames)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Хранилище заперли, пока опись собиралась: показывать нечего, проход надо повторить.
            Step.Done(resources.getString(R.string.sync_broken), ok = false)
        }
    }

    // Разрешение спрашивается ровно там, где включается камера, а не на входе в экран.
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    var disclose by remember { mutableStateOf(false) }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val next = pending
        pending = null
        if (granted) next?.invoke() else cameraDenied = true
    }

    fun withCamera(action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            action()
        } else {
            pending = action
            disclose = true
        }
    }

    /**
     * Опись собрана: разобрать, посчитать, что уходит, и сразу приготовить кадры пакета. Распаковка —
     * не в главном потоке: опись приходит с чужого экрана без ключа, и что в ней, заранее не знать.
     */
    suspend fun prepare(frames: ByteArray) {
        val manifest = withContext(Dispatchers.Default) {
            unpackStream(frames, null, MANIFEST_LIMIT)?.let { raw ->
                runCatching { json.decodeFromString<SyncManifest>(raw.decodeToString()) }.getOrNull()
            }
        }
        if (manifest != null && manifest.protocol != SYNC_VERSION) {
            step = otherVersion(manifest.protocol)
            return
        }
        val key = manifest?.key?.decodePublicKey()
        if (manifest == null || key == null) {
            step = Step.Done(resources.getString(R.string.sync_broken), ok = false)
            return
        }
        val vault = Vault.current
        val sending = withContext(Dispatchers.IO) {
            planSend(vm.publish(mine(), manifest.entries), manifest, vault?.attachmentSizes().orEmpty())
        }
        val tooBig = Step.Done(resources.getString(R.string.sync_too_big), ok = false)
        // Прикидка до сборки: пакет, сжатие и шифр держат в памяти по копии, и то, что в кадры не влезет (или
        // получатель не развернёт, [PACKAGE_LIMIT]), уронило бы приложение нехваткой памяти, так и не дойдя
        // до проверки ниже. Фото и звук не сжимаются — сжатый пакет лишь немногим меньше этой суммы.
        val estimate = sending.files.sumOf { it.size } + sending.notes.sumOf { it.body.length.toLong() + it.title.length }
        if (!sending.empty && (estimate > PACKAGE_LIMIT || !fitsFrames(estimate.coerceAtLeast(1)))) {
            step = tooBig
            return
        }
        // Одно потерянное вложение не держит остальное. После прикидки: чтобы узнать, его надо прочесть.
        val plan = withContext(Dispatchers.IO) { sending.withoutLost { vault?.attachmentReads(it) == true } }
        val blob = withContext(Dispatchers.IO) {
            try {
                // Точно — по собранному: больше [PACKAGE_LIMIT] получатель не развернёт и скажет «Коды не сошлись».
                packageOf(plan.notes, device, plan.files.map { it.name }) { name ->
                    vault?.openAttachment(name)?.use { it.readBytes() } ?: error("вложение $name пропало")
                }.takeIf { it.size <= PACKAGE_LIMIT }?.let { sealPackage(it, key) }
            } catch (_: OutOfMemoryError) {
                null
            }
        }
        // Больше 65 535 кадров номер кадра не вмещает: говорим, что не уйдёт, а не падаем.
        if (blob == null || !plan.empty && !fitsFrames(blob)) {
            step = tooBig
            return
        }
        step = Step.Ready(plan, if (plan.empty) null else FrameStream(blob), blob.size)
    }

    fun onManifest(frames: ByteArray) = scope.launch {
        try {
            prepare(frames)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Вложение стёрли или заменили, пока пакет собирался: ничего не ушло, проход надо повторить.
            step = Step.Done(resources.getString(R.string.sync_broken), ok = false)
        }
    }

    /** Пакет собран: расшифровать, сверить хэши заметок и вложений, показать план миграции. */
    fun onPayload(blob: ByteArray, key: KeyPair) = scope.launch {
        val received = withContext(Dispatchers.Default) {
            // Пакет с телефона побольше сюда может и не поместиться: это отказ, а не падение.
            runCatching {
                openPackage(blob, key)?.let { readPackage(it) }
                    ?.takeIf { it.payload.version != SYNC_VERSION || verifyPackage(it) }
            }.getOrNull()
        }
        step = when {
            received == null -> Step.Done(resources.getString(R.string.sync_broken), ok = false)
            received.payload.version != SYNC_VERSION -> otherVersion(received.payload.version)
            else -> Step.Review(received)
        }
    }

    /** [plan] — тот, что человек видел: заметку, изменившуюся с тех пор, приёмка не тронет и назовёт в отчёте. */
    fun apply(received: SyncPackage, plan: ApplyPlan) = scope.launch {
        // До первой приостановки: второе касание «Применить» записало бы всё ещё раз.
        step = Step.Busy
        // Что приёмка не взяла (строка, которой план не видел, чужое вложение), в отчёте — «Останутся как есть».
        val skipped = HashSet<String>()
        val ok = vm.applySync(plan, received, skipped)
        fun taken(list: List<Note>) = list.count { it.id !in skipped }
        val report = resources.getString(
            R.string.sync_done, taken(plan.added), taken(plan.updated), taken(plan.copies),
            plan.kept + plan.same + skipped.size,
        ) + if (plan.changes > 0) "" else "\n${resources.getString(R.string.sync_attachments)}: ${received.files.size}"
        val verdict = resources.getString(if (ok) R.string.sync_hash_ok else R.string.sync_hash_failed)
        step = Step.Done("$report\n\n$verdict", ok)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .navigationBarsPadding(),
    ) {
        ScreenBar(stringResource(R.string.sync), onBack, Modifier.statusBarsPadding())

        BoxWithConstraints {
            // Код и видоискатель — не выше окна: видный по частям, код не прочитать. 40dp — поля самого кода.
            val side = (maxHeight - 40.dp).coerceAtLeast(0.dp)
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                when (val current = step) {
                    Step.Role -> RoleStep(onSend = { withCamera { step = Step.Read } }, onReceive = { offer() })

                    Step.Busy -> Spinner()

                    is Step.Offer -> {
                        Title(stringResource(R.string.sync_offer_title))
                        Hint(stringResource(R.string.sync_offer_desc))
                        QrFrames(activity, current.frames, side) { index ->
                            stringResource(R.string.sync_showing, index + 1, current.frames.total)
                        }
                        Action(stringResource(R.string.sync_ready_to_read)) {
                            withCamera { step = Step.Receive(current.key) }
                        }
                    }

                    is Step.Receive -> {
                        val collector = remember(current) { FrameCollector() }
                        var received by remember(current) { mutableStateOf(0 to 0) }
                        Title(stringResource(R.string.sync_read_payload))
                        Scanner(side) { raw ->
                            val frame = parseFrame(raw) ?: return@Scanner
                            collector.accept(frame)
                            received = collector.received to collector.total
                            // Камера продолжает слать кадры и после последнего: разбираем пакет один раз.
                            if (step === current) collector.blob()?.let { blob ->
                                step = Step.Busy
                                onPayload(blob, current.key)
                            }
                        }
                        Progress(received.first, received.second)
                    }

                    Step.Read -> {
                        val collector = remember { FrameCollector() }
                        var received by remember { mutableStateOf(0 to 0) }
                        Title(stringResource(R.string.sync_read_manifest))
                        Scanner(side) { raw ->
                            val frame = parseFrame(raw) ?: return@Scanner
                            collector.accept(frame)
                            received = collector.received to collector.total
                            if (step === current) collector.blob()?.let { blob ->
                                step = Step.Busy
                                onManifest(blob)
                            }
                        }
                        Progress(received.first, received.second)
                    }

                    is Step.Ready -> SendPlanStep(current) {
                        current.frames?.let { step = Step.Show(it) }
                    }

                    is Step.Show -> {
                        Title(stringResource(R.string.sync_showing_title))
                        Hint(stringResource(R.string.sync_showing_hint))
                        QrFrames(activity, current.frames, side) { index ->
                            stringResource(R.string.sync_showing, index + 1, current.frames.total)
                        }
                        Action(stringResource(R.string.done), onClick = onBack)
                    }

                    is Step.Review -> ReviewStep(
                        // Хэши всех присланных и своих заметок — не на главном потоке. До ответа — прежний счёт, но без «Применить».
                        planned = produceState<Pair<MergeMode, ApplyPlan>?>(null, current, mode, notes) {
                            val mine = mine()
                            value = mode to withContext(Dispatchers.Default) { planApply(mine, current.received.payload, mode, copyTitle) }
                        }.value,
                        from = current.received.payload.device.take(NAME_MAX),
                        attachments = current.received.files.size,
                        restores = produceState(false, current) {
                            // Присланное возвращает вложение, чьи блоки здесь потеряны, — и когда заметки совпали все.
                            value = withContext(Dispatchers.IO) {
                                // Хранилище заперли посреди чтения — ответ уже никому не нужен, а экран не роняем.
                                runCatching { current.received.files.keys.any { Vault.current?.attachmentReads(it) == false } }.getOrDefault(false)
                            }
                        }.value,
                        mode = mode,
                        onMode = { mode = it },
                        onApply = { plan -> apply(current.received, plan) },
                    )

                    is Step.Done -> {
                        Title(stringResource(if (current.ok) R.string.sync_done_title else R.string.sync_failed_title))
                        Text(
                            current.text,
                            color = if (current.ok) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                            fontSize = 14.sp,
                            modifier = Modifier.padding(top = 8.dp).liveStatus(),
                        )
                        Hint(stringResource(R.string.sync_reverse))
                        Action(stringResource(R.string.done), onClick = onBack)
                    }
                }
            }
        }
    }

    if (disclose) {
        PermissionDisclosure(
            icon = R.drawable.ic_photo,
            title = stringResource(R.string.camera_needed),
            message = stringResource(R.string.disclose_camera_qr),
            onDismiss = { disclose = false; pending = null },
        ) {
            disclose = false
            vm.awaitingResult = true
            askCamera.launch(Manifest.permission.CAMERA)
        }
    }

    if (cameraDenied) {
        AppDialog(
            onDismissRequest = { cameraDenied = false },
            title = { Text(stringResource(R.string.camera_needed)) },
            text = { Text(stringResource(R.string.camera_needed_msg)) },
            confirmButton = {
                TextButton(onClick = {
                    cameraDenied = false
                    // Без awaitingResult: уход к чужому приложению запирает защищённую заметку.
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            )
                        )
                    }
                }) { Text(stringResource(R.string.settings)) }
            },
            dismissButton = {
                TextButton(onClick = { cameraDenied = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun RoleStep(onSend: () -> Unit, onReceive: () -> Unit) {
    Hint(stringResource(R.string.sync_qr_desc))
    Spacer(Modifier.height(12.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface),
    ) {
        RoleRow(stringResource(R.string.sync_send), stringResource(R.string.sync_send_desc), onSend)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        RoleRow(stringResource(R.string.sync_receive), stringResource(R.string.sync_receive_desc), onReceive)
    }
    Hint(stringResource(R.string.sync_no_delete))
}

@Composable
private fun RoleRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(16.dp),
    ) {
        Text(title, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
        Text(
            subtitle,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** Что уйдёт с этого телефона. Числа считает [planSend], здесь их только показывают. */
@Composable
private fun SendPlanStep(ready: Step.Ready, onShow: () -> Unit) {
    val context = LocalContext.current
    Title(stringResource(R.string.sync_plan_send_title))
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(16.dp),
    ) {
        PlanRow(stringResource(R.string.sync_will_send), ready.plan.notes.size)
        PlanRow(stringResource(R.string.sync_new), ready.plan.fresh)
        PlanRow(stringResource(R.string.sync_newer), ready.plan.newer)
        PlanRow(stringResource(R.string.sync_older), ready.plan.older)
        PlanRow(stringResource(R.string.sync_same), ready.plan.same)
        PlanRow(stringResource(R.string.sync_attachments), ready.plan.files.size)
    }
    leftOut(LocalResources.current, ready.plan.lost, ready.plan.notes)?.let { Hint(it) }
    val frames = ready.frames
    if (frames == null) {
        Hint(stringResource(R.string.sync_nothing_to_send))
        return
    }
    Hint(
        stringResource(
            R.string.sync_size,
            ready.bytes.toLong().asSize(context),
            frames.total,
            frames.total * QR_FRAME_MS / 1000,
        )
    )
    if (ready.plan.later > 0) Hint(stringResource(R.string.sync_files_later, ready.plan.later))
    Action(stringResource(R.string.sync_show_code), onClick = onShow)
}

/** Что изменится в базе этого телефона. Ровно этот же план потом и пишется. */
@Composable
private fun ReviewStep(
    planned: Pair<MergeMode, ApplyPlan>?,
    from: String,
    attachments: Int,
    restores: Boolean,
    mode: MergeMode,
    onMode: (MergeMode) -> Unit,
    onApply: (ApplyPlan) -> Unit,
) {
    Title(stringResource(R.string.sync_plan_title))
    if (from.isNotBlank()) Hint(stringResource(R.string.sync_from, from))
    val (counted, plan) = planned ?: return Spinner()
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(16.dp),
    ) {
        PlanRow(stringResource(R.string.sync_added), plan.added.size)
        PlanRow(stringResource(R.string.sync_overwritten), plan.updated.size)
        // Из перезаписанных — то, что не должно пройти под общим «перезаписано»: присланная версия
        // ставит, снимает или меняет защиту.
        if (plan.protection > 0) PlanRow(stringResource(R.string.sync_will_reprotect), plan.protection)
        PlanRow(stringResource(R.string.sync_copies), plan.copies.size)
        PlanRow(stringResource(R.string.sync_kept), plan.kept)
        PlanRow(stringResource(R.string.sync_same), plan.same)
        PlanRow(stringResource(R.string.sync_attachments), attachments)
    }

    Text(
        stringResource(R.string.sync_mode),
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp).headingText(),
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            .selectableGroup(),
    ) {
        ModeRow(stringResource(R.string.sync_mode_newer), mode == MergeMode.NEWER) { onMode(MergeMode.NEWER) }
        ModeRow(stringResource(R.string.sync_mode_both), mode == MergeMode.BOTH) { onMode(MergeMode.BOTH) }
        ModeRow(stringResource(R.string.sync_mode_incoming), mode == MergeMode.INCOMING) { onMode(MergeMode.INCOMING) }
    }
    Action(stringResource(R.string.sync_apply), enabled = counted == mode && (plan.changes > 0 || restores), onClick = { onApply(plan) })
}

@Composable
private fun ModeRow(title: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(
            title,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

@Composable
private fun PlanRow(title: String, count: Int) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            count.toString(),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Заголовок шага. Шаг сменяется по нажатию или по прочитанному коду — живой узел говорит, что теперь делать. */
@Composable
private fun Title(text: String) {
    Text(
        text,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.padding(top = 12.dp).headingText().liveStatus(),
    )
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun Action(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().padding(top = 20.dp).heightIn(min = BUTTON_HEIGHT),
    ) { Text(text) }
}

@Composable
private fun Spinner(label: String? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        if (label != null) {
            Text(
                label,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}

@Composable
private fun Progress(received: Int, total: Int) {
    if (total == 0) {
        Spinner(stringResource(R.string.sync_searching))
        return
    }
    // Телефон держат камерой к чужому экрану, на свой не глядя: сколько принято, TalkBack говорит сам. Кадры идут по
    // пять в секунду — вслух только каждые 10 %, а не каждый кадр.
    val tenth = received * 10 / total != (received - 1) * 10 / total
    Text(
        stringResource(R.string.sync_scanned, received, total),
        fontSize = 14.sp,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(top = 16.dp).then(if (tenth) Modifier.liveStatus() else Modifier),
    )
    LinearProgressIndicator(
        progress = { received.toFloat() / total },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
}

/**
 * Кадры по кругу. Кодируются на лету: 800 байт превращаются в QR за считанные миллисекунды,
 * а держать в памяти сотню готовых картинок незачем.
 */
@Composable
private fun QrFrames(activity: Activity, frames: FrameStream, side: Dp, label: @Composable (Int) -> String) {
    var shown by remember(frames) { mutableStateOf<Pair<Int, ImageBitmap>?>(null) }
    LaunchedEffect(frames) {
        var index = 0
        while (true) {
            val image = withContext(Dispatchers.Default) { qrMatrix(frames.frame(index)).toImageBitmap() }
            shown = index to image
            delay(QR_FRAME_MS)
            index = (index + 1) % frames.total
        }
    }
    // Экран — это передатчик: пусть светит на полную и не гаснет посреди передачи.
    DisposableEffect(activity) {
        val window = activity.window
        val previous = window.attributes.screenBrightness
        window.attributes = window.attributes.apply { screenBrightness = 1f }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window.attributes = window.attributes.apply { screenBrightness = previous }
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
            .clip(RoundedCornerShape(16.dp))
            // Белое поле вокруг кода нужно сканеру, поэтому оно белое и в тёмной теме.
            .background(Color.White)
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        val image = shown?.second
        if (image == null) {
            Spacer(Modifier.widthIn(max = side).aspectRatio(1f))
        } else {
            Image(
                bitmap = image,
                contentDescription = stringResource(R.string.sync_qr_image),
                modifier = Modifier.widthIn(max = side).aspectRatio(1f),
                contentScale = ContentScale.FillWidth,
                // Модуль кода не должен размываться при растягивании — только резкие квадраты.
                filterQuality = FilterQuality.None,
            )
        }
    }
    Text(
        label(shown?.first ?: 0),
        fontSize = 14.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        textAlign = TextAlign.Center,
    )
}

/** Видоискатель. Каждый распознанный кадр уходит в [onFrame] уже в главном потоке. */
@Composable
private fun Scanner(side: Dp, onFrame: (ByteArray) -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    // Отпускаем только своё: провайдер один на процесс, и в другом окне камера могла уже понадобиться.
    val release = remember { AtomicReference<() -> Unit>() }
    val gone = remember { AtomicBoolean(false) }
    val handler = rememberUpdatedState(onFrame)
    val viewfinder = stringResource(R.string.sync_camera_view)
    // Приём длится минутами, и к телефону никто не прикасается: погасший экран запер бы хранилище и начал всё сначала.
    KeepScreenOn()
    AndroidView(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
            .wrapContentWidth()
            .widthIn(max = side)
            .aspectRatio(1f)
            .clip(RoundedCornerShape(16.dp))
            .semantics { contentDescription = viewfinder },
        factory = { context ->
            val view = PreviewView(context)
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener({
                val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
                // Экран могли закрыть, пока камера поднималась: тогда и она, и анализатор
                // с видоискателем остались бы жить до конца жизни activity.
                if (gone.get()) return@addListener
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    // Разрешение по умолчанию (640x480) слишком грубое: модуль плотного кода
                    // размазывается меньше чем в пиксель и не читается. 1920x1080 даёт около
                    // семи пикселей на модуль — с запасом на дрожание рук и автофокус.
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER)
                            )
                            .build()
                    )
                    .build()
                val reader = QRCodeReader()
                // Яркость кадра 1920x1080 — это два мегабайта. Свой массив на каждый кадр при
                // тридцати кадрах в секунду давал бы под шестьдесят мегабайт мусора в секунду,
                // поэтому буфер один на весь сеанс: кадры разбирает один и тот же поток.
                var luma = ByteArray(0)
                analysis.setAnalyzer(executor) { image ->
                    val pixels = image.width * image.height
                    if (luma.size != pixels) luma = ByteArray(pixels)
                    val bytes = decodeQr(BinaryBitmap(HybridBinarizer(image.luminance(luma))), reader)
                    image.close()
                    if (bytes != null) view.post { handler.value(bytes) }
                }
                release.set { provider.unbind(preview, analysis) }
                runCatching {
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                }
            }, ContextCompat.getMainExecutor(context))
            view
        },
    )
    DisposableEffect(Unit) {
        onDispose {
            gone.set(true)
            release.get()?.invoke()
            executor.shutdown()
        }
    }
}

/**
 * Яркостный слой кадра камеры. Читается только он: цвет для QR не нужен, а плоскость Y
 * приходит от камеры уже готовой.
 *
 * Отдельно от [ImageProxy] — чтобы разбор строк проверялся юнит-тестом, без камеры.
 */
internal fun lumaBytes(
    buffer: ByteBuffer,
    rowStride: Int,
    pixelStride: Int,
    width: Int,
    height: Int,
    out: ByteArray = ByteArray(width * height),
): ByteArray {
    require(out.size == width * height) { "буфер ${out.size} под кадр ${width}x$height" }
    if (pixelStride == 1 && rowStride == width) {
        val read = minOf(out.size, buffer.remaining())
        buffer.get(out, 0, read)
        // Кадр пришёл короче обещанного: хвост зануляем, иначе в нём остался бы прошлый кадр.
        if (read < out.size) out.fill(0, read)
        return out
    }
    // Некоторые камеры дополняют строки до кратной длины — их надо пересобрать вплотную.
    val row = ByteArray(rowStride)
    for (y in 0 until height) {
        val length = minOf(row.size, buffer.remaining())
        if (length == 0) {
            out.fill(0, y * width)
            break
        }
        buffer.get(row, 0, length)
        for (x in 0 until width) out[y * width + x] = row[x * pixelStride]
    }
    return out
}

private fun ImageProxy.luminance(out: ByteArray): PlanarYUVLuminanceSource {
    val plane = planes[0]
    val luma = lumaBytes(plane.buffer, plane.rowStride, plane.pixelStride, width, height, out)
    return PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
}

private fun BitMatrix.toImageBitmap(): ImageBitmap {
    val pixels = IntArray(width * height)
    for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) pixels[row + x] = if (get(x, y)) AndroidColor.BLACK else AndroidColor.WHITE
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
}

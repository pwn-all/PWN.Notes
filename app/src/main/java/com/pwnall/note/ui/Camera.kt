package com.pwnall.note.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pwnall.note.R
import com.pwnall.note.EphemeralFile
import com.pwnall.note.withOrientation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Включённая вспышка — жёлтая, как у системной камеры. */
private val FLASH_ON = Color(0xFFFFD54F)

/**
 * JPEG кадра — в [target], с поворотом кадра в EXIF. Кадр не JPEG — сбой: перекодировать его здесь нечем. Окно закрыли,
 * пока кадр шёл, — [target] уже закрыт и запись бросает: снимок никуда не ложится.
 */
private fun save(image: ImageProxy, target: EphemeralFile) {
    check(image.format == ImageFormat.JPEG)
    val buffer = image.planes[0].buffer.duplicate().apply { rewind() }
    val raw = ByteArray(buffer.remaining()).also { buffer.get(it) }
    val jpeg = withOrientation(raw, image.imageInfo.rotationDegrees)
    // Не JPEG по байтам — тот же массив обратно: такой кадр не снимок.
    check(jpeg !== raw)
    // shortcut: открытые байты кадра живут в куче до сборщика — затираем, что держим здесь; копии CameraX и
    // промежуточный буфер [withOrientation] — нет: снимок из кучи это всё равно не уберёт, его читает и importImage.
    raw.fill(0)
    try {
        target.outputStream().write(jpeg)
    } finally {
        jpeg.fill(0)
    }
}

/**
 * Снимок для защищённой заметки своей камерой, а не чужим приложением по ACTION_IMAGE_CAPTURE.
 * Там полный кадр получал тот, кто откликнулся на интент, — на Android 8–10 это могло быть
 * установленное человеком приложение, которое оставит себе копию или подсунет другую картинку.
 * Здесь кадр CameraX отдаёт в память, и он ложится в [target] JPEG-ом — ни открытой копии, ни
 * временного файла: поворот — в EXIF ([withOrientation]), геометки нет.
 *
 * Разрешение на камеру спрашивает вызывающий, как и перед обычным снимком; без него окно
 * сразу закрывается. [onDone] зовётся один раз: true — снимок в [target], false — отмена
 * или сбой, и файла нет. Окно убрали раньше ответа — [onDone] не зовётся, [target] закрывается здесь.
 */
@Composable
fun InAppCamera(target: EphemeralFile, onDone: (saved: Boolean) -> Unit) {
    val context = LocalContext.current
    val done by rememberUpdatedState(onDone)
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
        LaunchedEffect(Unit) {
            target.truncate()
            done(false)
        }
        return
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val capture = remember { ImageCapture.Builder().build() }
    val preview = remember { Preview.Builder().build() }
    val bound = remember { AtomicReference<ProcessCameraProvider?>() }
    val gone = remember { AtomicBoolean(false) }
    val answered = remember { AtomicBoolean(false) }
    val handed = remember { AtomicBoolean(false) }
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var hasFlash by remember { mutableStateOf(false) }
    var flash by remember { mutableStateOf(false) }

    // Ответ один. Снимок, записанный после него или после закрытия окна, никому не нужен —
    // открытой копии того, что уходит в защищённую заметку, лежать незачем.
    fun finish(saved: Boolean) {
        val first = !gone.get() && answered.compareAndSet(false, true)
        if (first && saved) handed.set(true)
        // Отданный снимок уже у вызывающего: поздняя отмена или ошибка его не трогает.
        if (!handed.get()) target.truncate()
        if (first) done(saved)
    }

    fun shoot() {
        busy = true
        capture.flashMode = if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        val main = ContextCompat.getMainExecutor(context)
        capture.takePicture(
            // В память, а не в поток: «в поток» CameraX сначала пишет кадр открытым временным файлом в кэш — чтобы
            // поправить в нём EXIF — и лишь потом копирует. Отсюда JPEG сразу уходит в зашифрованный [target]. Не на
            // главном потоке: кадр — это мегабайты, и шифрование их заметно.
            Dispatchers.IO.asExecutor(),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val saved = runCatching { image.use { save(it, target) } }.isSuccess
                    main.execute { finish(saved) }
                }

                override fun onError(exception: ImageCaptureException) = main.execute { finish(false) }
            },
        )
    }

    // Поворот — по тому, как держат телефон, а не по экрану: с выключенным автоповоротом экран
    // остаётся портретным, и снятое боком легло бы в заметку на боку.
    DisposableEffect(capture) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == OrientationEventListener.ORIENTATION_UNKNOWN) return
                capture.targetRotation = when (orientation) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
            }
        }
        listener.enable()
        onDispose {
            listener.disable()
            gone.set(true)
            bound.get()?.unbind(preview, capture)
            // Окно убрали, не дождавшись ответа, — например, заметка закрылась при уходе в фон. Ответа
            // уже не будет, и закрыть файл, кроме нас, некому; поздний колбэк CameraX закрытому не страшен.
            if (answered.compareAndSet(false, true)) target.close()
        }
    }

    Dialog(
        onDismissRequest = { finish(false) },
        // Во весь экран и под FLAG_SECURE: в видоискателе то, что ляжет в защищённую заметку.
        properties = DialogProperties(
            securePolicy = SecureFlagPolicy.SecureOn,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val shutter = stringResource(R.string.take_photo)
        // Окно собрано руками: без paneTitle TalkBack не скажет, что открылась камера.
        Box(Modifier.fillMaxSize().background(Color.Black).semantics { paneTitle = shutter }) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    val view = PreviewView(viewContext).apply {
                        // TextureView: кадр рисуется в самом окне диалога, а не отдельным слоем под ним.
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        // Видно ровно то, что попадёт в снимок, без обрезки по краям экрана.
                        scaleType = PreviewView.ScaleType.FIT_CENTER
                    }
                    val future = ProcessCameraProvider.getInstance(viewContext)
                    future.addListener({
                        val provider = runCatching { future.get() }.getOrNull() ?: return@addListener finish(false)
                        // Окно могли закрыть, пока камера поднималась, — как и у сканера QR: своего ещё нет, чужое не трогаем.
                        if (gone.get()) return@addListener
                        bound.set(provider)
                        preview.surfaceProvider = view.surfaceProvider
                        // У части планшетов задней камеры нет — тогда снимает передняя.
                        val camera = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA)
                            .firstNotNullOfOrNull { selector ->
                                runCatching {
                                    provider.unbindAll()
                                    provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                                }.getOrNull()
                            } ?: return@addListener finish(false)
                        hasFlash = camera.cameraInfo.hasFlashUnit()
                        ready = true
                    }, ContextCompat.getMainExecutor(viewContext))
                    view
                },
            )
            IconButton(
                onClick = { finish(false) },
                modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(8.dp),
            ) {
                Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back), tint = Color.White)
            }
            if (hasFlash) {
                IconToggleButton(
                    checked = flash,
                    onCheckedChange = { flash = it },
                    modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_flash),
                        stringResource(R.string.camera_flash),
                        tint = if (flash) FLASH_ON else Color.White.copy(alpha = 0.6f),
                    )
                }
            }
            // Пока камера не поднялась, снимать нечем: нажатие вернуло бы ошибку и закрыло окно.
            val enabled = ready && !busy
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .safeDrawingPadding()
                    .padding(bottom = 24.dp)
                    .size(76.dp)
                    .clip(CircleShape)
                    .border(4.dp, Color.White, CircleShape)
                    .clickable(enabled = enabled, role = Role.Button) { shoot() }
                    .semantics { contentDescription = shutter }
                    .padding(10.dp)
                    .background(Color.White.copy(alpha = if (enabled) 1f else 0.4f), CircleShape),
            )
        }
    }
}

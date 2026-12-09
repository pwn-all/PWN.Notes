package com.pwnall.note

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.sign

/**
 * Снимки экранов для промо-картинок Google Play. Генератор, а не проверка: запускается только с
 * `-e promo true` сборщиком промо-картинок, который перед этим кладёт в [INPUT] переведённую заметку
 * (notes.zip) и extra.json, а после забирает снимки из `files/promo-out`. Язык приложения он ставит
 * сам — тест снимает то, что видит.
 */
@RunWith(AndroidJUnit4::class)
class PromoScreenshots {
    private companion object {
        const val INPUT = "/data/local/tmp/promo-in"
    }


    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val output = File(context.getExternalFilesDir(null), "promo-out").apply {
        deleteRecursively()
        mkdirs()
    }
    private val px = context.resources.displayMetrics.density

    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun onlyOnDemand() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("promo") == "true")
    }

    private fun text(id: Int) = context.getString(id)

    /** Вывод читаем и тогда, когда он не нужен: так дожидаемся конца команды. */
    private fun sh(command: String): ByteArray =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes() }

    /** Вход кладёт make.py через adb, а читать чужие файлы на /sdcard приложению нельзя — читает shell. */
    private fun input(name: String) = sh("cat $INPUT/$name")

    /**
     * Строка состояния как на живом телефоне: вырез под камеру (без него эмулятор жмёт её в
     * тонкую полоску), ровные часы, полная батарея, без уведомлений.
     */
    private fun statusBar() {
        sh("cmd overlay enable-exclusive --category com.android.internal.display.cutout.emulation.hole")
        sh("settings put global sysui_demo_allowed 1")
        listOf(
            "enter", "clock -e hhmm 0941", "battery -e level 100 -e plugged false",
            "network -e wifi show -e level 4 -e fully true", "network -e mobile hide", "notifications -e visible false",
        ).forEach { sh("am broadcast -a com.android.systemui.demo -e command $it") }
    }

    private fun launch() {
        statusBar()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForIdle()
        Thread.sleep(800)
    }

    /**
     * [idle] = false — для кадров с бесконечной анимацией (кружок ожидания, палки диктовки):
     * их compose не дождётся никогда, поэтому часы теста просто двигаем вперёд.
     */
    private fun shoot(name: String, idle: Boolean = true) {
        if (idle) compose.waitForIdle() else compose.mainClock.advanceTimeBy(700)
        scenario.onActivity {
            WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.ime())
        }
        Thread.sleep(900) // уход клавиатуры и анимации входа
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        FileOutputStream(File(output, "$name.png")).use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    /** Настоящая кнопка «назад»: шторку и диалог она закрывает, а не уводит мимо них из activity. */
    private fun back() {
        sh("input keyevent KEYCODE_BACK")
        compose.waitForIdle()
        Thread.sleep(400)
    }

    /**
     * Прокрутка заметки пальцем: ни ScrollBy, ни жест из compose-теста тело заметки не двигают.
     * Палец держим на месте перед отпусканием — иначе прокрутка улетит по инерции.
     */
    private fun scrollBy(dp: Float) {
        var left = dp * px
        while (abs(left) > 1f) {
            // Выше клавиатуры: если она открыта, жест по ней набирает слово, а не крутит.
            val step = left.coerceIn(-800f, 800f)
            val from = if (step > 0) 1150f else 350f
            val to = from - step - sign(step) * slop
            sh("input motionevent DOWN 540 ${from.toInt()}")
            for (i in 1..4) sh("input motionevent MOVE 540 ${(from + (to - from) * i / 4).toInt()}")
            Thread.sleep(300)
            sh("input motionevent MOVE 540 ${to.toInt()}")
            sh("input motionevent UP 540 ${to.toInt()}")
            left -= step
        }
        compose.waitForIdle()
        Thread.sleep(300)
    }

    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    /** Верх элемента с подписью [label] на экране — по дереву доступности, оно не отстаёт от жестов. */
    private fun topOf(label: String): Int? {
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? = when {
            node == null -> null
            node.contentDescription?.toString() == label -> node
            else -> (0 until node.childCount).firstNotNullOfOrNull { find(node.getChild(it)) }
        }
        return find(instrumentation.uiAutomation.rootInActiveWindow)?.let { Rect().also(it::getBoundsInScreen).top }
    }

    /** Ставит кнопку проигрывания записи на [top] dp от верха экрана. Ниже экрана её не видно — листаем. */
    private fun audioAt(top: Float) {
        var fixes = 0
        repeat(8) {
            val y = topOf(text(R.string.play))
            if (y == null) return@repeat scrollBy(300f)
            if (abs(y / px - top) < 4 || fixes++ == 2) return
            scrollBy(y / px - top)
        }
    }

    private fun openNote(title: String) {
        compose.onNodeWithContentDescription(title, substring = true).performClick()
        compose.waitForIdle()
        Thread.sleep(600)
    }

    private fun noteMenu(item: Int) {
        // «Меню» ещё и у записи, и у картинок — нужна ручка под заголовком, она во всю ширину.
        val handle = compose.onAllNodesWithContentDescription(text(R.string.menu)).fetchSemanticsNodes()
            .maxBy { it.boundsInRoot.width }
        compose.onNode(SemanticsMatcher("handle") { it.id == handle.id }).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(item)).performClick()
        compose.waitForIdle()
    }

    @Test
    fun promo() = try {
        shootAll()
    } catch (e: Throwable) {
        shoot("fail", idle = false)
        throw e
    }

    private fun shootAll() {
        val extra = JSONObject(input("extra.json").decodeToString())
        val title = extra.getString("title")
        val prefs = Prefs(context)
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit().clear().commit()
        // Эмулятор без блокировки экрана: предупреждение о нём витрине не нужно.
        prefs.deviceWarningSeen = true
        runBlocking { Db.get(context).clearAllTables() }
        Vault.current!!.let { it.deleteAttachments(it.attachmentNames()) }

        // 1 — приветствие в светлой и тёмной теме.
        sh("cmd uimode night yes")
        launch()
        shoot("1-dark")
        scenario.close()
        sh("cmd uimode night no")
        launch()
        shoot("1-light")

        // 2 — пустой список, 3 — выбор новой заметки.
        compose.onNodeWithText(text(R.string.start_button)).performClick()
        shoot("2")
        compose.onNodeWithContentDescription(text(R.string.new_note)).performClick()
        shoot("3")
        back()

        // Заметка — тем же путём, что восстановление из копии.
        runBlocking { importBackup(context, input("notes.zip").inputStream(), null) }
        val id = runBlocking { Db.get(context).notes().allIds().single() }
        compose.waitForIdle()

        // 4 — форматирование, 5 — вложения.
        openNote(title)
        shoot("4")
        audioAt(200f)
        shoot("5")
        back()

        // 7 — расшифровка записи: та же заметка, у записи появился текст.
        runBlocking {
            val dao = Db.get(context).notes()
            val note = dao.byId(id)!!
            val blocks = decodeBlocks(note.body).map {
                if (it.type == BlockType.AUDIO) {
                    it.copy(transcript = extra.getString("transcript"), transcriptLanguage = extra.getString("language"))
                } else it
            }
            dao.put(note.copy(body = blocks.encode()))
            // 8 — история: черновик минуту назад и набросок вчера.
            val draft = extra.getString("draft")
            val revisions = Db.get(context).revisions()
            val now = System.currentTimeMillis()
            revisions.put(Revision(noteId = id, title = title, body = decodeBlocks(draft).take(8).encode(), at = now - 26 * 3_600_000L))
            revisions.put(Revision(noteId = id, title = title, body = draft, at = now - 3 * 3_600_000L))
            revisions.put(Revision(noteId = id, title = title, body = draft, at = now - 60_000L))
        }
        openNote(title)
        audioAt(200f)
        shoot("7")

        noteMenu(R.string.history)
        shoot("8-list")
        compose.onAllNodes(hasAnyAncestor(isDialog()) and hasClickAction() and hasText(title))[1].performClick()
        shoot("8")
        back() // диалог истории закрывается целиком, и из отличия тоже

        // 6 — диктовка поддельным движком: сначала «подключается», потом слышит и пишет.
        val engine = ComponentName(context, PromoRecognizer::class.java)
        context.packageManager.setComponentEnabledSetting(
            engine, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP,
        )
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        prefs.recognizer = engine.flattenToString()
        PromoRecognizer.ready = false
        PromoRecognizer.text = extra.getString("dictation")
        scrollBy(1_500f)
        noteMenu(R.string.dictate)
        Thread.sleep(500)
        shoot("6-connecting", idle = false)
        PromoRecognizer.ready = true
        // Палки сдвигаются по часам теста, а громкость приходит по настоящим — двигаем их вместе.
        repeat(80) {
            Thread.sleep(60)
            compose.mainClock.advanceTimeBy(60)
        }
        shoot("6-listening", idle = false)

        context.packageManager.setComponentEnabledSetting(
            engine, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP,
        )
        scenario.close()
    }
}

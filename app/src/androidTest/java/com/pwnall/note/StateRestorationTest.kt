package com.pwnall.note

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.RichEditText
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import javax.crypto.SecretKey
import kotlin.concurrent.thread

/**
 * Пересоздание окна и уход в фон: набранное доходит до базы, стопка экранов и фильтр живут
 * во вьюмодели, а ключи открытых защищённых заметок и показ скрытых фон не переживают.
 */
@RunWith(AndroidJUnit4::class)
class StateRestorationTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val db = Db.get(context)
    private lateinit var scenario: ActivityScenario<MainActivity>

    /** Команды, возвращающие настройки устройства, которые поменял тест. */
    private val restore = mutableListOf<String>()

    private fun text(id: Int) = context.getString(id)

    @Before
    fun startClean() {
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit {
            clear()
            putBoolean("onboarded", true)
        }
        runBlocking { db.clearAllTables() }
        File(context.filesDir, "media").deleteRecursively()
    }

    @After
    fun cleanup() {
        if (::scenario.isInitialized) scenario.close()
        // Тёмная тема и крупный шрифт на всё устройство встретили бы следующий класс.
        restore.forEach { sh(it) }
        runBlocking { db.clearAllTables() }
    }

    // ------------------------------------------------------------------ помощники

    private fun sh(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes().decodeToString().trim() }

    private fun described(id: Int) = hasContentDescription(text(id))

    private fun card(title: String) = hasContentDescription(title, substring = true)

    private fun has(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { has(matcher) }

    private fun awaitGone(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { !has(matcher) }

    /** Первый кадр ждёт настроек и переноса данных — простоя Compose для этого мало. */
    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(described(R.string.new_note))
    }

    private fun <T> read(block: (MainActivity) -> T): T {
        val out = mutableListOf<T>()
        scenario.onActivity { out += block(it) }
        return out.single()
    }

    /** Та же вьюмодель, что у `viewModel()` в MainActivity: ключ по умолчанию один. */
    private fun vm(): NotesVm = read { ViewModelProvider(it)[Vault.current!!.id, NotesVm::class.java] }

    /** Поля текста заметки — обычные View, в дереве Compose их нет. */
    private fun fields(activity: MainActivity): List<RichEditText> {
        val found = mutableListOf<RichEditText>()
        fun walk(view: View) {
            if (view is RichEditText && view.isShown) found += view
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(activity.window.decorView)
        return found
    }

    private fun bodies(): List<String> = read { activity -> fields(activity).map { it.text.toString() } }

    /** Поля текста появляются вместе с загруженной заметкой — это и есть «редактор готов». */
    private fun awaitBody() = compose.waitUntil(15_000) { bodies().isNotEmpty() }

    private fun typeBody(value: String) = scenario.onActivity { fields(it).single().setText(value) }

    private fun titleField() = compose.onNodeWithContentDescription(text(R.string.note_title_field))

    private fun back() = compose.onNodeWithContentDescription(text(R.string.back)).performClick()

    private fun newPlainNote(title: String) {
        compose.onNodeWithContentDescription(text(R.string.new_note)).performClick()
        compose.onNodeWithText(text(R.string.plain_note)).performClick()
        // До загрузки набранный заголовок затёрся бы пустым заголовком из базы.
        awaitBody()
        titleField().performTextInput(title)
        // Кадр после набора. Тест вводит текст семантикой, мимо буфера клавиатуры; уход в фон до
        // перекомпоновки — и клавиатура завершает ввод на прежнем, пустом буфере: BasicTextField отдаёт
        // пустой заголовок, и следующее сохранение затирает уже записанный. Набор с клавиатуры такого не
        // делает — буфер у неё свой и свежий.
        compose.waitForIdle()
    }

    private fun stored(): List<Note> = runBlocking { db.notes().all().first() }

    private fun stored(id: String): Note = runBlocking { db.notes().byId(id)!! }

    private fun awaitStored(title: String) {
        try {
            compose.waitUntil(15_000) { stored().map { it.title } == listOf(title) }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Expected title=$title, stored=${stored().map { it.title }}, sameSession=${db === Vault.dbOrNull()}", failure)
        }
    }

    /** Защищённая заметка «Личное» с паролем 1234. Соль `1:…` — одна итерация: проверяется не PBKDF2. */
    private fun seedSecret(): Pair<Note, SecretKey> {
        val salt = "1:" + Crypto.newSalt().b64()
        val key = Crypto.noteKey("1234", salt)
        val note = Note(
            title = "Личное",
            encrypted = true,
            salt = salt,
            body = Crypto.encrypt(key, listOf(Block()).encode().toByteArray()).b64(),
        )
        runBlocking { db.notes().put(note) }
        return note to key
    }

    private fun unlock(title: String) {
        await(card(title))
        compose.onNode(card(title)).performClick()
        await(hasText(text(R.string.password)))
        compose.onNodeWithText(text(R.string.password)).performTextInput("1234")
        // Не касанием: кнопка едет вверх вместе с выезжающей клавиатурой, и касание мимо неё.
        compose.onNodeWithText(text(R.string.open_note_action)).performSemanticsAction(SemanticsActions.OnClick)
        awaitBody()
    }

    private fun toBackgroundAndBack() {
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
    }

    // ------------------------------------------------------------------ набранное доходит до базы

    /** Медленный диск: пока транзакция теста открыта [ms] мс, любая запись приложения ждёт. */
    private fun slowDisk(ms: Long): Thread {
        val held = CountDownLatch(1)
        return thread {
            db.runInTransaction(Runnable {
                held.countDown()
                Thread.sleep(ms) // сама медленная запись и есть проверяемое условие
            })
        }.also { held.await() }
    }

    /**
     * Пересоздание сохраняет набранное асинхронно, а новый редактор тут же читает заметку. Медленная
     * запись делает гонку неизбежной; на эмуляторе она случается и без неё.
     */
    @Test
    fun пересоздание_при_медленной_записи_не_теряет_заголовок() {
        launch()
        newPlainNote("Рецепт")

        val disk = slowDisk(3_000)
        try {
            // Раньше трёхсекундной паузы автосохранения: на диск текст уносит только уход с экрана.
            scenario.recreate()
            awaitBody()
            titleField().assert(hasText("Рецепт"))
        } finally {
            disk.join()
        }
        back()
        await(card("Рецепт"))
        assertEquals(listOf("Рецепт"), stored().map { it.title })
    }

    /** Уход сразу после набора: на диск текст уносит сам уход, а не пауза автосохранения. */
    private fun savedByLeaving(title: String, leave: () -> Unit) {
        launch()
        newPlainNote(title)

        val before = System.currentTimeMillis()
        leave()
        val after = System.currentTimeMillis()

        awaitStored(title)
        // Автосохранение записало бы заметку через три секунды после набора, то есть уже после ухода.
        val at = stored().single().updatedAt
        assertTrue("записано в $at, уход — $before..$after", at in before..after)
    }

    @Test
    fun уход_в_фон_сразу_после_набора_сохраняет_заголовок() {
        savedByLeaving("Черновик") { scenario.moveToState(Lifecycle.State.CREATED) }
        // Остановленное окно ActivityScenario закрывает лишь по таймауту в 45 секунд.
        scenario.moveToState(Lifecycle.State.RESUMED)
    }

    /** finish: хранилище вьюмоделей очищается, её scope отменяется — запись обязана успеть. */
    @Test
    fun закрытие_окна_сразу_после_набора_сохраняет_заголовок() = savedByLeaving("Финал") { scenario.close() }

    @Test
    fun пауза_в_наборе_сохраняет_заголовок_не_уходя_с_экрана() {
        launch()
        newPlainNote("Пауза")

        awaitStored("Пауза")
        assertTrue(has(described(R.string.bold)))
    }

    // ------------------------------------------------------------------ защищённые заметки

    /** Набранное в защищённой заметке ложится на диск только шифром, а ключ уходит вместе с редактором. */
    private fun typedSecretSurvives(leave: () -> Unit) {
        val (seeded, key) = seedSecret()
        launch()
        unlock("Личное")
        typeBody("secret body")

        leave()

        await(described(R.string.search_hint))
        assertFalse(has(described(R.string.bold)))
        compose.onNode(card(text(R.string.encrypted_content))).assertExists()
        compose.waitUntil(15_000) {
            Crypto.decrypt(key, stored(seeded.id).body.unb64())?.decodeToString().orEmpty().contains("secret body")
        }
        val note = stored(seeded.id)
        assertTrue(note.encrypted)
        assertFalse(note.body.startsWith("["))
        assertFalse(note.body.contains("secret body"))
        assertEquals("", note.preview)
        assertEquals("", note.plain)

        unlock("Личное")
        compose.waitUntil(15_000) { "secret body" in bodies() }
    }

    @Test
    fun пересоздание_окна_закрывает_защищённую_заметку_сохранив_текст_шифром() =
        typedSecretSurvives { scenario.recreate() }

    @Test
    fun уход_в_фон_закрывает_защищённую_заметку_сохранив_текст_шифром() = typedSecretSurvives {
        val before = vm().closings
        toBackgroundAndBack()
        // По этому счёту редактор, доживающий последний кадр, отказывает в выгрузке — и без замка тоже.
        assertTrue(vm().closings > before)
    }

    @Test
    fun ключ_переживает_поход_в_камеру_или_диалог_разрешения() {
        seedSecret()
        launch()
        unlock("Личное")
        val vm = vm()
        // Так помечает уход сам редактор, открывая камеру или системный запрос.
        scenario.onActivity { vm.awaitingResult = true }

        toBackgroundAndBack()

        assertTrue(has(described(R.string.bold)))
        assertFalse(has(described(R.string.search_hint)))
        assertEquals(0, vm.closings)
    }

    @Test
    fun открытая_заметка_переживает_уход_в_фон_и_пересоздание_окна() {
        runBlocking { db.notes().put(Note(title = "Открытая", body = listOf(Block(html = "текст")).encode())) }
        launch()
        await(card("Открытая"))
        compose.onNode(card("Открытая")).performClick()
        awaitBody()

        toBackgroundAndBack()
        assertTrue(has(described(R.string.bold)))
        titleField().assert(hasText("Открытая"))
        assertEquals(listOf("текст"), bodies())

        scenario.recreate()
        awaitBody()
        titleField().assert(hasText("Открытая"))
        assertEquals(listOf("текст"), bodies())
    }

    // ------------------------------------------------------------------ конфигурация

    @Test
    fun пересоздание_окна_сохраняет_стопку_экранов_и_фильтр() {
        launch()
        compose.onNodeWithText(text(R.string.filter_favorites)).performClick()
        compose.onNodeWithText(text(R.string.folders)).performClick()
        await(hasText(text(R.string.folder_root)))

        scenario.recreate()

        await(hasText(text(R.string.folder_root)))
        assertFalse(has(described(R.string.search_hint)))
        assertTrue(vm().filter.favorite)
    }

    /** Меняет настройку устройства и ждёт, пока до окна дойдёт новая конфигурация. */
    private fun reconfigure(change: String, undo: String, until: (Configuration) -> Boolean) {
        restore.add(0, undo)
        sh(change)
        compose.waitUntil(15_000) { read { until(it.resources.configuration) } }
    }

    /** Клавиатуру к эмулятору на ходу не подключить: проверяется сам манифест. */
    @Test
    fun клавиатура_внешний_экран_и_жирный_шрифт_не_пересоздают_окно() {
        val own = ActivityInfo.CONFIG_KEYBOARD or ActivityInfo.CONFIG_KEYBOARD_HIDDEN or ActivityInfo.CONFIG_NAVIGATION or
            ActivityInfo.CONFIG_TOUCHSCREEN or ActivityInfo.CONFIG_COLOR_MODE or ActivityInfo.CONFIG_FONT_WEIGHT_ADJUSTMENT
        val window = ComponentName(context, MainActivity::class.java)
        assertEquals(own, context.packageManager.getActivityInfo(window, 0).configChanges and own)
    }

    @Test
    fun тема_шрифт_и_поворот_не_закрывают_защищённую_заметку() {
        seedSecret()
        launch()
        unlock("Личное")
        val window = read { it }

        // Окно обязано принять смену само (configChanges): пересоздание сняло бы ключ.
        fun assertStillOpen(what: String) {
            assertSame("$what: окно пересоздано", window, read { it })
            assertTrue("$what: редактор закрыт", has(described(R.string.bold)))
            assertFalse("$what: снова спрашивают пароль", has(hasText(text(R.string.open_note_action))))
        }

        val night = sh("cmd uimode night").substringAfter(':').trim()
        reconfigure("cmd uimode night yes", "cmd uimode night $night") {
            it.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        assertStillOpen("тёмная тема")

        val scale = sh("settings get system font_scale")
        val undoScale = if (scale == "null") "settings delete system font_scale" else "settings put system font_scale $scale"
        reconfigure("settings put system font_scale 2.0", undoScale) { it.fontScale == 2f }
        assertStillOpen("крупный шрифт")

        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(15_000) { read { it.resources.configuration.orientation } == Configuration.ORIENTATION_LANDSCAPE }
        assertStillOpen("поворот")
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
}

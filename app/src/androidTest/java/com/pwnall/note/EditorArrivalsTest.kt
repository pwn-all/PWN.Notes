package com.pwnall.note

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.system.Os
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.typeText
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.EditorScreen
import com.pwnall.note.ui.NotesTheme
import com.pwnall.note.ui.RichEditText
import com.pwnall.note.ui.readMedia
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import javax.crypto.SecretKey
import kotlin.concurrent.thread

/**
 * Снимок, рисунок и выбранный файл ложатся в заметку не сразу: их пережимают, шифруют и копируют. Уход из заметки и
 * другой режим за это время ничего из них не теряют. Камеру и системный выбор файла играет сам тест ([results]).
 */
@RunWith(AndroidJUnit4::class)
class EditorArrivalsTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val db get() = Vault.db()

    /** Файл из медленного облака: чтение ждёт, пока его не запишут ([deliver]). */
    private val slow = File(context.cacheDir, "slow.bin")
    private val content = ByteArray(5_000) { (it * 7).toByte() }

    private var closed by mutableStateOf(false)

    /** Сколько раз заметка лежит в стопке экранов: столько же «назад» её и закрывают. */
    private var stacked = 1
    private lateinit var back: OnBackPressedDispatcher
    private var request = 0
    private var asked: Any? = null
    private val results = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                request = requestCode
                asked = input
            }
        }
    }

    private fun text(id: Int) = context.getString(id)

    private fun open(vararg body: Block, note: Note = Note(id = "n", body = body.toList().encode()), key: SecretKey? = null): NotesVm {
        val vm = NotesVm(ApplicationProvider.getApplicationContext<Application>())
        runBlocking {
            vm.startup.join()
            db.notes().put(note)
        }
        compose.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides results) {
                NotesTheme { if (!closed) EditorScreen(vm, "n", key, onSettings = {}, onRekey = {}) { closed = --stacked == 0 } }
            }
        }
        return vm
    }

    @After fun erase() {
        // Экран дописывает своё, уходя: стирать — после него.
        closed = true
        compose.waitForIdle()
        slow.delete()
        runBlocking { db.clearAllTables() }
        Vault.current!!.run { deleteAttachments(attachmentNames()) }
    }

    private val title get() = hasSetTextAction() and hasContentDescription(text(R.string.note_title_field))

    private fun awaitTitle() = compose.waitUntil(15_000) { compose.onAllNodes(title).fetchSemanticsNodes().isNotEmpty() }

    /** Нажатие действием, а не касанием: кнопка бывает за краем ряда инструментов. */
    private fun tap(what: SemanticsMatcher) {
        val button = what and hasClickAction()
        compose.waitUntil(15_000) { compose.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(button).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun stored() = runBlocking { db.notes().byId("n")!! }

    private fun arrived(type: BlockType) = decodeBlocks(stored().body).singleOrNull { it.type == type }

    private fun answer(data: Uri? = null) =
        results.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, data?.let { Intent().setData(it) })

    /** Снимок сделан: чужая камера записала его по нашей ссылке, но ответ её до заметки ещё не дошёл. */
    private fun shoot() {
        assumeTrue("камеры нет", context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY))
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        tap(hasContentDescription(text(R.string.add_photo)))
        tap(hasText(text(R.string.take_photo)))
        val shot = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF336699.toInt()) }
        context.contentResolver.openOutputStream(asked as Uri)!!.use { shot.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    private fun pickSlowFile() {
        slow.delete()
        Os.mkfifo(slow.path, 0b110_000_000)
        tap(hasContentDescription(text(R.string.add_photo)))
        tap(hasText(text(R.string.attach_file)))
        compose.runOnUiThread { answer(Uri.fromFile(slow)) }
        compose.waitForIdle()
    }

    private fun deliver() = thread(isDaemon = true) { slow.outputStream().use { it.write(content) } }

    @Test fun снимок_камеры_переживает_уход_сразу_после_съёмки() {
        open()
        shoot()
        compose.runOnUiThread {
            answer()
            back.onBackPressed()
        }
        compose.waitUntil(30_000) { closed }

        assertEquals("заметка со снимком ушла в корзину как пустая", 0L, stored().deletedAt)
        val shot = arrived(BlockType.IMAGE)
        assertNotNull("снимка в заметке нет", shot)
        assertNotNull(readMedia(context, shot!!.file, null))
    }

    /** Переход по ссылке, настройки и замок снимают экран без вопросов. */
    @Test fun снимок_камеры_ложится_в_заметку_и_без_экрана() {
        open(Block(html = "текст"))
        shoot()
        compose.runOnUiThread {
            answer()
            closed = true
        }
        compose.waitUntil(30_000) { arrived(BlockType.IMAGE) != null }
        assertEquals("текст", decodeBlocks(stored().body).first().html)
    }

    @Test fun рисунок_в_новой_заметке_переживает_уход_сразу_после_готово() {
        open()
        tap(hasContentDescription(text(R.string.draw)))
        compose.onNode(isDialog()).performTouchInput { click(center) }
        val done = compose.onNodeWithContentDescription(text(R.string.done)).fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread {
            assertTrue(done())
            back.onBackPressed()
        }
        compose.waitUntil(30_000) { closed }

        assertEquals("заметка с рисунком ушла в корзину как пустая", 0L, stored().deletedAt)
        assertEquals(1, arrived(BlockType.IMAGE)?.sketch?.strokes?.size)
    }

    /** Чужая заметка на тысячи строк: рисуется порция, дописанное ложится на вид, а сохраняется всё. */
    @Test fun длинный_список_открывается_порцией_и_не_теряет_строк() {
        open(*Array(3_000) { Block(type = BlockType.BULLET, html = "п$it") })
        fun shown(count: Int, total: Int) = compose.waitUntil(15_000) {
            compose.onAllNodesWithText(context.getString(R.string.table_shown, count, total)).fetchSemanticsNodes().isNotEmpty()
        }
        shown(600, 3_000)
        // Курсора в заметке нет: таблица встаёт под последней видимой строкой, и видно её сразу.
        tap(hasContentDescription(text(R.string.block_table)))
        shown(1_197, 3_001)
        compose.onNodeWithText(text(R.string.table_delete_row)).assertExists()

        compose.runOnUiThread { back.onBackPressed() }
        compose.waitUntil(30_000) { closed }
        val saved = decodeBlocks(stored().body)
        assertEquals(BlockType.TABLE, saved[600].type)
        assertEquals((0 until 3_000).map { "п$it" }, saved.filter { it.type == BlockType.BULLET }.map { it.html })
    }

    @Test fun уход_ждёт_выбранный_файл() {
        open(Block(html = "текст"))
        pickSlowFile()
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitForIdle()
        assertFalse("ушли, не дождавшись файла", closed)

        deliver()
        compose.waitUntil(30_000) { closed }
        assertArrayEquals(content, readMedia(context, arrived(BlockType.FILE)!!.file, null))
    }

    /** Чужое облако бывает и не ответит никогда: держать человека в заметке оно не должно. */
    @Test fun второе_назад_уходит_без_файла() {
        open(Block(html = "текст"))
        pickSlowFile()
        try {
            repeat(2) {
                compose.runOnUiThread { back.onBackPressed() }
                compose.waitForIdle()
            }
            compose.waitUntil(15_000) { closed }
            assertEquals(listOf("текст"), decodeBlocks(stored().body).map { it.html })
        } finally {
            deliver().join(10_000)
        }
    }

    /** Одна заметка дважды подряд в стопке экранов: экран у них один, и с него уходят дважды. */
    @Test fun из_заметки_открытой_поверх_себя_уходят_дважды() {
        stacked = 2
        open(Block(html = "[[сюда же]]"))
        compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription(text(R.string.add_photo))).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitUntil(15_000) { stacked == 1 }
        compose.waitForIdle()
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitUntil(15_000) { closed }
    }

    /**
     * То же, но первый уход кончился иначе: защиту сменили в другом окне, запись не легла, и экран закрылся сам. Второе
     * «назад» обязано работать.
     */
    @Test fun назад_работает_и_после_ухода_без_записи() {
        stacked = 2
        open(Block(html = "текст"))
        awaitTitle()
        runBlocking { db.notes().put(stored().copy(encrypted = true, salt = "1:соль", body = "шифр")) }
        compose.onNode(title).performTextInput("набрано здесь")
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitUntil(15_000) { stacked == 1 }
        compose.waitForIdle()
        assertEquals("запись вернула прежнюю защиту", "шифр", stored().body)
        // Набранное не пропало: оно в истории заметки.
        compose.waitUntil(15_000) { runBlocking { db.revisions().byNote("n") }.any { it.title == "набрано здесь" } }

        compose.runOnUiThread { back.onBackPressed() }
        compose.waitUntil(15_000) { closed }
    }

    /** Поиск по вложениям читает снимок, пока его заметка открыта рядом со списком: следующая буква прочитанного не стирает. */
    @Test fun текст_прочитанный_поиском_переживает_правку_открытой_заметки() {
        val vm = open(Block(html = "текст"), Block(type = BlockType.IMAGE, file = "a.jpg"))
        awaitTitle()
        // Редактор берёт прочитанное в своей области, а её двигает этот поток: ждать здесь же нельзя.
        val reading = thread { runBlocking { vm.fillTranscripts("n", mapOf("a.jpg" to "чек на молоко")) } }
        compose.waitUntil(15_000) { !reading.isAlive }

        compose.onNode(title).performTextInput("Покупки")
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitUntil(15_000) { closed }

        assertEquals("Покупки", stored().title)
        assertEquals("чек на молоко", arrived(BlockType.IMAGE)?.transcript)
        assertEquals("чек на молоко", stored().attached)
    }

    /** Такой строки поле ввода не раскладывает: приложение падало при каждом открытии заметки. */
    @Test fun заметка_с_огромным_заголовком_открывается_и_ничего_не_теряет() {
        val long = "а".repeat(300_000)
        open(note = Note(id = "n", title = long, body = listOf(Block(html = "текст")).encode()))
        awaitTitle()
        compose.onNode(title).performTextInput("б")
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitUntil(30_000) { closed }

        val saved = runBlocking { db.note("n")!! }
        assertTrue(saved.title.length <= TITLE_MAX)
        val lines = decodeBlocks(saved.body).map { it.html }
        assertEquals(long, lines.dropLast(1).joinToString(""))
        assertEquals("текст", lines.last())
    }

    /** Вопрос об удалении открыт, а текст снимка приехал: подтверждённое удаление всё равно удаляет. */
    @Test fun снимок_удаляется_и_когда_его_текст_приехал_посреди_вопроса() {
        val vm = open(Block(html = "текст"), Block(type = BlockType.IMAGE, file = "a.jpg"))
        awaitTitle()
        tap(hasContentDescription(text(R.string.menu)) and hasAnySibling(hasContentDescription(text(R.string.ocr_label))))
        tap(hasText(text(R.string.delete_photo)))
        val reading = thread { runBlocking { vm.fillTranscripts("n", mapOf("a.jpg" to "чек на молоко")) } }
        compose.waitUntil(15_000) { !reading.isAlive }
        assertEquals("чек на молоко", arrived(BlockType.IMAGE)?.transcript)

        tap(hasText(text(R.string.delete)))
        compose.waitUntil(15_000) { arrived(BlockType.IMAGE) == null }
        assertEquals("текст", decodeBlocks(stored().body).single().html)
    }

    @Test fun закрепление_из_списка_открытая_заметка_не_считает_чужой_правкой() {
        val vm = open(Block(html = "текст"))
        awaitTitle()
        // Первое сохранение откладывает версию всегда, следующие — только если лежит чужая правка.
        compose.onNode(title).performTextInput("Набрано")
        compose.waitUntil(15_000) { stored().title == "Набрано" }
        val before = stored()
        val versions = runBlocking { db.revisions().byNote("n") }

        // Как из соседней половины экрана: редактор о закреплении сам не просил.
        compose.runOnUiThread { vm.togglePin(before) }
        compose.waitUntil(15_000) { stored().pinned }
        assertEquals(before.updatedAt + 1, stored().updatedAt)
        compose.waitForIdle()
        compose.onNode(title).performTextInput(" ещё")
        compose.waitUntil(15_000) { stored().title != before.title }

        assertTrue(stored().pinned)
        // Лишняя версия значила бы, что редактор даты не узнал: так же он отказал бы и в смене пароля.
        assertEquals(versions, runBlocking { db.revisions().byNote("n") })
    }

    /** Шифр каждый раз новый, и зашифрованный заново прежний текст синхронизация приняла бы за правку. */
    @Test fun защищённый_текст_без_правок_не_шифруется_заново() {
        val salt = Crypto.newNoteSalt()
        val key = Crypto.noteKey("пароль", salt)
        val body = Crypto.encrypt(key, listOf(Block(html = "текст")).encode().toByteArray()).b64()
        open(note = Note(id = "n", encrypted = true, salt = salt, body = body), key = key)
        awaitTitle()

        compose.onNode(title).performTextInput("Набрано")
        compose.waitUntil(15_000) { stored().title == "Набрано" }
        assertEquals(body, stored().body)

        // Строка визуального режима — обычный EditText, Compose его не видит.
        onView(isAssignableFrom(RichEditText::class.java)).perform(click(), typeText("more"))
        compose.waitUntil(15_000) { stored().body != body }
        assertTrue("more" in Crypto.decrypt(key, stored().body.unb64())!!.decodeToString())
    }

    /** Заметку закрыл уход, а ответ «Сохранить как» пришёл, пока экран ещё не убран: расшифрованное наружу не идёт. */
    @Test fun закрытая_защищённая_заметка_не_выгружается() {
        val salt = Crypto.newNoteSalt()
        val key = Crypto.noteKey("пароль", salt)
        val body = Crypto.encrypt(key, listOf(Block(html = "тайна")).encode().toByteArray()).b64()
        val vm = open(note = Note(id = "n", encrypted = true, salt = salt, body = body), key = key)
        awaitTitle()
        assertTrue("тайна" in export(R.string.done))
        compose.runOnUiThread { vm.closings++ }
        assertEquals("", export(R.string.export_failed))
    }

    /** Нетронутая новая заметка в хранилище не лежит: выгрузка отвечает отказом, а не молчит. */
    @Test fun нетронутая_новая_заметка_не_выгружается_молча() {
        open(note = Note(id = "other"))
        awaitTitle()
        assertEquals("", export(R.string.export_failed))
    }

    /** Экран погас, пока был открыт выбор места: заметки уже не прочесть, но ответ об этом есть. */
    @Test fun выгрузка_после_замка_за_выбором_файла_не_молчит() {
        open(Block(html = "тайна"))
        awaitTitle()
        try {
            assertEquals("", export(R.string.export_failed) { TestVault.lock(compose) })
        } finally {
            TestVault.ensure(context)
        }
    }

    /** Выгружает заметку в [slow], ждёт окна с итогом [outcome] и отдаёт записанное. [meanwhile] — пока открыт выбор места. */
    private fun export(outcome: Int, meanwhile: () -> Unit = {}): String {
        slow.writeText("")
        tap(hasContentDescription(text(R.string.menu)))
        tap(hasText(text(R.string.export_note)))
        tap(hasText(text(R.string.export_markdown)))
        meanwhile()
        compose.runOnUiThread { answer(Uri.fromFile(slow)) }
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text(outcome))).fetchSemanticsNodes().isNotEmpty() }
        tap(hasText(text(R.string.got_it)))
        return slow.readText()
    }

    /** Ставит пароль; [meanwhile] — сразу за нажатием, в том же кадре: ключ выводится сотни миллисекунд. */
    private fun protect(meanwhile: () -> Unit = {}) {
        tap(hasContentDescription(text(R.string.menu)))
        tap(hasText(text(R.string.protect_note)))
        listOf(R.string.password, R.string.confirm_password).forEach { compose.onNode(hasText(text(it))).performTextInput("12345678") }
        val press = compose.onNode(hasText(text(R.string.protect_action)) and hasClickAction()).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread {
            press()
            meanwhile()
        }
    }

    /** Уходы, пока заметка была открытой, её не закрывали: выгружать её можно и под защитой, поставленной после них. */
    @Test fun защищённая_после_возвращения_заметка_выгружается() {
        val vm = open(Block(html = "тайна"))
        awaitTitle()
        compose.runOnUiThread { vm.closings++ }
        protect()
        compose.waitUntil(30_000) { stored().encrypted }
        assertTrue("тайна" in export(R.string.done))
        assertFalse(closed)
    }

    /** Ушли посреди постановки защиты: уход видел открытую заметку и её не закрыл, а вернуться можно к расшифрованной. */
    @Test fun заметка_закрывается_если_ушли_пока_ставилась_защита() {
        val vm = open(Block(html = "тайна"))
        awaitTitle()
        protect { vm.closings++ }
        compose.waitUntil(30_000) { closed }
        assertTrue(stored().encrypted)
    }

    /** То же, когда защита ещё ждёт файла: ушли раньше, чем она началась. */
    @Test fun заметка_закрывается_если_ушли_пока_защита_ждала_файла() {
        val vm = open(Block(html = "тайна"))
        awaitTitle()
        pickSlowFile()
        protect { vm.closings++ }
        deliver()
        compose.waitUntil(30_000) { closed }
        assertTrue(stored().encrypted)
    }

    /** Здесь ничего не набрано: в корзину уходит то, что лежит, а прежний текст не ложится открытым рядом с новой защитой. */
    @Test fun удаление_без_правок_не_откладывает_прежнего_текста() {
        open(Block(html = "тайна"))
        awaitTitle()
        runBlocking { db.write("n", Seen(stored().updatedAt)) { it!!.copy(encrypted = true, salt = "c29sdA==", body = "шифр", updatedAt = it.updatedAt + 1) } }
        tap(hasContentDescription(text(R.string.menu)))
        repeat(2) { tap(hasText(text(R.string.delete))) }
        compose.waitUntil(15_000) { stored().deletedAt > 0 }

        assertEquals("шифр", stored().body)
        assertFalse(runBlocking { db.revisions().byNote("n") }.any { "тайна" in it.body })
    }

    /** Набранное в другом окне под прежним паролем лежит в истории открытым, пока заметку не откроют заново: видно и его. */
    @Test fun отложенное_другим_окном_возвращается_из_истории_защищённой_заметки() {
        val salt = Crypto.newNoteSalt()
        val key = Crypto.noteKey("пароль", salt)
        fun sealed(text: String) = Crypto.encrypt(key, listOf(Block(html = text)).encode().toByteArray()).b64()
        open(note = Note(id = "n", encrypted = true, salt = salt, body = sealed("текст")), key = key)
        awaitTitle()
        Vault.current!!.putAttachment("there.jpg", content.size.toLong(), content.inputStream())
        val there = listOf(Block(html = "набрано там"), Block(type = BlockType.IMAGE, file = "there.jpg"))
        runBlocking { db.revisions().put(Revision(noteId = "n", title = "Другое окно", body = there.encode(), at = 5, media = "there.jpg")) }
        tap(hasContentDescription(text(R.string.menu)))
        tap(hasText(text(R.string.history)))
        // Строка истории — хэш и заголовок одним текстом.
        val version = hasText("Другое окно", substring = true)
        tap(version)
        // «Назад» закрывает открытую версию, а не всю историю.
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text(R.string.restore))).fetchSemanticsNodes().isNotEmpty() }
        Espresso.pressBack()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text(R.string.restore))).fetchSemanticsNodes().isEmpty() }
        tap(version)
        tap(hasText(text(R.string.restore)))
        fun now() = Crypto.decrypt(key, stored().body.unb64())!!.decodeToString()
        compose.waitUntil(15_000) { "набрано там" in now() }

        // И файл у версии открытый: в защищённой заметке он под её ключом.
        val picture = decodeBlocks(now()).single { it.type == BlockType.IMAGE }.file
        assertTrue(picture, picture.endsWith(".enc"))
        assertArrayEquals(content, readMedia(context, picture, key))
        assertEquals(picture, stored().media)
    }

    /** Дата другого окна — ровно на миллисекунду позже виденной: так ложится правка, когда часы отстают от даты заметки. */
    @Test fun избранное_из_списка_не_выдаёт_текст_другого_окна_за_виденный() {
        val vm = open(Block(html = "текст"))
        awaitTitle()
        compose.onNode(title).performTextInput("Набрано")
        compose.waitUntil(15_000) { stored().title == "Набрано" }
        val before = stored()
        val foreign = listOf(Block(html = "из другого окна")).encode()
        runBlocking { db.write("n", Seen(before.updatedAt)) { before.copy(body = foreign, updatedAt = before.updatedAt + 1) } }

        compose.runOnUiThread { vm.toggleFavorite(stored()) }
        compose.waitUntil(15_000) { stored().favorite }
        compose.waitForIdle()
        compose.onNode(title).performTextInput(" ещё")
        compose.waitUntil(15_000) { stored().title != before.title }

        assertTrue(foreign in runBlocking { db.revisions().byNote("n") }.map { it.body })
    }

    @Test fun файл_пришедший_в_просмотре_переживает_правку_разметки() {
        // Длиннее порции редактора: пришедшее при просмотре ложится в конец заметки, а не под неё.
        open(*Array(700) { Block(type = BlockType.BULLET, html = "п$it") })
        compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription(text(R.string.add_photo))).fetchSemanticsNodes().isNotEmpty() }
        compose.switchMode(R.string.mode_visual)
        pickSlowFile()
        compose.onNodeWithContentDescription(text(R.string.mode_preview)).performClick()
        deliver()
        compose.waitUntil(30_000) { arrived(BlockType.FILE) != null }
        assertEquals(700, decodeBlocks(stored().body).indexOfFirst { it.type == BlockType.FILE })

        compose.onNodeWithContentDescription(text(R.string.mode_preview)).performClick()
        compose.onNode(hasSetTextAction() and !hasContentDescription(text(R.string.note_title_field))).performTextInput("\nещё")
        compose.waitForIdle()
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitUntil(15_000) { closed }

        assertTrue(decodeBlocks(stored().body).any { it.html == "ещё" })
        assertNotNull("правка разметки стёрла файл", arrived(BlockType.FILE))
    }
}

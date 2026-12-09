package com.pwnall.note

import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Какой перенос данных нужен этой версии. Поднимается вместе с новым шагом в [Upgrade.migrate];
 * у свежей установки перенос пустой и проходит мгновенно. 2 — зашифрованное хранилище: прежняя
 * `notes.db` перенесена в контейнер ([com.pwnall.note.vault.Migration]) или её не было.
 */
const val DATA_VERSION = 2

/** Сколько старых версий истории разбирается за одну транзакцию. */
private const val PAGE = 32

/** Сколько знаков тела приходит сразу со страницей: обычная версия — целиком, без второго запроса. */
private const val HEAD = 64 * 1024

/**
 * Перенос данных при первом запуске новой версии.
 *
 * Схему базы переносит Room — одной транзакцией при открытии. Кое-что схеме не по силам: выяснить,
 * на какие файлы ссылаются старые версии истории, убрать версии стёртых заметок и то, что прежние
 * выпуски бросали на диске. Это делает перенос — один раз, до первого экрана с заметками.
 *
 * Прервать его нечем, а прерванный — не страшно:
 * - он живёт в своей области, а не в области экрана: поворот, уход с экрана, закрытие последнего
 *   окна его не отменяют — только смерть процесса;
 * - каждый шаг повторяем и сразу записывает сделанное (страница версий — одна транзакция), а отметка
 *   о конце пишется последней: убитый посреди процесс при следующем запуске продолжит с того же
 *   места, сделанное не повторится и не испортится;
 * - пока перенос не закончен, стирание файлов не трогает ничего ([dropFiles], [sweepMedia]): ни один
 *   файл не пропадёт из-за того, что ссылку на него ещё не прочитали;
 * - сбой шага (кончилось место) не мешает работать: приложение открывается, перенос доделает
 *   следующий запуск. Только если не открылась сама база, показывать нечего — экран предлагает
 *   повторить, а база остаётся прежней и целой: Room откатывает перенос схемы целиком.
 */
object Upgrade {
    sealed interface State {
        /** Идёт проверка или перенос. [migrating] — перенос действительно нужен; разобрано [done] из [total]. */
        data class Running(val migrating: Boolean = false, val done: Int = 0, val total: Int = 0) : State

        /** Можно работать: перенос закончен или отложен до следующего запуска. */
        data object Ready : State

        /** База не открылась. Данные прежние и целые; повторить можно, когда освободится место. */
        data object Broken : State
    }

    private val mutable = MutableStateFlow<State>(State.Running())
    val state: StateFlow<State> = mutable

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    /** Запускает перенос, если он ещё не шёл или база в прошлый раз не открылась. */
    @Synchronized
    fun start(context: Context) {
        if (job?.isActive == true || mutable.value == State.Ready) return
        mutable.value = State.Running()
        val app = context.applicationContext
        job = scope.launch { mutable.value = run(app) }
    }

    /** Ждёт, пока с данными можно работать. */
    suspend fun ready(context: Context) {
        start(context)
        state.first { it == State.Ready }
    }

    internal suspend fun run(context: Context): State = withContext(NonCancellable) {
        // Открытие базы переносит схему. Не вышло — работать не с чем, но и терять нечего.
        val opened = runCatching { withContext(Dispatchers.IO) { Db.get(context).openHelper.writableDatabase } }
        if (opened.isFailure) return@withContext State.Broken
        val prefs = Prefs(context)
        if (prefs.dataVersion < DATA_VERSION) {
            mutable.value = State.Running(migrating = true)
            // Не дошёл до конца — не беда: сделанное записано, остальное доделает следующий запуск.
            if (runCatching { migrate(context) }.isSuccess) prefs.dataVersion = DATA_VERSION
        }
        State.Ready
    }

    /**
     * Сам перенос. Каждый шаг можно прервать и повторить: он смотрит только на то, что лежит в базе
     * и на диске, и не делает сделанного второй раз.
     */
    internal suspend fun migrate(context: Context) = mediaLock.withLock {
        val db = Db.get(context)
        val revisions = db.revisions()
        // Версии заметок, которых уже нет (прежний выпуск стирал заметку и её историю по отдельности).
        revisions.dropOrphans()
        // Зашифрованные версии заметок без защиты: соль стёрта вместе с защитой, файлов у них нет.
        revisions.releaseUnreadable()
        // Открытые версии: какие файлы они держат. Зашифрованные у защищённых заметок ждут ключа ([NotesVm.seal]).
        readHistory(context) { done, total -> mutable.value = State.Running(migrating = true, done = done, total = total) }
        // Брошенное прежними выпусками: файлы без ссылок и расшифрованные временные копии.
        val now = System.currentTimeMillis()
        sweepMedia(context, now)
        withContext(Dispatchers.IO) { sweepScratch(context, now) }
    }

    /**
     * Читает, на какие файлы ссылаются открытые версии истории с неизвестными файлами. Страница —
     * одна транзакция. Версия, которую прочитать не вышло, пропускается, а не останавливает перенос:
     * она остаётся неизвестной, и пока такие есть, стирание файлов не трогает ничего. Её пробует
     * дочитать каждая уборка при запуске ([NotesVm.tidyMedia]).
     */
    internal suspend fun readHistory(context: Context, progress: (done: Int, total: Int) -> Unit = { _, _ -> }) {
        val db = Db.get(context)
        val revisions = db.revisions()
        val total = revisions.plainUnknownCount()
        var done = 0
        var after = 0L
        while (true) {
            val page = revisions.plainUnknown(after, PAGE, HEAD)
            if (page.isEmpty()) break
            val media = page.mapNotNull { row ->
                runCatching {
                    // Целиком ли пришло тело, решают знаки SQLite (кодовые точки) с обеих сторон: у String.length
                    // эмодзи — два знака, и длинная версия с ними сошла бы за прочитанную, не дойдя до хвоста.
                    row.id to if (row.size <= HEAD) filesIn(row.head).toSet()
                    else filesInJson(row.size) { from, count -> revisions.bodyPart(row.id, from + 1, count) }
                }.getOrNull()
            }
            db.withTransaction { media.forEach { (id, names) -> revisions.setMedia(id, names.joinToString(" ")) } }
            after = page.last().id
            done += page.size
            progress(done, total)
        }
    }
}

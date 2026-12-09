package com.pwnall.note

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.applyFix
import com.pwnall.note.ui.toSpanned
import com.pwnall.note.ui.toStoredHtml
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Модели проверки на настоящем ORT — через мост к рантайму sherpa-onnx. Моделей в репозитории
 * нет, поэтому тест идёт, только если их положили в приложение, каждую в свою папку с файлами
 * под именами ролей (как их раскладывает [installGrammar]). Внешнюю папку приложения файлы от
 * adb не видны, поэтому через /data/local/tmp:
 *
 *     adb push encoder_model.onnx /data/local/tmp/gec/<owner>__<name>/encoder.onnx
 *     adb shell run-as com.pwnall.note cp -r /data/local/tmp/gec files/gec-test
 *
 * Ожидаемые ответы получены эталоном — onnxruntime и tokenizers HuggingFace в Python, тот же
 * жадный разбор. Расходятся — значит, токенизатор или цикл разбора делают не то. Фразы взяты
 * такие, где модель уверена: на спорной запятой int8 другой версии ORT вправе решить иначе.
 */
class GrammarDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val expected = mapOf(
        "en" to listOf(
            "I likes to swimming in the see every days." to "I like swimming in the sea every day.",
            "She dont know nothing about it" to "She doesn't know anything about it.",
            "We was going to the store yesterday but it were closed." to
                "We were going to the store yesterday, but it was closed.",
        ),
        "ru" to listOf(
            "Мы решили что завтро поедем на дачу если не будит дождя." to
                "Мы решили, что завтра поедем на дачу, если не будет дождя.",
            "Карова стаяла на лугу и жевала траву" to "Карова стояла на лугу и жевала траву.",
        ),
        "davnozdubv__sage-ru-dictation-onnx" to listOf(
            "я думаю что это хорошая идея" to "Я думаю, что это хорошая идея.",
            "Привет, как дела?" to "Привет, как дела?",
            "я незнаю как правильно написать это слово" to "Я не знаю, как правильно написать это слово.",
        ),
        "fr" to listOf(
            "Le vehicule a tombe encontrebas" to "Le véhicule a tombé en contrebas.",
            "Il faut que tu vien demain matin a la maison." to "Il faut que tu vienne demain matin à la maison.",
        ),
        "ko" to listOf(
            "아늬 진짜 무ㅓ하냐고" to "아니 진짜 뭐 하냐고.",
            "이거 정말 맛있내요" to "이거 정말 맛있네요.",
        ),
        "vi" to listOf(
            "Toi yeu Viet Nam, dat nuoc tuyet voi" to "Tôi yêu Việt Nam, đất nước tuyệt vời",
            "tôi đi hoc ơ truờng dai hoc" to "tôi đi học ở trường đại học",
        ),
        // BART не из каталога: своя выгрузка oliverguhr/spelling-correction-english-base в int8.
        // Проверяет путь, которого у моделей каталога нет: обёртку RoBERTa и forced_bos.
        "bart-en-int8" to listOf(
            "lets do a comparsion" to "Let's do a comparison.",
            "I cant beleive its alredy friday" to "I can't believe it's already Friday.",
        ),
        "zh" to listOf(
            "今天新情很好" to "今天心情很好",
            "你找到你最喜欢的工作，我也很高心。" to "你找到你最喜欢的工作，我也很高兴。",
        ),
    )

    @Test
    fun modelsAnswerLikeReference() {
        val root = File(context.filesDir, "gec-test")
        val dirs = root.listFiles()?.filter { it.isDirectory }.orEmpty()
        assumeTrue("нет моделей в $root", dirs.isNotEmpty())
        for (dir in dirs.sortedBy { it.name }) {
            val info = GRAMMAR_MODELS.firstOrNull { it.repo.replace("/", "__") == dir.name }
            val cases = expected[dir.name] ?: expected[info?.languages?.first()] ?: continue
            val started = SystemClock.elapsedRealtime()
            val corrector = openCorrector(dir, info) ?: error("${dir.name}: не открылась")
            corrector.use {
                Log.i(TAG, "${dir.name}: открыта за ${SystemClock.elapsedRealtime() - started} мс")
                for ((input, output) in cases) {
                    val at = SystemClock.elapsedRealtime()
                    val got = it.correct(input)
                    Log.i(TAG, "${dir.name}: ${SystemClock.elapsedRealtime() - at} мс «$input» → «$got»")
                    // Конечный знак сравниваем так, как его и покажут: [keepTail] оставляет его
                    // человеку, а на нём int8 чаще всего и расходится — «.» против конца строки.
                    assertEquals(dir.name, keepTail(input, output), got?.let { answer -> keepTail(input, answer) })
                }
            }
        }
    }

    /**
     * Правка не срывает пометки: исправленное слово остаётся жирным, запятая встаёт в пометку
     * слова перед ней, а блок, поменявшийся после проверки, не трогается вовсе.
     */
    @Test
    fun fixKeepsFormatting() {
        // Редактор хранит буквы сущностями (&#1093;…): ожидаемое прогоняем тем же путём.
        fun stored(html: String) = html.toSpanned().toStoredHtml()
        assertEquals(stored("купил <b>хлеб</b> и"), applyFix("купил <b>хлеп</b> и", Fix(6, 10, "хлеб"), "хлеп"))
        assertEquals(stored("Я <b>пошёл</b> домой"), applyFix("Я <b>пошол</b> домой", Fix(2, 7, "пошёл"), "пошол"))
        assertEquals(stored("<b>решили,</b> что"), applyFix("<b>решили</b> что", Fix(6, 6, ","), ""))
        assertEquals(null, applyFix("купил хлеб", Fix(6, 10, "хлеб"), "хлеп"))
    }

    private companion object {
        const val TAG = "GrammarDeviceTest"
    }
}

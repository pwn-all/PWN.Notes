package com.pwnall.note

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InterruptedIOException
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Три вещи, на которых стоит распознавание своей моделью и которые можно проверить без
 * телефона: по имени файла узнаётся его роль, по имени папки — семейство модели, а звук
 * приводится к тем 16 кГц, кроме которых модель ничего не принимает.
 */
class SherpaTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** Архив ровно такой, каким его выкладывает k2-fsa: папка с именем модели внутри. */
    private fun archive(vararg entries: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(BZip2CompressorOutputStream(bytes)).use { tar ->
            entries.forEach { (path, body) ->
                val data = body.toByteArray()
                tar.putArchiveEntry(TarArchiveEntry("./$path").apply { size = data.size.toLong() })
                tar.write(data)
                tar.closeArchiveEntry()
            }
        }
        return bytes.toByteArray()
    }

    /**
     * Модель ставится из одного файла: из архива берутся только нужные, из пары fp32/int8 —
     * int8, а имя модели остаётся тем, под которым её выложили.
     */
    @Test
    fun `модель разворачивается из архива`() {
        val model = "sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16"
        val packed = archive(
            "$model/encoder.onnx" to "fp32",
            "$model/encoder.int8.onnx" to "int8",
            "$model/decoder.onnx" to "decoder",
            "$model/joiner.int8.onnx" to "joiner",
            "$model/tokens.txt" to "токены",
            "$model/README.md" to "мусор",
            "$model/test_wavs/0.wav" to "мусор",
        )
        val dir = folder.newFolder()
        assertEquals(model, unpackModel(packed.inputStream(), "$model.tar.bz2", dir))
        assertEquals(
            setOf("encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"),
            dir.list()!!.toSet(),
        )
        assertEquals("int8", File(dir, "encoder.onnx").readText())
    }

    /**
     * Полоска установки. Считаются сжатые байты, поэтому проверяем то, что человек видит:
     * она едет только вперёд и доезжает до конца.
     */
    @Test
    fun `полоска доходит до конца и не пятится`() {
        // Несжимаемые данные: иначе весь архив уместится в одно чтение и шага не будет видно.
        val random = Random(1)
        val body = CharArray(600_000) { 'a' + random.nextInt(26) }.concatToString()
        val packed = archive("m/tokens.txt" to "токены", "m/encoder.int8.onnx" to body)
        val steps = mutableListOf<Float>()
        val stream = counting(packed.inputStream(), 0, packed.size.toLong()) { steps += it }
        assertEquals("m", unpackModel(stream, "m.tar.bz2", folder.newFolder()))
        assertTrue("шагов мало: ${steps.size}", steps.size > 2)
        assertEquals(steps.sorted(), steps)
        assertEquals(1f, steps.last(), 0.02f)
    }

    /**
     * Отмена: распаковка обрывается на первом же чтении и модели не получается. Стереть
     * недособранное — дело `installModelArchive`, ему для этого хватает возвращённого null.
     */
    @Test
    fun `отменённая установка не даёт модели`() {
        val packed = archive("m/tokens.txt" to "токены", "m/encoder.int8.onnx" to "вес")
        val stream = counting(packed.inputStream(), 0, packed.size.toLong(), alive = { false })
        val dir = folder.newFolder()
        assertThrows(InterruptedIOException::class.java) {
            unpackModel(stream, "m.tar.bz2", dir)
        }
        assertTrue("после отмены модель не собрана", "tokens.txt" !in dir.list()!!.toSet())
    }

    /** Длинное имя GNU commons-compress собирает в память сам: гигабайтное уронило бы приложение нехваткой памяти. */
    @Test(timeout = 10_000)
    fun `огромный заголовок tar — предел, а не нехватка памяти`() {
        // Собран руками: TarArchiveOutputStream режет такое имя под заголовок квадратично — часы.
        val name = ByteArray(2 shl 20) { 'a'.code.toByte() }
        val header = ByteArray(512)
        fun field(at: Int, text: String) = text.toByteArray().copyInto(header, at)
        field(0, "././@LongLink")
        field(100, "0000644\u0000")
        field(108, "0000000\u0000")
        field(116, "0000000\u0000")
        field(124, "%011o\u0000".format(name.size))
        field(136, "00000000000\u0000")
        header[156] = 'L'.code.toByte()
        field(257, "ustar  \u0000")
        // Контрольная сумма: поле считается пробелами, пишется восьмерично с нулём и пробелом.
        field(148, "        ")
        field(148, "%06o\u0000 ".format(header.sumOf { it.toInt() and 0xFF }))
        val tar = header + name + ByteArray(1024)
        assertThrows(ArchiveTooBig::class.java) {
            unpackModel(tar.inputStream(), "m.tar", folder.newFolder())
        }
    }

    /** Гибридная модель: рядом лежат обе головы, лишнюю на диск не тащим. */
    @Test
    fun `из гибридной модели остаётся трансдьюсер`() {
        val model = "sherpa-onnx-zipformer-streaming-robust-sw-v4"
        val packed = archive(
            "$model/ctc-epoch-40.int8.onnx" to "ctc",
            "$model/encoder-epoch-40.int8.onnx" to "encoder",
            "$model/decoder-epoch-40.int8.onnx" to "decoder",
            "$model/joiner-epoch-40.int8.onnx" to "joiner",
            "$model/tokens.txt" to "токены",
        )
        val dir = folder.newFolder()
        assertEquals(model, unpackModel(packed.inputStream(), "$model.tar.bz2", dir))
        assertEquals(
            setOf("encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"),
            dir.list()!!.toSet(),
        )
    }

    /** Без tokens.txt это не модель, и установка не должна выглядеть удавшейся. */
    @Test
    fun `архив без токенов моделью не считается`() {
        val packed = archive("что-то/encoder.int8.onnx" to "encoder")
        val dir = folder.newFolder()
        assertNull(unpackModel(packed.inputStream(), "что-то.tar.bz2", dir))
    }

    /** Чужой файл вместо модели — не архив: распаковщик просто говорит «нет». */
    @Test
    fun `посторонний файл не притворяется моделью`() {
        val dir = folder.newFolder()
        assertNull(unpackModel("не архив".byteInputStream(), "фото.jpg", dir))
    }

    @Test
    fun `роли файлов модели`() {
        assertEquals("encoder", modelRole("encoder.int8.onnx"))
        assertEquals("decoder", modelRole("base-decoder.onnx"))
        assertEquals("joiner", modelRole("joiner.int8.onnx"))
        assertEquals("tokens", modelRole("base-tokens.txt"))
        assertEquals("model", modelRole("model.int8.onnx"))
        // Порядок проверок важен: у Moonshine «uncached_decode» — не просто decoder.
        assertEquals("uncached_decoder", modelRole("uncached_decode.int8.onnx"))
        assertEquals("preprocessor", modelRole("preprocess.onnx"))
        // Единственный файл потоковой CTC-модели так и называется — «ctc-…».
        assertEquals("model", modelRole("ctc-epoch-20-avg-1-chunk-16-left-128.int8.onnx"))
        // Всё прочее в папке модели нам не нужно и внутрь не попадает.
        assertNull(modelRole("README.md"))
        assertNull(modelRole("bpe.model"))
        assertNull(modelRole("test_wavs.wav"))
    }

    @Test
    fun `семейство модели по имени папки`() {
        assertEquals(ModelKind.ONLINE, modelKind("sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16"))
        assertEquals(ModelKind.TRANSDUCER, modelKind("sherpa-onnx-zipformer-ru-2024-09-18"))
        assertEquals(ModelKind.WHISPER, modelKind("sherpa-onnx-whisper-base"))
        assertEquals(ModelKind.SENSE_VOICE, modelKind("sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09"))
        assertEquals(ModelKind.NEMO, modelKind("sherpa-onnx-nemo-ctc-giga-am-v3-russian-2025-12-16"))
        assertEquals(ModelKind.MOONSHINE, modelKind("sherpa-onnx-moonshine-base-en-int8"))
        assertEquals(ModelKind.DOLPHIN, modelKind("sherpa-onnx-dolphin-base-ctc-multi-lang-int8-2025-04-02"))
        assertEquals(ModelKind.OMNI, modelKind("sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-int8-2025-11-12"))
        // Папку переименовали — семейство неизвестно, и об этом честно говорится в настройках.
        assertNull(modelKind("моя модель"))
    }

    /**
     * Шкала громкости для полоски диктовки. Проверяем то, ради чего она и заведена: молчание
     * должно быть ровным, а речь — заметной. Без этого палки либо не шевелились бы вовсе, либо
     * дрожали бы от тишины, и человек не мог бы понять, слышат его или нет.
     */
    @Test
    fun `тишина ровная, а речь видна`() {
        fun tone(amplitude: Float) = FloatArray(1600) { amplitude * sin(2 * PI * 440 * it / 16000).toFloat() }

        assertEquals("пустой кусок", 0, loudness(FloatArray(0)))
        assertEquals("цифровая тишина", 0, loudness(FloatArray(1600)))
        assertEquals("шорох комнаты", 0, loudness(tone(0.002f)))
        val speech = loudness(tone(0.1f))
        assertTrue("обычная речь где-то посередине шкалы, а не $speech", speech in 40..90)
        assertTrue("громче — выше", loudness(tone(0.4f)) > speech)
        assertEquals("выше некуда", 100, loudness(tone(1f)))

        // Системный движок отдаёт не звук, а децибелы: у них своя шкала и свои края.
        assertEquals(0, rmsToLevel(-2f))
        assertEquals(0, rmsToLevel(-30f))
        assertEquals(100, rmsToLevel(10f))
        assertEquals(100, rmsToLevel(42f))
        assertEquals(50, rmsToLevel(4f))
    }

    /**
     * «Потоковая» узнаётся раньше семейства. Без этого NeMo-CTC и Paraformer, у которых есть
     * обе разновидности, уезжали бы в непотоковый движок — и диктовка молчала бы до конца фразы.
     */
    @Test
    fun `потоковая узнаётся раньше семейства`() {
        assertEquals(ModelKind.ONLINE, modelKind("sherpa-onnx-streaming-t-one-russian-2025-09-08"))
        assertEquals(ModelKind.ONLINE, modelKind("sherpa-onnx-streaming-paraformer-bilingual-zh-en"))
        assertEquals(
            ModelKind.ONLINE,
            modelKind("sherpa-onnx-nemo-ctc-fa-shenava-koochik-v1.0-streaming-int8-2026-06-26"),
        )
        // А непотоковая того же семейства остаётся непотоковой.
        assertEquals(ModelKind.NEMO, modelKind("sherpa-onnx-nemo-ctc-giga-am-v3-russian-2025-12-16"))
    }

    /**
     * Каталог остаётся потоковым: непотоковые в нём — исключение для языков, где потоковой
     * либо нет вовсе, либо она в разы тяжелее. Заодно проверяем по тому же имени папки, по
     * которому приложение потом узнаёт модель: строка, которую движок не примет, здесь не нужна.
     */
    @Test
    fun `GigaAM v4 использует 64 mel признака`() {
        val gigaam = STT_MODELS.single { "giga-am-v4" in it.folder }
        assertEquals(ModelKind.NEMO, modelKind(gigaam.folder))
        assertEquals(64, offlineFeatureDim(gigaam.folder))
        assertEquals(80, offlineFeatureDim("sherpa-onnx-nemo-fast-conformer-transducer-int8"))
    }

    @Test
    fun `каталог потоковый, а семейство узнаётся у каждой модели`() {
        assertTrue("моделей должно быть три-четыре десятка", STT_MODELS.size >= 30)
        STT_MODELS.forEach { model ->
            assertNotNull("${model.folder}: семейство не узнаётся", modelKind(model.folder))
            assertTrue("${model.folder}: размер не проставлен", model.mb > 0)
            assertTrue("${model.folder}: нет языка", model.languages.isNotEmpty())
        }
        val streaming = STT_MODELS.count { it.streaming }
        assertTrue(
            "потоковых $streaming из ${STT_MODELS.size} — каталог перестал быть потоковым",
            streaming * 10 >= STT_MODELS.size * 9,
        )
        assertEquals(
            "повторов в каталоге быть не должно",
            STT_MODELS.size,
            STT_MODELS.map { it.repo }.toSet().size,
        )
    }

    @Test
    fun `частота приводится к модельной`() {
        // Запись уже в 16 кГц — не трогаем вовсе.
        val same = FloatArray(100) { it / 100f }
        assertTrue(same === resample(same, MODEL_RATE, MODEL_RATE))

        // Втрое ниже: длина по частоте, постоянный сигнал остаётся собой.
        val loud = FloatArray(4800) { 0.5f }
        val down = resample(loud, 48_000, MODEL_RATE)
        assertEquals(1600, down.size)
        assertEquals(0.5f, down[0], 1e-6f)
        assertEquals(0.5f, down[down.lastIndex], 1e-6f)

        // Вверх — линейно между соседями: середина отрезка равна среднему концов.
        val quiet = floatArrayOf(0f, 1f)
        val up = resample(quiet, 8_000, MODEL_RATE)
        assertEquals(4, up.size)
        assertEquals(0f, up[0], 1e-6f)
        assertEquals(0.5f, up[1], 1e-6f)
    }

    @Test
    fun `чужая частота в единицы герц не растягивает запись в гигабайты`() {
        assertThrows(IllegalArgumentException::class.java) { resample(FloatArray(1_000_000), 1, MODEL_RATE) }
    }

    @Test
    fun `куски звука склеиваются подряд`() {
        val joined = join(listOf(floatArrayOf(1f, 2f), floatArrayOf(), floatArrayOf(3f)))
        assertEquals(listOf(1f, 2f, 3f), joined.toList())
        assertEquals(0, join(emptyList()).size)
    }

    @Test
    fun `окно предпросмотра закрывается на паузе`() {
        val loud = FloatArray(4) { 0.5f }
        val quiet = FloatArray(4) { 0.001f }
        // Тишина в начале не считается: закрепить нужно как можно больше, поэтому ищем её
        // только во второй половине окна.
        val window = listOf(loud, quiet, loud, loud, loud, quiet, loud, loud)
        assertEquals(5, quietCut(window))
        // Ровной речи без пауз хватит и границы окна — лишь бы предпросмотр не встал.
        assertEquals(4, quietCut(List(8) { loud }))
        assertEquals(1, quietCut(listOf(loud)))
    }

    /** Незнакомый код языка закрыл бы приложение: `exit` в нативном коде. */
    @Test
    fun `Whisper получает только знакомый ему язык`() {
        assertEquals(listOf("ru", "id", "he", "no", "tl", "pt"), listOf("ru", "in", "iw", "nb", "fil", "pt-BR").map(::whisperLanguage))
        assertEquals(List(5) { "" }, listOf(null, "", "ast", "yue", "нет").map(::whisperLanguage))
        // Из всего, что предлагает список языков, — либо код из двух-трёх букв, который Whisper знает, либо пусто.
        val offered = java.util.Locale.getAvailableLocales().map { whisperLanguage(it.language) }.toSet()
        assertTrue("$offered", offered.size in 50..100 && "" in offered)
    }

    /** Whisper молча отбросил бы всё после первых тридцати секунд. */
    @Test
    fun `долгая запись делится на паузах и ничего не теряет`() {
        val limit = 28 * MODEL_RATE
        val quiet = 20 * MODEL_RATE until 20 * MODEL_RATE + MODEL_RATE / 10
        val speech = FloatArray(70 * MODEL_RATE + 7) { if (it in quiet) 0f else 0.5f + it % 100 / 1_000f }
        val pieces = speechPieces(speech, limit)
        assertArrayEquals(speech, join(pieces), 0f)
        assertTrue(pieces.all { it.size in 1..limit })
        assertEquals(quiet.first, pieces.first().size)
        // Короткая — как есть, и ровно в предел тоже.
        assertEquals(listOf(limit), speechPieces(speech.copyOf(limit), limit).map { it.size })
        assertEquals(listOf(speech.size), speechPieces(speech, Int.MAX_VALUE).map { it.size })
    }

    @Test
    fun `служба расшифровки не держит очередь вечно`() {
        // Короткой записи — десять минут, долгой — вдесятеро дольше её самой.
        assertEquals(600_000L, answerLimit(0))
        assertEquals(600_000L, answerLimit(5_000))
        assertEquals(36_000_000L, answerLimit(3_600_000))
    }
}

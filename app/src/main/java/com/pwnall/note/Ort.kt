package com.pwnall.note

/**
 * ONNX Runtime для проверки текста и чтения текста на снимках — через маленький мост `src/main/cpp/ort.c` к рантайму,
 * который уже привезла sherpa-onnx. Сессии и тензоры живут в нативной памяти, сюда приходят
 * их номера, и освобождать их нужно явно: сборщик мусора о них не знает.
 *
 * Ошибки ORT приходят исключением [IllegalStateException] с его же текстом, как и отказ моста
 * от тензора не той формы или не того типа: так он не пишет и не читает мимо памяти ORT.
 */
internal object Ort {
    /** Мост загрузился и рантайм нашёлся. Нет — проверять текст на этом телефоне нечем. */
    val ready: Boolean by lazy {
        runCatching {
            // Сначала сам рантайм: мост открывает его по имени и должен найти уже загруженным.
            System.loadLibrary("onnxruntime")
            System.loadLibrary("ort")
            start()
        }.getOrDefault(false)
    }

    @JvmStatic private external fun start(): Boolean

    /** Открывает модель. Держит в памяти столько, сколько она весит, — до [close]. */
    @JvmStatic external fun open(path: String, threads: Int): Long

    @JvmStatic external fun close(session: Long)

    @JvmStatic external fun inputs(session: Long): Array<String>

    @JvmStatic external fun outputs(session: Long): Array<String>

    /** Тензор int64 формы [shape]. */
    @JvmStatic external fun tensor(data: LongArray, shape: LongArray): Long

    /** Прогон: тензоры [values] на входы [names], на выходе — тензоры [wanted] по порядку. */
    @JvmStatic external fun run(session: Long, names: Array<String>, values: LongArray, wanted: Array<String>): LongArray

    /** Тензор float32 формы [shape]. */
    @JvmStatic external fun tensorFloat(data: FloatArray, shape: LongArray): Long

    /** Форма тензора. */
    @JvmStatic external fun shape(value: Long): LongArray

    /** Все числа float-тензора подряд. */
    @JvmStatic external fun floats(value: Long): FloatArray

    /** Номер самого большого числа в каждой строке float-тензора — по строке на позицию. */
    @JvmStatic external fun argmax(value: Long): IntArray

    @JvmStatic external fun release(value: Long)
}

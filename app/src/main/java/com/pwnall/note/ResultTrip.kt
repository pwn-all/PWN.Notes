package com.pwnall.note

/**
 * Отлучка за ответом в заметку — снимок, файл, запрос разрешения. Только она не запирает заметку и хранилище при
 * уходе в фон, и только если вернулись вовремя.
 *
 * Флаг снимается при возвращении (ON_START/ON_RESUME) — но лишь если после запуска окно и правда уходило в паузу.
 * Камеру запускают и прямо из ответа на запрос разрешения: это случается до ON_RESUME того же возвращения, и
 * снятый там флаг отпустил бы уход в камеру как обычный уход — замок, и снимок пропадал вместе с редактором.
 */
class ResultTrip {
    /** Ушли (или вот-вот уйдём) за ответом. */
    var awaiting = false
        set(value) {
            field = value
            if (value) left = false
        }

    /** После запуска окно уже уходило в паузу: следующее возвращение — из этой отлучки. */
    private var left = false

    /** Момент ухода в фон — по нему решаем, не затянулся ли поход в камеру. */
    private var backgroundedAt = 0L

    /** Часы без сна ([android.os.SystemClock.uptimeMillis]) в момент ухода: отстали от [backgroundedAt] — телефон спал. */
    private var awakeAt = 0L

    /** Когда засчитали возвращение вовремя. */
    private var acceptedAt = Long.MIN_VALUE / 2

    fun paused(now: Long, awake: Long = now) {
        backgroundedAt = now
        awakeAt = awake
        if (awaiting) left = true
    }

    /**
     * Экран гас, пока ждали ответа: возвращение — как после долгой отлучки. true — весть опоздала, и возвращение уже
     * засчитано вовремя: пора запереть. Так с Android 14: закэшированному процессу её доставляют только по возвращении.
     */
    fun screenOff(now: Long): Boolean {
        backgroundedAt = Long.MIN_VALUE / 2
        return (now - acceptedAt <= LATE_MS).also { acceptedAt = Long.MIN_VALUE / 2 }
    }

    /** Окно снова на экране. true — отлучка за ответом затянулась дольше [grace]: пора запереть. */
    fun resumed(now: Long, grace: Long, awake: Long = now): Boolean {
        if (awaiting && !left) return false
        // Телефон засыпал — значит, экран гас, и ждать опоздавшей вести ([screenOff]) незачем.
        val slept = (now - backgroundedAt) - (awake - awakeAt) > SLEEP_MS
        val tooLong = awaiting && (now - backgroundedAt > grace || slept)
        if (awaiting && !tooLong) acceptedAt = now
        awaiting = false
        return tooLong
    }
}

/** Сколько сна за отлучку значит «экран гас»: с включённым экраном телефон не засыпает вовсе. */
private const val SLEEP_MS = 1_000L

/** Насколько весть о погасшем экране опаздывает к возвращению. */
private const val LATE_MS = 5_000L

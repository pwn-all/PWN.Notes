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

    fun paused(now: Long) {
        backgroundedAt = now
        if (awaiting) left = true
    }

    /** Экран погас, пока ждали ответа: возвращение — как после долгой отлучки. */
    fun screenOff() {
        backgroundedAt = Long.MIN_VALUE / 2
    }

    /** Окно снова на экране. true — отлучка за ответом затянулась дольше [grace]: пора запереть. */
    fun resumed(now: Long, grace: Long): Boolean {
        if (awaiting && !left) return false
        val tooLong = awaiting && now - backgroundedAt > grace
        awaiting = false
        return tooLong
    }
}

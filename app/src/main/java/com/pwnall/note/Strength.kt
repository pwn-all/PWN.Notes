package com.pwnall.note

import com.pwnall.note.vault.Slots
import java.text.Normalizer
import kotlin.math.log2
import kotlin.math.pow

/**
 * Оценка стойкости секрета хранилища: сколько бит перебора он стоит и как это назвать человеку.
 * Правила выбора секрета: ПИН не короче [PIN_MIN_DIGITS] цифр или пароль не короче
 * [PASSWORD_MIN_CHARS] знаков; дальше решает человек, а шкала под полем говорит, что он выбрал.
 * Мерится то, что войдёт в ключ ([Slots.normalizeSecret]): цифры любой письменности — латинские, и
 * «пароль» ۱۳۵۷۹۲۴۶ — тот же ПИН 13579246, а не восемь редких знаков; буква со знаком над ней — одна, а не две.
 *
 * shortcut: оценка по алфавиту и длине с штрафами за повторы и последовательности, без словаря.
 * Словарные пароли она переоценивает; станет важно — zxcvbn-подобный список частых паролей.
 */
object Strength {
    /** Только для нового секрета: хранилище с прежним ПИН короче открывается им и дальше. */
    const val PIN_MIN_DIGITS = 8
    const val PASSWORD_MIN_CHARS = 8

    /** Ниже [WEAK_BITS] — слабый, ниже [STRONG_BITS] — средний, дальше — сильный. */
    const val WEAK_BITS = 36.0
    const val STRONG_BITS = 60.0

    enum class Level { WEAK, FAIR, STRONG }

    class Estimate(val bits: Double, val level: Level, val pin: Boolean)

    fun isPin(secret: CharSequence): Boolean = secret.isNotEmpty() && Slots.foldDigits(secret).all { it in '0'..'9' }

    /**
     * Годится ли секрет вообще: ПИН из [PIN_MIN_DIGITS] цифр или пароль из [PASSWORD_MIN_CHARS] знаков. Без
     * [pinAllowed] (пароль заметки) и цифры — пароль: не короче [PASSWORD_MIN_CHARS].
     */
    fun acceptable(secret: CharSequence, pinAllowed: Boolean = true): Boolean = normalized(secret).let {
        if (pinAllowed && isPin(it)) it.length >= PIN_MIN_DIGITS else it.length >= PASSWORD_MIN_CHARS
    }

    fun of(secret: CharSequence): Estimate = estimate(normalized(secret))

    private fun normalized(secret: CharSequence) = Normalizer.normalize(Slots.foldDigits(secret), Normalizer.Form.NFC)

    private fun estimate(secret: String): Estimate {
        if (secret.isEmpty()) return Estimate(0.0, Level.WEAK, pin = false)
        var alphabet = 0
        if (secret.any { it in '0'..'9' }) alphabet += 10
        if (secret.any { it in 'a'..'z' }) alphabet += 26
        if (secret.any { it in 'A'..'Z' }) alphabet += 26
        if (secret.any { it.code in 33..126 && !it.isLetterOrDigit() }) alphabet += 33
        if (secret.any { it.code > 126 }) alphabet += 40
        val distinct = secret.toSet().size
        // Повторы одного знака и ряды вроде 1234 или abcd перебираются первыми: считаем их за один знак.
        var effective = 1
        for (i in 1 until secret.length) {
            val step = secret[i] - secret[i - 1]
            val previousStep = if (i >= 2) secret[i - 1] - secret[i - 2] else Int.MIN_VALUE
            if (!(step == 0 || (step == previousStep && step in -1..1))) effective++
        }
        val length = minOf(effective, distinct * 2).coerceAtLeast(1)
        val bits = length * log2(alphabet.toDouble())
        val level = when {
            bits < WEAK_BITS -> Level.WEAK
            bits < STRONG_BITS -> Level.FAIR
            else -> Level.STRONG
        }
        return Estimate(bits, level, isPin(secret))
    }

    /** Сколько секунд занял бы полный перебор при [guessesPerSecond] попыток в секунду. */
    fun crackSeconds(bits: Double, guessesPerSecond: Double = GUESSES_PER_SECOND): Double =
        2.0.pow(bits) / guessesPerSecond

    /**
     * Argon2id на 64 МиБ: порядка десяти тысяч попыток в секунду на одной видеокарте с 16 ГБ памяти.
     * Порядок величины, не прогноз: шкала должна отличать часы от веков, а не дни от недель.
     */
    const val GUESSES_PER_SECOND = 1e4
}

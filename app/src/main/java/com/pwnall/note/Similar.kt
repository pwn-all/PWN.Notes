package com.pwnall.note

import kotlin.math.ln

/**
 * Похожие заметки без единой модели.
 *
 * Это BM25 — тот же способ ранжирования, который стоит внутри Lucene, Elasticsearch и
 * полнотекстового поиска SQLite. Ноль мегабайт весов, ноль зависимостей, работает одинаково
 * на флагмане и на телефоне 2018 года, и результат объясним: заметки похожи, потому что в них
 * встречаются одни и те же редкие слова.
 *
 * Это осознанно вместо эмбеддингов: связку «локальная модель + вектора» можно завести позже
 * отдельным приложением-спутником (раздел 7 конкурентного отчёта), но 70% пользы «похожих»
 * даёт статистика, которой тридцать лет, и стоит она ничего.
 *
 * shortcut: индекс считается заново на каждый вызов, за один проход по всем заметкам.
 * На тысячах заметок это единицы миллисекунд. Если станет заметно, следующий шаг —
 * хранить обратный индекс в таблице, а не ускорять этот цикл.
 */

/** Слова длиннее этого не бывают полезны, короче — не бывают различающими. */
private const val MIN_TOKEN = 3
private const val MAX_TOKEN = 40

/** Классические параметры BM25. k1 — насыщение по частоте, b — поправка на длину. */
private const val K1 = 1.5
private const val B = 0.75

/** Сколько слов заметки участвуют в сравнении. Дальше начинается хвост без пользы. */
private const val MAX_TERMS = 400

/** Разбор текста на слова. Буквы, их огласовки и цифры любого алфавита, всё остальное — разделитель. */
internal fun tokenize(text: String): List<String> = text
    .lowercase()
    .split(Regex("[^\\p{L}\\p{M}\\p{N}]+"))
    .filter { it.length in MIN_TOKEN..MAX_TOKEN }

/** Найденная похожая заметка и её вес. Вес нужен только для сортировки, показывать его нечего. */
data class Similarity(val note: Note, val score: Double)

/**
 * Заметки, похожие на [target]. Из выдачи исключены сама заметка, защищённые и скрытые
 * (их текст мы не индексируем), шаблоны и всё, что лежит в корзине.
 */
fun similarNotes(target: Note, all: List<Note>, limit: Int = 5): List<Similarity> {
    val query = tokenize(target.plain.ifBlank { target.preview } + " " + target.title)
        .distinct()
        .take(MAX_TERMS)
    if (query.isEmpty()) return emptyList()

    val corpus = all.filter {
        it.id != target.id && it.deletedAt == 0L && !it.encrypted && !it.template
    }
    if (corpus.isEmpty()) return emptyList()

    val documents = corpus.map { note -> note to tokenize(note.title + " " + note.plain) }
    val averageLength = documents.sumOf { it.second.size }.toDouble() / documents.size
    if (averageLength <= 0) return emptyList()

    // Сколько документов содержит слово — по нему считается, насколько слово редкое.
    val containing = HashMap<String, Int>()
    documents.forEach { (_, tokens) ->
        tokens.toHashSet().forEach { token -> containing[token] = (containing[token] ?: 0) + 1 }
    }
    val total = documents.size.toDouble()

    return documents.map { (note, tokens) ->
        val counts = HashMap<String, Int>()
        tokens.forEach { counts[it] = (counts[it] ?: 0) + 1 }
        val length = tokens.size.toDouble()
        var score = 0.0
        query.forEach { term ->
            val frequency = counts[term] ?: return@forEach
            val documentsWith = containing[term] ?: return@forEach
            // Классическая IDF с плюс-единицей: слово, которое есть везде, веса не добавляет.
            val idf = ln(1.0 + (total - documentsWith + 0.5) / (documentsWith + 0.5))
            val saturated = frequency * (K1 + 1) / (frequency + K1 * (1 - B + B * length / averageLength))
            score += idf * saturated
        }
        Similarity(note, score)
    }.filter { it.score > 0 }
        .sortedByDescending { it.score }
        .take(limit)
}

/**
 * Метка, которую стоит предложить заметке: самая частая среди похожих. Если заметке уже
 * назначена метка или похожих нет — предлагать нечего.
 */
fun suggestTag(target: Note, similar: List<Similarity>): String {
    if (target.tags.isNotEmpty()) return ""
    return similar.flatMap { it.note.tags }
        .groupingBy { it }
        .eachCount()
        .maxByOrNull { it.value }
        ?.takeIf { it.value > 1 }
        ?.key
        .orEmpty()
}

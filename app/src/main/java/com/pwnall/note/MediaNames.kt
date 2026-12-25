package com.pwnall.note

import java.net.URLEncoder

/*
 * Имена вложений — все правила в одном месте. Своё имя — UUID с расширением из букв и цифр, но 3.x брал расширение из
 * чужого имени файла как есть, и до сих пор живут «….03 стр 1», «….2 (final)», «….v2\итог»: с пробелами, скобками,
 * кавычками, обратной чертой, процентами, переводом строки. Переименовать их нельзя: на них ссылаются и защищённые
 * заметки, чьё тело без пароля не переписать. Поэтому строку [Note.media] не режут по пробелам сами ([namesOf]), имя в
 * сыром JSON ищут через [mentions], а в адрес и наружу пишут через [mediaPath] и [outsideName].
 */

/** Файлы заметки для [Note.media]: вложения блоков и снимок фона. */
fun mediaOf(blocks: List<Block>, bgPhoto: String): String =
    readableFiles((blocks.map { it.file } + bgPhoto).filter { it.isNotBlank() }.joinToString(" "))

/**
 * Расширение для имени вложения из чужого имени файла или типа. Имена в [Note.media] идут через
 * пробел, а `.enc` на конце значит «зашифрован»: «Отчёт v1.2 final» или «кошелёк.enc» как есть
 * сломали бы и то и другое, а «Папка.v2/картинка» — ещё и путь.
 */
fun mediaExtension(raw: String): String =
    raw.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.take(10).lowercase()
        .ifEmpty { "bin" }.let { if (it == "enc") "bin" else it }

/**
 * Имя вложения, пришедшее снаружи — из чужой выгрузки или пакета синхронизации, — годится ли как
 * имя записи. Своё приложение зовёт вложения UUID с расширением, поэтому разделитель пути, `..` или
 * пустота в имени означают не файл, а попытку обмануть хранилище: прежде такое имя выводило запись из
 * папки вложений к самой базе заметок. false — писать по нему нельзя.
 *
 * Обратная черта в Android — просто знак имени, и у вложений 3.x она бывает: расширение тот брал из чужого имени как
 * есть («Отчёт.v2\итог»). Не проходит только `..` между чертами: копию распаковывают и в Windows, где это путь.
 */
fun validMediaName(name: String): Boolean =
    name.isNotEmpty() && name.length <= 255 && name.none { it == '/' || it == '\u0000' } &&
        name.split('\\').none { it == "." || it == ".." }

/** Начало своего имени — [java.util.UUID] и точка; у ввезённого впереди ещё `imp-`. */
private val OWN_NAME = Regex("(?:imp-)?[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.")

/**
 * Имена файлов из строк вида [Note.media]: имена в ней идут через пробел, а пробел бывает и в самом имени, поэтому
 * такое узнаётся по [present] — тому, что лежит в хранилище. Слово, которое само лежит вложением, — всегда оно само:
 * присланный файл «a.jpg b.jpg» не выдаст себя за два чужих. Чего в [present] нет, то всё равно названо: продолжение
 * своего имени — вместе с началом, прочее — по словам.
 */
fun namesOf(media: Collection<String?>, present: Collection<String>): List<String> {
    val known = present.toHashSet()
    val spaced = known.filter { ' ' in it }.groupBy { it.substringBefore(' ') }
    val names = LinkedHashSet<String>()
    media.filterNotNull().forEach { row ->
        val lost = StringBuilder()
        var own = false
        var at = 0
        while (at < row.length) {
            val word = row.substring(at, row.indexOf(' ', at).let { if (it < 0) row.length else it })
            val name = word.takeIf { it in known } ?: spaced[word].orEmpty()
                .filter { row.startsWith(it, at) && row.getOrElse(at + it.length) { ' ' } == ' ' }.maxByOrNull { it.length }
            if (name == null && own && !OWN_NAME.matchesAt(word, 0)) {
                lost.append(' ').append(word)
            } else {
                names += lost.trimEnd().toString()
                lost.clear()
                own = name == null && OWN_NAME.matchesAt(word, 0)
                if (name == null) lost.append(word) else names += name
            }
            at += (name ?: word).length + 1
        }
        names += lost.trimEnd().toString()
    }
    return names.filter { it.isNotBlank() }
}

/**
 * Какие из [names] названы в строках [media], как бы те ни читались: и слово, и имя с пробелами вокруг него. Строже
 * [namesOf], потому что стирать нельзя ничего, на что строка, может быть, ссылается.
 */
fun namedIn(media: Collection<String>, names: Collection<String>): Set<String> = names.filterTo(HashSet(), naming(media))

/** То же для имён, которые приходят по одному. */
fun naming(media: Collection<String>): (String) -> Boolean {
    val words = media.flatMapTo(HashSet()) { it.split(' ') }
    val joined by lazy { media.joinToString(" ", " ", " ") }
    return { it in words || ' ' in it && " $it " in joined }
}

/**
 * Встречается ли имя в сыром куске записи: в JSON кавычка, обратная черта и перевод строки экранированы, а тело заметки —
 * это JSON внутри JSON, и экранированы там дважды.
 */
internal fun String.mentions(name: String): Boolean =
    generateSequence(name) { json.encodeToString(it).removeSurrounding("\"") }.take(3).distinct().any { it in this }

/** Адрес вложения в Markdown: любой знак, который разметка поняла бы по-своему, — процентами. Обратно — по нему же. */
fun mediaPath(name: String): String =
    "media/" + URLEncoder.encode(name, "UTF-8").replace("+", "%20").replace("*", "%2A").replace("_", "%5F")

/** Имя вложения снаружи: открытое — без суффикса защищённой заметки, и без знаков, которых не терпят файлы Windows. */
fun outsideName(file: String): String = file.removeSuffix(".enc").replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")

/** Сколько знаков тела версии читается за раз: с запасом меньше окна курсора и в любой кодировке. */
const val BODY_CHUNK = 256 * 1024

/** Нахлёст соседних кусков: поле файла длиннее не бывает, и целиком оно попадёт хоть в один кусок. */
const val CHUNK_OVERLAP = 1024

/**
 * Поле файла в JSON блоков. Кавычка внутри строки JSON всегда экранирована — ключ не спутать с текстом. Имя
 * длиннее [CHUNK_OVERLAP] именем файла не бывает, а повтор без предела исчерпал бы стек разбора.
 */
private val FILE_FIELD = Regex("\"file\":\"((?:[^\"\\\\]|\\\\.){0,$CHUNK_OVERLAP})\"")

/**
 * Имена файлов в JSON блоков длиной [size] знаков, прочитанном кусками через [read] (с какого знака,
 * сколько). Без разбора JSON целиком: тело версии с рисунками бывает в десятки мегабайт.
 */
inline fun filesInJson(size: Int, chunk: Int = BODY_CHUNK, read: (from: Int, count: Int) -> String?): Set<String> {
    val names = LinkedHashSet<String>()
    var from = 0
    while (from < size) {
        names += filesIn(read(from, chunk + CHUNK_OVERLAP) ?: break)
        from += chunk
    }
    return names
}

/** Имена файлов в куске JSON блоков. */
fun filesIn(part: String): List<String> = buildList {
    part.eachMatch(FILE_FIELD) { field ->
        runCatching { json.decodeFromString<String>("\"" + field.groupValues[1] + "\"") }.getOrNull()?.takeIf { it.isNotBlank() }?.let(::add)
    }
}

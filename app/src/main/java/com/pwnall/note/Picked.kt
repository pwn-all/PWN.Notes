package com.pwnall.note

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Файл модели для установки: имя, вес и как его прочесть — выбранный человеком или распакованный из архива. */
internal class Picked(val name: String, val size: Long, val open: () -> InputStream?)

/** Выбранные файлы — как есть. Архив модели ставит [installModelPack]. */
internal fun picked(context: Context, uris: List<Uri>): List<Picked> = uris.mapNotNull { uri ->
    val (name, size) = archiveInfo(context, uri) ?: return@mapNotNull null
    Picked(name, size) { context.contentResolver.openInputStream(uri) }
}

/** Распакованный файл, его SHA-256, посчитанный по ходу распаковки, и путь, под которым он лежал в архиве. */
internal class Unzipped(val file: File, val sha256: String, val path: String = file.name)

/**
 * Распаковывает zip в [dir] плоско. Имя из архива — только последней частью: «../» и абсолютные пути никуда не
 * уводят. Одинаковые имена (`det/inference.onnx` и `rec/inference.onnx`) получают приставкой свою папку. Вес и число
 * записей считаются тем же пределом, что у архива модели: мегабайт zip не развернётся в гигабайты на диске.
 * [input] не закрывается: за последней записью идёт оглавление архива, и его дочитывает тот, кто считает хэш файла.
 */
internal fun unzipFlat(input: InputStream, dir: File): List<Unzipped> {
    dir.mkdirs()
    val budget = UnpackBudget(MODEL_UNPACK_MAX_BYTES)
    val out = ArrayList<Unzipped>()
    val taken = HashSet<String>()
    var number = 0
    val zip = ZipInputStream(object : java.io.FilterInputStream(input) {
        override fun close() = Unit
    }.buffered(CHUNK))
    // Закрытие zip освобождает его распаковщик, а сам поток [input] остаётся открытым.
    zip.use {
        val data = budget.counted(zip)
        while (true) {
            val entry = zip.nextEntry ?: break
            budget.entry()
            if (entry.isDirectory) continue
            val parts = entry.name.split('/', '\\').filter { it.isNotEmpty() && it != "." && it != ".." }
            val base = parts.lastOrNull() ?: continue
            var name = base
            if (name in taken && parts.size > 1) name = "${parts[parts.size - 2]}_$base"
            // Номер идёт дальше, а не с начала: повторов бывает и двести тысяч.
            while (!taken.add(name)) name = "${number++}_$base"
            val file = File(dir, name)
            val hashing = Hashing(data)
            file.outputStream().use { hashing.copyTo(it, CHUNK) }
            out += Unzipped(file, hashing.hex(), parts.joinToString("/"))
        }
    }
    return out
}

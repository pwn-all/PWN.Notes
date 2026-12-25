package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class UnzipFlatTest {
    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z ->
            entries.forEach { (name, text) ->
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
    }.toByteArray()

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun имена_плоские_одинаковые_с_приставкой_папки_и_никуда_не_уводят() {
        val dir = Files.createTempDirectory("unzip").toFile()
        val files = unzipFlat(
            zip(
                "det/inference.onnx" to "det",
                "rec/inference.onnx" to "rec",
                "../../evil.txt" to "x",
                "/abs/path.yml" to "y",
                "LICENSE" to "l",
            ).inputStream(),
            dir,
        )
        assertEquals(listOf("inference.onnx", "rec_inference.onnx", "evil.txt", "path.yml", "LICENSE"), files.map { it.file.name })
        assertTrue("всё внутри папки распаковки", files.all { it.file.parentFile == dir })
        assertEquals("rec/inference.onnx", files[1].path)
        assertEquals("rec", files[1].file.readText())
        assertEquals(sha("rec".toByteArray()), files[1].sha256)
        dir.deleteRecursively()
    }

    @Test
    fun повтор_имени_не_ложится_поверх_прежнего_файла() {
        val dir = Files.createTempDirectory("unzip").toFile()
        // Номер, под который лёг бы повтор, в архиве бывает уже занят. Два `x` здесь — из-за косой черты: одинаковых имён ZipOutputStream не пишет.
        val files = unzipFlat(zip("x" to "1", "2_x" to "2", "/x" to "3", "0_x" to "4", "a/x" to "5", "/a/x" to "6").inputStream(), dir)
        assertEquals(listOf("1", "2", "3", "4", "5", "6"), files.map { it.file.readText() })
        dir.deleteRecursively()
    }

    /** Имена собирались заново на каждый файл: двести тысяч пустых держали установку десятки минут. */
    @Test(timeout = 20_000)
    fun много_пустых_файлов_распаковываются_за_линейное_время() {
        val dir = Files.createTempDirectory("unzip").toFile()
        assertEquals(40_000, unzipFlat(zip(*Array(40_000) { "$it" to "" }).inputStream(), dir).size)
        dir.deleteRecursively()
    }

    @Test
    fun поток_не_закрывается_оглавление_дочитывает_вызывающий() {
        var closed = false
        val input = object : java.io.ByteArrayInputStream(zip("a.txt" to "a")) {
            override fun close() {
                closed = true
            }
        }
        unzipFlat(input, Files.createTempDirectory("unzip").toFile())
        // За последней записью — оглавление архива: хэш всего файла досчитывает тот, кто открыл поток.
        assertFalse(closed)
    }
}

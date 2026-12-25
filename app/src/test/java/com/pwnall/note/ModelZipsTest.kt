package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ModelZipsTest {
    @Test
    fun каждый_zip_от_модели_каталога_и_совпадает_с_SHA256SUMS() {
        val known = STT_MODELS.map { it.repo } + GRAMMAR_MODELS.map { it.repo } + OCR_READERS.map { it.repo }
        assertTrue(MODEL_ZIPS.keys.filterNot { it in known }.toString(), MODEL_ZIPS.keys.all { it in known })
        // Справка к модели проверки обещает один файл: у каждой есть архив.
        assertEquals(emptyList<String>(), GRAMMAR_MODELS.map { it.repo } - MODEL_ZIPS.keys)
        // Тесты идут из папки модуля app: models/ — уровнем выше. Сами архивы — на Hugging Face, здесь их хэши.
        val sums = File("../models/SHA256SUMS").readLines().associate { it.substringAfter("  ") to it.substringBefore("  ") }
        assertEquals(sums.keys, MODEL_ZIPS.values.map { it.path }.toSet())
        MODEL_ZIPS.values.forEach { zip ->
            assertEquals(zip.path, sums[zip.path], zip.sha256)
            assertTrue(zip.path, zip.fileName.startsWith(zip.path.substringBefore('/') + "_"))
        }
    }
}

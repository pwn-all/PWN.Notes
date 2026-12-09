package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ModelPackTest {
    private val dir: File = Files.createTempDirectory("pack").toFile()

    private fun file(name: String, text: String, sha: String = "ab".repeat(32)) =
        name to Unzipped(File(dir, name).apply { writeText(text) }, sha)

    private val files = mapOf(file("det.onnx", "1234"), file("rec.yml", "CTCLabelDecode"))

    private fun manifest(type: String = "ocr", size: Long = 4, sha: String = "ab".repeat(32), format: Int = 1) = """
        {"format": $format, "type": "$type", "name": "PP-OCRv6_tiny", "languages": ["en"], "extra": 1,
         "files": [{"path": "det.onnx", "size": $size, "sha256": "$sha"}]}
    """

    @Test
    fun описание_сходится_с_файлами() {
        val (described, type) = checkedManifest(manifest(), files)!!
        assertEquals(PackType.OCR, type)
        assertEquals("PP-OCRv6_tiny", described.name)
    }

    @Test
    fun не_тот_вес_хэш_вид_формат_или_файла_нет_отказ() {
        assertNull(checkedManifest(manifest(size = 5), files))
        assertNull(checkedManifest(manifest(sha = "cd".repeat(32)), files))
        assertNull(checkedManifest(manifest(type = "music"), files))
        assertNull(checkedManifest(manifest(format = 2), files))
        assertNull(checkedManifest(manifest().replace("det.onnx", "gone.onnx"), files))
        assertNull(checkedManifest("{не json", files))
    }

    @Test
    fun без_описания_вид_угадывается_по_файлам() {
        val yml = mapOf("rec.yml" to "PostProcess:\n  name: CTCLabelDecode")
        assertEquals(PackType.DICTATION, guessType(listOf("encoder.int8.onnx", "tokens.txt")) { "" })
        assertEquals(PackType.OCR, guessType(listOf("det.onnx", "rec.onnx", "rec.yml")) { yml.getValue(it) })
        assertEquals(PackType.SPELLCHECK, guessType(listOf("encoder_model.onnx", "decoder_model.onnx", "tokenizer.json")) { "" })
        assertNull(guessType(listOf("photo.jpg")) { "" })
    }
}

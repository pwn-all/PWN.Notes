package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ModelPackTest {
    private val dir: File = Files.createTempDirectory("pack").toFile()

    private fun file(name: String, text: String, sha: String = "ab".repeat(32)) =
        Unzipped(File(dir, name).apply { writeText(text) }, sha)

    private val files = listOf(file("det.onnx", "1234"), file("rec.yml", "CTCLabelDecode"))

    private fun manifest(type: String = "ocr", size: Long = 4, sha: String = "ab".repeat(32), format: Int = 1) = """
        {"format": $format, "type": "$type", "name": "PP-OCRv6_tiny", "languages": ["en"], "extra": 1,
         "files": [{"path": "det.onnx", "size": $size, "sha256": "$sha"}]}
    """

    private fun checkedManifest(text: String, files: List<Unzipped>) =
        checkedManifest(File(dir, "model.json").apply { writeText(text) }, files)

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
        // У Whisper все файлы с именем модели впереди.
        assertEquals(PackType.DICTATION, guessType(listOf("base-encoder.int8.onnx", "base-decoder.int8.onnx", "base-tokens.txt")) { "" })
        assertEquals(PackType.OCR, guessType(listOf("det.onnx", "rec.onnx", "rec.yml")) { yml.getValue(it) })
        assertEquals(PackType.SPELLCHECK, guessType(listOf("encoder_model.onnx", "decoder_model.onnx", "tokenizer.json")) { "" })
        assertNull(guessType(listOf("photo.jpg")) { "" })
    }

    @Test
    fun описание_больше_предела_это_отказ_а_не_архив_без_описания() {
        assertNull(checkedManifest(manifest() + " ".repeat(2 shl 20), files))
    }

    @Test
    fun одинаковые_имена_различает_папка() {
        val det = Unzipped(File(dir, "inference.onnx").apply { writeText("1234") }, "ab".repeat(32), "det/inference.onnx")
        val rec = Unzipped(File(dir, "rec_inference.onnx").apply { writeText("123456") }, "cd".repeat(32), "rec/inference.onnx")
        val text = """
            {"format": 1, "type": "ocr", "name": "x", "files": [
              {"path": "det/inference.onnx", "size": 4, "sha256": "${det.sha256}"},
              {"path": "rec/inference.onnx", "size": 6, "sha256": "${rec.sha256}"}]}
        """
        assertEquals(PackType.OCR, checkedManifest(text, listOf(det, rec))?.second)
        assertNull("файлы перепутаны", checkedManifest(text, listOf(Unzipped(det.file, det.sha256, rec.path), Unzipped(rec.file, rec.sha256, det.path))))
    }

    @Test
    fun неудачная_замена_оставляет_прежнюю_модель() {
        val model = File(dir, "stt-model").apply { mkdirs() }
        File(model, "tokens.txt").writeText("прежняя")
        assertFalse(replaceModel(model, File(dir, "нет такой")))
        assertEquals("прежняя", File(model, "tokens.txt").readText())
        val staging = File(dir, "stt-model.new").apply { mkdirs() }
        File(staging, "tokens.txt").writeText("новая")
        assertTrue(replaceModel(model, staging))
        assertEquals("новая", File(model, "tokens.txt").readText())
        assertFalse(File(dir, "stt-model.old").exists())
    }

    @Test
    fun замена_оборвана_между_переименованиями_прежняя_модель_возвращается() {
        val model = File(dir, "ocr-model")
        val old = File(dir, "ocr-model.old").apply { mkdirs() }
        File(old, "rec.onnx").writeText("прежняя")
        dropReplaced(model)
        assertEquals("прежняя", File(model, "rec.onnx").readText())
        assertFalse(old.exists())
        // Новая уже встала — прежняя лишняя.
        old.mkdirs()
        dropReplaced(model)
        assertEquals("прежняя", File(model, "rec.onnx").readText())
        assertFalse(old.exists())
    }

    @Test
    fun одни_токены_не_модель_речи() {
        assertFalse(sttComplete(setOf("tokens")))
        assertFalse(sttComplete(setOf("model")))
        assertFalse(sttComplete(setOf("tokens", "encoder")))
        assertFalse(sttComplete(setOf("tokens", "encoder", "joiner")))
        assertTrue(sttComplete(setOf("tokens", "model")))
        assertTrue(sttComplete(setOf("tokens", "encoder", "decoder")))
        assertTrue(sttComplete(setOf("tokens", "encoder", "decoder", "joiner")))
        assertTrue(sttComplete(setOf("tokens", "preprocessor", "encoder", "uncached_decoder", "cached_decoder")))
    }
}

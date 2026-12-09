package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Исходники обязаны оставаться текстом.
 *
 * Нулевой байт внутри символьного литерала (набранный не escape-последовательностью,
 * а самим символом) компилятор принимает молча, но `file` после этого считает файл двоичным —
 * и `grep` с `rg` пропускают его без единого слова. Так `Import.kt`, где разбирается tar из
 * чужого архива, выпал разом из всех поисков по репозиторию: и из ручных, и из тех, которыми
 * ищут уязвимости. Проверка дешёвая, а пропажа файла из поиска не видна никак.
 */
class SourceTextTest {

    @Test
    fun `в исходниках нет управляющих символов`() {
        // Рабочий каталог юнит-тестов — модуль `app`.
        val roots = listOf("src/main/java", "src/test/java", "src/androidTest/java", "src/debug/java")
        val allowed = setOf('\n'.code, '\r'.code, '\t'.code)

        val sources = roots
            .map { File(it) }
            .filter { it.isDirectory }
            .flatMap { it.walkTopDown().filter { file -> file.isFile && file.extension == "kt" } }

        // Иначе сдвинувшийся рабочий каталог превратил бы проверку в молчаливое «всё хорошо».
        assertTrue("исходники не найдены из ${File("").absolutePath}", sources.size > 50)

        val offenders = sources
            .filter { file ->
                file.readBytes().any { byte ->
                    val code = byte.toInt() and 0xFF
                    code < 0x20 && code !in allowed
                }
            }
            .map { it.path }

        assertEquals(emptyList<String>(), offenders)
    }
}

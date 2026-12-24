package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Сработавшие напоминания наверху списка ([attentionFirst]): порядок флажков, обход фильтров, поиск,
 * шаблоны и флажки заметок, которых среди живых нет. И какие записи очереди сработать не успели ([overdue]).
 */
class AttentionTest {

    private fun note(
        id: String,
        plain: String = "",
        archived: Boolean = false,
        template: Boolean = false,
        pinned: Boolean = false,
        folderId: String = "",
    ) = Note(
        id = id,
        title = id,
        plain = plain,
        preview = plain.take(400),
        archived = archived,
        template = template,
        pinned = pinned,
        folderId = folderId,
        updatedAt = 1_000,
    )

    private fun alert(noteId: String, at: Long, place: Boolean = false) = Alert(noteId, at, place)

    /** Как в списке: видимое — после поиска и фильтра, наверх — из всех живых заметок. */
    private fun shown(all: List<Note>, alerts: List<Alert>, query: String = "", filter: Filter = Filter()) =
        attentionFirst(filterNotes(all, query, filter), all, alerts, query).map { it.id }

    @Test
    fun `пропущенные на выключенном телефоне — прошедшие по времени, без будущих и геозон`() {
        val queue = listOf(
            Alarms.Entry("прошло", at = 999),
            Alarms.Entry("сейчас", at = 1_000),
            Alarms.Entry("потом", at = 1_001),
            Alarms.Entry("место", lat = 1.0, lon = 2.0, radius = 50f),
        )
        assertEquals(listOf("прошло", "сейчас"), queue.overdue(now = 1_000).map { it.token })
    }

    @Test
    fun `сработавшие встают наверх в порядке флажков, остальные — как были и без повторов`() {
        val all = listOf(note("a"), note("b"), note("c"), note("d"))
        // Флажки приходят свежими сверху ([AlertDao.all]) — в этом порядке заметки и встают.
        val alerts = listOf(alert("c", at = 300), alert("a", at = 200, place = true))
        assertEquals(listOf("c", "a", "b", "d"), shown(all, alerts))
    }

    @Test
    fun `сработавшая встаёт выше закреплённых`() {
        val all = listOf(note("закреплена", pinned = true), note("обычная"))
        assertEquals(listOf("обычная", "закреплена"), shown(all, listOf(alert("обычная", at = 1))))
    }

    @Test
    fun `сработавшая встаёт наверх в обход фильтра`() {
        val all = listOf(note("в архиве", archived = true), note("в папке", folderId = "f1"), note("в корне"))
        // Архива в основном списке нет, а наверху он есть: ради этой заметки приложение и открыли.
        assertEquals(listOf("в архиве", "в папке", "в корне"), shown(all, listOf(alert("в архиве", at = 1))))
        // Открытая с прошлого раза папка не прячет заметку из корня.
        assertEquals(
            listOf("в корне", "в папке"),
            shown(all, listOf(alert("в корне", at = 1)), filter = Filter(folderId = "f1")),
        )
        // И открытый архив не прячет живую.
        assertEquals(
            listOf("в корне", "в архиве"),
            shown(all, listOf(alert("в корне", at = 1)), filter = Filter(archived = true)),
        )
    }

    @Test
    fun `шаблон наверх не встаёт никогда`() {
        val all = listOf(note("шаблон", template = true), note("первая"), note("вторая"))
        assertEquals(listOf("первая", "вторая"), shown(all, listOf(alert("шаблон", at = 2))))
        // Флажок шаблона пропускается, остальные действуют.
        assertEquals(listOf("вторая", "первая"), shown(all, listOf(alert("шаблон", at = 2), alert("вторая", at = 1))))
    }

    @Test
    fun `в поиске список отвечает на запрос, и сработавшие не всплывают`() {
        val all = listOf(note("a", plain = "игла"), note("b", plain = "игла"), note("c", plain = "сено"))
        val alerts = listOf(alert("b", at = 2), alert("c", at = 1))
        val visible = filterNotes(all, "игла")
        // Тот же самый список: найденная «b» не поднялась над «a», а не найденная «c» не добавилась.
        assertSame(visible, attentionFirst(visible, all, alerts, "игла"))
        assertEquals(listOf("a", "b"), shown(all, alerts, query = "игла"))
    }

    @Test
    fun `запрос из одних пробелов — не поиск, и сработавшие наверху`() {
        val all = listOf(note("a"), note("b"))
        assertEquals(listOf("b", "a"), shown(all, listOf(alert("b", at = 1)), query = "   "))
    }

    @Test
    fun `без флажков список тот же самый`() {
        val all = listOf(note("a"), note("b", archived = true), note("шаблон", template = true))
        val visible = filterNotes(all, "")
        assertSame(visible, attentionFirst(visible, all, emptyList(), ""))
        assertEquals(listOf("a"), visible.map { it.id })
    }

    @Test
    fun `флажок заметки, которой нет среди живых, ничего не меняет`() {
        // Флажок пережил заметку — она в корзине или стёрта: среди живых её нет, и наверху ей взяться неоткуда.
        val all = listOf(note("a"), note("b"))
        assertEquals(listOf("a", "b"), shown(all, listOf(alert("нет такой", at = 5))))
        assertEquals(listOf("b", "a"), shown(all, listOf(alert("нет такой", at = 5), alert("b", at = 1))))
    }
}

package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Хранилище, отложенное прерванным переносом: о нём спрашивают, пока человек не решил, и ни с чем другим не путают. */
class SetAsideTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `о каждом отложенном хранилище спрашивают, пока его не решили оставить`() {
        listOf("vault", "vault.creating", "vault.migrating", "notes.db").forEach { folder.newFile(it) }
        fun asked(kept: String?) = setAside(folder.root, kept).map { it.name }
        assertEquals(emptyList<String>(), asked(null))

        folder.newFile("vault.set-aside-1700000000000")
        assertEquals(listOf("vault.set-aside-1700000000000"), asked(null))
        assertEquals(emptyList<String>(), asked("vault.set-aside-1700000000000"))

        // Отложилось ещё одно — о прежнем решении оно ничего не знает.
        folder.newFile("vault.set-aside-1800000000000")
        assertEquals(2, asked("vault.set-aside-1700000000000").size)
    }
}

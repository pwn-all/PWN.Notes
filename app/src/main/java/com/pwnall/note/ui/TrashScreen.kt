package com.pwnall.note.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pwnall.note.Note
import com.pwnall.note.NotesVm
import com.pwnall.note.TITLE_MAX
import com.pwnall.note.R
import com.pwnall.note.asListDate
import com.pwnall.note.cut

/**
 * Корзина. Заметка попадает сюда вместо небытия и лежит месяц: удалить не то, что хотел,
 * — самая обычная ошибка, и она не должна быть окончательной.
 *
 * Защищённых заметок здесь нет по содержанию: ни заголовка, ни строчки текста мы прочесть
 * не можем, поэтому показывается только пометка и дата.
 */
@Composable
fun TrashScreen(vm: NotesVm, onBack: () -> Unit) {
    val trash by vm.trash.collectAsStateWithLifecycle()
    var confirmEmpty by remember { mutableStateOf(false) }
    var purging by remember { mutableStateOf<Note?>(null) }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        TallScreen(Modifier.padding(padding), head = {
            ScreenBar(stringResource(R.string.trash), onBack) {
                if (trash.isNotEmpty()) {
                    TextButton(onClick = { confirmEmpty = true }) {
                        Text(stringResource(R.string.empty_trash))
                    }
                }
            }

            Text(
                stringResource(R.string.trash_hint),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }) {
            if (trash.isEmpty()) {
                EmptyTrash()
            } else {
                LazyColumn(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp, 8.dp, 16.dp, 32.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(trash, key = { it.id }) { note ->
                        TrashCard(
                            note = note,
                            onRestore = { vm.restore(note) },
                            onPurge = { purging = note },
                        )
                    }
                }
            }
        }
    }

    purging?.let { note ->
        DeleteConfirm(
            title = stringResource(R.string.delete_note_q),
            message = stringResource(R.string.delete_note_msg),
            confirmLabel = stringResource(R.string.delete_forever),
            onDismiss = { purging = null },
        ) {
            purging = null
            vm.purge(note)
        }
    }

    if (confirmEmpty) {
        DeleteConfirm(
            title = stringResource(R.string.empty_trash),
            message = stringResource(R.string.empty_trash_msg),
            confirmLabel = stringResource(R.string.delete_forever),
            onDismiss = { confirmEmpty = false },
        ) {
            confirmEmpty = false
            vm.emptyTrash()
        }
    }
}

@Composable
private fun EmptyTrash() = EmptyHint(stringResource(R.string.trash_empty), Modifier.fillMaxSize())

@Composable
private fun TrashCard(note: Note, onRestore: () -> Unit, onPurge: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            // Заголовок, текст и дата — одна остановка TalkBack; кнопки остаются отдельными.
            .semantics(mergeDescendants = true) { }
            .padding(16.dp),
    ) {
        Text(
            note.title.take(TITLE_MAX).ifBlank { stringResource(R.string.untitled) },
            fontWeight = FontWeight.Medium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            if (note.encrypted) stringResource(R.string.protected_note) else note.preview.cut(120),
            modifier = Modifier.padding(top = 4.dp),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                note.deletedAt.asListDate(),
                modifier = Modifier.weight(1f),
                fontSize = 12.sp,
                // Крупным шрифтом кнопки занимают строку почти целиком: дата в несколько букв шириной тянулась бы вниз.
                maxLines = 1,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onRestore) { Text(stringResource(R.string.restore), fontSize = 13.sp) }
            TextButton(onClick = onPurge) {
                Text(
                    stringResource(R.string.delete_forever),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

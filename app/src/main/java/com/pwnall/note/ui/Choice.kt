package com.pwnall.note.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pwnall.note.R

/** Те же скругления, что у окон подтверждения: разными окна быть не должны. */
private val CHOICE_SHAPE = RoundedCornerShape(28.dp)
private val CARD_SHAPE = RoundedCornerShape(16.dp)

/**
 * Окно выбора: значок в кружке, заголовок, пояснение и карточки вариантов. Одно на все три
 * выбора — модель распознавания, движок и формат выгрузки, — чтобы отступы и поведение
 * не разъезжались, а появлялось окно так же, как остальные: подрастая, а не рывком.
 */
@Composable
fun ChoiceDialog(
    @DrawableRes icon: Int,
    title: String,
    onDismiss: () -> Unit,
    message: String? = null,
    /** Надпись на кнопке закрытия. Пусто — «Отмена»; где правки ложатся сразу, это «Готово». */
    dismissLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    Dialog(
        onDismissRequest = onDismiss,
        // Ширину считаем сами — как и в [PopupDialog]: системная фиксирована и карточкам тесно.
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        AnimatedVisibility(
            visible = shown,
            enter = fadeIn(tween(120)) +
                scaleIn(tween(220, easing = FastOutSlowInEasing), initialScale = 0.88f),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .widthIn(max = 400.dp)
                    .clip(CHOICE_SHAPE)
                    .background(AlertDialogDefaults.containerColor)
                    // Окно своё, не AlertDialog: заголовок для TalkBack при появлении задаём сами.
                    .semantics { paneTitle = title }
                    .padding(20.dp),
            ) {
                // Листается всё, кроме кнопки, как и в [PopupDialog]: карточек бывает больше, чем влезает на лежачий экран.
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painterResource(icon),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                        Text(
                            title,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = 14.dp),
                        )
                    }
                    if (message != null) {
                        Text(
                            message,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 14.dp),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    content()
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text(dismissLabel ?: stringResource(R.string.cancel)) }
                }
            }
        }
    }
}

/**
 * Карточка выбора. Слева, если есть, значок в кружке, дальше название, цветная строка
 * с подробностями и серая с уточнением. Справа стрелка, а у выбранного — галочка и, если есть
 * что убирать с диска, кнопка «Удалить».
 *
 * Галочка справа стоит у любого выбранного: одной заливки мало — в тёмной теме её почти не
 * видно, а понять, что уже выбрано, надо с первого взгляда. [selectedLabel] добавляет к ней
 * слово, когда «выбрано» значит что-то большее — например, что модель лежит на диске.
 *
 * Удаление живёт вне нажимаемой части карточки: внутри оно слилось бы с ней в один элемент,
 * и TalkBack не смог бы нажать его отдельно — а промахнуться пальцем стоило бы модели.
 */
@Composable
fun ChoiceRow(
    title: String,
    onClick: () -> Unit,
    @DrawableRes icon: Int? = null,
    meta: String? = null,
    subtitle: String? = null,
    /**
     * Участвует ли карточка в выборе. `null` — не участвует вовсе: строка «Выгрузить в PDF»
     * это действие, и объявлять её «не выбрана» значит мешать, а не помогать.
     */
    selected: Boolean? = null,
    selectedLabel: String? = null,
    // Длинные имена моделей переносом расползаются на три строки: середину лучше свернуть.
    titleSingleLine: Boolean = false,
    onDelete: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(CARD_SHAPE)
            .background(
                if (selected == true) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                // Отметку о выборе рисует галочка и заливка — ни то, ни другое TalkBack не
                // читает. Без этого свойства незрячий слышит список одинаковых строк и не
                // узнаёт, какая из них стоит сейчас.
                .semantics(mergeDescendants = true) { selected?.let { this.selected = it } }
                .clickable(role = Role.Button, onClick = onClick)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(icon),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            // На заливке выбранной карточки — цвета для неё, а не для обычной подложки.
            val onCard = if (selected == true) MaterialTheme.colorScheme.onPrimaryContainer else null
            Column(Modifier.weight(1f).padding(start = if (icon != null) 12.dp else 0.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        fontWeight = FontWeight.Medium,
                        color = onCard ?: MaterialTheme.colorScheme.onSurface,
                        maxLines = if (titleSingleLine) 1 else Int.MAX_VALUE,
                        overflow = if (titleSingleLine) TextOverflow.MiddleEllipsis
                        else TextOverflow.Clip,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (selected == true && selectedLabel != null) {
                        Row(
                            Modifier
                                .padding(start = 8.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                selectedLabel,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                }
                if (meta != null) {
                    Text(
                        meta,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                if (subtitle != null) {
                    Text(
                        subtitle,
                        fontSize = 12.sp,
                        color = onCard ?: MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            when {
                selected == true && selectedLabel == null -> Icon(
                    painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                selected != true && onDelete == null -> Icon(
                    painterResource(R.drawable.ic_back),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp).rotate(180f),
                )
            }
        }
        if (onDelete != null) {
            Box(
                Modifier
                    .width(1.dp)
                    .height(48.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant)
            )
            Column(
                Modifier
                    .semantics(mergeDescendants = true) { }
                    .clickable(role = Role.Button, onClick = onDelete)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    painterResource(R.drawable.ic_trash),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    stringResource(R.string.delete),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

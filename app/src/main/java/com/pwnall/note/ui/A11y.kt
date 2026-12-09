package com.pwnall.note.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics

/**
 * Текст, который TalkBack читает сам, когда он появился или поменялся: ошибка под полем, «сохранено»,
 * обратный отсчёт паузы. Вежливо — после того, что читается сейчас, не перебивая.
 */
fun Modifier.liveStatus(): Modifier = semantics { liveRegion = LiveRegionMode.Polite }

/** Заголовок экрана или раздела: по ним TalkBack прыгает жестом «к следующему заголовку». */
fun Modifier.headingText(): Modifier = semantics { heading() }

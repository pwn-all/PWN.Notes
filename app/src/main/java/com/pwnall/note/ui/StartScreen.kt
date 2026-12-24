package com.pwnall.note.ui

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pwnall.note.R

/** Пропорции img_lake_scene.xml. */
private const val SCENE_ASPECT = 400f / 276f

@Composable
fun StartScreen(onStart: () -> Unit) {
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
    // Пейзаж рисуется во всю ширину, поэтому его высота задана шириной экрана.
    // 420dp — это шапка с кнопкой плюс запас: если столько не остаётся, весь
    // свободный ход отдаём пейзажу, иначе на низких экранах текст ложится на горы.
    val roomy = maxHeight - maxWidth / SCENE_ASPECT > 420.dp
    // Не меньше окна — свободное место делят веса, — а не поместилось (низкое окно, крупный шрифт) — прокручивается.
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(if (roomy) 24.dp else 12.dp))
        // На высоких экранах свободное место делится между шапкой и пейзажем,
        // иначе заголовок прижимается к статус-бару.
        if (roomy) Spacer(Modifier.weight(0.32f))
        Box(
            Modifier
                .size(84.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_feather),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(44.dp),
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(
            stringResource(R.string.app_name),
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.headingText(),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(R.string.start_tagline),
            textAlign = TextAlign.Center,
            fontSize = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val background = MaterialTheme.colorScheme.background
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(top = 4.dp)
                .clipToBounds()
                .clearAndSetSemantics { },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Image(
                painterResource(R.drawable.img_lake_scene),
                contentDescription = null,
                modifier = Modifier.fillMaxWidth(),
                alignment = Alignment.BottomCenter,
                contentScale = ContentScale.FillWidth,
            )
            // Пейзаж растворяется в фоне сверху и снизу: без этого у кнопки и под
            // подзаголовком видна линия обреза картинки.
            Spacer(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(20.dp)
                    .background(Brush.verticalGradient(listOf(background, Color.Transparent)))
            )
            Spacer(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(36.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, background)))
            )
        }
        Button(
            onClick = onStart,
            modifier = Modifier
                .padding(horizontal = 48.dp)
                .fillMaxWidth()
                .heightIn(min = BUTTON_HEIGHT),
        ) {
            Text(stringResource(R.string.start_button))
        }
        Spacer(Modifier.height(32.dp))
    }
    }
}

@Composable
fun EmptyHint(text: String, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_feather),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(12.dp))
        // Пустой список появляется в ответ на поиск, фильтр или очистку корзины — TalkBack скажет об этом сам.
        Text(
            text,
            color = LocalNoteInk.current(MaterialTheme.colorScheme.onSurfaceVariant),
            textAlign = TextAlign.Center,
            modifier = Modifier.liveStatus(),
        )
    }
}

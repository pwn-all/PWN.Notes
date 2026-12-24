package com.pwnall.note.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.pwnall.note.Block
import com.pwnall.note.BlockType
import com.pwnall.note.R
import com.pwnall.note.geoKey
import java.util.Locale
import kotlin.math.roundToInt

/** Координаты пишем без учёта языка, иначе разделителем станет запятая и ссылка развалится. */
fun formatCoordinates(latitude: Double, longitude: Double): String =
    String.format(Locale.US, "%.6f, %.6f", latitude, longitude)

fun hasLocationPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

fun locationBlock(location: Location): Block = Block(
    type = BlockType.LOCATION,
    latitude = location.latitude,
    longitude = location.longitude,
    altitude = location.altitude.takeIf { location.hasAltitude() },
    accuracy = location.accuracy.takeIf { location.hasAccuracy() },
    createdAt = System.currentTimeMillis(),
)

/**
 * Схему `geo:` понимают Google Maps, Organic Maps, Яндекс.Карты, OsmAnd, Maps.me, HERE WeGo и
 * прочие — поэтому вместо списка захардкоженных пакетов отдаём системный выбор приложения.
 * Точку дублируем в параметре `q`, иначе часть приложений открывает просто область карты. Записана она, как и в выгрузке,
 * обычными цифрами: у экватора само число напечаталось бы как `1.0E-5`.
 */
internal fun mapsAddress(block: Block): String = geoKey(block).let { "geo:$it?q=$it" }

fun mapsIntent(block: Block): Intent = Intent(Intent.ACTION_VIEW, mapsAddress(block).toUri())

fun hasMapApp(context: Context, intent: Intent): Boolean =
    intent.resolveActivity(context.packageManager) != null

@Composable
fun LocationBlockView(block: Block, onDelete: (() -> Unit)?, onNoMapApp: () -> Unit) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val coordinates = formatCoordinates(block.latitude, block.longitude)
    val openLabel = stringResource(R.string.open_in_maps)
    val copied = stringResource(R.string.coordinates_copied)

    fun open() {
        val intent = mapsIntent(block)
        if (hasMapApp(context, intent)) {
            context.startActivity(Intent.createChooser(intent, openLabel))
        } else {
            onNoMapApp()
        }
    }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            // Один узел: координаты, точность и высота читаются вместе, нажатие объявлено как «Открыть на карте».
            .semantics(mergeDescendants = true) {}
            .clickable(role = Role.Button, onClickLabel = openLabel) { open() }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_location),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(22.dp),
            )
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(coordinates, color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp)
            Text(
                buildList {
                    block.accuracy?.let { add(stringResource(R.string.accuracy_meters, it.roundToInt())) }
                    block.altitude?.let { add(stringResource(R.string.altitude_meters, it.roundToInt())) }
                }.joinToString(" · "),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (onDelete != null) Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(TOUCH_TARGET)) {
                Icon(
                    painterResource(R.drawable.ic_more),
                    contentDescription = stringResource(R.string.menu),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ActionMenu(
                menu,
                { menu = false },
                listOf(
                    MenuAction(R.drawable.ic_open, openLabel, onClick = ::open),
                    MenuAction(R.drawable.ic_copy, stringResource(R.string.copy_coordinates)) {
                        // Где человек бывает — не для превью буфера и не для подсказок клавиатуры.
                        val clip = ClipData.newPlainText(copied, coordinates).markSensitive()
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                    },
                    MenuAction(R.drawable.ic_trash, stringResource(R.string.delete_location), danger = true, onClick = onDelete),
                ),
            )
        }
    }
}

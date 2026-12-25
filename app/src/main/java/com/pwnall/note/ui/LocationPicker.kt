package com.pwnall.note.ui

import android.os.SystemClock
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.location.GnssStatusCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import com.pwnall.note.R
import kotlin.math.roundToInt

/** Живое состояние приёмника, пока открыта панель. */
private data class FixState(
    val location: Location? = null,
    val satellitesTotal: Int = 0,
    val satellitesUsed: Int = 0,
    /** Средний C/N0 по спутникам в решении, дБ-Гц. Ноль — данных ещё нет. */
    val signalDbHz: Float = 0f,
)

private enum class SignalLevel(val label: Int, val bars: Int) {
    NONE(R.string.signal_weak, 0),
    WEAK(R.string.signal_weak, 1),
    FAIR(R.string.signal_fair, 2),
    GOOD(R.string.signal_good, 3),
    STRONG(R.string.signal_strong, 4),
}

/**
 * Качество сигнала. Если приёмник отдаёт C/N0 — считаем по нему, это честная характеристика
 * приёма. Если спутников не видно (сеть, Wi-Fi, эмулятор), судим по заявленной точности.
 */
private fun signalLevel(state: FixState): SignalLevel = when {
    state.signalDbHz >= 35f -> SignalLevel.STRONG
    state.signalDbHz >= 28f -> SignalLevel.GOOD
    state.signalDbHz >= 20f -> SignalLevel.FAIR
    state.signalDbHz > 0f -> SignalLevel.WEAK
    state.location == null -> SignalLevel.NONE
    else -> when (state.location.accuracy) {
        in 0f..10f -> SignalLevel.STRONG
        in 10f..30f -> SignalLevel.GOOD
        in 30f..100f -> SignalLevel.FAIR
        else -> SignalLevel.WEAK
    }
}

/** Насколько старую точку ещё считаем нынешним местом. */
private const val LAST_FIX_MAX_AGE_NS = 2L * 60 * 1_000_000_000

/** Точность у свежего решения обычно лучше — её и держим. */
private fun better(current: Location?, candidate: Location): Boolean {
    if (current == null) return true
    if (candidate.time - current.time > 10_000) return true
    if (!candidate.hasAccuracy()) return false
    if (!current.hasAccuracy()) return true
    return candidate.accuracy <= current.accuracy
}

/**
 * Панель перед тем, как закрепить место: спутники, качество сигнала, высота и точность
 * обновляются вживую, пока она открыта. Пользователь решает, достаточно ли хорошо решение.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("DEPRECATION")
fun LocationPickerSheet(onPin: (Location) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    var state by remember { mutableStateOf(FixState()) }
    // Выключено на самом телефоне: ждать нечего, пока человек не включит.
    var off by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val manager = context.getSystemService(LocationManager::class.java)
        // Проверка развёрнута здесь, а не спрятана в helper: так её видит и линт.
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (manager == null || !granted) {
            return@DisposableEffect onDispose { }
        }
        val executor = ContextCompat.getMainExecutor(context)

        // Компат-версия слушателя: её же ждёт LocationManagerCompat.requestLocationUpdates
        val listener = object : LocationListenerCompat {
            override fun onLocationChanged(location: Location) {
                if (better(state.location, location)) state = state.copy(location = location)
            }
            override fun onProviderEnabled(provider: String) { off = !LocationManagerCompat.isLocationEnabled(manager) }
            override fun onProviderDisabled(provider: String) { off = !LocationManagerCompat.isLocationEnabled(manager) }
        }
        off = !LocationManagerCompat.isLocationEnabled(manager)
        val gnss = object : GnssStatusCompat.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatusCompat) {
                val used = (0 until status.satelliteCount).filter { status.usedInFix(it) }
                val average = if (used.isEmpty()) 0f
                else used.map { status.getCn0DbHz(it) }.average().toFloat()
                state = state.copy(
                    satellitesTotal = status.satelliteCount,
                    satellitesUsed = used.size,
                    signalDbHz = average,
                )
            }
        }

        val request = LocationRequestCompat.Builder(1_000L)
            .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
            .build()

        // Выключенный тоже спрашиваем: включат, пока панель открыта, — ответит.
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).forEach { provider ->
            // Последняя известная точка показывается сразу, чтобы панель не была пустой. Давняя — нет: это место,
            // откуда человек уже уехал, а закрепить его можно было бы одним касанием.
            runCatching { manager.getLastKnownLocation(provider) }.getOrNull()?.takeIf {
                SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < LAST_FIX_MAX_AGE_NS
            }?.let {
                if (better(state.location, it)) state = state.copy(location = it)
            }
            runCatching {
                LocationManagerCompat.requestLocationUpdates(manager, provider, request, executor, listener)
            }
        }
        runCatching { LocationManagerCompat.registerGnssStatusCallback(manager, executor, gnss) }

        onDispose {
            // Снимать тем же слоем, каким ставили: до Android 10 compat регистрирует не наш
            // слушатель, а свою обёртку над ним, и голый removeUpdates не находит ничего.
            runCatching { LocationManagerCompat.removeUpdates(manager, listener) }
            runCatching { LocationManagerCompat.unregisterGnssStatusCallback(manager, gnss) }
        }
    }

    val fix = state.location
    val level = signalLevel(state)

    AppSheet(
        onDismissRequest = onCancel,
        sheetState = rememberModalBottomSheetState(),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_location),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                when {
                    fix != null -> formatCoordinates(fix.latitude, fix.longitude)
                    off -> stringResource(R.string.location_failed)
                    else -> stringResource(R.string.getting_location)
                },
                textAlign = TextAlign.Center,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(18.dp))

            FixRow(
                label = stringResource(R.string.satellites),
                value = if (state.satellitesTotal == 0) "—"
                else stringResource(R.string.satellites_used, state.satellitesUsed, state.satellitesTotal),
            )
            FixRow(stringResource(R.string.signal), stringResource(level.label)) {
                SignalBars(level.bars)
            }
            FixRow(
                label = stringResource(R.string.accuracy),
                value = fix?.takeIf { it.hasAccuracy() }
                    ?.let { stringResource(R.string.accuracy_meters, it.accuracy.roundToInt()) } ?: "—",
            )
            FixRow(
                label = stringResource(R.string.altitude),
                value = fix?.takeIf { it.hasAltitude() }
                    ?.let { stringResource(R.string.meters, it.altitude.roundToInt()) } ?: "—",
            )

            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.fillMaxWidth().padding(bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onCancel, modifier = Modifier.weight(1f).heightIn(min = BUTTON_HEIGHT)) {
                    Text(stringResource(R.string.cancel))
                }
                // Координаты меняются с каждым замером — вслух объявляется только то, что место нашлось.
                val waiting = stringResource(R.string.getting_location)
                Button(
                    onClick = {
                        if (fix != null) onPin(fix)
                        else runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                    },
                    enabled = fix != null || off,
                    // Высота — не меньше, а не ровно: при крупном шрифте подпись не обрезается.
                    modifier = Modifier.weight(1.4f).heightIn(min = BUTTON_HEIGHT).liveStatus(),
                ) {
                    if (fix != null) {
                        Text(stringResource(R.string.pin_place))
                    } else if (off) {
                        Text(stringResource(R.string.settings))
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp).semantics { contentDescription = waiting },
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FixRow(label: String, value: String, trailing: @Composable (() -> Unit)? = null) {
    // Подпись и значение читаются вместе: «Сигнал, хороший», а не двумя остановками.
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp)
        trailing?.invoke()
        if (trailing != null) Spacer(Modifier.width(10.dp))
        Text(value, color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SignalBars(filled: Int) {
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        repeat(4) { index ->
            Box(
                Modifier
                    .width(4.dp)
                    .height((6 + index * 4).dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(
                        if (index < filled) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outlineVariant
                    )
            )
        }
    }
}

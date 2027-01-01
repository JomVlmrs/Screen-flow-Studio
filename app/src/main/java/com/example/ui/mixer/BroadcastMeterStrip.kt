package com.example.ui.mixer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.audio.METER_FLOOR_DB
import com.example.audio.dbToMeterNorm
import com.example.audio.formatDbReadout
import com.example.ui.theme.MonoFontFamily
import kotlin.math.roundToInt

/**
 * Horizontal broadcast-style dBFS meter bar with green (-60..-20 dB),
 * amber (-20..-9 dB), and red (-9..0 dB) zones, subtle segment dividers,
 * decaying peak-hold marker, and clipping indicator.
 */
@Composable
fun BroadcastDbMeter(
    rmsNorm: Float,
    peakNorm: Float,
    peakHoldNorm: Float,
    isMuted: Boolean,
    isClipping: Boolean,
    modifier: Modifier = Modifier,
    greenColor: Color = Color(0xFF22C55E),
    amberColor: Color = Color(0xFFF59E0B),
    redColor: Color = Color(0xFFEF4444)
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val dividerColor = MaterialTheme.colorScheme.surface
    val peakTickColor = if (isClipping) redColor else MaterialTheme.colorScheme.onSurface
    val mutedBarColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)

    // Broadcast color thresholds on -60..0 dB linear scale
    val yellowStart = dbToMeterNorm(-20f) // ~0.667
    val redStart = dbToMeterNorm(-9f)     // ~0.85

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(trackColor)
                .border(
                    width = if (isClipping) 1.dp else 0.5.dp,
                    color = if (isClipping) redColor else MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(4.dp)
                )
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
            ) {
                val w = size.width
                val h = size.height
                val barCorner = CornerRadius(3f, 3f)

                // Subtle inactive zone background guide
                drawRect(
                    color = greenColor.copy(alpha = 0.08f),
                    topLeft = Offset(0f, 0f),
                    size = Size(w * yellowStart, h)
                )
                drawRect(
                    color = amberColor.copy(alpha = 0.08f),
                    topLeft = Offset(w * yellowStart, 0f),
                    size = Size(w * (redStart - yellowStart), h)
                )
                drawRect(
                    color = redColor.copy(alpha = 0.10f),
                    topLeft = Offset(w * redStart, 0f),
                    size = Size(w * (1f - redStart), h)
                )

                val clampedPeak = peakNorm.coerceIn(0f, 1f)
                val clampedRms = rmsNorm.coerceIn(0f, 1f)
                val clampedHold = peakHoldNorm.coerceIn(0f, 1f)

                if (clampedPeak > 0.005f) {
                    val fillEnd = w * clampedPeak
                    val rmsEnd = w * clampedRms

                    // Zone-colored active fill helper
                    fun drawZonedSpan(endX: Float, alpha: Float) {
                        val gEnd = minOf(endX, w * yellowStart)
                        if (gEnd > 0f) {
                            drawRoundRect(
                                color = (if (isMuted) mutedBarColor else greenColor).copy(alpha = alpha),
                                topLeft = Offset(0f, 0f),
                                size = Size(gEnd, h),
                                cornerRadius = barCorner
                            )
                        }
                        if (endX > w * yellowStart) {
                            val yStart = w * yellowStart
                            val yEnd = minOf(endX, w * redStart)
                            drawRect(
                                color = (if (isMuted) mutedBarColor else amberColor).copy(alpha = alpha),
                                topLeft = Offset(yStart, 0f),
                                size = Size(yEnd - yStart, h)
                            )
                        }
                        if (endX > w * redStart) {
                            val rStart = w * redStart
                            drawRect(
                                color = (if (isMuted) mutedBarColor else redColor).copy(alpha = alpha),
                                topLeft = Offset(rStart, 0f),
                                size = Size(endX - rStart, h)
                            )
                        }
                    }

                    // Peak halo slightly dimmer, RMS core full brightness
                    drawZonedSpan(fillEnd, alpha = 0.55f)
                    if (rmsEnd > 0f) {
                        drawZonedSpan(rmsEnd, alpha = 1f)
                    }
                }

                // Crisp segment notch dividers across the meter (like studio hardware LED bars)
                val segments = 30
                val step = w / segments
                for (i in 1 until segments) {
                    val x = i * step
                    drawLine(
                        color = dividerColor.copy(alpha = 0.55f),
                        start = Offset(x, 0f),
                        end = Offset(x, h),
                        strokeWidth = 1.5f
                    )
                }

                // Peak hold marker tick
                if (!isMuted && clampedHold > 0.01f) {
                    val tickX = (w * clampedHold).coerceIn(2f, w - 2f)
                    drawRect(
                        color = peakTickColor,
                        topLeft = Offset(tickX - 1.5f, 0f),
                        size = Size(3f, h)
                    )
                }
            }
        }

        // Studio dBFS scale ruler
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf("-60", "-45", "-30", "-20", "-9", "0 dB").forEach { mark ->
                Text(
                    text = mark,
                    fontFamily = MonoFontFamily,
                    fontSize = 9.sp,
                    color = if (mark == "0 dB") redColor.copy(alpha = 0.85f)
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                )
            }
        }
    }
}

/**
 * Full broadcast-style horizontal audio mixer strip:
 * - Header with channel title, status badge (LIVE / MUTED / CLIP / ACTIVE), and live dBFS + % readout
 * - Horizontal segmented dBFS level meter with peak hold
 * - Smooth 0–100% precision volume fader slider paired with 48dp mute/unmute toggle
 */
@Composable
fun BroadcastMixerChannel(
    title: String,
    subtitle: String,
    volume: Float,
    meterRmsNorm: Float,
    meterPeakNorm: Float,
    meterPeakHoldNorm: Float,
    meterPeakDb: Float,
    isMuted: Boolean,
    isClipping: Boolean,
    statusLabel: String,
    statusColor: Color,
    accentColor: Color,
    activeIcon: ImageVector,
    mutedIcon: ImageVector,
    sliderTag: String,
    muteTag: String,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    isSourceOff: Boolean = false,
    trailingHeaderContent: (@Composable () -> Unit)? = null,
    footerContent: (@Composable () -> Unit)? = null
) {
    val safeVol = volume.coerceIn(0f, 1f)
    val percent = (safeVol * 100f).roundToInt().coerceIn(0, 100)
    val effectiveMute = !isSourceOff && (isMuted || percent == 0)
    val meterInactive = isSourceOff || effectiveMute
    val dbText = if (isSourceOff) {
        "OFF"
    } else {
        formatDbReadout(
            db = if (effectiveMute) METER_FLOOR_DB else meterPeakDb,
            isMuted = effectiveMute
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Channel Header: Name + live status badge + dB & % readout
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isSourceOff) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        else MaterialTheme.colorScheme.onSurface
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = statusColor.copy(alpha = if (isSourceOff) 0.12f else 0.16f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(statusColor)
                            )
                            Text(
                                text = statusLabel,
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 9.sp,
                                color = statusColor
                            )
                        }
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        isSourceOff -> MaterialTheme.colorScheme.onSurfaceVariant
                        effectiveMute -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (trailingHeaderContent != null) {
                    trailingHeaderContent()
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = dbText,
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp,
                        color = when {
                            isSourceOff -> MaterialTheme.colorScheme.onSurfaceVariant
                            isClipping -> MaterialTheme.colorScheme.error
                            effectiveMute -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isSourceOff) MaterialTheme.colorScheme.surfaceVariant
                    else accentColor.copy(alpha = if (effectiveMute) 0.08f else 0.16f)
                ) {
                    Text(
                        text = "$percent%",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = when {
                            isSourceOff -> MaterialTheme.colorScheme.onSurfaceVariant
                            effectiveMute -> MaterialTheme.colorScheme.error
                            else -> accentColor
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                }
            }
        }

        // Real-time Horizontal dBFS Meter
        BroadcastDbMeter(
            rmsNorm = if (meterInactive) 0f else meterRmsNorm,
            peakNorm = if (meterInactive) 0f else meterPeakNorm,
            peakHoldNorm = if (meterInactive) 0f else meterPeakHoldNorm,
            isMuted = meterInactive,
            isClipping = isClipping && !meterInactive
        )

        // Precision 0–100% Volume Fader + 48dp Mute Toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(
                onClick = onToggleMute,
                modifier = Modifier.testTag(muteTag)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            when {
                                isSourceOff -> MaterialTheme.colorScheme.surfaceVariant
                                effectiveMute -> MaterialTheme.colorScheme.errorContainer
                                else -> accentColor.copy(alpha = 0.16f)
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (meterInactive) mutedIcon else activeIcon,
                        contentDescription = when {
                            isSourceOff -> "Enable $title"
                            effectiveMute -> "Unmute $title"
                            else -> "Mute $title"
                        },
                        tint = when {
                            isSourceOff -> MaterialTheme.colorScheme.onSurfaceVariant
                            effectiveMute -> MaterialTheme.colorScheme.error
                            else -> accentColor
                        },
                        modifier = Modifier.size(19.dp)
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Slider(
                    value = safeVol,
                    onValueChange = { onVolumeChange(it.coerceIn(0f, 1f)) },
                    enabled = !isSourceOff,
                    valueRange = 0f..1f,
                    modifier = Modifier.testTag(sliderTag),
                    colors = SliderDefaults.colors(
                        thumbColor = if (effectiveMute) MaterialTheme.colorScheme.error else accentColor,
                        activeTrackColor = if (effectiveMute) MaterialTheme.colorScheme.error else accentColor,
                        inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                        disabledThumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                        disabledActiveTrackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f),
                        disabledInactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                    )
                )
            }
        }

        if (footerContent != null) {
            footerContent()
        }
    }
}

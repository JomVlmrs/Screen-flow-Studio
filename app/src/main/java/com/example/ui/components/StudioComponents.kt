package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.MonoFontFamily

@Composable
fun StudioCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor),
            tonalElevation = 1.dp
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                content = content
            )
        }
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor),
            tonalElevation = 1.dp
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                content = content
            )
        }
    }
}

@Composable
fun StudioSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.1.sp
        )
        if (trailing != null) trailing()
    }
}

@Composable
fun SpecPill(
    label: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    leadingDotColor: Color? = null,
    icon: ImageVector? = null
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = containerColor,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (leadingDotColor != null) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(leadingDotColor)
                )
            }
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(13.dp)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

@Composable
fun StudioLevelMeter(
    level: Float,
    accentColor: Color,
    modifier: Modifier = Modifier,
    segments: Int = 18
) {
    val clamped = level.coerceIn(0f, 1f)
    val animatedLevel by animateFloatAsState(
        targetValue = clamped,
        animationSpec = tween(durationMillis = 160),
        label = "meter_level"
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(8.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 0 until segments) {
            val threshold = (i + 1).toFloat() / segments.toFloat()
            val isActive = animatedLevel >= threshold - (0.5f / segments)
            val segColor = when {
                !isActive -> MaterialTheme.colorScheme.surfaceVariant
                i >= segments - 2 -> MaterialTheme.colorScheme.error
                i >= segments - 5 -> MaterialTheme.colorScheme.tertiary
                else -> accentColor
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(3.dp))
                    .background(segColor)
            )
        }
    }
}

@Composable
fun FloatingWidgetPreviewPill(
    isMicMuted: Boolean,
    isRecording: Boolean = false,
    isPaused: Boolean = false,
    elapsedSeconds: Long = 0L,
    onToggleMic: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val micBg by animateColorAsState(
        targetValue = when {
            !enabled -> MaterialTheme.colorScheme.surfaceVariant
            isMicMuted -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.secondary
        },
        animationSpec = tween(180),
        label = "mic_preview_bg"
    )
    val alpha = if (enabled) 1f else 0.45f

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(
                Brush.horizontalGradient(
                    listOf(
                        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = alpha),
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = alpha)
                    )
                )
            )
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = if (enabled) 0.9f else 0.4f),
                shape = RoundedCornerShape(50)
            )
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Mic toggle pill
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(micBg)
                .clickable(enabled = enabled, onClick = onToggleMic)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                contentDescription = if (isMicMuted) "Mic Muted" else "Mic On",
                tint = Color.White,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = if (isMicMuted) "MUTED" else "MIC ON",
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
                color = Color.White
            )
        }

        // Session timer badge (shown live during recording, or 00:00 preview cue)
        val hrs = elapsedSeconds / 3600L
        val mins = (elapsedSeconds % 3600L) / 60L
        val secs = elapsedSeconds % 60L
        val formattedTime = if (hrs > 0L) {
            java.lang.String.format(java.util.Locale.US, "%02d:%02d:%02d", hrs, mins, secs)
        } else {
            java.lang.String.format(java.util.Locale.US, "%02d:%02d", mins, secs)
        }
        val timerAccent = when {
            !isRecording -> MaterialTheme.colorScheme.onSurfaceVariant
            isPaused -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.error
        }
        Surface(
            shape = RoundedCornerShape(50),
            color = if (isRecording) timerAccent.copy(alpha = 0.16f * alpha) else MaterialTheme.colorScheme.surface.copy(alpha = 0.65f * alpha),
            border = BorderStroke(
                width = 1.dp,
                color = timerAccent.copy(alpha = (if (isRecording) 0.55f else 0.25f) * alpha)
            )
        ) {
            Text(
                text = formattedTime,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
                color = if (isRecording) timerAccent else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
            )
        }

        // Start / Pause / Resume pill
        val actionLabel = when {
            !isRecording -> "START"
            isPaused -> "RESUME"
            else -> "PAUSE"
        }
        val actionBg = when {
            !isRecording -> MaterialTheme.colorScheme.primary
            isPaused -> MaterialTheme.colorScheme.secondary
            else -> MaterialTheme.colorScheme.tertiary
        }
        val actionFg = when {
            !isRecording -> MaterialTheme.colorScheme.onPrimary
            isPaused -> MaterialTheme.colorScheme.onSecondary
            else -> MaterialTheme.colorScheme.onTertiary
        }

        Surface(
            shape = RoundedCornerShape(50),
            color = actionBg.copy(alpha = alpha)
        ) {
            Text(
                text = actionLabel,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
                color = actionFg,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
            )
        }

        // Stop pill
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = alpha))
                .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.7f * alpha), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Stop,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = alpha),
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
fun IconBadge(
    icon: ImageVector,
    tint: Color,
    containerColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(containerColor),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
    }
}

package com.example.ui.filters

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.NoiseAware
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.RecorderSettings
import com.example.ui.components.IconBadge
import com.example.ui.components.SpecPill
import com.example.ui.components.StudioCard
import com.example.ui.components.StudioSectionHeader
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MicFiltersScreen(
    settings: RecorderSettings,
    onUpdateSettings: (RecorderSettings) -> RecorderSettings,
    onBackClick: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp)
) {
    var showOptimizedDialog by remember { mutableStateOf(false) }

    val activeCount = listOf(
        settings.noiseSuppressionEnabled,
        settings.noiseGateEnabled,
        settings.compressorEnabled,
        settings.limiterEnabled
    ).count { it }

    if (showOptimizedDialog) {
        AlertDialog(
            onDismissRequest = { showOptimizedDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            icon = {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = {
                Text(
                    text = "Filters Optimized",
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = "Microphone filters have been calibrated for clean, buzz-free vocals:\n\n• Hum Filter: Voice Clean (80 Hz)\n• Noise Gate: -34 dB / -42 dB\n• Compressor: 3.0:1 @ -18 dB\n• Limiter: -2.0 dB ceiling\n• EQ: +1.5 dB Bass · +1.0 dB Treble\n• Gain: +1.0 dB",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(onClick = { showOptimizedDialog = false }) {
                    Text("Done")
                }
            }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                title = {
                    Column {
                        Text(
                            text = "Microphone Filter",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Studio vocal signal chain",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    SpecPill(
                        label = "$activeCount ON",
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        leadingDotColor = MaterialTheme.colorScheme.tertiary
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(bottom = contentPadding.calculateBottomPadding())
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Hero Optimize Banner
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                                    Color.Transparent
                                )
                            )
                        )
                        .padding(16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            IconBadge(
                                icon = Icons.Rounded.AutoFixHigh,
                                tint = MaterialTheme.colorScheme.primary,
                                containerColor = MaterialTheme.colorScheme.primaryContainer
                            )
                            Column {
                                Text(
                                    text = "Auto-Optimize Filters",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "One-tap broadcast vocal preset",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = {
                                onUpdateSettings(
                                    settings.copy(
                                        noiseSuppressionEnabled = true,
                                        noiseSuppressionMethod = "Voice Clean (80 Hz)",
                                        noiseGateEnabled = true,
                                        noiseGateOpenThreshold = -34f,
                                        noiseGateCloseThreshold = -42f,
                                        compressorEnabled = true,
                                        compressorRatio = 3.0f,
                                        compressorThreshold = -18f,
                                        limiterEnabled = true,
                                        limiterThreshold = -2.0f,
                                        equalizerBassBoost = 1.5f,
                                        equalizerTrebleBoost = 1.0f,
                                        gainDb = 1.0f
                                    )
                                )
                                showOptimizedDialog = true
                            },
                            modifier = Modifier.testTag("optimize_filters_button"),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) {
                            Text("Optimize")
                        }
                    }
                }
            }

            StudioSectionHeader(title = "Signal Chain")

            // 1. Noise Suppression
            FilterToggleCard(
                step = "01",
                title = "Noise Suppression",
                subtitle = "Removes background hum, static, and fan noise",
                icon = Icons.Rounded.NoiseAware,
                accentColor = MaterialTheme.colorScheme.secondary,
                enabled = settings.noiseSuppressionEnabled,
                onToggle = { onUpdateSettings(settings.copy(noiseSuppressionEnabled = it)) },
                switchTag = "filter_noise_suppression_switch"
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val isStrongCut = settings.noiseSuppressionMethod.contains("120") ||
                        settings.noiseSuppressionMethod.contains("Strong") ||
                        settings.noiseSuppressionMethod.contains("Speex")
                    FilterChip(
                        selected = !isStrongCut,
                        onClick = {
                            onUpdateSettings(settings.copy(noiseSuppressionMethod = "Voice Clean (80 Hz)"))
                        },
                        label = { Text("Clean (80 Hz)") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    )
                    FilterChip(
                        selected = isStrongCut,
                        onClick = {
                            onUpdateSettings(settings.copy(noiseSuppressionMethod = "Strong Cut (120 Hz)"))
                        },
                        label = { Text("Strong (120 Hz)") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    )
                }
            }

            // 2. Noise Gate
            FilterToggleCard(
                step = "02",
                title = "Noise Gate",
                subtitle = "Automatically silences mic between words",
                icon = Icons.Rounded.GraphicEq,
                accentColor = MaterialTheme.colorScheme.primary,
                enabled = settings.noiseGateEnabled,
                onToggle = { onUpdateSettings(settings.copy(noiseGateEnabled = it)) },
                switchTag = "filter_noise_gate_switch"
            ) {
                LabeledFilterSlider(
                    label = "Open Threshold",
                    valueText = "${settings.noiseGateOpenThreshold.toInt()} dB",
                    value = settings.noiseGateOpenThreshold.coerceIn(-58f, -6f),
                    range = -58f..-6f,
                    accentColor = MaterialTheme.colorScheme.primary,
                    onValueChange = { nextOpen ->
                        val safeClose = settings.noiseGateCloseThreshold.coerceAtMost(nextOpen - 2f)
                        onUpdateSettings(
                            settings.copy(
                                noiseGateOpenThreshold = nextOpen,
                                noiseGateCloseThreshold = safeClose
                            )
                        )
                    }
                )
                LabeledFilterSlider(
                    label = "Close Threshold",
                    valueText = "${settings.noiseGateCloseThreshold.toInt()} dB",
                    value = settings.noiseGateCloseThreshold.coerceIn(-66f, -8f),
                    range = -66f..-8f,
                    accentColor = MaterialTheme.colorScheme.primary,
                    onValueChange = { nextClose ->
                        val safeClose = nextClose.coerceAtMost(settings.noiseGateOpenThreshold - 2f)
                        onUpdateSettings(settings.copy(noiseGateCloseThreshold = safeClose))
                    }
                )
            }

            // 3. Compressor
            FilterToggleCard(
                step = "03",
                title = "Compressor",
                subtitle = "Smooths loud peaks and levels vocal dynamics",
                icon = Icons.Rounded.Compress,
                accentColor = MaterialTheme.colorScheme.tertiary,
                enabled = settings.compressorEnabled,
                onToggle = { onUpdateSettings(settings.copy(compressorEnabled = it)) },
                switchTag = "filter_compressor_switch"
            ) {
                LabeledFilterSlider(
                    label = "Ratio",
                    valueText = "${String.format(Locale.US, "%.1f", settings.compressorRatio)}:1",
                    value = settings.compressorRatio,
                    range = 1f..20f,
                    accentColor = MaterialTheme.colorScheme.tertiary,
                    onValueChange = { onUpdateSettings(settings.copy(compressorRatio = it)) }
                )
                LabeledFilterSlider(
                    label = "Threshold",
                    valueText = "${settings.compressorThreshold.toInt()} dB",
                    value = settings.compressorThreshold,
                    range = -30f..0f,
                    accentColor = MaterialTheme.colorScheme.tertiary,
                    onValueChange = { onUpdateSettings(settings.copy(compressorThreshold = it)) }
                )
            }

            // 4. Limiter
            FilterToggleCard(
                step = "04",
                title = "Limiter",
                subtitle = "Prevents audio clipping and distortion",
                icon = Icons.Rounded.Shield,
                accentColor = MaterialTheme.colorScheme.error,
                enabled = settings.limiterEnabled,
                onToggle = { onUpdateSettings(settings.copy(limiterEnabled = it)) },
                switchTag = "filter_limiter_switch"
            ) {
                LabeledFilterSlider(
                    label = "Ceiling Threshold",
                    valueText = "${String.format(Locale.US, "%.1f", settings.limiterThreshold)} dB",
                    value = settings.limiterThreshold,
                    range = -10f..0f,
                    accentColor = MaterialTheme.colorScheme.error,
                    onValueChange = { onUpdateSettings(settings.copy(limiterThreshold = it)) }
                )
            }

            StudioSectionHeader(title = "Tone & Output")

            // 5. 3-Band EQ
            StudioCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    IconBadge(
                        icon = Icons.Rounded.Equalizer,
                        tint = MaterialTheme.colorScheme.primary,
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                    Column {
                        Text(
                            text = "2-Band Equalizer (EQ)",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Shape vocal warmth and clarity",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                LabeledFilterSlider(
                    label = "Bass Boost",
                    valueText = "${if (settings.equalizerBassBoost >= 0) "+" else ""}${String.format(Locale.US, "%.1f", settings.equalizerBassBoost)} dB",
                    value = settings.equalizerBassBoost.coerceIn(-6f, 6f),
                    range = -6f..6f,
                    accentColor = MaterialTheme.colorScheme.primary,
                    onValueChange = { onUpdateSettings(settings.copy(equalizerBassBoost = it)) }
                )
                Spacer(modifier = Modifier.height(6.dp))
                LabeledFilterSlider(
                    label = "Treble Boost",
                    valueText = "${if (settings.equalizerTrebleBoost >= 0) "+" else ""}${String.format(Locale.US, "%.1f", settings.equalizerTrebleBoost)} dB",
                    value = settings.equalizerTrebleBoost.coerceIn(-6f, 6f),
                    range = -6f..6f,
                    accentColor = MaterialTheme.colorScheme.primary,
                    onValueChange = { onUpdateSettings(settings.copy(equalizerTrebleBoost = it)) }
                )
            }

            // 6. Gain
            StudioCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    IconBadge(
                        icon = Icons.Rounded.VolumeUp,
                        tint = MaterialTheme.colorScheme.secondary,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                    Column {
                        Text(
                            text = "Microphone Gain",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Clean pre-amp level boost or cut",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                LabeledFilterSlider(
                    label = "Gain Level",
                    valueText = "${if (settings.gainDb >= 0) "+" else ""}${String.format(Locale.US, "%.1f", settings.gainDb)} dB",
                    value = settings.gainDb.coerceIn(-12f, 12f),
                    range = -12f..12f,
                    accentColor = MaterialTheme.colorScheme.secondary,
                    onValueChange = { onUpdateSettings(settings.copy(gainDb = it)) }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun FilterToggleCard(
    step: String,
    title: String,
    subtitle: String,
    icon: ImageVector,
    accentColor: Color,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    switchTag: String,
    content: @Composable () -> Unit
) {
    StudioCard(
        borderColor = if (enabled) accentColor.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (enabled) accentColor.copy(alpha = 0.18f)
                            else MaterialTheme.colorScheme.surfaceVariant
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (enabled) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = step,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (enabled) accentColor else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.testTag(switchTag),
                colors = SwitchDefaults.colors(
                    checkedTrackColor = accentColor,
                    checkedThumbColor = Color.White
                )
            )
        }

        AnimatedVisibility(
            visible = enabled,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Column(
                modifier = Modifier.padding(top = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                content()
            }
        }
    }
}

@Composable
private fun LabeledFilterSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accentColor: Color,
    onValueChange: (Float) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Text(
                    text = valueText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = accentColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        )
    }
}

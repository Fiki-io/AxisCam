package com.example.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.AxisAmberGold
import com.example.ui.theme.AxisDimens
import com.example.ui.theme.AxisMotion
import com.example.ui.theme.AxisMutedWhite
import com.example.ui.theme.AxisPureWhite
import com.example.ui.theme.AxisSubtleWhite
import com.example.ui.theme.GlassFillActiveBubble
import com.example.ui.theme.GlassFillAmberTint
import com.example.ui.theme.GlassFillDark
import com.example.ui.theme.GlassFillElevated
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

@Composable
fun ZoomBubbleDial(
    currentZoom: Float,
    targetZoom: Float,
    minZoom: Float,
    maxZoom: Float,
    presets: List<Float>,
    onSelectZoom: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    var isWheelExpanded by remember { mutableStateOf(false) }
    var dragLogZoom by remember { mutableFloatStateOf(ln(targetZoom.coerceAtLeast(0.5f))) }
    var lastHapticTick by remember { mutableIntStateOf(0) }

    val minLog = ln(minZoom.coerceAtLeast(0.5f))
    val maxLog = ln(maxZoom.coerceAtLeast(minZoom + 0.01f))
    val logSpan = (maxLog - minLog).coerceAtLeast(0.01f)

    Box(
        modifier = modifier
            .pointerInput(minZoom, maxZoom) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        isWheelExpanded = true
                        dragLogZoom = ln(currentZoom.coerceIn(minZoom, maxZoom))
                        lastHapticTick = (dragLogZoom * 18f).roundToInt()
                    },
                    onDragEnd = {
                        isWheelExpanded = false
                    },
                    onDragCancel = {
                        isWheelExpanded = false
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        // Drag left zooms in, drag right zooms out (iPhone camera wheel ergonomics)
                        val deltaLog = (-dragAmount / size.width.coerceAtLeast(1)) * logSpan * 1.15f
                        dragLogZoom = (dragLogZoom + deltaLog).coerceIn(minLog, maxLog)
                        val nextZoom = exp(dragLogZoom).coerceIn(minZoom, maxZoom)
                        onSelectZoom(nextZoom)

                        val tickBucket = (dragLogZoom * 18f).roundToInt()
                        if (tickBucket != lastHapticTick) {
                            lastHapticTick = tickBucket
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = isWheelExpanded,
            transitionSpec = {
                fadeIn(AxisMotion.fastTween()) togetherWith fadeOut(AxisMotion.fastTween())
            },
            label = "zoomDialMorph",
        ) { expanded ->
            if (expanded) {
                ExpandedZoomArcWheel(
                    currentZoom = currentZoom,
                    minLog = minLog,
                    maxLog = maxLog,
                    presets = presets,
                )
            } else {
                CompactZoomBubbleRow(
                    currentZoom = currentZoom,
                    presets = presets,
                    onPresetClick = { preset ->
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onSelectZoom(preset)
                    },
                )
            }
        }
    }
}

@Composable
private fun CompactZoomBubbleRow(
    currentZoom: Float,
    presets: List<Float>,
    onPresetClick: (Float) -> Unit,
) {
    val activeIndex = remember(currentZoom, presets) {
        var bestIdx = 0
        var bestDist = Float.MAX_VALUE
        presets.forEachIndexed { idx, p ->
            val d = abs(ln(currentZoom.coerceAtLeast(0.5f)) - ln(p.coerceAtLeast(0.5f)))
            if (d < bestDist) {
                bestDist = d
                bestIdx = idx
            }
        }
        bestIdx
    }

    LiquidGlassCapsule(
        modifier = Modifier
            .testTag("zoom_preset_capsule")
            .padding(horizontal = AxisDimens.SpacingXs),
        cornerRadius = AxisDimens.GlassCapsuleHeight,
        fillColor = GlassFillDark,
    ) {
        Row(
            modifier = Modifier.padding(AxisDimens.ZoomCapsulePadding),
            horizontalArrangement = Arrangement.spacedBy(AxisDimens.SpacingXs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            presets.forEachIndexed { idx, preset ->
                val isActive = idx == activeIndex
                val bubbleSize by animateDpAsState(
                    targetValue = if (isActive) AxisDimens.ZoomBubbleActiveSize else AxisDimens.ZoomBubbleInactiveSize,
                    animationSpec = AxisMotion.dpBubbleSpring(),
                    label = "zoomBubbleSize",
                )
                val labelText = if (isActive) {
                    formatZoomLabel(currentZoom, includeX = true)
                } else {
                    formatZoomLabel(preset, includeX = false)
                }
                val cd = stringResource(R.string.cd_zoom_preset, formatZoomLabel(preset, includeX = true))

                Box(
                    modifier = Modifier
                        .size(bubbleSize)
                        .clip(CircleShape)
                        .liquidGlassBackground(
                            cornerRadius = bubbleSize / 2,
                            fillColor = if (isActive) GlassFillActiveBubble else GlassFillDark.copy(alpha = 0.25f),
                            tintOverlay = if (isActive) GlassFillAmberTint else GlassFillDark.copy(alpha = 0f),
                        )
                        .testTag("zoom_preset_${preset.toString().replace('.', '_')}")
                        .semantics { contentDescription = cd }
                        .clickable { onPresetClick(preset) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = labelText,
                        style = if (isActive) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelSmall,
                        color = if (isActive) AxisAmberGold else AxisPureWhite,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpandedZoomArcWheel(
    currentZoom: Float,
    minLog: Float,
    maxLog: Float,
    presets: List<Float>,
) {
    val currentLog = ln(currentZoom.coerceAtLeast(0.5f)).coerceIn(minLog, maxLog)
    val logSpan = (maxLog - minLog).coerceAtLeast(0.01f)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AxisDimens.SpacingXs),
    ) {
        LiquidGlassCapsule(
            cornerRadius = AxisDimens.GlassCapsuleHeight,
            fillColor = GlassFillElevated,
            tintOverlay = GlassFillAmberTint,
        ) {
            Text(
                text = stringResource(R.string.zoom_ratio_format, currentZoom),
                style = MaterialTheme.typography.labelMedium,
                color = AxisAmberGold,
                modifier = Modifier.padding(horizontal = AxisDimens.SpacingMd, vertical = 6.dp),
            )
        }

        LiquidGlassCapsule(
            modifier = Modifier
                .width(AxisDimens.ZoomWheelWidth)
                .height(AxisDimens.ZoomWheelHeight)
                .testTag("zoom_precision_wheel"),
            cornerRadius = AxisDimens.GlassPopoverCorner,
            fillColor = GlassFillElevated,
        ) {
            Canvas(
                modifier = Modifier
                    .width(AxisDimens.ZoomWheelWidth)
                    .height(AxisDimens.ZoomWheelHeight)
                    .padding(horizontal = AxisDimens.SpacingMd, vertical = AxisDimens.SpacingSm),
            ) {
                val centerX = size.width / 2f
                val bottomY = size.height * 0.86f
                val pixelsPerLogUnit = size.width / (logSpan * 0.72f)
                val totalTicks = 44

                for (i in 0..totalTicks) {
                    val t = i.toFloat() / totalTicks.toFloat()
                    val tickLog = minLog + t * logSpan
                    val offsetPx = (tickLog - currentLog) * pixelsPerLogUnit
                    val x = centerX + offsetPx
                    if (x < 0f || x > size.width) continue

                    val distNorm = abs(offsetPx) / (size.width * 0.5f)
                    val alpha = (1f - distNorm * distNorm).coerceIn(0.15f, 1f)
                    val isMajor = i % 4 == 0
                    val curveDrop = distNorm * distNorm * 10f
                    val tickHeight = if (isMajor) 22f else 12f

                    drawLine(
                        color = if (isMajor) AxisPureWhite.copy(alpha = alpha) else AxisSubtleWhite.copy(alpha = alpha),
                        start = Offset(x, bottomY - curveDrop),
                        end = Offset(x, bottomY - curveDrop - tickHeight),
                        strokeWidth = if (isMajor) 2.6f else 1.5f,
                        cap = StrokeCap.Round,
                    )
                }

                // Highlight optical preset positions along the scale
                presets.forEach { preset ->
                    val presetLog = ln(preset.coerceAtLeast(0.5f))
                    val offsetPx = (presetLog - currentLog) * pixelsPerLogUnit
                    val x = centerX + offsetPx
                    if (x in 8f..(size.width - 8f)) {
                        drawCircle(
                            color = AxisMutedWhite,
                            radius = 3.2f,
                            center = Offset(x, size.height * 0.22f),
                        )
                    }
                }

                // Center amber-gold precision indicator needle
                drawLine(
                    color = AxisAmberGold,
                    start = Offset(centerX, size.height * 0.14f),
                    end = Offset(centerX, bottomY + 2f),
                    strokeWidth = 3.5f,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

private fun formatZoomLabel(value: Float, includeX: Boolean): String {
    val rounded = (value * 10f).roundToInt() / 10f
    val isWhole = abs(rounded - rounded.roundToInt()) < 0.05f
    val num = if (isWhole) {
        rounded.roundToInt().toString()
    } else {
        String.format(java.util.Locale.US, "%.1f", rounded)
    }
    return if (includeX) "${num}×" else num
}

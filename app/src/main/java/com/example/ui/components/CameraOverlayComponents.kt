package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.model.CameraStatusMessage
import com.example.engine.model.FlashMode
import com.example.engine.model.FocusReticleState
import com.example.engine.model.StabilizationMode
import com.example.engine.model.VideoResolutionPreset
import com.example.ui.theme.AxisAmberGold
import com.example.ui.theme.AxisDimens
import com.example.ui.theme.AxisHorizonCyan
import com.example.ui.theme.AxisLevelEmerald
import com.example.ui.theme.AxisMotion
import com.example.ui.theme.AxisMutedWhite
import com.example.ui.theme.AxisPureWhite
import com.example.ui.theme.AxisRecordCrimson
import com.example.ui.theme.GlassFillActiveBubble
import com.example.ui.theme.GlassFillAmberTint
import com.example.ui.theme.GlassFillCrimsonTint
import com.example.ui.theme.GlassFillCyanTint
import com.example.ui.theme.GlassFillDark
import com.example.ui.theme.GlassFillElevated
import java.util.Locale
import kotlin.math.abs

@Composable
fun TopLiquidGlassBar(
    flashMode: FlashMode,
    supportsFlash: Boolean,
    stabilizationMode: StabilizationMode,
    resolutionPreset: VideoResolutionPreset,
    targetFps: Int,
    isRecording: Boolean,
    recordingElapsedSec: Long,
    onFlashClick: () -> Unit,
    onResolutionClick: () -> Unit,
    onStabilizationClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = AxisDimens.ScreenHorizontalPadding,
                vertical = AxisDimens.TopBarVerticalPadding,
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left: Flash / Torch Liquid Bubble
        if (supportsFlash) {
            val flashIcon = when (flashMode) {
                FlashMode.OFF -> Icons.Rounded.FlashOff
                FlashMode.AUTO -> Icons.Rounded.FlashAuto
                FlashMode.ON -> Icons.Rounded.FlashOn
            }
            val flashActive = flashMode != FlashMode.OFF
            LiquidGlassBubbleButton(
                onClick = onFlashClick,
                contentDesc = stringResource(R.string.cd_flash_toggle),
                modifier = Modifier.testTag("flash_toggle_button"),
                tintOverlay = if (flashActive) GlassFillAmberTint else Color.Transparent,
            ) {
                Icon(
                    imageVector = flashIcon,
                    contentDescription = null,
                    tint = if (flashActive) AxisAmberGold else AxisPureWhite,
                    modifier = Modifier.size(21.dp),
                )
            }
        } else {
            Spacer(modifier = Modifier.size(AxisDimens.GlassBubbleSize))
        }

        // Center: Recording Dynamic Pill OR Resolution·FPS Selector Pill
        if (isRecording) {
            RecordingTimerLiquidPill(elapsedSec = recordingElapsedSec)
        } else {
            val resLabel = when (resolutionPreset) {
                VideoResolutionPreset.FHD_1080P -> stringResource(R.string.res_1080p)
                VideoResolutionPreset.QHD_2K -> stringResource(R.string.res_2k)
                VideoResolutionPreset.UHD_4K -> stringResource(R.string.res_4k)
            }
            LiquidGlassClickablePill(
                onClick = onResolutionClick,
                contentDesc = stringResource(R.string.cd_resolution_toggle),
                modifier = Modifier.testTag("resolution_selector_pill"),
            ) {
                Text(
                    text = stringResource(R.string.res_fps_pill_format, resLabel, targetFps),
                    style = MaterialTheme.typography.labelMedium,
                    color = AxisPureWhite,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }

        // Right: Stabilization Mode Liquid Bubble Pill
        val stabLabel = stabilizationLabel(stabilizationMode)
        val stabTint = when (stabilizationMode) {
            StabilizationMode.OFF -> Color.Transparent
            StabilizationMode.STANDARD, StabilizationMode.ULTRA -> GlassFillAmberTint
            StabilizationMode.HORIZON -> GlassFillCyanTint
        }
        val stabAccent = when (stabilizationMode) {
            StabilizationMode.OFF -> AxisMutedWhite
            StabilizationMode.STANDARD, StabilizationMode.ULTRA -> AxisAmberGold
            StabilizationMode.HORIZON -> AxisHorizonCyan
        }
        val stabIcon = when (stabilizationMode) {
            StabilizationMode.HORIZON -> Icons.Rounded.Explore
            StabilizationMode.OFF -> Icons.Rounded.Videocam
            StabilizationMode.STANDARD, StabilizationMode.ULTRA -> Icons.Rounded.AutoFixHigh
        }

        LiquidGlassClickablePill(
            onClick = onStabilizationClick,
            contentDesc = stringResource(R.string.cd_stabilization_toggle),
            enabled = !isRecording,
            tintOverlay = stabTint,
            modifier = Modifier.testTag("stabilization_selector_pill"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = stabIcon,
                    contentDescription = null,
                    tint = stabAccent,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stabLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = stabAccent,
                )
            }
        }
    }
}

@Composable
private fun RecordingTimerLiquidPill(elapsedSec: Long) {
    val infinite = rememberInfiniteTransition(label = "recordDotPulse")
    val dotAlpha by infinite.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "recordDotAlpha",
    )

    val mins = elapsedSec / 60L
    val secs = elapsedSec % 60L
    val formatted = String.format(Locale.US, "%02d:%02d", mins, secs)

    LiquidGlassCapsule(
        modifier = Modifier.testTag("recording_timer_pill"),
        fillColor = GlassFillCrimsonTint,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Canvas(modifier = Modifier.size(8.dp)) {
                drawCircle(color = AxisPureWhite.copy(alpha = dotAlpha))
            }
            Text(
                text = formatted,
                style = MaterialTheme.typography.labelMedium,
                color = AxisPureWhite,
            )
        }
    }
}

@Composable
fun StabilizationBubblePopover(
    visible: Boolean,
    selected: StabilizationMode,
    onSelect: (StabilizationMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(AxisMotion.fastTween()) + scaleIn(AxisMotion.bubbleSpring(), initialScale = 0.92f),
        exit = fadeOut(AxisMotion.fastTween()) + scaleOut(AxisMotion.fastTween(), targetScale = 0.94f),
        modifier = modifier,
    ) {
        LiquidGlassCapsule(
            cornerRadius = AxisDimens.GlassPopoverCorner,
            fillColor = GlassFillElevated,
        ) {
            Column(
                modifier = Modifier.padding(AxisDimens.SpacingMd),
                verticalArrangement = Arrangement.spacedBy(AxisDimens.SpacingSm),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(AxisDimens.SpacingSm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StabilizationMode.entries.forEach { mode ->
                        val isSelected = mode == selected
                        val accent = when {
                            !isSelected -> AxisPureWhite
                            mode == StabilizationMode.HORIZON -> AxisHorizonCyan
                            mode == StabilizationMode.OFF -> AxisPureWhite
                            else -> AxisAmberGold
                        }
                        val tint = when {
                            !isSelected -> Color.Transparent
                            mode == StabilizationMode.HORIZON -> GlassFillCyanTint
                            mode == StabilizationMode.OFF -> GlassFillActiveBubble
                            else -> GlassFillAmberTint
                        }
                        LiquidGlassClickablePill(
                            onClick = { onSelect(mode) },
                            contentDesc = stabilizationLabel(mode),
                            fillColor = if (isSelected) GlassFillActiveBubble else GlassFillDark,
                            tintOverlay = tint,
                            modifier = Modifier.testTag("stab_option_${mode.name.lowercase(Locale.US)}"),
                        ) {
                            Text(
                                text = stabilizationLabel(mode),
                                style = MaterialTheme.typography.labelSmall,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
                Text(
                    text = stabilizationDescription(selected),
                    style = MaterialTheme.typography.bodyMedium,
                    color = AxisMutedWhite,
                    modifier = Modifier.padding(horizontal = AxisDimens.SpacingXs),
                )
            }
        }
    }
}

@Composable
fun ResolutionFpsBubblePopover(
    visible: Boolean,
    availableResolutions: List<VideoResolutionPreset>,
    selectedResolution: VideoResolutionPreset,
    availableFps: List<Int>,
    selectedFps: Int,
    onSelectResolution: (VideoResolutionPreset) -> Unit,
    onSelectFps: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(AxisMotion.fastTween()) + scaleIn(AxisMotion.bubbleSpring(), initialScale = 0.92f),
        exit = fadeOut(AxisMotion.fastTween()) + scaleOut(AxisMotion.fastTween(), targetScale = 0.94f),
        modifier = modifier,
    ) {
        LiquidGlassCapsule(
            cornerRadius = AxisDimens.GlassPopoverCorner,
            fillColor = GlassFillElevated,
        ) {
            Row(
                modifier = Modifier.padding(AxisDimens.SpacingMd),
                horizontalArrangement = Arrangement.spacedBy(AxisDimens.SpacingMd),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(AxisDimens.SpacingXs)) {
                    availableResolutions.forEach { preset ->
                        val isSelected = preset == selectedResolution
                        val label = when (preset) {
                            VideoResolutionPreset.FHD_1080P -> stringResource(R.string.res_1080p)
                            VideoResolutionPreset.QHD_2K -> stringResource(R.string.res_2k)
                            VideoResolutionPreset.UHD_4K -> stringResource(R.string.res_4k)
                        }
                        LiquidGlassClickablePill(
                            onClick = { onSelectResolution(preset) },
                            contentDesc = label,
                            fillColor = if (isSelected) GlassFillActiveBubble else GlassFillDark,
                            tintOverlay = if (isSelected) GlassFillAmberTint else Color.Transparent,
                            modifier = Modifier.testTag("res_option_${preset.name.lowercase(Locale.US)}"),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isSelected) AxisAmberGold else AxisPureWhite,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(AxisDimens.SpacingXs)) {
                    availableFps.forEach { fps ->
                        val isSelected = fps == selectedFps
                        val label = stringResource(R.string.fps_format, fps)
                        LiquidGlassClickablePill(
                            onClick = { onSelectFps(fps) },
                            contentDesc = label,
                            fillColor = if (isSelected) GlassFillActiveBubble else GlassFillDark,
                            tintOverlay = if (isSelected) GlassFillAmberTint else Color.Transparent,
                            modifier = Modifier.testTag("fps_option_$fps"),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isSelected) AxisAmberGold else AxisPureWhite,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HorizonLevelOverlay(
    rollDegrees: Float,
    modifier: Modifier = Modifier,
) {
    val isLevel = abs(rollDegrees) < 0.85f
    val barColor = if (isLevel) AxisLevelEmerald else AxisHorizonCyan
    val cd = stringResource(R.string.cd_horizon_indicator)

    Column(
        modifier = modifier.semantics { contentDescription = cd },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Canvas(modifier = Modifier.size(width = 160.dp, height = 28.dp)) {
            val cy = size.height / 2f
            val cx = size.width / 2f
            // Fixed subtle outer optical reference ticks
            drawLine(
                color = AxisMutedWhite.copy(alpha = 0.55f),
                start = Offset(0f, cy),
                end = Offset(cx - 44f, cy),
                strokeWidth = 2.2f,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = AxisMutedWhite.copy(alpha = 0.55f),
                start = Offset(cx + 44f, cy),
                end = Offset(size.width, cy),
                strokeWidth = 2.2f,
                cap = StrokeCap.Round,
            )
            // Dynamic tilted inner horizon line
            rotate(degrees = -rollDegrees.coerceIn(-45f, 45f), pivot = Offset(cx, cy)) {
                drawLine(
                    color = barColor,
                    start = Offset(cx - 34f, cy),
                    end = Offset(cx + 34f, cy),
                    strokeWidth = 3.2f,
                    cap = StrokeCap.Round,
                )
            }
        }

        LiquidGlassCapsule(
            cornerRadius = AxisDimens.GlassCapsuleHeight,
            fillColor = GlassFillDark,
        ) {
            Text(
                text = stringResource(R.string.horizon_deg_format, abs(rollDegrees)),
                style = MaterialTheme.typography.labelSmall,
                color = barColor,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
fun FocusAndExposureReticle(
    reticle: FocusReticleState,
    exposureNormalized: Float,
    supportsExposureComp: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = reticle.visible,
        enter = fadeIn(AxisMotion.fastTween()) + scaleIn(AxisMotion.bubbleSpring(), initialScale = 1.25f),
        exit = fadeOut(AxisMotion.fastTween()),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Canvas(modifier = Modifier.size(AxisDimens.FocusReticleSize)) {
                val stroke = 2.5f
                val corner = size.width * 0.22f
                val w = size.width
                val h = size.height
                // Minimal iPhone-style golden optical corner brackets
                drawLine(AxisAmberGold, Offset(0f, 0f), Offset(corner, 0f), stroke)
                drawLine(AxisAmberGold, Offset(0f, 0f), Offset(0f, corner), stroke)
                drawLine(AxisAmberGold, Offset(w, 0f), Offset(w - corner, 0f), stroke)
                drawLine(AxisAmberGold, Offset(w, 0f), Offset(w, corner), stroke)
                drawLine(AxisAmberGold, Offset(0f, h), Offset(corner, h), stroke)
                drawLine(AxisAmberGold, Offset(0f, h), Offset(0f, h - corner), stroke)
                drawLine(AxisAmberGold, Offset(w, h), Offset(w - corner, h), stroke)
                drawLine(AxisAmberGold, Offset(w, h), Offset(w, h - corner), stroke)
                drawCircle(AxisAmberGold.copy(alpha = 0.85f), radius = 3.5f, center = Offset(w / 2f, h / 2f))
            }

            if (supportsExposureComp) {
                Box(
                    modifier = Modifier
                        .width(24.dp)
                        .height(AxisDimens.ExposureTrackHeight),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        val cx = size.width / 2f
                        drawLine(
                            color = AxisAmberGold.copy(alpha = 0.45f),
                            start = Offset(cx, 8f),
                            end = Offset(cx, size.height - 8f),
                            strokeWidth = 2.2f,
                            cap = StrokeCap.Round,
                        )
                    }
                    val fraction = ((1f - exposureNormalized) / 2f).coerceIn(0f, 1f)
                    val offsetDp = (AxisDimens.ExposureTrackHeight - 24.dp) * fraction
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = offsetDp)
                            .size(22.dp)
                            .clip(CircleShape)
                            .liquidGlassBackground(
                                cornerRadius = 11.dp,
                                fillColor = GlassFillElevated,
                                tintOverlay = GlassFillAmberTint,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WbSunny,
                            contentDescription = stringResource(R.string.cd_exposure_slider),
                            tint = AxisAmberGold,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LiquidStatusPill(
    statusMessage: CameraStatusMessage?,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = statusMessage != null,
        enter = fadeIn(AxisMotion.fastTween()) + scaleIn(AxisMotion.bubbleSpring(), initialScale = 0.9f),
        exit = fadeOut(AxisMotion.fastTween()),
        modifier = modifier,
    ) {
        statusMessage?.let { msg ->
            val (text, tint, textColor) = when (msg) {
                CameraStatusMessage.PhotoSaved -> Triple(
                    stringResource(R.string.status_photo_saved),
                    GlassFillAmberTint,
                    AxisAmberGold,
                )
                CameraStatusMessage.VideoSaved -> Triple(
                    stringResource(R.string.status_video_saved),
                    GlassFillAmberTint,
                    AxisAmberGold,
                )
                CameraStatusMessage.RecordingWithoutAudio -> Triple(
                    stringResource(R.string.status_recording_no_audio),
                    GlassFillDark,
                    AxisPureWhite,
                )
                is CameraStatusMessage.ErrorText -> Triple(
                    msg.message,
                    GlassFillCrimsonTint,
                    AxisPureWhite,
                )
            }
            LiquidGlassCapsule(
                cornerRadius = AxisDimens.GlassCapsuleHeight,
                fillColor = GlassFillElevated,
                tintOverlay = tint,
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelSmall,
                    color = textColor,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun stabilizationLabel(mode: StabilizationMode): String = when (mode) {
    StabilizationMode.OFF -> stringResource(R.string.stab_off)
    StabilizationMode.STANDARD -> stringResource(R.string.stab_standard)
    StabilizationMode.ULTRA -> stringResource(R.string.stab_ultra)
    StabilizationMode.HORIZON -> stringResource(R.string.stab_horizon)
}

@Composable
private fun stabilizationDescription(mode: StabilizationMode): String = when (mode) {
    StabilizationMode.OFF -> stringResource(R.string.stab_off_desc)
    StabilizationMode.STANDARD -> stringResource(R.string.stab_standard_desc)
    StabilizationMode.ULTRA -> stringResource(R.string.stab_ultra_desc)
    StabilizationMode.HORIZON -> stringResource(R.string.stab_horizon_desc)
}

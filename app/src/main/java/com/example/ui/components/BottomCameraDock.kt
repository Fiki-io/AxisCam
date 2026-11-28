package com.example.ui.components

import android.graphics.Bitmap
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.model.CaptureMode
import com.example.engine.model.LastMediaItem
import com.example.ui.theme.AxisAmberGold
import com.example.ui.theme.AxisDimens
import com.example.ui.theme.AxisMotion
import com.example.ui.theme.AxisMutedWhite
import com.example.ui.theme.AxisPureWhite
import com.example.ui.theme.AxisRecordCrimson
import com.example.ui.theme.GlassFillActiveBubble
import com.example.ui.theme.GlassFillAmberTint
import com.example.ui.theme.GlassFillDark

@Composable
fun FluidModeBubbleSwitcher(
    selectedMode: CaptureMode,
    enabled: Boolean,
    onSelectMode: (CaptureMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val pillOffset by animateDpAsState(
        targetValue = if (selectedMode == CaptureMode.PHOTO) 0.dp else AxisDimens.ModeItemWidth,
        animationSpec = AxisMotion.bubbleSpring(),
        label = "modeIndicatorOffset",
    )

    LiquidGlassCapsule(
        modifier = modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .testTag("mode_bubble_switcher"),
        cornerRadius = AxisDimens.ModePillHeight,
        fillColor = GlassFillDark,
    ) {
        Box(
            modifier = Modifier
                .padding(4.dp)
                .width(AxisDimens.ModeItemWidth * 2)
                .height(AxisDimens.ModePillHeight),
        ) {
            // Sliding translucent liquid glass active bubble
            Box(
                modifier = Modifier
                    .offset(x = pillOffset)
                    .width(AxisDimens.ModeItemWidth)
                    .height(AxisDimens.ModePillHeight)
                    .clip(RoundedCornerShape(AxisDimens.ModePillHeight))
                    .liquidGlassBackground(
                        cornerRadius = AxisDimens.ModePillHeight / 2,
                        fillColor = GlassFillActiveBubble,
                        tintOverlay = GlassFillAmberTint,
                    ),
            )

            Row(modifier = Modifier.fillMaxSize()) {
                ModeBubbleTab(
                    label = stringResource(R.string.mode_photo),
                    selected = selectedMode == CaptureMode.PHOTO,
                    enabled = enabled,
                    modifier = Modifier
                        .width(AxisDimens.ModeItemWidth)
                        .height(AxisDimens.ModePillHeight)
                        .testTag("mode_photo_button"),
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onSelectMode(CaptureMode.PHOTO)
                    },
                )
                ModeBubbleTab(
                    label = stringResource(R.string.mode_video),
                    selected = selectedMode == CaptureMode.VIDEO,
                    enabled = enabled,
                    modifier = Modifier
                        .width(AxisDimens.ModeItemWidth)
                        .height(AxisDimens.ModePillHeight)
                        .testTag("mode_video_button"),
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onSelectMode(CaptureMode.VIDEO)
                    },
                )
            }
        }
    }
}

@Composable
private fun ModeBubbleTab(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val textColor by animateColorAsState(
        targetValue = if (selected) AxisAmberGold else AxisMutedWhite,
        animationSpec = AxisMotion.fastTween(),
        label = "modeTabColor",
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(AxisDimens.ModePillHeight))
            .clickable(enabled = enabled, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = textColor,
        )
    }
}

@Composable
fun BottomCameraControlDock(
    captureMode: CaptureMode,
    isRecording: Boolean,
    isCapturingPhoto: Boolean,
    canSwitchCamera: Boolean,
    lastMediaItem: LastMediaItem?,
    lastMediaThumbnail: Bitmap?,
    onShutterClick: () -> Unit,
    onSwitchCameraClick: () -> Unit,
    onGalleryClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    var flipRotationTarget by remember { mutableFloatStateOf(0f) }
    val flipRotation by animateFloatAsState(
        targetValue = flipRotationTarget,
        animationSpec = AxisMotion.bubbleSpring(),
        label = "flipCameraRotation",
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = AxisDimens.SpacingMd),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left: Gallery Thumbnail Bubble
        LiquidGlassBubbleButton(
            onClick = onGalleryClick,
            contentDesc = stringResource(R.string.cd_gallery_thumb),
            size = AxisDimens.SecondaryDockBubbleSize,
            enabled = lastMediaItem != null && !isRecording,
            modifier = Modifier.testTag("gallery_thumbnail_button"),
        ) {
            if (lastMediaThumbnail != null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = lastMediaThumbnail.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(3.dp)
                            .clip(CircleShape),
                    )
                    if (lastMediaItem?.isVideo == true) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(GlassFillDark),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = AxisPureWhite,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            } else {
                Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    tint = AxisMutedWhite,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        // Center: iPhone-style Tactile Liquid Shutter Button
        TactileShutterButton(
            captureMode = captureMode,
            isRecording = isRecording,
            isBusy = isCapturingPhoto,
            onClick = {
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onShutterClick()
            },
        )

        // Right: Flip Camera Bubble
        LiquidGlassBubbleButton(
            onClick = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                flipRotationTarget += 180f
                onSwitchCameraClick()
            },
            contentDesc = stringResource(R.string.cd_switch_camera),
            size = AxisDimens.SecondaryDockBubbleSize,
            enabled = canSwitchCamera && !isRecording,
            modifier = Modifier.testTag("switch_camera_button"),
        ) {
            Icon(
                imageVector = Icons.Rounded.Cameraswitch,
                contentDescription = null,
                tint = AxisPureWhite,
                modifier = Modifier
                    .size(24.dp)
                    .graphicsLayer { rotationZ = flipRotation },
            )
        }
    }
}

@Composable
private fun TactileShutterButton(
    captureMode: CaptureMode,
    isRecording: Boolean,
    isBusy: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val innerSize by animateDpAsState(
        targetValue = when {
            captureMode == CaptureMode.VIDEO && isRecording -> AxisDimens.ShutterVideoStopSize
            isPressed -> AxisDimens.ShutterPhotoInnerSize - 7.dp
            else -> AxisDimens.ShutterPhotoInnerSize
        },
        animationSpec = AxisMotion.morphSpring(),
        label = "shutterInnerSize",
    )

    val innerCorner by animateDpAsState(
        targetValue = if (captureMode == CaptureMode.VIDEO && isRecording) {
            AxisDimens.ShutterVideoStopRadius
        } else {
            AxisDimens.ShutterPhotoInnerSize / 2
        },
        animationSpec = AxisMotion.morphSpring(),
        label = "shutterInnerCorner",
    )

    val innerColor by animateColorAsState(
        targetValue = if (captureMode == CaptureMode.VIDEO) AxisRecordCrimson else AxisPureWhite,
        animationSpec = AxisMotion.fastTween(),
        label = "shutterInnerColor",
    )

    val cd = when {
        captureMode == CaptureMode.PHOTO -> stringResource(R.string.cd_shutter_photo)
        isRecording -> stringResource(R.string.cd_shutter_video_stop)
        else -> stringResource(R.string.cd_shutter_video_start)
    }

    Box(
        modifier = Modifier
            .size(AxisDimens.ShutterOuterSize)
            .testTag("primary_shutter_button")
            .semantics { contentDescription = cd }
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = !isBusy,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Outer specular glass ring
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                color = GlassFillDark,
                radius = size.minDimension / 2f,
            )
            drawCircle(
                color = AxisPureWhite,
                radius = (size.minDimension - AxisDimens.ShutterRingStroke.toPx()) / 2f,
                style = Stroke(width = AxisDimens.ShutterRingStroke.toPx()),
            )
        }

        // Inner morphing orb / stop square
        Box(
            modifier = Modifier
                .size(innerSize)
                .clip(RoundedCornerShape(innerCorner))
                .background(innerColor),
        )
    }
}

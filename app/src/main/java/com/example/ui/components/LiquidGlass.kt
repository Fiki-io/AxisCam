package com.example.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.example.ui.theme.AxisDimens
import com.example.ui.theme.AxisMotion
import com.example.ui.theme.GlassFillDark
import com.example.ui.theme.GlassInnerSheenBottom
import com.example.ui.theme.GlassInnerSheenTop
import com.example.ui.theme.GlassSpecularBottomRight
import com.example.ui.theme.GlassSpecularMid
import com.example.ui.theme.GlassSpecularTopLeft

fun Modifier.liquidGlassBackground(
    cornerRadius: Dp,
    fillColor: Color = GlassFillDark,
    tintOverlay: Color = Color.Transparent,
    borderWidth: Dp = AxisDimens.GlassBorderWidth,
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx().coerceAtMost(size.minDimension / 2f)
    val cr = CornerRadius(radiusPx, radiusPx)

    // 1. Translucent dark glass base
    drawRoundRect(
        color = fillColor,
        cornerRadius = cr,
    )

    // 2. Optional active optical tint (amber gold, cyan horizon, crimson record)
    if (tintOverlay.alpha > 0f) {
        drawRoundRect(
            color = tintOverlay,
            cornerRadius = cr,
        )
    }

    // 3. Curved glass caustic sheen (top specular reflection fading downward)
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(GlassInnerSheenTop, GlassInnerSheenBottom, Color.Transparent),
            startY = 0f,
            endY = size.height * 0.85f,
        ),
        cornerRadius = cr,
    )

    // 4. Diagonal Fresnel refractive rim border
    val strokePx = borderWidth.toPx()
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(
                GlassSpecularTopLeft,
                GlassSpecularMid,
                GlassSpecularBottomRight,
            ),
            start = Offset(0f, 0f),
            end = Offset(size.width, size.height),
        ),
        cornerRadius = cr,
        style = Stroke(width = strokePx),
    )
}

@Composable
fun LiquidGlassCapsule(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = AxisDimens.GlassCapsuleHeight,
    fillColor: Color = GlassFillDark,
    tintOverlay: Color = Color.Transparent,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape: Shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .clip(shape)
            .liquidGlassBackground(
                cornerRadius = cornerRadius,
                fillColor = fillColor,
                tintOverlay = tintOverlay,
            ),
        contentAlignment = contentAlignment,
        content = content,
    )
}

@Composable
fun LiquidGlassBubbleButton(
    onClick: () -> Unit,
    contentDesc: String,
    modifier: Modifier = Modifier,
    size: Dp = AxisDimens.GlassBubbleSize,
    enabled: Boolean = true,
    fillColor: Color = GlassFillDark,
    tintOverlay: Color = Color.Transparent,
    content: @Composable BoxScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.90f else 1.0f,
        animationSpec = AxisMotion.bubbleSpring(),
        label = "bubblePressScale",
    )

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = size, minHeight = size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.45f
            }
            .clip(CircleShape)
            .liquidGlassBackground(
                cornerRadius = size / 2,
                fillColor = fillColor,
                tintOverlay = tintOverlay,
            )
            .semantics { contentDescription = contentDesc }
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true, color = Color.White),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

@Composable
fun LiquidGlassClickablePill(
    onClick: () -> Unit,
    contentDesc: String,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = AxisDimens.GlassCapsuleHeight,
    enabled: Boolean = true,
    fillColor: Color = GlassFillDark,
    tintOverlay: Color = Color.Transparent,
    content: @Composable BoxScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.93f else 1.0f,
        animationSpec = AxisMotion.bubbleSpring(),
        label = "pillPressScale",
    )
    val shape = RoundedCornerShape(cornerRadius)

    Box(
        modifier = modifier
            .defaultMinSize(minHeight = AxisDimens.TouchTargetMin)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.5f
            }
            .clip(shape)
            .liquidGlassBackground(
                cornerRadius = cornerRadius,
                fillColor = fillColor,
                tintOverlay = tintOverlay,
            )
            .semantics { contentDescription = contentDesc }
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true, color = Color.White),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

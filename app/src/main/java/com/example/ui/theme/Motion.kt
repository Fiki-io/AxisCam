package com.example.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.Dp

object AxisMotion {
    const val FAST_FADE_MS = 160
    const val STANDARD_FADE_MS = 240
    const val SHUTTER_FLASH_MS = 130

    fun <T> bubbleSpring() = spring<T>(
        dampingRatio = 0.68f,
        stiffness = 460f,
    )

    fun <T> morphSpring() = spring<T>(
        dampingRatio = 0.78f,
        stiffness = 380f,
    )

    fun dpBubbleSpring() = spring<Dp>(
        dampingRatio = 0.72f,
        stiffness = 420f,
    )

    fun floatGentleSpring() = spring<Float>(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )

    fun <T> fastTween() = tween<T>(durationMillis = FAST_FADE_MS)
}

package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val AxisDarkColorScheme = darkColorScheme(
    primary = AxisAmberGold,
    onPrimary = AxisBlack,
    secondary = AxisHorizonCyan,
    onSecondary = AxisBlack,
    tertiary = AxisRecordCrimson,
    onTertiary = AxisPureWhite,
    background = AxisBlack,
    onBackground = AxisPureWhite,
    surface = AxisObsidian,
    onSurface = AxisPureWhite,
    surfaceVariant = AxisCharcoal,
    onSurfaceVariant = AxisMutedWhite,
    error = AxisRecordCrimson,
    onError = AxisPureWhite,
)

@Composable
fun AxisCamTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = AxisDarkColorScheme,
        typography = AxisTypography,
        content = content,
    )
}

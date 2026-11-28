package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.AxisAmberGold
import com.example.ui.theme.AxisBlack
import com.example.ui.theme.AxisDimens
import com.example.ui.theme.AxisMutedWhite
import com.example.ui.theme.AxisPureWhite
import com.example.ui.theme.GlassFillAmberTint
import com.example.ui.theme.GlassFillElevated

@Composable
fun CameraPermissionGate(
    permanentlyDenied: Boolean,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AxisBlack)
            .padding(AxisDimens.SpacingLg),
        contentAlignment = Alignment.Center,
    ) {
        LiquidGlassCapsule(
            modifier = Modifier.widthIn(max = 360.dp),
            cornerRadius = AxisDimens.GlassPopoverCorner,
            fillColor = GlassFillElevated,
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AxisDimens.SpacingMd),
            ) {
                LiquidGlassCapsule(
                    modifier = Modifier.size(64.dp),
                    cornerRadius = 32.dp,
                    tintOverlay = GlassFillAmberTint,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CameraAlt,
                        contentDescription = null,
                        tint = AxisAmberGold,
                        modifier = Modifier.size(30.dp),
                    )
                }

                Text(
                    text = stringResource(R.string.perm_camera_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = AxisPureWhite,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = stringResource(
                        if (permanentlyDenied) R.string.perm_camera_denied_permanent else R.string.perm_camera_rationale,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = AxisMutedWhite,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(AxisDimens.SpacingXs))

                val actionLabel = stringResource(
                    if (permanentlyDenied) R.string.action_open_settings else R.string.action_grant_permission,
                )
                LiquidGlassClickablePill(
                    onClick = if (permanentlyDenied) onOpenSettings else onRequestPermission,
                    contentDesc = actionLabel,
                    tintOverlay = GlassFillAmberTint,
                    modifier = Modifier.testTag("permission_action_button"),
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.titleMedium,
                        color = AxisAmberGold,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}

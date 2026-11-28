package com.example.ui.crash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.AxisCamApplication
import com.example.MainActivity
import com.example.R
import com.example.ui.components.LiquidGlassCapsule
import com.example.ui.components.LiquidGlassClickablePill
import com.example.ui.theme.AxisAmberGold
import com.example.ui.theme.AxisBlack
import com.example.ui.theme.AxisCamTheme
import com.example.ui.theme.AxisDimens
import com.example.ui.theme.AxisMutedWhite
import com.example.ui.theme.AxisPureWhite
import com.example.ui.theme.GlassFillAmberTint
import com.example.ui.theme.GlassFillCrimsonTint
import com.example.ui.theme.GlassFillDark
import com.example.ui.theme.GlassFillElevated
import java.io.File

class CrashReportActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        val reportText = intent.getStringExtra(EXTRA_CRASH_REPORT)
            ?.takeIf { it.isNotBlank() }
            ?: runCatching {
                File(cacheDir, AxisCamApplication.CRASH_LOG_FILENAME).takeIf { it.exists() }?.readText()
            }.getOrNull()
            ?: getString(R.string.crash_no_log)

        setContent {
            AxisCamTheme {
                CrashReportScreen(
                    reportText = reportText,
                    onCopyLog = { copyToClipboard(reportText) },
                    onRestartApp = { restartMainActivity() },
                )
            }
        }
    }

    private fun copyToClipboard(report: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("AxisCam Crash Log", report))
        Toast.makeText(this, getString(R.string.crash_copied), Toast.LENGTH_SHORT).show()
    }

    private fun restartMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        startActivity(intent)
        finish()
    }

    companion object {
        const val EXTRA_CRASH_REPORT = "extra_crash_report"
    }
}

@Composable
private fun CrashReportScreen(
    reportText: String,
    onCopyLog: () -> Unit,
    onRestartApp: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AxisBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(AxisDimens.ScreenHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(AxisDimens.SpacingMd),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = AxisDimens.SpacingSm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AxisDimens.SpacingMd),
        ) {
            LiquidGlassCapsule(
                modifier = Modifier.size(48.dp),
                cornerRadius = 24.dp,
                tintOverlay = GlassFillCrimsonTint,
            ) {
                Icon(
                    imageVector = Icons.Rounded.BugReport,
                    contentDescription = null,
                    tint = AxisPureWhite,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.crash_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = AxisPureWhite,
                )
                Text(
                    text = stringResource(R.string.crash_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = AxisMutedWhite,
                )
            }
        }

        LiquidGlassCapsule(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            cornerRadius = AxisDimens.GlassPopoverCorner,
            fillColor = GlassFillElevated,
            contentAlignment = Alignment.TopStart,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .horizontalScroll(rememberScrollState())
                    .padding(AxisDimens.SpacingMd),
            ) {
                SelectionContainer {
                    Text(
                        text = reportText,
                        style = MaterialTheme.typography.labelSmall,
                        color = AxisPureWhite,
                        modifier = Modifier.testTag("crash_log_text"),
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = AxisDimens.SpacingSm),
            horizontalArrangement = Arrangement.spacedBy(AxisDimens.SpacingMd),
        ) {
            val copyLabel = stringResource(R.string.crash_copy_log)
            LiquidGlassClickablePill(
                onClick = onCopyLog,
                contentDesc = copyLabel,
                fillColor = GlassFillElevated,
                tintOverlay = GlassFillAmberTint,
                modifier = Modifier
                    .weight(1f)
                    .testTag("crash_copy_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        tint = AxisAmberGold,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = copyLabel,
                        style = MaterialTheme.typography.titleMedium,
                        color = AxisAmberGold,
                    )
                }
            }

            val restartLabel = stringResource(R.string.crash_restart_app)
            LiquidGlassClickablePill(
                onClick = onRestartApp,
                contentDesc = restartLabel,
                fillColor = GlassFillDark,
                modifier = Modifier
                    .weight(1f)
                    .testTag("crash_restart_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = AxisPureWhite,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = restartLabel,
                        style = MaterialTheme.typography.titleMedium,
                        color = AxisPureWhite,
                    )
                }
            }
        }
    }
}

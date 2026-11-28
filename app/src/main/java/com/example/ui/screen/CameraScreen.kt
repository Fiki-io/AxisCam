package com.example.ui.screen

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.engine.model.CaptureMode
import com.example.engine.model.StabilizationMode
import com.example.ui.components.BottomCameraControlDock
import com.example.ui.components.CameraPermissionGate
import com.example.ui.components.FluidModeBubbleSwitcher
import com.example.ui.components.FocusAndExposureReticle
import com.example.ui.components.HorizonLevelOverlay
import com.example.ui.components.LiquidStatusPill
import com.example.ui.components.ResolutionFpsBubblePopover
import com.example.ui.components.StabilizationBubblePopover
import com.example.ui.components.TopLiquidGlassBar
import com.example.ui.components.ZoomBubbleDial
import com.example.ui.theme.AxisBlack
import com.example.ui.theme.AxisDimens
import com.example.ui.theme.AxisMotion
import com.example.ui.theme.ShutterFlashOverlay
import com.example.viewmodel.CameraViewModel
import kotlin.math.roundToInt

private enum class ActiveTopPopover {
    NONE,
    RESOLUTION,
    STABILIZATION,
}

@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    var hasCameraPermission by remember {
        mutableStateOf(isPermissionGranted(context, Manifest.permission.CAMERA))
    }
    var hasAudioPermission by remember {
        mutableStateOf(isPermissionGranted(context, Manifest.permission.RECORD_AUDIO))
    }
    var cameraPermissionRequestedOnce by remember { mutableStateOf(false) }
    var audioPermissionRequestedForRecord by remember { mutableStateOf(false) }
    var activePopover by remember { mutableStateOf(ActiveTopPopover.NONE) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        cameraPermissionRequestedOnce = true
        hasCameraPermission = granted
        if (granted) {
            viewModel.onCameraPermissionGranted()
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasAudioPermission = granted
        if (audioPermissionRequestedForRecord) {
            audioPermissionRequestedForRecord = false
            viewModel.onPrimaryShutterAction(hasAudioPermission = granted)
        }
    }

    // Request CAMERA permission just-in-time on launch if missing
    LaunchedEffect(Unit) {
        if (hasCameraPermission) {
            viewModel.onCameraPermissionGranted()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Re-check permissions & lifecycle camera ownership on resume/pause
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    val camGranted = isPermissionGranted(context, Manifest.permission.CAMERA)
                    hasCameraPermission = camGranted
                    hasAudioPermission = isPermissionGranted(context, Manifest.permission.RECORD_AUDIO)
                    if (camGranted) {
                        viewModel.onCameraPermissionGranted()
                        viewModel.onResume()
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    viewModel.onPause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (!hasCameraPermission) {
        val activity = context as? Activity
        val permanentlyDenied = cameraPermissionRequestedOnce &&
            activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)

        CameraPermissionGate(
            permanentlyDenied = permanentlyDenied,
            onRequestPermission = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
            onOpenSettings = { openAppSettings(context) },
            modifier = modifier,
        )
        return
    }

    // Brief optical shutter flash animation when capturing a photo
    val shutterFlashAlpha = remember { Animatable(0f) }
    LaunchedEffect(uiState.shutterFlashTick) {
        if (uiState.shutterFlashTick > 0L) {
            shutterFlashAlpha.snapTo(0.75f)
            shutterFlashAlpha.animateTo(0f, tween(durationMillis = AxisMotion.SHUTTER_FLASH_MS))
        }
    }

    val previewCd = stringResource(R.string.cd_camera_preview)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(AxisBlack),
    ) {
        val density = LocalDensity.current
        val viewportWidthPx = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
        val viewportHeightPx = with(density) { maxHeight.toPx().coerceAtLeast(1f) }

        // 1. Live Full-Bleed OpenGL ES Stabilized Camera Viewfinder
        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(
                        object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) {
                                viewModel.onPreviewSurfaceAvailable(holder.surface, width, height)
                            }

                            override fun surfaceChanged(
                                holder: SurfaceHolder,
                                format: Int,
                                width: Int,
                                height: Int,
                            ) {
                                viewModel.onPreviewSurfaceAvailable(holder.surface, width, height)
                                viewModel.onPreviewSurfaceChanged(width, height)
                            }

                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                viewModel.onPreviewSurfaceDestroyed()
                            }
                        },
                    )
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .testTag("camera_preview_surface")
                .semantics { contentDescription = previewCd }
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, zoom, _ ->
                        if (zoom != 1f) {
                            activePopover = ActiveTopPopover.NONE
                            viewModel.onPinchZoom(zoom)
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (activePopover != ActiveTopPopover.NONE) {
                            activePopover = ActiveTopPopover.NONE
                        } else {
                            viewModel.onTapToFocus(
                                normalizedX = (offset.x / viewportWidthPx).coerceIn(0f, 1f),
                                normalizedY = (offset.y / viewportHeightPx).coerceIn(0f, 1f),
                            )
                        }
                    }
                }
                .pointerInput(uiState.focusReticle.visible) {
                    if (uiState.focusReticle.visible && uiState.supportsExposureComp) {
                        detectVerticalDragGestures { change, dragAmount ->
                            change.consume()
                            viewModel.onExposureSliderDrag(-dragAmount / (viewportHeightPx * 0.28f))
                        }
                    }
                },
        )

        // 2. Optical Shutter Flash Feedback Overlay
        if (shutterFlashAlpha.value > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ShutterFlashOverlay.copy(alpha = shutterFlashAlpha.value)),
            )
        }

        // 3. Tap-to-Focus Optical Reticle & Exposure Slider
        if (uiState.focusReticle.visible) {
            val reticleHalfPx = with(density) { (AxisDimens.FocusReticleSize / 2).toPx() }
            val offsetX = (uiState.focusReticle.normalizedX * viewportWidthPx - reticleHalfPx).roundToInt()
            val offsetY = (uiState.focusReticle.normalizedY * viewportHeightPx - reticleHalfPx).roundToInt()
            FocusAndExposureReticle(
                reticle = uiState.focusReticle,
                exposureNormalized = uiState.exposureCompNormalized,
                supportsExposureComp = uiState.supportsExposureComp,
                modifier = Modifier.offset { IntOffset(offsetX, offsetY) },
            )
        }

        // 4. Live Horizon Level Overlay (shown ONLY when Horizon Lock mode is active)
        if (uiState.stabilizationMode == StabilizationMode.HORIZON) {
            HorizonLevelOverlay(
                rollDegrees = uiState.horizonRollDeg,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // 5. Top Floating Liquid Glass Controls & Bubble Popovers
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            TopLiquidGlassBar(
                flashMode = uiState.flashMode,
                supportsFlash = uiState.supportsFlash,
                stabilizationMode = uiState.stabilizationMode,
                resolutionPreset = uiState.resolutionPreset,
                targetFps = uiState.targetFps,
                isRecording = uiState.isRecording,
                recordingElapsedSec = uiState.recordingElapsedSec,
                onFlashClick = {
                    activePopover = ActiveTopPopover.NONE
                    viewModel.cycleFlashMode()
                },
                onResolutionClick = {
                    activePopover = if (activePopover == ActiveTopPopover.RESOLUTION) {
                        ActiveTopPopover.NONE
                    } else {
                        ActiveTopPopover.RESOLUTION
                    }
                },
                onStabilizationClick = {
                    activePopover = if (activePopover == ActiveTopPopover.STABILIZATION) {
                        ActiveTopPopover.NONE
                    } else {
                        ActiveTopPopover.STABILIZATION
                    }
                },
            )

            ResolutionFpsBubblePopover(
                visible = activePopover == ActiveTopPopover.RESOLUTION && !uiState.isRecording,
                availableResolutions = uiState.availableResolutions,
                selectedResolution = uiState.resolutionPreset,
                availableFps = uiState.availableFps,
                selectedFps = uiState.targetFps,
                onSelectResolution = { preset ->
                    viewModel.selectResolutionPreset(preset)
                },
                onSelectFps = { fps ->
                    viewModel.selectTargetFps(fps)
                },
                modifier = Modifier.padding(horizontal = AxisDimens.ScreenHorizontalPadding),
            )

            StabilizationBubblePopover(
                visible = activePopover == ActiveTopPopover.STABILIZATION && !uiState.isRecording,
                selected = uiState.stabilizationMode,
                onSelect = { mode ->
                    viewModel.selectStabilizationMode(mode)
                    activePopover = ActiveTopPopover.NONE
                },
                modifier = Modifier.padding(horizontal = AxisDimens.ScreenHorizontalPadding),
            )

            LiquidStatusPill(
                statusMessage = uiState.statusMessage,
                modifier = Modifier.padding(top = AxisDimens.SpacingSm),
            )
        }

        // 6. Bottom iPhone-Style Liquid Glass Control Stack (Zoom Dial -> Mode Bubbles -> Shutter Dock)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = AxisDimens.BottomDockBottomPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AxisDimens.SpacingMd),
        ) {
            ZoomBubbleDial(
                currentZoom = uiState.currentZoom,
                targetZoom = uiState.targetZoom,
                minZoom = uiState.minZoom,
                maxZoom = uiState.maxZoom,
                presets = uiState.zoomPresets,
                onSelectZoom = { target ->
                    activePopover = ActiveTopPopover.NONE
                    viewModel.setZoomTarget(target)
                },
            )

            FluidModeBubbleSwitcher(
                selectedMode = uiState.captureMode,
                enabled = !uiState.isRecording,
                onSelectMode = { mode ->
                    activePopover = ActiveTopPopover.NONE
                    viewModel.selectCaptureMode(mode)
                },
            )

            BottomCameraControlDock(
                captureMode = uiState.captureMode,
                isRecording = uiState.isRecording,
                isCapturingPhoto = uiState.isCapturingPhoto,
                canSwitchCamera = uiState.canSwitchCamera,
                lastMediaItem = uiState.lastMediaItem,
                lastMediaThumbnail = uiState.lastMediaThumbnail,
                onShutterClick = {
                    activePopover = ActiveTopPopover.NONE
                    if (uiState.captureMode == CaptureMode.VIDEO && !uiState.isRecording && !hasAudioPermission) {
                        audioPermissionRequestedForRecord = true
                        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        viewModel.onPrimaryShutterAction(hasAudioPermission = hasAudioPermission)
                    }
                },
                onSwitchCameraClick = {
                    activePopover = ActiveTopPopover.NONE
                    viewModel.switchCamera()
                },
                onGalleryClick = {
                    val item = uiState.lastMediaItem ?: return@BottomCameraControlDock
                    openMediaInGallery(context, item.uri, item.isVideo)
                },
            )
        }
    }
}

private fun isPermissionGranted(context: Context, permission: String): Boolean {
    return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

private fun openMediaInGallery(context: Context, uri: Uri, isVideo: Boolean) {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, if (isVideo) "video/mp4" else "image/jpeg")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        android.widget.Toast.makeText(
            context,
            context.getString(R.string.error_no_gallery_app),
            android.widget.Toast.LENGTH_SHORT,
        ).show()
    }
}

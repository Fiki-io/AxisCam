package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraManager
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.engine.camera.Camera2Controller
import com.example.engine.camera.CameraCapabilityScanner
import com.example.engine.gl.CameraGlRenderer
import com.example.engine.model.AxisEngineConstants
import com.example.engine.model.CameraLensProfile
import com.example.engine.model.CameraStatusMessage
import com.example.engine.model.CaptureMode
import com.example.engine.model.FlashMode
import com.example.engine.model.FocusReticleState
import com.example.engine.model.LastMediaItem
import com.example.engine.model.StabilizationMode
import com.example.engine.model.VideoResolutionPreset
import com.example.engine.nativebridge.NativeEngineBridge
import com.example.engine.recorder.VideoRecorderEngine
import com.example.engine.sensor.ImuSensorController
import com.example.engine.storage.MediaStoreRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class CameraUiState(
    val isCameraReady: Boolean = false,
    val captureMode: CaptureMode = CaptureMode.VIDEO,
    val stabilizationMode: StabilizationMode = StabilizationMode.ULTRA,
    val resolutionPreset: VideoResolutionPreset = VideoResolutionPreset.FHD_1080P,
    val availableResolutions: List<VideoResolutionPreset> = listOf(VideoResolutionPreset.FHD_1080P),
    val targetFps: Int = 30,
    val availableFps: List<Int> = listOf(30),
    val flashMode: FlashMode = FlashMode.OFF,
    val supportsFlash: Boolean = false,
    val supportsOis: Boolean = false,
    val isFrontCamera: Boolean = false,
    val canSwitchCamera: Boolean = false,
    val minZoom: Float = 1.0f,
    val maxZoom: Float = 15.0f,
    val currentZoom: Float = 1.0f,
    val targetZoom: Float = 1.0f,
    val zoomPresets: List<Float> = listOf(1.0f, 2.0f, 3.0f, 5.0f),
    val horizonRollDeg: Float = 0.0f,
    val isRecording: Boolean = false,
    val recordingElapsedSec: Long = 0L,
    val isCapturingPhoto: Boolean = false,
    val shutterFlashTick: Long = 0L,
    val focusReticle: FocusReticleState = FocusReticleState(0.5f, 0.5f, visible = false, locked = false),
    val exposureCompNormalized: Float = 0f,
    val supportsExposureComp: Boolean = false,
    val lastMediaItem: LastMediaItem? = null,
    val lastMediaThumbnail: Bitmap? = null,
    val statusMessage: CameraStatusMessage? = null,
)

class CameraViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val mediaStoreRepository = MediaStoreRepository(appContext)
    private val videoRecorder = VideoRecorderEngine(mediaStoreRepository)

    private var nativeBridge: NativeEngineBridge? = null
    private var imuController: ImuSensorController? = null
    private var glRenderer: CameraGlRenderer? = null
    private var camera2Controller: Camera2Controller? = null

    private var rearMainProfile: CameraLensProfile? = null
    private var rearAuxWideProfile: CameraLensProfile? = null
    private var frontProfile: CameraLensProfile? = null
    private var activeProfile: CameraLensProfile? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var activeStreamSize: Size = Size(1920, 1080)

    private var isEngineInitialized = false
    private var isPermissionGranted = false
    private var isResumed = false
    private var exposureStepsCurrent = 0
    private var recordStartMs = 0L

    private var recordingTimerJob: Job? = null
    private var focusDismissJob: Job? = null
    private var statusDismissJob: Job? = null

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    fun onCameraPermissionGranted() {
        if (isPermissionGranted && isEngineInitialized) {
            if (isResumed) openActiveCameraIfReady()
            return
        }
        isPermissionGranted = true
        initializeEngineAndScan()
        refreshLatestMedia()
    }

    fun onResume() {
        isResumed = true
        if (isPermissionGranted && isEngineInitialized) {
            imuController?.start()
            openActiveCameraIfReady()
        }
    }

    fun onPause() {
        isResumed = false
        if (_uiState.value.isRecording) {
            stopVideoRecording()
        }
        camera2Controller?.closeCamera()
        imuController?.stop()
    }

    fun onPreviewSurfaceAvailable(surface: Surface, width: Int, height: Int) {
        glRenderer?.setPreviewSurface(surface, width, height)
    }

    fun onPreviewSurfaceChanged(width: Int, height: Int) {
        glRenderer?.updatePreviewViewport(width, height)
    }

    fun onPreviewSurfaceDestroyed() {
        glRenderer?.setPreviewSurface(null, 0, 0)
    }

    fun selectCaptureMode(mode: CaptureMode) {
        val state = _uiState.value
        if (state.isRecording || state.captureMode == mode) return
        val needsSessionReopen = state.stabilizationMode == StabilizationMode.OFF
        _uiState.update { it.copy(captureMode = mode) }
        if (needsSessionReopen || mode == CaptureMode.VIDEO || mode == CaptureMode.PHOTO) {
            openActiveCameraIfReady()
        }
    }

    fun selectStabilizationMode(mode: StabilizationMode) {
        val state = _uiState.value
        if (state.isRecording || state.stabilizationMode == mode) return

        val prevMode = state.stabilizationMode
        nativeBridge?.setStabilizationMode(mode)
        _uiState.update { it.copy(stabilizationMode = mode) }
        reconfigureZoomHandoverCeiling()

        val needsReopen = (prevMode == StabilizationMode.HORIZON) != (mode == StabilizationMode.HORIZON) ||
            (state.captureMode == CaptureMode.PHOTO &&
                ((prevMode == StabilizationMode.OFF) != (mode == StabilizationMode.OFF)))
        if (needsReopen) {
            openActiveCameraIfReady()
        } else {
            // Immediately toggle Hardware OIS OFF/ON and scene mode on the active session
            camera2Controller?.setStabilizationMode(mode)
        }
    }

    fun selectResolutionPreset(preset: VideoResolutionPreset) {
        val state = _uiState.value
        if (state.isRecording || state.resolutionPreset == preset) return
        if (preset !in state.availableResolutions) return
        val prevIs4k = state.resolutionPreset == VideoResolutionPreset.UHD_4K
        val nextIs4k = preset == VideoResolutionPreset.UHD_4K
        _uiState.update { it.copy(resolutionPreset = preset) }
        reconfigureZoomHandoverCeiling()
        if (prevIs4k != nextIs4k && state.stabilizationMode != StabilizationMode.HORIZON) {
            openActiveCameraIfReady()
        }
    }

    fun selectTargetFps(fps: Int) {
        val state = _uiState.value
        if (state.isRecording || state.targetFps == fps) return
        if (fps !in state.availableFps) return
        _uiState.update { it.copy(targetFps = fps) }
        openActiveCameraIfReady()
    }

    fun cycleFlashMode() {
        val state = _uiState.value
        if (!state.supportsFlash) return
        val next = if (state.captureMode == CaptureMode.VIDEO) {
            if (state.flashMode == FlashMode.ON) FlashMode.OFF else FlashMode.ON
        } else {
            when (state.flashMode) {
                FlashMode.OFF -> FlashMode.AUTO
                FlashMode.AUTO -> FlashMode.ON
                FlashMode.ON -> FlashMode.OFF
            }
        }
        _uiState.update { it.copy(flashMode = next) }
        camera2Controller?.setFlashMode(next)
    }

    fun switchCamera() {
        val state = _uiState.value
        if (state.isRecording || !state.canSwitchCamera) return

        val switchToFront = !state.isFrontCamera
        val nextProfile = if (switchToFront) frontProfile else rearMainProfile
        if (nextProfile == null) return

        activeProfile = nextProfile
        exposureStepsCurrent = 0
        nativeBridge?.resetStabilization()
        applyProfileToState(nextProfile, resetZoom = true)
        openActiveCameraIfReady()
    }

    fun setZoomTarget(targetZoom: Float, immediate: Boolean = false) {
        val state = _uiState.value
        val clamped = targetZoom.coerceIn(state.minZoom, state.maxZoom)

        // If device genuinely exposes a hidden auxiliary ultrawide lens, handle physical handover cleanly
        val auxWide = rearAuxWideProfile
        val mainRear = rearMainProfile
        if (!state.isFrontCamera && auxWide != null && mainRear != null && !state.isRecording) {
            val currentlyAux = activeProfile?.cameraId == auxWide.cameraId
            if (clamped < 0.98f && !currentlyAux) {
                activeProfile = auxWide
                nativeBridge?.resetStabilization()
                openActiveCameraIfReady()
            } else if (clamped >= 0.98f && currentlyAux) {
                activeProfile = mainRear
                nativeBridge?.resetStabilization()
                openActiveCameraIfReady()
            }
        }

        _uiState.update { it.copy(targetZoom = clamped) }
        nativeBridge?.setZoomTarget(clamped, immediate = immediate)
    }

    fun onPinchZoom(scaleFactor: Float) {
        val state = _uiState.value
        val next = (state.targetZoom * scaleFactor).coerceIn(state.minZoom, state.maxZoom)
        setZoomTarget(next, immediate = false)
    }

    fun onTapToFocus(normalizedX: Float, normalizedY: Float) {
        camera2Controller?.triggerFocusAndMetering(normalizedX, normalizedY)
        _uiState.update {
            it.copy(
                focusReticle = FocusReticleState(
                    normalizedX = normalizedX,
                    normalizedY = normalizedY,
                    visible = true,
                    locked = false,
                ),
            )
        }
        scheduleFocusReticleDismiss()
    }

    fun onExposureSliderDrag(deltaNormalized: Float) {
        val profile = activeProfile ?: return
        val range = profile.exposureCompRange
        if (range.lower >= range.upper) return

        val nextNorm = (_uiState.value.exposureCompNormalized + deltaNormalized).coerceIn(-1f, 1f)
        val steps = if (nextNorm >= 0f) {
            (nextNorm * range.upper).toInt()
        } else {
            (-nextNorm * range.lower).toInt()
        }.coerceIn(range.lower, range.upper)

        if (steps != exposureStepsCurrent) {
            exposureStepsCurrent = steps
            camera2Controller?.setExposureCompensation(steps)
        }
        _uiState.update { it.copy(exposureCompNormalized = nextNorm) }
        scheduleFocusReticleDismiss()
    }

    fun onPrimaryShutterAction(hasAudioPermission: Boolean) {
        val state = _uiState.value
        when (state.captureMode) {
            CaptureMode.PHOTO -> capturePhoto()
            CaptureMode.VIDEO -> {
                if (state.isRecording) {
                    stopVideoRecording()
                } else {
                    startVideoRecording(hasAudioPermission)
                }
            }
        }
    }

    private fun initializeEngineAndScan() {
        try {
            val bridge = NativeEngineBridge()
            nativeBridge = bridge

            val renderer = CameraGlRenderer(
                nativeBridge = bridge,
                onHardwareZoomRequest = { hwZoom ->
                    camera2Controller?.setHardwareZoom(hwZoom)
                },
                onTelemetryUpdate = { effectiveZoom, horizonRollDeg ->
                    _uiState.update { state ->
                        state.copy(
                            currentZoom = effectiveZoom,
                            horizonRollDeg = horizonRollDeg,
                        )
                    }
                },
                onSurfaceTextureReady = { st ->
                    surfaceTexture = st
                    if (isResumed) {
                        openActiveCameraIfReady()
                    }
                },
            )
            glRenderer = renderer

            val imu = ImuSensorController(
                context = appContext,
                nativeBridge = bridge,
                onGyroTimestamp = { tsNs -> renderer.recordLatestGyroTimestamp(tsNs) },
            )
            imuController = imu

            val cam2 = Camera2Controller(
                cameraManager = cameraManager,
                onCaptureStartZoom = { tsNs, reqZoom -> renderer.submitCaptureStartZoom(tsNs, reqZoom) },
                onFrameMetadata = { meta -> renderer.submitFrameMetadata(meta) },
                onAppliedHardwareZoom = { appliedHw -> bridge.setAppliedHardwareZoom(appliedHw) },
                onSessionConfigured = { configuredProfile, configuredSize ->
                    renderer.onNewSessionConfigured(configuredProfile, configuredSize)
                },
                onError = { message ->
                    val current = activeProfile
                    if (current != null && current.isAuxiliaryWide && rearMainProfile != null) {
                        // OEM HAL rejected opening hidden auxiliary lens; fall back cleanly to rear main
                        rearAuxWideProfile = null
                        activeProfile = rearMainProfile
                        nativeBridge?.resetStabilization()
                        applyProfileToState(rearMainProfile!!, resetZoom = true)
                        openActiveCameraIfReady()
                    } else {
                        showStatus(CameraStatusMessage.ErrorText(message))
                    }
                },
            )
            camera2Controller = cam2

            val scan = CameraCapabilityScanner(cameraManager).scan()
            rearMainProfile = scan.rearMain
            rearAuxWideProfile = scan.rearAuxWide
            frontProfile = scan.front

            val initialProfile = scan.rearMain ?: scan.front
            if (initialProfile == null) {
                showStatus(CameraStatusMessage.ErrorText(appContext.getString(R.string.error_camera_session)))
                return
            }

            activeProfile = initialProfile
            bridge.setStabilizationMode(_uiState.value.stabilizationMode)
            applyProfileToState(initialProfile, resetZoom = true)

            isEngineInitialized = true
            renderer.start()
            if (isResumed) {
                imu.start()
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed initializing AxisCam native engine", e)
            showStatus(
                CameraStatusMessage.ErrorText(
                    e.message ?: appContext.getString(R.string.error_native_engine),
                ),
            )
        }
    }

    private fun applyProfileToState(profile: CameraLensProfile, resetZoom: Boolean) {
        val hasAuxWide = !profile.isFront && rearAuxWideProfile != null
        val globalMinZoom = when {
            hasAuxWide -> 0.6f
            profile.minZoom < 0.95f -> profile.minZoom
            else -> 1.0f
        }
        val maxZoom = profile.maxZoom.coerceAtLeast(1.0f)

        val presets = buildList {
            if (globalMinZoom <= 0.7f) add(0.6f)
            add(1.0f)
            if (maxZoom >= 2.0f) add(2.0f)
            if (!profile.isFront && maxZoom >= 3.0f) add(3.0f)
            if (!profile.isFront && maxZoom >= 5.0f) add(5.0f)
        }

        val currentRes = _uiState.value.resolutionPreset
        val resolvedRes = if (currentRes in profile.supportedOutputPresets) {
            currentRes
        } else {
            profile.supportedOutputPresets.firstOrNull() ?: VideoResolutionPreset.FHD_1080P
        }

        val currentFps = _uiState.value.targetFps
        val resolvedFps = if (currentFps in profile.supportedFps) {
            currentFps
        } else {
            profile.supportedFps.maxOrNull() ?: 30
        }

        _uiState.update { state ->
            state.copy(
                isCameraReady = true,
                isFrontCamera = profile.isFront,
                canSwitchCamera = rearMainProfile != null && frontProfile != null,
                supportsFlash = profile.supportsFlash,
                flashMode = if (profile.supportsFlash) state.flashMode else FlashMode.OFF,
                supportsOis = profile.supportsOis,
                minZoom = globalMinZoom,
                maxZoom = maxZoom,
                currentZoom = if (resetZoom) 1.0f else state.currentZoom.coerceIn(globalMinZoom, maxZoom),
                targetZoom = if (resetZoom) 1.0f else state.targetZoom.coerceIn(globalMinZoom, maxZoom),
                zoomPresets = presets,
                availableResolutions = profile.supportedOutputPresets,
                resolutionPreset = resolvedRes,
                availableFps = profile.supportedFps,
                targetFps = resolvedFps,
                supportsExposureComp = profile.exposureCompRange.lower < profile.exposureCompRange.upper,
                exposureCompNormalized = 0f,
            )
        }

        reconfigureZoomHandoverCeiling()
        if (resetZoom) {
            nativeBridge?.setZoomTarget(1.0f, immediate = true)
            nativeBridge?.setAppliedHardwareZoom(1.0f)
        }
    }

    private fun reconfigureZoomHandoverCeiling() {
        val bridge = nativeBridge ?: return
        val profile = activeProfile ?: return
        val state = _uiState.value

        // Keep generous GPU zoom ceiling so 1x..1.85x zoom stays 100% zero-latency GPU
        // (leveraging 4K oversampled stream on 1080p) before handing off smoothly to Camera2 HAL zoom
        val streamShort = minOf(activeStreamSize.width, activeStreamSize.height).toFloat()
        val outputShort = state.resolutionPreset.shortWidth.toFloat()
        val baseCrop = bridge.getBaseCropScale().coerceAtLeast(1.0f)
        val rawOversampleRatio = (streamShort / (outputShort * baseCrop)).coerceIn(1.0f, 2.2f)
        val losslessGpuCeiling = if (state.captureMode == CaptureMode.VIDEO) {
            when (state.resolutionPreset) {
                VideoResolutionPreset.FHD_1080P -> maxOf(rawOversampleRatio, 1.85f)
                VideoResolutionPreset.QHD_2K -> maxOf(rawOversampleRatio, 1.50f)
                VideoResolutionPreset.UHD_4K -> maxOf(rawOversampleRatio, 1.25f)
            }
        } else {
            1.85f
        }

        val effectiveMinZoom = if (!state.isFrontCamera && rearAuxWideProfile != null) {
            0.6f
        } else {
            profile.minZoom.coerceAtLeast(1.0f)
        }
        val effectiveMaxZoom = if (!state.isFrontCamera && rearMainProfile != null) {
            rearMainProfile!!.maxZoom.coerceAtLeast(1.0f)
        } else {
            profile.maxZoom.coerceAtLeast(1.0f)
        }

        bridge.configureZoom(
            minZoom = effectiveMinZoom,
            maxZoom = effectiveMaxZoom,
            maxLosslessGpuZoom = losslessGpuCeiling,
        )
    }

    private fun openActiveCameraIfReady() {
        val profile = activeProfile ?: return
        val st = surfaceTexture ?: return
        val cam2 = camera2Controller ?: return
        val renderer = glRenderer ?: return
        val state = _uiState.value

        cam2.openCamera(
            profile = profile,
            surfaceTexture = st,
            captureMode = state.captureMode,
            stabilizationMode = state.stabilizationMode,
            resolutionPreset = state.resolutionPreset,
            targetFps = state.targetFps,
            flashMode = state.flashMode,
            exposureComp = exposureStepsCurrent,
            onStreamConfigured = { configuredSize ->
                activeStreamSize = configuredSize
                renderer.updateCameraConfig(profile, configuredSize)
                reconfigureZoomHandoverCeiling()
            },
        )
    }

    private fun capturePhoto() {
        val state = _uiState.value
        if (state.isCapturingPhoto || state.isRecording) return

        _uiState.update {
            it.copy(
                isCapturingPhoto = true,
                shutterFlashTick = SystemClock.uptimeMillis(),
            )
        }

        if (state.stabilizationMode == StabilizationMode.OFF) {
            // Full sensor OIS JPEG (4096x3072 on Infinix X6879)
            camera2Controller?.captureFullSensorJpeg { result ->
                viewModelScope.launch(Dispatchers.IO) {
                    val saved = result.fold(
                        onSuccess = { bytes -> mediaStoreRepository.savePhotoJpegBytes(bytes) },
                        onFailure = { err -> Result.failure(err) },
                    )
                    handlePhotoSaveResult(saved)
                }
            }
        } else {
            // Stabilized high-res GPU FBO capture (identical 3D Homography + Rolling Shutter + Horizon Lock to viewfinder)
            val streamLong = maxOf(activeStreamSize.width, activeStreamSize.height)
            val targetH = streamLong.coerceIn(1920, 3840)
            val targetW = ((targetH * 9f) / 16f).toInt().let { it - (it % 2) }

            glRenderer?.captureStabilizedPhoto(width = targetW, height = targetH) { result ->
                viewModelScope.launch(Dispatchers.IO) {
                    val saved = result.fold(
                        onSuccess = { bitmap ->
                            try {
                                mediaStoreRepository.saveStabilizedBitmap(bitmap)
                            } finally {
                                bitmap.recycle()
                            }
                        },
                        onFailure = { err -> Result.failure(err) },
                    )
                    handlePhotoSaveResult(saved)
                }
            }
        }
    }

    private suspend fun handlePhotoSaveResult(result: Result<LastMediaItem>) {
        result.fold(
            onSuccess = { item ->
                val thumb = mediaStoreRepository.loadThumbnail(item)
                _uiState.update {
                    it.copy(
                        isCapturingPhoto = false,
                        lastMediaItem = item,
                        lastMediaThumbnail = thumb,
                    )
                }
                showStatus(CameraStatusMessage.PhotoSaved)
            },
            onFailure = { err ->
                _uiState.update { it.copy(isCapturingPhoto = false) }
                showStatus(
                    CameraStatusMessage.ErrorText(
                        err.message ?: appContext.getString(R.string.error_photo_save),
                    ),
                )
            },
        )
    }

    private fun startVideoRecording(hasAudioPermission: Boolean) {
        val state = _uiState.value
        if (state.isRecording) return
        val renderer = glRenderer ?: return

        viewModelScope.launch(Dispatchers.IO) {
            val startResult = videoRecorder.start(
                preset = state.resolutionPreset,
                fps = state.targetFps,
                withAudio = hasAudioPermission,
            )
            startResult.fold(
                onSuccess = { session ->
                    renderer.attachEncoderSurface(
                        surface = session.inputSurface,
                        width = session.width,
                        height = session.height,
                        startElapsedNs = session.startElapsedNs,
                    )
                    recordStartMs = SystemClock.elapsedRealtime()
                    _uiState.update {
                        it.copy(
                            isRecording = true,
                            recordingElapsedSec = 0L,
                        )
                    }
                    if (!session.audioActive) {
                        showStatus(CameraStatusMessage.RecordingWithoutAudio)
                    }
                    startRecordingTimer()
                },
                onFailure = { err ->
                    showStatus(
                        CameraStatusMessage.ErrorText(
                            err.message ?: appContext.getString(R.string.error_recording_save),
                        ),
                    )
                },
            )
        }
    }

    private fun stopVideoRecording() {
        recordingTimerJob?.cancel()
        recordingTimerJob = null
        val renderer = glRenderer

        viewModelScope.launch(Dispatchers.IO) {
            renderer?.detachEncoderSurface()
            val stopResult = videoRecorder.stop()
            stopResult.fold(
                onSuccess = { item ->
                    val thumb = mediaStoreRepository.loadThumbnail(item)
                    _uiState.update {
                        it.copy(
                            isRecording = false,
                            recordingElapsedSec = 0L,
                            lastMediaItem = item,
                            lastMediaThumbnail = thumb,
                        )
                    }
                    showStatus(CameraStatusMessage.VideoSaved)
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isRecording = false,
                            recordingElapsedSec = 0L,
                        )
                    }
                    showStatus(
                        CameraStatusMessage.ErrorText(
                            err.message ?: appContext.getString(R.string.error_recording_save),
                        ),
                    )
                },
            )
        }
    }

    private fun startRecordingTimer() {
        recordingTimerJob?.cancel()
        recordingTimerJob = viewModelScope.launch {
            while (isActive && _uiState.value.isRecording) {
                val elapsedSec = ((SystemClock.elapsedRealtime() - recordStartMs) / 1000L).coerceAtLeast(0L)
                _uiState.update { it.copy(recordingElapsedSec = elapsedSec) }
                delay(250L)
            }
        }
    }

    private fun refreshLatestMedia() {
        viewModelScope.launch {
            val latest = mediaStoreRepository.loadLatestAxisMedia() ?: return@launch
            val thumb = mediaStoreRepository.loadThumbnail(latest)
            _uiState.update { it.copy(lastMediaItem = latest, lastMediaThumbnail = thumb) }
        }
    }

    private fun scheduleFocusReticleDismiss() {
        focusDismissJob?.cancel()
        focusDismissJob = viewModelScope.launch {
            delay(AxisEngineConstants.FOCUS_INDICATOR_TIMEOUT_MS)
            _uiState.update { it.copy(focusReticle = it.focusReticle.copy(visible = false)) }
        }
    }

    private fun showStatus(message: CameraStatusMessage) {
        _uiState.update { it.copy(statusMessage = message) }
        statusDismissJob?.cancel()
        statusDismissJob = viewModelScope.launch {
            delay(AxisEngineConstants.STATUS_TOAST_TIMEOUT_MS)
            _uiState.update { it.copy(statusMessage = null) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        recordingTimerJob?.cancel()
        focusDismissJob?.cancel()
        statusDismissJob?.cancel()
        if (_uiState.value.isRecording) {
            glRenderer?.detachEncoderSurface()
            videoRecorder.stop()
        }
        imuController?.stop()
        camera2Controller?.release()
        glRenderer?.release()
        nativeBridge?.close()
    }

    private companion object {
        const val TAG = "AxisCamVM"
    }
}

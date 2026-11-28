package com.example.engine.camera

import android.annotation.SuppressLint
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import com.example.engine.model.CameraLensProfile
import com.example.engine.model.CaptureMode
import com.example.engine.model.FlashMode
import com.example.engine.model.FrameSensorMetadata
import com.example.engine.model.StabilizationMode
import com.example.engine.model.VideoResolutionPreset
import java.util.concurrent.Executors

class Camera2Controller(
    private val cameraManager: CameraManager,
    private val onCaptureStartZoom: (timestampNs: Long, requestedHwZoom: Float) -> Unit,
    private val onFrameMetadata: (FrameSensorMetadata) -> Unit,
    private val onAppliedHardwareZoom: (Float) -> Unit,
    private val onSessionConfigured: (CameraLensProfile, Size) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val cameraThread = HandlerThread("AxisCameraThread").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val sessionExecutor = Executors.newSingleThreadExecutor()

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var jpegReader: ImageReader? = null
    private var targetSurface: Surface? = null

    private var activeProfile: CameraLensProfile? = null
    private var activeStreamSize: Size = Size(1920, 1080)
    private var activeArraySize: Rect? = null

    @Volatile private var currentCaptureMode = CaptureMode.VIDEO
    @Volatile private var currentStabilizationMode = StabilizationMode.ULTRA
    @Volatile private var currentTargetFps = 30
    @Volatile private var currentFlashMode = FlashMode.OFF
    @Volatile private var currentHardwareZoom = 1.0f
    @Volatile private var currentExposureComp = 0
    @Volatile private var isOpening = false
    @Volatile private var isReleased = false

    private var pendingPhotoCallback: ((Result<ByteArray>) -> Unit)? = null

    private val repeatingCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureStarted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            timestamp: Long,
            frameNumber: Long,
        ) {
            // Fires 35-50ms BEFORE SurfaceTexture.onFrameAvailable with the EXACT matching SENSOR_TIMESTAMP
            val reqZoom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                request.get(CaptureRequest.CONTROL_ZOOM_RATIO) ?: currentHardwareZoom
            } else {
                currentHardwareZoom
            }.coerceAtLeast(0.5f)
            onCaptureStartZoom(timestamp, reqZoom)
        }

        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult,
        ) {
            val ts = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
            val skew = result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW) ?: 11_000_000L
            val exposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 10_000_000L
            val focal = result.get(CaptureResult.LENS_FOCAL_LENGTH) ?: 4.94f
            val appliedHwZoom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                result.get(CaptureResult.CONTROL_ZOOM_RATIO) ?: currentHardwareZoom
            } else {
                currentHardwareZoom
            }.coerceAtLeast(0.5f)

            onFrameMetadata(
                FrameSensorMetadata(
                    timestampNs = ts,
                    rollingShutterSkewNs = skew,
                    exposureTimeNs = exposure,
                    focalLengthMm = focal,
                    appliedHardwareZoom = appliedHwZoom,
                ),
            )
            onAppliedHardwareZoom(appliedHwZoom)
        }
    }

    @SuppressLint("MissingPermission")
    fun openCamera(
        profile: CameraLensProfile,
        surfaceTexture: SurfaceTexture,
        captureMode: CaptureMode,
        stabilizationMode: StabilizationMode,
        resolutionPreset: VideoResolutionPreset,
        targetFps: Int,
        flashMode: FlashMode,
        exposureComp: Int,
        onStreamConfigured: (Size) -> Unit,
    ) {
        if (isReleased) return
        cameraHandler.post {
            closeSessionInternal()
            closeDeviceInternal()

            activeProfile = profile
            currentCaptureMode = captureMode
            currentStabilizationMode = stabilizationMode
            currentTargetFps = targetFps
            currentFlashMode = flashMode
            currentExposureComp = exposureComp
            currentHardwareZoom = profile.minZoom.coerceAtLeast(1.0f)

            // Use 2K (2560x1440) binned stream for 1080p/2K so MediaTek ISP keeps full 3DNR,
            // faster rolling shutter readout, and rock-solid 30fps pacing; use 4K only for 4K output.
            val streamSize = when {
                stabilizationMode == StabilizationMode.HORIZON -> profile.bestOpenGateStreamSize
                resolutionPreset == VideoResolutionPreset.UHD_4K -> profile.best16x9StreamSize
                else -> profile.best2kStreamSize
            }
            activeStreamSize = streamSize
            surfaceTexture.setDefaultBufferSize(streamSize.width, streamSize.height)
            onStreamConfigured(streamSize)

            try {
                val chars = cameraManager.getCameraCharacteristics(profile.cameraId)
                activeArraySize = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                isOpening = true

                cameraManager.openCamera(
                    profile.cameraId,
                    object : CameraDevice.StateCallback() {
                        override fun onOpened(device: CameraDevice) {
                            isOpening = false
                            if (isReleased) {
                                device.close()
                                return
                            }
                            cameraDevice = device
                            createSessionInternal(device, surfaceTexture, profile)
                        }

                        override fun onDisconnected(device: CameraDevice) {
                            isOpening = false
                            device.close()
                            if (cameraDevice === device) cameraDevice = null
                            onError("Camera disconnected")
                        }

                        override fun onError(device: CameraDevice, error: Int) {
                            isOpening = false
                            device.close()
                            if (cameraDevice === device) cameraDevice = null
                            onError("Camera2 error code $error")
                        }
                    },
                    cameraHandler,
                )
            } catch (e: Exception) {
                isOpening = false
                Log.e(TAG, "Failed opening camera ${profile.cameraId}", e)
                onError(e.message ?: "Camera open error")
            }
        }
    }

    fun setHardwareZoom(zoomRatio: Float) {
        if (isReleased) return
        cameraHandler.post {
            val profile = activeProfile ?: return@post
            val clamped = zoomRatio.coerceIn(profile.minZoom, profile.maxZoom)
            currentHardwareZoom = clamped
            updateRepeatingRequestLocked()
        }
    }

    fun setFlashMode(mode: FlashMode) {
        if (isReleased) return
        cameraHandler.post {
            currentFlashMode = mode
            updateRepeatingRequestLocked()
        }
    }

    fun setStabilizationMode(mode: StabilizationMode) {
        if (isReleased) return
        cameraHandler.post {
            currentStabilizationMode = mode
            updateRepeatingRequestLocked()
        }
    }

    fun setExposureCompensation(evSteps: Int) {
        if (isReleased) return
        cameraHandler.post {
            val profile = activeProfile ?: return@post
            currentExposureComp = evSteps.coerceIn(profile.exposureCompRange.lower, profile.exposureCompRange.upper)
            updateRepeatingRequestLocked()
        }
    }

    fun triggerFocusAndMetering(normalizedPortraitX: Float, normalizedPortraitY: Float) {
        if (isReleased) return
        cameraHandler.post {
            val session = captureSession ?: return@post
            val builder = previewBuilder ?: return@post
            val array = activeArraySize ?: return@post
            val profile = activeProfile ?: return@post

            // Convert portrait screen normalized [0..1] to sensor landscape active array coordinates
            val sensorNormX: Float
            val sensorNormY: Float
            if (profile.isFront) {
                sensorNormX = 1f - normalizedPortraitY.coerceIn(0.05f, 0.95f)
                sensorNormY = 1f - normalizedPortraitX.coerceIn(0.05f, 0.95f)
            } else {
                sensorNormX = normalizedPortraitY.coerceIn(0.05f, 0.95f)
                sensorNormY = 1f - normalizedPortraitX.coerceIn(0.05f, 0.95f)
            }

            val cx = (sensorNormX * array.width()).toInt()
            val cy = (sensorNormY * array.height()).toInt()
            val halfW = (array.width() * 0.08f).toInt().coerceAtLeast(64)
            val halfH = (array.height() * 0.08f).toInt().coerceAtLeast(64)
            val rect = Rect(
                (cx - halfW).coerceIn(0, array.width() - 1),
                (cy - halfH).coerceIn(0, array.height() - 1),
                (cx + halfW).coerceIn(1, array.width()),
                (cy + halfH).coerceIn(1, array.height()),
            )
            val metering = arrayOf(MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 1))

            try {
                if (profile.supportsAutoFocus) {
                    builder.set(CaptureRequest.CONTROL_AF_REGIONS, metering)
                    builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                }
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, metering)
                session.capture(builder.build(), repeatingCallback, cameraHandler)

                if (profile.supportsAutoFocus) {
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                }
                session.setRepeatingRequest(builder.build(), repeatingCallback, cameraHandler)
            } catch (e: Exception) {
                Log.w(TAG, "Focus trigger failed: ${e.message}")
            }
        }
    }

    fun captureFullSensorJpeg(callback: (Result<ByteArray>) -> Unit) {
        if (isReleased) {
            callback(Result.failure(IllegalStateException("Camera controller released")))
            return
        }
        cameraHandler.post {
            val device = cameraDevice
            val session = captureSession
            val reader = jpegReader
            val profile = activeProfile
            if (device == null || session == null || reader == null || profile == null) {
                callback(Result.failure(IllegalStateException("Still capture session not ready")))
                return@post
            }

            pendingPhotoCallback = callback
            try {
                val stillBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    applyCommonControls(this, profile, isStillCapture = true)
                    set(CaptureRequest.JPEG_ORIENTATION, profile.sensorOrientation)
                    set(CaptureRequest.JPEG_QUALITY, 95.toByte())
                }
                session.capture(stillBuilder.build(), null, cameraHandler)
            } catch (e: Exception) {
                pendingPhotoCallback = null
                Log.e(TAG, "Still JPEG capture failed", e)
                callback(Result.failure(e))
            }
        }
    }

    fun closeCamera() {
        cameraHandler.post {
            closeSessionInternal()
            closeDeviceInternal()
        }
    }

    fun release() {
        isReleased = true
        cameraHandler.post {
            closeSessionInternal()
            closeDeviceInternal()
        }
        cameraThread.quitSafely()
        sessionExecutor.shutdown()
    }

    @Suppress("DEPRECATION")
    private fun createSessionInternal(
        device: CameraDevice,
        surfaceTexture: SurfaceTexture,
        profile: CameraLensProfile,
    ) {
        try {
            val previewTarget = Surface(surfaceTexture)
            targetSurface = previewTarget
            val surfaces = mutableListOf(previewTarget)

            // Attach full-res 12.5MP JPEG ImageReader ONLY when in Photo + Stabilization OFF
            if (currentCaptureMode == CaptureMode.PHOTO && currentStabilizationMode == StabilizationMode.OFF) {
                val reader = ImageReader.newInstance(
                    profile.bestPhotoSize.width,
                    profile.bestPhotoSize.height,
                    ImageFormat.JPEG,
                    2,
                )
                reader.setOnImageAvailableListener({ r ->
                    val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                    try {
                        val buffer = image.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        val cb = pendingPhotoCallback
                        pendingPhotoCallback = null
                        cb?.invoke(Result.success(bytes))
                    } catch (e: Exception) {
                        val cb = pendingPhotoCallback
                        pendingPhotoCallback = null
                        cb?.invoke(Result.failure(e))
                    } finally {
                        image.close()
                    }
                }, cameraHandler)
                jpegReader = reader
                surfaces.add(reader.surface)
            }

            val stateCallback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (isReleased || cameraDevice == null) {
                        session.close()
                        return
                    }
                    captureSession = session
                    try {
                        val template = if (currentCaptureMode == CaptureMode.VIDEO) {
                            CameraDevice.TEMPLATE_RECORD
                        } else {
                            CameraDevice.TEMPLATE_PREVIEW
                        }
                        val builder = device.createCaptureRequest(template)
                        builder.addTarget(previewTarget)
                        previewBuilder = builder
                        onSessionConfigured(profile, activeStreamSize)
                        updateRepeatingRequestLocked()
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed starting repeating request", e)
                        onError(e.message ?: "Session start failed")
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    onError("Camera session configuration failed")
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val configs = surfaces.map { OutputConfiguration(it) }
                val sessionConfig = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    configs,
                    sessionExecutor,
                    stateCallback,
                )
                device.createCaptureSession(sessionConfig)
            } else {
                device.createCaptureSession(surfaces, stateCallback, cameraHandler)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed creating capture session", e)
            onError(e.message ?: "Capture session error")
        }
    }

    private fun updateRepeatingRequestLocked() {
        val session = captureSession ?: return
        val builder = previewBuilder ?: return
        val profile = activeProfile ?: return

        applyCommonControls(builder, profile, isStillCapture = false)
        try {
            session.setRepeatingRequest(builder.build(), repeatingCallback, cameraHandler)
        } catch (e: Exception) {
            Log.w(TAG, "Repeating request update failed: ${e.message}")
        }
    }

    private fun applyCommonControls(
        builder: CaptureRequest.Builder,
        profile: CameraLensProfile,
        isStillCapture: Boolean,
    ) {
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)

        // Coordinate Hardware OIS vs C++ Gyro EIS:
        // - In OFF mode: enable OIS for pure optical stabilization without crop.
        // - In STANDARD/ULTRA/HORIZON: center-lock OIS OFF so optical lens shift does NOT fight
        //   or double-compensate our IMU 3D homography (eliminates "glitter"/micro-jitter).
        if (profile.supportsOis) {
            val oisMode = if (currentStabilizationMode == StabilizationMode.OFF) {
                CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
            } else {
                CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
            }
            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, oisMode)
        }
        // Keep HAL EIS OFF so our C++ 3D Homography + Rolling Shutter engine owns EIS cleanly
        builder.set(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
        )
        builder.set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_DISABLED)

        // Clean zero-stall ISP noise reduction, edge enhancement, and antibanding
        if (profile.supportsFastNoiseReduction) {
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_FAST)
        }
        if (profile.supportsFastEdge) {
            builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_FAST)
        }
        if (profile.supportsAutoAntibanding) {
            builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_AUTO)
        }
        builder.set(CaptureRequest.HOT_PIXEL_MODE, CameraMetadata.HOT_PIXEL_MODE_FAST)

        // Continuous autofocus tuned for mode
        if (profile.supportsAutoFocus) {
            val afMode = if (currentCaptureMode == CaptureMode.VIDEO) {
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            } else {
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            }
            builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
        }

        // Target FPS (24 cinematic or 30 standard)
        if (!isStillCapture) {
            val safeFps = if (currentTargetFps in profile.supportedFps) currentTargetFps else 30
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(safeFps, safeFps))
        }

        // Exposure compensation
        builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, currentExposureComp)

        // Flash / Torch
        if (profile.supportsFlash) {
            when (currentFlashMode) {
                FlashMode.OFF -> {
                    builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                    builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
                }
                FlashMode.AUTO -> {
                    if (isStillCapture) {
                        builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH)
                        builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
                    } else {
                        builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                        builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
                    }
                }
                FlashMode.ON -> {
                    builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                    builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
                }
            }
        }

        // Zoom ratio (API 30+ CONTROL_ZOOM_RATIO, legacy SCALER_CROP_REGION fallback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, currentHardwareZoom)
        } else {
            val activeRect = activeArraySize
            if (activeRect != null && currentHardwareZoom > 1.0f) {
                val cropW = (activeRect.width() / currentHardwareZoom).toInt().coerceAtLeast(1)
                val cropH = (activeRect.height() / currentHardwareZoom).toInt().coerceAtLeast(1)
                val left = (activeRect.width() - cropW) / 2
                val top = (activeRect.height() - cropH) / 2
                builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + cropW, top + cropH))
            }
        }
    }

    private fun closeSessionInternal() {
        runCatching { captureSession?.stopRepeating() }
        runCatching { captureSession?.close() }
        captureSession = null
        previewBuilder = null
        runCatching { jpegReader?.close() }
        jpegReader = null
        runCatching { targetSurface?.release() }
        targetSurface = null
    }

    private fun closeDeviceInternal() {
        runCatching { cameraDevice?.close() }
        cameraDevice = null
    }

    private companion object {
        const val TAG = "AxisCamera2"
    }
}

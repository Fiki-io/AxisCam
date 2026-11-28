package com.example.engine.gl

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Choreographer
import android.view.Surface
import com.example.engine.model.AxisEngineConstants
import com.example.engine.model.CameraLensProfile
import com.example.engine.model.FrameSensorMetadata
import com.example.engine.nativebridge.NativeEngineBridge
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.tan

class CameraGlRenderer(
    private val nativeBridge: NativeEngineBridge,
    private val onHardwareZoomRequest: (Float) -> Unit,
    private val onTelemetryUpdate: (effectiveZoom: Float, horizonRollDeg: Float) -> Unit,
    private val onSurfaceTextureReady: (SurfaceTexture) -> Unit,
) {
    private val glThread = HandlerThread("AxisGlThread", android.os.Process.THREAD_PRIORITY_DISPLAY)
    private lateinit var glHandler: Handler

    private var eglCore: EglCore? = null
    private var dummySurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var previewWidth = 1080
    private var previewHeight = 1920
    private var encoderWidth = 1080
    private var encoderHeight = 1920

    private var oesTextureId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var shaderProgram = 0
    private var aPositionLoc = -1
    private var aTexCoordLoc = -1
    private var uTexMatrixLoc = -1

    private val stMatrix = FloatArray(16)
    private val orientationMatrix = FloatArray(16)
    private val combinedTexMatrix = FloatArray(16)

    @Volatile private var activeProfile: CameraLensProfile? = null
    @Volatile private var streamSize: Size = Size(1920, 1080)
    @Volatile private var pendingSessionProfile: CameraLensProfile? = null
    @Volatile private var pendingSessionStreamSize: Size? = null
    @Volatile private var isRecording = false
    @Volatile private var recordStartElapsedNs = 0L
    @Volatile private var firstRecordedSensorTsNs = -1L
    @Volatile private var lastEncoderPtsNs = -1L
    @Volatile private var hasFrameAvailable = false
    @Volatile private var latestGyroAnchorNs = 0L

    private var lastChoreographerNs = 0L
    private var lastRequestedHwZoom = 1.0f
    private var lastHwZoomDispatchMs = 0L
    private var lastFrameAppliedHwZoom = 1.0f
    private var currentGpuZoom = 1.0f
    private var currentEffectiveZoom = 1.0f
    private var bootMinusMonoOffsetNs = 0L
    private var hasBootMinusMonoOffset = false
    private var lastTelemetryEmitMs = 0L
    @Volatile private var lastKnownExposureTimeNs = 16_000_000L
    @Volatile private var lastKnownRollingSkewNs = 12_000_000L

    private val captureStartZoomCache = ConcurrentHashMap<Long, Float>()
    private val metadataCache = ConcurrentHashMap<Long, FrameSensorMetadata>()
    private val meshIndexBuffer: ShortBuffer = buildGridIndexBuffer()
    private var pendingPhotoCallback: ((Result<Bitmap>) -> Unit)? = null
    private var pendingPhotoWidth = 2160
    private var pendingPhotoHeight = 3840

    private var choreographer: Choreographer? = null
    @Volatile private var isReleased = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (isReleased) return
            val dtSec = if (lastChoreographerNs > 0L) {
                ((frameTimeNanos - lastChoreographerNs) * 1e-9).toFloat().coerceIn(0.002f, 0.05f)
            } else {
                1f / 60f
            }
            lastChoreographerNs = frameTimeNanos

            val zoomStep = nativeBridge.stepZoom(dtSec)
            currentEffectiveZoom = zoomStep.effectiveZoom

            val profile = activeProfile
            if (profile != null) {
                currentGpuZoom = computeCurrentGpuZoom(profile, currentEffectiveZoom, lastFrameAppliedHwZoom)

                val targetHwZoom = if (profile.isAuxiliaryWide) 1.0f else zoomStep.hardwareZoom
                val nowMs = SystemClock.uptimeMillis()
                val hwZoomChanged = abs(targetHwZoom - lastRequestedHwZoom) >= AxisEngineConstants.HARDWARE_ZOOM_EPSILON
                val cadenceReady = (nowMs - lastHwZoomDispatchMs) >= AxisEngineConstants.HARDWARE_ZOOM_DISPATCH_INTERVAL_MS
                if (hwZoomChanged && (cadenceReady || zoomStep.settled)) {
                    lastRequestedHwZoom = targetHwZoom
                    lastHwZoomDispatchMs = nowMs
                    onHardwareZoomRequest(targetHwZoom)
                }
            }

            // Re-render preview during active smooth zoom using pure read-only buildFrameMesh
            // (never steps the gimbal filter, eliminating 144Hz jitter)
            if (hasFrameAvailable && !zoomStep.settled && previewSurface != EGL14.EGL_NO_SURFACE) {
                renderPreviewOnly()
            }

            choreographer?.postFrameCallback(this)
        }
    }

    fun start() {
        glThread.start()
        glHandler = Handler(glThread.looper)
        glHandler.post {
            try {
                initGlResources()
                choreographer = Choreographer.getInstance()
                choreographer?.postFrameCallback(frameCallback)
            } catch (e: Exception) {
                Log.e(TAG, "GL initialization failed", e)
            }
        }
    }

    fun updateCameraConfig(profile: CameraLensProfile, newStreamSize: Size) {
        val current = activeProfile
        if (current == null || current.cameraId == profile.cameraId) {
            activeProfile = profile
            streamSize = newStreamSize
            hasBootMinusMonoOffset = false
            glHandler.post {
                surfaceTexture?.setDefaultBufferSize(newStreamSize.width, newStreamSize.height)
                rebuildOrientationMatrix(profile)
            }
        } else {
            // Switching physical cameras (e.g. 0.6x <-> 1.0x or rear <-> front):
            // wait until the new CameraCaptureSession is configured and delivers its first frame
            // so the old camera's texture never pops in scale during handover.
            glHandler.post {
                surfaceTexture?.setDefaultBufferSize(newStreamSize.width, newStreamSize.height)
            }
        }
    }

    fun onNewSessionConfigured(profile: CameraLensProfile, configuredSize: Size) {
        pendingSessionProfile = profile
        pendingSessionStreamSize = configuredSize
    }

    fun recordLatestGyroTimestamp(tsNs: Long) {
        latestGyroAnchorNs = tsNs
    }

    fun submitCaptureStartZoom(timestampNs: Long, requestedHwZoom: Float) {
        captureStartZoomCache[timestampNs] = requestedHwZoom
        if (captureStartZoomCache.size > 36) {
            val oldest = captureStartZoomCache.keys.minOrNull()
            if (oldest != null) captureStartZoomCache.remove(oldest)
        }
    }

    fun submitFrameMetadata(metadata: FrameSensorMetadata) {
        if (metadata.exposureTimeNs >= 100_000L) {
            lastKnownExposureTimeNs = metadata.exposureTimeNs.coerceIn(100_000L, 33_333_333L)
        }
        if (metadata.rollingShutterSkewNs >= 1_000_000L) {
            lastKnownRollingSkewNs = metadata.rollingShutterSkewNs.coerceIn(1_000_000L, 16_000_000L)
        }
        metadataCache[metadata.timestampNs] = metadata
        if (metadataCache.size > 28) {
            val oldest = metadataCache.keys.minOrNull()
            if (oldest != null) metadataCache.remove(oldest)
        }
    }

    private var currentPreviewNativeSurface: Surface? = null

    fun setPreviewSurface(surface: Surface?, width: Int, height: Int) {
        if (isReleased) return
        glHandler.post {
            val core = eglCore ?: return@post
            if (surface != null && surface === currentPreviewNativeSurface && previewSurface != EGL14.EGL_NO_SURFACE) {
                if (width > 0 && height > 0) {
                    previewWidth = width
                    previewHeight = height
                }
                return@post
            }
            if (previewSurface != EGL14.EGL_NO_SURFACE) {
                core.makeCurrent(dummySurface)
                core.releaseSurface(previewSurface)
                previewSurface = EGL14.EGL_NO_SURFACE
            }
            currentPreviewNativeSurface = null
            if (surface != null && surface.isValid && width > 0 && height > 0) {
                try {
                    previewSurface = core.createWindowSurface(surface)
                    currentPreviewNativeSurface = surface
                    previewWidth = width
                    previewHeight = height
                } catch (e: Exception) {
                    Log.e(TAG, "Failed creating preview EGLSurface", e)
                }
            }
        }
    }

    fun updatePreviewViewport(width: Int, height: Int) {
        if (isReleased || width <= 0 || height <= 0) return
        glHandler.post {
            previewWidth = width
            previewHeight = height
        }
    }

    fun attachEncoderSurface(surface: Surface, width: Int, height: Int, startElapsedNs: Long) {
        if (isReleased) return
        val latch = CountDownLatch(1)
        glHandler.post {
            try {
                val core = eglCore ?: return@post
                if (encoderSurface != EGL14.EGL_NO_SURFACE) {
                    core.makeCurrent(dummySurface)
                    core.releaseSurface(encoderSurface)
                    encoderSurface = EGL14.EGL_NO_SURFACE
                }
                encoderSurface = core.createWindowSurface(surface)
                encoderWidth = width
                encoderHeight = height
                recordStartElapsedNs = startElapsedNs
                firstRecordedSensorTsNs = -1L
                lastEncoderPtsNs = -1L
                isRecording = true
            } catch (e: Exception) {
                Log.e(TAG, "Failed attaching encoder surface", e)
            } finally {
                latch.countDown()
            }
        }
        latch.await(1500, TimeUnit.MILLISECONDS)
    }

    fun detachEncoderSurface() {
        if (isReleased) return
        val latch = CountDownLatch(1)
        glHandler.post {
            try {
                isRecording = false
                val core = eglCore
                if (core != null && encoderSurface != EGL14.EGL_NO_SURFACE) {
                    core.makeCurrent(dummySurface)
                    core.releaseSurface(encoderSurface)
                }
                encoderSurface = EGL14.EGL_NO_SURFACE
            } finally {
                latch.countDown()
            }
        }
        latch.await(1500, TimeUnit.MILLISECONDS)
    }

    fun captureStabilizedPhoto(width: Int, height: Int, callback: (Result<Bitmap>) -> Unit) {
        if (isReleased) {
            callback(Result.failure(IllegalStateException("Renderer released")))
            return
        }
        glHandler.post {
            if (!hasFrameAvailable) {
                callback(Result.failure(IllegalStateException("Camera frame not ready yet")))
                return@post
            }
            pendingPhotoWidth = width
            pendingPhotoHeight = height
            pendingPhotoCallback = callback
            capturePhotoToFboNow()
        }
    }

    fun release() {
        if (isReleased) return
        isReleased = true
        val latch = CountDownLatch(1)
        glHandler.post {
            try {
                choreographer?.removeFrameCallback(frameCallback)
                surfaceTexture?.setOnFrameAvailableListener(null)
                surfaceTexture?.release()
                surfaceTexture = null

                val core = eglCore
                if (core != null) {
                    if (previewSurface != EGL14.EGL_NO_SURFACE) {
                        core.releaseSurface(previewSurface)
                        previewSurface = EGL14.EGL_NO_SURFACE
                    }
                    if (encoderSurface != EGL14.EGL_NO_SURFACE) {
                        core.releaseSurface(encoderSurface)
                        encoderSurface = EGL14.EGL_NO_SURFACE
                    }
                    if (dummySurface != EGL14.EGL_NO_SURFACE) {
                        core.releaseSurface(dummySurface)
                        dummySurface = EGL14.EGL_NO_SURFACE
                    }
                    if (shaderProgram != 0) {
                        GLES20.glDeleteProgram(shaderProgram)
                        shaderProgram = 0
                    }
                    if (oesTextureId != 0) {
                        GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
                        oesTextureId = 0
                    }
                    core.release()
                }
                eglCore = null
            } finally {
                latch.countDown()
            }
        }
        latch.await(2000, TimeUnit.MILLISECONDS)
        glThread.quitSafely()
    }

    private fun initGlResources() {
        val core = EglCore()
        eglCore = core
        dummySurface = core.createOffscreenSurface(1, 1)
        core.makeCurrent(dummySurface)

        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        oesTextureId = texIds[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        shaderProgram = buildShaderProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        aPositionLoc = GLES20.glGetAttribLocation(shaderProgram, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(shaderProgram, "aTexCoord")
        uTexMatrixLoc = GLES20.glGetUniformLocation(shaderProgram, "uTexMatrix")

        Matrix.setIdentityM(orientationMatrix, 0)

        val st = SurfaceTexture(oesTextureId)
        st.setDefaultBufferSize(streamSize.width, streamSize.height)
        st.setOnFrameAvailableListener({ onCameraFrameAvailable() }, glHandler)
        surfaceTexture = st
        onSurfaceTextureReady(st)
    }

    private fun rebuildOrientationMatrix(profile: CameraLensProfile) {
        // Map upright portrait UV (u, v) in [0,1] into sensor landscape buffer UV before SurfaceTexture stMatrix
        Matrix.setIdentityM(orientationMatrix, 0)
        Matrix.translateM(orientationMatrix, 0, 0.5f, 0.5f, 0f)
        if (profile.isFront) {
            // Front camera (270 deg sensor orientation) + natural selfie mirror
            Matrix.rotateM(orientationMatrix, 0, profile.sensorOrientation.toFloat(), 0f, 0f, 1f)
            Matrix.scaleM(orientationMatrix, 0, 1f, -1f, 1f)
        } else {
            // Back camera (90 deg sensor orientation -> rotate UV +90 deg CCW around center)
            Matrix.rotateM(orientationMatrix, 0, profile.sensorOrientation.toFloat(), 0f, 0f, 1f)
        }
        Matrix.translateM(orientationMatrix, 0, -0.5f, -0.5f, 0f)
    }

    private fun onCameraFrameAvailable() {
        if (isReleased) return
        val core = eglCore ?: return
        val st = surfaceTexture ?: return

        try {
            // Promote pending camera profile on the first frame produced by the new CameraCaptureSession
            val pendingProfile = pendingSessionProfile
            if (pendingProfile != null) {
                val pendingSize = pendingSessionStreamSize ?: streamSize
                pendingSessionProfile = null
                pendingSessionStreamSize = null
                val cameraChanged = activeProfile?.cameraId != pendingProfile.cameraId
                activeProfile = pendingProfile
                streamSize = pendingSize
                hasBootMinusMonoOffset = false
                if (cameraChanged) {
                    lastFrameAppliedHwZoom = 1.0f
                    lastRequestedHwZoom = 1.0f
                    captureStartZoomCache.clear()
                    metadataCache.clear()
                }
                rebuildOrientationMatrix(pendingProfile)
            }

            val profile = activeProfile ?: return

            core.makeCurrent(dummySurface)
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
            // Camera2 HAL on Android often embeds the 90/270 deg sensor orientation transform directly in stMatrix
            // (off-diagonal rotation components |m[1]| > 0.5 and |m[0]| < 0.5). Only apply our fallback
            // orientationMatrix when stMatrix has NOT already rotated the buffer.
            val halPreRotated = abs(stMatrix[0]) < 0.5f && abs(stMatrix[1]) > 0.5f
            if (halPreRotated) {
                System.arraycopy(stMatrix, 0, combinedTexMatrix, 0, 16)
            } else {
                Matrix.multiplyMM(combinedTexMatrix, 0, stMatrix, 0, orientationMatrix, 0)
            }
            hasFrameAvailable = true

            val rawTsNs = st.timestamp
            val meta = findMetadataForTimestamp(rawTsNs)
            val rollingSkewNs = meta?.rollingShutterSkewNs ?: lastKnownRollingSkewNs
            val exposureTimeNs = meta?.exposureTimeNs ?: lastKnownExposureTimeNs

            // Prefer onCaptureCompleted applied zoom if already arrived; otherwise use guaranteed
            // onCaptureStarted zoom (which arrives 35-50ms BEFORE onFrameAvailable for this exact timestamp).
            val exactHwZoom = meta?.appliedHardwareZoom ?: findCaptureStartZoomForTimestamp(rawTsNs)
            if (exactHwZoom != null) {
                lastFrameAppliedHwZoom = exactHwZoom.coerceAtLeast(0.5f)
            }

            currentGpuZoom = computeCurrentGpuZoom(profile, currentEffectiveZoom, lastFrameAppliedHwZoom)

            val syncedTsNs = alignTimestampToGyroClock(rawTsNs, profile)
            val effectiveFov = computeEffectivePortraitFov(profile, streamSize, lastFrameAppliedHwZoom)
            val sensorPortraitAspect = computeSensorPortraitAspect(profile)
            val previewOutputAspect = previewWidth.toFloat() / previewHeight.coerceAtLeast(1).toFloat()

            // Advance the C++ 2nd-order virtual gimbal + exact 2D UV perimeter limiter STRICTLY ONCE per frame
            nativeBridge.updateFrameState(
                frameTimestampNs = syncedTsNs,
                exposureTimeNs = exposureTimeNs,
                rollingShutterSkewNs = rollingSkewNs,
                fovPortraitHorizontalRad = effectiveFov.first,
                fovPortraitVerticalRad = effectiveFov.second,
                sensorPortraitAspect = sensorPortraitAspect,
                outputAspect = previewOutputAspect,
                gpuZoomFactor = currentGpuZoom,
                effectiveZoom = currentEffectiveZoom,
                texMatrixScanX = combinedTexMatrix[1],
                texMatrixScanY = combinedTexMatrix[5],
                isFrontCamera = profile.isFront,
            )

            // 1. Render live stabilized frame to Preview Surface (read-only mesh build)
            if (previewSurface != EGL14.EGL_NO_SURFACE) {
                renderToSurface(
                    targetSurface = previewSurface,
                    viewportW = previewWidth,
                    viewportH = previewHeight,
                    presentationTimeNs = null,
                )
            }

            // 2. Render identical stabilized frame to MediaCodec Encoder Surface (read-only mesh build)
            if (isRecording && encoderSurface != EGL14.EGL_NO_SURFACE) {
                // Use hardware SENSOR_TIMESTAMP spacing for rock-steady crystal-clock video frame pacing
                var ptsNs = if (rawTsNs > 0L) {
                    if (firstRecordedSensorTsNs < 0L) {
                        firstRecordedSensorTsNs = rawTsNs
                    }
                    (rawTsNs - firstRecordedSensorTsNs).coerceAtLeast(0L)
                } else {
                    (SystemClock.elapsedRealtimeNanos() - recordStartElapsedNs).coerceAtLeast(0L)
                }
                if (ptsNs <= lastEncoderPtsNs) {
                    ptsNs = lastEncoderPtsNs + 1_000_000L
                }
                lastEncoderPtsNs = ptsNs
                renderToSurface(
                    targetSurface = encoderSurface,
                    viewportW = encoderWidth,
                    viewportH = encoderHeight,
                    presentationTimeNs = ptsNs,
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Frame render error", e)
        }
    }

    private fun renderPreviewOnly() {
        if (previewSurface == EGL14.EGL_NO_SURFACE) return
        renderToSurface(
            targetSurface = previewSurface,
            viewportW = previewWidth,
            viewportH = previewHeight,
            presentationTimeNs = null,
        )
    }

    private fun renderToSurface(
        targetSurface: EGLSurface,
        viewportW: Int,
        viewportH: Int,
        presentationTimeNs: Long?,
    ) {
        val core = eglCore ?: return
        val profile = activeProfile ?: return

        val sensorPortraitAspect = computeSensorPortraitAspect(profile)
        val outputAspect = viewportW.toFloat() / viewportH.coerceAtLeast(1).toFloat()
        val effectiveFov = computeEffectivePortraitFov(profile, streamSize, lastFrameAppliedHwZoom)

        val telemetry = nativeBridge.buildFrameMesh(
            fovPortraitHorizontalRad = effectiveFov.first,
            fovPortraitVerticalRad = effectiveFov.second,
            sensorPortraitAspect = sensorPortraitAspect,
            outputAspect = outputAspect,
            gpuZoomFactor = currentGpuZoom,
        )

        core.makeCurrent(targetSurface)
        GLES20.glViewport(0, 0, viewportW, viewportH)
        drawStabilizedMesh()

        if (presentationTimeNs != null) {
            core.setPresentationTime(targetSurface, presentationTimeNs)
        }
        core.swapBuffers(targetSurface)

        val nowMs = SystemClock.uptimeMillis()
        if (presentationTimeNs == null && nowMs - lastTelemetryEmitMs >= 33L) {
            lastTelemetryEmitMs = nowMs
            onTelemetryUpdate(currentEffectiveZoom, telemetry.horizonRollDeg)
        }
    }

    private fun capturePhotoToFboNow() {
        val cb = pendingPhotoCallback ?: return
        pendingPhotoCallback = null
        val core = eglCore
        val profile = activeProfile
        if (core == null || profile == null) {
            cb(Result.failure(IllegalStateException("Camera GL state unavailable")))
            return
        }

        val w = pendingPhotoWidth
        val h = pendingPhotoHeight
        val fboIds = IntArray(1)
        val texIds = IntArray(1)

        try {
            core.makeCurrent(dummySurface)
            GLES20.glGenFramebuffers(1, fboIds, 0)
            GLES20.glGenTextures(1, texIds, 0)

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texIds[0])
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_RGBA,
                w,
                h,
                0,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                null,
            )
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[0])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER,
                GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D,
                texIds[0],
                0,
            )

            val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
            check(status == GLES20.GL_FRAMEBUFFER_COMPLETE) { "Offscreen FBO incomplete: $status" }

            val sensorPortraitAspect = computeSensorPortraitAspect(profile)
            val outputAspect = w.toFloat() / h.toFloat()
            val effectiveFov = computeEffectivePortraitFov(profile, streamSize, lastFrameAppliedHwZoom)
            nativeBridge.buildFrameMesh(
                fovPortraitHorizontalRad = effectiveFov.first,
                fovPortraitVerticalRad = effectiveFov.second,
                sensorPortraitAspect = sensorPortraitAspect,
                outputAspect = outputAspect,
                gpuZoomFactor = currentGpuZoom,
            )

            GLES20.glViewport(0, 0, w, h)
            drawStabilizedMesh()
            GLES20.glFinish()

            val pixelBuffer = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixelBuffer)
            pixelBuffer.rewind()

            val rawBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            rawBitmap.copyPixelsFromBuffer(pixelBuffer)

            // Flip OpenGL bottom-left origin to Android top-left upright bitmap
            val flipMatrix = android.graphics.Matrix().apply { postScale(1f, -1f, w / 2f, h / 2f) }
            val uprightBitmap = Bitmap.createBitmap(rawBitmap, 0, 0, w, h, flipMatrix, false)
            rawBitmap.recycle()

            cb(Result.success(uprightBitmap))
        } catch (e: Exception) {
            Log.e(TAG, "Stabilized FBO photo capture failed", e)
            cb(Result.failure(e))
        } finally {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            if (texIds[0] != 0) GLES20.glDeleteTextures(1, texIds, 0)
            if (fboIds[0] != 0) GLES20.glDeleteFramebuffers(1, fboIds, 0)
        }
    }

    private fun drawStabilizedMesh() {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glUseProgram(shaderProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, combinedTexMatrix, 0)

        val strideBytes = AxisEngineConstants.FLOATS_PER_VERTEX * Float.SIZE_BYTES
        val vertexBuffer = nativeBridge.meshFloatBuffer

        vertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(aPositionLoc)
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, strideBytes, vertexBuffer)

        vertexBuffer.position(2)
        GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, strideBytes, vertexBuffer)

        meshIndexBuffer.position(0)
        GLES20.glDrawElements(
            GLES20.GL_TRIANGLES,
            AxisEngineConstants.MESH_INDEX_COUNT,
            GLES20.GL_UNSIGNED_SHORT,
            meshIndexBuffer,
        )

        GLES20.glDisableVertexAttribArray(aPositionLoc)
        GLES20.glDisableVertexAttribArray(aTexCoordLoc)
    }

    private fun buildGridIndexBuffer(): ShortBuffer {
        val quads = AxisEngineConstants.MESH_GRID_QUADS
        val pts = AxisEngineConstants.MESH_GRID_POINTS
        val buf = ByteBuffer
            .allocateDirect(AxisEngineConstants.MESH_INDEX_COUNT * Short.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
        for (r in 0 until quads) {
            for (c in 0 until quads) {
                val topLeft = (r * pts + c).toShort()
                val topRight = (r * pts + c + 1).toShort()
                val bottomLeft = ((r + 1) * pts + c).toShort()
                val bottomRight = ((r + 1) * pts + c + 1).toShort()
                buf.put(topLeft)
                buf.put(bottomLeft)
                buf.put(topRight)
                buf.put(topRight)
                buf.put(bottomLeft)
                buf.put(bottomRight)
            }
        }
        buf.position(0)
        return buf
    }

    private fun computeSensorPortraitAspect(profile: CameraLensProfile): Float {
        val isRotated = profile.sensorOrientation == 90 || profile.sensorOrientation == 270
        return if (isRotated) {
            streamSize.height.toFloat() / streamSize.width.coerceAtLeast(1).toFloat()
        } else {
            streamSize.width.toFloat() / streamSize.height.coerceAtLeast(1).toFloat()
        }
    }

    private fun computeEffectivePortraitFov(
        profile: CameraLensProfile,
        activeStreamSize: Size,
        appliedHwZoom: Float,
    ): Pair<Float, Float> {
        val sensorLandAspect = profile.sensorActiveAspect.coerceIn(0.5f, 3.0f)
        val streamLandAspect = activeStreamSize.width.toFloat() / activeStreamSize.height.coerceAtLeast(1).toFloat()

        // Account for sensor-to-stream aspect crop (e.g. 16:9 stream crops 25% of 4:3 sensor vertical FOV)
        val landWScale: Float
        val landHScale: Float
        if (streamLandAspect > sensorLandAspect) {
            landWScale = 1.0f
            landHScale = (sensorLandAspect / streamLandAspect).coerceIn(0.25f, 1.0f)
        } else {
            landWScale = (streamLandAspect / sensorLandAspect).coerceIn(0.25f, 1.0f)
            landHScale = 1.0f
        }

        val isRotated = profile.sensorOrientation == 90 || profile.sensorOrientation == 270
        val portraitHScale = if (isRotated) landHScale else landWScale
        val portraitVScale = if (isRotated) landWScale else landHScale

        val safeHwZoom = appliedHwZoom.coerceAtLeast(1.0f).toDouble()
        val tanHalfH = (tan(0.5 * profile.fovPortraitHorizontalRad.toDouble()) * portraitHScale) / safeHwZoom
        val tanHalfV = (tan(0.5 * profile.fovPortraitVerticalRad.toDouble()) * portraitVScale) / safeHwZoom

        val effFovH = (2.0 * atan(tanHalfH)).toFloat().coerceIn(0.05f, 2.4f)
        val effFovV = (2.0 * atan(tanHalfV)).toFloat().coerceIn(0.05f, 2.4f)
        return effFovH to effFovV
    }

    private fun computeCurrentGpuZoom(
        profile: CameraLensProfile,
        effectiveZoom: Float,
        frameAppliedHwZoom: Float,
    ): Float {
        return if (profile.isAuxiliaryWide) {
            (effectiveZoom / AUX_WIDE_BASE_ZOOM).coerceIn(1.0f, 3.0f)
        } else {
            (effectiveZoom / frameAppliedHwZoom.coerceAtLeast(1.0f)).coerceIn(1.0f, 16.0f)
        }
    }

    private fun findCaptureStartZoomForTimestamp(rawTsNs: Long): Float? {
        captureStartZoomCache[rawTsNs]?.let { return it }
        var best: Float? = null
        var bestDelta = 2_500_000L
        for ((ts, zoom) in captureStartZoomCache) {
            val delta = abs(ts - rawTsNs)
            if (delta < bestDelta) {
                bestDelta = delta
                best = zoom
            }
        }
        return best
    }

    private fun findMetadataForTimestamp(rawTsNs: Long): FrameSensorMetadata? {
        metadataCache[rawTsNs]?.let { return it }
        var best: FrameSensorMetadata? = null
        var bestDelta = 2_500_000L
        for (entry in metadataCache.values) {
            val delta = abs(entry.timestampNs - rawTsNs)
            if (delta < bestDelta) {
                bestDelta = delta
                best = entry
            }
        }
        return best
    }

    private fun alignTimestampToGyroClock(rawCameraTsNs: Long, profile: CameraLensProfile): Long {
        if (profile.timestampSourceRealtime) {
            return rawCameraTsNs
        }
        val gyroAnchor = latestGyroAnchorNs
        if (gyroAnchor <= 0L) return rawCameraTsNs
        // If timestamps are already within 250ms of CLOCK_BOOTTIME gyro, HAL emitted REALTIME directly
        if (abs(gyroAnchor - rawCameraTsNs) < 250_000_000L) {
            return rawCameraTsNs
        }
        if (!hasBootMinusMonoOffset) {
            // Exact OS clock conversion (CLOCK_BOOTTIME - CLOCK_MONOTONIC) with zero ISP latency error
            bootMinusMonoOffsetNs = SystemClock.elapsedRealtimeNanos() - System.nanoTime()
            hasBootMinusMonoOffset = true
        }
        return rawCameraTsNs + bootMinusMonoOffsetNs
    }

    private fun buildShaderProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vShader = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vShader)
        GLES20.glAttachShader(program, fShader)
        GLES20.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val info = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw IllegalStateException("Shader link failed: $info")
        }
        GLES20.glDeleteShader(vShader)
        GLES20.glDeleteShader(fShader)
        return program
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val info = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("Shader compile failed: $info")
        }
        return shader
    }

    private companion object {
        const val TAG = "AxisGlRenderer"
        const val AUX_WIDE_BASE_ZOOM = 0.6f

        const val VERTEX_SHADER = """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """

        const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            uniform samplerExternalOES sTexture;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(sTexture, vTexCoord);
            }
        """
    }
}

package com.example.engine.nativebridge

import com.example.engine.model.AxisEngineConstants
import com.example.engine.model.StabilizationMode
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicLong

data class ZoomStepOutput(
    val effectiveZoom: Float,
    val hardwareZoom: Float,
    val gpuZoom: Float,
    val settled: Boolean,
)

data class MeshTelemetry(
    val horizonRollDeg: Float,
    val effectiveCropScale: Float,
    val clampRatio: Float,
)

class NativeEngineBridge : Closeable {
    private val handle = AtomicLong(0L)

    val meshByteBuffer: ByteBuffer = ByteBuffer
        .allocateDirect(AxisEngineConstants.TOTAL_MESH_BYTES)
        .order(ByteOrder.nativeOrder())

    val meshFloatBuffer: FloatBuffer = meshByteBuffer.asFloatBuffer()

    private val zoomScratch = FloatArray(4)
    private val telemetryScratch = FloatArray(3)

    init {
        val created = nativeCreate()
        if (created == 0L) {
            throw IllegalStateException("Failed to initialize native AxisCam engine")
        }
        handle.set(created)
    }

    fun isValid(): Boolean = handle.get() != 0L

    fun resetStabilization() {
        val h = handle.get()
        if (h != 0L) nativeResetStabilization(h)
    }

    fun setStabilizationMode(mode: StabilizationMode) {
        val h = handle.get()
        if (h != 0L) nativeSetStabilizationMode(h, mode.nativeValue)
    }

    fun getBaseCropScale(): Float {
        val h = handle.get()
        return if (h != 0L) nativeGetBaseCropScale(h) else 1.0f
    }

    fun pushGyro(timestampNs: Long, wx: Float, wy: Float, wz: Float) {
        val h = handle.get()
        if (h != 0L) nativePushGyro(h, timestampNs, wx, wy, wz)
    }

    fun pushGravity(timestampNs: Long, gx: Float, gy: Float, gz: Float) {
        val h = handle.get()
        if (h != 0L) nativePushGravity(h, timestampNs, gx, gy, gz)
    }

    fun configureZoom(minZoom: Float, maxZoom: Float, maxLosslessGpuZoom: Float) {
        val h = handle.get()
        if (h != 0L) nativeConfigureZoom(h, minZoom, maxZoom, maxLosslessGpuZoom)
    }

    fun setZoomTarget(targetZoom: Float, immediate: Boolean = false) {
        val h = handle.get()
        if (h != 0L) nativeSetZoomTarget(h, targetZoom, immediate)
    }

    fun setAppliedHardwareZoom(appliedHwZoom: Float) {
        val h = handle.get()
        if (h != 0L) nativeSetAppliedHardwareZoom(h, appliedHwZoom)
    }

    fun stepZoom(dtSec: Float): ZoomStepOutput {
        val h = handle.get()
        if (h == 0L) {
            return ZoomStepOutput(1f, 1f, 1f, true)
        }
        nativeStepZoom(h, dtSec, zoomScratch)
        return ZoomStepOutput(
            effectiveZoom = zoomScratch[0],
            hardwareZoom = zoomScratch[1],
            gpuZoom = zoomScratch[2],
            settled = zoomScratch[3] > 0.5f,
        )
    }

    fun updateFrameState(
        frameTimestampNs: Long,
        exposureTimeNs: Long,
        rollingShutterSkewNs: Long,
        fovPortraitHorizontalRad: Float,
        fovPortraitVerticalRad: Float,
        sensorPortraitAspect: Float,
        outputAspect: Float,
        gpuZoomFactor: Float,
        effectiveZoom: Float,
        texMatrixScanX: Float,
        texMatrixScanY: Float,
        isFrontCamera: Boolean,
    ) {
        val h = handle.get()
        if (h != 0L) {
            nativeUpdateFrameState(
                h,
                frameTimestampNs,
                exposureTimeNs,
                rollingShutterSkewNs,
                fovPortraitHorizontalRad,
                fovPortraitVerticalRad,
                sensorPortraitAspect,
                outputAspect,
                gpuZoomFactor,
                effectiveZoom,
                texMatrixScanX,
                texMatrixScanY,
                isFrontCamera,
            )
        }
    }

    fun buildFrameMesh(
        fovPortraitHorizontalRad: Float,
        fovPortraitVerticalRad: Float,
        sensorPortraitAspect: Float,
        outputAspect: Float,
        gpuZoomFactor: Float,
    ): MeshTelemetry {
        val h = handle.get()
        if (h == 0L) {
            return MeshTelemetry(0f, 1f, 1f)
        }
        nativeBuildFrameMesh(
            h,
            fovPortraitHorizontalRad,
            fovPortraitVerticalRad,
            sensorPortraitAspect,
            outputAspect,
            gpuZoomFactor,
            meshByteBuffer,
            telemetryScratch,
        )
        meshFloatBuffer.position(0)
        return MeshTelemetry(
            horizonRollDeg = telemetryScratch[0],
            effectiveCropScale = telemetryScratch[1],
            clampRatio = telemetryScratch[2],
        )
    }

    override fun close() {
        val h = handle.getAndSet(0L)
        if (h != 0L) {
            nativeDestroy(h)
        }
    }

    companion object {
        init {
            System.loadLibrary(AxisEngineConstants.NATIVE_LIBRARY_NAME)
        }

        @JvmStatic private external fun nativeCreate(): Long
        @JvmStatic private external fun nativeDestroy(handle: Long)
        @JvmStatic private external fun nativeResetStabilization(handle: Long)
        @JvmStatic private external fun nativeSetStabilizationMode(handle: Long, mode: Int)
        @JvmStatic private external fun nativeGetBaseCropScale(handle: Long): Float
        @JvmStatic private external fun nativePushGyro(handle: Long, timestampNs: Long, wx: Float, wy: Float, wz: Float)
        @JvmStatic private external fun nativePushGravity(handle: Long, timestampNs: Long, gx: Float, gy: Float, gz: Float)
        @JvmStatic private external fun nativeConfigureZoom(handle: Long, minZoom: Float, maxZoom: Float, maxLosslessGpuZoom: Float)
        @JvmStatic private external fun nativeSetZoomTarget(handle: Long, targetZoom: Float, immediate: Boolean)
        @JvmStatic private external fun nativeSetAppliedHardwareZoom(handle: Long, appliedHwZoom: Float)
        @JvmStatic private external fun nativeStepZoom(handle: Long, dtSec: Float, outValues: FloatArray)
        @JvmStatic private external fun nativeUpdateFrameState(
            handle: Long,
            frameTimestampNs: Long,
            exposureTimeNs: Long,
            rollingShutterSkewNs: Long,
            fovPortraitHorizontalRad: Float,
            fovPortraitVerticalRad: Float,
            sensorPortraitAspect: Float,
            outputAspect: Float,
            gpuZoomFactor: Float,
            effectiveZoom: Float,
            texMatrixScanX: Float,
            texMatrixScanY: Float,
            isFrontCamera: Boolean,
        )
        @JvmStatic private external fun nativeBuildFrameMesh(
            handle: Long,
            fovPortraitHorizontalRad: Float,
            fovPortraitVerticalRad: Float,
            sensorPortraitAspect: Float,
            outputAspect: Float,
            gpuZoomFactor: Float,
            directVertexBuffer: ByteBuffer,
            outTelemetry: FloatArray,
        )
    }
}

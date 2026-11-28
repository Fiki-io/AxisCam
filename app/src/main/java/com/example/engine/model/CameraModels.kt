package com.example.engine.model

import android.net.Uri
import android.util.Range
import android.util.Size

object AxisEngineConstants {
    const val NATIVE_LIBRARY_NAME = "axiscam_engine"
    const val MESH_GRID_QUADS = 12
    const val MESH_GRID_POINTS = MESH_GRID_QUADS + 1
    const val MESH_VERTICES = MESH_GRID_POINTS * MESH_GRID_POINTS
    const val MESH_INDEX_COUNT = MESH_GRID_QUADS * MESH_GRID_QUADS * 6
    const val FLOATS_PER_VERTEX = 4
    const val TOTAL_MESH_FLOATS = MESH_VERTICES * FLOATS_PER_VERTEX
    const val TOTAL_MESH_BYTES = TOTAL_MESH_FLOATS * Float.SIZE_BYTES

    const val DEFAULT_FOV_WIDE_RAD = 1.1725443f
    const val DEFAULT_FOV_NARROW_RAD = 0.8851271f

    const val MEDIA_SUBDIR = "AxisCam"
    const val MIME_JPEG = "image/jpeg"
    const val MIME_MP4 = "video/mp4"
    const val VIDEO_MIME_AVC = "video/avc"
    const val AUDIO_MIME_AAC = "audio/mp4a-latm"

    const val VIDEO_BITRATE_1080P = 24_000_000
    const val VIDEO_BITRATE_2K = 34_000_000
    const val VIDEO_BITRATE_4K = 48_000_000
    const val AUDIO_SAMPLE_RATE = 48_000
    const val AUDIO_BITRATE = 192_000
    const val JPEG_QUALITY = 95

    const val FOCUS_INDICATOR_TIMEOUT_MS = 2_400L
    const val STATUS_TOAST_TIMEOUT_MS = 2_200L
    const val HARDWARE_ZOOM_EPSILON = 0.008f
    const val HARDWARE_ZOOM_DISPATCH_INTERVAL_MS = 28L
}

enum class CaptureMode {
    PHOTO,
    VIDEO,
}

enum class StabilizationMode(val nativeValue: Int) {
    OFF(0),
    STANDARD(1),
    ULTRA(2),
    HORIZON(3),
}

enum class FlashMode {
    OFF,
    AUTO,
    ON,
}

enum class VideoResolutionPreset(
    val shortWidth: Int,
    val longHeight: Int,
    val bitrate: Int,
) {
    FHD_1080P(1080, 1920, AxisEngineConstants.VIDEO_BITRATE_1080P),
    QHD_2K(1440, 2560, AxisEngineConstants.VIDEO_BITRATE_2K),
    UHD_4K(2160, 3840, AxisEngineConstants.VIDEO_BITRATE_4K),
}

data class CameraLensProfile(
    val cameraId: String,
    val isFront: Boolean,
    val isAuxiliaryWide: Boolean,
    val sensorOrientation: Int,
    val supportsOis: Boolean,
    val supportsFlash: Boolean,
    val supportsManualSensor: Boolean,
    val supportsAutoFocus: Boolean,
    val supportsFastNoiseReduction: Boolean,
    val supportsFastEdge: Boolean,
    val supportsAutoAntibanding: Boolean,
    val minZoom: Float,
    val maxZoom: Float,
    val fovPortraitHorizontalRad: Float,
    val fovPortraitVerticalRad: Float,
    val sensorActiveAspect: Float,
    val timestampSourceRealtime: Boolean,
    val exposureCompRange: Range<Int>,
    val exposureCompStep: Float,
    val supportedFps: List<Int>,
    val best2kStreamSize: Size,
    val best16x9StreamSize: Size,
    val bestOpenGateStreamSize: Size,
    val bestPhotoSize: Size,
    val supportedOutputPresets: List<VideoResolutionPreset>,
)

data class FrameSensorMetadata(
    val timestampNs: Long,
    val rollingShutterSkewNs: Long,
    val exposureTimeNs: Long,
    val focalLengthMm: Float,
    val appliedHardwareZoom: Float = 1.0f,
)

data class LastMediaItem(
    val uri: Uri,
    val isVideo: Boolean,
)

data class FocusReticleState(
    val normalizedX: Float,
    val normalizedY: Float,
    val visible: Boolean,
    val locked: Boolean,
)

sealed class CameraStatusMessage {
    data object PhotoSaved : CameraStatusMessage()
    data object VideoSaved : CameraStatusMessage()
    data object RecordingWithoutAudio : CameraStatusMessage()
    data class ErrorText(val message: String) : CameraStatusMessage()
}

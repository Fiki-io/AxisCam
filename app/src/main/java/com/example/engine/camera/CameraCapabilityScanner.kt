package com.example.engine.camera

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import android.util.Log
import android.util.Range
import android.util.Size
import com.example.engine.model.AxisEngineConstants
import com.example.engine.model.CameraLensProfile
import com.example.engine.model.VideoResolutionPreset
import kotlin.math.abs
import kotlin.math.atan

class CameraCapabilityScanner(
    private val cameraManager: CameraManager,
) {
    data class ScanResult(
        val rearMain: CameraLensProfile?,
        val rearAuxWide: CameraLensProfile?,
        val front: CameraLensProfile?,
    )

    fun scan(): ScanResult {
        val discovered = mutableListOf<CameraLensProfile>()
        val standardIds = runCatching { cameraManager.cameraIdList.toList() }.getOrElse { emptyList() }

        for (id in standardIds) {
            inspectCamera(id, isAuxiliaryCandidate = false)?.let { discovered.add(it) }
        }

        // Safely probe common MediaTek/OEM hidden auxiliary camera IDs ("2", "3", "4")
        val candidateAuxIds = listOf("2", "3", "4").filterNot { it in standardIds }
        for (auxId in candidateAuxIds) {
            val profile = inspectCamera(auxId, isAuxiliaryCandidate = true)
            if (profile != null && !profile.isFront && profile.isAuxiliaryWide) {
                discovered.add(profile)
                break
            }
        }

        val rearMain = discovered.firstOrNull { !it.isFront && !it.isAuxiliaryWide }
        val rearAuxWide = discovered.firstOrNull { !it.isFront && it.isAuxiliaryWide }
        val front = discovered.firstOrNull { it.isFront }

        return ScanResult(
            rearMain = rearMain,
            rearAuxWide = rearAuxWide,
            front = front,
        )
    }

    private fun inspectCamera(cameraId: String, isAuxiliaryCandidate: Boolean): CameraLensProfile? {
        return try {
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: return null
            val isFront = facing == CameraCharacteristics.LENS_FACING_FRONT

            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
            val surfaceSizes = map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
            val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
            if (surfaceSizes.isEmpty()) return null

            val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val physicalSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)

            val landscapeHorizontalFovRad: Float
            val landscapeVerticalFovRad: Float
            if (focalLengths != null && focalLengths.isNotEmpty() && physicalSize != null &&
                focalLengths[0] > 0.5f && physicalSize.width > 0.5f && physicalSize.height > 0.5f
            ) {
                val fl = focalLengths[0].toDouble()
                landscapeHorizontalFovRad = (2.0 * atan(physicalSize.width.toDouble() / (2.0 * fl))).toFloat()
                landscapeVerticalFovRad = (2.0 * atan(physicalSize.height.toDouble() / (2.0 * fl))).toFloat()
            } else {
                landscapeHorizontalFovRad = AxisEngineConstants.DEFAULT_FOV_WIDE_RAD
                landscapeVerticalFovRad = AxisEngineConstants.DEFAULT_FOV_NARROW_RAD
            }

            // Sensor is mounted landscape (90/270 deg), so portrait horizontal FOV corresponds to sensor vertical FOV
            val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: if (isFront) 270 else 90
            val isRotated = sensorOrientation == 90 || sensorOrientation == 270
            val fovPortraitH = if (isRotated) landscapeVerticalFovRad else landscapeHorizontalFovRad
            val fovPortraitV = if (isRotated) landscapeHorizontalFovRad else landscapeVerticalFovRad

            val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            val sensorActiveAspect = when {
                physicalSize != null && physicalSize.width > 0.1f && physicalSize.height > 0.1f ->
                    physicalSize.width / physicalSize.height
                activeArray != null && activeArray.width() > 0 && activeArray.height() > 0 ->
                    activeArray.width().toFloat() / activeArray.height().toFloat()
                else -> 4f / 3f
            }

            val timestampSource = chars.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
            val timestampSourceRealtime =
                timestampSource == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME

            // Detect genuine ultrawide lens if probed as auxiliary (wider than ~85 deg diagonal/horizontal)
            val isWideAux = isAuxiliaryCandidate && landscapeHorizontalFovRad > 1.45f

            val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            val supportsOis = oisModes?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true

            val supportsFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true

            val capabilities = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            val supportsManualSensor = capabilities?.contains(
                CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR
            ) == true

            val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            val supportsAf = afModes?.any {
                it == CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO ||
                    it == CameraMetadata.CONTROL_AF_MODE_AUTO
            } == true

            val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
            val supportsFastNr = nrModes?.contains(CameraMetadata.NOISE_REDUCTION_MODE_FAST) == true

            val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
            val supportsFastEdge = edgeModes?.contains(CameraMetadata.EDGE_MODE_FAST) == true

            val antibandingModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)
            val supportsAutoAntibanding =
                antibandingModes?.contains(CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_AUTO) == true

            val (minZoom, maxZoom) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val range = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                if (range != null) {
                    range.lower.coerceAtLeast(0.5f) to range.upper.coerceAtLeast(1.0f)
                } else {
                    1.0f to (chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1.0f).coerceAtLeast(1.0f)
                }
            } else {
                1.0f to (chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1.0f).coerceAtLeast(1.0f)
            }

            val aeCompRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
            val aeCompStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0.1f

            val fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
            val supportedFps = buildList {
                if (fpsRanges.any { it.upper >= 24 && it.lower <= 24 }) add(24)
                if (fpsRanges.any { it.upper >= 30 && it.lower <= 30 }) add(30)
                if (fpsRanges.any { it.upper >= 60 && it.lower <= 60 }) add(60)
            }.ifEmpty { listOf(30) }

            val best2kStream = selectBestStreamSize(surfaceSizes, targetAspect = 16f / 9f, maxWidth = 2560)
            val best16x9Stream = selectBestStreamSize(surfaceSizes, targetAspect = 16f / 9f, maxWidth = 3840)
            val bestOpenGateStream = selectBestStreamSize(surfaceSizes, targetAspect = 4f / 3f, maxWidth = 2560)
            val bestPhoto = selectBestPhotoSize(jpegSizes.ifEmpty { surfaceSizes })

            val supportedPresets = buildList {
                add(VideoResolutionPreset.FHD_1080P)
                if (best16x9Stream.width >= 2560 && best16x9Stream.height >= 1440) {
                    add(VideoResolutionPreset.QHD_2K)
                }
                if (best16x9Stream.width >= 3840 && best16x9Stream.height >= 2160) {
                    add(VideoResolutionPreset.UHD_4K)
                }
            }

            CameraLensProfile(
                cameraId = cameraId,
                isFront = isFront,
                isAuxiliaryWide = isWideAux,
                sensorOrientation = sensorOrientation,
                supportsOis = supportsOis,
                supportsFlash = supportsFlash,
                supportsManualSensor = supportsManualSensor,
                supportsAutoFocus = supportsAf,
                supportsFastNoiseReduction = supportsFastNr,
                supportsFastEdge = supportsFastEdge,
                supportsAutoAntibanding = supportsAutoAntibanding,
                minZoom = minZoom,
                maxZoom = maxZoom,
                fovPortraitHorizontalRad = fovPortraitH,
                fovPortraitVerticalRad = fovPortraitV,
                sensorActiveAspect = sensorActiveAspect,
                timestampSourceRealtime = timestampSourceRealtime,
                exposureCompRange = aeCompRange,
                exposureCompStep = aeCompStep,
                supportedFps = supportedFps,
                best2kStreamSize = best2kStream,
                best16x9StreamSize = best16x9Stream,
                bestOpenGateStreamSize = bestOpenGateStream,
                bestPhotoSize = bestPhoto,
                supportedOutputPresets = supportedPresets,
            )
        } catch (e: Exception) {
            if (!isAuxiliaryCandidate) {
                Log.w(TAG, "Unable to inspect camera $cameraId: ${e.message}")
            }
            null
        }
    }

    private fun selectBestStreamSize(sizes: List<Size>, targetAspect: Float, maxWidth: Int): Size {
        val matchingAspect = sizes.filter { size ->
            val aspect = size.width.toFloat() / size.height.toFloat()
            abs(aspect - targetAspect) < 0.05f && size.width <= maxWidth
        }
        if (matchingAspect.isNotEmpty()) {
            return matchingAspect.maxBy { it.width.toLong() * it.height.toLong() }
        }
        val capped = sizes.filter { it.width <= maxWidth }
        return (capped.ifEmpty { sizes }).maxBy { it.width.toLong() * it.height.toLong() }
    }

    private fun selectBestPhotoSize(sizes: List<Size>): Size {
        val ratio4x3 = sizes.filter { size ->
            val aspect = size.width.toFloat() / size.height.toFloat()
            abs(aspect - (4f / 3f)) < 0.05f
        }
        return (ratio4x3.ifEmpty { sizes }).maxBy { it.width.toLong() * it.height.toLong() }
    }

    private companion object {
        const val TAG = "AxisCamScanner"
    }
}

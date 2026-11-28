#include "AxisConstants.h"
#include "StabilizationEngine.h"
#include "ZoomSpringEngine.h"

#include <jni.h>
#include <cstdint>

namespace {

struct AxisNativeHandle {
    axiscam::StabilizationEngine stabilization;
    axiscam::ZoomSpringEngine zoom;
};

inline AxisNativeHandle* fromHandle(jlong handle) {
    return reinterpret_cast<AxisNativeHandle*>(handle);
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_example_engine_nativebridge_NativeEngineBridge_nativeCreate(JNIEnv*, jclass) {
    auto* handle = new AxisNativeHandle();
    return reinterpret_cast<jlong>(handle);
}

JNIEXPORT void JNICALL
Java_com_example_engine_nativebridge_NativeEngineBridge_nativeDestroy(JNIEnv*, jclass, jlong handle) {
    auto* engine = fromHandle(handle);
    delete engine;
}

JNIEXPORT void JNICALL
Java_com_example_engine_nativebridge_NativeEngineBridge_nativeResetStabilization(JNIEnv*, jclass, jlong handle) {
    auto* engine = fromHandle(handle);
    if (engine != nullptr) {
        engine->stabilization.reset();
    }
}

JNIEXPORT void JNICALL
Java_com_example_engine_nativebridge_NativeEngineBridge_nativeSetStabilizationMode(JNIEnv*, jclass, jlong handle, jint mode) {
    auto* engine = fromHandle(handle);
    if (engine != nullptr) {
        engine->stabilization.setMode(mode);
    }
}

JNIEXPORT jfloat JNICALL
Java_com_example_engine_nativebridge_NativeEngineBridge_nativeGetBaseCropScale(JNIEnv*, jclass, jlong handle) {
    auto* engine = fromHandle(handle);
    return (engine != nullptr) ? engine->stabilization.getBaseCropScale() : 1.0f;
}

JNIEXPORT void JNICALL
Java_com_example_engine_nativebridge_NativeEngineBridge_nativePushGyro(
    JNIEnv*, jclass, jlong handle, jlong timestampNs, jfloat wx, jfloat wy, jfloat wz
) {
    auto* engine = fromHandle(handle);
    if (engine != nullptr) {
        engine->stabilization.pushGyro(static_cast<int64_t>(timestampNs), wx, wy, wz);
    }
}

JNIEXPORT void JNICALL
Java_com_example_engine_nativebridge_NativeEngineBridge_nativePushGravity(
    JNIEnv*, jclass, jlong handle, jlong timestampNs, jfloat gx, jfloat gy, jfloat gz
) {
    auto* engine = fromHandle(handle);
    if (engine != nullptr) {
        engine->stabilization.pushGravity(static_cast<int64_t>(timestampNs), gx, gy, gz);
    }
}

JNIEXPORT void JNICALL
Java_com_example_engine_nativebridge_NativeEngineBridge_nativeConfigureZoom(
    JNIEnv*, jclass, jlong handle, jfloat minZoom, jfloat maxZoom, jfloat maxLosslessGpuZoom
) {
    auto* engine = fromHandle(handle);
    if (engine != nullptr) {
        engine->zoom.configureRange(minZoom, maxZoom, maxLosslessGpuZoom);
    }
}

JNIEXPORT void JNICALL
Java_com_example_engine_nativebridge_NativeEngineBridge_nativeSetZoomTarget(
    JNIEnv*, jclass, jlong handle, jfloat targetZoom, jboolean immediate
) {
    auto* engine = fromHandle(handle);
    if (engine != nullptr) {
        engine->zoom.setTargetZoom(targetZoom, immediate == JNI_TRUE);
    }
}

JNIEXPORT void JNICALL
Java_com_example_engine_nativebridge_NativeEngineBridge_nativeSetAppliedHardwareZoom(
    JNIEnv*, jclass, jlong handle, jfloat appliedHwZoom
) {
    auto* engine = fromHandle(handle);
    if (engine != nullptr) {
        engine->zoom.setAppliedHardwareZoom(appliedHwZoom);
    }
}

JNIEXPORT void JNICALL
Java_com_example_engine_nativebridge_NativeEngineBridge_nativeStepZoom(
    JNIEnv* env, jclass, jlong handle, jfloat dtSec, jfloatArray outValues
) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || outValues == nullptr) return;
    const auto res = engine->zoom.step(dtSec);
    jfloat buf[4] = {
        res.effectiveZoom,
        res.hardwareZoom,
        res.gpuZoom,
        res.settled ? 1.0f : 0.0f
    };
    env->SetFloatArrayRegion(outValues, 0, 4, buf);
}

JNIEXPORT void JNICALL
Java_com_example_engine_nativebridge_NativeEngineBridge_nativeUpdateFrameState(
    JNIEnv*,
    jclass,
    jlong handle,
    jlong frameTimestampNs,
    jlong exposureTimeNs,
    jlong rollingShutterSkewNs,
    jfloat fovPortraitHorizontalRad,
    jfloat fovPortraitVerticalRad,
    jfloat sensorPortraitAspect,
    jfloat outputAspect,
    jfloat gpuZoomFactor,
    jfloat texMatrixScanX,
    jfloat texMatrixScanY,
    jboolean hasOis,
    jboolean isFrontCamera
) {
    auto* engine = fromHandle(handle);
    if (engine != nullptr) {
        engine->stabilization.updateFrameState(
            static_cast<int64_t>(frameTimestampNs),
            static_cast<int64_t>(exposureTimeNs),
            static_cast<int64_t>(rollingShutterSkewNs),
            fovPortraitHorizontalRad,
            fovPortraitVerticalRad,
            sensorPortraitAspect,
            outputAspect,
            gpuZoomFactor,
            texMatrixScanX,
            texMatrixScanY,
            hasOis == JNI_TRUE,
            isFrontCamera == JNI_TRUE
        );
    }
}

JNIEXPORT void JNICALL
Java_com_example_engine_nativebridge_NativeEngineBridge_nativeBuildFrameMesh(
    JNIEnv* env,
    jclass,
    jlong handle,
    jfloat fovPortraitHorizontalRad,
    jfloat fovPortraitVerticalRad,
    jfloat sensorPortraitAspect,
    jfloat outputAspect,
    jfloat gpuZoomFactor,
    jobject directVertexBuffer,
    jfloatArray outTelemetry
) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || directVertexBuffer == nullptr) return;

    auto* vertexPtr = static_cast<float*>(env->GetDirectBufferAddress(directVertexBuffer));
    const jlong capacityBytes = env->GetDirectBufferCapacity(directVertexBuffer);
    if (vertexPtr == nullptr || capacityBytes < static_cast<jlong>(axiscam::kTotalMeshFloats * sizeof(float))) {
        return;
    }

    const auto res = engine->stabilization.buildFrameMesh(
        fovPortraitHorizontalRad,
        fovPortraitVerticalRad,
        sensorPortraitAspect,
        outputAspect,
        gpuZoomFactor,
        vertexPtr
    );

    if (outTelemetry != nullptr) {
        jfloat tel[3] = {res.horizonRollDeg, res.effectiveCropScale, res.clampRatio};
        env->SetFloatArrayRegion(outTelemetry, 0, 3, tel);
    }
}

} // extern "C"

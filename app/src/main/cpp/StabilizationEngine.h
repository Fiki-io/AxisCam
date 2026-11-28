#ifndef AXISCAM_STABILIZATION_ENGINE_H
#define AXISCAM_STABILIZATION_ENGINE_H

#include "AxisConstants.h"
#include "QuaternionMath.h"

#include <array>
#include <cstdint>
#include <mutex>

namespace axiscam {

struct GyroSample {
    int64_t timestampNs = 0;
    Quat orientation = Quat::identity();
    double wx = 0.0;
    double wy = 0.0;
    double wz = 0.0;
};

struct FrameMeshResult {
    float horizonRollDeg = 0.0f;
    float effectiveCropScale = 1.0f;
    float clampRatio = 1.0f;
};

class StabilizationEngine {
public:
    StabilizationEngine();

    void reset();
    void setMode(int mode);
    int getMode() const;
    float getBaseCropScale() const;

    void pushGyro(int64_t timestampNs, float wx, float wy, float wz);
    void pushGravity(int64_t timestampNs, float gx, float gy, float gz);

    // Must be called STRICTLY ONCE per new camera frame (on updateTexImage).
    // Advances the 2nd-order weighted virtual gimbal, enforces exact 2D UV boundary smoothly,
    // and caches per-scanline corrections along the true texture readout axis.
    void updateFrameState(
        int64_t frameTimestampNs,
        int64_t exposureTimeNs,
        int64_t rollingShutterSkewNs,
        float fovPortraitHorizontalRad,
        float fovPortraitVerticalRad,
        float sensorPortraitAspect,
        float outputAspect,
        float gpuZoomFactor,
        float texMatrixScanX,
        float texMatrixScanY,
        bool hasOis,
        bool isFrontCamera
    );

    // Pure, read-only 13x13 2D perspective mesh builder safe to call multiple times per frame
    // (preview, encoder, FBO photo, and 144Hz Choreographer smooth zoom redraws).
    FrameMeshResult buildFrameMesh(
        float fovPortraitHorizontalRad,
        float fovPortraitVerticalRad,
        float sensorPortraitAspect,
        float outputAspect,
        float gpuZoomFactor,
        float* outVertexBuffer
    ) const;

private:
    Quat sampleOrientationAt(int64_t timestampNs) const;
    double computeAdaptiveAlpha(double dtSec, double sustainedPanSpeed, double baseTauSec) const;

    mutable std::mutex mutex_;
    std::array<GyroSample, kImuRingCapacity> ring_{};
    int ringHead_ = 0;
    int ringCount_ = 0;

    int64_t lastGyroTsNs_ = 0;
    Quat integratedOrientation_ = Quat::identity();

    // Two-stage cascade (2nd-order heavy inertia) virtual gimbal state
    Quat stage1Orientation_ = Quat::identity();
    Quat smoothedOrientation_ = Quat::identity();
    Quat oisFilteredMeasured_ = Quat::identity();
    int64_t lastFrameTsNs_ = 0;
    bool hasSmoothedInit_ = false;

    // Sustained-pan low-pass angular velocity vector (rejects oscillatory hand shake & footsteps)
    double sustainedWx_ = 0.0;
    double sustainedWy_ = 0.0;
    double sustainedWz_ = 0.0;

    double biasX_ = 0.0;
    double biasY_ = 0.0;
    double biasZ_ = 0.0;

    double filteredGx_ = 0.0;
    double filteredGy_ = -9.81;
    double filteredGz_ = 0.0;
    bool hasGravity_ = false;
    double smoothedHorizonRollRad_ = 0.0;

    // Cached per-scanline correction quaternions along true sensor readout axis
    std::array<Quat, kMeshGridPoints> cachedReadoutCorrections_{};
    Quat cachedMidMeasured_ = Quat::identity();
    int cachedScanAxisMode_ = 0; // 0: +col, 1: -col, 2: +row, 3: -row
    bool hasCachedFrame_ = false;
    float cachedHorizonRollDeg_ = 0.0f;

    int mode_ = kModeUltra;
};

} // namespace axiscam

#endif // AXISCAM_STABILIZATION_ENGINE_H

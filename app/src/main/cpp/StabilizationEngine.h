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
    double angularSpeed = 0.0;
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

    FrameMeshResult computeFrameMesh(
        int64_t frameTimestampNs,
        int64_t rollingShutterSkewNs,
        float fovPortraitHorizontalRad,
        float fovPortraitVerticalRad,
        float sensorPortraitAspect,
        float outputAspect,
        float gpuZoomFactor,
        bool isFrontCamera,
        float* outVertexBuffer
    );

private:
    Quat sampleOrientationAt(int64_t timestampNs, double& outAngularSpeed) const;
    double computeAdaptiveAlpha(double dtSec, double angularSpeed, double baseTauSec) const;

    mutable std::mutex mutex_;
    std::array<GyroSample, kImuRingCapacity> ring_{};
    int ringHead_ = 0;
    int ringCount_ = 0;

    int64_t lastGyroTsNs_ = 0;
    Quat integratedOrientation_ = Quat::identity();
    Quat smoothedOrientation_ = Quat::identity();
    int64_t lastFrameTsNs_ = 0;
    bool hasSmoothedInit_ = false;

    double biasX_ = 0.0;
    double biasY_ = 0.0;
    double biasZ_ = 0.0;

    double filteredGx_ = 0.0;
    double filteredGy_ = -9.81;
    double filteredGz_ = 0.0;
    bool hasGravity_ = false;
    double smoothedHorizonRollRad_ = 0.0;

    int mode_ = kModeStandard;
};

} // namespace axiscam

#endif // AXISCAM_STABILIZATION_ENGINE_H

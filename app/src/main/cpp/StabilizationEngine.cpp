#include "StabilizationEngine.h"

#include <algorithm>
#include <cmath>

namespace axiscam {

namespace {

constexpr double kRadToDeg = 57.29577951308232;

inline double clampDouble(double v, double lo, double hi) {
    return std::max(lo, std::min(hi, v));
}

bool projectRowCorners(
    const Quat& qCorr,
    double ny,
    double tanHalfFovX,
    double tanHalfFovY,
    double scaleX,
    double scaleY,
    double& outLeftU,
    double& outLeftV,
    double& outRightU,
    double& outRightV
) {
    const double scaledY = ny * scaleY * tanHalfFovY;
    const double scaledX = scaleX * tanHalfFovX;

    const Vec3 rayLeft = {-scaledX, scaledY, -1.0};
    const Vec3 rayRight = {scaledX, scaledY, -1.0};

    const Vec3 pLeft = qCorr.rotate(rayLeft);
    const Vec3 pRight = qCorr.rotate(rayRight);

    if (pLeft.z >= -1e-4 || pRight.z >= -1e-4) {
        return false;
    }

    const double invZL = -1.0 / pLeft.z;
    const double invZR = -1.0 / pRight.z;

    const double nxL = (pLeft.x * invZL) / tanHalfFovX;
    const double nyL = (pLeft.y * invZL) / tanHalfFovY;
    const double nxR = (pRight.x * invZR) / tanHalfFovX;
    const double nyR = (pRight.y * invZR) / tanHalfFovY;

    outLeftU = 0.5 * (nxL + 1.0);
    outLeftV = 0.5 * (nyL + 1.0);
    outRightU = 0.5 * (nxR + 1.0);
    outRightV = 0.5 * (nyR + 1.0);

    return (outLeftU >= kUvMinBound && outLeftU <= kUvMaxBound &&
            outLeftV >= kUvMinBound && outLeftV <= kUvMaxBound &&
            outRightU >= kUvMinBound && outRightU <= kUvMaxBound &&
            outRightV >= kUvMinBound && outRightV <= kUvMaxBound);
}

Quat mirrorCorrectionForFrontCamera(const Quat& q) {
    // Front camera views along +Z with mirrored horizontal display preview.
    return {q.w, -q.x, q.y, -q.z};
}

} // namespace

StabilizationEngine::StabilizationEngine() {
    reset();
}

void StabilizationEngine::reset() {
    std::lock_guard<std::mutex> lock(mutex_);
    ringHead_ = 0;
    ringCount_ = 0;
    lastGyroTsNs_ = 0;
    integratedOrientation_ = Quat::identity();
    smoothedOrientation_ = Quat::identity();
    lastFrameTsNs_ = 0;
    hasSmoothedInit_ = false;
    smoothedHorizonRollRad_ = 0.0;
}

void StabilizationEngine::setMode(int mode) {
    std::lock_guard<std::mutex> lock(mutex_);
    const int clamped = std::max(kModeOff, std::min(kModeHorizon, mode));
    if (mode_ != clamped) {
        mode_ = clamped;
        hasSmoothedInit_ = false;
    }
}

int StabilizationEngine::getMode() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return mode_;
}

float StabilizationEngine::getBaseCropScale() const {
    std::lock_guard<std::mutex> lock(mutex_);
    switch (mode_) {
        case kModeStandard: return kCropStandard;
        case kModeUltra:    return kCropUltra;
        case kModeHorizon:  return kCropHorizon;
        case kModeOff:
        default:            return kCropOff;
    }
}

void StabilizationEngine::pushGyro(int64_t timestampNs, float wx, float wy, float wz) {
    std::lock_guard<std::mutex> lock(mutex_);

    const double rawSpeed = std::sqrt(
        static_cast<double>(wx) * wx +
        static_cast<double>(wy) * wy +
        static_cast<double>(wz) * wz
    );

    if (rawSpeed < kBiasQuietThresholdRadPerSec) {
        biasX_ = (1.0 - kBiasAlpha) * biasX_ + kBiasAlpha * wx;
        biasY_ = (1.0 - kBiasAlpha) * biasY_ + kBiasAlpha * wy;
        biasZ_ = (1.0 - kBiasAlpha) * biasZ_ + kBiasAlpha * wz;
    }

    const double cx = static_cast<double>(wx) - biasX_;
    const double cy = static_cast<double>(wy) - biasY_;
    const double cz = static_cast<double>(wz) - biasZ_;

    if (lastGyroTsNs_ > 0 && timestampNs > lastGyroTsNs_) {
        const double dtSec = static_cast<double>(timestampNs - lastGyroTsNs_) * 1e-9;
        if (dtSec > 0.0 && dtSec < 0.25) {
            const Quat dq = Quat::fromAngularVelocity(cx, cy, cz, dtSec);
            integratedOrientation_ = Quat::multiply(integratedOrientation_, dq).normalized();
        }
    }
    lastGyroTsNs_ = timestampNs;

    const double corrSpeed = std::sqrt(cx * cx + cy * cy + cz * cz);
    ring_[ringHead_] = {timestampNs, integratedOrientation_, corrSpeed};
    ringHead_ = (ringHead_ + 1) % kImuRingCapacity;
    if (ringCount_ < kImuRingCapacity) {
        ++ringCount_;
    }
}

void StabilizationEngine::pushGravity(int64_t timestampNs, float gx, float gy, float gz) {
    (void)timestampNs;
    std::lock_guard<std::mutex> lock(mutex_);
    if (!hasGravity_) {
        filteredGx_ = gx;
        filteredGy_ = gy;
        filteredGz_ = gz;
        hasGravity_ = true;
    } else {
        filteredGx_ = (1.0 - kGravityAlpha) * filteredGx_ + kGravityAlpha * gx;
        filteredGy_ = (1.0 - kGravityAlpha) * filteredGy_ + kGravityAlpha * gy;
        filteredGz_ = (1.0 - kGravityAlpha) * filteredGz_ + kGravityAlpha * gz;
    }
}

Quat StabilizationEngine::sampleOrientationAt(int64_t timestampNs, double& outAngularSpeed) const {
    if (ringCount_ == 0) {
        outAngularSpeed = 0.0;
        return Quat::identity();
    }

    const int latestIdx = (ringHead_ - 1 + kImuRingCapacity) % kImuRingCapacity;
    const int oldestIdx = (ringHead_ - ringCount_ + kImuRingCapacity) % kImuRingCapacity;

    if (timestampNs >= ring_[latestIdx].timestampNs) {
        outAngularSpeed = ring_[latestIdx].angularSpeed;
        return ring_[latestIdx].orientation;
    }
    if (timestampNs <= ring_[oldestIdx].timestampNs) {
        outAngularSpeed = ring_[oldestIdx].angularSpeed;
        return ring_[oldestIdx].orientation;
    }

    // Binary search in ring order [0 .. ringCount_-1]
    int lo = 0;
    int hi = ringCount_ - 1;
    while (lo + 1 < hi) {
        const int mid = (lo + hi) >> 1;
        const int midIdx = (oldestIdx + mid) % kImuRingCapacity;
        if (ring_[midIdx].timestampNs <= timestampNs) {
            lo = mid;
        } else {
            hi = mid;
        }
    }

    const int idxA = (oldestIdx + lo) % kImuRingCapacity;
    const int idxB = (oldestIdx + hi) % kImuRingCapacity;
    const auto& a = ring_[idxA];
    const auto& b = ring_[idxB];
    const int64_t span = b.timestampNs - a.timestampNs;
    const double t = (span > 0) ? clampDouble(static_cast<double>(timestampNs - a.timestampNs) / span, 0.0, 1.0) : 0.0;

    outAngularSpeed = a.angularSpeed * (1.0 - t) + b.angularSpeed * t;
    return Quat::slerp(a.orientation, b.orientation, t);
}

double StabilizationEngine::computeAdaptiveAlpha(double dtSec, double angularSpeed, double baseTauSec) const {
    const double panT = clampDouble(
        (angularSpeed - kPanVelocityKneeRadPerSec) /
        (kPanVelocityMaxRadPerSec - kPanVelocityKneeRadPerSec),
        0.0,
        1.0
    );
    // Smoothstep transition from firm virtual gimbal to responsive panning
    const double smoothPan = panT * panT * (3.0 - 2.0 * panT);
    const double effectiveTau = baseTauSec * (1.0 - smoothPan) + kMinAdaptiveTauSec * smoothPan;
    return 1.0 - std::exp(-dtSec / std::max(0.01, effectiveTau));
}

FrameMeshResult StabilizationEngine::computeFrameMesh(
    int64_t frameTimestampNs,
    int64_t rollingShutterSkewNs,
    float fovPortraitHorizontalRad,
    float fovPortraitVerticalRad,
    float sensorPortraitAspect,
    float outputAspect,
    float gpuZoomFactor,
    bool isFrontCamera,
    float* outVertexBuffer
) {
    std::lock_guard<std::mutex> lock(mutex_);

    FrameMeshResult result{};
    const float safeZoom = std::max(1.0f, gpuZoomFactor);
    const float safeSensorAspect = std::max(0.2f, sensorPortraitAspect);
    const float safeOutputAspect = std::max(0.2f, outputAspect);

    float baseCrop = kCropOff;
    double baseTau = 0.0;
    bool enableRollingShutter = false;
    bool enableHorizonLock = false;

    switch (mode_) {
        case kModeStandard:
            baseCrop = kCropStandard;
            baseTau = kStandardBaseTauSec;
            break;
        case kModeUltra:
            baseCrop = kCropUltra;
            baseTau = kUltraBaseTauSec;
            enableRollingShutter = true;
            break;
        case kModeHorizon:
            baseCrop = kCropHorizon;
            baseTau = kHorizonBaseTauSec;
            enableRollingShutter = true;
            enableHorizonLock = true;
            break;
        case kModeOff:
        default:
            baseCrop = kCropOff;
            break;
    }

    // Center-crop scale from sensor portrait aspect to output aspect
    double aspectScaleX = 1.0;
    double aspectScaleY = 1.0;
    if (safeSensorAspect > safeOutputAspect) {
        // Sensor is wider than output (e.g., Open-Gate 3:4 -> 9:16): extra horizontal margin!
        aspectScaleX = static_cast<double>(safeOutputAspect / safeSensorAspect);
    } else if (safeSensorAspect < safeOutputAspect) {
        // Sensor is taller than output: extra vertical margin
        aspectScaleY = static_cast<double>(safeSensorAspect / safeOutputAspect);
    }

    const double totalZoom = static_cast<double>(baseCrop) * static_cast<double>(safeZoom);
    const double scaleX = aspectScaleX / totalZoom;
    const double scaleY = aspectScaleY / totalZoom;

    result.effectiveCropScale = static_cast<float>(totalZoom);

    // Compute live horizon tilt from gravity sensor (for UI indicator and Horizon Lock)
    double currentHorizonRollRad = 0.0;
    double horizonWeight = 0.0;
    if (hasGravity_) {
        const double planarMag = std::sqrt(filteredGx_ * filteredGx_ + filteredGy_ * filteredGy_);
        if (planarMag > kMinHorizonPlanarGravity) {
            currentHorizonRollRad = std::atan2(filteredGx_, -filteredGy_);
            horizonWeight = clampDouble(
                (planarMag - kMinHorizonPlanarGravity) /
                (kFullHorizonPlanarGravity - kMinHorizonPlanarGravity),
                0.0,
                1.0
            );
        }
    }
    smoothedHorizonRollRad_ = smoothedHorizonRollRad_ * 0.72 + currentHorizonRollRad * 0.28;
    result.horizonRollDeg = static_cast<float>(smoothedHorizonRollRad_ * kRadToDeg);

    // Fast path when stabilization is OFF or no IMU samples exist
    if (mode_ == kModeOff || ringCount_ == 0) {
        for (int r = 0; r < kMeshRows; ++r) {
            const float ny = 1.0f - 2.0f * (static_cast<float>(r) / static_cast<float>(kMeshStrips));
            const float uL = static_cast<float>(clampDouble(0.5 * (1.0 - scaleX), kUvMinBound, kUvMaxBound));
            const float uR = static_cast<float>(clampDouble(0.5 * (1.0 + scaleX), kUvMinBound, kUvMaxBound));
            const float vRow = static_cast<float>(clampDouble(0.5 * (1.0 + ny * scaleY), kUvMinBound, kUvMaxBound));

            const int base = r * 2 * kFloatsPerVertex;
            outVertexBuffer[base + 0] = -1.0f;
            outVertexBuffer[base + 1] = ny;
            outVertexBuffer[base + 2] = uL;
            outVertexBuffer[base + 3] = vRow;

            outVertexBuffer[base + 4] = 1.0f;
            outVertexBuffer[base + 5] = ny;
            outVertexBuffer[base + 6] = uR;
            outVertexBuffer[base + 7] = vRow;
        }
        result.clampRatio = 1.0f;
        return result;
    }

    const int64_t skewNs = (rollingShutterSkewNs > 1000000LL && rollingShutterSkewNs < 80000000LL)
        ? rollingShutterSkewNs
        : kDefaultRollingShutterNs;

    // Anchor timestamp at mid-frame readout
    const int64_t midFrameTsNs = frameTimestampNs + (skewNs / 2);
    double midAngularSpeed = 0.0;
    const Quat qMidMeasured = sampleOrientationAt(midFrameTsNs, midAngularSpeed);

    double dtSec = 1.0 / 30.0;
    if (lastFrameTsNs_ > 0 && frameTimestampNs > lastFrameTsNs_) {
        dtSec = clampDouble(static_cast<double>(frameTimestampNs - lastFrameTsNs_) * 1e-9, 0.005, 0.15);
    }
    lastFrameTsNs_ = frameTimestampNs;

    if (!hasSmoothedInit_) {
        smoothedOrientation_ = qMidMeasured;
        hasSmoothedInit_ = true;
    } else {
        const double alpha = computeAdaptiveAlpha(dtSec, midAngularSpeed, baseTau);
        smoothedOrientation_ = Quat::slerp(smoothedOrientation_, qMidMeasured, alpha);
    }

    const double tanHalfFovX = std::tan(0.5 * clampDouble(fovPortraitHorizontalRad, 0.25, 2.4));
    const double tanHalfFovY = std::tan(0.5 * clampDouble(fovPortraitVerticalRad, 0.25, 2.4));

    // Precompute per-row raw correction quaternions (with rolling shutter readout offset)
    std::array<Quat, kMeshRows> rowCorrections{};
    const Quat qHorizonRoll = enableHorizonLock
        ? Quat::fromAxisAngle(0.0, 0.0, 1.0, -smoothedHorizonRollRad_ * horizonWeight)
        : Quat::identity();

    for (int r = 0; r < kMeshRows; ++r) {
        const double rowRatio = static_cast<double>(r) / static_cast<double>(kMeshStrips);
        Quat qRowMeasured = qMidMeasured;
        if (enableRollingShutter) {
            const int64_t rowTsNs = frameTimestampNs + static_cast<int64_t>(rowRatio * static_cast<double>(skewNs));
            double unusedSpeed = 0.0;
            qRowMeasured = sampleOrientationAt(rowTsNs, unusedSpeed);
        }

        // Camera correction rotation: d_cam = qMeasured^-1 * qSmoothed * d_virt
        Quat qCorr = Quat::multiply(qRowMeasured.conjugate(), smoothedOrientation_).normalized();
        if (enableHorizonLock) {
            // Apply horizon roll lock in output virtual camera plane
            qCorr = Quat::multiply(qCorr, qHorizonRoll).normalized();
        }
        if (isFrontCamera) {
            qCorr = mirrorCorrectionForFrontCamera(qCorr);
        }
        rowCorrections[r] = qCorr;
    }

    // Soft Boundary Clamping: find largest alpha in [0, 1] so ALL 25 rows stay strictly inside UV bounds
    auto checkAllRows = [&](double alpha) -> bool {
        for (int r = 0; r < kMeshRows; ++r) {
            const double ny = 1.0 - 2.0 * (static_cast<double>(r) / static_cast<double>(kMeshStrips));
            const Quat qTest = (alpha >= 0.999)
                ? rowCorrections[r]
                : Quat::slerp(Quat::identity(), rowCorrections[r], alpha);
            double uL, vL, uR, vR;
            if (!projectRowCorners(qTest, ny, tanHalfFovX, tanHalfFovY, scaleX, scaleY, uL, vL, uR, vR)) {
                return false;
            }
        }
        return true;
    };

    double validAlpha = 1.0;
    if (!checkAllRows(1.0)) {
        double lo = 0.0;
        double hi = 1.0;
        for (int iter = 0; iter < kClampBinarySearchSteps; ++iter) {
            const double mid = 0.5 * (lo + hi);
            if (checkAllRows(mid)) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        validAlpha = lo;
        // Pull smoothed orientation slightly toward measured so it recovers gently after hitting limit
        smoothedOrientation_ = Quat::slerp(smoothedOrientation_, qMidMeasured, (1.0 - validAlpha) * 0.35);
    }

    result.clampRatio = static_cast<float>(validAlpha);

    // Emit final packed vertex buffer (25 rows x 2 vertices = 50 vertices)
    for (int r = 0; r < kMeshRows; ++r) {
        const float ny = 1.0f - 2.0f * (static_cast<float>(r) / static_cast<float>(kMeshStrips));
        const Quat qFinal = (validAlpha >= 0.999)
            ? rowCorrections[r]
            : Quat::slerp(Quat::identity(), rowCorrections[r], validAlpha);

        double uL = 0.0, vL = 0.0, uR = 1.0, vR = 0.0;
        projectRowCorners(qFinal, static_cast<double>(ny), tanHalfFovX, tanHalfFovY, scaleX, scaleY, uL, vL, uR, vR);

        const int base = r * 2 * kFloatsPerVertex;
        outVertexBuffer[base + 0] = -1.0f;
        outVertexBuffer[base + 1] = ny;
        outVertexBuffer[base + 2] = static_cast<float>(clampDouble(uL, kUvMinBound, kUvMaxBound));
        outVertexBuffer[base + 3] = static_cast<float>(clampDouble(vL, kUvMinBound, kUvMaxBound));

        outVertexBuffer[base + 4] = 1.0f;
        outVertexBuffer[base + 5] = ny;
        outVertexBuffer[base + 6] = static_cast<float>(clampDouble(uR, kUvMinBound, kUvMaxBound));
        outVertexBuffer[base + 7] = static_cast<float>(clampDouble(vR, kUvMinBound, kUvMaxBound));
    }

    return result;
}

} // namespace axiscam

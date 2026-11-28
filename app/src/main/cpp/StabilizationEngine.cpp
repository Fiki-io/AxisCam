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
    stage1Orientation_ = Quat::identity();
    smoothedOrientation_ = Quat::identity();
    lastFrameTsNs_ = 0;
    hasSmoothedInit_ = false;
    sustainedWx_ = 0.0;
    sustainedWy_ = 0.0;
    sustainedWz_ = 0.0;
    smoothedHorizonRollRad_ = 0.0;
    cachedHorizonRollDeg_ = 0.0f;
    hasCachedFrame_ = false;
    for (auto& q : cachedRowCorrections_) {
        q = Quat::identity();
    }
}

void StabilizationEngine::setMode(int mode) {
    std::lock_guard<std::mutex> lock(mutex_);
    const int clamped = std::max(kModeOff, std::min(kModeHorizon, mode));
    if (mode_ != clamped) {
        mode_ = clamped;
        hasSmoothedInit_ = false;
        hasCachedFrame_ = false;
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

            // Vector low-pass filter on angular velocity:
            // oscillatory hand-shake cancels to ~0, while deliberate panning builds magnitude.
            const double velAlpha = 1.0 - std::exp(-dtSec / kSustainedOmegaTauSec);
            sustainedWx_ += velAlpha * (cx - sustainedWx_);
            sustainedWy_ += velAlpha * (cy - sustainedWy_);
            sustainedWz_ += velAlpha * (cz - sustainedWz_);
        }
    }
    lastGyroTsNs_ = timestampNs;

    ring_[ringHead_] = {timestampNs, integratedOrientation_, cx, cy, cz};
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

Quat StabilizationEngine::sampleOrientationAt(int64_t timestampNs) const {
    if (ringCount_ == 0) {
        return Quat::identity();
    }

    const int latestIdx = (ringHead_ - 1 + kImuRingCapacity) % kImuRingCapacity;
    const int oldestIdx = (ringHead_ - ringCount_ + kImuRingCapacity) % kImuRingCapacity;

    if (timestampNs >= ring_[latestIdx].timestampNs) {
        return ring_[latestIdx].orientation;
    }
    if (timestampNs <= ring_[oldestIdx].timestampNs) {
        return ring_[oldestIdx].orientation;
    }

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
    const double t = (span > 0)
        ? clampDouble(static_cast<double>(timestampNs - a.timestampNs) / span, 0.0, 1.0)
        : 0.0;

    return Quat::slerp(a.orientation, b.orientation, t);
}

double StabilizationEngine::computeAdaptiveAlpha(double dtSec, double sustainedPanSpeed, double baseTauSec) const {
    const double panT = clampDouble(
        (sustainedPanSpeed - kPanVelocityKneeRadPerSec) /
        (kPanVelocityMaxRadPerSec - kPanVelocityKneeRadPerSec),
        0.0,
        1.0
    );
    // Smooth cubic ease: stays heavy during shakes/walking, loosens gradually on intentional pans
    const double smoothPan = panT * panT * (3.0 - 2.0 * panT);
    const double effectiveTau = baseTauSec * (1.0 - smoothPan) + kMinAdaptiveTauSec * smoothPan;
    return 1.0 - std::exp(-dtSec / std::max(0.02, effectiveTau));
}

void StabilizationEngine::updateFrameState(
    int64_t frameTimestampNs,
    int64_t exposureTimeNs,
    int64_t rollingShutterSkewNs,
    float fovPortraitHorizontalRad,
    bool isFrontCamera
) {
    std::lock_guard<std::mutex> lock(mutex_);

    // Update live horizon tilt indicator from gravity sensor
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
    smoothedHorizonRollRad_ = smoothedHorizonRollRad_ * 0.78 + currentHorizonRollRad * 0.22;
    cachedHorizonRollDeg_ = static_cast<float>(smoothedHorizonRollRad_ * kRadToDeg);

    if (mode_ == kModeOff || ringCount_ == 0) {
        hasCachedFrame_ = false;
        return;
    }

    // Ignore duplicate timestamps so gimbal never double-steps on the same sensor frame
    if (hasSmoothedInit_ && frameTimestampNs <= lastFrameTsNs_) {
        return;
    }

    double baseTau = kUltraBaseTauSec;
    double baseCrop = kCropUltra;
    bool enableRollingShutter = false;
    bool enableHorizonLock = false;

    switch (mode_) {
        case kModeStandard:
            baseTau = kStandardBaseTauSec;
            baseCrop = kCropStandard;
            break;
        case kModeUltra:
            baseTau = kUltraBaseTauSec;
            baseCrop = kCropUltra;
            enableRollingShutter = true;
            break;
        case kModeHorizon:
            baseTau = kHorizonBaseTauSec;
            baseCrop = kCropHorizon;
            enableRollingShutter = true;
            enableHorizonLock = true;
            break;
        default:
            break;
    }

    const int64_t safeExposureNs = (exposureTimeNs > 100000LL && exposureTimeNs < 100000000LL)
        ? exposureTimeNs
        : 10000000LL;
    const int64_t skewNs = (rollingShutterSkewNs > 1000000LL && rollingShutterSkewNs < 80000000LL)
        ? rollingShutterSkewNs
        : kDefaultRollingShutterNs;

    // SENSOR_TIMESTAMP marks start of exposure of row 0; add half exposure + half readout skew for mid-frame photon center
    const int64_t exposureHalfNs = safeExposureNs / 2;
    const int64_t midFrameTsNs = frameTimestampNs + exposureHalfNs + (skewNs / 2);
    const Quat qMidMeasured = sampleOrientationAt(midFrameTsNs);
    cachedMidMeasured_ = qMidMeasured;

    double dtSec = 1.0 / 30.0;
    if (lastFrameTsNs_ > 0 && frameTimestampNs > lastFrameTsNs_) {
        dtSec = clampDouble(static_cast<double>(frameTimestampNs - lastFrameTsNs_) * 1e-9, 0.008, 0.12);
    }
    lastFrameTsNs_ = frameTimestampNs;

    const double sustainedPanSpeed = std::sqrt(
        sustainedWx_ * sustainedWx_ +
        sustainedWy_ * sustainedWy_ +
        sustainedWz_ * sustainedWz_
    );

    if (!hasSmoothedInit_) {
        stage1Orientation_ = qMidMeasured;
        smoothedOrientation_ = qMidMeasured;
        hasSmoothedInit_ = true;
    } else {
        // 2nd-order cascaded slerp creates authentic weighted gimbal inertia (smooth start & heavy glide)
        const double alpha1 = computeAdaptiveAlpha(dtSec, sustainedPanSpeed, baseTau * 0.62);
        const double alpha2 = computeAdaptiveAlpha(dtSec, sustainedPanSpeed, baseTau);
        stage1Orientation_ = Quat::slerp(stage1Orientation_, qMidMeasured, alpha1);
        smoothedOrientation_ = Quat::slerp(smoothedOrientation_, stage1Orientation_, alpha2);

        // Soft angular cone ceiling: prevents gimbal wind-up when panning beyond crop margin
        // so stops feel heavy and clean without rubber-band snap or edge jitter
        const double tanHalfH = std::tan(0.5 * clampDouble(fovPortraitHorizontalRad, 0.12, 2.4));
        const double marginAngleRad = std::atan((1.0 - (1.0 / baseCrop)) * tanHalfH);
        const double maxConeRad = std::max(0.035, marginAngleRad * 1.12);

        const Quat qErr = Quat::multiply(qMidMeasured.conjugate(), smoothedOrientation_).normalized();
        const double errAngleRad = 2.0 * std::acos(clampDouble(std::fabs(qErr.w), 0.0, 1.0));
        if (errAngleRad > maxConeRad) {
            const double excessRatio = clampDouble((errAngleRad - maxConeRad) / errAngleRad, 0.0, 0.85);
            smoothedOrientation_ = Quat::slerp(smoothedOrientation_, qMidMeasured, excessRatio);
            stage1Orientation_ = Quat::slerp(stage1Orientation_, qMidMeasured, excessRatio * 0.75);
        }
    }

    const Quat qHorizonRoll = enableHorizonLock
        ? Quat::fromAxisAngle(0.0, 0.0, 1.0, -smoothedHorizonRollRad_ * horizonWeight)
        : Quat::identity();

    for (int r = 0; r < kMeshRows; ++r) {
        const double rowRatio = static_cast<double>(r) / static_cast<double>(kMeshStrips);
        Quat qRowMeasured = qMidMeasured;
        if (enableRollingShutter) {
            const int64_t rowTsNs = frameTimestampNs + exposureHalfNs +
                static_cast<int64_t>(rowRatio * static_cast<double>(skewNs));
            qRowMeasured = sampleOrientationAt(rowTsNs);
        }

        // Camera correction rotation: d_cam = qMeasured^-1 * qSmoothed * d_virt
        Quat qCorr = Quat::multiply(qRowMeasured.conjugate(), smoothedOrientation_).normalized();
        if (enableHorizonLock) {
            qCorr = Quat::multiply(qCorr, qHorizonRoll).normalized();
        }
        if (isFrontCamera) {
            qCorr = mirrorCorrectionForFrontCamera(qCorr);
        }
        cachedRowCorrections_[r] = qCorr;
    }

    hasCachedFrame_ = true;
}

FrameMeshResult StabilizationEngine::buildFrameMesh(
    float fovPortraitHorizontalRad,
    float fovPortraitVerticalRad,
    float sensorPortraitAspect,
    float outputAspect,
    float gpuZoomFactor,
    float* outVertexBuffer
) const {
    std::lock_guard<std::mutex> lock(mutex_);

    FrameMeshResult result{};
    result.horizonRollDeg = cachedHorizonRollDeg_;

    const float safeZoom = std::max(1.0f, gpuZoomFactor);
    const float safeSensorAspect = std::max(0.2f, sensorPortraitAspect);
    const float safeOutputAspect = std::max(0.2f, outputAspect);

    float baseCrop = kCropOff;
    switch (mode_) {
        case kModeStandard: baseCrop = kCropStandard; break;
        case kModeUltra:    baseCrop = kCropUltra; break;
        case kModeHorizon:  baseCrop = kCropHorizon; break;
        case kModeOff:
        default:            baseCrop = kCropOff; break;
    }

    double aspectScaleX = 1.0;
    double aspectScaleY = 1.0;
    if (safeSensorAspect > safeOutputAspect) {
        aspectScaleX = static_cast<double>(safeOutputAspect / safeSensorAspect);
    } else if (safeSensorAspect < safeOutputAspect) {
        aspectScaleY = static_cast<double>(safeSensorAspect / safeOutputAspect);
    }

    const double totalZoom = static_cast<double>(baseCrop) * static_cast<double>(safeZoom);
    const double scaleX = aspectScaleX / totalZoom;
    const double scaleY = aspectScaleY / totalZoom;
    result.effectiveCropScale = static_cast<float>(totalZoom);

    if (mode_ == kModeOff || !hasCachedFrame_) {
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

    const double tanHalfFovX = std::tan(0.5 * clampDouble(fovPortraitHorizontalRad, 0.05, 2.4));
    const double tanHalfFovY = std::tan(0.5 * clampDouble(fovPortraitVerticalRad, 0.05, 2.4));

    auto checkAllRows = [&](double alpha) -> bool {
        for (int r = 0; r < kMeshRows; ++r) {
            const double ny = 1.0 - 2.0 * (static_cast<double>(r) / static_cast<double>(kMeshStrips));
            const Quat qTest = (alpha >= 0.999)
                ? cachedRowCorrections_[r]
                : Quat::slerp(Quat::identity(), cachedRowCorrections_[r], alpha);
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
    }

    result.clampRatio = static_cast<float>(validAlpha);

    for (int r = 0; r < kMeshRows; ++r) {
        const float ny = 1.0f - 2.0f * (static_cast<float>(r) / static_cast<float>(kMeshStrips));
        const Quat qFinal = (validAlpha >= 0.999)
            ? cachedRowCorrections_[r]
            : Quat::slerp(Quat::identity(), cachedRowCorrections_[r], validAlpha);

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

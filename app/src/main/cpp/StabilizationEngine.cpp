#include "StabilizationEngine.h"

#include <algorithm>
#include <cmath>

namespace axiscam {

namespace {

constexpr double kRadToDeg = 57.29577951308232;

inline double clampDouble(double v, double lo, double hi) {
    return std::max(lo, std::min(hi, v));
}

bool projectGridPoint(
    const Quat& qCorr,
    double nx,
    double ny,
    double tanHalfFovX,
    double tanHalfFovY,
    double scaleX,
    double scaleY,
    double& outU,
    double& outV
) {
    const Vec3 ray = {
        nx * scaleX * tanHalfFovX,
        ny * scaleY * tanHalfFovY,
        -1.0
    };
    const Vec3 p = qCorr.rotate(ray);
    if (p.z >= -1e-4) {
        return false;
    }

    const double invZ = -1.0 / p.z;
    const double projNx = (p.x * invZ) / tanHalfFovX;
    const double projNy = (p.y * invZ) / tanHalfFovY;

    outU = 0.5 * (projNx + 1.0);
    outV = 0.5 * (projNy + 1.0);

    return (outU >= kUvMinBound && outU <= kUvMaxBound &&
            outV >= kUvMinBound && outV <= kUvMaxBound);
}

int resolveScanAxisMode(float texMatrixScanX, float texMatrixScanY) {
    // Determine which portrait grid axis maps to sensor buffer row 0 -> row H (v_tex: 0 -> 1)
    if (std::fabs(texMatrixScanX) >= std::fabs(texMatrixScanY)) {
        return (texMatrixScanX >= 0.0f) ? 0 : 1; // 0: col (left=0->right=1), 1: last-col (right=0->left=1)
    } else {
        return (texMatrixScanY <= 0.0f) ? 2 : 3; // 2: row (top=0->bottom=1), 3: last-row (bottom=0->top=1)
    }
}

int readoutSliceIndexForVertex(int col, int row, int scanAxisMode) {
    const int last = kMeshGridQuads;
    switch (scanAxisMode) {
        case 0:  return col;
        case 1:  return last - col;
        case 2:  return row;
        case 3:
        default: return last - row;
    }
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
    oisFilteredMeasured_ = Quat::identity();
    lastFrameTsNs_ = 0;
    hasSmoothedInit_ = false;
    sustainedWx_ = 0.0;
    sustainedWy_ = 0.0;
    sustainedWz_ = 0.0;
    smoothedHorizonRollRad_ = 0.0;
    cachedHorizonRollDeg_ = 0.0f;
    hasCachedFrame_ = false;
    for (auto& q : cachedReadoutCorrections_) {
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
            // oscillatory footsteps/hand-shake cancel to ~0, while deliberate panning builds magnitude.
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
    // Smooth cubic ease: stays heavy during footsteps/walking, loosens gradually on intentional pans
    const double smoothPan = panT * panT * (3.0 - 2.0 * panT);
    const double effectiveTau = baseTauSec * (1.0 - smoothPan) + kMinAdaptiveTauSec * smoothPan;
    return 1.0 - std::exp(-dtSec / std::max(0.02, effectiveTau));
}

void StabilizationEngine::updateFrameState(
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
    smoothedHorizonRollRad_ = smoothedHorizonRollRad_ * 0.80 + currentHorizonRollRad * 0.20;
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
        : 16000000LL;
    const int64_t skewNs = (rollingShutterSkewNs > 1000000LL && rollingShutterSkewNs < 80000000LL)
        ? rollingShutterSkewNs
        : kDefaultRollingShutterNs;

    // SENSOR_TIMESTAMP marks start of exposure of scanline 0; align to mid-frame photon center
    const int64_t exposureHalfNs = safeExposureNs / 2;
    const int64_t midFrameTsNs = frameTimestampNs + exposureHalfNs + (skewNs / 2);
    const Quat qRawMidMeasured = sampleOrientationAt(midFrameTsNs);

    double dtSec = 1.0 / 30.0;
    if (lastFrameTsNs_ > 0 && frameTimestampNs > lastFrameTsNs_) {
        dtSec = clampDouble(static_cast<double>(frameTimestampNs - lastFrameTsNs_) * 1e-9, 0.008, 0.12);
    }
    lastFrameTsNs_ = frameTimestampNs;

    // When hardware OIS is active, OIS optically stabilizes >11Hz micro-tremors during exposure.
    // Complementary pre-filtering prevents Gyro EIS from double-compensating those optical micro-shifts.
    Quat qEffectiveMeasured = qRawMidMeasured;
    if (!hasSmoothedInit_) {
        oisFilteredMeasured_ = qRawMidMeasured;
    } else if (hasOis) {
        const double preAlpha = 1.0 - std::exp(-dtSec / kOisPreFilterTauSec);
        oisFilteredMeasured_ = Quat::slerp(oisFilteredMeasured_, qRawMidMeasured, preAlpha);
        qEffectiveMeasured = oisFilteredMeasured_;
    } else {
        oisFilteredMeasured_ = qRawMidMeasured;
    }
    cachedMidMeasured_ = qEffectiveMeasured;

    const double sustainedPanSpeed = std::sqrt(
        sustainedWx_ * sustainedWx_ +
        sustainedWy_ * sustainedWy_ +
        sustainedWz_ * sustainedWz_
    );

    const double safeZoom = std::max(1.0, static_cast<double>(gpuZoomFactor));
    const double totalCrop = baseCrop * safeZoom;
    const double tanHalfH = std::tan(0.5 * clampDouble(fovPortraitHorizontalRad, 0.04, 2.4));
    const double tanHalfV = std::tan(0.5 * clampDouble(fovPortraitVerticalRad, 0.04, 2.4));

    if (!hasSmoothedInit_) {
        stage1Orientation_ = qEffectiveMeasured;
        smoothedOrientation_ = qEffectiveMeasured;
        hasSmoothedInit_ = true;
    } else {
        // Compute true available optical crop margin angle including active GPU zoom margin (critical at 5x zoom!)
        const double marginAngleRad = std::max(0.025, std::atan((1.0 - (1.0 / totalCrop)) * tanHalfH));

        // Measure current lag angle to progressively increase hydraulic follow-force near margin
        const Quat qPreErr = Quat::multiply(qEffectiveMeasured.conjugate(), smoothedOrientation_).normalized();
        const double preErrRad = 2.0 * std::acos(clampDouble(std::fabs(qPreErr.w), 0.0, 1.0));
        const double edgePressure = clampDouble(preErrRad / (marginAngleRad * 0.90), 0.0, 1.5);
        const double pressureCurve = edgePressure * edgePressure;
        const double effectiveBaseTau = baseTau / (1.0 + 3.0 * pressureCurve);

        const double alpha1 = computeAdaptiveAlpha(dtSec, sustainedPanSpeed, effectiveBaseTau * 0.62);
        const double alpha2 = computeAdaptiveAlpha(dtSec, sustainedPanSpeed, effectiveBaseTau);
        stage1Orientation_ = Quat::slerp(stage1Orientation_, qEffectiveMeasured, alpha1);
        smoothedOrientation_ = Quat::slerp(smoothedOrientation_, stage1Orientation_, alpha2);

        // Smooth C-infinity hyperbolic tangent ceiling
        const Quat qPostErr = Quat::multiply(qEffectiveMeasured.conjugate(), smoothedOrientation_).normalized();
        const double postErrRad = 2.0 * std::acos(clampDouble(std::fabs(qPostErr.w), 0.0, 1.0));
        const double softCeilingRad = marginAngleRad * 1.02;
        if (postErrRad > 1e-5) {
            const double targetErrRad = softCeilingRad * std::tanh(postErrRad / softCeilingRad);
            if (targetErrRad < postErrRad) {
                const double pullRatio = clampDouble(1.0 - (targetErrRad / postErrRad), 0.0, 0.45);
                smoothedOrientation_ = Quat::slerp(smoothedOrientation_, qEffectiveMeasured, pullRatio);
                stage1Orientation_ = Quat::slerp(stage1Orientation_, qEffectiveMeasured, pullRatio * 0.6);
            }
        }
    }

    const Quat qHorizonRoll = enableHorizonLock
        ? Quat::fromAxisAngle(0.0, 0.0, 1.0, -smoothedHorizonRollRad_ * horizonWeight)
        : Quat::identity();

    const int scanAxisMode = resolveScanAxisMode(texMatrixScanX, texMatrixScanY);
    cachedScanAxisMode_ = scanAxisMode;

    // Precompute exact 2D frame aspect scaling to validate the true 2D UV perimeter ONCE per frame
    const double safeSensorAspect = std::max(0.2, static_cast<double>(sensorPortraitAspect));
    const double safeOutputAspect = std::max(0.2, static_cast<double>(outputAspect));
    double aspectScaleX = 1.0;
    double aspectScaleY = 1.0;
    if (safeSensorAspect > safeOutputAspect) {
        aspectScaleX = safeOutputAspect / safeSensorAspect;
    } else if (safeSensorAspect < safeOutputAspect) {
        aspectScaleY = safeSensorAspect / safeOutputAspect;
    }
    const double scaleX = aspectScaleX / totalCrop;
    const double scaleY = aspectScaleY / totalCrop;

    // Build per-scanline rolling shutter offsets relative to mid-frame (scaled by safe strength)
    std::array<Quat, kMeshGridPoints> scanOffsets{};
    for (int s = 0; s < kMeshGridPoints; ++s) {
        if (enableRollingShutter) {
            const double scanRatio = static_cast<double>(s) / static_cast<double>(kMeshGridQuads);
            const double centeredRatio = (scanRatio - 0.5) * kRollingShutterStrength;
            const int64_t scanTsNs = midFrameTsNs + static_cast<int64_t>(centeredRatio * static_cast<double>(skewNs));
            const Quat qScan = sampleOrientationAt(scanTsNs);
            // Relative rolling-shutter delta from mid-frame: qScan^-1 * qRawMid
            scanOffsets[s] = Quat::multiply(qScan.conjugate(), qRawMidMeasured).normalized();
        } else {
            scanOffsets[s] = Quat::identity();
        }
    }

    auto buildCandidateCorrections = [&](const Quat& candidateSmoothed, std::array<Quat, kMeshGridPoints>& outCorr) {
        const Quat qBase = Quat::multiply(qEffectiveMeasured.conjugate(), candidateSmoothed).normalized();
        for (int s = 0; s < kMeshGridPoints; ++s) {
            Quat qCorr = Quat::multiply(scanOffsets[s], qBase).normalized();
            if (enableHorizonLock) {
                qCorr = Quat::multiply(qCorr, qHorizonRoll).normalized();
            }
            if (isFrontCamera) {
                qCorr = mirrorCorrectionForFrontCamera(qCorr);
            }
            outCorr[s] = qCorr;
        }
    };

    auto perimeterInside = [&](const std::array<Quat, kMeshGridPoints>& corr) -> bool {
        for (int r = 0; r < kMeshGridPoints; ++r) {
            const double ny = 1.0 - 2.0 * (static_cast<double>(r) / static_cast<double>(kMeshGridQuads));
            const int cStep = (r == 0 || r == kMeshGridQuads) ? 1 : kMeshGridQuads;
            for (int c = 0; c < kMeshGridPoints; c += cStep) {
                const double nx = -1.0 + 2.0 * (static_cast<double>(c) / static_cast<double>(kMeshGridQuads));
                const int sliceIdx = readoutSliceIndexForVertex(c, r, scanAxisMode);
                double u, v;
                if (!projectGridPoint(corr[sliceIdx], nx, ny, tanHalfH, tanHalfV, scaleX, scaleY, u, v)) {
                    return false;
                }
            }
        }
        return true;
    };

    // Enforce exact 2D UV perimeter boundary directly on smoothedOrientation_ ONCE per frame!
    // Prevents diagonal roll+pitch+yaw shakes from causing frame-to-frame validAlpha flickering/glitches.
    buildCandidateCorrections(smoothedOrientation_, cachedReadoutCorrections_);
    if (!perimeterInside(cachedReadoutCorrections_)) {
        double lo = 0.0;
        double hi = 1.0;
        std::array<Quat, kMeshGridPoints> testCorr{};
        for (int iter = 0; iter < kClampBinarySearchSteps; ++iter) {
            const double mid = 0.5 * (lo + hi);
            const Quat qCand = Quat::slerp(qEffectiveMeasured, smoothedOrientation_, mid);
            buildCandidateCorrections(qCand, testCorr);
            if (perimeterInside(testCorr)) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        smoothedOrientation_ = Quat::slerp(qEffectiveMeasured, smoothedOrientation_, lo);
        stage1Orientation_ = Quat::slerp(stage1Orientation_, smoothedOrientation_, 0.65);
        buildCandidateCorrections(smoothedOrientation_, cachedReadoutCorrections_);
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
        for (int r = 0; r < kMeshGridPoints; ++r) {
            const double ny = 1.0 - 2.0 * (static_cast<double>(r) / static_cast<double>(kMeshGridQuads));
            const float vRow = static_cast<float>(clampDouble(0.5 * (1.0 + ny * scaleY), kUvMinBound, kUvMaxBound));
            for (int c = 0; c < kMeshGridPoints; ++c) {
                const double nx = -1.0 + 2.0 * (static_cast<double>(c) / static_cast<double>(kMeshGridQuads));
                const float uCol = static_cast<float>(clampDouble(0.5 * (1.0 + nx * scaleX), kUvMinBound, kUvMaxBound));
                const int idx = (r * kMeshGridPoints + c) * kFloatsPerVertex;
                outVertexBuffer[idx + 0] = static_cast<float>(nx);
                outVertexBuffer[idx + 1] = static_cast<float>(ny);
                outVertexBuffer[idx + 2] = uCol;
                outVertexBuffer[idx + 3] = vRow;
            }
        }
        result.clampRatio = 1.0f;
        return result;
    }

    const double tanHalfFovX = std::tan(0.5 * clampDouble(fovPortraitHorizontalRad, 0.04, 2.4));
    const double tanHalfFovY = std::tan(0.5 * clampDouble(fovPortraitVerticalRad, 0.04, 2.4));

    auto checkPerimeter = [&](double alpha) -> bool {
        for (int r = 0; r < kMeshGridPoints; ++r) {
            const double ny = 1.0 - 2.0 * (static_cast<double>(r) / static_cast<double>(kMeshGridQuads));
            const int cStep = (r == 0 || r == kMeshGridQuads) ? 1 : kMeshGridQuads;
            for (int c = 0; c < kMeshGridPoints; c += cStep) {
                const double nx = -1.0 + 2.0 * (static_cast<double>(c) / static_cast<double>(kMeshGridQuads));
                const int sliceIdx = readoutSliceIndexForVertex(c, r, cachedScanAxisMode_);
                const Quat qTest = (alpha >= 0.999)
                    ? cachedReadoutCorrections_[sliceIdx]
                    : Quat::slerp(Quat::identity(), cachedReadoutCorrections_[sliceIdx], alpha);
                double u, v;
                if (!projectGridPoint(qTest, nx, ny, tanHalfFovX, tanHalfFovY, scaleX, scaleY, u, v)) {
                    return false;
                }
            }
        }
        return true;
    };

    double validAlpha = 1.0;
    if (!checkPerimeter(1.0)) {
        double lo = 0.0;
        double hi = 1.0;
        for (int iter = 0; iter < kClampBinarySearchSteps; ++iter) {
            const double mid = 0.5 * (lo + hi);
            if (checkPerimeter(mid)) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        validAlpha = lo;
    }

    result.clampRatio = static_cast<float>(validAlpha);

    std::array<Quat, kMeshGridPoints> scaledCorrections{};
    for (int s = 0; s < kMeshGridPoints; ++s) {
        scaledCorrections[s] = (validAlpha >= 0.999)
            ? cachedReadoutCorrections_[s]
            : Quat::slerp(Quat::identity(), cachedReadoutCorrections_[s], validAlpha);
    }

    for (int r = 0; r < kMeshGridPoints; ++r) {
        const double ny = 1.0 - 2.0 * (static_cast<double>(r) / static_cast<double>(kMeshGridQuads));
        for (int c = 0; c < kMeshGridPoints; ++c) {
            const double nx = -1.0 + 2.0 * (static_cast<double>(c) / static_cast<double>(kMeshGridQuads));
            const int sliceIdx = readoutSliceIndexForVertex(c, r, cachedScanAxisMode_);

            double u = 0.5, v = 0.5;
            projectGridPoint(scaledCorrections[sliceIdx], nx, ny, tanHalfFovX, tanHalfFovY, scaleX, scaleY, u, v);

            const int idx = (r * kMeshGridPoints + c) * kFloatsPerVertex;
            outVertexBuffer[idx + 0] = static_cast<float>(nx);
            outVertexBuffer[idx + 1] = static_cast<float>(ny);
            outVertexBuffer[idx + 2] = static_cast<float>(clampDouble(u, kUvMinBound, kUvMaxBound));
            outVertexBuffer[idx + 3] = static_cast<float>(clampDouble(v, kUvMinBound, kUvMaxBound));
        }
    }

    return result;
}

} // namespace axiscam

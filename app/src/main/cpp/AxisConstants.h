#ifndef AXISCAM_CONSTANTS_H
#define AXISCAM_CONSTANTS_H

#include <cstdint>

namespace axiscam {

constexpr int kImuRingCapacity = 1024;
constexpr int kMeshStrips = 24;
constexpr int kMeshRows = kMeshStrips + 1;
constexpr int kMeshVertices = kMeshRows * 2;
constexpr int kFloatsPerVertex = 4; // posX, posY, texU, texV
constexpr int kTotalMeshFloats = kMeshVertices * kFloatsPerVertex;

constexpr int kModeOff = 0;
constexpr int kModeStandard = 1;
constexpr int kModeUltra = 2;
constexpr int kModeHorizon = 3;

// Base stabilization crop factors (extra FOV margin reserved for heavy virtual gimbal)
constexpr float kCropOff = 1.00f;
constexpr float kCropStandard = 1.15f;
constexpr float kCropUltra = 1.30f;
constexpr float kCropHorizon = 1.34f;

// Verified Infinix X6879 rear camera default optical FOV (portrait-aligned rad, overridden dynamically)
constexpr double kDefaultFovWideRad = 1.1725443;   // 67.18184 deg
constexpr double kDefaultFovNarrowRad = 0.8851271; // 50.71405 deg

// Default rolling shutter readout estimate if HAL reports 0 (11 ms)
constexpr int64_t kDefaultRollingShutterNs = 11000000LL;

// Weighted 2nd-order virtual gimbal smoothing constants (heavy cinematic gimbal inertia)
constexpr double kStandardBaseTauSec = 0.58;
constexpr double kUltraBaseTauSec = 1.25;
constexpr double kHorizonBaseTauSec = 1.35;
constexpr double kMinAdaptiveTauSec = 0.16;

// Sustained-pan velocity detector (filters out high-frequency shake so gimbal stays heavy on steps/jitter)
constexpr double kSustainedOmegaTauSec = 0.28;
constexpr double kPanVelocityKneeRadPerSec = 0.45;
constexpr double kPanVelocityMaxRadPerSec = 1.85;

// Online gyroscope bias estimator thresholds
constexpr double kBiasQuietThresholdRadPerSec = 0.04;
constexpr double kBiasAlpha = 0.003;

// Horizon lock gravity smoothing
constexpr double kGravityAlpha = 0.05;
constexpr double kMinHorizonPlanarGravity = 2.5;
constexpr double kFullHorizonPlanarGravity = 6.5;

// Critically damped velvet spring zoom physics (in logarithmic zoom space: 2*sqrt(135) = 23.24)
constexpr double kZoomSpringStiffness = 135.0;
constexpr double kZoomSpringDamping = 23.4;
constexpr double kZoomSnapEpsilon = 0.0003;
constexpr double kMinStepDtSec = 0.001;
constexpr double kMaxStepDtSec = 0.050;

// Texture UV safety boundary to prevent edge bleeding or black borders
constexpr double kUvMinBound = 0.003;
constexpr double kUvMaxBound = 0.997;
constexpr int kClampBinarySearchSteps = 8;

} // namespace axiscam

#endif // AXISCAM_CONSTANTS_H

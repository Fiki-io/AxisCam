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

// Base stabilization crop factors (extra FOV margin reserved for 3D homography warp)
constexpr float kCropOff = 1.00f;
constexpr float kCropStandard = 1.13f;
constexpr float kCropUltra = 1.28f;
constexpr float kCropHorizon = 1.32f;

// Verified Infinix X6879 rear camera default optical FOV (portrait-aligned rad, overridden dynamically)
constexpr double kDefaultFovWideRad = 1.1725443;   // 67.18184 deg
constexpr double kDefaultFovNarrowRad = 0.8851271; // 50.71405 deg

// Default rolling shutter readout estimate if HAL reports 0 (12 ms)
constexpr int64_t kDefaultRollingShutterNs = 12000000LL;

// Adaptive virtual gimbal smoothing parameters
constexpr double kStandardBaseTauSec = 0.24;
constexpr double kUltraBaseTauSec = 0.42;
constexpr double kHorizonBaseTauSec = 0.46;
constexpr double kMinAdaptiveTauSec = 0.045;
constexpr double kPanVelocityKneeRadPerSec = 0.65;
constexpr double kPanVelocityMaxRadPerSec = 2.60;

// Online gyroscope bias estimator thresholds
constexpr double kBiasQuietThresholdRadPerSec = 0.045;
constexpr double kBiasAlpha = 0.004;

// Horizon lock gravity smoothing
constexpr double kGravityAlpha = 0.06;
constexpr double kMinHorizonPlanarGravity = 2.5;
constexpr double kFullHorizonPlanarGravity = 6.5;

// Spring zoom physics (in logarithmic zoom space)
constexpr double kZoomSpringStiffness = 190.0;
constexpr double kZoomSpringDamping = 26.0;
constexpr double kZoomSnapEpsilon = 0.0004;
constexpr double kMinStepDtSec = 0.001;
constexpr double kMaxStepDtSec = 0.050;

// Texture UV safety boundary to prevent edge bleeding or black borders
constexpr double kUvMinBound = 0.002;
constexpr double kUvMaxBound = 0.998;
constexpr int kClampBinarySearchSteps = 8;

} // namespace axiscam

#endif // AXISCAM_CONSTANTS_H

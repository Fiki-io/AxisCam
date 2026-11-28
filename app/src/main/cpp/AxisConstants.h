#ifndef AXISCAM_CONSTANTS_H
#define AXISCAM_CONSTANTS_H

#include <cstdint>

namespace axiscam {

constexpr int kImuRingCapacity = 1024;
constexpr int kMeshGridQuads = 12;
constexpr int kMeshGridPoints = kMeshGridQuads + 1; // 13x13 2D perspective mesh
constexpr int kMeshVertices = kMeshGridPoints * kMeshGridPoints; // 169 vertices
constexpr int kFloatsPerVertex = 4; // posX, posY, texU, texV
constexpr int kTotalMeshFloats = kMeshVertices * kFloatsPerVertex;

constexpr int kModeOff = 0;
constexpr int kModeStandard = 1;
constexpr int kModeUltra = 2;
constexpr int kModeHorizon = 3;

// Base stabilization crop factors (generous FOV margin prevents edge clamping on footsteps)
constexpr float kCropOff = 1.00f;
constexpr float kCropStandard = 1.18f;
constexpr float kCropUltra = 1.36f;
constexpr float kCropHorizon = 1.40f;

// Verified Infinix X6879 rear camera default optical FOV (portrait-aligned rad, overridden dynamically)
constexpr double kDefaultFovWideRad = 1.1725443;   // 67.18184 deg
constexpr double kDefaultFovNarrowRad = 0.8851271; // 50.71405 deg

// Default rolling shutter readout estimate if HAL reports 0 (11 ms)
constexpr int64_t kDefaultRollingShutterNs = 11000000LL;

// Weighted 2nd-order virtual gimbal smoothing constants (heavy hydraulic gimbal inertia)
constexpr double kStandardBaseTauSec = 0.65;
constexpr double kUltraBaseTauSec = 1.45;
constexpr double kHorizonBaseTauSec = 1.55;
constexpr double kMinAdaptiveTauSec = 0.22;

// Sustained-pan velocity detector (0.48s window rejects footstep shocks so gimbal stays heavy on impact)
constexpr double kSustainedOmegaTauSec = 0.48;
constexpr double kPanVelocityKneeRadPerSec = 0.75;
constexpr double kPanVelocityMaxRadPerSec = 2.20;

// Online gyroscope bias estimator thresholds (tightened for pre-calibrated TYPE_GYROSCOPE so 5x sway is never absorbed as bias)
constexpr double kBiasQuietThresholdRadPerSec = 0.008;
constexpr double kBiasAlpha = 0.0008;

// Rolling shutter readout bounds & strength (guards against HAL reporting full 33ms frame duration as skew)
constexpr int64_t kMaxSafeExposureNs = 33333333LL;
constexpr int64_t kMaxSafeRollingShutterNs = 16000000LL;
constexpr double kRollingShutterStrength = 0.75;
constexpr double kUpdateUvMinBound = 0.010;
constexpr double kUpdateUvMaxBound = 0.990;

// Horizon lock gravity smoothing
constexpr double kGravityAlpha = 0.05;
constexpr double kMinHorizonPlanarGravity = 2.5;
constexpr double kFullHorizonPlanarGravity = 6.5;

// Critically damped velvet spring zoom physics with slew-rate ceiling for glitch-free 1x..15x glides
constexpr double kZoomSpringStiffness = 95.0;
constexpr double kZoomSpringDamping = 19.6;
constexpr double kMaxZoomLogVelocity = 3.0;
constexpr double kZoomSnapEpsilon = 0.0003;
constexpr double kMinStepDtSec = 0.001;
constexpr double kMaxStepDtSec = 0.050;

// Texture UV safety boundary to prevent edge bleeding or black borders
constexpr double kUvMinBound = 0.003;
constexpr double kUvMaxBound = 0.997;
constexpr int kClampBinarySearchSteps = 8;

} // namespace axiscam

#endif // AXISCAM_CONSTANTS_H

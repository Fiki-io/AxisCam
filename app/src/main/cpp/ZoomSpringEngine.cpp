#include "ZoomSpringEngine.h"

#include <algorithm>
#include <cmath>

namespace axiscam {

ZoomSpringEngine::ZoomSpringEngine() = default;

void ZoomSpringEngine::configureRange(float minZoom, float maxZoom, float maxLosslessGpuZoom) {
    std::lock_guard<std::mutex> lock(mutex_);
    minZoom_ = std::max(0.5, static_cast<double>(minZoom));
    maxZoom_ = std::max(minZoom_, static_cast<double>(maxZoom));
    maxLosslessGpuZoom_ = std::max(1.0, std::min(maxZoom_, static_cast<double>(maxLosslessGpuZoom)));

    const double minLog = std::log(minZoom_);
    const double maxLog = std::log(maxZoom_);
    currentLogZoom_ = std::max(minLog, std::min(maxLog, currentLogZoom_));
    targetLogZoom_ = std::max(minLog, std::min(maxLog, targetLogZoom_));
    appliedHardwareZoom_ = std::max(minZoom_, std::min(maxZoom_, appliedHardwareZoom_));
}

void ZoomSpringEngine::setTargetZoom(float targetZoom, bool immediate) {
    std::lock_guard<std::mutex> lock(mutex_);
    const double clamped = std::max(minZoom_, std::min(maxZoom_, static_cast<double>(targetZoom)));
    targetLogZoom_ = std::log(clamped);
    if (immediate) {
        currentLogZoom_ = targetLogZoom_;
        velocityLogZoom_ = 0.0;
    }
}

void ZoomSpringEngine::setAppliedHardwareZoom(float appliedHwZoom) {
    std::lock_guard<std::mutex> lock(mutex_);
    appliedHardwareZoom_ = std::max(minZoom_, std::min(maxZoom_, static_cast<double>(appliedHwZoom)));
}

float ZoomSpringEngine::getTargetZoom() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return static_cast<float>(std::exp(targetLogZoom_));
}

ZoomStepResult ZoomSpringEngine::step(float dtSec) {
    std::lock_guard<std::mutex> lock(mutex_);

    const double dt = std::max(kMinStepDtSec, std::min(kMaxStepDtSec, static_cast<double>(dtSec)));

    // Semi-implicit Euler spring integration in logarithmic zoom space with cinema slew-rate cap
    const double displacement = currentLogZoom_ - targetLogZoom_;
    const double accel = -kZoomSpringStiffness * displacement - kZoomSpringDamping * velocityLogZoom_;
    velocityLogZoom_ += accel * dt;
    velocityLogZoom_ = std::max(-kMaxZoomLogVelocity, std::min(kMaxZoomLogVelocity, velocityLogZoom_));
    currentLogZoom_ += velocityLogZoom_ * dt;

    const double minLog = std::log(minZoom_);
    const double maxLog = std::log(maxZoom_);
    if (currentLogZoom_ < minLog) {
        currentLogZoom_ = minLog;
        velocityLogZoom_ = 0.0;
    } else if (currentLogZoom_ > maxLog) {
        currentLogZoom_ = maxLog;
        velocityLogZoom_ = 0.0;
    }

    bool settled = false;
    if (std::fabs(currentLogZoom_ - targetLogZoom_) < kZoomSnapEpsilon &&
        std::fabs(velocityLogZoom_) < kZoomSnapEpsilon) {
        currentLogZoom_ = targetLogZoom_;
        velocityLogZoom_ = 0.0;
        settled = true;
    }

    const double effectiveZoom = std::exp(currentLogZoom_);

    // Dual-stage seamless handover:
    // - [minZoom .. maxLosslessGpuZoom]: keep Camera2 at 1.0x and zoom purely in GPU shader
    // - Above maxLosslessGpuZoom: request Camera2 hardwareZoom = effectiveZoom / maxLosslessGpuZoom
    //   while GPU residual absorbs 100% of HAL pipeline latency without stalling.
    double requestedHwZoom = 1.0;
    if (effectiveZoom > maxLosslessGpuZoom_) {
        requestedHwZoom = std::max(1.0, std::min(maxZoom_, effectiveZoom / maxLosslessGpuZoom_));
    } else if (effectiveZoom < 1.0) {
        requestedHwZoom = std::max(minZoom_, effectiveZoom);
    }

    const double safeAppliedHw = std::max(1.0, appliedHardwareZoom_);
    double gpuZoom = (effectiveZoom >= 1.0) ? (effectiveZoom / safeAppliedHw) : 1.0;
    gpuZoom = std::max(1.0, std::min(16.0, gpuZoom));

    return {
        static_cast<float>(effectiveZoom),
        static_cast<float>(requestedHwZoom),
        static_cast<float>(gpuZoom),
        settled
    };
}

} // namespace axiscam

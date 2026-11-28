#ifndef AXISCAM_ZOOM_SPRING_ENGINE_H
#define AXISCAM_ZOOM_SPRING_ENGINE_H

#include "AxisConstants.h"

#include <mutex>

namespace axiscam {

struct ZoomStepResult {
    float effectiveZoom = 1.0f;
    float hardwareZoom = 1.0f;
    float gpuZoom = 1.0f;
    bool settled = true;
};

class ZoomSpringEngine {
public:
    ZoomSpringEngine();

    void configureRange(float minZoom, float maxZoom, float maxLosslessGpuZoom);
    void setTargetZoom(float targetZoom, bool immediate);
    void setAppliedHardwareZoom(float appliedHwZoom);
    ZoomStepResult step(float dtSec);
    float getTargetZoom() const;

private:
    mutable std::mutex mutex_;
    double minZoom_ = 1.0;
    double maxZoom_ = 15.0;
    double maxLosslessGpuZoom_ = 2.0;

    double currentLogZoom_ = 0.0;
    double targetLogZoom_ = 0.0;
    double velocityLogZoom_ = 0.0;
    double appliedHardwareZoom_ = 1.0;
};

} // namespace axiscam

#endif // AXISCAM_ZOOM_SPRING_ENGINE_H

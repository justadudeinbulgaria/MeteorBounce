#pragma once

#include "TungstenTypes.hpp"
#include "WorldMirror.hpp"
#include "DangerSnapshot.hpp"
#include "ComputeBackend.hpp"
#include "SceneSnapshot.hpp"
#include <cstdint>
#include <vector>

namespace frankenstein::tungsten {

struct MppiConfig {
    RolloutMode mode{RolloutMode::PLAYER};
    uint32_t numSamples{512};
    uint32_t horizonTicks{20};
    float lambda{6.0f};
    float yawNoiseDeg{12.0f};
    float pitchNoiseDeg{5.0f};
    float gcdStepDeg{0.15f};
    float minSafeY{-64.0f};
    bool allowGpu{true};
    bool lockYaw{false};
    bool allowJump{true};
    bool allowSprint{true};
};
static_assert(sizeof(MppiConfig) == 36, "MppiConfig must remain 36 bytes for FFM ABI");

struct MppiStepOutput {
    ControlInput optimalAction{};
    float minCost{0.0f};
    float meanCost{0.0f};
    float predictedDriftCm{0.0f};
    uint32_t exportedFanCount{0};
    uint32_t exportedHorizon{0};
    bool allUnsafe{false};
    bool usedBestFallback{false};
    bool usedMetal{false};
    bool reservedPad{false};
};
static_assert(sizeof(MppiStepOutput) == 36, "MppiStepOutput must remain 36 bytes for FFM ABI");

class TungstenMppiController {
public:
    TungstenMppiController() = default;

    void resetWarmStart() noexcept {
        nominalSeq_.clear();
    }

    void seedNominal(RolloutMode mode, const ControlInput* controls, uint32_t count) {
        lastMode_ = mode;
        if (controls == nullptr || count == 0u) {
            nominalSeq_.clear();
            return;
        }
        nominalSeq_.assign(controls, controls + count);
    }

    // Evaluates K physics rollouts (16 deterministic analytical anchors + K-16 temporally correlated
    // stochastic perturbations), verifies the weighted consensus trajectory against bimodal obstacle
    // splits (Review Focus #1), and optionally exports up to maxFanPaths (x, y, z, normCost) fans.
    int32_t step(
        TungstenComputeRouter& router,
        const WorldMirror& world,
        const DangerSnapshot& danger,
        const void* currentState,
        const float* refCorridorXYZ,
        int32_t refPointCount,
        const MppiConfig& cfg,
        MppiStepOutput& outStep,
        float* outFanXYZCost = nullptr,
        uint32_t maxFanPaths = 24,
        const SceneSnapshot* scene = nullptr
    );

private:
    RolloutMode lastMode_{RolloutMode::PLAYER};
    uint32_t rngState_{0x9E3779B9u};
    std::vector<ControlInput> nominalSeq_;
    std::vector<ControlInput> seqScratch_;
    std::vector<float> costScratch_;
    std::vector<uint8_t> termScratch_;
    std::vector<float> fanPosScratch_;
};

} // namespace frankenstein::tungsten

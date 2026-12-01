#pragma once

#include <vector>
#include <cstdint>
#include <algorithm>
#include <numeric>
#include <cmath>

namespace frankenstein {

struct PerformanceStats {
    // Frame timing metrics
    double currentFps = 0.0;
    double avgFps = 0.0;
    double onePercentLowFps = 0.0;
    double pointOnePercentLowFps = 0.0;
    double frameTimeMs = 0.0;
    double frameTimeJitterMs = 0.0;
    int32_t stutterCount = 0;

    // Network / Server metrics
    float currentTps = 20.0f;
    float avgTps = 20.0f;
    double currentPingMs = 0.0;
    double avgPingMs = 0.0;
    double pingJitterMs = 0.0;
};

class NativePerformanceHud {
public:
    static constexpr size_t DEFAULT_CAPACITY = 240;

    NativePerformanceHud(size_t capacity = DEFAULT_CAPACITY)
        : m_capacity(capacity),
          m_frameTimes(capacity, 16.6667f), // default 60 FPS frame time
          m_frameWriteIndex(0),
          m_frameCount(0),
          m_tpsHistory(capacity, 20.0f),
          m_pingHistory(capacity, 30.0f),
          m_netWriteIndex(0),
          m_netCount(0),
          m_stutterCount(0) {}

    void pushFrameSample(double deltaMs) {
        if (deltaMs <= 0.001) deltaMs = 0.001;
        float dtFloat = static_cast<float>(deltaMs);

        m_frameTimes[m_frameWriteIndex] = dtFloat;
        m_frameWriteIndex = (m_frameWriteIndex + 1) % m_capacity;
        if (m_frameCount < m_capacity) m_frameCount++;

        // Stutter detection: frame time > 33.3ms (below 30 FPS spike) or > 2x average
        if (m_frameCount > 10) {
            float avg = getAvgFrameTime();
            if (dtFloat > std::max(33.33f, avg * 2.0f)) {
                m_stutterCount++;
            }
        }
    }

    void pushNetworkSample(float tps, double pingMs) {
        tps = std::clamp(tps, 0.0f, 20.0f);
        if (pingMs < 0.0) pingMs = 0.0;

        m_tpsHistory[m_netWriteIndex] = tps;
        m_pingHistory[m_netWriteIndex] = static_cast<float>(pingMs);
        m_netWriteIndex = (m_netWriteIndex + 1) % m_capacity;
        if (m_netCount < m_capacity) m_netCount++;
    }

    float getLatestFrameTime() const {
        if (m_frameCount == 0) return 16.6667f;
        size_t idx = (m_frameWriteIndex + m_capacity - 1) % m_capacity;
        return m_frameTimes[idx];
    }

    float getAvgFrameTime() const {
        if (m_frameCount == 0) return 16.6667f;
        double sum = 0.0;
        for (size_t i = 0; i < m_frameCount; ++i) {
            sum += m_frameTimes[i];
        }
        return static_cast<float>(sum / m_frameCount);
    }

    void getFrameStats(double& outCurrentFps, double& outAvgFps, double& out1PercentLow, double& out01PercentLow, double& outJitterMs, int32_t& outStutters) const {
        // No data yet: report zeros rather than plausible-looking numbers
        if (m_frameCount == 0) {
            outCurrentFps = 0.0;
            outAvgFps = 0.0;
            out1PercentLow = 0.0;
            out01PercentLow = 0.0;
            outJitterMs = 0.0;
            outStutters = 0;
            return;
        }

        float latest = getLatestFrameTime();
        outCurrentFps = (latest > 0.0001f) ? (1000.0 / latest) : 1000.0;

        float avgDt = getAvgFrameTime();
        outAvgFps = (avgDt > 0.0001f) ? (1000.0 / avgDt) : 1000.0;
        outStutters = m_stutterCount;

        // Calculate variance / jitter
        double varSum = 0.0;
        std::vector<float> sortedDts(m_frameCount);
        for (size_t i = 0; i < m_frameCount; ++i) {
            float dt = m_frameTimes[i];
            sortedDts[i] = dt;
            double diff = dt - avgDt;
            varSum += diff * diff;
        }
        outJitterMs = std::sqrt(varSum / m_frameCount);

        // Calculate 1% and 0.1% lows by sorting frame times ascending (slowest at end)
        std::sort(sortedDts.begin(), sortedDts.end());

        // Percentile index rounded up so the slowest frames are included: with 100 frames the slowest
        // 1% is the single worst frame. Same convention as the Kotlin fallback (FallbackPerformanceStats).
        size_t idx1Pct = static_cast<size_t>(std::ceil((m_frameCount - 1) * 0.99));
        if (idx1Pct >= m_frameCount) idx1Pct = m_frameCount - 1;
        float dt1Pct = sortedDts[idx1Pct];
        out1PercentLow = (dt1Pct > 0.0001f) ? (1000.0 / dt1Pct) : outCurrentFps;

        // 0.1% slowest frames index
        size_t idx01Pct = static_cast<size_t>(std::ceil((m_frameCount - 1) * 0.999));
        if (idx01Pct >= m_frameCount) idx01Pct = m_frameCount - 1;
        float dt01Pct = sortedDts[idx01Pct];
        out01PercentLow = (dt01Pct > 0.0001f) ? (1000.0 / dt01Pct) : out1PercentLow;
    }

    void getNetworkStats(float& outCurrentTps, float& outAvgTps, double& outCurrentPing, double& outAvgPing, double& outPingJitter) const {
        if (m_netCount == 0) {
            outCurrentTps = 0.0f;
            outAvgTps = 0.0f;
            outCurrentPing = 0.0;
            outAvgPing = 0.0;
            outPingJitter = 0.0;
            return;
        }

        size_t latestIdx = (m_netWriteIndex + m_capacity - 1) % m_capacity;
        outCurrentTps = m_tpsHistory[latestIdx];
        outCurrentPing = m_pingHistory[latestIdx];

        double sumTps = 0.0;
        double sumPing = 0.0;
        for (size_t i = 0; i < m_netCount; ++i) {
            sumTps += m_tpsHistory[i];
            sumPing += m_pingHistory[i];
        }

        outAvgTps = static_cast<float>(sumTps / m_netCount);
        outAvgPing = sumPing / m_netCount;

        double pingVarSum = 0.0;
        for (size_t i = 0; i < m_netCount; ++i) {
            double diff = m_pingHistory[i] - outAvgPing;
            pingVarSum += diff * diff;
        }
        outPingJitter = std::sqrt(pingVarSum / m_netCount);
    }

    void sampleFrametimeSparkline(float* outSamples, int32_t count) const {
        if (!outSamples || count <= 0) return;
        if (m_frameCount == 0) {
            std::fill(outSamples, outSamples + count, 0.0f);
            return;
        }

        for (int32_t i = 0; i < count; ++i) {
            float progress = count > 1 ? static_cast<float>(i) / static_cast<float>(count - 1) : 0.0f;
            size_t sampleOffset = static_cast<size_t>(progress * (m_frameCount - 1));
            size_t ringIndex;
            if (m_frameCount < m_capacity) {
                ringIndex = sampleOffset;
            } else {
                ringIndex = (m_frameWriteIndex + sampleOffset) % m_capacity;
            }
            outSamples[i] = m_frameTimes[ringIndex];
        }
    }

    void sampleTpsSparkline(float* outSamples, int32_t count) const {
        if (!outSamples || count <= 0) return;
        if (m_netCount == 0) {
            std::fill(outSamples, outSamples + count, 20.0f);
            return;
        }

        for (int32_t i = 0; i < count; ++i) {
            float progress = count > 1 ? static_cast<float>(i) / static_cast<float>(count - 1) : 0.0f;
            size_t sampleOffset = static_cast<size_t>(progress * (m_netCount - 1));
            size_t ringIndex;
            if (m_netCount < m_capacity) {
                ringIndex = sampleOffset;
            } else {
                ringIndex = (m_netWriteIndex + sampleOffset) % m_capacity;
            }
            outSamples[i] = m_tpsHistory[ringIndex];
        }
    }

private:
    size_t m_capacity;
    std::vector<float> m_frameTimes;
    size_t m_frameWriteIndex;
    size_t m_frameCount;

    std::vector<float> m_tpsHistory;
    std::vector<float> m_pingHistory;
    size_t m_netWriteIndex;
    size_t m_netCount;

    int32_t m_stutterCount;
};

} // namespace frankenstein

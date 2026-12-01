#pragma once

#include <vector>
#include <deque>
#include <cstdint>
#include <algorithm>
#include <numeric>
#include <cmath>
#include <string>
#include "imgui.h"

namespace frankenstein {

struct MemorySample {
    double usedMb = 0.0;
    double maxMb = 0.0;
    double freeMb = 0.0;
    double allocRateMbPerSec = 0.0;
    bool isGcEvent = false;
    double timestamp = 0.0;
};

class NativeMemoryHud {
public:
    static constexpr size_t DEFAULT_CAPACITY = 180;

    NativeMemoryHud(size_t capacity = DEFAULT_CAPACITY)
        : m_capacity(capacity),
          m_samples(capacity, 0.0f),
          m_writeIndex(0),
          m_count(0),
          m_lastUsedMb(0.0),
          m_emaUsedMb(0.0),
          m_lastAllocRateMb(0.0),
          m_gcCount(0),
          m_minObservedMb(0.0),
          m_maxObservedMb(0.0),
          m_currentMaxMb(0.0),
          m_currentPercent(0.0) {}

    void pushSample(double usedBytes, double maxBytes, double freeBytes, double deltaTime) {
        (void)freeBytes;
        double usedMb = usedBytes / (1024.0 * 1024.0);
        double maxMb = maxBytes / (1024.0 * 1024.0);

        m_currentMaxMb = maxMb;
        m_currentPercent = (maxMb > 0.0) ? (usedMb / maxMb * 100.0) : 0.0;

        double allocRate = 0.0;
        if (m_count > 0 && deltaTime > 0.0001) {
            double deltaMem = usedMb - m_lastUsedMb;
            if (deltaMem < -5.0) { // Significant drop = GC collection event
                m_gcCount++;
            } else if (deltaMem > 0.0) {
                allocRate = deltaMem / deltaTime;
            }
        }

        m_lastAllocRateMb = (m_lastAllocRateMb * 0.7) + (allocRate * 0.3); // Smoothed rate
        m_lastUsedMb = usedMb;

        // Exponential moving average
        if (m_count == 0) {
            m_emaUsedMb = usedMb;
            m_minObservedMb = usedMb;
            m_maxObservedMb = usedMb;
        } else {
            constexpr double alpha = 0.05;
            m_emaUsedMb = (alpha * usedMb) + ((1.0 - alpha) * m_emaUsedMb);
        }

        // Store sample in circular buffer
        m_samples[m_writeIndex] = static_cast<float>(usedMb);
        m_writeIndex = (m_writeIndex + 1) % m_capacity;
        if (m_count < m_capacity) {
            m_count++;
        }

        // Update min and max over active samples
        float minVal = 1e9f;
        float maxVal = 0.0f;
        for (size_t i = 0; i < m_count; ++i) {
            float val = m_samples[i];
            if (val < minVal) minVal = val;
            if (val > maxVal) maxVal = val;
        }
        m_minObservedMb = static_cast<double>(minVal);
        m_maxObservedMb = static_cast<double>(maxVal);
    }

    void getOrderedSamples(float* outBuffer, size_t count) const {
        if (!outBuffer || count == 0) return;
        size_t available = m_count;
        if (available == 0) {
            for (size_t i = 0; i < count; ++i) outBuffer[i] = 0.0f;
            return;
        }

        for (size_t i = 0; i < count; ++i) {
            double ratio = static_cast<double>(i) / std::max<size_t>(1, count - 1);
            size_t sampleIdx = static_cast<size_t>(ratio * (available - 1));
            // Read chronologically from oldest to newest
            size_t actualIdx;
            if (available < m_capacity) {
                actualIdx = sampleIdx;
            } else {
                actualIdx = (m_writeIndex + sampleIdx) % m_capacity;
            }
            outBuffer[i] = m_samples[actualIdx];
        }
    }

    void getStats(
        double* outUsedMb,
        double* outMaxMb,
        double* outPercent,
        double* outAllocRateMb,
        double* outMinMb,
        double* outMaxObservedMb,
        double* outAvgMb,
        int32_t* outGcCount
    ) const {
        if (outUsedMb) *outUsedMb = m_lastUsedMb;
        if (outMaxMb) *outMaxMb = m_currentMaxMb;
        if (outPercent) *outPercent = m_currentPercent;
        if (outAllocRateMb) *outAllocRateMb = m_lastAllocRateMb;
        if (outMinMb) *outMinMb = m_minObservedMb;
        if (outMaxObservedMb) *outMaxObservedMb = m_maxObservedMb;
        if (outAvgMb) *outAvgMb = m_emaUsedMb;
        if (outGcCount) *outGcCount = m_gcCount;
    }

    /**
     * Immediate-mode Dear ImGui rendering routine.
     * Builds standard ImGui draw lists for the HUD widget.
     */
    void renderImGui(
        float x, float y,
        float width, float height,
        bool showGraph,
        bool showStats,
        bool showGcEvents
    ) {
        ImGui::SetNextWindowPos(ImVec2(x, y), ImGuiCond_Always);
        ImGui::SetNextWindowSize(ImVec2(width, height), ImGuiCond_Always);

        ImGuiWindowFlags flags = ImGuiWindowFlags_NoDecoration |
                                 ImGuiWindowFlags_NoSavedSettings |
                                 ImGuiWindowFlags_NoFocusOnAppearing |
                                 ImGuiWindowFlags_NoNav;

        // Modern translucent dark glass aesthetic matching MeteorBounce & Lambda
        ImGui::PushStyleColor(ImGuiCol_WindowBg, ImVec4(0.07f, 0.08f, 0.11f, 0.88f));
        ImGui::PushStyleColor(ImGuiCol_Border, ImVec4(0.20f, 0.22f, 0.32f, 0.90f));
        ImGui::PushStyleVar(ImGuiStyleVar_WindowRounding, 6.0f);
        ImGui::PushStyleVar(ImGuiStyleVar_WindowBorderSize, 1.0f);
        ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(8.0f, 6.0f));

        if (ImGui::Begin("##NativeConsumedMemoryHUD", nullptr, flags)) {
            // Header text
            ImVec4 headerColor;
            if (m_currentPercent > 85.0) {
                headerColor = ImVec4(0.94f, 0.27f, 0.27f, 1.0f); // Alert Red
            } else if (m_currentPercent > 65.0) {
                headerColor = ImVec4(0.96f, 0.62f, 0.04f, 1.0f); // Warning Amber
            } else {
                headerColor = ImVec4(0.06f, 0.73f, 0.51f, 1.0f); // Smooth Emerald
            }

            ImGui::TextColored(ImVec4(0.70f, 0.75f, 0.85f, 1.0f), "RAM:");
            ImGui::SameLine();
            ImGui::TextColored(headerColor, "%.0f MB", m_lastUsedMb);
            ImGui::SameLine();
            ImGui::TextColored(ImVec4(0.45f, 0.48f, 0.55f, 1.0f), "/ %.0f MB (%.1f%%)", m_currentMaxMb, m_currentPercent);

            if (showGraph && m_count > 1) {
                // Sparkline graph
                std::vector<float> graphData(64);
                getOrderedSamples(graphData.data(), graphData.size());

                float scaleMin = static_cast<float>(std::max(0.0, m_minObservedMb * 0.9));
                float scaleMax = static_cast<float>(std::max(m_maxObservedMb * 1.05, m_minObservedMb + 10.0));

                char overlay[32];
                snprintf(overlay, sizeof(overlay), "%.0f MB", m_lastUsedMb);

                ImGui::PushStyleColor(ImGuiCol_PlotLines, headerColor);
                ImGui::PushStyleColor(ImGuiCol_PlotLinesHovered, ImVec4(1.0f, 1.0f, 1.0f, 1.0f));
                ImGui::PushStyleColor(ImGuiCol_FrameBg, ImVec4(0.04f, 0.05f, 0.07f, 0.60f));

                float graphHeight = height - (showStats ? 46.0f : 28.0f);
                if (graphHeight < 16.0f) graphHeight = 16.0f;

                ImGui::PlotLines("##MemoryPlot", graphData.data(), static_cast<int>(graphData.size()),
                                 0, overlay, scaleMin, scaleMax,
                                 ImVec2(width - 16.0f, graphHeight));

                ImGui::PopStyleColor(3);
            }

            if (showStats) {
                ImGui::TextColored(ImVec4(0.55f, 0.58f, 0.65f, 1.0f),
                                   "Alloc: +%.1f MB/s | Avg: %.0f MB%s%d",
                                   m_lastAllocRateMb, m_emaUsedMb,
                                   showGcEvents ? " | GCs: " : "",
                                   showGcEvents ? m_gcCount : 0);
            }
        }
        ImGui::End();

        ImGui::PopStyleVar(3);
        ImGui::PopStyleColor(2);
    }

    /**
     * Generates lightweight quad and line primitives for direct zero-overhead rendering
     * without needing a raw external OpenGL shader pass.
     * Primitives:
     * 1.0f: RECT_FILLED [1, x1, y1, x2, y2, r, g, b, a]
     * 2.0f: RECT_OUTLINE [2, x1, y1, x2, y2, r, g, b, a]
     * 3.0f: LINE_SEGMENT [3, x1, y1, x2, y2, r, g, b, a]
     */
    int32_t generatePrimitives(
        float x, float y,
        float width, float height,
        float* outBuffer,
        int32_t maxFloats
    ) const {
        if (!outBuffer || maxFloats < 64) return 0;
        int32_t written = 0;

        auto emit = [&](float type, float x1, float y1, float x2, float y2, float r, float g, float b, float a) {
            if (written + 9 <= maxFloats) {
                outBuffer[written++] = type;
                outBuffer[written++] = x1;
                outBuffer[written++] = y1;
                outBuffer[written++] = x2;
                outBuffer[written++] = y2;
                outBuffer[written++] = r;
                outBuffer[written++] = g;
                outBuffer[written++] = b;
                outBuffer[written++] = a;
            }
        };

        // 1. Background box (dark translucent card)
        emit(1.0f, x, y, x + width, y + height, 0.07f, 0.08f, 0.11f, 0.88f);

        // 2. Outline border
        emit(2.0f, x, y, x + width, y + height, 0.20f, 0.22f, 0.32f, 0.90f);

        // 3. Progress bar background
        float barY = y + 18.0f;
        float barH = 4.0f;
        float barW = width - 16.0f;
        emit(1.0f, x + 8.0f, barY, x + 8.0f + barW, barY + barH, 0.12f, 0.14f, 0.18f, 1.0f);

        // 4. Progress bar fill
        float fillRatio = std::clamp(static_cast<float>(m_currentPercent / 100.0), 0.0f, 1.0f);
        float fillW = barW * fillRatio;
        float pr = 0.06f, pg = 0.73f, pb = 0.51f; // Emerald
        if (m_currentPercent > 85.0) {
            pr = 0.94f; pg = 0.27f; pb = 0.27f; // Red
        } else if (m_currentPercent > 65.0) {
            pr = 0.96f; pg = 0.62f; pb = 0.04f; // Amber
        }
        if (fillW > 0.5f) {
            emit(1.0f, x + 8.0f, barY, x + 8.0f + fillW, barY + barH, pr, pg, pb, 1.0f);
        }

        // 5. Sparkline Graph
        float graphX = x + 8.0f;
        float graphY = barY + barH + 6.0f;
        float graphW = width - 16.0f;
        float graphH = height - (graphY - y) - 13.0f;

        if (graphH > 8.0f && m_count > 1) {
            // Graph background
            emit(1.0f, graphX, graphY, graphX + graphW, graphY + graphH, 0.04f, 0.05f, 0.07f, 0.60f);

            // Compute samples
            constexpr size_t STEPS = 48;
            std::vector<float> samples(STEPS);
            getOrderedSamples(samples.data(), STEPS);

            float minV = static_cast<float>(std::max(0.0, m_minObservedMb * 0.9));
            float maxV = static_cast<float>(std::max(m_maxObservedMb * 1.05, m_minObservedMb + 10.0));
            float rangeV = std::max(1.0f, maxV - minV);

            float prevPx = graphX;
            float prevPy = graphY + graphH - ((samples[0] - minV) / rangeV * graphH);

            for (size_t i = 1; i < STEPS; ++i) {
                float currPx = graphX + (static_cast<float>(i) / (STEPS - 1)) * graphW;
                float currPy = graphY + graphH - ((samples[i] - minV) / rangeV * graphH);
                currPy = std::clamp(currPy, graphY, graphY + graphH);

                // Line segment
                emit(3.0f, prevPx, prevPy, currPx, currPy, pr, pg, pb, 0.95f);

                // Vertical area gradient beneath the line
                emit(1.0f, prevPx, prevPy, currPx, graphY + graphH, pr, pg, pb, 0.15f);

                prevPx = currPx;
                prevPy = currPy;
            }
        }

        return written / 9; // Number of primitives
    }

private:
    size_t m_capacity;
    std::vector<float> m_samples;
    size_t m_writeIndex;
    size_t m_count;

    double m_lastUsedMb;
    double m_emaUsedMb;
    double m_lastAllocRateMb;
    int32_t m_gcCount;

    double m_minObservedMb;
    double m_maxObservedMb;
    double m_currentMaxMb;
    double m_currentPercent;
};

} // namespace frankenstein

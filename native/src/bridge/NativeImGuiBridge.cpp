#include "bridge/NativeImGuiBridge.hpp"
#include "imgui_hud/NativeMemoryHud.hpp"
#include "imgui_hud/NativePerformanceHud.hpp"
#include "imgui.h"
#include <mutex>
#include <vector>
#include <cstring>

static ImGuiContext* g_imguiContext = nullptr;
static frankenstein::NativeMemoryHud g_memoryHud(240); // 240 samples capacity
static frankenstein::NativePerformanceHud g_perfHud(240); // 240 samples capacity
static std::mutex g_hudMutex;
static int32_t g_dispWidth = 1920;
static int32_t g_dispHeight = 1080;
static bool g_frameActive = false;

// Caller must hold g_hudMutex (std::mutex is not recursive)
static void imgui_init_locked(int32_t displayWidth, int32_t displayHeight) {
    if (!g_imguiContext) {
        g_imguiContext = ImGui::CreateContext();
        ImGui::SetCurrentContext(g_imguiContext);

        ImGuiIO& io = ImGui::GetIO();
        io.DisplaySize = ImVec2(static_cast<float>(displayWidth), static_cast<float>(displayHeight));
        io.DeltaTime = 1.0f / 60.0f;
        io.IniFilename = nullptr; // In-memory only

        // Build default font atlas so ImGui can measure text
        unsigned char* pixels;
        int width, height;
        io.Fonts->GetTexDataAsRGBA32(&pixels, &width, &height);

        g_dispWidth = displayWidth;
        g_dispHeight = displayHeight;
    }
}

extern "C" {

void native_imgui_init(int32_t displayWidth, int32_t displayHeight) {
    std::lock_guard<std::mutex> lock(g_hudMutex);
    imgui_init_locked(displayWidth, displayHeight);
}

void native_imgui_shutdown(void) {
    std::lock_guard<std::mutex> lock(g_hudMutex);
    if (g_imguiContext) {
        if (g_frameActive) {
            ImGui::EndFrame();
            g_frameActive = false;
        }
        ImGui::DestroyContext(g_imguiContext);
        g_imguiContext = nullptr;
    }
}

void native_imgui_resize(int32_t displayWidth, int32_t displayHeight) {
    std::lock_guard<std::mutex> lock(g_hudMutex);
    g_dispWidth = displayWidth;
    g_dispHeight = displayHeight;
    if (g_imguiContext) {
        ImGui::SetCurrentContext(g_imguiContext);
        ImGuiIO& io = ImGui::GetIO();
        io.DisplaySize = ImVec2(static_cast<float>(displayWidth), static_cast<float>(displayHeight));
    }
}

void native_imgui_push_memory_sample(
    double usedBytes,
    double maxBytes,
    double freeBytes,
    double deltaTime
) {
    std::lock_guard<std::mutex> lock(g_hudMutex);
    g_memoryHud.pushSample(usedBytes, maxBytes, freeBytes, deltaTime);
}

void native_imgui_get_memory_stats(
    double* outUsedMb,
    double* outMaxMb,
    double* outPercent,
    double* outAllocRateMb,
    double* outMinMb,
    double* outMaxObservedMb,
    double* outAvgMb,
    int32_t* outGcCount,
    float* outSamples,
    int32_t sampleCount
) {
    std::lock_guard<std::mutex> lock(g_hudMutex);
    g_memoryHud.getStats(
        outUsedMb, outMaxMb, outPercent, outAllocRateMb,
        outMinMb, outMaxObservedMb, outAvgMb, outGcCount
    );
    if (outSamples && sampleCount > 0) {
        g_memoryHud.getOrderedSamples(outSamples, static_cast<size_t>(sampleCount));
    }
}

void native_imgui_render_memory_hud(
    float x, float y,
    float width, float height,
    int32_t showGraph,
    int32_t showStats,
    int32_t showGcEvents
) {
    std::lock_guard<std::mutex> lock(g_hudMutex);
    if (!g_imguiContext) {
        imgui_init_locked(g_dispWidth, g_dispHeight);
    }

    ImGui::SetCurrentContext(g_imguiContext);

    // If frame not started, start a new frame
    if (!g_frameActive) {
        ImGuiIO& io = ImGui::GetIO();
        io.DisplaySize = ImVec2(static_cast<float>(g_dispWidth), static_cast<float>(g_dispHeight));
        ImGui::NewFrame();
        g_frameActive = true;
    }

    g_memoryHud.renderImGui(x, y, width, height, showGraph != 0, showStats != 0, showGcEvents != 0);

    // Finish frame rendering to generate ImDrawData
    ImGui::Render();
    g_frameActive = false;
}

int32_t native_imgui_get_draw_data(
    float* outVertices,
    int32_t maxVertices,
    uint32_t* outIndices,
    int32_t maxIndices,
    int32_t* outVertexCount,
    int32_t* outIndexCount
) {
    std::lock_guard<std::mutex> lock(g_hudMutex);
    if (!g_imguiContext) return 0;

    ImDrawData* drawData = ImGui::GetDrawData();
    if (!drawData || !drawData->Valid) return 0;

    int32_t vertOffset = 0;
    int32_t idxOffset = 0;
    int32_t totalCmds = 0;

    for (int n = 0; n < drawData->CmdListsCount; n++) {
        const ImDrawList* cmdList = drawData->CmdLists[n];

        // Copy vertices: [x, y, u, v, r, g, b, a]
        for (int v = 0; v < cmdList->VtxBuffer.Size; ++v) {
            if (vertOffset + 8 > maxVertices) break;
            const ImDrawVert& vert = cmdList->VtxBuffer[v];
            outVertices[vertOffset++] = vert.pos.x;
            outVertices[vertOffset++] = vert.pos.y;
            outVertices[vertOffset++] = vert.uv.x;
            outVertices[vertOffset++] = vert.uv.y;

            // Unpack 32-bit RGBA color
            float r = static_cast<float>((vert.col >> 0) & 0xFF) / 255.0f;
            float g = static_cast<float>((vert.col >> 8) & 0xFF) / 255.0f;
            float b = static_cast<float>((vert.col >> 16) & 0xFF) / 255.0f;
            float a = static_cast<float>((vert.col >> 24) & 0xFF) / 255.0f;

            outVertices[vertOffset++] = r;
            outVertices[vertOffset++] = g;
            outVertices[vertOffset++] = b;
            outVertices[vertOffset++] = a;
        }

        // Copy indices
        for (int i = 0; i < cmdList->IdxBuffer.Size; ++i) {
            if (idxOffset >= maxIndices) break;
            outIndices[idxOffset++] = static_cast<uint32_t>(cmdList->IdxBuffer[i]);
        }

        totalCmds += cmdList->CmdBuffer.Size;
    }

    if (outVertexCount) *outVertexCount = vertOffset / 8;
    if (outIndexCount) *outIndexCount = idxOffset;

    return totalCmds;
}

int32_t native_imgui_generate_memory_primitives(
    float x, float y,
    float width, float height,
    float* outBuffer,
    int32_t maxFloats
) {
    std::lock_guard<std::mutex> lock(g_hudMutex);
    return g_memoryHud.generatePrimitives(x, y, width, height, outBuffer, maxFloats);
}

void native_perf_push_frame(double deltaMs) {
    std::lock_guard<std::mutex> lock(g_hudMutex);
    g_perfHud.pushFrameSample(deltaMs);
}

void native_perf_push_network(float tps, double pingMs) {
    std::lock_guard<std::mutex> lock(g_hudMutex);
    g_perfHud.pushNetworkSample(tps, pingMs);
}

void native_perf_get_stats(
    double* outCurrentFps,
    double* outAvgFps,
    double* out1PercentLow,
    double* out01PercentLow,
    double* outJitterMs,
    int32_t* outStutters,
    float* outCurrentTps,
    float* outAvgTps,
    double* outCurrentPing,
    double* outAvgPing,
    double* outPingJitter,
    float* outFrametimeSamples,
    float* outTpsSamples,
    int32_t sampleCount
) {
    std::lock_guard<std::mutex> lock(g_hudMutex);

    double curFps = 60.0, avgFps = 60.0, low1 = 60.0, low01 = 60.0, jitter = 0.0;
    int32_t stutters = 0;
    g_perfHud.getFrameStats(curFps, avgFps, low1, low01, jitter, stutters);

    if (outCurrentFps) *outCurrentFps = curFps;
    if (outAvgFps) *outAvgFps = avgFps;
    if (out1PercentLow) *out1PercentLow = low1;
    if (out01PercentLow) *out01PercentLow = low01;
    if (outJitterMs) *outJitterMs = jitter;
    if (outStutters) *outStutters = stutters;

    float curTps = 20.0f, avgTps = 20.0f;
    double curPing = 30.0, avgPing = 30.0, pingJitter = 0.0;
    g_perfHud.getNetworkStats(curTps, avgTps, curPing, avgPing, pingJitter);

    if (outCurrentTps) *outCurrentTps = curTps;
    if (outAvgTps) *outAvgTps = avgTps;
    if (outCurrentPing) *outCurrentPing = curPing;
    if (outAvgPing) *outAvgPing = avgPing;
    if (outPingJitter) *outPingJitter = pingJitter;

    if (outFrametimeSamples && sampleCount > 0) {
        g_perfHud.sampleFrametimeSparkline(outFrametimeSamples, sampleCount);
    }
    if (outTpsSamples && sampleCount > 0) {
        g_perfHud.sampleTpsSparkline(outTpsSamples, sampleCount);
    }
}

int32_t native_imgui_generate_frametime_primitives(
    float x, float y,
    float width, float height,
    float* outBuffer,
    int32_t maxFloats
) {
    if (!outBuffer || maxFloats < 100) return 0;
    std::lock_guard<std::mutex> lock(g_hudMutex);

    int32_t offset = 0;
    auto emitQuad = [&](float x1, float y1, float x2, float y2, float r, float g, float b, float a) {
        if (offset + 9 > maxFloats) return;
        outBuffer[offset++] = 1.0f;
        outBuffer[offset++] = x1; outBuffer[offset++] = y1;
        outBuffer[offset++] = x2; outBuffer[offset++] = y2;
        outBuffer[offset++] = r;  outBuffer[offset++] = g;
        outBuffer[offset++] = b;  outBuffer[offset++] = a;
    };
    auto emitOutline = [&](float x1, float y1, float x2, float y2, float r, float g, float b, float a) {
        if (offset + 9 > maxFloats) return;
        outBuffer[offset++] = 2.0f;
        outBuffer[offset++] = x1; outBuffer[offset++] = y1;
        outBuffer[offset++] = x2; outBuffer[offset++] = y2;
        outBuffer[offset++] = r;  outBuffer[offset++] = g;
        outBuffer[offset++] = b;  outBuffer[offset++] = a;
    };
    auto emitLine = [&](float x1, float y1, float x2, float y2, float r, float g, float b, float a) {
        if (offset + 9 > maxFloats) return;
        outBuffer[offset++] = 3.0f;
        outBuffer[offset++] = x1; outBuffer[offset++] = y1;
        outBuffer[offset++] = x2; outBuffer[offset++] = y2;
        outBuffer[offset++] = r;  outBuffer[offset++] = g;
        outBuffer[offset++] = b;  outBuffer[offset++] = a;
    };

    // 1. Background card (Glassmorphic dark charcoal)
    emitQuad(x, y, x + width, y + height, 0.08f, 0.09f, 0.12f, 0.88f);
    emitOutline(x, y, x + width, y + height, 0.22f, 0.25f, 0.35f, 0.90f);

    // 2. Sparkline graph
    float graphX = x + 8.0f;
    float graphY = y + 24.0f;
    float graphW = width - 16.0f;
    float graphH = height - 32.0f;
    emitQuad(graphX, graphY, graphX + graphW, graphY + graphH, 0.05f, 0.06f, 0.08f, 0.65f);

    constexpr int32_t SAMPLES = 48;
    float samples[SAMPLES];
    g_perfHud.sampleFrametimeSparkline(samples, SAMPLES);

    float minDt = 0.0f;
    float maxDt = 40.0f; // 0 to 40ms scale (25+ FPS scale)
    for (int i = 0; i < SAMPLES; ++i) {
        if (samples[i] > maxDt) maxDt = samples[i] * 1.15f;
    }

    float prevPx = graphX;
    float prevPy = graphY + graphH - std::clamp((samples[0] - minDt) / (maxDt - minDt), 0.0f, 1.0f) * graphH;

    for (int i = 1; i < SAMPLES; ++i) {
        float px = graphX + (static_cast<float>(i) / (SAMPLES - 1)) * graphW;
        float norm = std::clamp((samples[i] - minDt) / (maxDt - minDt), 0.0f, 1.0f);
        float py = graphY + graphH - norm * graphH;

        // Color based on frame time: <16.6ms green, <33.3ms orange, >33.3ms red
        float r = 0.2f, g = 0.85f, b = 0.4f;
        if (samples[i] > 33.33f) {
            r = 0.95f; g = 0.25f; b = 0.25f; // Red spike
        } else if (samples[i] > 16.66f) {
            r = 0.95f; g = 0.70f; b = 0.15f; // Yellow/orange warning
        }

        emitLine(prevPx, prevPy, px, py, r, g, b, 0.95f);
        prevPx = px;
        prevPy = py;
    }

    return offset / 9;
}

} // extern "C"

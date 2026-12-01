#pragma once

#include <cstdint>

#ifdef __cplusplus
extern "C" {
#endif

#if defined(_WIN32) || defined(__CYGWIN__)
  #define FRANKEN_EXPORT __declspec(dllexport)
#else
  #define FRANKEN_EXPORT __attribute__((visibility("default")))
#endif

/**
 * High-performance Dear ImGui native HUD & memory telemetry subsystem.
 * Ported and enhanced based on modern immediate-mode GUI concepts (e.g. lambda-client).
 */

FRANKEN_EXPORT void native_imgui_init(int32_t displayWidth, int32_t displayHeight);
FRANKEN_EXPORT void native_imgui_shutdown(void);
FRANKEN_EXPORT void native_imgui_resize(int32_t displayWidth, int32_t displayHeight);

/**
 * Pushes real-time memory telemetry sample into the native ring buffer.
 * Tracks GC allocations, drops, moving averages, and spikes without JVM object overhead.
 */
FRANKEN_EXPORT void native_imgui_push_memory_sample(
    double usedBytes,
    double maxBytes,
    double freeBytes,
    double deltaTime
);

/**
 * Fetches computed real-time memory metrics and ring buffer samples.
 * @param outUsedMb: Current used RAM in MB
 * @param outMaxMb: Max allocated JVM heap in MB
 * @param outPercent: Used percentage (0.0 to 100.0)
 * @param outAllocRateMb: Realtime allocation / garbage generation rate in MB/s
 * @param outMinMb: Minimum observed in window
 * @param outMaxObservedMb: Peak observed in window
 * @param outAvgMb: Exponential moving average in MB
 * @param outGcCount: Total detected garbage collections
 * @param outSamples: Array of float values to populate with graph points
 * @param sampleCount: Size of outSamples array (e.g. 60, 120, 240)
 */
FRANKEN_EXPORT void native_imgui_get_memory_stats(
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
);

/**
 * Renders the Consumed Memory HUD using Dear ImGui immediate-mode widgets.
 * Generates draw lists for immediate rendering or rasterization.
 */
FRANKEN_EXPORT void native_imgui_render_memory_hud(
    float x, float y,
    float width, float height,
    int32_t showGraph,
    int32_t showStats,
    int32_t showGcEvents
);

/**
 * Extracts Dear ImGui vertex and index buffer draw data from the current frame.
 * @param outVertices: Flat array of [x, y, u, v, r, g, b, a] per vertex.
 * @param maxVertices: Max vertices capacity.
 * @param outIndices: Index buffer.
 * @param maxIndices: Max indices capacity.
 * @param outVertexCount: Number of vertices written.
 * @param outIndexCount: Number of indices written.
 * @return Total number of draw commands.
 */
FRANKEN_EXPORT int32_t native_imgui_get_draw_data(
    float* outVertices,
    int32_t maxVertices,
    uint32_t* outIndices,
    int32_t maxIndices,
    int32_t* outVertexCount,
    int32_t* outIndexCount
);

/**
 * Lightweight immediate-mode primitive batcher:
 * Directly generates colored quads and polyline segments for zero-overhead Minecraft rendering.
 * Format per primitive:
 * [TYPE, X1, Y1, X2, Y2, R, G, B, A] where TYPE:
 * 1.0f = RECT_FILLED
 * 2.0f = RECT_OUTLINE
 * 3.0f = LINE_SEGMENT
 * @return Number of primitives generated.
 */
FRANKEN_EXPORT int32_t native_imgui_generate_memory_primitives(
    float x, float y,
    float width, float height,
    float* outBuffer,
    int32_t maxFloats
);

/**
 * Performance Telemetry: Frametimes, 1% lows, and Server TPS.
 */
FRANKEN_EXPORT void native_perf_push_frame(double deltaMs);
FRANKEN_EXPORT void native_perf_push_network(float tps, double pingMs);
FRANKEN_EXPORT void native_perf_get_stats(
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
);

FRANKEN_EXPORT int32_t native_imgui_generate_frametime_primitives(
    float x, float y,
    float width, float height,
    float* outBuffer,
    int32_t maxFloats
);

#ifdef __cplusplus
}
#endif

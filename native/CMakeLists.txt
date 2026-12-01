cmake_minimum_required(VERSION 3.16)
project(FrankensteinNativeHotpoints CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Portable flags only: the library ships to other machines (no -march=native), and NaN/Inf checks
# must keep working (no finite-math-only).
if(MSVC)
    add_compile_options(/W4 /O2 /fp:precise)
else()
    add_compile_options(-Wall -Wextra -O3 -ffast-math -fno-finite-math-only)
endif()

if(APPLE AND NOT CMAKE_OSX_ARCHITECTURES)
    set(CMAKE_OSX_ARCHITECTURES "arm64;x86_64")
endif()

include_directories(include include/imgui)

set(SOURCES
    src/hotpoint/HotpointGenerator.cpp
    src/hotpoint/HotpointSolver.cpp
    src/bridge/NativeHotpointBridge.cpp
    src/bridge/NativeGraphicsBridge.cpp
    src/imgui/imgui.cpp
    src/imgui/imgui_draw.cpp
    src/imgui/imgui_tables.cpp
    src/imgui/imgui_widgets.cpp
    src/bridge/NativeImGuiBridge.cpp
    src/baritone/BaritoneCache.cpp
    src/elytra/ChunkStore.cpp
    src/elytra/Raycast.cpp
    src/elytra/PathFinder.cpp
    src/tungsten/WorldMirror.cpp
    src/tungsten/DangerSnapshot.cpp
    src/tungsten/PlayerPhysics.cpp
    src/tungsten/BoatPhysics.cpp
    src/tungsten/ElytraPhysics.cpp
    src/tungsten/MacroPlanner.cpp
    src/tungsten/SimdBackend.cpp
    src/tungsten/TrajectoryPlanner.cpp
    src/tungsten/MppiController.cpp
    src/bridge/NativeTungstenBridge.cpp
)

if(APPLE)
    enable_language(OBJCXX)
    list(APPEND SOURCES src/tungsten/MetalBackend.mm)
    set_source_files_properties(src/tungsten/MetalBackend.mm PROPERTIES COMPILE_FLAGS "-fobjc-arc")
endif()

# Shared library for JNI / Java / runtime loading
add_library(frankenstein_native SHARED ${SOURCES})

# Standalone CLI test & benchmark binary
add_executable(hotpoint_test src/main.cpp ${SOURCES})
add_executable(full_test_suite src/full_test_suite.cpp ${SOURCES})

if(APPLE)
    target_link_libraries(frankenstein_native PRIVATE "-framework Metal" "-framework Foundation")
    target_link_libraries(hotpoint_test PRIVATE "-framework Metal" "-framework Foundation")
    target_link_libraries(full_test_suite PRIVATE "-framework Metal" "-framework Foundation")
endif()

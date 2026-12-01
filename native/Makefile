CXX ?= clang++
# No -march=native: the library ships to other machines, and newer instructions crash older CPUs.
# -fno-finite-math-only keeps NaN/Inf checks meaningful under -ffast-math.
CXXFLAGS ?= -std=c++20 -O3 -Wall -Wextra -ffast-math -fno-finite-math-only -Iinclude -Iinclude/imgui -fPIC
TARGET_BIN = hotpoint_test
TARGET_SUITE = full_test_suite

UNAME_S := $(shell uname -s)
ifeq ($(UNAME_S),Darwin)
  # Universal binary: Apple Silicon and Intel Macs
  ARCH_FLAGS ?= -arch arm64 -arch x86_64
  TARGET_LIB = libfrankenstein_native.dylib
  DARWIN_SRCS = src/tungsten/MetalBackend.mm
  DARWIN_OBJCFLAGS = -fobjc-arc
  DARWIN_LDFLAGS = -framework Metal -framework Foundation
  LIB_FLAGS = -dynamiclib $(ARCH_FLAGS) $(DARWIN_LDFLAGS)
else
  TARGET_LIB = libfrankenstein_native.so
  DARWIN_SRCS =
  DARWIN_OBJCFLAGS =
  DARWIN_LDFLAGS =
  LIB_FLAGS = -shared
endif

SRCS = src/hotpoint/HotpointGenerator.cpp \
       src/hotpoint/HotpointSolver.cpp \
       src/bridge/NativeHotpointBridge.cpp \
       src/bridge/NativeGraphicsBridge.cpp \
       src/imgui/imgui.cpp \
       src/imgui/imgui_draw.cpp \
       src/imgui/imgui_tables.cpp \
       src/imgui/imgui_widgets.cpp \
       src/bridge/NativeImGuiBridge.cpp \
       src/baritone/BaritoneCache.cpp \
       src/elytra/ChunkStore.cpp \
       src/elytra/Raycast.cpp \
       src/elytra/PathFinder.cpp \
       src/tungsten/WorldMirror.cpp \
       src/tungsten/SceneSnapshot.cpp \
       src/tungsten/DangerSnapshot.cpp \
       src/tungsten/PlayerPhysics.cpp src/tungsten/BallisticPhysics.cpp \
       src/tungsten/BoatPhysics.cpp \
       src/tungsten/ElytraPhysics.cpp \
       src/tungsten/MacroPlanner.cpp \
       src/tungsten/SimdBackend.cpp \
       src/tungsten/TrajectoryPlanner.cpp \
       src/tungsten/MppiController.cpp \
       src/bridge/NativeTungstenBridge.cpp

OBJ_DIR = build
CPP_OBJS = $(patsubst src/%.cpp,$(OBJ_DIR)/%.o,$(SRCS))
DARWIN_OBJS = $(patsubst src/%.mm,$(OBJ_DIR)/%.o,$(DARWIN_SRCS))
ALL_OBJS = $(CPP_OBJS) $(DARWIN_OBJS)
DEPS = $(ALL_OBJS:.o=.d) $(OBJ_DIR)/main.d $(OBJ_DIR)/full_test_suite.d

all: $(TARGET_BIN) $(TARGET_SUITE) $(TARGET_LIB)

$(OBJ_DIR)/%.o: src/%.cpp
	@mkdir -p $(dir $@)
	$(CXX) $(CXXFLAGS) -MMD -MP $(ARCH_FLAGS) -c $< -o $@

$(OBJ_DIR)/%.o: src/%.mm
	@mkdir -p $(dir $@)
	$(CXX) $(CXXFLAGS) -MMD -MP $(ARCH_FLAGS) $(DARWIN_OBJCFLAGS) -c $< -o $@

$(OBJ_DIR)/tungsten/MetalBackend.o: src/tungsten/MetalKernels.metal.inc

-include $(DEPS)

$(TARGET_BIN): $(OBJ_DIR)/main.o $(ALL_OBJS)
	$(CXX) $(CXXFLAGS) $(ARCH_FLAGS) $(DARWIN_LDFLAGS) -o $@ $(OBJ_DIR)/main.o $(ALL_OBJS)

$(TARGET_SUITE): $(OBJ_DIR)/full_test_suite.o $(ALL_OBJS)
	$(CXX) $(CXXFLAGS) $(ARCH_FLAGS) $(DARWIN_LDFLAGS) -o $@ $(OBJ_DIR)/full_test_suite.o $(ALL_OBJS)

$(TARGET_LIB): $(ALL_OBJS)
	$(CXX) $(CXXFLAGS) $(LIB_FLAGS) -o $@ $(ALL_OBJS)

test: $(TARGET_SUITE)
	./$(TARGET_SUITE)

clean:
	rm -f $(TARGET_BIN) $(TARGET_SUITE) $(TARGET_LIB) *.o
	rm -rf $(OBJ_DIR) cross

# Cross-compiled libraries for the other platforms the jar bundles, built with zig's clang toolchain
# (https://ziglang.org). Output: cross/<jar resource dir>/. glibc 2.28 keeps the Linux builds
# compatible with distributions back to ~2018; zig links its C++ runtime statically. -z nodelete
# keeps the library mapped if it is ever dlclose'd: the static runtime's exit handlers point into it.
ZIG ?= zig
CROSS_FLAGS = -std=c++20 -O3 -Wall -Wextra -ffast-math -fno-finite-math-only -Iinclude -Iinclude/imgui -fPIC
CROSS_TARGETS = linux-amd64:x86_64-linux-gnu.2.28:libfrankenstein_native.so \
                linux-aarch64:aarch64-linux-gnu.2.28:libfrankenstein_native.so \
                windows-amd64:x86_64-windows-gnu:frankenstein_native.dll

cross:
	@for spec in $(CROSS_TARGETS); do \
		dir=$${spec%%:*}; rest=$${spec#*:}; target=$${rest%%:*}; lib=$${rest#*:}; \
		case $$dir in windows*) exe=.exe; ldflags= ;; *) exe=; ldflags=-Wl,-z,nodelete ;; esac; \
		mkdir -p cross/$$dir; \
		$(ZIG) c++ -target $$target $(CROSS_FLAGS) -shared -s $$ldflags -o cross/$$dir/$$lib $(SRCS) || exit 1; \
		$(ZIG) c++ -target $$target $(CROSS_FLAGS) -o cross/$$dir/full_test_suite$$exe src/full_test_suite.cpp $(SRCS) || exit 1; \
		echo "built cross/$$dir/$$lib"; \
	done

.PHONY: all test clean cross

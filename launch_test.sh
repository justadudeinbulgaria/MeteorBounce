#!/bin/bash
# ==============================================================================
#  Frankenstein / MeteorBounce Client Local Test & Launch Script
# ==============================================================================
#
# Usage:
#   ./launch_test.sh                     # Fast incremental build & launch (MCP OFF)
#   ./launch_test.sh --skip-build        # Launch immediately without compiling
#   ./launch_test.sh --full-build        # Run full build -x test before launch
#   ./launch_test.sh --user <name>       # Launch with custom offline username
#   ./launch_test.sh --mem <4G|6G|8G>    # Set JVM maximum heap allocation (default: 4G)
#   ./launch_test.sh --mcp <tier>        # Enable MCP server (observe|survival|assisted|full)
#   ./launch_test.sh --mcp-full          # Enable Full-Agentic MCP + bridge.json beacon
#   ./launch_test.sh --bridge            # Publish ~/.frankenstein/bridge.json for REST scripts
#   ./launch_test.sh --build-theme       # Rebuild the Svelte Web ClickGUI theme
#   ./launch_test.sh --rebuild-native    # Recompile C++ native hotpoint & ImGui dylib
#   ./launch_test.sh --clean             # Clean build artifacts before launch
#
# Controls & In-Game Shortcuts:
#   • Title Screen Button  : Click "⚡ Frankenstein Guide" in top-left
#   • Client In-Game Help  : Type .help, .mb, or .mb mcp in chat
#   • Modern ClickGUI      : Press Right Shift or U
#   • Interconnect Hub     : Click the "Interconnect Hub" tab in ClickGUI
#   • MCP Control Panel    : ClickGUI -> Global Settings -> AI Agent / MCP Bridge
#   • REST / MCP Endpoint  : 127.0.0.1 (MCP OFF by default unless --mcp/--mcp-full)
# ==============================================================================

set -e

PROJECT_ROOT="$(cd "$(dirname "$0")" && pwd)"
LB_DIR="$PROJECT_ROOT/LiquidBounce"
NATIVE_DIR="$PROJECT_ROOT/native"
THEME_DIR="$LB_DIR/src-theme"

BUILD_MODE="incremental" # "skip", "incremental" (classes), "full"
REBUILD_THEME=false
REBUILD_NATIVE=false
DO_CLEAN=false
USERNAME="FrankensteinTest"
JVM_MEM="4G"
MCP_TIER=""
BRIDGE_PUBLISH=false

normalize_mcp_tier() {
    local raw
    raw="$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')"
    case "$raw" in
        observe|survival|assisted|full|agentic)
            printf '%s' "$raw"
            ;;
        off|disabled|false|0)
            printf ''
            ;;
        *)
            echo "Invalid --mcp tier: '$1' (expected: observe, survival, assisted, full, or off)" >&2
            exit 1
            ;;
    esac
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --skip-build)
            BUILD_MODE="skip"
            shift
            ;;
        --full-build)
            BUILD_MODE="full"
            shift
            ;;
        --quick|--fast)
            BUILD_MODE="incremental"
            shift
            ;;
        --user)
            USERNAME="${2:?--user requires a username}"
            shift 2
            ;;
        --mem)
            JVM_MEM="${2:?--mem requires a memory size (e.g. 4G, 6G)}"
            shift 2
            ;;
        --mcp)
            MCP_TIER="$(normalize_mcp_tier "${2:?--mcp requires a tier (observe|survival|assisted|full)}")"
            shift 2
            ;;
        --mcp=*)
            MCP_TIER="$(normalize_mcp_tier "${1#--mcp=}")"
            shift
            ;;
        --mcp-full)
            MCP_TIER="full"
            BRIDGE_PUBLISH=true
            shift
            ;;
        --bridge)
            BRIDGE_PUBLISH=true
            shift
            ;;
        --build-theme)
            REBUILD_THEME=true
            shift
            ;;
        --rebuild-native)
            REBUILD_NATIVE=true
            shift
            ;;
        --clean)
            DO_CLEAN=true
            shift
            ;;
        -h|--help)
            sed -n '2,26p' "$0"
            exit 0
            ;;
        *)
            echo "Unknown option: $1" >&2
            echo "Run ./launch_test.sh --help for available options." >&2
            exit 1
            ;;
    esac
done

if [[ -n "$MCP_TIER" ]]; then
    export METEORBOUNCE_MCP="$MCP_TIER"
else
    unset METEORBOUNCE_MCP
fi

if [[ "$BRIDGE_PUBLISH" == true ]]; then
    export FRANKENSTEIN_BRIDGE_PUBLISH=1
else
    unset FRANKENSTEIN_BRIDGE_PUBLISH
fi

MCP_DISPLAY="${MCP_TIER:-OFF (safe default)}"
BRIDGE_DISPLAY="$(if [[ "$BRIDGE_PUBLISH" == true ]] || [[ "$MCP_TIER" == "full" ]] || [[ "$MCP_TIER" == "agentic" ]]; then echo "ENABLED"; else echo "OFF"; fi)"

echo "==========================================================================="
echo " Frankenstein / MeteorBounce Client Test Launcher"
echo " Target Username : $USERNAME"
echo " Build Mode      : $BUILD_MODE"
echo " Max Heap Memory : $JVM_MEM"
echo " MCP Agent Mode  : $MCP_DISPLAY"
echo " Legacy Bridge   : $BRIDGE_DISPLAY"
echo "==========================================================================="

# Check Java environment
if ! command -v java >/dev/null 2>&1; then
    echo "[-] Error: java is not installed or not on PATH" >&2
    exit 1
fi

# 1. Native C++ library compilation & sync
if [[ "$REBUILD_NATIVE" == true ]] || [[ ! -f "$NATIVE_DIR/libfrankenstein_native.dylib" ]]; then
    echo "[*] Compiling C++ native engine (Hotpoint SIMD + Dear ImGui Telemetry)..."
    (cd "$NATIVE_DIR" && make -j4)
fi

echo "[*] Synchronizing native telemetry library across game directories..."
mkdir -p "$LB_DIR/run/native" "$LB_DIR/run/natives" "$LB_DIR/native"
for _dst in \
    "$LB_DIR/run/libfrankenstein_native.dylib" \
    "$LB_DIR/run/native/libfrankenstein_native.dylib" \
    "$LB_DIR/run/natives/libfrankenstein_native.dylib" \
    "$LB_DIR/native/libfrankenstein_native.dylib" \
    "$LB_DIR/libfrankenstein_native.dylib"; do
    rm -f "$_dst"
    cp "$NATIVE_DIR/libfrankenstein_native.dylib" "$_dst"
    if command -v codesign >/dev/null 2>&1; then
        codesign --force --sign - "$_dst" >/dev/null 2>&1 || true
    fi
done

# 2. Svelte Theme Build (if requested or if dist missing)
if [[ "$REBUILD_THEME" == true ]] || [[ ! -d "$THEME_DIR/dist" ]]; then
    echo "[*] Building Svelte Web ClickGUI Theme..."
    (cd "$THEME_DIR" && npm run build)
fi

cd "$LB_DIR"

# 3. Clean if requested
if [[ "$DO_CLEAN" == true ]]; then
    echo "[*] Cleaning build artifacts..."
    ./gradlew clean --offline
fi

# 4. Compile according to selected build mode
if [[ "$BUILD_MODE" == "full" ]]; then
    echo "[*] Running full Gradle build (tests skipped)..."
    ./gradlew build -x test --no-daemon --offline
elif [[ "$BUILD_MODE" == "incremental" ]]; then
    echo "[*] Incremental compilation of Kotlin & Java classes..."
    ./gradlew classes --offline
else
    echo "[*] Skipping build step (launching existing classes)..."
fi

echo "==========================================================================="
echo "[+] Launching Frankenstein Client as '$USERNAME'..."
echo "    • Title Screen Help Button  : Top-left '⚡ Frankenstein Guide'"
echo "    • ClickGUI Keybind          : Right Shift or U"
echo "    • Chat Help Command         : .help or .help gui"
echo "    • In-World Presets          : .preset <name> or Guide Presets tab"
echo "==========================================================================="

exec ./gradlew runClient --no-daemon --offline \
    -Dorg.gradle.jvmargs="-Xmx$JVM_MEM -XX:+UseG1GC" \
    --args="--username $USERNAME"

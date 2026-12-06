#!/bin/bash
# ==============================================================================
#  MeteorBounce Full-Agentic MCP Launcher (HIGH RISK — ALL SCOPES UNLOCKED)
# ==============================================================================
#
# Usage:
#   ./launch_agentic.sh [launch_test.sh options...]
#
# Examples:
#   ./launch_agentic.sh
#   ./launch_agentic.sh --skip-build --user AgentBot
#
# Forwards all flags to:
#   METEORBOUNCE_MCP=full FRANKENSTEIN_BRIDGE_PUBLISH=1 ./launch_test.sh --mcp-full "$@"
# ==============================================================================

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [[ "${1:-}" == "-h" ]] || [[ "${1:-}" == "--help" ]]; then
    sed -n '2,15p' "$0"
    exit 0
fi

RED='\033[1;31m'
YELLOW='\033[1;33m'
BOLD='\033[1m'
RESET='\033[0m'

printf '%b' "${RED}"
echo "==========================================================================="
echo "  WARNING: LAUNCHING METEORBOUNCE IN FULL AGENTIC MCP MODE (FULL ACCESS)"
echo "==========================================================================="
printf '%b' "${YELLOW}"
echo "  • All 7 MCP scopes unlocked: OBSERVE, INVENTORY, WORLD_BUILD,"
echo "    COMBAT_ENTITY, NAVIGATION, MODULES, COMMANDS."
echo "  • Protected module denylist bypassed (Macros, Spammer, HUD, etc.)."
echo "  • Arbitrary .client, .script, and /server commands enabled."
echo "  • Multiplayer anti-cheat ban risk — use singleplayer or permitted servers."
echo "  • Keep connections strictly on 127.0.0.1; never share mcp.json / bridge.json."
echo "  • Emergency stop in-game: '.mb mcp stop' or Global Settings -> Emergency Stop."
printf '%b' "${RED}"
echo "==========================================================================="
printf '%b' "${RESET}"

export METEORBOUNCE_MCP=full
export FRANKENSTEIN_BRIDGE_PUBLISH=1

exec "$SCRIPT_DIR/launch_test.sh" --mcp-full "$@"

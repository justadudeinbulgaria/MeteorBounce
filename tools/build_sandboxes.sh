#!/bin/bash
# ==============================================================================
#  Rebuild the Meteor/Wurst sandbox jars and the bundled Baritone from pinned commits
# ==============================================================================
#
# LiquidBounce/libs/meteor-sandbox.jar and LiquidBounce/libs/wurst-sandbox.jar are
# compiled from unmodified upstream source (GPL-3.0). This script reproduces them:
#
#   meteor-sandbox.jar  = meteor-client classes (build/classes/java/main), nothing else
#   wurst-sandbox.jar   = the Wurst7-CevAPI build jar without its assets/ (bundled in
#                         LiquidBounce/src/main/resources/assets/wurst) and without its
#                         Fabric metadata, mixin config and access widener, so its
#                         entrypoints and mixins stay inert inside the client
#   baritone-fabric.jar = Meteor's Baritone fork (LGPL-3.0), the build's unoptimized Fabric jar
#                         (dist/baritone-unoptimized-fabric-*.jar: no ProGuard, so class and
#                         member names stay as in the source for MeteorBounce's optional mixins)
#                         without the nested nether-pathfinder jar (no licence; replaced by
#                         MeteorBounce's own implementation); nested in the client jar as a
#                         Fabric mod with id baritone-meteor
#
# Usage:
#   tools/build_sandboxes.sh                 # build both into LiquidBounce/libs/
#   OUT_DIR=/tmp/sb tools/build_sandboxes.sh # build elsewhere, e.g. to compare
#   SANDBOX=meteor tools/build_sandboxes.sh  # only one of: meteor, wurst, baritone
#
# Existing checkouts next to LiquidBounce/ (meteor-client/, Wurst7-CevAPI/, baritone/) are used
# when present; otherwise the repositories are cloned into upstream/.
# Requires git, a JDK 25 (jar) and network access for Gradle on the first build.
# ==============================================================================

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="${OUT_DIR:-$ROOT/LiquidBounce/libs}"
SANDBOX="${SANDBOX:-all}"

# Keep in sync with UPSTREAM.md
METEOR_URL="https://github.com/MeteorDevelopment/meteor-client.git"
METEOR_COMMIT="2385f7b4bb9de1a698b4503254bd32f30fd7a87d"
WURST_URL="https://github.com/cev-api/Wurst7-CevAPI.git"
WURST_COMMIT="668f86f97a693e65c9eb8d49ae42f43a6757c8be"
BARITONE_URL="https://github.com/MeteorDevelopment/baritone.git"
BARITONE_COMMIT="a63a7aeaf29780ca9e98c5a4b4a8453e4b7c0a6c"

mkdir -p "$OUT_DIR"

# checkout <dir name> <url> <commit>: prints the path of a checkout at <commit>
checkout() {
    local name="$1" url="$2" commit="$3" dir
    if [[ -d "$ROOT/$name/.git" ]]; then
        dir="$ROOT/$name"
    else
        dir="$ROOT/upstream/$name"
        if [[ ! -d "$dir/.git" ]]; then
            echo "==> Cloning $name" >&2
            git clone --quiet "$url" "$dir" >&2
        fi
    fi
    if ! git -C "$dir" cat-file -e "$commit^{commit}" 2>/dev/null; then
        git -C "$dir" fetch --quiet origin >&2
    fi
    if [[ "$(git -C "$dir" rev-parse HEAD)" != "$commit" ]]; then
        if [[ -n "$(git -C "$dir" status --porcelain --untracked-files=no)" ]]; then
            echo "[-] $dir has local changes; commit or stash them first" >&2
            exit 1
        fi
        echo "==> Checking out $name at ${commit:0:9}" >&2
        git -C "$dir" -c advice.detachedHead=false checkout --quiet "$commit" >&2
    fi
    echo "$dir"
}

build_meteor() {
    local dir
    dir="$(checkout meteor-client "$METEOR_URL" "$METEOR_COMMIT")"
    echo "==> Building Meteor classes"
    (cd "$dir" && ./gradlew compileJava --console=plain -q)
    rm -f "$OUT_DIR/meteor-sandbox.jar"
    jar --create --file "$OUT_DIR/meteor-sandbox.jar" -C "$dir/build/classes/java/main" meteordevelopment
    echo "    $OUT_DIR/meteor-sandbox.jar"
}

build_wurst() {
    local dir built
    dir="$(checkout Wurst7-CevAPI "$WURST_URL" "$WURST_COMMIT")"
    echo "==> Building Wurst7-CevAPI"
    (cd "$dir" && ./gradlew build -x test --console=plain -q)
    built="$(ls "$dir"/build/libs/Wurst-Client-*.jar | grep -v -- '-sources' | head -1)"
    cp -f "$built" "$OUT_DIR/wurst-sandbox.jar"
    zip -q -d "$OUT_DIR/wurst-sandbox.jar" 'assets/*' fabric.mod.json wurst.mixins.json wurst.accesswidener \
        META-INF/MANIFEST.MF
    echo "    $OUT_DIR/wurst-sandbox.jar (from $(basename "$built"))"
}

# nether-pathfinder (nested in Baritone's jar) has no licence, so it is not shipped. MeteorBounce
# provides its own implementation of the interface Baritone's elytra code calls
# (LiquidBounce/src/main/java/dev/babbaj/pathfinder, native/src/elytra).
strip_nether_pathfinder() {
    local jar="$1" tmp
    tmp="$(mktemp -d)"
    zip -q -d "$jar" 'META-INF/jars/nether-pathfinder-*.jar'
    unzip -p "$jar" fabric.mod.json | python3 -c '
import json, sys
mod = json.load(sys.stdin)
mod["jars"] = [j for j in mod.get("jars", []) if "nether-pathfinder" not in j["file"]]
if not mod["jars"]:
    del mod["jars"]
json.dump(mod, sys.stdout, indent=2)
' > "$tmp/fabric.mod.json"
    (cd "$tmp" && zip -q "$jar" fabric.mod.json)
    rm -rf "$tmp"
}

build_baritone() {
    local dir built
    dir="$(checkout baritone "$BARITONE_URL" "$BARITONE_COMMIT")"
    echo "==> Building Baritone"
    (cd "$dir" && ./gradlew :fabric:build -x test --console=plain -q)
    built="$(ls "$dir"/dist/baritone-unoptimized-fabric-*.jar | head -1)"
    cp -f "$built" "$OUT_DIR/baritone-fabric.jar"
    strip_nether_pathfinder "$OUT_DIR/baritone-fabric.jar"
    echo "    $OUT_DIR/baritone-fabric.jar (from $(basename "$built"), without nether-pathfinder)"
}

case "$SANDBOX" in
    all) build_meteor; build_wurst; build_baritone ;;
    meteor) build_meteor ;;
    wurst) build_wurst ;;
    baritone) build_baritone ;;
    *) echo "Unknown SANDBOX=$SANDBOX (use all, meteor, wurst or baritone)" >&2; exit 1 ;;
esac

(cd "$OUT_DIR" && shasum -a 256 ./*-sandbox.jar ./baritone-fabric.jar 2>/dev/null || true)

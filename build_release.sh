#!/bin/bash
# ==============================================================================
#  MeteorBounce release build
# ==============================================================================
#
# Builds every release artifact from this tree into release/meteorbounce-<version>/.
# Publishes nothing: upload the folder yourself once you are ready.
#
# Usage:
#   ./build_release.sh             # full signed build (offline Gradle)
#   ./build_release.sh --online    # let Gradle download dependencies
#   ./build_release.sh --unsigned  # community source build without Ed25519 signing
#
# Steps:
#   1. Native library (universal on macOS) + native test suite, bundled into the jar; Linux and
#      Windows libraries cross-compiled with zig when it is installed (ZIG=/path/to/zig)
#   2. Svelte theme unit tests, type-check, and production build
#   3. Gradle clean build (compile, unit tests, detekt, Kotlin ABI check)
#   4. Jar, README, release notes, credits, license, GPL source archive, Ed25519 signed manifest
#      + signature self-verified against client's pinned public key, SHA256SUMS
# ==============================================================================

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LB_DIR="$ROOT/LiquidBounce"
NATIVE_DIR="$ROOT/native"
GRADLE_OFFLINE="--offline"
SIGN_RELEASE="true"
REPO_SLUG="justadudeinbulgaria/MeteorBounce"

for arg in "$@"; do
    case "$arg" in
        --online) GRADLE_OFFLINE="" ;;
        --unsigned) SIGN_RELEASE="false" ;;
        -h|--help) sed -n '2,20p' "$0"; exit 0 ;;
        *) echo "Unknown option: $arg" >&2; exit 1 ;;
    esac
done

VERSION="$(grep -E '^mod_version=' "$LB_DIR/gradle.properties" | cut -d= -f2)"
MC_VERSION="$(grep -E '^minecraft\s*=' "$LB_DIR/gradle/libs.versions.toml" | head -n 1 | cut -d'"' -f2)"
NAME="meteorbounce-$VERSION"
OUT="$ROOT/release/$NAME"

resolve_signing_key() {
    if [[ -n "${METEORBOUNCE_SIGNING_KEY:-}" && -f "${METEORBOUNCE_SIGNING_KEY}" ]]; then
        printf '%s\n' "$METEORBOUNCE_SIGNING_KEY"
        return 0
    fi
    local xdg_candidate="${XDG_CONFIG_HOME:-$HOME/.config}/meteorbounce/release-signing.key"
    if [[ -f "$xdg_candidate" ]]; then
        printf '%s\n' "$xdg_candidate"
        return 0
    fi
    if [[ -n "${SUDO_USER:-}" ]]; then
        local sudo_home
        sudo_home="$(eval echo "~${SUDO_USER}")"
        if [[ -f "$sudo_home/.config/meteorbounce/release-signing.key" ]]; then
            printf '%s\n' "$sudo_home/.config/meteorbounce/release-signing.key"
            return 0
        fi
    fi
    # Fallback when running as root on macOS where workspace is owned by a desktop user
    local owner
    owner="$(stat -f '%Su' "$ROOT" 2>/dev/null || stat -c '%U' "$ROOT" 2>/dev/null || true)"
    if [[ -n "$owner" && "$owner" != "root" ]]; then
        local owner_home
        owner_home="$(eval echo "~${owner}")"
        if [[ -f "$owner_home/.config/meteorbounce/release-signing.key" ]]; then
            printf '%s\n' "$owner_home/.config/meteorbounce/release-signing.key"
            return 0
        fi
    fi
    return 1
}

SIGNING_KEY=""
if [[ "$SIGN_RELEASE" == "true" ]]; then
    if ! SIGNING_KEY="$(resolve_signing_key)"; then
        echo "[-] Ed25519 signing key not found. Set METEORBOUNCE_SIGNING_KEY or pass --unsigned." >&2
        exit 1
    fi
fi

echo "==> Building $NAME (Minecraft $MC_VERSION)"
rm -rf "$OUT"
mkdir -p "$OUT"

# 1. Native library ----------------------------------------------------------
echo "==> Native library"
(cd "$NATIVE_DIR" && make clean >/dev/null && make -j"$(sysctl -n hw.ncpu 2>/dev/null || nproc)" >/dev/null)

NATIVE_OUT=""
for attempt in 1 2; do
    if NATIVE_OUT="$("$NATIVE_DIR/full_test_suite" 2>&1)"; then
        break
    fi
    if [[ "$attempt" -eq 1 ]]; then
        echo "    retrying native test suite once after cold post-compile timing spike..."
    fi
done
NATIVE_RESULT="$(printf '%s\n' "$NATIVE_OUT" | sed 's/\x1b\[[0-9;]*m//g' | grep 'TEST RESULTS' || true)"
echo "    $NATIVE_RESULT"
if ! grep -q ' 0 FAILED' <<<"$NATIVE_RESULT"; then
    printf '%s\n' "$NATIVE_OUT" | grep '\[FAIL\]' || true
    echo "[-] Native test suite failed" >&2
    exit 1
fi

case "$(uname -s)" in
    Darwin)
        NATIVE_RES="$LB_DIR/src/main/resources/natives/macos-universal"
        NATIVE_LIB="libfrankenstein_native.dylib"
        ;;
    Linux)
        NATIVE_RES="$LB_DIR/src/main/resources/natives/linux-$(uname -m | sed 's/x86_64/amd64/')"
        NATIVE_LIB="libfrankenstein_native.so"
        ;;
    *)
        echo "[-] Unsupported build platform: $(uname -s)" >&2
        exit 1
        ;;
esac
mkdir -p "$NATIVE_RES"
rm -f "$NATIVE_RES/$NATIVE_LIB"
cp "$NATIVE_DIR/$NATIVE_LIB" "$NATIVE_RES/$NATIVE_LIB"
if [[ "$(uname -s)" == "Darwin" ]]; then
    codesign --force --sign - "$NATIVE_RES/$NATIVE_LIB" >/dev/null 2>&1 || true
fi

# Other platforms: cross-compiled with zig when available (make cross), otherwise left to CI
ZIG_BIN="${ZIG:-$(command -v zig || true)}"
[[ -z "$ZIG_BIN" && -x /opt/frankenstein-tools/zig/zig ]] && ZIG_BIN=/opt/frankenstein-tools/zig/zig
if [[ -n "$ZIG_BIN" ]]; then
    echo "==> Cross-compiling natives (zig: $ZIG_BIN)"
    (cd "$NATIVE_DIR" && make cross ZIG="$ZIG_BIN" >/dev/null 2>&1)
    for dir in "$NATIVE_DIR"/cross/*/; do
        name="$(basename "$dir")"
        mkdir -p "$LB_DIR/src/main/resources/natives/$name"
        cp -f "$dir"/*frankenstein_native.* "$LB_DIR/src/main/resources/natives/$name/" 2>/dev/null || true
        rm -f "$LB_DIR/src/main/resources/natives/$name/"*.pdb "$LB_DIR/src/main/resources/natives/$name/"*.lib
        echo "    bundled natives/$name"
    done
else
    echo "    zig not found: only the $(uname -s) native library is bundled (CI builds the rest)"
fi

# 2. Theme --------------------------------------------------------------------
echo "==> Theme (tests + type-check + build)"
(
    cd "$LB_DIR/src-theme" &&
    if [[ ! -d node_modules ]]; then
        if [[ -n "$GRADLE_OFFLINE" ]]; then
            echo "[-] src-theme/node_modules missing; re-run with --online to install dependencies" >&2
            exit 1
        fi
        npm ci >/dev/null
    fi &&
    node --test tests/*.test.mjs >/dev/null &&
    npx svelte-check --tsconfig ./tsconfig.json --fail-on-warnings >/dev/null &&
    npm run build >/dev/null
)

# 3. Gradle -------------------------------------------------------------------
ROOT_CATALOG="$ROOT/docs/companion-catalog.json"
BUNDLED_CATALOG="$LB_DIR/src/main/resources/resources/liquidbounce/companion-catalog.json"
if [[ ! -f "$ROOT_CATALOG" || ! -f "$BUNDLED_CATALOG" ]] || ! cmp -s "$ROOT_CATALOG" "$BUNDLED_CATALOG"; then
    echo "[-] Companion catalog out of sync: $ROOT_CATALOG vs $BUNDLED_CATALOG" >&2
    exit 1
fi

echo "==> Gradle build (tests + detekt + ABI)"
(cd "$LB_DIR" && ./gradlew clean build $GRADLE_OFFLINE --no-daemon --console=plain -q)

JAR="$LB_DIR/build/libs/$NAME.jar"
if [[ ! -f "$JAR" ]]; then
    echo "[-] Expected jar not found: $JAR" >&2
    exit 1
fi

# 4. Artifacts ----------------------------------------------------------------
echo "==> Artifacts"
cp "$JAR" "$OUT/"
cp "$LB_DIR/LICENSE" "$OUT/LICENSE"
cp "$LB_DIR/CREDITS.md" "$OUT/CREDITS.md"
sed "s/{{VERSION}}/$VERSION/g" "$LB_DIR/docs/release/README.md" > "$OUT/README.md"

# Complete corresponding source (GPL-3.0 section 6): the client, the native library and the
# upstream trees the bundled Meteor/Wurst sandbox jars and Baritone are built from.
echo "==> Source archive"
UPSTREAM_TREES=()
for tree in meteor-client Wurst7-CevAPI baritone; do
    if [[ -d "$ROOT/$tree" ]]; then
        UPSTREAM_TREES+=("$tree")
    elif [[ -d "$ROOT/upstream/$tree" ]]; then
        UPSTREAM_TREES+=("upstream/$tree")
    else
        echo "[-] $tree source not found; run tools/build_sandboxes.sh first so the GPL source archive is complete" >&2
        exit 1
    fi
done
EXTRA_DOCS=()
for doc_path in "docs/companion-catalog.json" "docs/companion-catalog.json.sig" "docs/AGENT_MCP_GUIDE.md"; do
    if [[ -f "$ROOT/$doc_path" ]]; then
        EXTRA_DOCS+=("$doc_path")
    fi
done
EXTRA_ROOT_FILES=()
for root_file in "launch_agentic.sh" "wiki"; do
    if [[ -e "$ROOT/$root_file" ]]; then
        EXTRA_ROOT_FILES+=("$root_file")
    fi
done
(cd "$ROOT" && zip -q -r "$OUT/$NAME-sources.zip" \
    LiquidBounce native "${UPSTREAM_TREES[@]}" scripts tools examples \
    ${EXTRA_DOCS[@]+"${EXTRA_DOCS[@]}"} \
    ${EXTRA_ROOT_FILES[@]+"${EXTRA_ROOT_FILES[@]}"} \
    README.md UPSTREAM.md launch_test.sh launch_test.bat build_release.sh .github \
    -x '*/.git/*' '*/.gradle/*' '*/build/*' '*/.kotlin/*' '*/node_modules/*' \
       'LiquidBounce/run/*' 'LiquidBounce/logs/*' 'LiquidBounce/mods/*' 'LiquidBounce/.fabric/*' \
       'LiquidBounce/.idea/*' 'LiquidBounce/src-theme/dist/*' 'LiquidBounce/*.zip' \
       '*.dylib' '*.so' '*.dll' '*.o' '*.class' '*.key' 'native/cross/*' 'native/hotpoint_test' \
       'native/full_test_suite' '*/__pycache__/*' '*.DS_Store' 'examples/*/build/*' 'examples/*/.gradle/*' \
       'docs/superpowers/*' '*/.superpowers/*' '*/docs/superpowers/*' 'scripts/artifacts/*' \
       '*baritone/dist/*' '*baritone/*/build/*' '*baritone/.idea/*')

# 5. Ed25519 signing & self-verification -------------------------------------
CHECKSUM_FILES=("$NAME.jar" "$NAME-sources.zip")
if [[ "$SIGN_RELEASE" == "true" ]]; then
    echo "==> Ed25519 release signing"
    PINNED_PUBKEY="$(grep -E 'PINNED_PUBLIC_KEY_SPKI_BASE64\s*=' \
        "$LB_DIR/src/main/kotlin/net/ccbluex/liquidbounce/api/services/client/ReleaseVerifier.kt" \
        | cut -d'"' -f2)"
    if [[ -z "$PINNED_PUBKEY" ]]; then
        echo "[-] Could not extract PINNED_PUBLIC_KEY_SPKI_BASE64 from ReleaseVerifier.kt" >&2
        exit 1
    fi
    java "$ROOT/tools/ReleaseSigner.java" sign \
        --key "$SIGNING_KEY" \
        --jar "$OUT/$NAME.jar" \
        --version "$VERSION" \
        --mc "$MC_VERSION" \
        --repo "$REPO_SLUG" \
        --out-dir "$OUT" \
        --notes "MeteorBounce $VERSION for Minecraft $MC_VERSION (Fabric 0.18.4+, Java 25)" >/dev/null
    java "$ROOT/tools/ReleaseSigner.java" verify \
        --pubkey "$PINNED_PUBKEY" \
        --manifest "$OUT/release-manifest.json" \
        --sig "$OUT/release-manifest.json.sig" \
        --jar "$OUT/$NAME.jar"
    if [[ -f "$ROOT/docs/companion-catalog.json.sig" ]]; then
        java "$ROOT/tools/ReleaseSigner.java" verify-catalog \
            --pubkey "$PINNED_PUBKEY" \
            --catalog "$ROOT_CATALOG" \
            --sig "$ROOT/docs/companion-catalog.json.sig" \
            --repo "$REPO_SLUG"
    else
        echo "    skipping companion catalog signature check (docs/companion-catalog.json.sig not present)"
    fi
    CHECKSUM_FILES+=("release-manifest.json" "release-manifest.json.sig")
else
    echo "==> Skipping Ed25519 signing (--unsigned)"
fi

(cd "$OUT" && shasum -a 256 "${CHECKSUM_FILES[@]}" > SHA256SUMS.txt)

{
    sed "s/{{VERSION}}/$VERSION/g" "$LB_DIR/docs/release/RELEASE_NOTES.md"
    echo
    echo "## Checksums (SHA-256)"
    echo
    echo '```'
    cat "$OUT/SHA256SUMS.txt"
    echo '```'
} > "$OUT/RELEASE_NOTES.md"

echo
echo "[+] Release artifacts in $OUT:"
ls -lh "$OUT"
echo
echo "Nothing was published."

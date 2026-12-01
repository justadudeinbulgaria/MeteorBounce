# Building MeteorBounce

This guide covers building the MeteorBounce Fabric mod JAR (Minecraft 26.2) and the optional Native C++20 acceleration library from source.

---

## 1. Prerequisites

- **Java Development Kit (JDK) 25** (Temurin, Azul, or Oracle OpenJDK).
- **Node.js 22+** and **npm** (for building and testing the Svelte 5 ClickGUI theme).
- **C++20 Compiler** (optional, for compiling the native library):
  - macOS: Apple Clang (`xcode-select --install`)
  - Linux: GCC 12+ or Clang 15+
  - Cross-compiling all platforms: [Zig](https://ziglang.org)

---

## 2. Compiling the Fabric Mod JAR

```bash
# Clone the repository
git clone https://github.com/justadudeinbulgaria/MeteorBounce.git
cd MeteorBounce/LiquidBounce

# Optionally run theme tests and type-check
cd src-theme
npm install
node --test tests/*.test.mjs
npx svelte-check --tsconfig ./tsconfig.json --fail-on-warnings
npm run build
cd ..

# Build the complete Fabric Mod JAR (runs compile, tests, detekt, ABI check)
./gradlew build

# Output artifact location:
# build/libs/meteorbounce-<version>.jar
```

### Running Tests & Static Analysis
```bash
./gradlew detekt checkKotlinAbi test
```

---

## 3. Full Release Pipeline (`build_release.sh`)

From the repository root:

```bash
# Community source build (unsigned — no maintainer private signing key needed)
./build_release.sh --online --unsigned
```

Maintainers signing an official release set `METEORBOUNCE_SIGNING_KEY` (or place their Ed25519 PKCS#8 private key at `$HOME/.config/meteorbounce/release-signing.key`, mode `0600`) and run `./build_release.sh`. The script automatically generates `release-manifest.json` + `release-manifest.json.sig` and verifies the signature against the public key pinned in `ReleaseVerifier.kt`.

---

## 4. Compiling the Native C++20 Library

The native engine provides SIMD raycasting, skeletal anatomical hotpoint generation, Baritone native chunk caching, elytra pathfinding, and Dear ImGui telemetry:

### On macOS (Universal arm64 + x86_64)
```bash
cd native
make clean
make all
./full_test_suite
```

### Cross-Compiling All Platforms with Zig
```bash
cd native
make cross ZIG=/path/to/zig        # outputs cross/<os>-<arch>/
```

Each cross-compiled binary can be verified with `native/tools/FfmCheck.java` under Linux containers or Wine:

```bash
# Linux (Docker or Apple container tool)
container run --rm --arch arm64 -v "$PWD/cross:/cross" debian:bookworm-slim /cross/linux-aarch64/full_test_suite
javac --release 25 -d cross tools/FfmCheck.java
container run --rm --arch arm64 -v "$PWD/cross:/cross" eclipse-temurin:25-jre \
    java --enable-native-access=ALL-UNNAMED -cp /cross FfmCheck /cross/linux-aarch64/libfrankenstein_native.so

# Windows (under Wine)
wine cross/windows-amd64/full_test_suite.exe
```

---

## 5. Launching in Development Environment

From the repository root:

```bash
# Incremental build and launch
./launch_test.sh

# Fast launch (skip compile if already built)
./launch_test.sh --skip-build

# Launch with custom memory allocation
./launch_test.sh --mem 6G
```

The CI workflow (`.github/workflows/build.yml`) builds the libraries natively on macOS, Linux, and Windows.

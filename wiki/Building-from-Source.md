# Building from Source

## Prerequisites

- **JDK 25** (Adoptium Temurin, Azul Zulu, or Oracle OpenJDK)
- **Node.js 22+** and **npm** (for building and testing the Svelte 5 theme)
- **Optional (Native C++20 SIMD library):**
  - macOS: Apple Clang (`xcode-select --install`)
  - Linux: GCC 12+ or Clang 15+
  - Multi-platform cross-compilation: [Zig](https://ziglang.org)

## Quick Build (Mod JAR Only)

```bash
git clone https://github.com/justadudeinbulgaria/MeteorBounce.git
cd MeteorBounce/LiquidBounce
./gradlew build
ls -lh build/libs/meteorbounce-*.jar
```

`./gradlew build` compiles the Svelte theme, Kotlin/Java sources, runs all JVM unit tests, runs `detekt`, verifies Kotlin binary compatibility (`checkKotlinAbi`), and outputs the Fabric JAR to `LiquidBounce/build/libs/`.

## Full Release Pipeline (`build_release.sh`)

To compile and test the native C++20 library (248 unit tests + optional Zig cross-compile), run all Svelte theme tests and `svelte-check --fail-on-warnings`, run a clean Gradle build, and generate the complete GPL-3.0 source archive and checksums:

```bash
./build_release.sh --online --unsigned
```

> Use `--unsigned` for community source builds — official Ed25519 signing requires the maintainer private key kept strictly outside the repository.

### Rebuilding Upstream Sandbox JARs

The pinned upstream commits are documented in [`UPSTREAM.md`](https://github.com/justadudeinbulgaria/MeteorBounce/blob/main/UPSTREAM.md). To rebuild `meteor-sandbox.jar`, `wurst-sandbox.jar`, and `baritone-fabric.jar` from upstream sources:

```bash
./tools/build_sandboxes.sh
```

## Running Tests

```bash
# Theme Node tests + Svelte typecheck
cd LiquidBounce/src-theme
node --test tests/*.test.mjs
npx svelte-check --tsconfig ./tsconfig.json --fail-on-warnings

# Native C++20 test suite (248 tests)
cd ../../native
make clean && make all && ./full_test_suite

# Gradle static analysis, ABI check, and JVM unit tests
cd ../LiquidBounce
./gradlew detekt checkKotlinAbi test
```

## Development Launch

```bash
./launch_test.sh             # incremental build + launch MC 26.2 dev client
./launch_test.sh --skip-build
./launch_test.sh --mem 6G
```

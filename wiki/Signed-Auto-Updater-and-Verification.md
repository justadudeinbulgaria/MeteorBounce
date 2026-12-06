# Signed Auto-Updater & Release Verification

MeteorBounce includes an **Ed25519 cryptographically signed auto-updater** so players can verify that every release comes genuinely from the official repository and has not been tampered with.

## Official Pinned Ed25519 Public Key

The client embeds the following X.509 SPKI Ed25519 public key in [`ReleaseVerifier.kt`](https://github.com/justadudeinbulgaria/MeteorBounce/blob/main/LiquidBounce/src/main/kotlin/net/ccbluex/liquidbounce/api/services/client/ReleaseVerifier.kt):

- **SPKI Base64:** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **SHA-256 Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`

## How Automatic Verification Works

1. **Isolated HTTPS Transport:** On startup, the updater queries `https://api.github.com/repos/justadudeinbulgaria/MeteorBounce/releases/latest` using a dedicated non-caching, non-redirecting OkHttp client (`Proxy.NO_PROXY`) that validates every redirect hop against exact GitHub HTTPS hosts (`github.com`, `api.github.com`, `*.githubusercontent.com`) and enforces strict byte limits.
2. **Signature First, Parse Second:** It downloads `release-manifest.json` (`<= 64 KiB`) and `release-manifest.json.sig` (`<= 1 KiB`) and verifies the 64-byte **Ed25519 signature over the exact raw UTF-8 manifest bytes** against the pinned public key *before* trusting any JSON field.
3. **Compatibility & SemVer Enforcement:**
   - Rejects draft or prerelease GitHub releases.
   - Verifies `repo == "justadudeinbulgaria/MeteorBounce"`, safe `jarName` (zero path traversal), and normalized GitHub release URLs.
   - Enforces **Minecraft `major.minor` compatibility** (`26.2` installs will never auto-install a future `26.3` release).
   - Enforces strict **SemVer 2.0.0** upgrade ordering (`manifest.version > currentVersion`).
4. **Verified Download & Safe Installation:**
   - Clicking **Install Update** on the Title Screen **Verified Genuine** banner streams the JAR into a temporary file capped at `manifest.jarSizeBytes` and checks exact file size + constant-time **SHA-256** (`MessageDigest.isEqual`) against the signed manifest.
   - Any mismatch immediately deletes the temporary file and leaves your installed JAR untouched.
   - **macOS / Linux (POSIX):** Deletes the old MeteorBounce JAR first and atomically moves the verified new JAR into `mods/`. Restart Minecraft to apply.
   - **Windows (Locked-JAR Safe Mode):** If Windows holds a file lock on the running JAR, MeteorBounce **never** drops a second JAR into `mods/` (which would cause a duplicate mod ID crash). Instead, it stages the verified JAR cleanly inside `mods/meteorbounce-updates/` and prompts you to close Minecraft and swap the JAR.
5. **Security Boundaries:**
   - `/api/v1/client/update*` is protected by `AuthPlugin` (including percent-encoded path decoding) so untrusted remote themes cannot query or trigger updates.
   - Pass `-Dmeteorbounce.disableUpdater=true` in JVM arguments to disable update checks completely.
   - `SelfDestruct` cancels active updates and wipes any session-installed JARs or `mods/meteorbounce-updates/`.

## Manual Verification CLI (Java 25)

You can manually verify any downloaded release archive using `tools/ReleaseSigner.java`:

```bash
java tools/ReleaseSigner.java verify \
  --pubkey "MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=" \
  --manifest release-manifest.json \
  --sig release-manifest.json.sig \
  --jar meteorbounce-0.41.0.jar
```

Expected output on a genuine release:
```text
VERIFIED_OK=true
KEY_FINGERPRINT_SHA256=SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2
VERSION=0.41.0
MINECRAFT_VERSION=26.2
JAR_NAME=meteorbounce-0.41.0.jar
```

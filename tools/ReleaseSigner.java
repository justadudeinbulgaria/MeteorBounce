import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Dependency-free Ed25519 release signing and verification CLI for MeteorBounce (JDK 25).
 *
 * Usage:
 *   java tools/ReleaseSigner.java keygen <privateKeyPath> [--force]
 *   java tools/ReleaseSigner.java sign --key <privateKeyPath> --jar <jarPath> --version <ver>
 *       --mc <mcVer> --repo <owner/repo> --out-dir <dir> [--notes <text>]
 *   java tools/ReleaseSigner.java verify --pubkey <spkiBase64> --manifest <manifestPath>
 *       --sig <sigPath> [--jar <jarPath>]
 *   java tools/ReleaseSigner.java sign-catalog --key <privateKeyPath> --catalog <catalogPath>
 *       [--sig <sigOut>] [--repo <owner/repo>]
 *   java tools/ReleaseSigner.java verify-catalog --pubkey <spkiBase64> --catalog <catalogPath>
 *       --sig <sigPath> [--repo <owner/repo>]
 */
public final class ReleaseSigner {

    private static final int ED25519_SIGNATURE_BYTES = 64;
    private static final String DEFAULT_REPO_SLUG = "justadudeinbulgaria/MeteorBounce";
    private static final String CATALOG_SCHEMA = "meteorbounce.companion-catalog.v1";
    private static final Set<String> SIGN_CATALOG_OPTIONS = Set.of("--key", "--catalog", "--sig", "--repo");
    private static final Set<String> VERIFY_CATALOG_OPTIONS = Set.of("--pubkey", "--catalog", "--sig", "--repo");
    private static final Pattern REPO_PATTERN = Pattern.compile("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$");
    private static final Pattern VERSION_PATTERN = Pattern.compile("^[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z.-]+)?$");
    private static final Pattern MC_PATTERN = Pattern.compile("^[0-9]+\\.[0-9]+(?:\\.[0-9]+)?$");
    private static final Pattern JAR_NAME_PATTERN = Pattern.compile("^meteorbounce-[0-9A-Za-z._-]+\\.jar$");
    private static final Pattern SHA256_PATTERN = Pattern.compile("^[0-9a-f]{64}$");

    private ReleaseSigner() {
    }

    public static void main(String[] args) {
        if (args.length == 0 || "-h".equals(args[0]) || "--help".equals(args[0])) {
            printUsage();
            System.exit(args.length == 0 ? 1 : 0);
        }

        try {
            switch (args[0]) {
                case "keygen" -> runKeygen(args);
                case "sign" -> runSign(args);
                case "verify" -> runVerify(args);
                case "sign-catalog" -> runSignCatalog(args);
                case "verify-catalog" -> runVerifyCatalog(args);
                default -> {
                    System.err.println("Unknown subcommand: " + args[0]);
                    printUsage();
                    System.exit(1);
                }
            }
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void printUsage() {
        System.out.println("""
            MeteorBounce Ed25519 Release Signer (JDK 25)
            Subcommands:
              keygen         <privateKeyPath> [--force]
              sign           --key <privateKeyPath> --jar <jarPath> --version <ver> --mc <mcVer> \\
                             --repo <owner/repo> --out-dir <dir> [--notes <text>]
              verify         --pubkey <spkiBase64> --manifest <manifestPath> --sig <sigPath> [--jar <jarPath>]
              sign-catalog   --key <privateKeyPath> --catalog <catalogPath> [--sig <sigOut>] [--repo <owner/repo>]
              verify-catalog --pubkey <spkiBase64> --catalog <catalogPath> --sig <sigPath> [--repo <owner/repo>]
            """);
    }

    private static void runKeygen(String[] args) throws IOException, GeneralSecurityException {
        if (args.length < 2) {
            throw new IllegalArgumentException("keygen requires <privateKeyPath>");
        }
        Path privateKeyPath = Path.of(args[1]).toAbsolutePath().normalize();
        boolean force = false;
        for (int i = 2; i < args.length; i++) {
            if ("--force".equals(args[i])) {
                force = true;
            } else {
                throw new IllegalArgumentException("Unknown option for keygen: " + args[i]);
            }
        }

        if (Files.exists(privateKeyPath) && !force) {
            throw new IllegalStateException(
                "Private key already exists at " + privateKeyPath + " (pass --force to overwrite)"
            );
        }

        Path parent = privateKeyPath.getParent();
        if (parent != null && !Files.exists(parent)) {
            createDirWithPerms(parent, "rwx------");
        }

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        KeyPair pair = kpg.generateKeyPair();

        String privBase64 = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        String pubBase64 = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        String fingerprint = sha256Hex(pair.getPublic().getEncoded());

        writeSecretFileAtomically(privateKeyPath, (privBase64 + "\n").getBytes(StandardCharsets.UTF_8), force);

        Path publicKeyPath = Path.of(privateKeyPath + ".pub");
        Files.writeString(publicKeyPath, pubBase64 + "\n", StandardCharsets.UTF_8);

        System.out.println("PRIVATE_KEY_PATH=" + privateKeyPath);
        System.out.println("PUBLIC_KEY_PATH=" + publicKeyPath);
        System.out.println("PUBLIC_KEY_SPKI_BASE64=" + pubBase64);
        System.out.println("KEY_FINGERPRINT_SHA256=SHA256:" + fingerprint);
    }

    private static void runSign(String[] args) throws IOException, GeneralSecurityException {
        Map<String, String> opts = parseOptions(args, 1);
        Path keyPath = Path.of(requireOption(opts, "--key")).toAbsolutePath().normalize();
        Path jarPath = Path.of(requireOption(opts, "--jar")).toAbsolutePath().normalize();
        String version = requireOption(opts, "--version").trim();
        String mcVersion = requireOption(opts, "--mc").trim();
        String repo = requireOption(opts, "--repo").trim();
        Path outDir = Path.of(requireOption(opts, "--out-dir")).toAbsolutePath().normalize();
        String notes = opts.getOrDefault("--notes", "MeteorBounce " + version + " for Minecraft " + mcVersion).trim();

        if (!REPO_PATTERN.matcher(repo).matches()) {
            throw new IllegalArgumentException("Invalid repo slug: " + repo);
        }
        if (!VERSION_PATTERN.matcher(version).matches()) {
            throw new IllegalArgumentException("Invalid SemVer version: " + version);
        }
        if (!MC_PATTERN.matcher(mcVersion).matches()) {
            throw new IllegalArgumentException("Invalid Minecraft version: " + mcVersion);
        }
        if (!Files.isRegularFile(jarPath)) {
            throw new IllegalArgumentException("JAR file not found: " + jarPath);
        }
        String jarName = jarPath.getFileName().toString();
        if (!JAR_NAME_PATTERN.matcher(jarName).matches() || jarName.contains("..")) {
            throw new IllegalArgumentException("Invalid JAR filename: " + jarName);
        }

        PrivateKey privateKey = loadPrivateKey(keyPath);
        long jarSizeBytes = Files.size(jarPath);
        if (jarSizeBytes <= 0L) {
            throw new IllegalArgumentException("JAR file is empty: " + jarPath);
        }
        String jarSha256 = sha256FileHex(jarPath);
        String releaseUrl = "https://github.com/" + repo + "/releases/tag/v" + version;
        String releasedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();

        String manifestJson = buildManifestJson(
            repo, version, mcVersion, jarName, jarSha256, jarSizeBytes, releaseUrl, releasedAt, notes
        );
        byte[] manifestBytes = manifestJson.getBytes(StandardCharsets.UTF_8);
        String sigBase64 = signEd25519(privateKey, manifestBytes);

        Files.createDirectories(outDir);
        Path manifestPath = outDir.resolve("release-manifest.json");
        Path sigPath = outDir.resolve("release-manifest.json.sig");
        Files.write(manifestPath, manifestBytes);
        Files.writeString(sigPath, sigBase64 + "\n", StandardCharsets.UTF_8);

        System.out.println("MANIFEST_PATH=" + manifestPath);
        System.out.println("SIGNATURE_PATH=" + sigPath);
        System.out.println("JAR_NAME=" + jarName);
        System.out.println("JAR_SIZE_BYTES=" + jarSizeBytes);
        System.out.println("JAR_SHA256=" + jarSha256);
    }

    private static void runVerify(String[] args) throws IOException, GeneralSecurityException {
        Map<String, String> opts = parseOptions(args, 1);
        String pubkeyBase64 = requireOption(opts, "--pubkey").trim();
        Path manifestPath = Path.of(requireOption(opts, "--manifest")).toAbsolutePath().normalize();
        Path sigPath = Path.of(requireOption(opts, "--sig")).toAbsolutePath().normalize();
        String jarOpt = opts.get("--jar");

        DecodedPublicKey decodedKey = decodePublicKey(pubkeyBase64);
        byte[] manifestBytes = Files.readAllBytes(manifestPath);
        verifyEd25519(decodedKey.publicKey(), manifestBytes, sigPath);

        String manifestText = new String(manifestBytes, StandardCharsets.UTF_8);
        Map<String, Object> manifest = parseFlatJsonObject(manifestText);
        Object schemaVersion = manifest.get("schemaVersion");
        if (!(schemaVersion instanceof Long l) || l != 1L) {
            throw new IllegalArgumentException("Unsupported manifest schemaVersion: " + schemaVersion);
        }
        String jarName = requireStringField(manifest, "jarName");
        String jarSha256 = requireStringField(manifest, "jarSha256");
        long jarSizeBytes = requireLongField(manifest, "jarSizeBytes");
        if (!JAR_NAME_PATTERN.matcher(jarName).matches() || jarName.contains("..")) {
            throw new IllegalArgumentException("Invalid manifest jarName: " + jarName);
        }
        if (!SHA256_PATTERN.matcher(jarSha256).matches()) {
            throw new IllegalArgumentException("Invalid manifest jarSha256: " + jarSha256);
        }

        if (jarOpt != null) {
            Path jarPath = Path.of(jarOpt).toAbsolutePath().normalize();
            if (!Files.isRegularFile(jarPath)) {
                throw new IllegalArgumentException("JAR file not found: " + jarPath);
            }
            long actualSize = Files.size(jarPath);
            if (actualSize != jarSizeBytes) {
                throw new IllegalStateException(
                    "JAR size mismatch: expected " + jarSizeBytes + " bytes, got " + actualSize
                );
            }
            byte[] expectedDigest = hexToBytes(jarSha256);
            byte[] actualDigest = sha256FileBytes(jarPath);
            if (!MessageDigest.isEqual(expectedDigest, actualDigest)) {
                throw new IllegalStateException("JAR SHA-256 mismatch for " + jarPath.getFileName());
            }
        }

        System.out.println("VERIFIED_OK=true");
        System.out.println("KEY_FINGERPRINT_SHA256=SHA256:" + sha256Hex(decodedKey.spkiBytes()));
        System.out.println("VERSION=" + requireStringField(manifest, "version"));
        System.out.println("MINECRAFT_VERSION=" + requireStringField(manifest, "minecraftVersion"));
        System.out.println("JAR_NAME=" + jarName);
    }

    private static void runSignCatalog(String[] args) throws IOException, GeneralSecurityException {
        Map<String, String> opts = parseOptions(args, 1);
        validateAllowedOptions(opts, SIGN_CATALOG_OPTIONS);

        Path keyPath = Path.of(requireOption(opts, "--key")).toAbsolutePath().normalize();
        Path catalogPath = Path.of(requireOption(opts, "--catalog")).toAbsolutePath().normalize();
        Path sigPath = opts.containsKey("--sig")
            ? Path.of(requireOption(opts, "--sig")).toAbsolutePath().normalize()
            : Path.of(catalogPath + ".sig");
        String expectedRepo = resolveRepoOption(opts);

        if (!Files.isRegularFile(catalogPath)) {
            throw new IllegalArgumentException("Catalog file not found: " + catalogPath);
        }

        byte[] catalogBytes = Files.readAllBytes(catalogPath);
        CatalogMetadata meta = validateCatalogBytes(catalogBytes, expectedRepo);
        PrivateKey privateKey = loadPrivateKey(keyPath);
        String sigBase64 = signEd25519(privateKey, catalogBytes);

        Path sigParent = sigPath.getParent();
        if (sigParent != null) {
            Files.createDirectories(sigParent);
        }
        Files.writeString(sigPath, sigBase64 + "\n", StandardCharsets.UTF_8);

        System.out.println("CATALOG_PATH=" + catalogPath);
        System.out.println("SIGNATURE_PATH=" + sigPath);
        System.out.println("REPO=" + meta.repo());
        System.out.println("CATALOG_VERSION=" + meta.catalogVersion());
        System.out.println("MOD_COUNT=" + meta.modCount());
    }

    private static void runVerifyCatalog(String[] args) throws IOException, GeneralSecurityException {
        Map<String, String> opts = parseOptions(args, 1);
        validateAllowedOptions(opts, VERIFY_CATALOG_OPTIONS);

        String pubkeyBase64 = requireOption(opts, "--pubkey").trim();
        Path catalogPath = Path.of(requireOption(opts, "--catalog")).toAbsolutePath().normalize();
        Path sigPath = Path.of(requireOption(opts, "--sig")).toAbsolutePath().normalize();
        String expectedRepo = resolveRepoOption(opts);

        if (!Files.isRegularFile(catalogPath)) {
            throw new IllegalArgumentException("Catalog file not found: " + catalogPath);
        }
        if (!Files.isRegularFile(sigPath)) {
            throw new IllegalArgumentException("Signature file not found: " + sigPath);
        }

        DecodedPublicKey decodedKey = decodePublicKey(pubkeyBase64);
        byte[] catalogBytes = Files.readAllBytes(catalogPath);

        // Always verify the Ed25519 signature over the exact UTF-8 bytes before parsing JSON.
        verifyEd25519(decodedKey.publicKey(), catalogBytes, sigPath);
        CatalogMetadata meta = validateCatalogBytes(catalogBytes, expectedRepo);

        System.out.println("VERIFIED_OK=true");
        System.out.println("KEY_FINGERPRINT_SHA256=SHA256:" + sha256Hex(decodedKey.spkiBytes()));
        System.out.println("REPO=" + meta.repo());
        System.out.println("CATALOG_VERSION=" + meta.catalogVersion());
        System.out.println("MOD_COUNT=" + meta.modCount());
    }

    private static String signEd25519(PrivateKey privateKey, byte[] payload) throws GeneralSecurityException {
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(privateKey);
        signer.update(payload);
        byte[] sigBytes = signer.sign();
        if (sigBytes.length != ED25519_SIGNATURE_BYTES) {
            throw new GeneralSecurityException("Unexpected Ed25519 signature length: " + sigBytes.length);
        }
        return Base64.getEncoder().encodeToString(sigBytes);
    }

    private static DecodedPublicKey decodePublicKey(String pubkeyBase64) throws GeneralSecurityException {
        byte[] spkiBytes = Base64.getDecoder().decode(pubkeyBase64);
        PublicKey publicKey = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(spkiBytes));
        return new DecodedPublicKey(spkiBytes, publicKey);
    }

    private static void verifyEd25519(PublicKey publicKey, byte[] payload, Path sigPath)
        throws IOException, GeneralSecurityException {
        String sigBase64 = Files.readString(sigPath, StandardCharsets.UTF_8).trim();
        byte[] sigBytes = Base64.getDecoder().decode(sigBase64);
        if (sigBytes.length != ED25519_SIGNATURE_BYTES) {
            throw new GeneralSecurityException(
                "Invalid Ed25519 signature length: expected 64 bytes, got " + sigBytes.length
            );
        }
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(publicKey);
        verifier.update(payload);
        if (!verifier.verify(sigBytes)) {
            throw new GeneralSecurityException("Ed25519 signature verification FAILED");
        }
    }

    private static String resolveRepoOption(Map<String, String> opts) {
        String repo = opts.containsKey("--repo") ? requireOption(opts, "--repo").trim() : DEFAULT_REPO_SLUG;
        if (!REPO_PATTERN.matcher(repo).matches()) {
            throw new IllegalArgumentException("Invalid repo slug: " + repo);
        }
        return repo;
    }

    private static CatalogMetadata validateCatalogBytes(byte[] catalogBytes, String expectedRepo)
        throws CharacterCodingException {
        if (catalogBytes.length == 0) {
            throw new IllegalArgumentException("Catalog file is empty");
        }
        String catalogText = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(catalogBytes))
            .toString();

        Map<String, Object> root = parseJsonObject(catalogText);
        String schema = requireStringField(root, "schema");
        if (!CATALOG_SCHEMA.equals(schema)) {
            throw new IllegalArgumentException("Unsupported catalog schema: " + schema);
        }
        String repo = requireStringField(root, "repo");
        if (!REPO_PATTERN.matcher(repo).matches() || !expectedRepo.equals(repo)) {
            throw new IllegalArgumentException(
                "Catalog repo mismatch: expected " + expectedRepo + ", got " + repo
            );
        }
        long catalogVersion = requireLongField(root, "catalogVersion");
        if (catalogVersion < 1L) {
            throw new IllegalArgumentException("Catalog catalogVersion must be >= 1, got " + catalogVersion);
        }
        Object modsObj = root.get("mods");
        if (!(modsObj instanceof List<?> mods)) {
            throw new IllegalArgumentException("Missing or non-array catalog field: mods");
        }
        for (int i = 0; i < mods.size(); i++) {
            if (!(mods.get(i) instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("Catalog mods[" + i + "] must be a JSON object");
            }
        }
        return new CatalogMetadata(repo, catalogVersion, mods.size());
    }

    private record DecodedPublicKey(byte[] spkiBytes, PublicKey publicKey) {
    }

    private record CatalogMetadata(String repo, long catalogVersion, int modCount) {
    }

    private static PrivateKey loadPrivateKey(Path keyPath) throws IOException, GeneralSecurityException {
        if (!Files.isRegularFile(keyPath)) {
            throw new IllegalArgumentException("Private key not found: " + keyPath);
        }
        String raw = Files.readString(keyPath, StandardCharsets.UTF_8).trim();
        byte[] pkcs8 = Base64.getDecoder().decode(raw);
        return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
    }

    private static void createDirWithPerms(Path dir, String posixPerms) throws IOException {
        try {
            Set<PosixFilePermission> perms = PosixFilePermissions.fromString(posixPerms);
            Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(perms));
            Files.setPosixFilePermissions(dir, perms);
        } catch (UnsupportedOperationException ignored) {
            Files.createDirectories(dir);
        }
    }

    private static void writeSecretFileAtomically(Path target, byte[] data, boolean force) throws IOException {
        Path parent = target.getParent();
        Path tmp = parent.resolve("." + target.getFileName() + ".tmp." + ProcessHandle.current().pid());
        try {
            Files.deleteIfExists(tmp);
            try {
                Set<PosixFilePermission> perms = PosixFilePermissions.fromString("rw-------");
                Files.createFile(tmp, PosixFilePermissions.asFileAttribute(perms));
            } catch (UnsupportedOperationException ignored) {
                Files.createFile(tmp);
            }
            Files.write(tmp, data);
            if (force) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } else {
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (FileAlreadyExistsException e) {
                    throw new IllegalStateException("Private key already exists at " + target, e);
                }
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String buildManifestJson(
        String repo,
        String version,
        String mcVersion,
        String jarName,
        String jarSha256,
        long jarSizeBytes,
        String releaseUrl,
        String releasedAt,
        String notes
    ) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\n");
        sb.append("  \"schemaVersion\": 1,\n");
        sb.append("  \"repo\": ").append(jsonString(repo)).append(",\n");
        sb.append("  \"version\": ").append(jsonString(version)).append(",\n");
        sb.append("  \"minecraftVersion\": ").append(jsonString(mcVersion)).append(",\n");
        sb.append("  \"jarName\": ").append(jsonString(jarName)).append(",\n");
        sb.append("  \"jarSha256\": ").append(jsonString(jarSha256)).append(",\n");
        sb.append("  \"jarSizeBytes\": ").append(jarSizeBytes).append(",\n");
        sb.append("  \"releaseUrl\": ").append(jsonString(releaseUrl)).append(",\n");
        sb.append("  \"releasedAt\": ").append(jsonString(releasedAt)).append(",\n");
        sb.append("  \"notes\": ").append(jsonString(notes)).append("\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String jsonString(String value) {
        StringBuilder out = new StringBuilder(value.length() + 16);
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
        return out.toString();
    }

    private static Map<String, Object> parseFlatJsonObject(String json) {
        return parseJsonObject(json);
    }

    private static Map<String, Object> parseJsonObject(String json) {
        JsonReader reader = new JsonReader(json);
        return reader.parseRootObject();
    }

    private static String requireStringField(Map<String, Object> obj, String key) {
        Object value = obj.get(key);
        if (!(value instanceof String s) || s.isEmpty()) {
            throw new IllegalArgumentException("Missing or non-string JSON field: " + key);
        }
        return s;
    }

    private static long requireLongField(Map<String, Object> obj, String key) {
        Object value = obj.get(key);
        if (!(value instanceof Long l)) {
            throw new IllegalArgumentException("Missing or non-integer JSON field: " + key);
        }
        return l;
    }

    private static Map<String, String> parseOptions(String[] args, int startIdx) {
        Map<String, String> opts = new HashMap<>();
        int i = startIdx;
        while (i < args.length) {
            String flag = args[i];
            if (!flag.startsWith("--") || i + 1 >= args.length) {
                throw new IllegalArgumentException("Expected --option <value>, got: " + flag);
            }
            opts.put(flag, args[i + 1]);
            i += 2;
        }
        return opts;
    }

    private static void validateAllowedOptions(Map<String, String> opts, Set<String> allowed) {
        for (String key : opts.keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException("Unknown option: " + key);
            }
        }
    }

    private static String requireOption(Map<String, String> opts, String key) {
        String value = opts.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing required option: " + key);
        }
        return value;
    }

    private static byte[] sha256FileBytes(Path path) throws IOException, GeneralSecurityException {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[65536];
        try (InputStream in = Files.newInputStream(path)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                md.update(buffer, 0, read);
            }
        }
        return md.digest();
    }

    private static String sha256FileHex(Path path) throws IOException, GeneralSecurityException {
        return bytesToHex(sha256FileBytes(path));
    }

    private static String sha256Hex(byte[] bytes) throws GeneralSecurityException {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return bytesToHex(md.digest(bytes));
    }

    private static String bytesToHex(byte[] bytes) {
        char[] hex = new char[bytes.length * 2];
        final char[] alphabet = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hex[i * 2] = alphabet[v >>> 4];
            hex[i * 2 + 1] = alphabet[v & 0x0F];
        }
        return new String(hex);
    }

    private static byte[] hexToBytes(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Invalid hex string");
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /** Minimal RFC 8259 JSON parser (objects, arrays, strings, numbers, booleans, null). */
    private static final class JsonReader {
        private static final int MAX_DEPTH = 64;
        private final String s;
        private int pos;
        private int depth;

        JsonReader(String s) {
            this.s = s;
        }

        Map<String, Object> parseRootObject() {
            skipWhitespace();
            Map<String, Object> root = parseObject();
            skipWhitespace();
            if (pos != s.length()) {
                throw new IllegalArgumentException("Trailing content after JSON object at position " + pos);
            }
            return root;
        }

        private Map<String, Object> parseObject() {
            enterNesting();
            try {
                expect('{');
                Map<String, Object> map = new LinkedHashMap<>();
                skipWhitespace();
                if (peek('}')) {
                    pos++;
                    return map;
                }
                while (true) {
                    skipWhitespace();
                    String key = parseString();
                    skipWhitespace();
                    expect(':');
                    skipWhitespace();
                    Object value = parseValue();
                    map.put(key, value);
                    skipWhitespace();
                    if (peek(',')) {
                        pos++;
                    } else if (peek('}')) {
                        pos++;
                        break;
                    } else {
                        throw new IllegalArgumentException("Expected ',' or '}' at position " + pos);
                    }
                }
                return map;
            } finally {
                depth--;
            }
        }

        private List<Object> parseArray() {
            enterNesting();
            try {
                expect('[');
                List<Object> list = new ArrayList<>();
                skipWhitespace();
                if (peek(']')) {
                    pos++;
                    return list;
                }
                while (true) {
                    skipWhitespace();
                    list.add(parseValue());
                    skipWhitespace();
                    if (peek(',')) {
                        pos++;
                    } else if (peek(']')) {
                        pos++;
                        break;
                    } else {
                        throw new IllegalArgumentException("Expected ',' or ']' at position " + pos);
                    }
                }
                return list;
            } finally {
                depth--;
            }
        }

        private void enterNesting() {
            if (++depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting exceeds maximum depth " + MAX_DEPTH);
            }
        }

        private Object parseValue() {
            if (pos >= s.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("Unsupported JSON value at position " + pos);
                }
            };
        }

        private Object parseLiteral(String literal, Object value) {
            if (!s.startsWith(literal, pos)) {
                throw new IllegalArgumentException("Invalid JSON literal at position " + pos);
            }
            pos += literal.length();
            return value;
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    if (pos >= s.length()) {
                        throw new IllegalArgumentException("Unterminated JSON escape");
                    }
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> out.append(esc);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (pos + 4 > s.length()) {
                                throw new IllegalArgumentException("Invalid \\u escape");
                            }
                            int code = Integer.parseInt(s.substring(pos, pos + 4), 16);
                            pos += 4;
                            out.append((char) code);
                        }
                        default -> throw new IllegalArgumentException("Invalid JSON escape: \\" + esc);
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("Unescaped control character in JSON string");
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) {
                pos++;
            }
            if (pos >= s.length()) {
                throw new IllegalArgumentException("Invalid JSON number at position " + start);
            }
            if (s.charAt(pos) == '0') {
                pos++;
                if (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    throw new IllegalArgumentException("Leading zero in JSON number at position " + start);
                }
            } else if (s.charAt(pos) >= '1' && s.charAt(pos) <= '9') {
                consumeDigits();
            } else {
                throw new IllegalArgumentException("Invalid JSON number at position " + start);
            }

            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                if (!consumeDigits()) {
                    throw new IllegalArgumentException("Missing fraction digits in JSON number at position " + start);
                }
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) {
                    pos++;
                }
                if (!consumeDigits()) {
                    throw new IllegalArgumentException("Missing exponent digits in JSON number at position " + start);
                }
            }
            String raw = s.substring(start, pos);
            if (isFloat) {
                return Double.valueOf(Double.parseDouble(raw));
            }
            return Long.valueOf(Long.parseLong(raw));
        }

        private boolean consumeDigits() {
            int start = pos;
            while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                pos++;
            }
            return pos > start;
        }

        private void skipWhitespace() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private void expect(char expected) {
            if (pos >= s.length() || s.charAt(pos) != expected) {
                throw new IllegalArgumentException("Expected '" + expected + "' at position " + pos);
            }
            pos++;
        }

        private boolean peek(char expected) {
            return pos < s.length() && s.charAt(pos) == expected;
        }
    }
}

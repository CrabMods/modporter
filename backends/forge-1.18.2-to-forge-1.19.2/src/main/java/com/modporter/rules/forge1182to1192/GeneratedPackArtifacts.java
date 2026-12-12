package com.modporter.rules.forge1182to1192;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/**
 * Explicit operator pins, outside the input project. The two observed JARs are data,
 * not a Groovy interpreter, a proof of provenance, or an executable class path.
 */
final class GeneratedPackArtifacts {
    private static final int MAX_FILE = 4 * 1024 * 1024;
    private static final int MAX_TOTAL = 32 * 1024 * 1024;
    private static final int MAX_COUNT = 8192;
    private static final String MAIN = "src/main/resources";
    private static final String GENERATED = "src/generated/resources";
    static final String PATH = MAIN + "/pack.mcmeta";

    private GeneratedPackArtifacts() {}

    record Edit(String before, String after, int line, int blocks) {}

    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }

    static byte[] read(Path file, int limit) throws IOException {
        check(Files.isRegularFile(file, NOFOLLOW_LINKS) && file.equals(file.toRealPath()), "Non-physical input");
        long size = Files.size(file);
        check(size >= 1 && size <= limit, "Empty or oversized input");
        try (var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] content = in.readNBytes((int)size + 1);
            check(content.length == size, "Input changed during review");
            return content;
        }
    }

    static String sha(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private static String text(byte[] content) throws IOException {
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
    }

    static String lines(byte[] content) throws IOException {
        String result = text(content).replace("\r\n", "\n");
        check(result.indexOf('\r') == -1 && result.indexOf('\0') == -1, "Invalid text line ending");
        return result;
    }

    private static void checkBuild(Path root, String buildPin, String propertiesPin) throws Exception {
        byte[] bytes = read(root.resolve("build.gradle"), 512 * 1024);
        check(sha(bytes).equals(buildPin), "Unreviewed build script");
        Path properties = root.resolve("gradle.properties");
        check(propertiesPin.equals("-") ? Files.notExists(properties, NOFOLLOW_LINKS)
                : sha(read(properties, 65536)).equals(propertiesPin), "Unreviewed build properties");
        for (String other : Set.of("settings.gradle", "settings.gradle.kts", "build.gradle.kts", "buildSrc",
                "build-logic", "gradle/libs.versions.toml")) {
            check(Files.notExists(root.resolve(other), NOFOLLOW_LINKS), "Multiple build owners");
        }
        // These checks reject known different layouts. They do not infer arbitrary Groovy semantics.
        int declarations = 0;
        for (String raw : lines(bytes).split("\n")) {
            String line = raw.strip();
            if (line.startsWith("//")) continue;
            if (line.matches("sourceSets\\.main\\.resources\\s*\\{\\s*srcDir\\s+['\"]src/generated/resources['\"]\\s*}")) {
                declarations++;
            } else {
                check(!line.matches(".*\\b(srcDirs?|setSrcDirs|processResources|sourceSets\\.main\\.resources|"
                        + "resources\\.src|duplicatesStrategy|exclude|include|filter|expand|zipTree|from|rename)\\b.*"),
                        "Nonstandard packing or resource transforms");
            }
        }
        check(declarations == 1, "Generated resource declaration missing or ambiguous");
    }

    private static final class Names {
        final Set<String> entries = new HashSet<>();
        final Set<String> files = new HashSet<>();
        final Map<String,String> casing = new HashMap<>();
        final Set<String> directories = new HashSet<>();

        void add(String name, boolean directory) {
            check(entries.size() < MAX_COUNT && name.length() <= 512
                    && entries.add(name), "Duplicate or oversized entry");
            String[] segments = name.split("/", -1);
            check(segments.length <= 32, "Excessive resource path depth");
            String path = "";
            for (int i = 0; i < segments.length; ++i) {
                String part = segments[i];
                check(part.equals(".cache") || part.matches("[a-zA-Z0-9_$][a-zA-Z0-9_.$-]*")
                        && !part.endsWith("."), "Unsafe resource name");
                path += (i == 0 ? "" : "/") + part;
                String prev = casing.putIfAbsent(path.toLowerCase(Locale.ROOT), path);
                check(prev == null || prev.equals(path), "Case alias");
                if (directory || i + 1 < segments.length) {
                    check(!files.contains(path), "File/directory conflict");
                    directories.add(path);
                } else {
                    check(!directories.contains(path), "File/directory conflict");
                    files.add(path);
                }
            }
        }
    }

    private static Map<String,byte[]> resources(Path dir, Names shared) throws IOException {
        check(Files.isDirectory(dir, NOFOLLOW_LINKS) && dir.equals(dir.toRealPath()), "Unowned resource root");
        Map<String,byte[]> result = new HashMap<>();
        int total = 0;
        try (var walk = Files.walk(dir, 34)) {
            var iter = walk.iterator();
            while (iter.hasNext()) {
                Path file = iter.next();
                if (file.equals(dir)) continue;
                String name = dir.relativize(file).toString().replace(file.getFileSystem().getSeparator(), "/");
                if (Files.isDirectory(file, NOFOLLOW_LINKS)) {
                    // Main and generated trees may share prefixes, but never a payload.
                    if (!shared.entries.contains(name)) shared.add(name, true);
                    else check(!shared.files.contains(name), "Overlapping resource paths");
                } else {
                    shared.add(name, false);
                    byte[] bytes = read(file, MAX_FILE);
                    total += bytes.length;
                    check(total <= MAX_TOTAL, "Oversized resource set");
                    result.put(name, bytes);
                }
            }
        }
        return result;
    }

    private static void checkManifest(byte[] bytes, String config) throws IOException {
        var seen = new HashSet<String>();
        String[] records = lines(bytes).stripTrailing().split("\n");
        check(records[0].equals("Manifest-Version: 1.0"), "Nonstandard manifest");
        for (String record : records) {
            if (config != null && record.equals("MixinConfigs: " + config)) {
                check(seen.add("MixinConfigs"), "Duplicate mixin declaration");
                continue;
            }
            check(record.matches("(Manifest-Version|(?:Implementation|Specification)-(?:Title|Version|Vendor|Timestamp)): [ -~]+")
                    && seen.add(record.substring(0, record.indexOf(':'))), "Custom or duplicate manifest entry");
        }
        check(config == null || seen.contains("MixinConfigs"), "Missing mixin declaration");
    }

    private static Map<String,byte[]> jar(Path file, String pin, boolean release, MixinBootstrapResources scope) throws Exception {
        check(sha(read(file, MAX_TOTAL)).equals(pin), "Stale artifact digest");
        var names = new Names();
        var payload = new HashMap<String,byte[]>();
        boolean classes = false;
        int total = 0;
        try (var zip = new ZipFile(file.toFile(), UTF_8)) {
            var iter = zip.entries();
            while (iter.hasMoreElements()) {
                var entry = iter.nextElement();
                String name = entry.getName();
                if (entry.isDirectory()) {
                    check(entry.getSize() == 0, "Directory has payload");
                    names.add(name.substring(0, name.length() - 1), true);
                    continue;
                }
                names.add(name, false);
                long size = entry.getSize();
                check(size > 0 && size <= MAX_FILE && (total += (int)size) <= MAX_TOTAL, "Unbounded packaged payload");
                try (var in = zip.getInputStream(entry)) {
                    byte[] bytes = in.readNBytes((int)size + 1);
                    var crc = new CRC32();
                    crc.update(bytes);
                    check(size == bytes.length && crc.getValue() == entry.getCrc(), "Corrupt packaged payload");
                    if (name.equals("META-INF/MANIFEST.MF")) {
                        checkManifest(bytes, scope == null ? null : scope.config());
                    } else if (name.endsWith(".class")) {
                        check(release && !name.matches("(?i)(assets|data|META-INF)/.*")
                                && name.matches("(?:[a-zA-Z_$][a-zA-Z0-9_$]*/)+[a-zA-Z_$][a-zA-Z0-9_$]*\\.class")
                                && size >= 8 && ByteBuffer.wrap(bytes).getInt() == 0xcafebabe,
                                "Unexpected bytecode in resource surface");
                        if (scope != null) scope.observe(name, bytes);
                        classes = true;
                    } else {
                        payload.put(name, bytes);
                    }
                }
            }
        }
        check(names.files.contains("META-INF/MANIFEST.MF") && classes == release,
                "Expected separate release and resources-only artifacts");
        check(sha(read(file, MAX_TOTAL)).equals(pin), "Artifact changed during review");
        return payload;
    }

    private static void layout(Path src, Set<String> allowed) throws IOException {
        check(src.equals(src.toRealPath()), "Indirect source root");
        try (var children = Files.list(src)) {
            check(children.allMatch(child -> Files.isDirectory(child, NOFOLLOW_LINKS)
                    && allowed.contains(child.getFileName().toString())), "Unexpected source root");
        }
    }

    static Edit review(Path project, String evidence) throws Exception {
        return review(project, evidence, false);
    }

    static Edit review(Path project, String evidence, boolean bootstrap) throws Exception {
        Path root = project.toAbsolutePath().normalize();
        check(root.equals(root.toRealPath()), "Indirect project root");
        String[] fields = evidence.split("\t", -1);
        boolean bound = bootstrap && fields.length == 14 && fields[0].equals("return-v1");
        if (bound) fields = Arrays.copyOfRange(fields, 1, fields.length);
        check(fields.length == (bound ? 13 : 6) && fields[0].matches("[a-f0-9]{64}") && fields[2].matches("[a-f0-9]{64}"),
                "Expected two external artifacts and build pins");
        Path release = Path.of(fields[1]);
        Path stage = Path.of(fields[3]);
        check(release.isAbsolute() && stage.isAbsolute() && release.equals(release.toRealPath())
                && stage.equals(stage.toRealPath()) && !release.startsWith(root) && !stage.startsWith(root)
                && !Files.isSameFile(stage, release), "Evidence must be distinct, canonical, and external");
        checkBuild(root, fields[4], fields[5]);
        layout(root.resolve("src"), Set.of("main", "generated"));
        layout(root.resolve("src/main"), Set.of("java", "resources"));
        var names = new Names();
        var main = resources(root.resolve(MAIN), names);
        var staged = jar(stage, fields[2], false, null);
        if (bootstrap) {
            check(Files.notExists(root.resolve("src/generated"), NOFOLLOW_LINKS), "Unexpected generated root");
            var scope = MixinBootstrapResources.bind(root, main);
            var packed = jar(release, fields[0], true, scope);
            var edit = scope.review(main, packed, staged);
            if (bound) scope.checkReturn(root, fields);
            return edit;
        }
        layout(root.resolve("src/generated"), Set.of("resources"));
        var generated = resources(root.resolve(GENERATED), names);
        var original = jar(release, fields[0], true, null);
        check(staged.keySet().equals(names.files) && original.keySet().equals(names.files)
                && main.containsKey("pack.mcmeta"), "Resource paths differ across source, release, or stage");
        for (var entry : staged.entrySet()) {
            String name = entry.getKey();
            byte[] bytes = entry.getValue();
            byte[] old = original.get(name);
            check(Arrays.equals(bytes, old) || (name.endsWith(".json") || name.equals(".cache/cache")
                    || name.equals("META-INF/mods.toml")) && lines(bytes).equals(lines(old)),
                    "Release does not match staged resources");
            if (!name.equals("pack.mcmeta")) {
                check(Arrays.equals(bytes, main.getOrDefault(name, generated.get(name))), "Stale staged resources");
            }
        }
        int blocks = GeneratedBlockGraph.validate(main, generated);
        return GeneratedBlockGraph.metadata(staged.get("pack.mcmeta"), main.get("pack.mcmeta"), blocks);
    }

    static void publish(Path project, String evidence, Edit expected) throws Exception {
        publish(project, evidence, expected, false);
    }

    static void publish(Path project, String evidence, Edit expected, boolean bootstrap) throws Exception {
        Path file = project.toAbsolutePath().normalize().resolve(PATH);
        check(expected.equals(review(project, evidence, bootstrap)), "Evidence or metadata changed during planning");
        Path temp = Files.createTempFile(file.getParent(), ".metadata-", ".tmp");
        try {
            Files.writeString(temp, expected.after(), UTF_8, NOFOLLOW_LINKS);
            if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(file, NOFOLLOW_LINKS));
            }
            check(text(read(file, MAX_FILE)).equals(expected.before()), "Metadata changed before publication");
            Files.move(temp, file, REPLACE_EXISTING, ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}

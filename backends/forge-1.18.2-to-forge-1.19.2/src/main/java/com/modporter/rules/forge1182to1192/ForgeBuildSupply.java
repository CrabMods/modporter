package com.modporter.rules.forge1182to1192;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.util.Map.entry;

/**
 * Physical input roles of the reviewed single-project ForgeGradle 5 profile.
 * These are publisher files, not fingerprints of a consumer or an author project.
 * The caller supplies the independent manifest digest; the build cannot opt itself in.
 */
final class ForgeBuildSupply {
    private ForgeBuildSupply() {}

    static final String LAYOUT = "81c8543ce4c5e6a0e26266bdb84219b1dfe883eeebbc78892118bd939d874604";
    private static final Map<String, String> DIGESTS = Map.ofEntries(
        entry("forge-gradle", "b53aef4a7e222f9b283ca40b6e8b69dde20b8a7e569cae4d8e5e9eb8b43395ac"),
        entry("mixin-gradle", "61d4dd3a40eeaf126ac9c5ffdea74c284dfcb34a38baa256f7c99d023a0a04a9"),
        entry("userdev-40.0.36", "0f3a75c6a3a20362b4ea03fb0d2d5c2e5da3d6f4073b7e00564bcce873c3b51a"),
        entry("userdev-40.3.0", "6bb791a22476810fd4d7e63dafa4ec0c41a916a62f35b727498bee68c33c3aec"),
        entry("userdev-43.5.0", "89b19584bab2300a7097bfada757802433ae963b8cbe5b9fa4776ba7cf648c40"),
        entry("scripts-source", "4ed5f6d9d5901562c43cb94825a570bf6dfaca2e6f47f16c994911bf0ffa4307"),
        entry("scripts-target", "08b13ff6198c0080b682b4bd3470f1e76a5983b8dfc5f484a39b8b37f1df76b9"),
        entry("documentation-processor", "fa47fedb0d9efd72625c205080ff0052e20db8ee45012c3e4fdc120d8d56cf99"),
        entry("documentation-annotations", "ac5b076c14c802c2f52b7bab3d5171b4e208183b5e6f184a24acbd7b3fad9682"),
        entry("jei-source", "2a385da4c950cba00c25ff55b250cff5fa4f36fbc71d8d6cf737d26fdd1788bd"),
        entry("jei-common-api", "9fcd511403b409cdfc8e842e3f62d66e4d4c3c6c9fe2f4284919b4ca9848ab61"),
        entry("jei-forge-api", "2fe9dcd7bbbf513f3122eb8b5f5fd3e901de7776a711ec7eb13b0645a2394597"),
        entry("jei-runtime", "dc81ba6506182d27efc46727200458aa284bdaca60ff1dd4976b19d3e818f76a"),
        entry("jei-config", "cffdc93443ca82ab2d414958a24c766ae0b0dc1dc1e9fda943cb20005a8313d0"),
        entry("legacy-layout", LAYOUT)
    );

    static void check(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    static String utf8(byte[] bytes) throws IOException {
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    static byte[] read(Path file, int max) throws IOException {
        check(file.isAbsolute() && file.equals(file.toRealPath()) && Files.isRegularFile(file, NOFOLLOW_LINKS)
                && Files.size(file) <= max, "Indirect or invalid input");
        try (var stream = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(max + 1);
            check(bytes.length <= max, "Oversized input");
            return bytes;
        }
    }

    static void inventory(Path project, String digest, Path list, Set<String> required) throws Exception {
        check(!list.startsWith(project) && digest.matches("[a-f0-9]{64}"), "External inventory required");
        byte[] raw = read(list, 65536);
        check(sha(raw).equals(digest), "Unapproved inventory");
        var lines = utf8(raw).lines().toList();
        check(lines.size() == required.size(), "Unexpected number of build roles");
        var found = new HashSet<String>();
        for (String line : lines) {
            String[] pair = line.split("\t", -1);
            check(pair.length == 2 && required.contains(pair[0]) && found.add(pair[0]), "Unknown or repeated build role");
            Path jar = Path.of(pair[1]);
            check(!jar.startsWith(project) && !jar.equals(list), "Build inputs must be external");
            check(sha(read(jar, 16 * 1024 * 1024)).equals(DIGESTS.get(pair[0])), "Unexpected artifact for build role");
        }
        check(found.equals(required), "Missing build roles");
    }
}

package com.modporter.rules.forge1182to1192;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Independent full userdev pairs. These pins do not broaden the older projection-only profiles. */
final class NamedResourceClasspath {
    static final String ORIGINAL = "a70cf894186ece0f106af81339ff93bc53250e92ce03a5eadb32744e70adde34";
    private static final String ORIGINAL_ROLES = "f84e478df29c63ba26abd2df88dbaa8b61921749f15d9b96ef16e2f36c22712b";
    private static final int ORIGINAL_COUNT = 79;
    static final String OLD = "eb9a1d21baa1c1e97813be474d66f27e1da908c177e8aeb831290a357fe35bba";
    static final String TARGET = "03abb3b7f7ebbf59ecd1dbf2c2c0321e8918168a2bc90842c930864fc30ed7f2";
    private static final String OLD_ROLES = "1393437b269f3c08df95b5d7812a71de96752280c09b39c86e3eccbc4c2209ac";
    private static final String TARGET_ROLES = "0f003ccbac2a8e6c5ff7567c0de2168ddd51157035fd210b1404b864ff6ded22";
    private static final String OLD_CT = "4ed5f6d9d5901562c43cb94825a570bf6dfaca2e6f47f16c994911bf0ffa4307";
    private static final String TARGET_CT = "08b13ff6198c0080b682b4bd3470f1e76a5983b8dfc5f484a39b8b37f1df76b9";
    private static final String OLD_JEI = "2a385da4c950cba00c25ff55b250cff5fa4f36fbc71d8d6cf737d26fdd1788bd";
    private static final String TARGET_JEI = "9fcd511403b409cdfc8e842e3f62d66e4d4c3c6c9fe2f4284919b4ca9848ab61";
    private static final String TARGET_FORGE_API = "2fe9dcd7bbbf513f3122eb8b5f5fd3e901de7776a711ec7eb13b0645a2394597";

    record Pair(List<Path> old, List<Path> target, boolean hasJei, boolean hasCraftTweaker) {}
    private record Side(List<Path> classpath, boolean ct, boolean jei) {}

    static Pair admit(String evidence) throws Exception {
        var fields = evidence.split("\t", -1);
        check(fields.length == 4, "Two explicit named userdev compiler manifests are required");
        var old = admit(Path.of(fields[1]), fields[0], true);
        var target = admit(Path.of(fields[3]), fields[2], false);
        check(old.ct == target.ct && old.jei == target.jei, "Unpaired vendor dependencies");
        return new Pair(old.classpath, target.classpath, old.jei, old.ct);
    }
    // A third graph is admitted only for original attribution. It is never appended to another
    // classpath, and cannot supply the factory checked on the intermediate API.
    static List<Path> admitOriginal(String evidence, Pair bridge) throws Exception {
        var fields = evidence.split("\t", -1);
        check(fields.length == 2, "Expected a single pinned original manifest digest and path");
        var source = admit(Path.of(fields[1]), fields[0], true, ORIGINAL_COUNT, ORIGINAL, ORIGINAL_ROLES);
        check(source.ct == bridge.hasCraftTweaker() && source.jei == bridge.hasJei(),
            "Original vendor roles must match both transformation roles");
        return source.classpath;
    }
    private static Side admit(Path file, String expected, boolean old) throws Exception {
        return admit(file, expected, old, old ? 84 : 101, old ? OLD : TARGET, old ? OLD_ROLES : TARGET_ROLES);
    }
    private static Side admit(Path file, String expected, boolean old, int size, String sdk, String roles)
            throws Exception {
        check(physical(file) && Files.size(file) <= 65536 && expected.matches("[0-9a-f]{64}"),
            "Invalid named userdev manifest");
        byte[] raw;
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) { raw = in.readNBytes(65537); }
        var text = new String(raw, StandardCharsets.UTF_8);
        check(raw.length <= 65536 && sha(raw).equals(expected) &&
            Arrays.equals(raw, text.getBytes(StandardCharsets.UTF_8)) && text.endsWith("\n") && !text.contains("\r"),
            "Invalid named compiler manifest encoding or digest");
        var rows = text.lines().toList();
        check(rows.size() >= size && rows.size() <= size + (old ? 2 : 3), "Unexpected named compiler operand count");
        var pins = new ArrayList<String>();
        var paths = new ArrayList<Path>();
        for (var row : rows) {
            var pair = row.split("\t", -1);
            check(pair.length == 2 && pair[0].matches("[0-9a-f]{64}"), "Invalid named compiler row");
            pins.add(pair[0]);
            paths.add(Path.of(pair[1]));
        }
        // The digest is over the LF-terminated SHA-256 of each stock JAR, in Gradle's resolved order.
        String sequence = String.join("\n", pins.subList(0, size)) + "\n";
        check(pins.get(0).equals(sdk) && sha(sequence.getBytes(StandardCharsets.US_ASCII)).equals(roles),
            "Unverified stock compiler sequence");
        int i = size;
        boolean ct = i < pins.size() && pins.get(i).equals(old ? OLD_CT : TARGET_CT);
        if (ct) i++;
        boolean jei = i < pins.size() && pins.get(i).equals(old ? OLD_JEI : TARGET_JEI);
        if (jei) {
            i++;
            if (!old) check(i < pins.size() && pins.get(i++).equals(TARGET_FORGE_API), "Missing Forge JEI role");
        }
        check(i == pins.size(), "Unknown or reordered named compiler operands");
        byte[] buf = new byte[65536];
        for (int n = 0; n < paths.size(); n++) {
            var p = paths.get(n);
            check(physical(p) && Files.size(p) < 32_000_000, "Nonphysical named compiler operand");
            var md = MessageDigest.getInstance("SHA-256");
            try (var in = Files.newInputStream(p, LinkOption.NOFOLLOW_LINKS)) {
                for (int read; (read = in.read(buf)) >= 0;) md.update(buf, 0, read);
            }
            check(HexFormat.of().formatHex(md.digest()).equals(pins.get(n)), "Changed named compiler operand");
        }
        return new Side(List.copyOf(paths), ct, jei);
    }
    /** The opt-in compatibility role is target-only, never an extra source or SDK. */
    static Path itemRuntime(String evidence) throws Exception {
        final String expected = "81c8543ce4c5e6a0e26266bdb84219b1dfe883eeebbc78892118bd939d874604";
        final int size = 7928;
        var fields = evidence.split("\t", -1);
        check(fields.length == 2 && fields[0].equals(expected),
            "Expected the exact legacy JEI item layout runtime and an absolute path");
        var jar = Path.of(fields[1]);
        check(physical(jar) && jar.toString().equals(fields[1]) && jar.getFileName().toString().endsWith(".jar")
            && Files.size(jar) == size, "Missing or nonphysical legacy JEI item layout runtime");
        try (var in = Files.newInputStream(jar, LinkOption.NOFOLLOW_LINKS)) {
            var bytes = in.readNBytes(size + 1);
            check(bytes.length == size && sha(bytes).equals(expected), "Changed legacy JEI item layout runtime");
        }
        return jar;
    }
    private static boolean physical(Path p) throws Exception {
        return p.isAbsolute() && p.normalize().equals(p) && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) &&
            p.toRealPath().equals(p);
    }
    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}

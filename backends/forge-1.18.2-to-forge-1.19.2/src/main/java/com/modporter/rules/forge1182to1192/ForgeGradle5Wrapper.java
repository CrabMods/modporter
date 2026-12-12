package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static com.modporter.rules.forge1182to1192.ForgeBuildSupply.*;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * A closed, inert wrapper surface. Neither Port nor this verifier runs a
 * launcher, follows its distribution URL, rewrites a pin or changes a file.
 */
final class ForgeGradle5Wrapper {
    // Gradle 7.3.3, clean wrapper task, --gradle-version 7.4 --distribution-type bin.
    private static final String POSIX = "f96a757581fe5292465e3f3393380bd11fd8086d450b92e7c693da6513f583fe";
    private static final String WINDOWS = "af835f98787e9269af5a046edcb821a592fed372139df7b947b471a63cfc236b";
    private static final String BOOT = "33ad4583fd7ee156f533778736fa1b4940bd83b433934d1cc4e9f608e99a6a89";
    private static final String PROPERTIES = "0a1603bb2c5851d1ae3c3202459acc9e1f0ee06a77300ee2b15b82e77f2b1b82";
    private static final String PREFIX = "stock-wrapper-1:";
    private static final List<String> FILES = List.of("gradlew", "gradlew.bat",
        "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties");

    private ForgeGradle5Wrapper() {}

    static void review(Path root, String pin) throws Exception {
        check(pin.matches(PREFIX + "[0-9a-f]{64}"), "Invalid wrapper pin");
        Path gradle = root.resolve("gradle");
        exactChildren(root, true, Set.of("gradle", "gradlew", "gradlew.bat"));
        exactChildren(gradle, false, Set.of("wrapper"));
        exactChildren(gradle.resolve("wrapper"), false, Set.of("gradle-wrapper.jar", "gradle-wrapper.properties"));
        var ledger = new StringBuilder();
        for (String file : FILES) {
            byte[] bytes = read(root.resolve(file), 65536);
            String original = sha(bytes);
            boolean known = switch (file) {
                // The generated template's only non-ASCII characters are in comments.
                // Permit a reversible legacy rendering of that exact template only.
                case "gradlew" -> original.equals(POSIX) ||
                    sha(new String(bytes, ISO_8859_1).getBytes(UTF_8)).equals(POSIX);
                case "gradlew.bat" -> original.equals(WINDOWS) ||
                    sha(utf8(bytes).replace("\n", "\r\n").getBytes(UTF_8)).equals(WINDOWS);
                case "gradle/wrapper/gradle-wrapper.jar" -> original.equals(BOOT);
                case "gradle/wrapper/gradle-wrapper.properties" -> original.equals(PROPERTIES);
                default -> false;
            };
            check(known, "Unreviewed wrapper component");
            ledger.append(original).append("  ").append(file).append('\n');
        }
        check(pin.equals(PREFIX + sha(ledger.toString().getBytes(UTF_8))), "Wrapper bytes changed");
    }

    private static void exactChildren(Path path, boolean launchersOnly, Set<String> required) throws Exception {
        check(path.equals(path.toRealPath()) && Files.isDirectory(path, NOFOLLOW_LINKS), "Indirect wrapper path");
        var remaining = new HashSet<>(required);
        try (var entries = Files.newDirectoryStream(path)) {
            for (Path item : entries) {
                String name = item.getFileName().toString();
                String lower = name.toLowerCase(Locale.ROOT);
                if (launchersOnly && !lower.equals("gradle") && !lower.startsWith("gradlew")) continue;
                check(remaining.remove(name), "Unexpected wrapper entry");
            }
        }
        check(remaining.isEmpty(), "Missing wrapper component");
    }
}

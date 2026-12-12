package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import static com.modporter.rules.forge1182to1192.ForgeBuildSupply.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** Review the three physical inputs of one root, then replace only build.gradle. */
final class ForgeGradle5Files {
    private static final String MODS = "META-INF/mods.toml";
    private static final int MAX_BUILD = 192 * 1024;

    private ForgeGradle5Files() {}

    static ForgeGradle5Model.Plan review(Path project, String evidence, boolean layout) throws Exception {
        Path root = project.toAbsolutePath().normalize();
        check(root.equals(root.toRealPath()), "Indirect project root");
        String[] parts = evidence.split("\t", -1);
        check(parts.length == 5 || parts.length == 6, "Expected build properties metadata and inventory pins");
        if (parts.length == 6) {
            ForgeGradle5Wrapper.review(root, parts[5]);
        } else {
            check(Files.notExists(root.resolve("gradle"), NOFOLLOW_LINKS), "Additional owner or transformer");
        }
        for (String other : Set.of("settings.gradle", "settings.gradle.kts", "build.gradle.kts", "buildSrc",
                "build-logic", "src/generated/resources/" + MODS,
                "src/main/resources/META-INF/accesstransformer.cfg", "src/generated/resources/META-INF/accesstransformer.cfg")) {
            check(Files.notExists(root.resolve(other), NOFOLLOW_LINKS), "Additional owner or transformer");
        }
        byte[] script = read(root.resolve("build.gradle"), MAX_BUILD);
        check(sha(script).equals(parts[0]), "Unreviewed build script");
        Path properties = root.resolve("gradle.properties");
        if (parts[1].equals("-")) {
            check(Files.notExists(properties, NOFOLLOW_LINKS), "Unexpected build properties");
        } else {
            byte[] raw = read(properties, 65536);
            check(sha(raw).equals(parts[1]), "Unreviewed build properties");
            var keys = new java.util.HashSet<String>();
            for (String row : utf8(raw).lines().toList()) {
                String code = row.strip();
                if (code.isEmpty() || code.startsWith("#")) continue;
                check(code.matches("org\\.gradle\\.(?:daemon=(?:true|false)|jvmargs=-Xmx[1-9][0-9]{0,4}[gGmM])")
                    && keys.add(code.substring(0, code.indexOf('='))), "Unsupported build properties");
            }
        }
        byte[] metadata = read(root.resolve("src/main/resources/" + MODS), 65536);
        check(sha(metadata).equals(parts[2]), "Unreviewed loader metadata");
        metadata(utf8(metadata));
        var edit = ForgeGradle5Model.plan(utf8(script), layout);
        inventory(root, parts[3], Path.of(parts[4]), edit.roles());
        return edit;
    }

    // This profile does not widen or guess version ranges. A narrow dependency,
    // unknown loader, extra dependency table or second mod requires separate review.
    private static void metadata(String source) {
        Map<String, String> header = new HashMap<>(), mod = new HashMap<>(), current = header;
        Map<String, String> ranges = new HashMap<>();
        boolean literal = false;
        var entry = Pattern.compile("([A-Za-z][A-Za-z0-9_]*)\\s*=\\s*(?:\"([^\"\\\\]*)\"|(true|false))");
        for (String raw : source.lines().toList()) {
            String line = raw.strip();
            if (literal) {
                if (line.equals("'''")) literal = false;
                else check(!raw.contains("'''"), "Ambiguous description end");
                continue;
            }
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.equals("[[mods]]")) {
                check(current == header, "Expected one loader owner");
                current = mod;
            } else if (line.startsWith("[[")) {
                check(current != header && mod.containsKey("modId")
                    && line.equals("[[dependencies." + mod.get("modId") + "]]"), "Foreign loader dependency");
                if (current != mod) dependency(current, ranges);
                current = new HashMap<>();
            } else if (line.matches("description\\s*=\\s*'''")) {
                check(current == mod && current.put("description", "") == null, "Duplicate mod description");
                literal = true;
            } else {
                var matcher = entry.matcher(line);
                check(matcher.matches(), "Unsupported loader syntax");
                String key = matcher.group(1);
                String string = matcher.group(2);
                check((key.equals("mandatory") ? string == null : string != null)
                    && current.put(key, string == null ? matcher.group(3) : string) == null,
                    "Duplicate or untyped loader property");
            }
        }
        check(!literal && current != header && "javafml".equals(header.get("modLoader"))
            && mod.getOrDefault("modId", "").matches("[a-z][a-z0-9_]{1,63}"), "Unverified loader owner");
        check(Set.of("modLoader", "loaderVersion", "license", "issueTrackerURL").containsAll(header.keySet())
            && Set.of("modId", "version", "displayName", "displayURL", "updateJSONURL", "logoFile", "authors",
                "credits", "description").containsAll(mod.keySet()), "Unsupported loader keys");
        if (current != mod) dependency(current, ranges);
        check(openMajor(header.get("loaderVersion")) && openMajor(ranges.get("forge"))
            && Set.of("[1.18,)", "[1.18.2,)").contains(ranges.getOrDefault("minecraft", "")),
            "Platform range excludes a reviewed endpoint");
    }

    private static boolean openMajor(String value) {
        return value != null && value.matches("\\[(?:[1-9]|[1-3][0-9]|40),\\)");
    }

    private static void dependency(Map<String, String> table, Map<String, String> ranges) {
        String id = table.getOrDefault("modId", "");
        check(table.keySet().equals(Set.of("modId", "mandatory", "versionRange", "ordering", "side"))
            && (id.equals("forge") || id.equals("minecraft")) && table.get("mandatory").equals("true")
            && table.get("ordering").equals("NONE") && table.get("side").equals("BOTH")
            && ranges.put(id, table.get("versionRange")) == null, "Unreviewed loader constraint");
    }

    static void publish(Path root, String evidence, ForgeGradle5Model.Plan planned) throws Exception {
        Path target = root.toAbsolutePath().normalize().resolve("build.gradle");
        Path temp = Files.createTempFile(target.getParent(), ".fg5-", ".tmp");
        try {
            Files.writeString(temp, planned.after(), NOFOLLOW_LINKS);
            if (target.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(target, NOFOLLOW_LINKS));
            }
            check(review(root, evidence, planned.layout()).equals(planned)
                && utf8(read(target, MAX_BUILD)).equals(planned.before()), "Build changed before publication");
            Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}

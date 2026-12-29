package com.modporter.rules.neoforge2612to1211;

import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Change only the centrally pinned official Gradle ZIP and its checksum in a canonical wrapper. */
final class NeoBackportGradleWrapper {
    private static final String URL = "distributionUrl";
    private static final String SUM = "distributionSha256Sum";
    private static final Set<String> KEYS = Set.of(URL, SUM, "distributionBase", "distributionPath",
        "zipStoreBase", "zipStorePath", "networkTimeout", "validateDistributionUrl");
    private static final Pattern LINE = Pattern.compile("[ \\t]*([A-Za-z][A-Za-z0-9]*)([ \\t]*=[ \\t]*)(.*)");
    private static final Pattern VERSION = Pattern.compile("[0-9]+(?:\\.[0-9]+){1,2}");
    private static final Pattern SHA256 = Pattern.compile("[a-f0-9]{64}");
    private NeoBackportGradleWrapper() {}

    record Pin(String version, String digest) {
        Pin {
            require(VERSION.matcher(Objects.requireNonNull(version)).matches(), "invalid Gradle profile version");
            require(SHA256.matcher(Objects.requireNonNull(digest)).matches(), "invalid Gradle profile checksum");
        }
        String url() { return "https://services.gradle.org/distributions/gradle-" + version + "-bin.zip"; }
    }

    /** A deliberately limited canonical subset: duplicate/ambiguous keys and custom behavior are left for proof. */
    static String rewrite(String text, Pin source, Pin target) {
        require(!source.equals(target), "source and target Gradle profiles are the same");
        require(text.length() <= 16_384, "Gradle wrapper properties exceed the supported size");
        require(text.codePoints().allMatch(c -> c == '\r' || c == '\n' || c == '\t' || c >= 0x20 && c <= 0x7e),
            "non-ASCII or control character in Gradle wrapper properties");
        String[] parts = text.split("(?<=\\n)|(?<=\\r)(?!\\n)", -1);
        var read = new TreeMap<String, String>();
        var out = new StringBuilder(text.length());
        for (String p : parts) {
            int a = p.length();
            while (a > 0 && (p.charAt(a - 1) == '\n' || p.charAt(a - 1) == '\r')) a--;
            String line = p.substring(0, a), ending = p.substring(a);
            String clean = line.stripLeading();
            if (clean.isEmpty() || clean.startsWith("#") || clean.startsWith("!")) {
                out.append(p);
                continue;
            }
            var entry = LINE.matcher(line);
            require(entry.matches(), "unrecognized Gradle wrapper property");
            String k = entry.group(1);
            require(KEYS.contains(k), "unsupported Gradle wrapper property: " + k);
            String value = entry.group(3);
            require(!value.isEmpty() && value.equals(value.stripTrailing()), "empty or trailing-space Gradle wrapper value: " + k);
            require(read.putIfAbsent(k, value) == null, "ambiguous repeated Gradle wrapper property: " + k);
            String next = switch (k) {
                case URL -> {
                    boolean escaped = value.startsWith("https\\:");
                    String effective = escaped ? "https:" + value.substring(7) : value;
                    require(effective.equals(source.url()), "wrapper is not bound to the exact official source distribution");
                    yield escaped ? "https\\:" + target.url().substring(6) : target.url();
                }
                case SUM -> {
                    require(value.equals(source.digest()), "wrapper checksum does not bind the exact source distribution");
                    yield target.digest();
                }
                case "distributionBase", "zipStoreBase" -> { require(value.equals("GRADLE_USER_HOME"), "custom Gradle wrapper cache base"); yield value; }
                case "distributionPath", "zipStorePath" -> { require(value.equals("wrapper/dists"), "custom Gradle wrapper cache path"); yield value; }
                case "networkTimeout" -> { require(value.matches("[1-9][0-9]{0,7}"), "invalid Gradle wrapper timeout"); yield value; }
                case "validateDistributionUrl" -> { require(value.equals("true"), "explicit disable of wrapper distribution validation"); yield value; }
                default -> throw new AssertionError(k);
            };
            out.append(line, 0, entry.start(3)).append(next).append(ending);
        }
        require(read.keySet().containsAll(Set.of(URL, SUM)), "canonical wrapper requires URL and checksum pins");
        // Cross-check real Java Properties semantics, including comments/escapes and line continuations.
        var before = load(text);
        var after = load(out.toString());
        require(before.size() == read.size() && source.url().equals(before.getProperty(URL)) &&
            source.digest().equals(before.getProperty(SUM)), "Java wrapper source interpretation disagrees");
        require(after.size() == read.size() && target.url().equals(after.getProperty(URL)) &&
            target.digest().equals(after.getProperty(SUM)), "Java wrapper target interpretation disagrees");
        for (var value : read.entrySet()) if (!value.getKey().equals(URL) && !value.getKey().equals(SUM)) {
            require(value.getValue().equals(before.getProperty(value.getKey())) &&
                value.getValue().equals(after.getProperty(value.getKey())), "unrelated Gradle wrapper property changed");
        }
        return out.toString();
    }

    private static Properties load(String text) {
        var properties = new Properties();
        try { properties.load(new java.io.StringReader(text)); }
        catch (java.io.IOException impossible) { throw new IllegalArgumentException("cannot read Gradle wrapper properties", impossible); }
        return properties;
    }

    private static void require(boolean condition, String problem) {
        if (!condition) throw new IllegalArgumentException(problem);
    }
}

package com.modporter.rules.fabric1171to1182;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One side of an authenticated Yarn v2 pair. Descriptors in the table are intermediary. */
public final class YarnNames {
    public record Side(List<Path> classpath, YarnNames names) {}
    record Member(String owner, String name, String descriptor) {}
    private static final Pattern REFERENCE = Pattern.compile("L([^;]+);");
    private final Map<String, String> ids = new HashMap<>();
    private final Map<String, String> names = new HashMap<>();
    private final Map<Member, String> memberIds = new HashMap<>();
    private final Map<Member, String> memberNames = new HashMap<>();

    YarnNames(Reader input) throws IOException {
        var lines = new BufferedReader(input);
        if (!"tiny\t2\t0\tintermediary\tnamed".equals(lines.readLine())) {
            throw new IllegalArgumentException("Expected Yarn Tiny v2 intermediary -> named");
        }
        String owner = null;
        for (String line; (line = lines.readLine()) != null;) {
            if (line.startsWith("c\t")) {
                String[] row = line.split("\t", -1);
                if (row.length != 3) throw new IllegalArgumentException("Bad Yarn class row");
                owner = row[1];
                unique(ids, row[2], owner);
                unique(names, owner, row[2]);
            } else if (line.startsWith("\tm\t") || line.startsWith("\tf\t")) {
                String[] row = line.split("\t", -1);
                if (owner == null || row.length != 5 || row[2].isBlank()) {
                    throw new IllegalArgumentException("Bad Yarn member row");
                }
                unique(memberIds, new Member(owner, row[4], row[2]), row[3]);
                unique(memberNames, new Member(owner, row[3], row[2]), row[4]);
            }
        }
        if (ids.isEmpty()) throw new IllegalArgumentException("Empty Yarn class namespace");
    }

    private static <K> void unique(Map<K,String> map, K key, String value) {
        if (value.isBlank() || map.putIfAbsent(key, value) != null) {
            throw new IllegalArgumentException("Ambiguous Yarn binding: " + key);
        }
    }

    private static <K> String required(Map<K,String> map, K key) {
        String value = map.get(key);
        if (value == null) throw new IllegalArgumentException("Missing Yarn binding: " + key);
        return value;
    }

    String id(String binary) { return required(ids, binary); }
    String named(String identity) { return required(names, identity); }

    String intermediary(String descriptor) {
        return REFERENCE.matcher(descriptor).replaceAll(match -> {
            String type = match.group(1);
            String bound = type.startsWith("net/minecraft/") ? id(type) : type;
            return Matcher.quoteReplacement("L" + bound + ";");
        });
    }

    Member identity(String binary, String member, String descriptor) {
        String owner = id(binary);
        String sig = intermediary(descriptor);
        return new Member(owner, required(memberIds, new Member(owner, member, sig)), sig);
    }

    String named(Member identity) { return required(memberNames, identity); }
}

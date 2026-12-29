package com.modporter.names1201;

import javax.lang.model.SourceVersion;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.jar.JarFile;

/** Restricted Tiny v2 projection. Both SDKs must name the very same locked mapping artifact. */
final class PairedNames {
    static final String ROOT = "META-INF/modporter/1.20.1/";
    static final String MC = "net/minecraft/";
    record Key(String owner, String name, String descriptor) {}
    private final Map<String, String> classes = new HashMap<>();
    private final Map<Key, Key> members = new HashMap<>();
    private final Set<String> sourceClasses, targetClasses;
    private final Set<String> incomingMethods = new HashSet<>(), incomingFields = new HashSet<>();

    boolean canCapture(String name, boolean method) {
        return (method ? incomingMethods : incomingFields).contains(name);
    }

    static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }

    private static String sha(Path p) throws IOException {
        try (var stream = new DigestInputStream(Files.newInputStream(p, LinkOption.NOFOLLOW_LINKS),
                MessageDigest.getInstance("SHA-256"))) {
            stream.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(stream.getMessageDigest().digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Inventory(Set<String> classes, Path table) {}
    private static Inventory inspect(List<Path> jars) throws IOException {
        Set<String> classes = new HashSet<>();
        Path table = null;
        for (Path p : jars) {
            require(p.toRealPath().equals(p), "Indirect SDK artifact");
            try (var jar = new JarFile(p.toFile())) {
                var entries = jar.entries();
                while (entries.hasMoreElements()) {
                    var name = entries.nextElement().getName();
                    if (name.equals(ROOT + "names.tiny")) {
                        require(table == null && !p.equals(jars.get(0)), "Ambiguous mapping artifact");
                        table = p;
                    }
                    if (name.startsWith(MC) && name.endsWith(".class"))
                        require(classes.add(name.substring(0, name.length() - 6)), "Duplicate Minecraft definition " + name);
                    require(!name.startsWith("META-INF/versions/") || !name.contains("/" + MC),
                            "Version-dependent Minecraft definition");
                }
            }
        }
        require(table != null && !classes.isEmpty(), "Missing paired Minecraft SDK or names.tiny");
        return new Inventory(classes, table);
    }

    PairedNames(List<Path> source, List<Path> target, boolean fromYarn) throws IOException {
        var a = inspect(source);
        var b = inspect(target);
        sourceClasses = a.classes();
        targetClasses = b.classes();
        require(a.table().equals(b.table()), "SDKs name different mapping artifacts");
        try (var jar = new JarFile(a.table().toFile())) {
            require(jar.size() == 2 && jar.getEntry(ROOT + "pair") != null, "Invalid mapping artifact");
            var binding = "1.20.1+build.10\n" + sha((fromYarn ? source : target).get(0)) + "\n" +
                    sha((fromYarn ? target : source).get(0)) + "\n";
            try (var in = jar.getInputStream(jar.getEntry(ROOT + "pair"))) {
                require(Arrays.equals(in.readAllBytes(), binding.getBytes(StandardCharsets.UTF_8)), "Wrong mapping build or SDK pair");
            }
            try (var reader = new BufferedReader(new InputStreamReader(jar.getInputStream(jar.getEntry(ROOT + "names.tiny")),
                    StandardCharsets.UTF_8.newDecoder()))) {
                read(reader, fromYarn);
            }
        }
    }

    private void read(BufferedReader reader, boolean forward) throws IOException {
        require("tiny\t2\t0\tyarn\tmojang".equals(reader.readLine()), "Unexpected Tiny namespaces");
        var inverse = new HashSet<String>();
        var pending = new ArrayList<String[]>();
        String owner = null;
        for (String line; (line = reader.readLine()) != null;) {
            String[] x = line.split("\t", -1);
            if (x.length == 3 && x[0].equals("c")) {
                for (String value : List.of(x[1], x[2]))
                    require(value.startsWith(MC) && SourceVersion.isName(value.replace('/', '.')) && !value.contains("."),
                            "Malformed internal class name");
                owner = x[1];
                require(classes.put(owner, x[2]) == null && inverse.add(x[2]), "Ambiguous class mapping " + owner);
            } else {
                require(owner != null && x.length == 5 && x[0].isEmpty() &&
                        x[1].equals(x[2].startsWith("(") ? "m" : "f"), "Invalid Tiny member");
                for (String name : List.of(x[3], x[4]))
                    require(SourceVersion.isIdentifier(name) && !SourceVersion.isKeyword(name), "Invalid member name");
                x[0] = owner;
                pending.add(x);
            }
        }
        require(!classes.isEmpty() && !pending.isEmpty(), "Empty mapping table");
        var destinations = new HashSet<Key>();
        for (var x : pending) {
            var yarn = new Key(x[0], x[3], x[2]);
            var mojang = new Key(classes.get(x[0]), x[4], descriptor(x[2]));
            if (!yarn.name().equals(mojang.name())) {
                var incoming = x[2].startsWith("(") ? incomingMethods : incomingFields;
                incoming.add((forward ? mojang : yarn).name());
            }
            require(members.put(forward ? yarn : mojang, forward ? mojang : yarn) == null &&
                    destinations.add(forward ? mojang : yarn), "Ambiguous member mapping " + yarn);
        }
        if (!forward) {
            var copy = Map.copyOf(classes);
            classes.clear();
            copy.forEach((y, m) -> classes.put(m, y));
        }
    }

    String type(String name) {
        String mapped = classes.get(name);
        require(mapped != null && sourceClasses.contains(name) && targetClasses.contains(mapped),
                "Missing class mapping or SDK definition " + name);
        return mapped;
    }

    Key member(Key key) {
        type(key.owner());
        Key mapped = members.get(key);
        require(mapped != null, "Missing member mapping " + key);
        return mapped;
    }

    String descriptor(String value) {
        var out = new StringBuilder();
        int i = 0;
        boolean method = value.startsWith("(");
        if (method) { out.append('('); i++; }
        boolean result = !method;
        while (i < value.length()) {
            if (!result && value.charAt(i) == ')') {
                out.append(')');
                result = true;
                i++;
                continue;
            }
            int start = i;
            while (i < value.length() && value.charAt(i) == '[') { out.append('['); i++; }
            require(i < value.length(), "Truncated descriptor");
            char c = value.charAt(i++);
            out.append(c);
            if (c == 'L') {
                int end = value.indexOf(';', i);
                require(end > i, "Malformed descriptor");
                String name = value.substring(i, end);
                require(!name.contains(".") && SourceVersion.isName(name.replace('/', '.')), "Malformed class descriptor");
                String mapped = name.startsWith(MC) ? classes.get(name) : name;
                require(mapped != null, "Missing descriptor mapping " + name);
                out.append(mapped).append(';');
                i = end + 1;
            } else require("BCDFIJSZ".indexOf(c) >= 0 || method && result && c == 'V' && start + 1 == i,
                    "Invalid JVM type");
            if (result) {
                require(i == value.length(), "Trailing JVM descriptor input");
                return out.toString();
            }
        }
        throw new IllegalArgumentException("Incomplete JVM descriptor");
    }
}

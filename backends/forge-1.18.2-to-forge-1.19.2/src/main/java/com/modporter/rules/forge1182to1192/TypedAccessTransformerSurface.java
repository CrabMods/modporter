package com.modporter.rules.forge1182to1192;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Read-only review. Equal exact members do not prove production FML loaded an AT. */
final class TypedAccessTransformerSurface {
    private static final String[] ROLE_SHA = {
        "3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5",
        "17161b701085fa6cae3947c9aab68f00ce5aa6bedd184f7fdc8b95f991cb18fb",
        "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b",
        "9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7",
    };
    private static final long MAX_ROLE_BYTES = 128L * 1024 * 1024;
    private static final int MAX_ROWS = 1024;
    record Directive(int line, String access, String owner, String token, String descriptor) {}
    record Finding(int line, boolean stable, String detail) {}
    private record Key(String owner, String token, String descriptor) {}
    private record Pair(String owner, String member) {}
    private record Member(String owner, int classFlags, String name, String descriptor, String signature, int flags, List<String> exceptions) {}

    static List<Finding> review(byte[] cfg, String evidence) throws Exception {
        String[] args = evidence.split("\\t", -1);
        if (args.length != ROLE_SHA.length) throw new IllegalArgumentException("Expected exactly four ordered SDK/mapping files");
        Path[] paths = new Path[args.length];
        var unique = new HashSet<Path>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].isEmpty()) throw new IllegalArgumentException("Missing ordered Forge SDK/mapping role");
            var path = Path.of(args[i]);
            if (!path.isAbsolute() || !path.equals(path.normalize()) || !Files.isRegularFile(path, NOFOLLOW_LINKS) ||
                !unique.add(path.toRealPath()) || Files.size(path) > MAX_ROLE_BYTES || !ROLE_SHA[i].equals(digest(path))) {
                throw new IllegalArgumentException("Wrong identity, order, or type for Forge SDK/mapping role " + (i + 1));
            }
            paths[i] = path;
        }
        List<Finding> out = new ArrayList<>();
        var rows = parse(cfg, out);
        Map<Key, Pair> a = bindings(paths[1], rows), b = bindings(paths[3], rows);
        try (var old = new ZipFile(paths[0].toFile()); var target = new ZipFile(paths[2].toFile())) {
            for (var d : rows) {
                var key = new Key(d.owner(), d.token(), d.descriptor());
                var x = member(old, a.get(key), d.descriptor());
                var y = member(target, b.get(key), d.descriptor());
                boolean stable = x != null && x.equals(y);
                var site = d.access() + " " + d.owner().replace('/', '.') + " " + d.token() + Objects.toString(d.descriptor(), "");
                out.add(new Finding(d.line(), stable, stable ? site + " resolves to the same named owner, member ABI and access flags" :
                    site + " has no exact matching old/target member ABI and access flags"));
            }
        }
        for (int i = 0; i < paths.length; i++)
            if (!ROLE_SHA[i].equals(digest(paths[i]))) throw new IllegalArgumentException("Forge SDK/mapping changed during review");
        return out.stream().sorted(java.util.Comparator.comparingInt(Finding::line)).toList();
    }

    static List<Directive> parse(byte[] cfg, List<Finding> findings) throws Exception {
        if (cfg.length > 128 * 1024) throw new IllegalArgumentException("Access transformer file exceeds review limit");
        var s = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(cfg)).toString();
        var out = new ArrayList<Directive>();
        var counts = new HashMap<Key, Integer>();
        String[] lines = s.split("\\r?\\n", -1);
        if (lines.length > MAX_ROWS) throw new IllegalArgumentException("Too many access transformer lines");
        for (int i = 0; i < lines.length; i++) {
            var original = lines[i];
            if (original.indexOf('\r') >= 0 || original.indexOf(0) >= 0)
                throw new IllegalArgumentException("Unsupported control character in access transformer file");
            var body = original.split("#", 2)[0].strip();
            if (body.isEmpty()) continue;
            var parts = body.split("[ \\t]+");
            if (parts.length != 3 || !parts[0].matches("(public|protected|default|private)([+-]f)?") ||
                !parts[1].matches("net\\.minecraft(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+") ||
                !(parts[2].matches("f_[0-9]+_") || parts[2].matches("m_[0-9]+_\\([^#()]*\\)[^#()]+"))) {
                findings.add(new Finding(i + 1, false, "Unproved directive (only exact Minecraft SRG fields/methods are reviewed)"));
                continue;
            }
            int start = parts[2].indexOf('(');
            var d = new Directive(i + 1, parts[0], parts[1].replace('.', '/'),
                start == -1 ? parts[2] : parts[2].substring(0, start), start == -1 ? null : parts[2].substring(start));
            var k = new Key(d.owner(), d.token(), d.descriptor());
            counts.merge(k, 1, Integer::sum);
            out.add(d);
        }
        return out.stream().filter(d -> {
            if (counts.get(new Key(d.owner(), d.token(), d.descriptor())) == 1) return true;
            findings.add(new Finding(d.line(), false, "Repeated directive; precedence is not inferred"));
            return false;
        }).toList();
    }

    private static Map<Key, Pair> bindings(Path path, List<Directive> rows) throws IOException {
        var desired = new HashSet<Key>();
        for (var d : rows) desired.add(new Key(d.owner(), d.token(), d.descriptor()));
        var out = new HashMap<Key, Pair>();
        try (var r = Files.newBufferedReader(path)) {
            if (!"tsrg2 left right".equals(r.readLine())) throw new IllegalArgumentException("Unsupported official mapping format");
            String oldOwner = "", newOwner = "";
            for (String line; (line = r.readLine()) != null;) {
                if (line.isEmpty() || line.startsWith("\t\t")) continue;
                boolean member = line.charAt(0) == '\t';
                var v = line.strip().split(" +");
                if (!member) {
                    oldOwner = v.length == 2 ? v[0] : "";
                    newOwner = v.length == 2 ? v[1] : "";
                    continue;
                }
                if (v.length != 2 && v.length != 3) continue;
                var k = new Key(oldOwner, v[0], v.length == 3 ? v[1] : null);
                if (desired.contains(k) && out.putIfAbsent(k, new Pair(newOwner, v[v.length - 1])) != null)
                    throw new IllegalArgumentException("Duplicate owner/member in official mapping");
            }
        }
        return out;
    }

    private static Member member(ZipFile z, Pair p, String descriptor) throws IOException {
        if (p == null || p.owner().isEmpty()) return null;
        var e = z.getEntry(p.owner() + ".class");
        if (e == null || e.getSize() < 0 || e.getSize() >= 8L * 1024 * 1024) return null;
        var findings = new ArrayList<Member>();
        try (var read = z.getInputStream(e)) {
            new ClassReader(read).accept(new ClassVisitor(Opcodes.ASM9) {
                private String owner;
                private int classFlags;
                @Override public void visit(int version, int access, String name, String signature, String parent, String[] interfaces) {
                    owner = name;
                    classFlags = access;
                }
                @Override public FieldVisitor visitField(int flags, String n, String d, String sig, Object value) {
                    if (descriptor == null && p.member().equals(n)) findings.add(new Member(owner, classFlags, n, d, sig, flags, List.of()));
                    return null;
                }
                @Override public MethodVisitor visitMethod(int flags, String n, String d, String sig, String[] exceptions) {
                    if (p.member().equals(n) && d.equals(descriptor)) findings.add(new Member(owner, classFlags, n, d, sig, flags, exceptions == null ? List.of() : List.of(exceptions)));
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        return findings.size() == 1 && p.owner().equals(findings.get(0).owner()) ? findings.get(0) : null;
    }

    private static String digest(Path file) throws Exception {
        var sha = MessageDigest.getInstance("SHA-256");
        try (var stream = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] b = new byte[64 * 1024];
            for (int n; (n = stream.read(b)) != -1;) sha.update(b, 0, n);
        }
        return HexFormat.of().formatHex(sha.digest());
    }
}


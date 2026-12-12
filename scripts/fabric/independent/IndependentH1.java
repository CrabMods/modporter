import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;

import net.fabricmc.mappingio.*;
import net.fabricmc.mappingio.tree.MemoryMappingTree;
import net.fabricmc.mappingio.adapter.*;
import net.fabricmc.mappingio.format.MappingFormat;
import net.fabricmc.tinyremapper.*;

/**
 * Offline independent builder. Only Fabric's authenticated tool JARs are
 * executable. The project and game are class-file data, not a plugin path.
 */
public final class IndependentH1 {
    private static void require(boolean value, String reason) throws IOException {
        if (!value) throw new IOException(reason);
    }

    private static void mappings(Path client, Path names, Path intermediary, Path dest) throws IOException {
        var original = new MemoryMappingTree();
        MappingReader.read(names, MappingFormat.PROGUARD_FILE, original);
        require(original.getDstNamespaces().size() == 1, "unrecognized official mappings");
        String from = original.getSrcNamespace(), to = original.getDstNamespaces().getFirst();
        var tree = new MemoryMappingTree();
        original.accept(new MappingSourceNsSwitch(
                new MappingNsRenamer(tree, Map.of(to, "obf", from, "named")), to));
        try (var jar = new ZipFile(intermediary.toFile());
             var stream = new InputStreamReader(jar.getInputStream(jar.getEntry("mappings/mappings.tiny")),
                                                 StandardCharsets.UTF_8)) {
            MappingReader.read(stream, new MappingNsRenamer(tree, Map.of("official", "obf")));
        }
        require(tree.getSrcNamespace().equals("obf") &&
                tree.getDstNamespaces().equals(List.of("named", "intermediary")), "unexpected game namespaces");

        // The mapping download omits many inherited methods. Filling them
        // with identity names first would force an incorrect override.
        var transport = TinyRemapper.newRemapper().threads(2)
                .withMappings(TinyUtils.createMappingProvider(tree, "obf", "intermediary")).build();
        int count = 0;
        try {
            transport.readClassPath(client);
            var remapper = transport.getEnvironment().getRemapper();
            int ns = tree.getNamespaceId("intermediary");
            for (var owner : tree.getClasses()) {
                for (var field : owner.getFields()) if (field.getDstName(ns) == null) {
                    String name = remapper.mapFieldName(owner.getSrcName(), field.getSrcName(), field.getSrcDesc());
                    if (!name.equals(field.getSrcName())) {
                        field.setDstName(name, ns);
                        count++;
                    }
                }
                for (var method : owner.getMethods()) if (method.getDstName(ns) == null) {
                    String name = remapper.mapMethodName(owner.getSrcName(), method.getSrcName(), method.getSrcDesc());
                    if (!name.equals(method.getSrcName())) {
                        method.setDstName(name, ns);
                        count++;
                    }
                }
            }
        } finally {
            transport.finish();
        }
        require(count > 0 && !Files.exists(dest), "missing inheritance or stale output");
        try (var sink = MappingWriter.create(dest, MappingFormat.TINY_2_FILE)) {
            // The remaining holes (e.g. constructors) use real obfuscated
            // names, never a made-up intermediary mapping.
            tree.accept(new MappingNsCompleter(new MappingSourceNsSwitch(
                    new MappingDstNsReorder(sink, "intermediary"), "named"),
                    Map.of("intermediary", "obf", "named", "obf")));
        }
        System.out.println("resolved_inherited=" + count);
    }

    private static void remap(Path source, Path output, Path mappings, Path processor, Path game) throws IOException {
        require(!Files.exists(output), "stale independent archive");
        var remapper = TinyRemapper.newRemapper().threads(2)
                .withMappings(TinyUtils.createTinyMappingProvider(mappings, "named", "intermediary"))
                .withMappings(TinyUtils.createTinyMappingProvider(processor, "named", "intermediary")).build();
        try (var consumer = new OutputConsumerPath.Builder(output).build()) {
            consumer.addNonClassFiles(source);
            remapper.readClassPath(game);
            remapper.readInputs(source);
            remapper.apply(consumer);
        } finally {
            remapper.finish();
        }
    }


    /**
     * Resolve field and method descriptors independently of the named API.
     * The table is derived from the pinned *raw* game and the publisher's
     * official→intermediary mapping. Never load game or mod classes.
     */
    private static final class Members {
        private final net.fabricmc.tinyremapper.api.TrEnvironment game;
        private final net.fabricmc.tinyremapper.api.TrRemapper remapper;
        private final Map<String, String> original = new HashMap<>();
        private final Map<String, Set<String>> table = new HashMap<>();
        private final Set<String> visited = new TreeSet<>();

        Members(net.fabricmc.tinyremapper.api.TrEnvironment game, MemoryMappingTree mappings) {
            this.game = game;
            remapper = game.getRemapper();
            int ns = mappings.getNamespaceId("intermediary");
            for (var c : mappings.getClasses()) {
                var name = c.getDstName(ns);
                if (name != null && original.put(name, c.getSrcName()) != null) {
                    throw new IllegalArgumentException("duplicate intermediary owner " + name);
                }
            }
        }

        Set<String> definitions(String owner) {
            var rows = table.get(owner);
            if (rows != null) return rows;
            rows = new HashSet<>();
            table.put(owner, rows);
            var cls = game.getClass(owner);
            if (cls == null) {
                // An Enum method, for example, is inherited from java.base
                // rather than from a class owned by Minecraft.
                if (owner.startsWith("java/") && owner.matches("[A-Za-z0-9_$/]+")) {
                    try (var stream = Object.class.getModule().getResourceAsStream(owner + ".class")) {
                        if (stream != null) {
                            var node = new org.objectweb.asm.tree.ClassNode();
                            new org.objectweb.asm.ClassReader(stream).accept(node, org.objectweb.asm.ClassReader.SKIP_CODE);
                            for (var m : node.methods) if ((m.access & 1) != 0) rows.add(m.name + ":" + m.desc);
                            for (var f : node.fields) if ((f.access & 1) != 0) rows.add(f.name + ":" + f.desc);
                            if (node.superName != null) rows.addAll(definitions(node.superName));
                            for (String iface : node.interfaces) rows.addAll(definitions(iface));
                        }
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
                return rows;
            }
            for (var m : cls.getMethods()) {
                rows.add(remapper.mapMethodName(owner, m.getName(), m.getDesc()) + ":"
                         + remapper.mapMethodDesc(m.getDesc()));
            }
            for (var f : cls.getFields()) {
                rows.add(remapper.mapFieldName(owner, f.getName(), f.getDesc()) + ":" + remapper.mapDesc(f.getDesc()));
            }
            if (cls.getSuperName() != null) inherit(rows, cls.getSuperName());
            for (String iface : cls.getInterfaceNames()) inherit(rows, iface);
            return rows;
        }

        private void inherit(Set<String> rows, String parent) {
            for (String row : definitions(parent)) if (!row.startsWith("<")) rows.add(row);
        }

        String check(String owner, String name, String desc) {
            if (gameType(owner)) {
                var raw = original.get(owner);
                if (raw == null || game.getClass(raw) == null || !definitions(raw).contains(name + ":" + desc)) {
                    throw new IllegalArgumentException("unresolved game member: " + owner + "." + name + ":" + desc);
                }
                visited.add(owner + "." + name + ":" + desc);
            }
            return name;
        }
    }

    private static boolean gameType(String name) {
        return name.startsWith("net/minecraft/") || name.startsWith("com/mojang/blaze3d/");
    }

    private static void verify(Path output, Path mappings, Path client, Path intermediary) throws IOException {
        var original = new MemoryMappingTree();
        try (var jar = new ZipFile(intermediary.toFile());
             var stream = new InputStreamReader(jar.getInputStream(jar.getEntry("mappings/mappings.tiny")),
                                                 StandardCharsets.UTF_8)) {
            MappingReader.read(stream, original);
        }
        var lookup = TinyRemapper.newRemapper().threads(2)
                .withMappings(TinyUtils.createMappingProvider(original, "official", "intermediary")).build();
        try {
            lookup.readClassPath(client);
            verifyJar(output, mappings, new Members(lookup.getEnvironment(), original));
        } finally {
            lookup.finish();
        }
    }

    // Visit actual descriptors, instructions, annotation types and signatures
    // with ASM rather than grepping UTF-8. Named selectors embedded as text
    // in Mixin annotations deliberately belong to the generated refmap.
    private static void verifyJar(Path output, Path mappings, Members members) throws IOException {
        var tree = new MemoryMappingTree();
        MappingReader.read(mappings, tree);
        var targetNames = new HashSet<String>();
        int ns = tree.getNamespaceId("intermediary");
        for (var c : tree.getClasses()) targetNames.add(c.getDstName(ns));
        var visited = new TreeSet<String>();
        var types = new org.objectweb.asm.commons.Remapper() {
            @Override public String mapMethodName(String owner, String name, String desc) {
                return members.check(owner, name, desc);
            }
            @Override public String mapFieldName(String owner, String name, String desc) {
                return members.check(owner, name, desc);
            }
            @Override public String map(String name) {
                if (gameType(name)) {
                    if (!targetNames.contains(name)) throw new IllegalArgumentException("unmapped game type: " + name);
                    visited.add(name);
                }
                return name;
            }
        };
        try (var jar = new ZipFile(output.toFile())) {
            for (var e : Collections.list(jar.entries())) {
                if (!e.getName().endsWith(".class")) continue;
                try (var in = jar.getInputStream(e)) {
                    var reader = new org.objectweb.asm.ClassReader(in);
                    require(e.getName().equals(reader.getClassName() + ".class"), "class/archive identity mismatch");
                    reader.accept(new org.objectweb.asm.commons.ClassRemapper(new org.objectweb.asm.ClassWriter(0), types), 0);
                }
            }
        }
        require(!visited.isEmpty() && !members.visited.isEmpty(), "missing game references");
        System.out.println("verified_game_member_references=" + members.visited.size());
        System.out.println("verified_game_type_references=" + visited.size());
    }

    public static void main(String[] args) throws IOException {
        if (args.length == 5 && args[0].equals("mappings")) {
            mappings(Path.of(args[1]), Path.of(args[2]), Path.of(args[3]), Path.of(args[4]));
        } else if (args.length == 8 && args[0].equals("remap")) {
            remap(Path.of(args[1]), Path.of(args[2]), Path.of(args[3]), Path.of(args[4]), Path.of(args[5]));
            verify(Path.of(args[2]), Path.of(args[3]), Path.of(args[6]), Path.of(args[7]));
        } else {
            throw new IOException("independent builder needs an explicit role and its exact local inputs");
        }
    }
}

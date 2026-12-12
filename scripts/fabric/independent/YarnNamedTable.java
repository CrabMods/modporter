import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

import net.fabricmc.mappingio.MappingReader;
import net.fabricmc.mappingio.MappingWriter;
import net.fabricmc.mappingio.adapter.MappingSourceNsSwitch;
import net.fabricmc.mappingio.format.MappingFormat;
import net.fabricmc.mappingio.tree.MemoryMappingTree;

/** Build two derived tables used only by the independent verifier. */
public final class YarnNamedTable {
    private static final String TINY = "mappings/mappings.tiny";

    private static void require(boolean ok, String message) throws IOException {
        if (!ok) throw new IOException(message);
    }

    private static MemoryMappingTree table(byte[] tiny, String source, String target) throws IOException {
        var map = new MemoryMappingTree();
        try (var reader = new InputStreamReader(new ByteArrayInputStream(tiny), StandardCharsets.UTF_8)) {
            MappingReader.read(reader, MappingFormat.TINY_2_FILE, map);
        }
        require(source.equals(map.getSrcNamespace()) && map.getDstNamespaces().equals(List.of(target)),
                "unexpected mapping direction");
        return map;
    }

    private static byte[] mappings(Path file) throws IOException {
        try (var zip = new ZipFile(file.toFile())) {
            var entry = zip.getEntry(TINY);
            require(entry != null && entry.getSize() > 0 && entry.getSize() <= 32 * 1024 * 1024, "Tiny v2 required");
            try (var stream = zip.getInputStream(entry)) {
                return stream.readAllBytes();
            }
        }
    }

    public static void main(String[] args) throws IOException {
        require(args.length == 5 && !Files.exists(Path.of(args[3])) && !Files.exists(Path.of(args[4])),
                "expected client, Yarn, intermediary and two fresh output paths");
        var yarn = table(mappings(Path.of(args[1])), "intermediary", "named");
        byte[] raw = mappings(Path.of(args[2]));
        var official = table(raw, "official", "intermediary");
        Set<String> actual = new TreeSet<>();
        try (var zip = new ZipFile(args[0])) {
            for (var member : Collections.list(zip.entries())) {
                String path = member.getName();
                if (!path.endsWith(".class") || path.startsWith("META-INF/")) continue;
                require(actual.add(path.substring(0, path.length() - 6)), "duplicate raw game type");
            }
        }
        int inter = official.getNamespaceId("intermediary");
        Set<String> targets = new HashSet<>();
        for (var row : official.getClasses()) {
            require(actual.contains(row.getSrcName()) && row.getDstName(inter) != null
                    && targets.add(row.getDstName(inter)), "incomplete or conflicting official row");
        }
        // Intermediary omits some unobfuscated owners entirely. Only make an
        // implicit identity explicit where all three witnesses agree. Never
        // supply a guessed member: the verifier still derives every definition
        // and descriptor from the original bytecode using the official mappings.
        int named = yarn.getNamespaceId("named");
        Map<String, String> rows = new TreeMap<>();
        for (var row : yarn.getClasses()) {
            String owner = row.getSrcName();
            if (targets.contains(owner)) continue;
            require(owner.equals(row.getDstName(named)) && actual.contains(owner) && official.getClass(owner) == null,
                    "Yarn owner is neither mapped nor an unambiguous raw identity: " + owner);
            require(rows.put(owner, "c\t" + owner + "\t" + owner + "\n") == null, "duplicate Yarn owner");
        }
        require(raw.length != 0 && raw[raw.length - 1] == '\n', "unterminated official Tiny table");
        try (var writer = new ZipOutputStream(Files.newOutputStream(Path.of(args[4]), StandardOpenOption.CREATE_NEW))) {
            var entry = new ZipEntry(TINY);
            entry.setTime(1704067200000L);
            writer.putNextEntry(entry);
            writer.write(raw);
            for (String line : rows.values()) writer.write(line.getBytes(StandardCharsets.UTF_8));
            writer.closeEntry();
        }
        try (var sink = MappingWriter.create(Path.of(args[3]), MappingFormat.TINY_2_FILE)) {
            yarn.accept(new MappingSourceNsSwitch(sink, "named"));
        }
        System.out.println("yarn_owner_count=" + yarn.getClasses().size());
        for (String name : rows.keySet()) System.out.println("verified_identity_owner=" + name);
    }
}

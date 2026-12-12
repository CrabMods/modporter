package com.modporter.runtime.forge1122.registry;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.block.Block;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;

/** Old data, never a dependency, executable class or caller-supplied implementation. */
final class BlockIndex {
    static final String STOCK = "71cbc9b73fc37b2a28e1fd74476a8b45646793c26c60a55fa236a87af97f55e3";
    private static final String DIRECTORY = "modporter.forge1122.blockSnapshots";
    private static final int LIMIT = 1048576;
    private static final int STOCK_SIZE = 198;
    private final Map<Integer,String> ids = new HashMap<>();
    private final Map<String,String> incoming = new HashMap<>();
    private final Map<String,String> reverse = new HashMap<>();

    static void require(boolean condition, String why) {
        if (!condition) throw new LinkageError("MODPORTER_BLOCK_INDEX_HOLD: " + why);
    }

    private static String hash(byte[] data) {
        try {
            StringBuilder s = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(data))
                s.append(String.format(Locale.ROOT, "%02x", b & 255));
            return s.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static byte[] stock() {
        // These 198 id/name pairs are identical in both audited installations.
        // Do not infer anything from a later id or from the target iteration order.
        Map<ResourceLocation,Integer> all =
            ((ForgeRegistry<Block>) ForgeRegistries.BLOCKS).makeSnapshot().ids;
        TreeMap<Integer,String> sorted = new TreeMap<>();
        for (Map.Entry<ResourceLocation,Integer> row : all.entrySet()) {
            int id = row.getValue();
            if (id >= 0 && id < STOCK_SIZE)
                require(sorted.put(id, String.valueOf(row.getKey())) == null, "ambiguous stock id");
        }
        StringBuilder lines = new StringBuilder();
        for (Map.Entry<Integer,String> e : sorted.entrySet())
            lines.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        return lines.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] supplied(String digest) {
        String directory = System.getProperty(DIRECTORY);
        require(directory != null, "missing deployment directory " + DIRECTORY);
        Path root = Paths.get(directory);
        try {
            require(root.isAbsolute() && root.equals(root.normalize()) && root.equals(root.toRealPath()),
                    "non-canonical snapshot directory");
            Path file = root.resolve(digest + ".tsv");
            require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) <= LIMIT,
                    "missing or oversized snapshot");
            try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int size;
                while ((size = in.read(buf)) >= 0) {
                    require(out.size() + size <= LIMIT, "oversized snapshot");
                    out.write(buf, 0, size);
                }
                return out.toByteArray();
            }
        } catch (IOException e) {
            throw new LinkageError("MODPORTER_BLOCK_INDEX_HOLD: cannot read supplied snapshot", e);
        }
    }

    private static boolean key(String s) {
        return s.length() <= 512 && s.matches("[a-z0-9_.-]+:[A-Za-z0-9_./-]+");
    }

    BlockIndex(String digest) {
        require(digest != null && digest.matches("[0-9a-f]{64}"), "invalid snapshot digest");
        byte[] data = STOCK.equals(digest) ? stock() : supplied(digest);
        require(hash(data).equals(digest), "snapshot changed");
        String text = new String(data, StandardCharsets.US_ASCII);
        require(text.endsWith("\n"), "snapshot terminator");
        StringBuilder baseline = new StringBuilder();
        Map<String,String> aliases = new TreeMap<>();
        String lastAlias = "";
        int prior = -1;
        for (String row : text.substring(0, text.length() - 1).split("\n", -1)) {
            String[] fields = row.split("\t", -1);
            if (fields.length == 3 && "alias".equals(fields[0])) {
                require(key(fields[1]) && key(fields[2]) && fields[1].compareTo(lastAlias) > 0 &&
                    !incoming.containsKey(fields[1]), "invalid alias source");
                aliases.put(fields[1], fields[2]);
                lastAlias = fields[1];
                continue;
            }
            require(aliases.isEmpty() && fields.length == 2 && fields[0].matches("0|[1-9][0-9]{0,3}") &&
                    key(fields[1]), "invalid id row or unsupported registry mutation");
            int id = Integer.parseInt(fields[0]);
            String name = fields[1];
            require(id > prior && id <= 4095, "duplicate or unordered id");
            prior = id;
            if (id < STOCK_SIZE) baseline.append(row).append('\n');
            require(incoming.put(name, name) == null &&
                    reverse.put(name.toLowerCase(Locale.ROOT), name) == null, "canonical name collision");
            ids.put(id, name);
        }
        require(STOCK.equals(hash(baseline.toString().getBytes(StandardCharsets.US_ASCII))), "wrong stock prefix");
        for (String alias : aliases.keySet()) {
            Set<String> seen = new HashSet<>();
            String name = alias;
            while (!incoming.containsKey(name)) {
                require(seen.size() < 128 && seen.add(name) && aliases.containsKey(name), "cycle or missing alias");
                name = aliases.get(name);
            }
            incoming.put(alias, incoming.get(name));
        }
    }

    String lookup(String domain, String path) {
        // 2318 ResourceLocation lowercases only the domain with the process locale.
        if (path == null) throw new NullPointerException("The validated object is null");
        String namespace = domain == null || domain.isEmpty() ? "minecraft" : domain.toLowerCase();
        return namespace.indexOf(':') >= 0 ? null : incoming.get(namespace + ":" + path);
    }

    String id(int id) { return ids.get(id); }

    Block resolve(String name) {
        String exact = name == null ? ids.get(0) : name;
        int colon = exact.indexOf(':');
        ResourceLocation key = new ResourceLocation(exact.substring(0, colon), exact.substring(colon + 1));
        Block result = ForgeRegistries.BLOCKS.getValue(key);
        require(result != null && ForgeRegistries.BLOCKS.containsValue(result) &&
                exact.toLowerCase(Locale.ROOT).equals(String.valueOf(ForgeRegistries.BLOCKS.getKey(result))),
                "legacy key not present at this phase: " + exact);
        return result;
    }

    String name(Block block) {
        if (block == null || !ForgeRegistries.BLOCKS.containsValue(block)) return null;
        String target = String.valueOf(ForgeRegistries.BLOCKS.getKey(block));
        String source = reverse.get(target);
        // The original consumer sees only ResourceLocation.toString(), not a ResourceLocation value.
        return source == null ? null : new String(source);
    }
}

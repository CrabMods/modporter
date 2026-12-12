package com.modporter.runtime.forge1122.biome;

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
import java.util.Locale;

/** Immutable source dictionary for one actual Forge phase. No claimed identity for unknown biomes. */
final class BiomeIndex {
    static final String EARLY = "c73f71cca93fe1f1eb34d205b595fb98af89d134de58b84cb16ad3fd7543cb77";
    static final String LATE = "69d42260f5bb3593fd2df57d918ac39f8b027fb1e9c75645a9ee7dbd4ee83415";
    private static final String DIRECTORY = "modporter.forge1122.biomeSnapshots";
    private static final int LIMIT = 65536;
    private final LegacyBiomeType[][] rows = new LegacyBiomeType[256][];

    static void require(boolean condition, String why) {
        if (!condition) throw new LinkageError("MODPORTER_BIOME_INDEX_HOLD: " + why);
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
            throw new LinkageError("MODPORTER_BIOME_INDEX_HOLD: cannot read supplied snapshot", e);
        }
    }

    BiomeIndex(String digest) {
        require(digest != null && digest.matches("[0-9a-f]{64}"), "bad snapshot digest");
        byte[] data = EARLY.equals(digest) ? StockBiomes.snapshot(true) :
                      LATE.equals(digest) ? StockBiomes.snapshot(false) : supplied(digest);
        require(hash(data).equals(digest), "snapshot changed");
        String text = new String(data, StandardCharsets.US_ASCII);
        String[] lines = text.split("\n", -1);
        require(lines.length == 63 && lines[62].isEmpty() &&
            lines[0].equals(("types " + StockBiomes.ORDER).replace(' ', '\t')), "unexpected dictionary");
        int row = 1;
        for (int id = 0; id < rows.length; id++) {
            if (StockBiomes.NAMES[id] == null) continue;
            String[] fields = lines[row++].split("\t", -1);
            require(fields.length >= 3 && fields[0].equals(String.valueOf(id)) &&
                fields[1].equals(StockBiomes.NAMES[id]), "unexpected biome id/name");
            if (fields.length == 3 && fields[2].equals("?")) continue;
            LegacyBiomeType[] values = new LegacyBiomeType[fields.length - 2];
            int last = -1;
            for (int i = 2; i < fields.length; i++) {
                int n = NativeBiomeTags.ordinal(fields[i]);
                require(n > last, "unknown or unordered type");
                values[i - 2] = NativeBiomeTags.at(n);
                last = n;
            }
            rows[id] = values;
        }
    }

    LegacyBiomeType[] types(int id) {
        require(rows[id] != null, "this source read could trigger automatic dictionary registration");
        return rows[id].clone();
    }
}

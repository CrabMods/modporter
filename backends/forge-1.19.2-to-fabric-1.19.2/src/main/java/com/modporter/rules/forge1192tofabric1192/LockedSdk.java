package com.modporter.rules.forge1192tofabric1192;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.modporter.registry.SdkPair;
import com.modporter.registry.PhysicalIdentity;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.jar.JarFile;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Consume the original resolver decision, including explicitly named locks. */
public final class LockedSdk {
    private record Identity(Object key, java.nio.file.attribute.FileTime created) {}
    private record Artifact(Path path, String digest, Identity identity) {}
    private final boolean fabricSource;
    private final Path lock;
    private final Identity lockId;
    private final String metadata;
    private final List<Artifact> source, target;

    private static Identity identity(Path path) throws IOException {
        var a = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!a.isRegularFile() || !path.toRealPath().equals(path))
            throw new IOException("Indirect SDK input or missing identity");
        return new Identity(PhysicalIdentity.key(path), a.creationTime());
    }

    LockedSdk(SdkPair pair, String route) throws IOException {
        fabricSource = route.startsWith("fabric-");
        lock = pair.getLockPath();
        lockId = identity(lock);
        if (!lockId.key.equals(pair.getLockIdentity())) throw new IOException("Resolved lock replaced");
        metadata = pair.getLockDocument();
        var data = JsonParser.parseString(metadata).getAsJsonObject();
        if (!data.get("schema").getAsString().equals("modporter.sdk-pair.v1") ||
                !data.get("route").getAsString().equals(route))
            throw new IOException("Wrong SDK lock");
        source = bind(pair, data, "source", pair.getSource(), pair.getSourceClasspath());
        target = bind(pair, data, "target", pair.getTarget(), pair.getTargetClasspath());
        if (source.get(0).identity.equals(target.get(0).identity) ||
                source.get(0).digest.equals(target.get(0).digest))
            throw new IOException("Identical SDKs");
        verifyLock();
    }

    private List<Artifact> bind(SdkPair pair, JsonObject data, String side, Path primary, List<Path> libraries)
            throws IOException {
        var entries = new ArrayList<JsonElement>();
        entries.add(data.get(side));
        data.getAsJsonArray(side + "Classpath").forEach(entries::add);
        if (entries.size() != libraries.size() + 1) throw new IOException("Wrong SDK classpath");
        var result = new ArrayList<Artifact>();
        var seen = new HashSet<Identity>();
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.get(i).getAsJsonObject();
            var path = i == 0 ? primary : libraries.get(i - 1);
            var relative = Path.of(entry.get("path").getAsString());
            var digest = entry.get("sha256").getAsString();
            var id = identity(path);
            if (!digest.equals(pair.getVerifiedDigests().get(path)) ||
                    !id.key.equals(pair.getVerifiedIdentities().get(path)) ||
                    relative.isAbsolute() || !lock.getParent().resolve(relative).equals(path) ||
                    !digest.matches("[a-f0-9]{64}") || !seen.add(id))
                throw new IOException("Unbound SDK artifact");
            result.add(new Artifact(path, digest, id));
        }
        return List.copyOf(result);
    }

    private void verifyLock() throws IOException {
        if (!identity(lock).equals(lockId) || !metadata.equals(Files.readString(lock)))
            throw new IOException("SDK lock replaced");
    }

    /** Read the exact pinned table outside javac's search path, including for custom locks. */
    private Set<String> mappingIndex(boolean yarn) throws IOException {
        var pins = new Properties();
        try (var stream = LockedSdk.class.getResourceAsStream("mapping-pins.properties")) {
            if (stream == null) throw new IOException("Missing mapping pins");
            pins.load(stream);
        }
        var names = new HashSet<String>();
        var obfMapped = new HashSet<String>();
        if (yarn) {
            var mapped = new HashMap<String, String>();
            for (String line : tiny(pinned(pins, "yarn", "SHA-256"), "intermediary\tnamed")) {
                if (!line.startsWith("c\t")) continue;
                var columns = line.split("\t");
                mapped.put(columns[1], columns[2]);
                names.add(columns[2]);
            }
            for (String line : tiny(pinned(pins, "intermediary", "SHA-256"), "official\tintermediary")) {
                if (!line.startsWith("c\t")) continue;
                var columns = line.split("\t");
                obfMapped.add(columns[1]);
                String name = columns[2];
                // A class absent from Yarn retains its intermediary simple name. Its
                // enclosing class, if mapped, still supplies the named binary prefix.
                int split = name.length();
                while (split > 0 && !mapped.containsKey(name.substring(0, split)))
                    split = name.lastIndexOf('$', split - 1);
                names.add(split > 0 ? mapped.get(name.substring(0, split)) + name.substring(split) : name);
            }
        }
        // Tiny can omit unchanged classes. Never override an explicit intermediary mapping.
        String table = new String(pinned(pins, "official", "SHA-1"), java.nio.charset.StandardCharsets.UTF_8);
        for (String line : table.lines().toList()) {
            if (line.startsWith(" ") || line.startsWith("#") || !line.endsWith(":")) continue;
            int end = line.indexOf(" -> ");
            if (end <= 0) continue;
            String officialSlash = line.substring(0, end).replace('.', '/');
            String obfSlash = line.substring(end + 4, line.length() - 1).replace('.', '/');
            if (!yarn || (officialSlash.equals(obfSlash) && !obfMapped.contains(obfSlash)))
                names.add(officialSlash);
        }
        if (!names.contains(yarn ? "net/minecraft/item/Item" : "net/minecraft/world/item/Item"))
            throw new IOException("Incomplete mapping namespace proof");
        return names;
    }

    private byte[] pinned(Properties pins, String key, String algorithm) throws IOException {
        Path path = lock.resolveSibling(pins.getProperty(key + ".file"));
        Identity before = identity(path);
        byte[] bytes = Files.readAllBytes(path);
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes));
            if (!digest.equals(pins.getProperty(key + ".digest")) || !identity(path).equals(before))
                throw new IOException("Changed mapping namespace proof");
        } catch (NoSuchAlgorithmException ex) {
            throw new AssertionError(ex);
        }
        return bytes;
    }

    private static List<String> tiny(byte[] data, String namespaces) throws IOException {
        try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(data))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (!entry.getName().equals("mappings/mappings.tiny")) continue;
                var lines = new String(zip.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).lines().toList();
                if (!lines.isEmpty() && lines.get(0).equals("tiny\t2\t0\t" + namespaces)) return lines;
                break;
            }
        }
        throw new IOException("Wrong Tiny mapping namespaces");
    }

    static void verifyClasses(JarFile jar, Set<String> allowed, boolean primary) throws IOException {
        var seen = new HashSet<String>();
        for (var entry : Collections.list(jar.entries())) {
            String name = entry.getName().replaceFirst("^META-INF/versions/[0-9]+/", "");
            if (!name.startsWith("net/minecraft/") || !name.endsWith(".class")) continue;
            String owner = name.substring(0, name.length() - 6);
            if (!primary || !seen.add(owner) || !allowed.contains(owner))
                throw new IOException("Unverified mapping namespace class: " + name);
        }
    }

    /** javac never reopens a mutable SDK pathname after the digest check. */
    final class Snapshot implements AutoCloseable {
        private final Path root = Files.createTempDirectory("modporter-verified-").toRealPath();
        private final Map<Path, Identity> copies = new LinkedHashMap<>();
        private final List<Artifact> inputs;
        Snapshot(boolean first) throws IOException { inputs = first ? source : target; }

        List<Path> classpath(boolean yarn) throws IOException {
            verifyLock();
            boolean fabric = (inputs == source) == fabricSource;
            Set<String> allowed = fabric ? mappingIndex(yarn) : Set.of();
            String item = yarn ? "net/minecraft/item/Item.class" : "net/minecraft/world/item/Item.class";
            var foreign = yarn
                    ? List.of("net/minecraft/world/item/Item.class", "net/minecraft/client/KeyMapping.class",
                              "net/minecraft/resources/ResourceLocation.class", "net/minecraft/core/Registry.class")
                    : List.of("net/minecraft/item/Item.class", "net/minecraft/client/option/KeyBinding.class",
                              "net/minecraft/util/Identifier.class", "net/minecraft/util/registry/Registry.class");
            for (var artifact : inputs) {
                if (!identity(artifact.path).equals(artifact.identity)) throw new IOException("SDK replaced");
                var copy = root.resolve(copies.size() + ".jar");
                MessageDigest digest;
                try { digest = MessageDigest.getInstance("SHA-256"); }
                catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
                try (var in = new DigestInputStream(Files.newInputStream(artifact.path, NOFOLLOW_LINKS), digest);
                     var out = Files.newOutputStream(copy, StandardOpenOption.CREATE_NEW)) {
                    copies.put(copy, identity(copy));
                    in.transferTo(out);
                }
                if (!HexFormat.of().formatHex(digest.digest()).equals(artifact.digest) ||
                        !identity(artifact.path).equals(artifact.identity) || !identity(copy).equals(copies.get(copy)))
                    throw new IOException("SDK checksum or identity changed");
                try (var jar = new JarFile(copy.toFile())) {
                    if (fabric) verifyClasses(jar, allowed, copies.size() == 1);
                    if (foreign.stream().anyMatch(name -> jar.getEntry(name) != null) ||
                            (jar.getEntry(item) != null) != (copies.size() == 1))
                        throw new IOException("Wrong or ambiguous SDK mapping namespace");
                }
            }
            verifyLock();
            return List.copyOf(copies.keySet());
        }

        @Override public void close() throws IOException {
            for (var entry : copies.entrySet()) {
                if (!identity(entry.getKey()).equals(entry.getValue())) throw new IOException("SDK copy replaced");
                Files.delete(entry.getKey());
            }
            Files.delete(root);
            verifyLock();
            for (var artifact : inputs)
                if (!identity(artifact.path).equals(artifact.identity)) throw new IOException("SDK replaced");
        }
    }
}

package com.modporter.rules.fabric1192toforge1192;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.modporter.registry.SdkPair;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.jar.JarFile;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** SdkPair exposes paths only. This route requires sdk.json beside the primary JARs. */
public final class LockedSdk {
    private record Identity(Object key, java.nio.file.attribute.FileTime created) {}
    private record Artifact(Path path, String digest, Identity identity) {}
    private final Path lock;
    private final Identity lockId;
    private final String metadata;
    private final List<Artifact> source, target;

    private static Identity identity(Path path) throws IOException {
        var a = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!a.isRegularFile() || !path.toRealPath().equals(path) || a.fileKey() == null)
            throw new IOException("Indirect SDK input or missing identity");
        return new Identity(a.fileKey(), a.creationTime());
    }

    LockedSdk(SdkPair pair, String route) throws IOException {
        lock = pair.getSource().resolveSibling("sdk.json");
        lockId = identity(lock);
        metadata = Files.readString(lock);
        var data = JsonParser.parseString(metadata).getAsJsonObject();
        if (!pair.getTarget().getParent().equals(lock.getParent()) || !data.get("schema").getAsString().equals("modporter.sdk-pair.v1") ||
                !data.get("route").getAsString().equals(route))
            throw new IOException("Wrong SDK lock");
        source = bind(data, "source", pair.getSource(), pair.getSourceClasspath());
        target = bind(data, "target", pair.getTarget(), pair.getTargetClasspath());
        if (source.get(0).identity.equals(target.get(0).identity) ||
                source.get(0).digest.equals(target.get(0).digest))
            throw new IOException("Identical SDKs");
        verifyLock();
    }

    private List<Artifact> bind(JsonObject data, String side, Path primary, List<Path> libraries)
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
            if (relative.isAbsolute() || !lock.getParent().resolve(relative).equals(path) ||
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

    /** javac never reopens a mutable SDK pathname after the digest check. */
    final class Snapshot implements AutoCloseable {
        private final Path root = Files.createTempDirectory("modporter-verified-").toRealPath();
        private final Map<Path, Identity> copies = new LinkedHashMap<>();
        private final List<Artifact> inputs;
        Snapshot(boolean first) throws IOException { inputs = first ? source : target; }

        List<Path> classpath(boolean yarn) throws IOException {
            verifyLock();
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

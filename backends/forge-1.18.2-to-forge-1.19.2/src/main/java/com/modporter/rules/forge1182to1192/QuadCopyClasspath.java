package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Ordered exact binary roles for the opt-in quad source and prospective target proofs. */
final class QuadCopyClasspath {
    static final String OLD = "3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5";
    static final String TARGET = "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b";
    static final String RUNTIME = "bac06e8d0f37cb05fcaddeb4922b8f942885e4ee53ec92fbcd397fcddcd4ae88";
    private static final String RUNTIME_SRG="4f361dfbb76d7bea41db021c4cce020103f76c04e1909a5db5bc281620d9a9d6";
    private static final String LEGACY="net/minecraftforge/client/model/QuadTransformer.class";
    private static final String MODERN="net/minecraftforge/client/model/IQuadTransformer.class";
    private static final Set<String> NATIVE = Set.of(LEGACY,MODERN,
        "net/minecraft/client/renderer/block/model/BakedQuad.class",
        "com/mojang/math/Transformation.class",
        "com/mojang/blaze3d/vertex/DefaultVertexFormat.class");
    private static final String BRIDGE =
        "com/modporter/compat/forge1192/renderquads/LegacyBlockQuadCopies.class";

    static Path distribution(Path supplied) throws Exception {
        var checked=physical(supplied);
        require(digest(checked).equals(RUNTIME_SRG),"Unexpected shared renderquads distribution runtime");
        return checked;
    }

    static List<Path> admit(Path supplied, String expected, boolean historical) throws Exception {
        var manifest = physical(supplied);
        require(Files.size(manifest) <= 65536, "Oversized quad compiler manifest");
        byte[] raw = Files.readAllBytes(manifest);
        require(raw.length <= 65536 && digest(raw).equals(expected), "Predicate manifest digest mismatch");
        String body = new String(raw, StandardCharsets.UTF_8);
        require(Arrays.equals(body.getBytes(StandardCharsets.UTF_8),raw) && body.endsWith("\n") &&
            body.indexOf('\r') < 0 && body.indexOf('\0') < 0, "Malformed quad manifest encoding");
        var rows = body.lines().toList();
        require(rows.size() >= (historical ? 1 : 2) && rows.size() <= 100, "Invalid quad compiler manifest size");
        var result = new ArrayList<Path>();
        long bytes = 0;
        for (int i=0;i<rows.size();i++) {
            var pair = rows.get(i).split("\t",-1);
            require(pair.length == 2 && pair[0].matches("[0-9a-f]{64}"), "Invalid quad compiler row");
            var jar = physical(Path.of(pair[1]));
            for (Path seen: result) require(!Files.isSameFile(seen,jar), "Duplicate quad compiler artifact");
            bytes += Files.size(jar);
            require(bytes < 500_000_000 && pair[0].equals(digest(jar)), "Predicate compiler artifact changed");
            if (i==0) require(pair[0].equals(historical ? OLD : TARGET), "Unexpected named quad SDK");
            if (!historical && i==1) require(pair[0].equals(RUNTIME), "Unexpected shared quad runtime identity");
            Set<String> actual = new HashSet<>();
            try (var z = new JarFile(jar.toFile(),false)) {
                var meta = z.getManifest();
                require(meta==null || meta.getMainAttributes().getValue("Class-Path")==null,
                    "Implicit quad compiler classpath forbidden");
                var names = new HashSet<String>();
                var entries = z.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    var name = entry.getName();
                    require(names.add(name), "Duplicate quad archive entry");
                    if (name.startsWith("META-INF/versions/")) {
                        var role = name.split("/",4);
                        if (role.length==4) require(!NATIVE.contains(role[3]) && !BRIDGE.equals(role[3]),
                             "Versioned quad role forbidden");
                    }
                    if (NATIVE.contains(name) || BRIDGE.equals(name)) actual.add(name);
                    if (name.startsWith("com/modporter/compat/forge1192/renderquads/") && name.endsWith(".class"))
                        require(name.equals(BRIDGE) && !historical && i==1, "Foreign shared quad runtime class");
                }
            }
            var expectedNative = new HashSet<>(NATIVE);
            expectedNative.remove(historical ? MODERN : LEGACY);
            require(actual.equals(i==0 ? expectedNative : !historical && i==1 ? Set.of(BRIDGE) : Set.of()),
                "Missing or shadowed quad compiler role");
            result.add(jar);
        }
        return List.copyOf(result);
    }

    private static Path physical(Path input) throws Exception {
        require(input.isAbsolute() && input.equals(input.normalize()), "Unanchored quad compiler path");
        var cursor = input.getRoot();
        for (var component : input) {
            cursor=cursor.resolve(component);
            require(!Files.isSymbolicLink(cursor), "Linked quad compiler path");
        }
        require(Files.isRegularFile(input,LinkOption.NOFOLLOW_LINKS),"Missing regular quad compiler operand");
        return input;
    }

    private static String digest(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    private static String digest(Path file) throws Exception {
        try(InputStream in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){
            var sha=MessageDigest.getInstance("SHA-256");
            try(var stream=new java.security.DigestInputStream(in,sha)) {
                stream.transferTo(java.io.OutputStream.nullOutputStream());
            }
            return HexFormat.of().formatHex(sha.digest());
        }
    }
    private static void require(boolean value,String failure) {
        if (!value) throw new IllegalArgumentException(failure);
    }
}

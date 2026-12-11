package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Ordered exact binary roles for the opt-in predicate source and prospective target proofs. */
final class SharedPredicateClasspath {
    static final String OLD = "3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5";
    static final String TARGET = "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b";
    static final String RUNTIME = "67e2db6f50b004dc6b1ed6021455aefc79627f43fcb647a7a0d0f73915c667ca";
    private static final Set<String> NATIVE = Set.of(
        "net/minecraft/world/level/levelgen/blockpredicates/BlockPredicate.class",
        "net/minecraft/core/Vec3i.class",
        "net/minecraft/world/level/block/Block.class");
    private static final String BRIDGE =
        "com/modporter/compat/forge1192/predicate/LegacyBlockPredicates.class";
    private static final String DAMAGE_RUNTIME = "37ddfcb0781e4aacc677810c30cb4a07f3debca9b6912b4b83bc512a51463182";
    private static final String DAMAGE_PACKAGE = "com/modporter/compat/forge1192/durability/";
    private static final Set<String> DAMAGE_BRIDGE = Set.of(
        DAMAGE_PACKAGE+"LegacyItemDamage.class",DAMAGE_PACKAGE+"LegacyItemDamage$Borrowed.class");
    private static final Set<String> DAMAGE_NATIVE = Set.of(
        "net/minecraft/world/item/ItemStack.class", "net/minecraft/world/item/Items.class",
        "net/minecraft/world/item/Item.class", "net/minecraft/world/item/enchantment/EnchantmentHelper.class",
        "net/minecraft/world/item/enchantment/Enchantments.class",
        "net/minecraft/world/item/enchantment/DigDurabilityEnchantment.class");

    static List<Path> admit(Path supplied, String expected, boolean historical) throws Exception {
        return admit(supplied,expected,historical,NATIVE,Set.of(BRIDGE),RUNTIME,
            "com/modporter/compat/forge1192/predicate/");
    }

    static List<Path> admitDurability(Path supplied, String expected, boolean historical) throws Exception {
        return admit(supplied,expected,historical,DAMAGE_NATIVE,DAMAGE_BRIDGE,DAMAGE_RUNTIME,DAMAGE_PACKAGE);
    }

    private static List<Path> admit(Path supplied,String expected,boolean historical,Set<String> nativeRoles,
                                    Set<String> bridgeRoles,String runtimePin,String packagePrefix)throws Exception{
        var manifest = physical(supplied);
        require(Files.size(manifest) <= 65536, "Oversized predicate compiler manifest");
        byte[] raw = Files.readAllBytes(manifest);
        require(raw.length <= 65536 && digest(raw).equals(expected), "Predicate manifest digest mismatch");
        String body = new String(raw, StandardCharsets.UTF_8);
        require(Arrays.equals(body.getBytes(StandardCharsets.UTF_8),raw) && body.endsWith("\n") &&
            body.indexOf('\r') < 0 && body.indexOf('\0') < 0, "Malformed predicate manifest encoding");
        var rows = body.lines().toList();
        require(rows.size() >= (historical ? 1 : 2) && rows.size() <= 100, "Invalid predicate compiler manifest size");
        var result = new ArrayList<Path>();
        long bytes = 0;
        for (int i=0;i<rows.size();i++) {
            var pair = rows.get(i).split("\t",-1);
            require(pair.length == 2 && pair[0].matches("[0-9a-f]{64}"), "Invalid predicate compiler row");
            var jar = physical(Path.of(pair[1]));
            for (Path seen: result) require(!Files.isSameFile(seen,jar), "Duplicate predicate compiler artifact");
            bytes += Files.size(jar);
            require(bytes < 500_000_000 && pair[0].equals(digest(jar)), "Predicate compiler artifact changed");
            if (i==0) require(pair[0].equals(historical ? OLD : TARGET), "Unexpected named predicate SDK");
            if (!historical && i==1) require(pair[0].equals(runtimePin), "Unexpected shared predicate runtime identity");
            Set<String> actual = new HashSet<>();
            try (var z = new JarFile(jar.toFile(),false)) {
                var meta = z.getManifest();
                require(meta==null || meta.getMainAttributes().getValue("Class-Path")==null,
                    "Implicit predicate compiler classpath forbidden");
                var names = new HashSet<String>();
                var entries = z.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    var name = entry.getName();
                    require(names.add(name), "Duplicate predicate archive entry");
                    if (name.startsWith("META-INF/versions/")) {
                        var role = name.split("/",4);
                        if (role.length==4) require(!nativeRoles.contains(role[3]) && !bridgeRoles.contains(role[3]),
                             "Versioned predicate role forbidden");
                    }
                    if (nativeRoles.contains(name) || bridgeRoles.contains(name)) actual.add(name);
                    if (name.startsWith(packagePrefix) && name.endsWith(".class"))
                        require(bridgeRoles.contains(name) && !historical && i==1, "Foreign shared predicate runtime class");
                }
            }
            require(actual.equals(i==0 ? nativeRoles : !historical && i==1 ? bridgeRoles : Set.of()),
                "Missing or shadowed predicate compiler role");
            result.add(jar);
        }
        return List.copyOf(result);
    }

    private static Path physical(Path input) throws Exception {
        require(input.isAbsolute() && input.equals(input.normalize()), "Unanchored predicate compiler path");
        var cursor = input.getRoot();
        for (var component : input) {
            cursor=cursor.resolve(component);
            require(!Files.isSymbolicLink(cursor), "Linked predicate compiler path");
        }
        require(Files.isRegularFile(input,LinkOption.NOFOLLOW_LINKS),"Missing regular predicate compiler operand");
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

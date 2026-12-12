package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@ResourceLock("java.lang.System.properties")
final class ForgeLocalBlockNamesTest {
    @TempDir Path project;
    private static final String PROPERTY = "modporter.forge1182.localExplicitBlockNameEvidence";
    private static final String LIBRARY = "com.modporter.compat.forge1192.blocknames.BlockNames";
    private static final String SET = "candidate.setRegistryName(";
    private static final String READ = "candidate.getRegistryName()";
    private static final String FACTORY = "new Block(Block.Properties.of(Material.STONE))";
    private static final String ORIGINAL = """
        package keep;
        import java.util.Objects;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.IForgeRegistryModifiable;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.material.Material;
        public final class Query {
            public static String lookup() {
                if (!((IForgeRegistryModifiable<?>) ForgeRegistries.BLOCKS).isLocked()) { return ""; }
                Block candidate = new Block(Block.Properties.of(Material.STONE));
                candidate.setRegistryName("owner:path");
                return Objects.requireNonNull(candidate.getRegistryName()).getNamespace();
            }
        }
        """.replace("\n", "\r\n");

    private static String operand(String name) throws Exception {
        String path = System.getProperty("modporter.test." + name);
        assumeTrue(path != null, "Requires the three exact named manifests and separate blocknames library");
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(Files.readAllBytes(Path.of(path)))) + "\t" + path;
    }

    private void exercise(String text, boolean accepted, boolean wrongDigest) throws Exception {
        String jar = operand("blockNamesRuntime");
        String evidence = String.join("\t", operand("originalNamedManifest"), operand("namedResourceOldManifest"),
            operand("namedResourceTargetManifest"), wrongDigest ? "0".repeat(64) + jar.substring(64) : jar);
        var file = Files.createDirectories(project.resolve("src/main/java/keep")).resolve("Query.java");
        Files.writeString(file, text);
        String prior = System.getProperty(PROPERTY);
        try {
            System.setProperty(PROPERTY, evidence);
            var pass = new ForgeLocalBlockNames(evidence);
            var report = pass.analyze(project);
            assertEquals(text, Files.readString(file));
            var result = pass.apply(project);
            assertEquals(report.getAcceptedMatches(), result.getAcceptedMatches());
            assertEquals(report.getChanges(), result.getChanges());
            assertEquals(report.getRefusals(), result.getRefusals());
            assertTrue(result.getErrors().isEmpty());
            if (accepted) {
                assertTrue(result.getRefusals().isEmpty(), () -> result.getRefusals().toString());
                assertEquals(1, result.getAcceptedMatches().size());
                assertEquals(1, result.getChanges().size());
                assertEquals(text.replace(SET, LIBRARY + ".assign(candidate, ").replace(READ, LIBRARY + ".read(candidate)")
                        .replace("new ResourceLocation(", "net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("),
                    Files.readString(file));
            } else {
                assertFalse(result.getRefusals().isEmpty());
                assertTrue(result.getAcceptedMatches().isEmpty());
                assertTrue(result.getChanges().isEmpty());
                assertEquals(text, Files.readString(file));
            }
        } finally {
            if (prior == null) System.clearProperty(PROPERTY); else System.setProperty(PROPERTY, prior);
        }
    }

    private void deny(String before, String after) throws Exception {
        String source = ORIGINAL.replace(before, after);
        assertNotEquals(ORIGINAL, source);
        exercise(source, false, false);
    }

    @Test void single() throws Exception { exercise(ORIGINAL, true, false); }
    @Test void twoStrings() throws Exception {
        exercise(ORIGINAL.replace("\"owner:path\"", "\"owner\", \"path\"").replace("getNamespace()", "getPath()"), true, false);
    }
    @Test void explicitResourceLocation() throws Exception {
        exercise(ORIGINAL.replace("\"owner:path\"", "new ResourceLocation(\"owner\", \"path\")")
            .replace("Objects.requireNonNull(" + READ + ").getNamespace()", READ + ".toString()"), true, false);
    }
    @Test void lateAndFreshOnly() throws Exception { deny(FACTORY, "net.minecraft.world.level.block.Blocks.AIR"); }
    @Test void preserveTheGuard() throws Exception { deny("!((IForge", "((IForge"); }
    @Test void unrelatedRegistry() throws Exception { deny(".BLOCKS", ".ITEMS"); }
    @Test void rejectSubclasses() throws Exception { deny(FACTORY, FACTORY + " {}"); }
    @Test void reassigned() throws Exception { deny(SET, "candidate = " + FACTORY + "; " + SET); }
    @Test void escaped() throws Exception { deny(SET, "System.out.println(candidate); " + SET); }
    @Test void adjacentComment() throws Exception { deny(READ, "candidate./*retain*/getRegistryName()"); }
    @Test void implicitDomain() throws Exception { deny("owner:path", "path"); }
    @Test void dynamicName() throws Exception {
        deny("\"owner:path\"", "System.getProperty(\"probe\")");
    }
    @Test void sideEffectOnStatic() throws Exception { deny("Objects.requireNonNull", "((Objects)null).requireNonNull"); }
    @Test void ambiguousLibrary() throws Exception { deny("public static String", "static int com; public static String"); }
    @Test void leakedReference() throws Exception {
        deny("public static String", "static java.util.function.Function<Block, ResourceLocation> f = " +
            "Block::getRegistryName; public static String");
    }
    @Test void mixedUnbound() throws Exception {
        deny("public static String", "static ResourceLocation f(Block b){ return b.getRegistryName(); } public static String");
    }
    @Test void locationTrivia() throws Exception {
        deny("\"owner:path\"", "new ResourceLocation(\"owner\", /* keep */ \"path\")");
    }
    @Test void locationInvalid() throws Exception {
        deny("\"owner:path\"", "new ResourceLocation(\"owner\", \"Bad\")");
    }
    @Test void wrongFingerprint() throws Exception { exercise(ORIGINAL, false, true); }
}

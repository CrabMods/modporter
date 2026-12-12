package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ForgeBoundBlockStateTest {
    @TempDir Path project;
    private static final String FILTER = ".filter(Holder::isBound)";
    private static final String BRANCH =
        "if (ForgeRegistries.BLOCKS.getHolder(cell)" + FILTER + ".isEmpty()) continue;";
    private static final String CALL = "recordValue(cell, rows);";
    private static final String PRIVATE = "private static void recordValue";
    private static final String INPUT = """
        package fixture;
        import java.util.List;
        import java.util.Objects;
        import net.minecraft.core.Holder;
        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
        import net.minecraftforge.registries.ForgeRegistries;
        final class Keys {
            static void read(OreConfiguration config, List<String> rows) {
                for (var element : config.targetStates) {
                    final Block cell = element.state.getBlock();
                    if (ForgeRegistries.BLOCKS.getHolder(cell).filter(Holder::isBound).isEmpty()) continue;
                    rows.add(Objects.requireNonNull(cell.getRegistryName()).toString());
                    recordValue(cell, rows);
                }
            }
            private static void recordValue(Block value, List<String> rows) {
                rows.add("key=" + value.getRegistryName());
            }
        }
        """.replace("\n", "\r\n");

    private static String manifest(String property) throws Exception {
        String path = System.getProperty("modporter.test." + property + "Manifest");
        assumeTrue(path != null, "Requires the two historical and target named userdev manifests");
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(Path.of(path)));
        return HexFormat.of().formatHex(hash) + "\t" + path;
    }

    private static String replacement(String receiver) {
        return "net.minecraftforge.registries.ForgeRegistries.BLOCKS.getHolder(java.util.Objects.requireNonNull(" +
            receiver + ")).filter(net.minecraft.core.Holder::isBound).flatMap(net.minecraft.core.Holder::unwrapKey)" +
            ".map(net.minecraft.resources.ResourceKey::location).orElse(null)";
    }

    private void exercise(String source, int reads, boolean stateProfile) throws Exception {
        var file = Files.createDirectories(project.resolve("src/main/java/fixture")).resolve("Keys.java");
        Files.writeString(file, source);
        String input = String.join("\t", manifest("originalNamed"), manifest("namedResourceOld"),
            manifest("namedResourceTarget"));
        var pass = new ForgeBlockHolderLookup(input, true, stateProfile);
        var before = pass.analyze(project);
        assertEquals(source, Files.readString(file));
        var applied = pass.apply(project);
        assertEquals(before.getChanges(), applied.getChanges());
        assertEquals(before.getRefusals(), applied.getRefusals());
        assertEquals(before.getAcceptedMatches(), applied.getAcceptedMatches());
        assertTrue(applied.getErrors().isEmpty());
        assertTrue(applied.getFallbacks().isEmpty());
        if (reads == 0) {
            assertFalse(applied.getRefusals().isEmpty());
            assertTrue(applied.getChanges().isEmpty());
            assertTrue(applied.getAcceptedMatches().isEmpty());
            assertEquals(source, Files.readString(file));
        } else {
            assertTrue(applied.getRefusals().isEmpty(), applied.getRefusals().toString());
            assertEquals(Collections.nCopies(reads, "forge-typed-bound-block-state"), applied.getAcceptedMatches());
            assertEquals(source.replace("cell.getRegistryName()", replacement("cell"))
                .replace("value.getRegistryName()", replacement("value")), Files.readString(file));
        }
    }

    private void reject(String from, String to) throws Exception {
        String changed = INPUT.replace(from, to);
        assertNotEquals(INPUT, changed);
        exercise(changed, 0, true);
    }

    @Test void explicitBoundGuard() throws Exception { exercise(INPUT, 2, true); }
    @Test void oldProfileStaysOff() throws Exception { exercise(INPUT, 0, false); }
    @Test void stateIsNotProof() throws Exception { reject(BRANCH, ""); }
    @Test void unboundIntrusiveHolder() throws Exception { reject(FILTER, ""); }
    @Test void wrongValue() throws Exception {
        reject("getHolder(cell)", "getHolder(net.minecraft.world.level.block.Blocks.STONE)");
    }
    @Test void shadowedNamespace() throws Exception { reject(PRIVATE, "static int java = 0; " + PRIVATE); }
    @Test void assignmentInSink() throws Exception { reject("rows.add(\"key=", "value = null; rows.add(\"key="); }
    @Test void otherEntry() throws Exception {
        reject(PRIVATE, "static void external(Block b, List<String> rows) { recordValue(b, rows); } " + PRIVATE);
    }
    @Test void laterCallViaReference() throws Exception {
        reject(PRIVATE, "static java.util.function.BiConsumer<Block, List<String>> f = Keys::recordValue; " + PRIVATE);
    }
    @Test void exposedSink() throws Exception { reject(PRIVATE, "public static void recordValue"); }
    @Test void extraCallArgument() throws Exception {
        reject(CALL, "recordValue(Objects.requireNonNull(cell), rows);");
    }
    @Test void unsupportedUseStopsWholeProfile() throws Exception {
        reject("\"key=\" + value.getRegistryName()", "value.getRegistryName().toString()");
    }
    @Test void internalComment() throws Exception {
        reject("value.getRegistryName()", "value./* preserve */getRegistryName()");
    }
}

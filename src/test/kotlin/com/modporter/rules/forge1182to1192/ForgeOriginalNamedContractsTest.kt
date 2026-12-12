package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeOriginalNamedContractsTest {
    @TempDir lateinit var root: Path
    private val javaRoot get() = root.resolve("src/main/java")
    private val source = """
        package test;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.level.block.Blocks;
        import net.minecraftforge.event.entity.player.PlayerInteractEvent.RightClickBlock;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod("early")
        @Mod.EventBusSubscriber(modid="early", bus=Mod.EventBusSubscriber.Bus.FORGE)
        public final class Entry {
            private static final String ROOT = "early";
            static ResourceLocation key() {
                return new ResourceLocation(ROOT, "world/click");
            }
            @SubscribeEvent
            public static void run(RightClickBlock action) {
                if (action.getWorld().getBlockState(action.getPos()).getBlock() == Blocks.STONE) {
                    action.setCanceled(true);
                }
            }
        }
    """.trimIndent().replace("\n", "\r\n")

    private fun manifest(label: String): Path {
        val value = System.getProperty("modporter.test." + label + "Manifest")
        assumeTrue(value != null, "Authenticated original and bridge classpaths required")
        return Path.of(requireNotNull(value))
    }
    private fun role(path: Path) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))) +
            "\t" + path.toString()
    private val early get() = role(manifest("originalNamed"))
    private val intermediate get() = role(manifest("namedResourceOld"))
    private val target get() = role(manifest("namedResourceTarget"))
    private val pair get() = intermediate + "\t" + target

    private fun stage(text: String, name: String = "Entry.java"): Path {
        val path = javaRoot.resolve("test").resolve(name)
        Files.createDirectories(path.parent)
        return Files.writeString(path, text)
    }
    private fun rules(origin: String = early, other: String = pair) =
        ForgeNamedResourceContracts(pair, original = origin,
            publisher = ForgeNativeDataLifecycle(other, scheduling = false, interactions = true))

    private fun stop(pass: ForgeNamedResourceContracts, p: Path) {
        val original = Files.readString(p)
        for (result in listOf(pass.analyze(root), pass.apply(root))) {
            assertEquals(1, result.refusals.size, result.toString())
            assertTrue(result.acceptedMatches.isEmpty() && result.changes.isEmpty(), result.toString())
            assertEquals(original, Files.readString(p))
        }
    }
    @Test fun twoIndependentAttributionsCommitOneImage() {
        val p = stage(source)
        val pass = rules()
        val dry = pass.analyze(root)
        assertTrue(dry.refusals.isEmpty(), dry.toString())
        assertEquals(source, Files.readString(p))
        assertEquals(listOf("forge-named-constant-resource-factory", "forge-stock-interaction-virtual-world"),
            dry.acceptedMatches)
        val result = pass.apply(root)
        assertEquals(dry.changes, result.changes)
        assertEquals(source
            .replace("new ResourceLocation", "net.minecraft.resources.ResourceLocation.fromNamespaceAndPath")
            .replace("getWorld()", "getEntity().getCommandSenderWorld()"), Files.readString(p))
    }
    @Test fun bridgeOnlyMemberCannotPassForAnOriginalInput() {
        val p = stage(source)
        val other = stage("package test; class Helper { Object id() { return " +
            "net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(\"a\", \"x\"); } }", "Helper.java")
        val before = Files.readAllBytes(other)
        assertEquals(1, ForgeNamedResourceContracts(pair).analyze(root).changes.size)
        stop(rules(), p)
        assertArrayEquals(before, Files.readAllBytes(other))
    }
    @Test fun invalidWorldReceiverHoldsTheOtherwiseProvenConstant() =
        stop(rules(), stage(source.replace("action.getPos()", "action.getPos().above()")))
    @Test fun badKeyHoldsAnOtherwiseProvenStockCallback() =
        stop(rules(), stage(source.replace("new ResourceLocation(ROOT,", "new ResourceLocation(ROOT.trim(),")))
    @Test fun wrongOriginalRoleIsNotAnAlias() = stop(rules(intermediate), stage(source))
    @Test fun wrongTargetIsNotAnOriginalRole() = stop(rules(target), stage(source))
    @Test fun supplementIsNotAClasspathReplacement() = stop(rules(early + "\t" + intermediate), stage(source))
    @Test fun competingPublisherManifestCannotParticipate() =
        stop(rules(other = target + "\t" + intermediate), stage(source))
    @Test fun resignedManifestWithReorderedRolesHolds() {
        val rows = Files.readAllLines(manifest("originalNamed"))
        java.util.Collections.swap(rows, 3, 4)
        val altered = Files.writeString(root.resolve("reordered.tsv"), rows.joinToString("\n", postfix = "\n"))
        stop(rules(role(altered)), stage(source))
    }
    @Test fun sourceSDKShadowCannotBorrowBothProofs() {
        val p = stage(source)
        stage("package net.minecraft.example; final class Shadow {}", "Shadow.java")
        stop(rules(), p)
    }
    @Test fun missingSupplementCannotClaimTheComposedMode() {
        val p = stage(source)
        val pass = ForgeNamedResourceContracts(pair,
            publisher = ForgeNativeDataLifecycle(pair, scheduling = false, interactions = true))
        stop(pass, p)
    }
}


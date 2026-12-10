package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PinnedPortCandidate
import com.modporter.dependencies.PortCandidate
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge189AtomicLegacyRuntimePassTest {
    @TempDir lateinit var dir: Path

    private val runtimePin: PinnedPortCandidate
        get() {
            val jar = dir.resolve("sibling-runtime.jar")
            if (!Files.exists(jar)) Files.writeString(jar, "unit fixture, not trusted production")
            return PinnedPortCandidate(PortCandidate(
                Forge189LegacyRuntimePin.module, "forge@1.12.2", Forge189LegacyRuntimePin.coordinate,
                ".", "a".repeat(64), "https://example.invalid/unit-fixture", "a".repeat(40),
                "Test", listOf("com.modporter.runtime.forge1122.legacy."), "receipt", "b".repeat(64)
            ), dir, jar, dir.resolve("receipt"))
        }

    private val ownerSrc = """
        package example.test;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        @Mod(modid = "fixture", version = "1")
        class Entry {
            @Mod.EventHandler
            public void preInit(FMLPreInitializationEvent ev) { run(); }
            private void run() {}
        }
    """.trimIndent().replace("\n", "\r\n")

    private val callSrc = """
        package example.test;
        import net.minecraft.util.BlockPos;
        import net.minecraft.world.World;
        import net.minecraft.entity.player.EntityPlayer;
        class Owner {
            Object cast(World world, EntityPlayer player) {
                return wrap(world.getDifficultyForLocation(new BlockPos(player)), true);
            }
            Object wrap(Object val, boolean ignored) { return val; }
        }
    """.trimIndent().replace("\n", "\r\n")

    private fun stage(): Path {
        val project = Files.createDirectories(dir.resolve("input"))
        val java = Files.createDirectories(project.resolve("java"))
        val resources = Files.createDirectories(project.resolve("resources"))
        Files.writeString(resources.resolve("mcmod.info"), "[]")
        Files.writeString(java.resolve("Entry.java"), ownerSrc)
        Files.writeString(java.resolve("Owner.java"), callSrc)
        return project
    }

    @Test fun defaultOffHasNoSourceOrFileMutation() {
        val p = stage()
        val pass = ForgeBlockPosNativeDifficultyPass(null)
        val result = pass.apply(p)
        assertEquals(0, result.changes.size)
        assertEquals(callSrc, Files.readString(p.resolve("java/Owner.java")))
        assertEquals(ownerSrc, Files.readString(p.resolve("java/Entry.java")))
        assertFalse(Files.exists(p.resolve("build.gradle")))
        assertFalse(Files.exists(p.resolve("modporter-runtime")))
    }

    @Test fun validAtomicFixtureStagesSixEditsIdempotently() {
        val p = stage()
        val pass = ForgeBlockPosNativeDifficultyPass(runtimePin)
        assertEquals(6, pass.analyze(p).changes.size)
        assertEquals(ownerSrc, Files.readString(p.resolve("java/Entry.java")))
        assertFalse(Files.exists(p.resolve("build.gradle")))
        val result = pass.apply(p)
        assertEquals(6, result.changes.size)
        assertEquals(callSrc.replace("net.minecraft.util.BlockPos;", "net.minecraft.util.math.BlockPos;")
            .replace("world.getDifficultyForLocation(",
                "com.modporter.runtime.forge1122.legacy.LegacyWorldDifficulty.at(\"forge1122-legacy-world-difficulty/1\", world, "),
            Files.readString(p.resolve("java/Owner.java")))
        val entry = Files.readString(p.resolve("java/Entry.java"))
        assertTrue(entry.contains("required-after:modporter_legacy_runtime_1122@[1.0.0]"))
        assertTrue(entry.indexOf("requireWorldDifficulty(") in 1 until entry.indexOf("run();"))
        assertTrue(Files.readString(p.resolve("build.gradle")).contains("ContainedDeps"))
        assertEquals(0, pass.apply(p).changes.size)
    }

    @Test fun unsupportedBootstrapDoesNotPartiallyPortCallOrStageArtifact() {
        val p = stage()
        Files.writeString(p.resolve("java/Entry.java"), ownerSrc.replace("@Mod.EventHandler", "// not a native event"))
        assertEquals(0, ForgeBlockPosNativeDifficultyPass(runtimePin).apply(p).changes.size)
        assertEquals(callSrc, Files.readString(p.resolve("java/Owner.java")))
        assertFalse(Files.exists(p.resolve("modporter-runtime")))
    }

    @Test fun preservedOriginalBuildProfileDoesNotPartiallyPort() {
        val p = stage()
        val marker = "old build, preserve"
        Files.writeString(p.resolve("build.gradle"), marker)
        assertEquals(0, ForgeBlockPosNativeDifficultyPass(runtimePin).apply(p).changes.size)
        assertEquals(callSrc, Files.readString(p.resolve("java/Owner.java")))
        assertEquals(marker, Files.readString(p.resolve("build.gradle")))
    }
}

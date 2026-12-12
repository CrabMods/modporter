package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192WorldGenScalarsTest {
    @TempDir lateinit var root: Path
    private val gate = Forge1192WorldGenScalars
    private val base get() = root.resolve("src/main/java/witness")
    private val reads get() = base.resolve("WorldFacts.java")
    private val entry get() = base.resolve("ServiceFacts.java")
    private val facts = """
        package witness;
        import net.minecraft.world.level.storage.WorldData;
        public final class WorldFacts {
            public static long seed(WorldData data) {
                if (data == null) throw new IllegalArgumentException("level");
                return data.worldGenOptions().seed();
            }
            public static boolean structures(WorldData value) {
                if (value == null) throw new IllegalArgumentException("level");
                return value.worldGenOptions().generateStructures();
            }
            public static boolean bonus(WorldData value) {
                if (value == null) throw new IllegalArgumentException("level");
                return value.worldGenOptions().generateBonusChest();
            }
        }
    """.trimIndent()
    private val service = """
        package witness;
        import net.minecraft.server.MinecraftServer;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.gametest.framework.GameTestHelper;
        public final class ServiceFacts {
            public static long read(MinecraftServer server) {
                return server.getWorldData().worldGenOptions().seed();
            }
            public static boolean ready(GameTestHelper helper) {
                MinecraftServer server = helper.getLevel().getServer();
                return server.getWorldData().worldGenOptions().generateBonusChest();
            }
            static final class Session implements AutoCloseable {
                static boolean allowed(ServerLevel level) {
                    MinecraftServer selected = level.getServer();
                    return selected.getWorldData().worldGenOptions().generateStructures();
                }
                @Override public void close() {}
            }
        }
    """.trimIndent()

    private fun setup(a: String = facts, b: String = service) {
        base.createDirectories()
        reads.writeText(a)
        entry.writeText(b)
    }

    private fun unchanged(a: String = facts, b: String = service) {
        setup(a, b)
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val dry = gate.analyze(root)
        assertTrue(dry.refusals.isNotEmpty() && dry.changes.isEmpty(), a + b)
        val result = gate.apply(root)
        assertTrue(result.changes.isEmpty())
        assertEquals(dry.refusals, result.refusals)
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
    }

    @Test fun readsSixPrimitiveOptionsWithoutChangingAnyCaller() {
        val original = service.replace("    ", "\t").replace("\n", "\r\n")
        setup(b = original)
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val dry = gate.analyze(root)
        assertEquals(6, dry.changes.size, dry.refusals.toString())
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
        val wet = gate.apply(root)
        assertEquals(dry.changes, wet.changes)
        assertEquals(original.replace("worldGenOptions", "worldGenSettings"), entry.readText())
        assertEquals(facts.replace("worldGenOptions", "worldGenSettings"), reads.readText())
        assertTrue(gate.apply(root).changes.isEmpty())
    }

    @Test fun preservesUnrelatedNamesAndDebugProperty() {
        val extra = """
            static boolean debug(MinecraftServer server) {
                return server.getWorldData().isDebugWorld();
            }
        """.trimIndent() + "\n    // worldGenOptions() is not the same as isDebugWorld()"
        val original = service.dropLast(1).replace("().seed()", "() /* seed */ .seed()")
        setup(b = original + extra + "\n}")
        assertEquals(6, gate.apply(root).changes.size)
        assertEquals(original.replace("worldGenOptions", "worldGenSettings") + extra + "\n}", entry.readText())
        setup("class A { String s = \"WorldData.worldGenOptions()\"; }", service.replace("worldGenOptions", "other"))
        val inert = gate.apply(root)
        assertTrue(inert.changes.isEmpty() && inert.refusals.isEmpty())
    }

    @Test fun refusesEscapesAmbiguousOrNullableReadsWithoutPartialWrites() {
        for ((a, b) in listOf(
            "worldGenOptions().seed()" to "worldGenOptions()",
            "worldGenOptions().seed()" to "worldGenOptions().seed(1)",
            "worldGenOptions().seed()" to "worldGenOptions().someOtherKey()",
            "data.worldGenOptions().seed()" to "data::worldGenOptions",
            "data.worldGenOptions().seed()" to "find(data).worldGenOptions().seed()",
            "if (data == null)" to "if (data != null)",
            "if (data == null)" to "if (other == null)",
            "return data." to "data = other; return data.",
            "WorldData data" to "Object data",
            "net.minecraft.world.level.storage.WorldData" to "example.WorldData",
            "class WorldFacts" to "class WorldFacts<WorldData>",
            "class WorldFacts" to "class WorldFacts extends Other"
        )) unchanged(a = facts.replace(a, b))
    }

    @Test fun rejectsIndirectServerAndHiddenBindings() {
        for ((a, b) in listOf(
            "server.getWorldData()" to "server.getWorldData(1)",
            "return server.getWorldData()" to "server = other; return server.getWorldData()",
            "MinecraftServer selected" to "var selected",
            "level.getServer()" to "getLevel().getServer()",
            "helper.getLevel()" to "helper.fakeLevel()",
            "helper.getLevel()" to "helper.getLevel(0)",
            "GameTestHelper helper" to "Custom helper",
            "public static long read" to "public long read",
            "net.minecraft.server.MinecraftServer" to "other.MinecraftServer",
            "implements AutoCloseable" to "implements Unknown",
            "import net.minecraft.server.level.ServerLevel;" to "import net.minecraft.server.level.*;",
            "return selected." to "Runnable r = () -> { }; selected = other; return selected."
        )) unchanged(b = service.replace(a, b))
    }

    @Test fun rejectsSpoofedPeersAndDispatchIncludingNonMainSources() {
        val peer = root.resolve("src/test/java/Peer.java")
        peer.parent.createDirectories()
        for (source in listOf(
            "package net.minecraft.world.level.storage; class WorldData {}",
            "package net.minecraft.world.level.levelgen; class WorldGenSettings {}",
            "package net.minecraft.server; class MinecraftServer {}",
            "package net.minecraft.server.level; class ServerLevel {}",
            "package net.minecraft.gametest.framework; class GameTestHelper {}",
            "class Override extends GameTestHelper { public Other getLevel() { return x; } }",
            "class Override extends ServerLevel { public Other getServer() { return x; } }",
            "class Override extends MinecraftServer { public Other getWorldData() { return x; } }",
            "@Mixin(PrimaryLevelData.class) class Hook {}",
            "record Hook(Settings worldGenOptions) {}",
            "class Broken {"
        )) {
            peer.writeText(source)
            unchanged()
            peer.deleteIfExists()
        }
    }
}

package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ForgePlayerSpawnReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 2,
        mapOf(
            "src/main/java/grove/spawn/SpawnObservations.java" to "package grove.spawn;\n\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.level.Level;\nimport net.minecraftforge.event.entity.player.PlayerSetSpawnEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_spawn\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class SpawnObservations {\n    private static Player observed;\n    private static ResourceKey<Level> spawn;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeSpawn(PlayerSetSpawnEvent event) {\n        if (event.isCanceled() || event.getNewSpawn() == null) return;\n        observed = event.getPlayer();\n        spawn = event.getSpawnWorld();\n    }\n}\n",
            "src/main/java/grove/spawn/GroveSpawn.java" to "package grove.spawn;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_spawn\")\npublic final class GroveSpawn {}\n",
        ),
    )

    @Test
    fun dimensionOnlyPreservesExactBytesAndDisposition() = checkCase(
        "dimensionOnly", 1,
        mapOf(
            "src/main/java/grove/spawn/SpawnObservations.java" to "package grove.spawn;\n\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.level.Level;\nimport net.minecraftforge.event.entity.player.PlayerSetSpawnEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_spawn\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class SpawnObservations {\n    private static Player observed;\n    private static ResourceKey<Level> spawn;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeSpawn(PlayerSetSpawnEvent event) {\n        if (event.isCanceled() || event.getNewSpawn() == null) return;\n        spawn = event.getSpawnWorld();\n    }\n}\n",
            "src/main/java/grove/spawn/GroveSpawn.java" to "package grove.spawn;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_spawn\")\npublic final class GroveSpawn {}\n",
        ),
    )

    @Test
    fun markerPreservesExactBytesAndDisposition() = checkCase(
        "marker", 0,
        mapOf(
            "src/main/java/grove/spawn/SpawnObservations.java" to "package grove.spawn;\n\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.level.Level;\nimport net.minecraftforge.event.entity.player.PlayerSetSpawnEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_spawn\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class SpawnObservations {\n    private static Player observed;\n    private static ResourceKey<Level> spawn;\n\n    @SubscribeEvent\n    public static void observeSpawn(PlayerSetSpawnEvent event) {\n        if (event.isCanceled() || event.getNewSpawn() == null) return;\n        observed = event.getPlayer();\n        spawn = event.getSpawnWorld();\n    }\n}\n",
            "src/main/java/grove/spawn/GroveSpawn.java" to "package grove.spawn;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_spawn\")\npublic final class GroveSpawn {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/spawn/SpawnObservations.java" to "package grove.spawn;\n\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.level.Level;\nimport net.minecraftforge.event.entity.player.PlayerSetSpawnEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_spawn\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class SpawnObservations {\n    private static Player observed;\n    private static ResourceKey<Level> spawn;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeSpawn(PlayerSetSpawnEvent event) {\n        if (event.isCanceled() || event.getNewSpawn() == null) return;\n        observed = (Player) event.getEntity();\n        spawn = event.getSpawnWorld();\n    }\n}\n",
            "src/main/java/grove/spawn/GroveSpawn.java" to "package grove.spawn;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_spawn\")\npublic final class GroveSpawn {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/spawn/SpawnObservations.java" to "package grove.spawn;\n\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.level.Level;\nimport net.minecraftforge.event.entity.player.PlayerSetSpawnEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_spawn\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class SpawnObservations {\n    private static Player observed;\n    private static ResourceKey<Level> spawn;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeSpawn(PlayerSetSpawnEvent event) {\n        if (event.isCanceled() || event.getNewSpawn() == null) return;\n        observed = event.getPlayer();\n        java.util.function.Supplier<ResourceKey<Level>> delayed = event::getSpawnWorld;\n        spawn = delayed.get();\n    }\n}\n",
            "src/main/java/grove/spawn/GroveSpawn.java" to "package grove.spawn;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_spawn\")\npublic final class GroveSpawn {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/spawn/SpawnObservations.java" to "package grove.spawn;\n\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.level.Level;\nimport net.minecraftforge.event.entity.player.PlayerSetSpawnEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_spawn\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class SpawnObservations {\n    private static Player observed;\n    private static ResourceKey<Level> spawn;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeSpawn(PlayerSetSpawnEvent event) {\n        if (event.isCanceled() || event.getNewSpawn() == null) return;\n        observed = event.getPlayer();\n        spawn = event.getSpawnWorld();\n    }\n}\n",
            "src/main/java/grove/spawn/GroveSpawn.java" to "package grove.spawn;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_spawn\")\npublic final class GroveSpawn {}\n",
            "src/main/java/grove/spawn/Wiring.java" to "package grove.spawn;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(SpawnObservations::observeSpawn); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerSpawnReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerSpawnReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerSpawnReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerSpawnReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-spawn" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/spawn/SpawnObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player spawn subscriber; source retained") else emptyList(),
            a.skipped, label)
        paths.forEach { (file, text) -> kotlin.test.assertContentEquals(text.toByteArray(), Files.readAllBytes(file), label) }
        assertEquals(a, pass.apply(root), label)
        paths.forEach { (file, text) ->
            val expected = if (changes != 0 && root.relativize(file).toString() == callback)
                text.replace("event.getPlayer()", "event.getEntity()").replace("event.getSpawnWorld()", "event.getSpawnLevel()") else text
            kotlin.test.assertContentEquals(expected.toByteArray(), Files.readAllBytes(file), label)
        }
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}

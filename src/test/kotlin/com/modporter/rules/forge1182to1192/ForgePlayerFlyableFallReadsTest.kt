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

class ForgePlayerFlyableFallReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/flight/FallObservations.java" to "package grove.flight;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerFlyableFallEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_flight\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class FallObservations {\n    private static Player observed;\n    private static float distance;\n    private static float multiplier;\n\n    @SubscribeEvent\n    public static void observeFall(PlayerFlyableFallEvent event) {\n        observed = event.getPlayer();\n        distance = event.getDistance();\n        multiplier = event.getMultiplier();\n    }\n}\n",
            "src/main/java/grove/flight/GroveFlight.java" to "package grove.flight;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_flight\")\npublic final class GroveFlight {}\n",
        ),
    )

    @Test
    fun distancePreservesExactBytesAndDisposition() = checkCase(
        "distance", 1,
        mapOf(
            "src/main/java/grove/flight/FallObservations.java" to "package grove.flight;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerFlyableFallEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_flight\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class FallObservations {\n    private static Player observed;\n    private static float distance;\n    private static float multiplier;\n\n    @SubscribeEvent\n    public static void observeFall(PlayerFlyableFallEvent event) {\n        observed = event.getPlayer();\n        distance = event.getDistance();\n    }\n}\n",
            "src/main/java/grove/flight/GroveFlight.java" to "package grove.flight;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_flight\")\npublic final class GroveFlight {}\n",
        ),
    )

    @Test
    fun setterPreservesExactBytesAndDisposition() = checkCase(
        "setter", 0,
        mapOf(
            "src/main/java/grove/flight/FallObservations.java" to "package grove.flight;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerFlyableFallEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_flight\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class FallObservations {\n    private static Player observed;\n    private static float distance;\n    private static float multiplier;\n\n    @SubscribeEvent\n    public static void observeFall(PlayerFlyableFallEvent event) {\n        observed = event.getPlayer();\n        distance = event.getDistance();\n        event.setMultiplier(0F);\n    }\n}\n",
            "src/main/java/grove/flight/GroveFlight.java" to "package grove.flight;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_flight\")\npublic final class GroveFlight {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/flight/FallObservations.java" to "package grove.flight;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerFlyableFallEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_flight\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class FallObservations {\n    private static Player observed;\n    private static float distance;\n    private static float multiplier;\n\n    @SubscribeEvent\n    public static void observeFall(PlayerFlyableFallEvent event) {\n        observed = event.getPlayer();\n        distance = event.getDistance();\n        multiplier = event.getEntity().getId();\n    }\n}\n",
            "src/main/java/grove/flight/GroveFlight.java" to "package grove.flight;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_flight\")\npublic final class GroveFlight {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/flight/FallObservations.java" to "package grove.flight;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerFlyableFallEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_flight\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class FallObservations {\n    private static Player observed;\n    private static float distance;\n    private static float multiplier;\n\n    @SubscribeEvent\n    public static void observeFall(PlayerFlyableFallEvent event) {\n        observed = event.getPlayer();\n        distance = event.getDistance();\n        java.util.function.Supplier<Float> delayed = event::getMultiplier;\n        multiplier = delayed.get();\n    }\n}\n",
            "src/main/java/grove/flight/GroveFlight.java" to "package grove.flight;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_flight\")\npublic final class GroveFlight {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/flight/FallObservations.java" to "package grove.flight;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerFlyableFallEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_flight\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class FallObservations {\n    private static Player observed;\n    private static float distance;\n    private static float multiplier;\n\n    @SubscribeEvent\n    public static void observeFall(PlayerFlyableFallEvent event) {\n        observed = event.getPlayer();\n        distance = event.getDistance();\n        multiplier = event.getMultiplier();\n    }\n}\n",
            "src/main/java/grove/flight/GroveFlight.java" to "package grove.flight;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_flight\")\npublic final class GroveFlight {}\n",
            "src/main/java/grove/flight/Wiring.java" to "package grove.flight;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(FallObservations::observeFall); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerFlyableFallReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerFlyableFallReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerFlyableFallReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerFlyableFallReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-flyable-fall" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/flight/FallObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player flyable fall subscriber; source retained") else emptyList(),
            a.skipped, label)
        paths.forEach { (file, text) -> kotlin.test.assertContentEquals(text.toByteArray(), Files.readAllBytes(file), label) }
        assertEquals(a, pass.apply(root), label)
        paths.forEach { (file, text) ->
            val expected = if (changes != 0 && root.relativize(file).toString() == callback)
                text.replace("event.getPlayer()", "event.getEntity()") else text
            kotlin.test.assertContentEquals(expected.toByteArray(), Files.readAllBytes(file), label)
        }
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}

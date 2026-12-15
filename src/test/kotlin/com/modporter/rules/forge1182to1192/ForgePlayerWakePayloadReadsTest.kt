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

class ForgePlayerWakePayloadReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 2,
        mapOf(
            "src/main/java/grove/wake/WakeObservations.java" to "package grove.wake;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerWakeUpEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_wake\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class WakeObservations {\n    private static Player observed;\n    private static boolean worldUpdate;\n\n    @SubscribeEvent\n    public static void observeWake(PlayerWakeUpEvent event) {\n        if (!event.wakeImmediately()) return;\n        observed = event.getPlayer();\n        worldUpdate = event.updateWorld();\n    }\n}\n",
            "src/main/java/grove/wake/GroveWake.java" to "package grove.wake;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_wake\")\npublic final class GroveWake {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/wake/WakeObservations.java" to "package grove.wake;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerWakeUpEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_wake\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class WakeObservations {\n    private static Player observed;\n    private static boolean worldUpdate;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeWake(PlayerWakeUpEvent event) {\n        if (!event.wakeImmediately()) return;\n        worldUpdate = event.updateWorld();\n    }\n}\n",
            "src/main/java/grove/wake/GroveWake.java" to "package grove.wake;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_wake\")\npublic final class GroveWake {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/wake/WakeObservations.java" to "package grove.wake;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerWakeUpEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_wake\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class WakeObservations {\n    private static Player observed;\n    private static boolean worldUpdate;\n\n    @SubscribeEvent\n    public static void observeWake(PlayerWakeUpEvent event) {\n        if (!event.wakeImmediately()) return;\n        observed = event.getPlayer();\n        worldUpdate = event.getEntity().isAlive();\n    }\n}\n",
            "src/main/java/grove/wake/GroveWake.java" to "package grove.wake;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_wake\")\npublic final class GroveWake {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/wake/WakeObservations.java" to "package grove.wake;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerWakeUpEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_wake\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class WakeObservations {\n    private static Player observed;\n    private static boolean worldUpdate;\n\n    @SubscribeEvent\n    public static void observeWake(PlayerWakeUpEvent event) {\n        if (!event.wakeImmediately()) return;\n        observed = event.getPlayer();\n        java.util.function.BooleanSupplier later = event::updateWorld;\n        worldUpdate = later.getAsBoolean();\n    }\n}\n",
            "src/main/java/grove/wake/GroveWake.java" to "package grove.wake;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_wake\")\npublic final class GroveWake {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/wake/WakeObservations.java" to "package grove.wake;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerWakeUpEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_wake\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class WakeObservations {\n    private static Player observed;\n    private static boolean worldUpdate;\n\n    @SubscribeEvent\n    public static void observeWake(PlayerWakeUpEvent event) {\n        if (!event.wakeImmediately()) return;\n        observed = event.getPlayer();\n        worldUpdate = event.updateWorld();\n    }\n}\n",
            "src/main/java/grove/wake/GroveWake.java" to "package grove.wake;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_wake\")\npublic final class GroveWake {}\n",
            "src/main/java/grove/wake/OtherWiring.java" to "package grove.wake;\n\nimport net.minecraftforge.common.MinecraftForge;\n\nfinal class OtherWiring {\n    static void attach() {\n        MinecraftForge.EVENT_BUS.addListener(WakeObservations::observeWake);\n    }\n}\n",
        ),
    )

    @Test
    fun generatedPreservesExactBytesAndDisposition() = checkCase(
        "generated", 0,
        mapOf(
            "src/main/java/grove/wake/WakeObservations.java" to "package grove.wake;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerWakeUpEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_wake\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class WakeObservations {\n    private static Player observed;\n    private static boolean worldUpdate;\n\n    @SubscribeEvent\n    public static void observeWake(PlayerWakeUpEvent event) {\n        if (!event.wakeImmediately()) return;\n        observed = event.getPlayer();\n        worldUpdate = event.updateWorld();\n    }\n}\n",
            "src/main/java/grove/wake/GroveWake.java" to "package grove.wake;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_wake\")\npublic final class GroveWake {}\n",
            "src/generated/java/net/minecraftforge/event/entity/player/PlayerWakeUpEvent.java" to "package net.minecraftforge.event.entity.player;\n\npublic class PlayerWakeUpEvent {}\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerWakePayloadReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerWakePayloadReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerWakePayloadReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerWakePayloadReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-wake" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/wake/WakeObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player wake subscriber; source retained") else emptyList(),
            a.skipped, label)
        paths.forEach { (file, text) -> kotlin.test.assertContentEquals(text.toByteArray(), Files.readAllBytes(file), label) }
        assertEquals(a, pass.apply(root), label)
        paths.forEach { (file, text) ->
            val expected = if (changes != 0 && root.relativize(file).toString() == callback)
                text.replace("event.getPlayer()", "event.getEntity()").replace("event.updateWorld()", "event.updateLevel()") else text
            kotlin.test.assertContentEquals(expected.toByteArray(), Files.readAllBytes(file), label)
        }
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}

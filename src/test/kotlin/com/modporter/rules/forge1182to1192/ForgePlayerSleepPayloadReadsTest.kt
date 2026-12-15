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

class ForgePlayerSleepPayloadReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/rest/RestObservations.java" to "package grove.rest;\n\nimport net.minecraft.core.BlockPos;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerSleepInBedEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_rest\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class RestObservations {\n    private static Player observed;\n    private static BlockPos position;\n\n    @SubscribeEvent\n    public static void observeRest(PlayerSleepInBedEvent event) {\n        if (event.getOptionalPos().isEmpty()) return;\n        observed = event.getPlayer();\n        position = event.getPos();\n        Player.BedSleepingProblem original = event.getResultStatus();\n        if (original != null) event.setResult(original);\n    }\n}\n",
            "src/main/java/grove/rest/GroveRest.java" to "package grove.rest;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_rest\")\npublic final class GroveRest {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/rest/RestObservations.java" to "package grove.rest;\n\nimport net.minecraft.core.BlockPos;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerSleepInBedEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_rest\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class RestObservations {\n    private static Player observed;\n    private static BlockPos position;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeRest(PlayerSleepInBedEvent event) {\n        if (event.getOptionalPos().isEmpty()) return;\n        observed = event.getPlayer();\n        position = event.getPos();\n        Player.BedSleepingProblem original = event.getResultStatus();\n        if (original != null) event.setResult(original);\n    }\n}\n",
            "src/main/java/grove/rest/GroveRest.java" to "package grove.rest;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_rest\")\npublic final class GroveRest {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/rest/RestObservations.java" to "package grove.rest;\n\nimport net.minecraft.core.BlockPos;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerSleepInBedEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_rest\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class RestObservations {\n    private static Player observed;\n    private static BlockPos position;\n\n    @SubscribeEvent\n    public static void observeRest(PlayerSleepInBedEvent event) {\n        if (event.getOptionalPos().isEmpty()) return;\n        observed = event.getPlayer();\n        position = event.getEntity().blockPosition();\n        Player.BedSleepingProblem original = event.getResultStatus();\n        if (original != null) event.setResult(original);\n    }\n}\n",
            "src/main/java/grove/rest/GroveRest.java" to "package grove.rest;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_rest\")\npublic final class GroveRest {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/rest/RestObservations.java" to "package grove.rest;\n\nimport net.minecraft.core.BlockPos;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerSleepInBedEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_rest\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class RestObservations {\n    private static Player observed;\n    private static BlockPos position;\n\n    @SubscribeEvent\n    public static void observeRest(PlayerSleepInBedEvent event) {\n        if (event.getOptionalPos().isEmpty()) return;\n        observed = event.getPlayer();\n        java.util.function.Supplier<BlockPos> later = event::getPos;\n        position = later.get();\n        Player.BedSleepingProblem original = event.getResultStatus();\n        if (original != null) event.setResult(original);\n    }\n}\n",
            "src/main/java/grove/rest/GroveRest.java" to "package grove.rest;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_rest\")\npublic final class GroveRest {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/rest/RestObservations.java" to "package grove.rest;\n\nimport net.minecraft.core.BlockPos;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerSleepInBedEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_rest\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class RestObservations {\n    private static Player observed;\n    private static BlockPos position;\n\n    @SubscribeEvent\n    public static void observeRest(PlayerSleepInBedEvent event) {\n        if (event.getOptionalPos().isEmpty()) return;\n        observed = event.getPlayer();\n        position = event.getPos();\n        Player.BedSleepingProblem original = event.getResultStatus();\n        if (original != null) event.setResult(original);\n    }\n}\n",
            "src/main/java/grove/rest/GroveRest.java" to "package grove.rest;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_rest\")\npublic final class GroveRest {}\n",
            "src/main/java/grove/rest/OtherWiring.java" to "package grove.rest;\n\nimport net.minecraftforge.common.MinecraftForge;\n\nfinal class OtherWiring {\n    static void attach() {\n        MinecraftForge.EVENT_BUS.addListener(RestObservations::observeRest);\n    }\n}\n",
        ),
    )

    @Test
    fun generatedPreservesExactBytesAndDisposition() = checkCase(
        "generated", 0,
        mapOf(
            "src/main/java/grove/rest/RestObservations.java" to "package grove.rest;\n\nimport net.minecraft.core.BlockPos;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerSleepInBedEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_rest\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class RestObservations {\n    private static Player observed;\n    private static BlockPos position;\n\n    @SubscribeEvent\n    public static void observeRest(PlayerSleepInBedEvent event) {\n        if (event.getOptionalPos().isEmpty()) return;\n        observed = event.getPlayer();\n        position = event.getPos();\n        Player.BedSleepingProblem original = event.getResultStatus();\n        if (original != null) event.setResult(original);\n    }\n}\n",
            "src/main/java/grove/rest/GroveRest.java" to "package grove.rest;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_rest\")\npublic final class GroveRest {}\n",
            "src/generated/java/net/minecraftforge/event/entity/player/PlayerSleepInBedEvent.java" to "package net.minecraftforge.event.entity.player;\n\npublic class PlayerSleepInBedEvent {}\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerSleepPayloadReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerSleepPayloadReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerSleepPayloadReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerSleepPayloadReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-sleep" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/rest/RestObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player sleep subscriber; source retained") else emptyList(),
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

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

class ForgePlayerGameModeReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/gamemode/GameModeObservations.java" to "package grove.gamemode;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.level.GameType;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangeGameModeEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovegamemode\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class GameModeObservations {\n    @SubscribeEvent\n    public static void observeMode(PlayerChangeGameModeEvent event) {\n        Player subject = event.getPlayer();\n        GameType current = event.getCurrentGameMode();\n        GameType requested = event.getNewGameMode();\n        GameModeObservations.record(subject, current, requested);\n    }\n\n    private static void record(Player subject, GameType current, GameType requested) {}\n}\n",
            "src/main/java/grove/gamemode/GroveGameMode.java" to "package grove.gamemode;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovegamemode\")\npublic final class GroveGameMode {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/gamemode/GameModeObservations.java" to "package grove.gamemode;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.level.GameType;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangeGameModeEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovegamemode\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class GameModeObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeMode(PlayerChangeGameModeEvent event) {\n        Player subject = event.getPlayer();\n        GameType current = event.getCurrentGameMode();\n        GameType requested = event.getNewGameMode();\n        if (!event.isCanceled()) GameModeObservations.record(subject, current, requested);\n    }\n\n    private static void record(Player subject, GameType current, GameType requested) {}\n}\n",
            "src/main/java/grove/gamemode/GroveGameMode.java" to "package grove.gamemode;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovegamemode\")\npublic final class GroveGameMode {}\n",
        ),
    )

    @Test
    fun setterPreservesExactBytesAndDisposition() = checkCase(
        "setter", 0,
        mapOf(
            "src/main/java/grove/gamemode/GameModeObservations.java" to "package grove.gamemode;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.level.GameType;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangeGameModeEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovegamemode\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class GameModeObservations {\n    @SubscribeEvent\n    public static void observeMode(PlayerChangeGameModeEvent event) {\n        Player subject = event.getPlayer();\n        GameType current = event.getCurrentGameMode();\n        event.setNewGameMode(current);\n        GameType requested = event.getNewGameMode();\n        GameModeObservations.record(subject, current, requested);\n    }\n\n    private static void record(Player subject, GameType current, GameType requested) {}\n}\n",
            "src/main/java/grove/gamemode/GroveGameMode.java" to "package grove.gamemode;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovegamemode\")\npublic final class GroveGameMode {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/gamemode/GameModeObservations.java" to "package grove.gamemode;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.level.GameType;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangeGameModeEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovegamemode\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class GameModeObservations {\n    @SubscribeEvent\n    public static void observeMode(PlayerChangeGameModeEvent event) {\n        Player subject = event.getPlayer();\n        GameType current = event.getCurrentGameMode();\n        boolean alive = event.getEntity().isAlive();\n        GameType requested = event.getNewGameMode();\n        GameModeObservations.record(subject, current, requested);\n    }\n\n    private static void record(Player subject, GameType current, GameType requested) {}\n}\n",
            "src/main/java/grove/gamemode/GroveGameMode.java" to "package grove.gamemode;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovegamemode\")\npublic final class GroveGameMode {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/gamemode/GameModeObservations.java" to "package grove.gamemode;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.level.GameType;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangeGameModeEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovegamemode\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class GameModeObservations {\n    @SubscribeEvent\n    public static void observeMode(PlayerChangeGameModeEvent event) {\n        Player subject = event.getPlayer();\n        GameType current = event.getCurrentGameMode();\n        java.util.function.Supplier<GameType> readMode = event::getNewGameMode;\n        GameType requested = readMode.get();\n        GameModeObservations.record(subject, current, requested);\n    }\n\n    private static void record(Player subject, GameType current, GameType requested) {}\n}\n",
            "src/main/java/grove/gamemode/GroveGameMode.java" to "package grove.gamemode;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovegamemode\")\npublic final class GroveGameMode {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/gamemode/GameModeObservations.java" to "package grove.gamemode;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.level.GameType;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangeGameModeEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovegamemode\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class GameModeObservations {\n    @SubscribeEvent\n    public static void observeMode(PlayerChangeGameModeEvent event) {\n        Player subject = event.getPlayer();\n        GameType current = event.getCurrentGameMode();\n        GameType requested = event.getNewGameMode();\n        GameModeObservations.record(subject, current, requested);\n    }\n\n    private static void record(Player subject, GameType current, GameType requested) {}\n}\n",
            "src/main/java/grove/gamemode/GroveGameMode.java" to "package grove.gamemode;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovegamemode\")\npublic final class GroveGameMode {}\n",
            "src/main/java/grove/gamemode/Wiring.java" to "package grove.gamemode;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(GameModeObservations::observeMode); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerGameModeReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerGameModeReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerGameModeReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerGameModeReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-game-mode" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/gamemode/GameModeObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player game mode subscriber; source retained") else emptyList(),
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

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

class ForgePlayerLoadNoticeReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/playerload/PlayerLoadObservations.java" to "package grove.playerload;\n\nimport java.io.File;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.LoadFromFile;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayerload\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PlayerLoadObservations {\n    @SubscribeEvent\n    public static void observeLoad(LoadFromFile event) {\n        Player subject = event.getPlayer();\n        File directory = event.getPlayerDirectory();\n        String uuid = event.getPlayerUUID();\n        PlayerLoadObservations.record(subject, directory, uuid);\n    }\n\n    private static void record(Player subject, File directory, String uuid) {}\n}\n",
            "src/main/java/grove/playerload/GrovePlayerLoad.java" to "package grove.playerload;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayerload\")\npublic final class GrovePlayerLoad {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/playerload/PlayerLoadObservations.java" to "package grove.playerload;\n\nimport java.io.File;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.LoadFromFile;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayerload\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PlayerLoadObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeLoad(LoadFromFile event) {\n        Player subject = event.getPlayer();\n        File directory = event.getPlayerDirectory();\n        String uuid = event.getPlayerUUID();\n        PlayerLoadObservations.record(subject, directory, uuid);\n    }\n\n    private static void record(Player subject, File directory, String uuid) {}\n}\n",
            "src/main/java/grove/playerload/GrovePlayerLoad.java" to "package grove.playerload;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayerload\")\npublic final class GrovePlayerLoad {}\n",
        ),
    )

    @Test
    fun escapePreservesExactBytesAndDisposition() = checkCase(
        "escape", 0,
        mapOf(
            "src/main/java/grove/playerload/PlayerLoadObservations.java" to "package grove.playerload;\n\nimport java.io.File;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.LoadFromFile;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayerload\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PlayerLoadObservations {\n    @SubscribeEvent\n    public static void observeLoad(LoadFromFile event) {\n        Player subject = event.getPlayer();\n        PlayerLoadObservations.recordEvent(event);\n        File directory = event.getPlayerDirectory();\n        String uuid = event.getPlayerUUID();\n        PlayerLoadObservations.record(subject, directory, uuid);\n    }\n\n    private static void recordEvent(Object event) {}\n    private static void record(Player subject, File directory, String uuid) {}\n}\n",
            "src/main/java/grove/playerload/GrovePlayerLoad.java" to "package grove.playerload;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayerload\")\npublic final class GrovePlayerLoad {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/playerload/PlayerLoadObservations.java" to "package grove.playerload;\n\nimport java.io.File;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.LoadFromFile;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayerload\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PlayerLoadObservations {\n    @SubscribeEvent\n    public static void observeLoad(LoadFromFile event) {\n        Player subject = event.getPlayer();\n        boolean alive = event.getEntity().isAlive();\n        File directory = event.getPlayerDirectory();\n        String uuid = event.getPlayerUUID();\n        PlayerLoadObservations.record(subject, directory, uuid);\n    }\n\n    private static void record(Player subject, File directory, String uuid) {}\n}\n",
            "src/main/java/grove/playerload/GrovePlayerLoad.java" to "package grove.playerload;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayerload\")\npublic final class GrovePlayerLoad {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/playerload/PlayerLoadObservations.java" to "package grove.playerload;\n\nimport java.io.File;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.LoadFromFile;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayerload\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PlayerLoadObservations {\n    @SubscribeEvent\n    public static void observeLoad(LoadFromFile event) {\n        Player subject = event.getPlayer();\n        java.util.function.Supplier<File> readDirectory = event::getPlayerDirectory;\n        File directory = readDirectory.get();\n        String uuid = event.getPlayerUUID();\n        PlayerLoadObservations.record(subject, directory, uuid);\n    }\n\n    private static void record(Player subject, File directory, String uuid) {}\n}\n",
            "src/main/java/grove/playerload/GrovePlayerLoad.java" to "package grove.playerload;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayerload\")\npublic final class GrovePlayerLoad {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/playerload/PlayerLoadObservations.java" to "package grove.playerload;\n\nimport java.io.File;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.LoadFromFile;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayerload\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PlayerLoadObservations {\n    @SubscribeEvent\n    public static void observeLoad(LoadFromFile event) {\n        Player subject = event.getPlayer();\n        File directory = event.getPlayerDirectory();\n        String uuid = event.getPlayerUUID();\n        PlayerLoadObservations.record(subject, directory, uuid);\n    }\n\n    private static void record(Player subject, File directory, String uuid) {}\n}\n",
            "src/main/java/grove/playerload/GrovePlayerLoad.java" to "package grove.playerload;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayerload\")\npublic final class GrovePlayerLoad {}\n",
            "src/main/java/grove/playerload/Wiring.java" to "package grove.playerload;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(PlayerLoadObservations::observeLoad); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerLoadNoticeReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerLoadNoticeReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerLoadNoticeReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerLoadNoticeReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-load-notice" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/playerload/PlayerLoadObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player load notice subscriber; source retained") else emptyList(),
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

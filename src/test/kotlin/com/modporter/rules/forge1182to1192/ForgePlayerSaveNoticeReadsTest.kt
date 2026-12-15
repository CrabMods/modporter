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

class ForgePlayerSaveNoticeReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/playersave/PlayerSaveObservations.java" to "package grove.playersave;\n\nimport java.io.File;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.SaveToFile;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayersave\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PlayerSaveObservations {\n    @SubscribeEvent\n    public static void observeSave(SaveToFile event) {\n        Player subject = event.getPlayer();\n        File directory = event.getPlayerDirectory();\n        String uuid = event.getPlayerUUID();\n        PlayerSaveObservations.record(subject, directory, uuid);\n    }\n\n    private static void record(Player subject, File directory, String uuid) {}\n}\n",
            "src/main/java/grove/playersave/GrovePlayerSave.java" to "package grove.playersave;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayersave\")\npublic final class GrovePlayerSave {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/playersave/PlayerSaveObservations.java" to "package grove.playersave;\n\nimport java.io.File;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.SaveToFile;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayersave\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PlayerSaveObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeSave(SaveToFile event) {\n        Player subject = event.getPlayer();\n        File directory = event.getPlayerDirectory();\n        String uuid = event.getPlayerUUID();\n        PlayerSaveObservations.record(subject, directory, uuid);\n    }\n\n    private static void record(Player subject, File directory, String uuid) {}\n}\n",
            "src/main/java/grove/playersave/GrovePlayerSave.java" to "package grove.playersave;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayersave\")\npublic final class GrovePlayerSave {}\n",
        ),
    )

    @Test
    fun escapePreservesExactBytesAndDisposition() = checkCase(
        "escape", 0,
        mapOf(
            "src/main/java/grove/playersave/PlayerSaveObservations.java" to "package grove.playersave;\n\nimport java.io.File;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.SaveToFile;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayersave\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PlayerSaveObservations {\n    @SubscribeEvent\n    public static void observeSave(SaveToFile event) {\n        Player subject = event.getPlayer();\n        PlayerSaveObservations.recordEvent(event);\n        File directory = event.getPlayerDirectory();\n        String uuid = event.getPlayerUUID();\n        PlayerSaveObservations.record(subject, directory, uuid);\n    }\n\n    private static void recordEvent(Object event) {}\n    private static void record(Player subject, File directory, String uuid) {}\n}\n",
            "src/main/java/grove/playersave/GrovePlayerSave.java" to "package grove.playersave;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayersave\")\npublic final class GrovePlayerSave {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/playersave/PlayerSaveObservations.java" to "package grove.playersave;\n\nimport java.io.File;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.SaveToFile;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayersave\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PlayerSaveObservations {\n    @SubscribeEvent\n    public static void observeSave(SaveToFile event) {\n        Player subject = event.getPlayer();\n        boolean alive = event.getEntity().isAlive();\n        File directory = event.getPlayerDirectory();\n        String uuid = event.getPlayerUUID();\n        PlayerSaveObservations.record(subject, directory, uuid);\n    }\n\n    private static void record(Player subject, File directory, String uuid) {}\n}\n",
            "src/main/java/grove/playersave/GrovePlayerSave.java" to "package grove.playersave;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayersave\")\npublic final class GrovePlayerSave {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/playersave/PlayerSaveObservations.java" to "package grove.playersave;\n\nimport java.io.File;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.SaveToFile;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayersave\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PlayerSaveObservations {\n    @SubscribeEvent\n    public static void observeSave(SaveToFile event) {\n        Player subject = event.getPlayer();\n        java.util.function.Supplier<File> readDirectory = event::getPlayerDirectory;\n        File directory = readDirectory.get();\n        String uuid = event.getPlayerUUID();\n        PlayerSaveObservations.record(subject, directory, uuid);\n    }\n\n    private static void record(Player subject, File directory, String uuid) {}\n}\n",
            "src/main/java/grove/playersave/GrovePlayerSave.java" to "package grove.playersave;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayersave\")\npublic final class GrovePlayerSave {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/playersave/PlayerSaveObservations.java" to "package grove.playersave;\n\nimport java.io.File;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.SaveToFile;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayersave\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PlayerSaveObservations {\n    @SubscribeEvent\n    public static void observeSave(SaveToFile event) {\n        Player subject = event.getPlayer();\n        File directory = event.getPlayerDirectory();\n        String uuid = event.getPlayerUUID();\n        PlayerSaveObservations.record(subject, directory, uuid);\n    }\n\n    private static void record(Player subject, File directory, String uuid) {}\n}\n",
            "src/main/java/grove/playersave/GrovePlayerSave.java" to "package grove.playersave;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayersave\")\npublic final class GrovePlayerSave {}\n",
            "src/main/java/grove/playersave/Wiring.java" to "package grove.playersave;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(PlayerSaveObservations::observeSave); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerSaveNoticeReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerSaveNoticeReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerSaveNoticeReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerSaveNoticeReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-save-notice" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/playersave/PlayerSaveObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player save notice subscriber; source retained") else emptyList(),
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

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

class ForgePlayerNameFormatReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/namestyle/NameObservations.java" to "package grove.namestyle;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.network.chat.Component;\nimport net.minecraftforge.event.entity.player.PlayerEvent.NameFormat;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovenames\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class NameObservations {\n    @SubscribeEvent\n    public static void observeName(NameFormat event) {\n        Player subject = event.getPlayer();\n        Component username = event.getUsername();\n        Component display = event.getDisplayname();\n        NameObservations.record(subject, username, display);\n    }\n\n    private static void record(Player subject, Component username, Component display) {}\n}\n",
            "src/main/java/grove/namestyle/GroveNames.java" to "package grove.namestyle;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovenames\")\npublic final class GroveNames {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/namestyle/NameObservations.java" to "package grove.namestyle;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.network.chat.Component;\nimport net.minecraftforge.event.entity.player.PlayerEvent.NameFormat;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovenames\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class NameObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeName(NameFormat event) {\n        Player subject = event.getPlayer();\n        Component username = event.getUsername();\n        Component display = event.getDisplayname();\n        NameObservations.record(subject, username, display);\n    }\n\n    private static void record(Player subject, Component username, Component display) {}\n}\n",
            "src/main/java/grove/namestyle/GroveNames.java" to "package grove.namestyle;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovenames\")\npublic final class GroveNames {}\n",
        ),
    )

    @Test
    fun setterPreservesExactBytesAndDisposition() = checkCase(
        "setter", 0,
        mapOf(
            "src/main/java/grove/namestyle/NameObservations.java" to "package grove.namestyle;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.network.chat.Component;\nimport net.minecraftforge.event.entity.player.PlayerEvent.NameFormat;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovenames\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class NameObservations {\n    @SubscribeEvent\n    public static void observeName(NameFormat event) {\n        Player subject = event.getPlayer();\n        Component username = event.getUsername();\n        event.setDisplayname(username);\n        Component display = event.getDisplayname();\n        NameObservations.record(subject, username, display);\n    }\n\n    private static void record(Player subject, Component username, Component display) {}\n}\n",
            "src/main/java/grove/namestyle/GroveNames.java" to "package grove.namestyle;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovenames\")\npublic final class GroveNames {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/namestyle/NameObservations.java" to "package grove.namestyle;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.network.chat.Component;\nimport net.minecraftforge.event.entity.player.PlayerEvent.NameFormat;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovenames\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class NameObservations {\n    @SubscribeEvent\n    public static void observeName(NameFormat event) {\n        Player subject = event.getPlayer();\n        Component username = event.getUsername();\n        boolean alive = event.getEntity().isAlive();\n        Component display = event.getDisplayname();\n        NameObservations.record(subject, username, display);\n    }\n\n    private static void record(Player subject, Component username, Component display) {}\n}\n",
            "src/main/java/grove/namestyle/GroveNames.java" to "package grove.namestyle;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovenames\")\npublic final class GroveNames {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/namestyle/NameObservations.java" to "package grove.namestyle;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.network.chat.Component;\nimport net.minecraftforge.event.entity.player.PlayerEvent.NameFormat;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovenames\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class NameObservations {\n    @SubscribeEvent\n    public static void observeName(NameFormat event) {\n        Player subject = event.getPlayer();\n        Component username = event.getUsername();\n        java.util.function.Supplier<Component> readDisplay = event::getDisplayname;\n        Component display = readDisplay.get();\n        NameObservations.record(subject, username, display);\n    }\n\n    private static void record(Player subject, Component username, Component display) {}\n}\n",
            "src/main/java/grove/namestyle/GroveNames.java" to "package grove.namestyle;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovenames\")\npublic final class GroveNames {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/namestyle/NameObservations.java" to "package grove.namestyle;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.network.chat.Component;\nimport net.minecraftforge.event.entity.player.PlayerEvent.NameFormat;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovenames\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class NameObservations {\n    @SubscribeEvent\n    public static void observeName(NameFormat event) {\n        Player subject = event.getPlayer();\n        Component username = event.getUsername();\n        Component display = event.getDisplayname();\n        NameObservations.record(subject, username, display);\n    }\n\n    private static void record(Player subject, Component username, Component display) {}\n}\n",
            "src/main/java/grove/namestyle/GroveNames.java" to "package grove.namestyle;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovenames\")\npublic final class GroveNames {}\n",
            "src/main/java/grove/namestyle/Wiring.java" to "package grove.namestyle;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(NameObservations::observeName); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerNameFormatReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerNameFormatReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerNameFormatReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerNameFormatReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-name-format" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/namestyle/NameObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player name format subscriber; source retained") else emptyList(),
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

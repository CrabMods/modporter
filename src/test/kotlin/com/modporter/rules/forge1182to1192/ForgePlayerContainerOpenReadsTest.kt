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

class ForgePlayerContainerOpenReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/openmenu/OpenObservations.java" to "package grove.openmenu;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.inventory.AbstractContainerMenu;\nimport net.minecraftforge.event.entity.player.PlayerContainerEvent.Open;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_openmenu\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class OpenObservations {\n    private static Player observed;\n    private static AbstractContainerMenu opened;\n\n    @SubscribeEvent\n    public static void observeOpen(Open event) {\n        observed = event.getPlayer();\n        opened = event.getContainer();\n    }\n}\n",
            "src/main/java/grove/openmenu/GroveOpenMenus.java" to "package grove.openmenu;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_openmenu\")\npublic final class GroveOpenMenus {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/openmenu/OpenObservations.java" to "package grove.openmenu;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.inventory.AbstractContainerMenu;\nimport net.minecraftforge.event.entity.player.PlayerContainerEvent.Open;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_openmenu\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class OpenObservations {\n    private static Player observed;\n    private static AbstractContainerMenu opened;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeOpen(Open event) {\n        observed = event.getPlayer();\n        opened = event.getContainer();\n    }\n}\n",
            "src/main/java/grove/openmenu/GroveOpenMenus.java" to "package grove.openmenu;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_openmenu\")\npublic final class GroveOpenMenus {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/openmenu/OpenObservations.java" to "package grove.openmenu;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.inventory.AbstractContainerMenu;\nimport net.minecraftforge.event.entity.player.PlayerContainerEvent.Open;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_openmenu\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class OpenObservations {\n    private static Player observed;\n    private static AbstractContainerMenu opened;\n\n    @SubscribeEvent\n    public static void observeOpen(Open event) {\n        observed = event.getPlayer();\n        if (event.getEntity().isAlive()) return;\n    }\n}\n",
            "src/main/java/grove/openmenu/GroveOpenMenus.java" to "package grove.openmenu;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_openmenu\")\npublic final class GroveOpenMenus {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/openmenu/OpenObservations.java" to "package grove.openmenu;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.inventory.AbstractContainerMenu;\nimport net.minecraftforge.event.entity.player.PlayerContainerEvent.Open;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_openmenu\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class OpenObservations {\n    private static Player observed;\n    private static AbstractContainerMenu opened;\n\n    @SubscribeEvent\n    public static void observeOpen(Open event) {\n        observed = event.getPlayer();\n        java.util.function.Supplier<AbstractContainerMenu> delayed = event::getContainer;\n        opened = delayed.get();\n    }\n}\n",
            "src/main/java/grove/openmenu/GroveOpenMenus.java" to "package grove.openmenu;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_openmenu\")\npublic final class GroveOpenMenus {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/openmenu/OpenObservations.java" to "package grove.openmenu;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.inventory.AbstractContainerMenu;\nimport net.minecraftforge.event.entity.player.PlayerContainerEvent.Open;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_openmenu\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class OpenObservations {\n    private static Player observed;\n    private static AbstractContainerMenu opened;\n\n    @SubscribeEvent\n    public static void observeOpen(Open event) {\n        observed = event.getPlayer();\n        opened = event.getContainer();\n    }\n}\n",
            "src/main/java/grove/openmenu/GroveOpenMenus.java" to "package grove.openmenu;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_openmenu\")\npublic final class GroveOpenMenus {}\n",
            "src/main/java/grove/openmenu/Wiring.java" to "package grove.openmenu;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(OpenObservations::observeOpen); } }\n",
        ),
    )

    @Test
    fun generatedPreservesExactBytesAndDisposition() = checkCase(
        "generated", 0,
        mapOf(
            "src/main/java/grove/openmenu/OpenObservations.java" to "package grove.openmenu;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.inventory.AbstractContainerMenu;\nimport net.minecraftforge.event.entity.player.PlayerContainerEvent.Open;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_openmenu\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class OpenObservations {\n    private static Player observed;\n    private static AbstractContainerMenu opened;\n\n    @SubscribeEvent\n    public static void observeOpen(Open event) {\n        observed = event.getPlayer();\n        opened = event.getContainer();\n    }\n}\n",
            "src/main/java/grove/openmenu/GroveOpenMenus.java" to "package grove.openmenu;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_openmenu\")\npublic final class GroveOpenMenus {}\n",
            "src/generated/java/net/minecraftforge/event/entity/player/PlayerContainerEvent.java" to "package net.minecraftforge.event.entity.player;\npublic class PlayerContainerEvent { public static class Open {} }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerContainerOpenReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerContainerOpenReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerContainerOpenReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerContainerOpenReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-container-open" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/openmenu/OpenObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player container open subscriber; source retained") else emptyList(),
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

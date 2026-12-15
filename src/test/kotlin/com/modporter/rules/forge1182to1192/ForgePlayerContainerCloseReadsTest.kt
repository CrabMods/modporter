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

class ForgePlayerContainerCloseReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/menus/MenuObservations.java" to "package grove.menus;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.inventory.AbstractContainerMenu;\nimport net.minecraftforge.event.entity.player.PlayerContainerEvent.Close;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_menus\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class MenuObservations {\n    private static Player observed;\n    private static AbstractContainerMenu closed;\n\n    @SubscribeEvent\n    public static void observeClose(Close event) {\n        observed = event.getPlayer();\n        closed = event.getContainer();\n    }\n}\n",
            "src/main/java/grove/menus/GroveMenus.java" to "package grove.menus;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_menus\")\npublic final class GroveMenus {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/menus/MenuObservations.java" to "package grove.menus;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.inventory.AbstractContainerMenu;\nimport net.minecraftforge.event.entity.player.PlayerContainerEvent.Close;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_menus\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class MenuObservations {\n    private static Player observed;\n    private static AbstractContainerMenu closed;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeClose(Close event) {\n        observed = event.getPlayer();\n        closed = event.getContainer();\n    }\n}\n",
            "src/main/java/grove/menus/GroveMenus.java" to "package grove.menus;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_menus\")\npublic final class GroveMenus {}\n",
        ),
    )

    @Test
    fun openUnchangedPreservesExactBytesAndDisposition() = checkCase(
        "openUnchanged", 0,
        mapOf(
            "src/main/java/grove/menus/MenuObservations.java" to "package grove.menus;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.inventory.AbstractContainerMenu;\nimport net.minecraftforge.event.entity.player.PlayerContainerEvent.Open;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_menus\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class MenuObservations {\n    private static Player observed;\n    private static AbstractContainerMenu closed;\n\n    @SubscribeEvent\n    public static void observeClose(Open event) {\n        observed = event.getPlayer();\n        closed = event.getContainer();\n    }\n}\n",
            "src/main/java/grove/menus/GroveMenus.java" to "package grove.menus;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_menus\")\npublic final class GroveMenus {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/menus/MenuObservations.java" to "package grove.menus;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.inventory.AbstractContainerMenu;\nimport net.minecraftforge.event.entity.player.PlayerContainerEvent.Close;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_menus\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class MenuObservations {\n    private static Player observed;\n    private static AbstractContainerMenu closed;\n\n    @SubscribeEvent\n    public static void observeClose(Close event) {\n        observed = event.getPlayer();\n        if (event.getEntity().isAlive()) return;\n    }\n}\n",
            "src/main/java/grove/menus/GroveMenus.java" to "package grove.menus;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_menus\")\npublic final class GroveMenus {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/menus/MenuObservations.java" to "package grove.menus;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.inventory.AbstractContainerMenu;\nimport net.minecraftforge.event.entity.player.PlayerContainerEvent.Close;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_menus\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class MenuObservations {\n    private static Player observed;\n    private static AbstractContainerMenu closed;\n\n    @SubscribeEvent\n    public static void observeClose(Close event) {\n        observed = event.getPlayer();\n        java.util.function.Supplier<AbstractContainerMenu> delayed = event::getContainer;\n        closed = delayed.get();\n    }\n}\n",
            "src/main/java/grove/menus/GroveMenus.java" to "package grove.menus;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_menus\")\npublic final class GroveMenus {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/menus/MenuObservations.java" to "package grove.menus;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.inventory.AbstractContainerMenu;\nimport net.minecraftforge.event.entity.player.PlayerContainerEvent.Close;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_menus\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class MenuObservations {\n    private static Player observed;\n    private static AbstractContainerMenu closed;\n\n    @SubscribeEvent\n    public static void observeClose(Close event) {\n        observed = event.getPlayer();\n        closed = event.getContainer();\n    }\n}\n",
            "src/main/java/grove/menus/GroveMenus.java" to "package grove.menus;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_menus\")\npublic final class GroveMenus {}\n",
            "src/main/java/grove/menus/Wiring.java" to "package grove.menus;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(MenuObservations::observeClose); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerContainerCloseReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerContainerCloseReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerContainerCloseReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerContainerCloseReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-container-close" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/menus/MenuObservations.java"
        assertEquals(if (changes == 0 && label != "openUnchanged") listOf("$callback: unproved stock player container close subscriber; source retained") else emptyList(),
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

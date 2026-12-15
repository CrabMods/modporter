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

class ForgePlayerCloneObserverReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/playercopy/CloneObservations.java" to "package grove.playercopy;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.Clone;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayercopy\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class CloneObservations {\n    @SubscribeEvent\n    public static void observeClone(Clone event) {\n        Player subject = event.getPlayer();\n        Player previous = event.getOriginal();\n        boolean death = event.isWasDeath();\n        CloneObservations.record(subject, previous, death);\n    }\n\n    private static void record(Player subject, Player previous, boolean death) {}\n}\n",
            "src/main/java/grove/playercopy/GrovePlayerCopy.java" to "package grove.playercopy;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayercopy\")\npublic final class GrovePlayerCopy {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/playercopy/CloneObservations.java" to "package grove.playercopy;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.Clone;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayercopy\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class CloneObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeClone(Clone event) {\n        Player subject = event.getPlayer();\n        Player previous = event.getOriginal();\n        boolean death = event.isWasDeath();\n        CloneObservations.record(subject, previous, death);\n    }\n\n    private static void record(Player subject, Player previous, boolean death) {}\n}\n",
            "src/main/java/grove/playercopy/GrovePlayerCopy.java" to "package grove.playercopy;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayercopy\")\npublic final class GrovePlayerCopy {}\n",
        ),
    )

    @Test
    fun escapePreservesExactBytesAndDisposition() = checkCase(
        "escape", 0,
        mapOf(
            "src/main/java/grove/playercopy/CloneObservations.java" to "package grove.playercopy;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.Clone;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayercopy\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class CloneObservations {\n    @SubscribeEvent\n    public static void observeClone(Clone event) {\n        Player subject = event.getPlayer();\n        CloneObservations.recordEvent(event);\n        Player previous = event.getOriginal();\n        boolean death = event.isWasDeath();\n        CloneObservations.record(subject, previous, death);\n    }\n\n    private static void recordEvent(Object event) {}\n    private static void record(Player subject, Player previous, boolean death) {}\n}\n",
            "src/main/java/grove/playercopy/GrovePlayerCopy.java" to "package grove.playercopy;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayercopy\")\npublic final class GrovePlayerCopy {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/playercopy/CloneObservations.java" to "package grove.playercopy;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.Clone;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayercopy\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class CloneObservations {\n    @SubscribeEvent\n    public static void observeClone(Clone event) {\n        Player subject = event.getPlayer();\n        boolean alive = event.getEntity().isAlive();\n        Player previous = event.getOriginal();\n        boolean death = event.isWasDeath();\n        CloneObservations.record(subject, previous, death);\n    }\n\n    private static void record(Player subject, Player previous, boolean death) {}\n}\n",
            "src/main/java/grove/playercopy/GrovePlayerCopy.java" to "package grove.playercopy;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayercopy\")\npublic final class GrovePlayerCopy {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/playercopy/CloneObservations.java" to "package grove.playercopy;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.Clone;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayercopy\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class CloneObservations {\n    @SubscribeEvent\n    public static void observeClone(Clone event) {\n        Player subject = event.getPlayer();\n        java.util.function.Supplier<Player> readOriginal = event::getOriginal;\n        Player previous = readOriginal.get();\n        boolean death = event.isWasDeath();\n        CloneObservations.record(subject, previous, death);\n    }\n\n    private static void record(Player subject, Player previous, boolean death) {}\n}\n",
            "src/main/java/grove/playercopy/GrovePlayerCopy.java" to "package grove.playercopy;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayercopy\")\npublic final class GrovePlayerCopy {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/playercopy/CloneObservations.java" to "package grove.playercopy;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.Clone;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveplayercopy\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class CloneObservations {\n    @SubscribeEvent\n    public static void observeClone(Clone event) {\n        Player subject = event.getPlayer();\n        Player previous = event.getOriginal();\n        boolean death = event.isWasDeath();\n        CloneObservations.record(subject, previous, death);\n    }\n\n    private static void record(Player subject, Player previous, boolean death) {}\n}\n",
            "src/main/java/grove/playercopy/GrovePlayerCopy.java" to "package grove.playercopy;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveplayercopy\")\npublic final class GrovePlayerCopy {}\n",
            "src/main/java/grove/playercopy/Wiring.java" to "package grove.playercopy;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(CloneObservations::observeClone); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerCloneObserverReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerCloneObserverReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerCloneObserverReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerCloneObserverReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-clone-observer" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/playercopy/CloneObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player clone observer subscriber; source retained") else emptyList(),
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

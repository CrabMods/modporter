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

class ForgePlayerBreakSpeedReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/mining/SpeedObservations.java" to "package grove.mining;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.BreakSpeed;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_mining\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class SpeedObservations {\n    private static Player observed;\n    private static float speed;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeSpeed(BreakSpeed event) {\n        if (event.isCanceled()) return;\n        observed = event.getPlayer();\n        speed = event.getNewSpeed();\n    }\n}\n",
            "src/main/java/grove/mining/GroveMining.java" to "package grove.mining;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_mining\")\npublic final class GroveMining {}\n",
        ),
    )

    @Test
    fun originalSpeedPreservesExactBytesAndDisposition() = checkCase(
        "originalSpeed", 1,
        mapOf(
            "src/main/java/grove/mining/SpeedObservations.java" to "package grove.mining;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.BreakSpeed;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_mining\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class SpeedObservations {\n    private static Player observed;\n    private static float speed;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeSpeed(BreakSpeed event) {\n        if (event.isCanceled()) return;\n        observed = event.getPlayer();\n        speed = event.getOriginalSpeed();\n    }\n}\n",
            "src/main/java/grove/mining/GroveMining.java" to "package grove.mining;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_mining\")\npublic final class GroveMining {}\n",
        ),
    )

    @Test
    fun positionPreservesExactBytesAndDisposition() = checkCase(
        "position", 0,
        mapOf(
            "src/main/java/grove/mining/SpeedObservations.java" to "package grove.mining;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.BreakSpeed;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_mining\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class SpeedObservations {\n    private static Player observed;\n    private static float speed;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeSpeed(BreakSpeed event) {\n        if (event.isCanceled() || event.getPos().getY() == -1) return;\n        observed = event.getPlayer();\n        speed = event.getNewSpeed();\n    }\n}\n",
            "src/main/java/grove/mining/GroveMining.java" to "package grove.mining;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_mining\")\npublic final class GroveMining {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/mining/SpeedObservations.java" to "package grove.mining;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.BreakSpeed;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_mining\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class SpeedObservations {\n    private static Player observed;\n    private static float speed;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeSpeed(BreakSpeed event) {\n        if (event.isCanceled()) return;\n        observed = event.getPlayer();\n        speed = event.getEntity().getId();\n    }\n}\n",
            "src/main/java/grove/mining/GroveMining.java" to "package grove.mining;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_mining\")\npublic final class GroveMining {}\n",
        ),
    )

    @Test
    fun markerPreservesExactBytesAndDisposition() = checkCase(
        "marker", 0,
        mapOf(
            "src/main/java/grove/mining/SpeedObservations.java" to "package grove.mining;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.BreakSpeed;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_mining\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class SpeedObservations {\n    private static Player observed;\n    private static float speed;\n\n    @SubscribeEvent\n    public static void observeSpeed(BreakSpeed event) {\n        if (event.isCanceled()) return;\n        observed = event.getPlayer();\n        speed = event.getNewSpeed();\n    }\n}\n",
            "src/main/java/grove/mining/GroveMining.java" to "package grove.mining;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_mining\")\npublic final class GroveMining {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/mining/SpeedObservations.java" to "package grove.mining;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.BreakSpeed;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_mining\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class SpeedObservations {\n    private static Player observed;\n    private static float speed;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeSpeed(BreakSpeed event) {\n        if (event.isCanceled()) return;\n        observed = event.getPlayer();\n        speed = event.getNewSpeed();\n    }\n}\n",
            "src/main/java/grove/mining/GroveMining.java" to "package grove.mining;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_mining\")\npublic final class GroveMining {}\n",
            "src/main/java/grove/mining/Wiring.java" to "package grove.mining;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(SpeedObservations::observeSpeed); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerBreakSpeedReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerBreakSpeedReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerBreakSpeedReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerBreakSpeedReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-break-speed" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/mining/SpeedObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player break speed subscriber; source retained") else emptyList(),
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

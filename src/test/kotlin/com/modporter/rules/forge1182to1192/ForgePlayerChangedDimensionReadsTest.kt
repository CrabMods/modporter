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

class ForgePlayerChangedDimensionReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/dimension/DimensionObservations.java" to "package grove.dimension;\n\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.level.Level;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovedimension\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class DimensionObservations {\n    @SubscribeEvent\n    public static void observeDimension(PlayerChangedDimensionEvent event) {\n        Player subject = event.getPlayer();\n        ResourceKey<Level> from = event.getFrom();\n        ResourceKey<Level> to = event.getTo();\n        DimensionObservations.record(subject, from, to);\n    }\n\n    private static void record(Player subject, ResourceKey<Level> from, ResourceKey<Level> to) {}\n}\n",
            "src/main/java/grove/dimension/GroveDimension.java" to "package grove.dimension;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovedimension\")\npublic final class GroveDimension {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/dimension/DimensionObservations.java" to "package grove.dimension;\n\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.level.Level;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovedimension\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class DimensionObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeDimension(PlayerChangedDimensionEvent event) {\n        Player subject = event.getPlayer();\n        ResourceKey<Level> from = event.getFrom();\n        ResourceKey<Level> to = event.getTo();\n        DimensionObservations.record(subject, from, to);\n    }\n\n    private static void record(Player subject, ResourceKey<Level> from, ResourceKey<Level> to) {}\n}\n",
            "src/main/java/grove/dimension/GroveDimension.java" to "package grove.dimension;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovedimension\")\npublic final class GroveDimension {}\n",
        ),
    )

    @Test
    fun escapePreservesExactBytesAndDisposition() = checkCase(
        "escape", 0,
        mapOf(
            "src/main/java/grove/dimension/DimensionObservations.java" to "package grove.dimension;\n\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.level.Level;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovedimension\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class DimensionObservations {\n    @SubscribeEvent\n    public static void observeDimension(PlayerChangedDimensionEvent event) {\n        Player subject = event.getPlayer();\n        DimensionObservations.recordEvent(event);\n        ResourceKey<Level> from = event.getFrom();\n        ResourceKey<Level> to = event.getTo();\n        DimensionObservations.record(subject, from, to);\n    }\n\n    private static void recordEvent(Object event) {}\n    private static void record(Player subject, ResourceKey<Level> from, ResourceKey<Level> to) {}\n}\n",
            "src/main/java/grove/dimension/GroveDimension.java" to "package grove.dimension;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovedimension\")\npublic final class GroveDimension {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/dimension/DimensionObservations.java" to "package grove.dimension;\n\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.level.Level;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovedimension\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class DimensionObservations {\n    @SubscribeEvent\n    public static void observeDimension(PlayerChangedDimensionEvent event) {\n        Player subject = event.getPlayer();\n        boolean alive = event.getEntity().isAlive();\n        ResourceKey<Level> from = event.getFrom();\n        ResourceKey<Level> to = event.getTo();\n        DimensionObservations.record(subject, from, to);\n    }\n\n    private static void record(Player subject, ResourceKey<Level> from, ResourceKey<Level> to) {}\n}\n",
            "src/main/java/grove/dimension/GroveDimension.java" to "package grove.dimension;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovedimension\")\npublic final class GroveDimension {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/dimension/DimensionObservations.java" to "package grove.dimension;\n\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.level.Level;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovedimension\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class DimensionObservations {\n    @SubscribeEvent\n    public static void observeDimension(PlayerChangedDimensionEvent event) {\n        Player subject = event.getPlayer();\n        java.util.function.Supplier<ResourceKey<Level>> readFrom = event::getFrom;\n        ResourceKey<Level> from = readFrom.get();\n        ResourceKey<Level> to = event.getTo();\n        DimensionObservations.record(subject, from, to);\n    }\n\n    private static void record(Player subject, ResourceKey<Level> from, ResourceKey<Level> to) {}\n}\n",
            "src/main/java/grove/dimension/GroveDimension.java" to "package grove.dimension;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovedimension\")\npublic final class GroveDimension {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/dimension/DimensionObservations.java" to "package grove.dimension;\n\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.level.Level;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovedimension\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class DimensionObservations {\n    @SubscribeEvent\n    public static void observeDimension(PlayerChangedDimensionEvent event) {\n        Player subject = event.getPlayer();\n        ResourceKey<Level> from = event.getFrom();\n        ResourceKey<Level> to = event.getTo();\n        DimensionObservations.record(subject, from, to);\n    }\n\n    private static void record(Player subject, ResourceKey<Level> from, ResourceKey<Level> to) {}\n}\n",
            "src/main/java/grove/dimension/GroveDimension.java" to "package grove.dimension;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovedimension\")\npublic final class GroveDimension {}\n",
            "src/main/java/grove/dimension/Wiring.java" to "package grove.dimension;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(DimensionObservations::observeDimension); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerChangedDimensionReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerChangedDimensionReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerChangedDimensionReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerChangedDimensionReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-changed-dimension" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/dimension/DimensionObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player changed dimension subscriber; source retained") else emptyList(),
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

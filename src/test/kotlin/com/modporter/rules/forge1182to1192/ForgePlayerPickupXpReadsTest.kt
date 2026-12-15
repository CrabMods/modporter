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

class ForgePlayerPickupXpReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/orbs/OrbObservations.java" to "package grove.orbs;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerXpEvent.PickupXp;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_orbs\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class OrbObservations {\n    private static Player observed;\n    private static net.minecraft.world.entity.ExperienceOrb lastOrb;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeOrb(PickupXp event) {\n        if (event.isCanceled()) return;\n        observed = event.getPlayer();\n        lastOrb = event.getOrb();\n    }\n}\n",
            "src/main/java/grove/orbs/GroveOrbs.java" to "package grove.orbs;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_orbs\")\npublic final class GroveOrbs {}\n",
        ),
    )

    @Test
    fun amountPreservesExactBytesAndDisposition() = checkCase(
        "amount", 1,
        mapOf(
            "src/main/java/grove/orbs/OrbObservations.java" to "package grove.orbs;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerXpEvent.PickupXp;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_orbs\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class OrbObservations {\n    private static Player observed;\n    private static net.minecraft.world.entity.ExperienceOrb lastOrb;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeOrb(PickupXp event) {\n        if (event.isCanceled()) return;\n        observed = event.getPlayer();\n        lastOrb = event.getOrb();\n        if (lastOrb == null) event.setCanceled(true);\n    }\n}\n",
            "src/main/java/grove/orbs/GroveOrbs.java" to "package grove.orbs;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_orbs\")\npublic final class GroveOrbs {}\n",
        ),
    )

    @Test
    fun markerPreservesExactBytesAndDisposition() = checkCase(
        "marker", 0,
        mapOf(
            "src/main/java/grove/orbs/OrbObservations.java" to "package grove.orbs;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerXpEvent.PickupXp;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_orbs\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class OrbObservations {\n    private static Player observed;\n    private static net.minecraft.world.entity.ExperienceOrb lastOrb;\n\n    @SubscribeEvent\n    public static void observeOrb(PickupXp event) {\n        if (event.isCanceled()) return;\n        observed = event.getPlayer();\n        lastOrb = event.getOrb();\n    }\n}\n",
            "src/main/java/grove/orbs/GroveOrbs.java" to "package grove.orbs;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_orbs\")\npublic final class GroveOrbs {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/orbs/OrbObservations.java" to "package grove.orbs;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerXpEvent.PickupXp;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_orbs\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class OrbObservations {\n    private static Player observed;\n    private static net.minecraft.world.entity.ExperienceOrb lastOrb;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeOrb(PickupXp event) {\n        if (event.isCanceled()) return;\n        observed = event.getPlayer();\n        if (event.getEntity().isAlive()) return;\n    }\n}\n",
            "src/main/java/grove/orbs/GroveOrbs.java" to "package grove.orbs;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_orbs\")\npublic final class GroveOrbs {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/orbs/OrbObservations.java" to "package grove.orbs;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerXpEvent.PickupXp;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_orbs\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class OrbObservations {\n    private static Player observed;\n    private static net.minecraft.world.entity.ExperienceOrb lastOrb;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeOrb(PickupXp event) {\n        if (event.isCanceled()) return;\n        observed = event.getPlayer();\n        java.util.function.Supplier<net.minecraft.world.entity.ExperienceOrb> later = event::getOrb;\n        lastOrb = later.get();\n    }\n}\n",
            "src/main/java/grove/orbs/GroveOrbs.java" to "package grove.orbs;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_orbs\")\npublic final class GroveOrbs {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/orbs/OrbObservations.java" to "package grove.orbs;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerXpEvent.PickupXp;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grove_orbs\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class OrbObservations {\n    private static Player observed;\n    private static net.minecraft.world.entity.ExperienceOrb lastOrb;\n\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeOrb(PickupXp event) {\n        if (event.isCanceled()) return;\n        observed = event.getPlayer();\n        lastOrb = event.getOrb();\n    }\n}\n",
            "src/main/java/grove/orbs/GroveOrbs.java" to "package grove.orbs;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grove_orbs\")\npublic final class GroveOrbs {}\n",
            "src/main/java/grove/orbs/Wiring.java" to "package grove.orbs;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(OrbObservations::observeOrb); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerPickupXpReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerPickupXpReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerPickupXpReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerPickupXpReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-pickup-xp" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/orbs/OrbObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player XP pickup subscriber; source retained") else emptyList(),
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

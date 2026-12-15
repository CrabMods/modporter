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

class ForgeLivingFallReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/falling/FallObservations.java" to "package grove.falling;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingFallEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovefall\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class FallObservations {\n    @SubscribeEvent\n    public static void observeFall(LivingFallEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float distance = event.getDistance();\n        float multiplier = event.getDamageMultiplier();\n        FallObservations.record(subject, distance, multiplier);\n    }\n\n    private static void record(LivingEntity subject, float distance, float multiplier) {}\n}\n",
            "src/main/java/grove/falling/GroveFall.java" to "package grove.falling;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovefall\")\npublic final class GroveFall {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/falling/FallObservations.java" to "package grove.falling;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingFallEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovefall\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class FallObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeFall(LivingFallEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float distance = event.getDistance();\n        float multiplier = event.isCanceled() ? 0.0F : event.getDamageMultiplier();\n        FallObservations.record(subject, distance, multiplier);\n    }\n\n    private static void record(LivingEntity subject, float distance, float multiplier) {}\n}\n",
            "src/main/java/grove/falling/GroveFall.java" to "package grove.falling;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovefall\")\npublic final class GroveFall {}\n",
        ),
    )

    @Test
    fun setterPreservesExactBytesAndDisposition() = checkCase(
        "setter", 0,
        mapOf(
            "src/main/java/grove/falling/FallObservations.java" to "package grove.falling;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingFallEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovefall\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class FallObservations {\n    @SubscribeEvent\n    public static void observeFall(LivingFallEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float distance = event.getDistance();\n        event.setDistance(0.0F);\n        float multiplier = event.getDamageMultiplier();\n        FallObservations.record(subject, distance, multiplier);\n    }\n\n    private static void record(LivingEntity subject, float distance, float multiplier) {}\n}\n",
            "src/main/java/grove/falling/GroveFall.java" to "package grove.falling;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovefall\")\npublic final class GroveFall {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/falling/FallObservations.java" to "package grove.falling;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingFallEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovefall\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class FallObservations {\n    @SubscribeEvent\n    public static void observeFall(LivingFallEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float distance = event.getDistance();\n        boolean alive = event.getEntity().isAlive();\n        float multiplier = event.getDamageMultiplier();\n        FallObservations.record(subject, distance, multiplier);\n    }\n\n    private static void record(LivingEntity subject, float distance, float multiplier) {}\n}\n",
            "src/main/java/grove/falling/GroveFall.java" to "package grove.falling;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovefall\")\npublic final class GroveFall {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/falling/FallObservations.java" to "package grove.falling;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingFallEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovefall\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class FallObservations {\n    @SubscribeEvent\n    public static void observeFall(LivingFallEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float distance = event.getDistance();\n        java.util.function.DoubleSupplier readMultiplier = event::getDamageMultiplier;\n        float multiplier = (float) readMultiplier.getAsDouble();\n        FallObservations.record(subject, distance, multiplier);\n    }\n\n    private static void record(LivingEntity subject, float distance, float multiplier) {}\n}\n",
            "src/main/java/grove/falling/GroveFall.java" to "package grove.falling;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovefall\")\npublic final class GroveFall {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/falling/FallObservations.java" to "package grove.falling;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingFallEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovefall\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class FallObservations {\n    @SubscribeEvent\n    public static void observeFall(LivingFallEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float distance = event.getDistance();\n        float multiplier = event.getDamageMultiplier();\n        FallObservations.record(subject, distance, multiplier);\n    }\n\n    private static void record(LivingEntity subject, float distance, float multiplier) {}\n}\n",
            "src/main/java/grove/falling/GroveFall.java" to "package grove.falling;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovefall\")\npublic final class GroveFall {}\n",
            "src/main/java/grove/falling/Wiring.java" to "package grove.falling;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(FallObservations::observeFall); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeLivingFallReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeLivingFallReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeLivingFallReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeLivingFallReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-living-fall" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/falling/FallObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock living fall subscriber; source retained") else emptyList(),
            a.skipped, label)
        paths.forEach { (file, text) -> kotlin.test.assertContentEquals(text.toByteArray(), Files.readAllBytes(file), label) }
        assertEquals(a, pass.apply(root), label)
        paths.forEach { (file, text) ->
            val expected = if (changes != 0 && root.relativize(file).toString() == callback)
                text.replace("event.getEntityLiving()", "event.getEntity()") else text
            kotlin.test.assertContentEquals(expected.toByteArray(), Files.readAllBytes(file), label)
        }
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}

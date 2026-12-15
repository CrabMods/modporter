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

class ForgeLivingKnockbackReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/knockback/KnockbackObservations.java" to "package grove.knockback;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingKnockBackEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveknockback\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class KnockbackObservations {\n    @SubscribeEvent\n    public static void observeKnockback(LivingKnockBackEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float strength = event.getStrength();\n        float original = event.getOriginalStrength();\n        double x = event.getRatioX();\n        double z = event.getRatioZ();\n        KnockbackObservations.record(subject, strength, original, x, z);\n    }\n\n    private static void record(LivingEntity subject, float strength, float original, double x, double z) {}\n}\n",
            "src/main/java/grove/knockback/GroveKnockback.java" to "package grove.knockback;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveknockback\")\npublic final class GroveKnockback {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/knockback/KnockbackObservations.java" to "package grove.knockback;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingKnockBackEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveknockback\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class KnockbackObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeKnockback(LivingKnockBackEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float strength = event.isCanceled() ? 0.0F : event.getStrength();\n        float original = event.getOriginalStrength();\n        double x = event.getRatioX();\n        double z = event.getRatioZ();\n        KnockbackObservations.record(subject, strength, original, x, z);\n    }\n\n    private static void record(LivingEntity subject, float strength, float original, double x, double z) {}\n}\n",
            "src/main/java/grove/knockback/GroveKnockback.java" to "package grove.knockback;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveknockback\")\npublic final class GroveKnockback {}\n",
        ),
    )

    @Test
    fun setterPreservesExactBytesAndDisposition() = checkCase(
        "setter", 0,
        mapOf(
            "src/main/java/grove/knockback/KnockbackObservations.java" to "package grove.knockback;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingKnockBackEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveknockback\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class KnockbackObservations {\n    @SubscribeEvent\n    public static void observeKnockback(LivingKnockBackEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        event.setStrength(0.0F);\n        float strength = event.getStrength();\n        float original = event.getOriginalStrength();\n        double x = event.getRatioX();\n        double z = event.getRatioZ();\n        KnockbackObservations.record(subject, strength, original, x, z);\n    }\n\n    private static void record(LivingEntity subject, float strength, float original, double x, double z) {}\n}\n",
            "src/main/java/grove/knockback/GroveKnockback.java" to "package grove.knockback;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveknockback\")\npublic final class GroveKnockback {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/knockback/KnockbackObservations.java" to "package grove.knockback;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingKnockBackEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveknockback\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class KnockbackObservations {\n    @SubscribeEvent\n    public static void observeKnockback(LivingKnockBackEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float strength = event.getStrength();\n        boolean alive = event.getEntity().isAlive();\n        float original = event.getOriginalStrength();\n        double x = event.getRatioX();\n        double z = event.getRatioZ();\n        KnockbackObservations.record(subject, strength, original, x, z);\n    }\n\n    private static void record(LivingEntity subject, float strength, float original, double x, double z) {}\n}\n",
            "src/main/java/grove/knockback/GroveKnockback.java" to "package grove.knockback;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveknockback\")\npublic final class GroveKnockback {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/knockback/KnockbackObservations.java" to "package grove.knockback;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingKnockBackEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveknockback\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class KnockbackObservations {\n    @SubscribeEvent\n    public static void observeKnockback(LivingKnockBackEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float strength = event.getStrength();\n        float original = event.getOriginalStrength();\n        java.util.function.DoubleSupplier readX = event::getRatioX;\n        double x = readX.getAsDouble();\n        double z = event.getRatioZ();\n        KnockbackObservations.record(subject, strength, original, x, z);\n    }\n\n    private static void record(LivingEntity subject, float strength, float original, double x, double z) {}\n}\n",
            "src/main/java/grove/knockback/GroveKnockback.java" to "package grove.knockback;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveknockback\")\npublic final class GroveKnockback {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/knockback/KnockbackObservations.java" to "package grove.knockback;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingKnockBackEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveknockback\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class KnockbackObservations {\n    @SubscribeEvent\n    public static void observeKnockback(LivingKnockBackEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float strength = event.getStrength();\n        float original = event.getOriginalStrength();\n        double x = event.getRatioX();\n        double z = event.getRatioZ();\n        KnockbackObservations.record(subject, strength, original, x, z);\n    }\n\n    private static void record(LivingEntity subject, float strength, float original, double x, double z) {}\n}\n",
            "src/main/java/grove/knockback/GroveKnockback.java" to "package grove.knockback;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveknockback\")\npublic final class GroveKnockback {}\n",
            "src/main/java/grove/knockback/Wiring.java" to "package grove.knockback;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(KnockbackObservations::observeKnockback); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeLivingKnockbackReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeLivingKnockbackReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeLivingKnockbackReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeLivingKnockbackReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-living-knockback" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/knockback/KnockbackObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock living knockback subscriber; source retained") else emptyList(),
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

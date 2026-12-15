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

class ForgeLivingHealReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/heal/HealObservations.java" to "package grove.heal;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingHealEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveheal\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class HealObservations {\n    @SubscribeEvent\n    public static void observeHeal(LivingHealEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float amount = event.getAmount();\n        HealObservations.record(subject, amount);\n    }\n\n    private static void record(LivingEntity subject, float amount) {}\n}\n",
            "src/main/java/grove/heal/GroveHeal.java" to "package grove.heal;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveheal\")\npublic final class GroveHeal {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/heal/HealObservations.java" to "package grove.heal;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingHealEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveheal\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class HealObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeHeal(LivingHealEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float amount = event.isCanceled() ? 0.0F : event.getAmount();\n        HealObservations.record(subject, amount);\n    }\n\n    private static void record(LivingEntity subject, float amount) {}\n}\n",
            "src/main/java/grove/heal/GroveHeal.java" to "package grove.heal;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveheal\")\npublic final class GroveHeal {}\n",
        ),
    )

    @Test
    fun mutationPreservesExactBytesAndDisposition() = checkCase(
        "mutation", 0,
        mapOf(
            "src/main/java/grove/heal/HealObservations.java" to "package grove.heal;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingHealEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveheal\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class HealObservations {\n    @SubscribeEvent\n    public static void observeHeal(LivingHealEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        event.setAmount(0.5F);\n        float amount = event.getAmount();\n        HealObservations.record(subject, amount);\n    }\n\n    private static void record(LivingEntity subject, float amount) {}\n}\n",
            "src/main/java/grove/heal/GroveHeal.java" to "package grove.heal;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveheal\")\npublic final class GroveHeal {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/heal/HealObservations.java" to "package grove.heal;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingHealEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveheal\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class HealObservations {\n    @SubscribeEvent\n    public static void observeHeal(LivingHealEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float amount = event.getAmount();\n        HealObservations.record(subject, event.getEntity().isAlive() ? amount : 0.0F);\n    }\n\n    private static void record(LivingEntity subject, float amount) {}\n}\n",
            "src/main/java/grove/heal/GroveHeal.java" to "package grove.heal;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveheal\")\npublic final class GroveHeal {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/heal/HealObservations.java" to "package grove.heal;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingHealEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveheal\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class HealObservations {\n    @SubscribeEvent\n    public static void observeHeal(LivingHealEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        java.util.function.DoubleSupplier deferred = event::getAmount;\n        float amount = (float) deferred.getAsDouble();\n        HealObservations.record(subject, amount);\n    }\n\n    private static void record(LivingEntity subject, float amount) {}\n}\n",
            "src/main/java/grove/heal/GroveHeal.java" to "package grove.heal;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveheal\")\npublic final class GroveHeal {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/heal/HealObservations.java" to "package grove.heal;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingHealEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveheal\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class HealObservations {\n    @SubscribeEvent\n    public static void observeHeal(LivingHealEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        float amount = event.getAmount();\n        HealObservations.record(subject, amount);\n    }\n\n    private static void record(LivingEntity subject, float amount) {}\n}\n",
            "src/main/java/grove/heal/GroveHeal.java" to "package grove.heal;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveheal\")\npublic final class GroveHeal {}\n",
            "src/main/java/grove/heal/Wiring.java" to "package grove.heal;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(HealObservations::observeHeal); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeLivingHealReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeLivingHealReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeLivingHealReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeLivingHealReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-living-heal" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/heal/HealObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock living heal subscriber; source retained") else emptyList(),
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

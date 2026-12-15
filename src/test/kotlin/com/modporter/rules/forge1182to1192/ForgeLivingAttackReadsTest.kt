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

class ForgeLivingAttackReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/attacklog/AttackObservations.java" to "package grove.attacklog;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.damagesource.DamageSource;\nimport net.minecraftforge.event.entity.living.LivingAttackEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveattacklog\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class AttackObservations {\n    @SubscribeEvent\n    public static void observeAttack(LivingAttackEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        DamageSource source = event.getSource();\n        float amount = event.getAmount();\n        AttackObservations.record(subject, source, amount);\n    }\n\n    private static void record(LivingEntity subject, DamageSource source, float amount) {}\n}\n",
            "src/main/java/grove/attacklog/GroveAttackLog.java" to "package grove.attacklog;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveattacklog\")\npublic final class GroveAttackLog {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/attacklog/AttackObservations.java" to "package grove.attacklog;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.damagesource.DamageSource;\nimport net.minecraftforge.event.entity.living.LivingAttackEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveattacklog\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class AttackObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeAttack(LivingAttackEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        DamageSource source = event.getSource();\n        float amount = event.isCanceled() ? 0.0F : event.getAmount();\n        AttackObservations.record(subject, source, amount);\n    }\n\n    private static void record(LivingEntity subject, DamageSource source, float amount) {}\n}\n",
            "src/main/java/grove/attacklog/GroveAttackLog.java" to "package grove.attacklog;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveattacklog\")\npublic final class GroveAttackLog {}\n",
        ),
    )

    @Test
    fun setterPreservesExactBytesAndDisposition() = checkCase(
        "setter", 0,
        mapOf(
            "src/main/java/grove/attacklog/AttackObservations.java" to "package grove.attacklog;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.damagesource.DamageSource;\nimport net.minecraftforge.event.entity.living.LivingAttackEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveattacklog\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class AttackObservations {\n    @SubscribeEvent\n    public static void observeAttack(LivingAttackEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        DamageSource source = event.getSource();\n        event.setCanceled(true);\n        float amount = event.getAmount();\n        AttackObservations.record(subject, source, amount);\n    }\n\n    private static void record(LivingEntity subject, DamageSource source, float amount) {}\n}\n",
            "src/main/java/grove/attacklog/GroveAttackLog.java" to "package grove.attacklog;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveattacklog\")\npublic final class GroveAttackLog {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/attacklog/AttackObservations.java" to "package grove.attacklog;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.damagesource.DamageSource;\nimport net.minecraftforge.event.entity.living.LivingAttackEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveattacklog\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class AttackObservations {\n    @SubscribeEvent\n    public static void observeAttack(LivingAttackEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        DamageSource source = event.getSource();\n        boolean alive = event.getEntity().isAlive();\n        float amount = event.getAmount();\n        AttackObservations.record(subject, source, amount);\n    }\n\n    private static void record(LivingEntity subject, DamageSource source, float amount) {}\n}\n",
            "src/main/java/grove/attacklog/GroveAttackLog.java" to "package grove.attacklog;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveattacklog\")\npublic final class GroveAttackLog {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/attacklog/AttackObservations.java" to "package grove.attacklog;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.damagesource.DamageSource;\nimport net.minecraftforge.event.entity.living.LivingAttackEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveattacklog\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class AttackObservations {\n    @SubscribeEvent\n    public static void observeAttack(LivingAttackEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        DamageSource source = event.getSource();\n        java.util.function.DoubleSupplier readMultiplier = event::getAmount;\n        float amount = (float) readMultiplier.getAsDouble();\n        AttackObservations.record(subject, source, amount);\n    }\n\n    private static void record(LivingEntity subject, DamageSource source, float amount) {}\n}\n",
            "src/main/java/grove/attacklog/GroveAttackLog.java" to "package grove.attacklog;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveattacklog\")\npublic final class GroveAttackLog {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/attacklog/AttackObservations.java" to "package grove.attacklog;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.damagesource.DamageSource;\nimport net.minecraftforge.event.entity.living.LivingAttackEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveattacklog\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class AttackObservations {\n    @SubscribeEvent\n    public static void observeAttack(LivingAttackEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        DamageSource source = event.getSource();\n        float amount = event.getAmount();\n        AttackObservations.record(subject, source, amount);\n    }\n\n    private static void record(LivingEntity subject, DamageSource source, float amount) {}\n}\n",
            "src/main/java/grove/attacklog/GroveAttackLog.java" to "package grove.attacklog;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveattacklog\")\npublic final class GroveAttackLog {}\n",
            "src/main/java/grove/attacklog/Wiring.java" to "package grove.attacklog;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(AttackObservations::observeAttack); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeLivingAttackReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeLivingAttackReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeLivingAttackReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeLivingAttackReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-living-attack" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/attacklog/AttackObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock living attack subscriber; source retained") else emptyList(),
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

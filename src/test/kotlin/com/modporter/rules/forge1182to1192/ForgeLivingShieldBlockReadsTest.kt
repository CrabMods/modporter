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

class ForgeLivingShieldBlockReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/shield/ShieldObservations.java" to "package grove.shield;\n\nimport net.minecraft.world.damagesource.DamageSource;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.ShieldBlockEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveshield\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ShieldObservations {\n    @SubscribeEvent\n    public static void observeBlock(ShieldBlockEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        DamageSource source = event.getDamageSource();\n        float original = event.getOriginalBlockedDamage();\n        float blocked = event.getBlockedDamage();\n        boolean wear = event.shieldTakesDamage();\n        ShieldObservations.record(subject, source, original, blocked, wear);\n    }\n\n    private static void record(LivingEntity subject, DamageSource source, float original, float blocked, boolean wear) {}\n}\n",
            "src/main/java/grove/shield/GroveShield.java" to "package grove.shield;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveshield\")\npublic final class GroveShield {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/shield/ShieldObservations.java" to "package grove.shield;\n\nimport net.minecraft.world.damagesource.DamageSource;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.ShieldBlockEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveshield\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ShieldObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeBlock(ShieldBlockEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        DamageSource source = event.getDamageSource();\n        float original = event.getOriginalBlockedDamage();\n        float blocked = event.isCanceled() ? 0.0F : event.getBlockedDamage();\n        boolean wear = event.shieldTakesDamage();\n        ShieldObservations.record(subject, source, original, blocked, wear);\n    }\n\n    private static void record(LivingEntity subject, DamageSource source, float original, float blocked, boolean wear) {}\n}\n",
            "src/main/java/grove/shield/GroveShield.java" to "package grove.shield;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveshield\")\npublic final class GroveShield {}\n",
        ),
    )

    @Test
    fun mutationPreservesExactBytesAndDisposition() = checkCase(
        "mutation", 0,
        mapOf(
            "src/main/java/grove/shield/ShieldObservations.java" to "package grove.shield;\n\nimport net.minecraft.world.damagesource.DamageSource;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.ShieldBlockEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveshield\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ShieldObservations {\n    @SubscribeEvent\n    public static void observeBlock(ShieldBlockEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        DamageSource source = event.getDamageSource();\n        float original = event.getOriginalBlockedDamage();\n        event.setBlockedDamage(0.0F);\n        float blocked = event.getBlockedDamage();\n        boolean wear = event.shieldTakesDamage();\n        ShieldObservations.record(subject, source, original, blocked, wear);\n    }\n\n    private static void record(LivingEntity subject, DamageSource source, float original, float blocked, boolean wear) {}\n}\n",
            "src/main/java/grove/shield/GroveShield.java" to "package grove.shield;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveshield\")\npublic final class GroveShield {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/shield/ShieldObservations.java" to "package grove.shield;\n\nimport net.minecraft.world.damagesource.DamageSource;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.ShieldBlockEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveshield\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ShieldObservations {\n    @SubscribeEvent\n    public static void observeBlock(ShieldBlockEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        DamageSource source = event.getDamageSource();\n        float original = event.getOriginalBlockedDamage();\n        boolean alive = event.getEntity().isAlive();\n        float blocked = event.getBlockedDamage();\n        boolean wear = event.shieldTakesDamage();\n        ShieldObservations.record(subject, source, original, blocked, wear);\n    }\n\n    private static void record(LivingEntity subject, DamageSource source, float original, float blocked, boolean wear) {}\n}\n",
            "src/main/java/grove/shield/GroveShield.java" to "package grove.shield;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveshield\")\npublic final class GroveShield {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/shield/ShieldObservations.java" to "package grove.shield;\n\nimport net.minecraft.world.damagesource.DamageSource;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.ShieldBlockEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveshield\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ShieldObservations {\n    @SubscribeEvent\n    public static void observeBlock(ShieldBlockEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        DamageSource source = event.getDamageSource();\n        float original = event.getOriginalBlockedDamage();\n        java.util.function.DoubleSupplier amount = event::getBlockedDamage;\n        float blocked = (float) amount.getAsDouble();\n        boolean wear = event.shieldTakesDamage();\n        ShieldObservations.record(subject, source, original, blocked, wear);\n    }\n\n    private static void record(LivingEntity subject, DamageSource source, float original, float blocked, boolean wear) {}\n}\n",
            "src/main/java/grove/shield/GroveShield.java" to "package grove.shield;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveshield\")\npublic final class GroveShield {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/shield/ShieldObservations.java" to "package grove.shield;\n\nimport net.minecraft.world.damagesource.DamageSource;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.ShieldBlockEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveshield\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ShieldObservations {\n    @SubscribeEvent\n    public static void observeBlock(ShieldBlockEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        DamageSource source = event.getDamageSource();\n        float original = event.getOriginalBlockedDamage();\n        float blocked = event.getBlockedDamage();\n        boolean wear = event.shieldTakesDamage();\n        ShieldObservations.record(subject, source, original, blocked, wear);\n    }\n\n    private static void record(LivingEntity subject, DamageSource source, float original, float blocked, boolean wear) {}\n}\n",
            "src/main/java/grove/shield/GroveShield.java" to "package grove.shield;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveshield\")\npublic final class GroveShield {}\n",
            "src/main/java/grove/shield/Wiring.java" to "package grove.shield;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(ShieldObservations::observeBlock); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeLivingShieldBlockReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeLivingShieldBlockReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeLivingShieldBlockReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeLivingShieldBlockReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-living-shield-block" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/shield/ShieldObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock living shield block subscriber; source retained") else emptyList(),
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

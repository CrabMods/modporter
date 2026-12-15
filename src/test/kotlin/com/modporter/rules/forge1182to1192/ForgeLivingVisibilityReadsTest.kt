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

class ForgeLivingVisibilityReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/sight/VisibilityObservations.java" to "package grove.sight;\n\nimport net.minecraft.world.entity.Entity;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingEvent.LivingVisibilityEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovesight\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class VisibilityObservations {\n    @SubscribeEvent\n    public static void observe(LivingVisibilityEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        Entity observer = event.getLookingEntity();\n        double multiplier = event.getVisibilityModifier();\n        VisibilityObservations.record(subject, observer, multiplier);\n    }\n\n    private static void record(LivingEntity subject, Entity observer, double multiplier) {}\n}\n",
            "src/main/java/grove/sight/GroveSight.java" to "package grove.sight;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovesight\")\npublic final class GroveSight {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/sight/VisibilityObservations.java" to "package grove.sight;\n\nimport net.minecraft.world.entity.Entity;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingEvent.LivingVisibilityEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovesight\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class VisibilityObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observe(LivingVisibilityEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        Entity observer = event.getLookingEntity();\n        double multiplier = event.getVisibilityModifier();\n        VisibilityObservations.record(subject, observer, multiplier);\n    }\n\n    private static void record(LivingEntity subject, Entity observer, double multiplier) {}\n}\n",
            "src/main/java/grove/sight/GroveSight.java" to "package grove.sight;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovesight\")\npublic final class GroveSight {}\n",
        ),
    )

    @Test
    fun modifierPreservesExactBytesAndDisposition() = checkCase(
        "modifier", 0,
        mapOf(
            "src/main/java/grove/sight/VisibilityObservations.java" to "package grove.sight;\n\nimport net.minecraft.world.entity.Entity;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingEvent.LivingVisibilityEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovesight\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class VisibilityObservations {\n    @SubscribeEvent\n    public static void observe(LivingVisibilityEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        Entity observer = event.getLookingEntity();\n        event.modifyVisibility(0.5D);\n        double multiplier = event.getVisibilityModifier();\n        VisibilityObservations.record(subject, observer, multiplier);\n    }\n\n    private static void record(LivingEntity subject, Entity observer, double multiplier) {}\n}\n",
            "src/main/java/grove/sight/GroveSight.java" to "package grove.sight;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovesight\")\npublic final class GroveSight {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/sight/VisibilityObservations.java" to "package grove.sight;\n\nimport net.minecraft.world.entity.Entity;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingEvent.LivingVisibilityEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovesight\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class VisibilityObservations {\n    @SubscribeEvent\n    public static void observe(LivingVisibilityEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        Entity observer = event.getLookingEntity();\n        double multiplier = event.getVisibilityModifier();\n        VisibilityObservations.record(subject, event.getEntity(), multiplier);\n    }\n\n    private static void record(LivingEntity subject, Entity observer, double multiplier) {}\n}\n",
            "src/main/java/grove/sight/GroveSight.java" to "package grove.sight;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovesight\")\npublic final class GroveSight {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/sight/VisibilityObservations.java" to "package grove.sight;\n\nimport net.minecraft.world.entity.Entity;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingEvent.LivingVisibilityEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovesight\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class VisibilityObservations {\n    @SubscribeEvent\n    public static void observe(LivingVisibilityEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        Entity observer = event.getLookingEntity();\n        java.util.function.DoubleSupplier deferred = event::getVisibilityModifier;\n        double multiplier = deferred.getAsDouble();\n        VisibilityObservations.record(subject, observer, multiplier);\n    }\n\n    private static void record(LivingEntity subject, Entity observer, double multiplier) {}\n}\n",
            "src/main/java/grove/sight/GroveSight.java" to "package grove.sight;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovesight\")\npublic final class GroveSight {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/sight/VisibilityObservations.java" to "package grove.sight;\n\nimport net.minecraft.world.entity.Entity;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingEvent.LivingVisibilityEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovesight\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class VisibilityObservations {\n    @SubscribeEvent\n    public static void observe(LivingVisibilityEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        Entity observer = event.getLookingEntity();\n        double multiplier = event.getVisibilityModifier();\n        VisibilityObservations.record(subject, observer, multiplier);\n    }\n\n    private static void record(LivingEntity subject, Entity observer, double multiplier) {}\n}\n",
            "src/main/java/grove/sight/GroveSight.java" to "package grove.sight;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovesight\")\npublic final class GroveSight {}\n",
            "src/main/java/grove/sight/Wiring.java" to "package grove.sight;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(VisibilityObservations::observe); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeLivingVisibilityReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeLivingVisibilityReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeLivingVisibilityReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeLivingVisibilityReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-living-visibility" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/sight/VisibilityObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock living visibility subscriber; source retained") else emptyList(),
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

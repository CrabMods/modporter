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

class ForgeLivingConversionPostReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/conversion/ConversionObservations.java" to "package grove.conversion;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingConversionEvent.Post;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveconversion\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ConversionObservations {\n    @SubscribeEvent\n    public static void observeConversion(Post event) {\n        LivingEntity subject = event.getEntityLiving();\n        LivingEntity outcome = event.getOutcome();\n        ConversionObservations.record(subject, outcome);\n    }\n\n    private static void record(LivingEntity subject, LivingEntity outcome) {}\n}\n",
            "src/main/java/grove/conversion/GroveConversion.java" to "package grove.conversion;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveconversion\")\npublic final class GroveConversion {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/conversion/ConversionObservations.java" to "package grove.conversion;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingConversionEvent.Post;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveconversion\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ConversionObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeConversion(Post event) {\n        LivingEntity subject = event.getEntityLiving();\n        LivingEntity outcome = event.getOutcome();\n        ConversionObservations.record(subject, outcome);\n    }\n\n    private static void record(LivingEntity subject, LivingEntity outcome) {}\n}\n",
            "src/main/java/grove/conversion/GroveConversion.java" to "package grove.conversion;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveconversion\")\npublic final class GroveConversion {}\n",
        ),
    )

    @Test
    fun escapePreservesExactBytesAndDisposition() = checkCase(
        "escape", 0,
        mapOf(
            "src/main/java/grove/conversion/ConversionObservations.java" to "package grove.conversion;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingConversionEvent.Post;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveconversion\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ConversionObservations {\n    @SubscribeEvent\n    public static void observeConversion(Post event) {\n        LivingEntity subject = event.getEntityLiving();\n        ConversionObservations.keep(event);\n        LivingEntity outcome = event.getOutcome();\n        ConversionObservations.record(subject, outcome);\n    }\n\n    private static void keep(Object event) {}\n    private static void record(LivingEntity subject, LivingEntity outcome) {}\n}\n",
            "src/main/java/grove/conversion/GroveConversion.java" to "package grove.conversion;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveconversion\")\npublic final class GroveConversion {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/conversion/ConversionObservations.java" to "package grove.conversion;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingConversionEvent.Post;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveconversion\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ConversionObservations {\n    @SubscribeEvent\n    public static void observeConversion(Post event) {\n        LivingEntity subject = event.getEntityLiving();\n        boolean alive = event.getEntity().isAlive();\n        LivingEntity outcome = event.getOutcome();\n        ConversionObservations.record(subject, outcome);\n    }\n\n    private static void record(LivingEntity subject, LivingEntity outcome) {}\n}\n",
            "src/main/java/grove/conversion/GroveConversion.java" to "package grove.conversion;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveconversion\")\npublic final class GroveConversion {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/conversion/ConversionObservations.java" to "package grove.conversion;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingConversionEvent.Post;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveconversion\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ConversionObservations {\n    @SubscribeEvent\n    public static void observeConversion(Post event) {\n        LivingEntity subject = event.getEntityLiving();\n        java.util.function.Supplier<LivingEntity> readOutcome = event::getOutcome;\n        LivingEntity outcome = readOutcome.get();\n        ConversionObservations.record(subject, outcome);\n    }\n\n    private static void record(LivingEntity subject, LivingEntity outcome) {}\n}\n",
            "src/main/java/grove/conversion/GroveConversion.java" to "package grove.conversion;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveconversion\")\npublic final class GroveConversion {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/conversion/ConversionObservations.java" to "package grove.conversion;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingConversionEvent.Post;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveconversion\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ConversionObservations {\n    @SubscribeEvent\n    public static void observeConversion(Post event) {\n        LivingEntity subject = event.getEntityLiving();\n        LivingEntity outcome = event.getOutcome();\n        ConversionObservations.record(subject, outcome);\n    }\n\n    private static void record(LivingEntity subject, LivingEntity outcome) {}\n}\n",
            "src/main/java/grove/conversion/GroveConversion.java" to "package grove.conversion;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveconversion\")\npublic final class GroveConversion {}\n",
            "src/main/java/grove/conversion/Wiring.java" to "package grove.conversion;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(ConversionObservations::observeConversion); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeLivingConversionPostReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeLivingConversionPostReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeLivingConversionPostReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeLivingConversionPostReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-living-conversion-post" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/conversion/ConversionObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock living conversion post subscriber; source retained") else emptyList(),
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

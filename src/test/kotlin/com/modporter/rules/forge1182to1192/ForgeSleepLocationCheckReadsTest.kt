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

class ForgeSleepLocationCheckReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/bedcheck/BedCheckObservations.java" to "package grove.bedcheck;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.core.BlockPos;\nimport net.minecraftforge.event.entity.player.SleepingLocationCheckEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovebedcheck\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class BedCheckObservations {\n    @SubscribeEvent\n    public static void observeBedCheck(SleepingLocationCheckEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        BlockPos location = event.getSleepingLocation();\n        boolean allowed = event.getResult() == net.minecraftforge.eventbus.api.Event.Result.ALLOW;\n        BedCheckObservations.record(subject, location, allowed);\n    }\n\n    private static void record(LivingEntity subject, BlockPos location, boolean allowed) {}\n}\n",
            "src/main/java/grove/bedcheck/GroveBedCheck.java" to "package grove.bedcheck;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovebedcheck\")\npublic final class GroveBedCheck {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/bedcheck/BedCheckObservations.java" to "package grove.bedcheck;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.core.BlockPos;\nimport net.minecraftforge.event.entity.player.SleepingLocationCheckEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovebedcheck\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class BedCheckObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeBedCheck(SleepingLocationCheckEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        BlockPos location = event.getSleepingLocation();\n        boolean allowed = event.getResult() == net.minecraftforge.eventbus.api.Event.Result.ALLOW;\n        BedCheckObservations.record(subject, location, allowed);\n    }\n\n    private static void record(LivingEntity subject, BlockPos location, boolean allowed) {}\n}\n",
            "src/main/java/grove/bedcheck/GroveBedCheck.java" to "package grove.bedcheck;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovebedcheck\")\npublic final class GroveBedCheck {}\n",
        ),
    )

    @Test
    fun setterPreservesExactBytesAndDisposition() = checkCase(
        "setter", 0,
        mapOf(
            "src/main/java/grove/bedcheck/BedCheckObservations.java" to "package grove.bedcheck;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.core.BlockPos;\nimport net.minecraftforge.event.entity.player.SleepingLocationCheckEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovebedcheck\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class BedCheckObservations {\n    @SubscribeEvent\n    public static void observeBedCheck(SleepingLocationCheckEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        BlockPos location = event.getSleepingLocation();\n        event.setResult(net.minecraftforge.eventbus.api.Event.Result.DENY);\n        boolean allowed = event.getResult() == net.minecraftforge.eventbus.api.Event.Result.ALLOW;\n        BedCheckObservations.record(subject, location, allowed);\n    }\n\n    private static void record(LivingEntity subject, BlockPos location, boolean allowed) {}\n}\n",
            "src/main/java/grove/bedcheck/GroveBedCheck.java" to "package grove.bedcheck;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovebedcheck\")\npublic final class GroveBedCheck {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/bedcheck/BedCheckObservations.java" to "package grove.bedcheck;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.core.BlockPos;\nimport net.minecraftforge.event.entity.player.SleepingLocationCheckEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovebedcheck\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class BedCheckObservations {\n    @SubscribeEvent\n    public static void observeBedCheck(SleepingLocationCheckEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        BlockPos location = event.getSleepingLocation();\n        boolean alive = event.getEntity().isAlive();\n        boolean allowed = event.getResult() == net.minecraftforge.eventbus.api.Event.Result.ALLOW;\n        BedCheckObservations.record(subject, location, allowed);\n    }\n\n    private static void record(LivingEntity subject, BlockPos location, boolean allowed) {}\n}\n",
            "src/main/java/grove/bedcheck/GroveBedCheck.java" to "package grove.bedcheck;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovebedcheck\")\npublic final class GroveBedCheck {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/bedcheck/BedCheckObservations.java" to "package grove.bedcheck;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.core.BlockPos;\nimport net.minecraftforge.event.entity.player.SleepingLocationCheckEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovebedcheck\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class BedCheckObservations {\n    @SubscribeEvent\n    public static void observeBedCheck(SleepingLocationCheckEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        BlockPos location = event.getSleepingLocation();\n        java.util.function.Supplier<BlockPos> readLocation = event::getSleepingLocation;\n        boolean allowed = readLocation.get() != null;\n        BedCheckObservations.record(subject, location, allowed);\n    }\n\n    private static void record(LivingEntity subject, BlockPos location, boolean allowed) {}\n}\n",
            "src/main/java/grove/bedcheck/GroveBedCheck.java" to "package grove.bedcheck;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovebedcheck\")\npublic final class GroveBedCheck {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/bedcheck/BedCheckObservations.java" to "package grove.bedcheck;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.core.BlockPos;\nimport net.minecraftforge.event.entity.player.SleepingLocationCheckEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovebedcheck\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class BedCheckObservations {\n    @SubscribeEvent\n    public static void observeBedCheck(SleepingLocationCheckEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        BlockPos location = event.getSleepingLocation();\n        boolean allowed = event.getResult() == net.minecraftforge.eventbus.api.Event.Result.ALLOW;\n        BedCheckObservations.record(subject, location, allowed);\n    }\n\n    private static void record(LivingEntity subject, BlockPos location, boolean allowed) {}\n}\n",
            "src/main/java/grove/bedcheck/GroveBedCheck.java" to "package grove.bedcheck;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovebedcheck\")\npublic final class GroveBedCheck {}\n",
            "src/main/java/grove/bedcheck/Wiring.java" to "package grove.bedcheck;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(BedCheckObservations::observeBedCheck); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeSleepLocationCheckReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeSleepLocationCheckReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeSleepLocationCheckReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeSleepLocationCheckReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-sleep-location-check" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/bedcheck/BedCheckObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock sleep location check subscriber; source retained") else emptyList(),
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

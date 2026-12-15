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

class ForgeLivingItemUseStopReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/release/ItemReleaseObservations.java" to "package grove.release;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Stop;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groverelease\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ItemReleaseObservations {\n    @SubscribeEvent\n    public static void observeRelease(Stop event) {\n        LivingEntity subject = event.getEntityLiving();\n        ItemStack item = event.getItem();\n        int duration = event.getDuration();\n        ItemReleaseObservations.record(subject, item, duration);\n    }\n\n    private static void record(LivingEntity subject, ItemStack item, int duration) {}\n}\n",
            "src/main/java/grove/release/GroveRelease.java" to "package grove.release;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groverelease\")\npublic final class GroveRelease {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/release/ItemReleaseObservations.java" to "package grove.release;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Stop;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groverelease\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ItemReleaseObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeRelease(Stop event) {\n        LivingEntity subject = event.getEntityLiving();\n        ItemStack item = event.getItem();\n        int duration = event.isCanceled() ? 0 : event.getDuration();\n        ItemReleaseObservations.record(subject, item, duration);\n    }\n\n    private static void record(LivingEntity subject, ItemStack item, int duration) {}\n}\n",
            "src/main/java/grove/release/GroveRelease.java" to "package grove.release;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groverelease\")\npublic final class GroveRelease {}\n",
        ),
    )

    @Test
    fun setterPreservesExactBytesAndDisposition() = checkCase(
        "setter", 0,
        mapOf(
            "src/main/java/grove/release/ItemReleaseObservations.java" to "package grove.release;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Stop;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groverelease\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ItemReleaseObservations {\n    @SubscribeEvent\n    public static void observeRelease(Stop event) {\n        LivingEntity subject = event.getEntityLiving();\n        ItemStack item = event.getItem();\n        event.setDuration(0);\n        int duration = event.getDuration();\n        ItemReleaseObservations.record(subject, item, duration);\n    }\n\n    private static void record(LivingEntity subject, ItemStack item, int duration) {}\n}\n",
            "src/main/java/grove/release/GroveRelease.java" to "package grove.release;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groverelease\")\npublic final class GroveRelease {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/release/ItemReleaseObservations.java" to "package grove.release;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Stop;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groverelease\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ItemReleaseObservations {\n    @SubscribeEvent\n    public static void observeRelease(Stop event) {\n        LivingEntity subject = event.getEntityLiving();\n        ItemStack item = event.getItem();\n        boolean alive = event.getEntity().isAlive();\n        int duration = event.getDuration();\n        ItemReleaseObservations.record(subject, item, duration);\n    }\n\n    private static void record(LivingEntity subject, ItemStack item, int duration) {}\n}\n",
            "src/main/java/grove/release/GroveRelease.java" to "package grove.release;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groverelease\")\npublic final class GroveRelease {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/release/ItemReleaseObservations.java" to "package grove.release;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Stop;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groverelease\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ItemReleaseObservations {\n    @SubscribeEvent\n    public static void observeRelease(Stop event) {\n        LivingEntity subject = event.getEntityLiving();\n        ItemStack item = event.getItem();\n        java.util.function.IntSupplier remaining = event::getDuration;\n        int duration = remaining.getAsInt();\n        ItemReleaseObservations.record(subject, item, duration);\n    }\n\n    private static void record(LivingEntity subject, ItemStack item, int duration) {}\n}\n",
            "src/main/java/grove/release/GroveRelease.java" to "package grove.release;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groverelease\")\npublic final class GroveRelease {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/release/ItemReleaseObservations.java" to "package grove.release;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Stop;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groverelease\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ItemReleaseObservations {\n    @SubscribeEvent\n    public static void observeRelease(Stop event) {\n        LivingEntity subject = event.getEntityLiving();\n        ItemStack item = event.getItem();\n        int duration = event.getDuration();\n        ItemReleaseObservations.record(subject, item, duration);\n    }\n\n    private static void record(LivingEntity subject, ItemStack item, int duration) {}\n}\n",
            "src/main/java/grove/release/GroveRelease.java" to "package grove.release;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groverelease\")\npublic final class GroveRelease {}\n",
            "src/main/java/grove/release/Wiring.java" to "package grove.release;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(ItemReleaseObservations::observeRelease); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeLivingItemUseStopReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeLivingItemUseStopReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeLivingItemUseStopReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeLivingItemUseStopReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-living-item-use-stop" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/release/ItemReleaseObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock living item-use stop subscriber; source retained") else emptyList(),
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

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

class ForgeLivingItemUseFinishReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/finish/ItemFinishObservations.java" to "package grove.finish;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Finish;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovefinish\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ItemFinishObservations {\n    @SubscribeEvent\n    public static void observeFinish(Finish event) {\n        LivingEntity subject = event.getEntityLiving();\n        ItemStack item = event.getItem();\n        int duration = event.getDuration();\n        ItemStack result = event.getResultStack();\n        ItemFinishObservations.record(subject, item, duration, result);\n    }\n\n    private static void record(LivingEntity subject, ItemStack item, int duration, ItemStack result) {}\n}\n",
            "src/main/java/grove/finish/GroveFinish.java" to "package grove.finish;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovefinish\")\npublic final class GroveFinish {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/finish/ItemFinishObservations.java" to "package grove.finish;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Finish;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovefinish\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ItemFinishObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeFinish(Finish event) {\n        LivingEntity subject = event.getEntityLiving();\n        ItemStack item = event.getItem();\n        int duration = event.getDuration();\n        ItemStack result = event.getResultStack();\n        ItemFinishObservations.record(subject, item, duration, result);\n    }\n\n    private static void record(LivingEntity subject, ItemStack item, int duration, ItemStack result) {}\n}\n",
            "src/main/java/grove/finish/GroveFinish.java" to "package grove.finish;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovefinish\")\npublic final class GroveFinish {}\n",
        ),
    )

    @Test
    fun setterPreservesExactBytesAndDisposition() = checkCase(
        "setter", 0,
        mapOf(
            "src/main/java/grove/finish/ItemFinishObservations.java" to "package grove.finish;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Finish;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovefinish\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ItemFinishObservations {\n    @SubscribeEvent\n    public static void observeFinish(Finish event) {\n        LivingEntity subject = event.getEntityLiving();\n        ItemStack item = event.getItem();\n        int duration = event.getDuration();\n        event.setResultStack(ItemStack.EMPTY);\n        ItemStack result = event.getResultStack();\n        ItemFinishObservations.record(subject, item, duration, result);\n    }\n\n    private static void record(LivingEntity subject, ItemStack item, int duration, ItemStack result) {}\n}\n",
            "src/main/java/grove/finish/GroveFinish.java" to "package grove.finish;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovefinish\")\npublic final class GroveFinish {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/finish/ItemFinishObservations.java" to "package grove.finish;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Finish;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovefinish\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ItemFinishObservations {\n    @SubscribeEvent\n    public static void observeFinish(Finish event) {\n        LivingEntity subject = event.getEntityLiving();\n        ItemStack item = event.getItem();\n        boolean alive = event.getEntity().isAlive();\n        int duration = event.getDuration();\n        ItemStack result = event.getResultStack();\n        ItemFinishObservations.record(subject, item, duration, result);\n    }\n\n    private static void record(LivingEntity subject, ItemStack item, int duration, ItemStack result) {}\n}\n",
            "src/main/java/grove/finish/GroveFinish.java" to "package grove.finish;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovefinish\")\npublic final class GroveFinish {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/finish/ItemFinishObservations.java" to "package grove.finish;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Finish;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovefinish\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ItemFinishObservations {\n    @SubscribeEvent\n    public static void observeFinish(Finish event) {\n        LivingEntity subject = event.getEntityLiving();\n        ItemStack item = event.getItem();\n        int duration = event.getDuration();\n        java.util.function.Supplier<ItemStack> readResult = event::getResultStack;\n        ItemStack result = readResult.get();\n        ItemFinishObservations.record(subject, item, duration, result);\n    }\n\n    private static void record(LivingEntity subject, ItemStack item, int duration, ItemStack result) {}\n}\n",
            "src/main/java/grove/finish/GroveFinish.java" to "package grove.finish;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovefinish\")\npublic final class GroveFinish {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/finish/ItemFinishObservations.java" to "package grove.finish;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Finish;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovefinish\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class ItemFinishObservations {\n    @SubscribeEvent\n    public static void observeFinish(Finish event) {\n        LivingEntity subject = event.getEntityLiving();\n        ItemStack item = event.getItem();\n        int duration = event.getDuration();\n        ItemStack result = event.getResultStack();\n        ItemFinishObservations.record(subject, item, duration, result);\n    }\n\n    private static void record(LivingEntity subject, ItemStack item, int duration, ItemStack result) {}\n}\n",
            "src/main/java/grove/finish/GroveFinish.java" to "package grove.finish;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovefinish\")\npublic final class GroveFinish {}\n",
            "src/main/java/grove/finish/Wiring.java" to "package grove.finish;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(ItemFinishObservations::observeFinish); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeLivingItemUseFinishReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeLivingItemUseFinishReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeLivingItemUseFinishReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeLivingItemUseFinishReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-living-item-use-finish" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/finish/ItemFinishObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock living item-use finish subscriber; source retained") else emptyList(),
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

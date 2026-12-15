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

class ForgePlayerItemPickupReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/picked/PickedItemObservations.java" to "package grove.picked;\n\nimport net.minecraft.world.entity.item.ItemEntity;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.player.PlayerEvent.ItemPickupEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovepicked\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PickedItemObservations {\n    @SubscribeEvent\n    public static void observePickup(ItemPickupEvent event) {\n        Player subject = event.getPlayer();\n        ItemStack item = event.getStack();\n        ItemEntity original = event.getOriginalEntity();\n        PickedItemObservations.record(subject, item, original);\n    }\n\n    private static void record(Player subject, ItemStack item, ItemEntity original) {}\n}\n",
            "src/main/java/grove/picked/GrovePicked.java" to "package grove.picked;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovepicked\")\npublic final class GrovePicked {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/picked/PickedItemObservations.java" to "package grove.picked;\n\nimport net.minecraft.world.entity.item.ItemEntity;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.player.PlayerEvent.ItemPickupEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovepicked\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PickedItemObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observePickup(ItemPickupEvent event) {\n        Player subject = event.getPlayer();\n        ItemStack item = event.getStack();\n        ItemEntity original = event.getOriginalEntity();\n        PickedItemObservations.record(subject, item, original);\n    }\n\n    private static void record(Player subject, ItemStack item, ItemEntity original) {}\n}\n",
            "src/main/java/grove/picked/GrovePicked.java" to "package grove.picked;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovepicked\")\npublic final class GrovePicked {}\n",
        ),
    )

    @Test
    fun escapePreservesExactBytesAndDisposition() = checkCase(
        "escape", 0,
        mapOf(
            "src/main/java/grove/picked/PickedItemObservations.java" to "package grove.picked;\n\nimport net.minecraft.world.entity.item.ItemEntity;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.player.PlayerEvent.ItemPickupEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovepicked\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PickedItemObservations {\n    @SubscribeEvent\n    public static void observePickup(ItemPickupEvent event) {\n        Player subject = event.getPlayer();\n        PickedItemObservations.keep(event);\n        ItemStack item = event.getStack();\n        ItemEntity original = event.getOriginalEntity();\n        PickedItemObservations.record(subject, item, original);\n    }\n\n    private static void keep(Object event) {}\n    private static void record(Player subject, ItemStack item, ItemEntity original) {}\n}\n",
            "src/main/java/grove/picked/GrovePicked.java" to "package grove.picked;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovepicked\")\npublic final class GrovePicked {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/picked/PickedItemObservations.java" to "package grove.picked;\n\nimport net.minecraft.world.entity.item.ItemEntity;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.player.PlayerEvent.ItemPickupEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovepicked\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PickedItemObservations {\n    @SubscribeEvent\n    public static void observePickup(ItemPickupEvent event) {\n        Player subject = event.getPlayer();\n        boolean alive = event.getEntity().isAlive();\n        ItemStack item = event.getStack();\n        ItemEntity original = event.getOriginalEntity();\n        PickedItemObservations.record(subject, item, original);\n    }\n\n    private static void record(Player subject, ItemStack item, ItemEntity original) {}\n}\n",
            "src/main/java/grove/picked/GrovePicked.java" to "package grove.picked;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovepicked\")\npublic final class GrovePicked {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/picked/PickedItemObservations.java" to "package grove.picked;\n\nimport net.minecraft.world.entity.item.ItemEntity;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.player.PlayerEvent.ItemPickupEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovepicked\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PickedItemObservations {\n    @SubscribeEvent\n    public static void observePickup(ItemPickupEvent event) {\n        Player subject = event.getPlayer();\n        ItemStack item = event.getStack();\n        java.util.function.Supplier<ItemEntity> readOriginal = event::getOriginalEntity;\n        ItemEntity original = readOriginal.get();\n        PickedItemObservations.record(subject, item, original);\n    }\n\n    private static void record(Player subject, ItemStack item, ItemEntity original) {}\n}\n",
            "src/main/java/grove/picked/GrovePicked.java" to "package grove.picked;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovepicked\")\npublic final class GrovePicked {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/picked/PickedItemObservations.java" to "package grove.picked;\n\nimport net.minecraft.world.entity.item.ItemEntity;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.player.PlayerEvent.ItemPickupEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovepicked\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class PickedItemObservations {\n    @SubscribeEvent\n    public static void observePickup(ItemPickupEvent event) {\n        Player subject = event.getPlayer();\n        ItemStack item = event.getStack();\n        ItemEntity original = event.getOriginalEntity();\n        PickedItemObservations.record(subject, item, original);\n    }\n\n    private static void record(Player subject, ItemStack item, ItemEntity original) {}\n}\n",
            "src/main/java/grove/picked/GrovePicked.java" to "package grove.picked;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovepicked\")\npublic final class GrovePicked {}\n",
            "src/main/java/grove/picked/Wiring.java" to "package grove.picked;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(PickedItemObservations::observePickup); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerItemPickupReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerItemPickupReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerItemPickupReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerItemPickupReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-item-pickup" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/picked/PickedItemObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player item pickup subscriber; source retained") else emptyList(),
            a.skipped, label)
        paths.forEach { (file, text) -> kotlin.test.assertContentEquals(text.toByteArray(), Files.readAllBytes(file), label) }
        assertEquals(a, pass.apply(root), label)
        paths.forEach { (file, text) ->
            val expected = if (changes != 0 && root.relativize(file).toString() == callback)
                text.replace("event.getPlayer()", "event.getEntity()") else text
            kotlin.test.assertContentEquals(expected.toByteArray(), Files.readAllBytes(file), label)
        }
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}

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

class ForgeAnvilRepairReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 4,
        mapOf(
            "src/main/java/grove/anvil/AnvilObservations.java" to "package grove.anvil;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.player.AnvilRepairEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveanvil\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class AnvilObservations {\n    @SubscribeEvent\n    public static void observeRepair(AnvilRepairEvent event) {\n        Player subject = event.getPlayer();\n        ItemStack output = event.getItemResult();\n        ItemStack left = event.getItemInput();\n        ItemStack ingredient = event.getIngredientInput();\n        float chance = event.getBreakChance();\n        AnvilObservations.record(subject, output, left, ingredient, chance);\n    }\n\n    private static void record(Player subject, ItemStack output, ItemStack left, ItemStack ingredient, float chance) {}\n}\n",
            "src/main/java/grove/anvil/GroveAnvil.java" to "package grove.anvil;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveanvil\")\npublic final class GroveAnvil {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 2,
        mapOf(
            "src/main/java/grove/anvil/AnvilObservations.java" to "package grove.anvil;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.player.AnvilRepairEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveanvil\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class AnvilObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeRepair(AnvilRepairEvent event) {\n        Player subject = event.getPlayer();\n        ItemStack output = event.getItemResult();\n        float chance = event.getBreakChance();\n        AnvilObservations.record(subject, output, chance);\n    }\n\n    private static void record(Player subject, ItemStack output, float chance) {}\n}\n",
            "src/main/java/grove/anvil/GroveAnvil.java" to "package grove.anvil;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveanvil\")\npublic final class GroveAnvil {}\n",
        ),
    )

    @Test
    fun mutationPreservesExactBytesAndDisposition() = checkCase(
        "mutation", 0,
        mapOf(
            "src/main/java/grove/anvil/AnvilObservations.java" to "package grove.anvil;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.player.AnvilRepairEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveanvil\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class AnvilObservations {\n    @SubscribeEvent\n    public static void observeRepair(AnvilRepairEvent event) {\n        Player subject = event.getPlayer();\n        ItemStack output = event.getItemResult();\n        ItemStack left = event.getItemInput();\n        ItemStack ingredient = event.getIngredientInput();\n        event.setBreakChance(0.0F);\n        float chance = event.getBreakChance();\n        AnvilObservations.record(subject, output, left, ingredient, chance);\n    }\n\n    private static void record(Player subject, ItemStack output, ItemStack left, ItemStack ingredient, float chance) {}\n}\n",
            "src/main/java/grove/anvil/GroveAnvil.java" to "package grove.anvil;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveanvil\")\npublic final class GroveAnvil {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/anvil/AnvilObservations.java" to "package grove.anvil;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.player.AnvilRepairEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveanvil\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class AnvilObservations {\n    @SubscribeEvent\n    public static void observeRepair(AnvilRepairEvent event) {\n        Player subject = event.getPlayer();\n        ItemStack output = event.getItemResult();\n        ItemStack left = event.getItemInput();\n        ItemStack ingredient = event.getIngredientInput();\n        boolean alive = event.getEntity().isAlive();\n        float chance = event.getBreakChance();\n        AnvilObservations.record(subject, output, left, ingredient, chance);\n    }\n\n    private static void record(Player subject, ItemStack output, ItemStack left, ItemStack ingredient, float chance) {}\n}\n",
            "src/main/java/grove/anvil/GroveAnvil.java" to "package grove.anvil;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveanvil\")\npublic final class GroveAnvil {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/anvil/AnvilObservations.java" to "package grove.anvil;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.player.AnvilRepairEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveanvil\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class AnvilObservations {\n    @SubscribeEvent\n    public static void observeRepair(AnvilRepairEvent event) {\n        Player subject = event.getPlayer();\n        java.util.function.Supplier<ItemStack> readResult = event::getItemResult;\n        ItemStack output = readResult.get();\n        ItemStack left = event.getItemInput();\n        ItemStack ingredient = event.getIngredientInput();\n        float chance = event.getBreakChance();\n        AnvilObservations.record(subject, output, left, ingredient, chance);\n    }\n\n    private static void record(Player subject, ItemStack output, ItemStack left, ItemStack ingredient, float chance) {}\n}\n",
            "src/main/java/grove/anvil/GroveAnvil.java" to "package grove.anvil;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveanvil\")\npublic final class GroveAnvil {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/anvil/AnvilObservations.java" to "package grove.anvil;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.player.AnvilRepairEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveanvil\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class AnvilObservations {\n    @SubscribeEvent\n    public static void observeRepair(AnvilRepairEvent event) {\n        Player subject = event.getPlayer();\n        ItemStack output = event.getItemResult();\n        ItemStack left = event.getItemInput();\n        ItemStack ingredient = event.getIngredientInput();\n        float chance = event.getBreakChance();\n        AnvilObservations.record(subject, output, left, ingredient, chance);\n    }\n\n    private static void record(Player subject, ItemStack output, ItemStack left, ItemStack ingredient, float chance) {}\n}\n",
            "src/main/java/grove/anvil/GroveAnvil.java" to "package grove.anvil;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveanvil\")\npublic final class GroveAnvil {}\n",
            "src/main/java/grove/anvil/Wiring.java" to "package grove.anvil;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(AnvilObservations::observeRepair); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeAnvilRepairReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeAnvilRepairReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeAnvilRepairReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeAnvilRepairReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-anvil-repair" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/anvil/AnvilObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock anvil repair subscriber; source retained") else emptyList(),
            a.skipped, label)
        paths.forEach { (file, text) -> kotlin.test.assertContentEquals(text.toByteArray(), Files.readAllBytes(file), label) }
        assertEquals(a, pass.apply(root), label)
        paths.forEach { (file, text) ->
            val expected = if (changes != 0 && root.relativize(file).toString() == callback)
                text.replace("event.getPlayer()", "event.getEntity()").replace("event.getItemResult()", "event.getOutput()").replace("event.getItemInput()", "event.getLeft()").replace("event.getIngredientInput()", "event.getRight()") else text
            kotlin.test.assertContentEquals(expected.toByteArray(), Files.readAllBytes(file), label)
        }
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}

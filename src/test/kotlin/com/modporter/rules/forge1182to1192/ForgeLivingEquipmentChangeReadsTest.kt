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

class ForgeLivingEquipmentChangeReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/equip/EquipmentObservations.java" to "package grove.equip;\n\nimport net.minecraft.world.entity.EquipmentSlot;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveequip\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class EquipmentObservations {\n    @SubscribeEvent\n    public static void observeEquipment(LivingEquipmentChangeEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        EquipmentSlot slot = event.getSlot();\n        ItemStack before = event.getFrom();\n        ItemStack after = event.getTo();\n        EquipmentObservations.record(subject, slot, before, after);\n    }\n\n    private static void record(LivingEntity subject, EquipmentSlot slot, ItemStack before, ItemStack after) {}\n}\n",
            "src/main/java/grove/equip/GroveEquip.java" to "package grove.equip;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveequip\")\npublic final class GroveEquip {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/equip/EquipmentObservations.java" to "package grove.equip;\n\nimport net.minecraft.world.entity.EquipmentSlot;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveequip\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class EquipmentObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeEquipment(LivingEquipmentChangeEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        EquipmentSlot slot = event.getSlot();\n        ItemStack before = event.getFrom();\n        ItemStack after = event.getTo();\n        EquipmentObservations.record(subject, slot, before, after);\n    }\n\n    private static void record(LivingEntity subject, EquipmentSlot slot, ItemStack before, ItemStack after) {}\n}\n",
            "src/main/java/grove/equip/GroveEquip.java" to "package grove.equip;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveequip\")\npublic final class GroveEquip {}\n",
        ),
    )

    @Test
    fun escapePreservesExactBytesAndDisposition() = checkCase(
        "escape", 0,
        mapOf(
            "src/main/java/grove/equip/EquipmentObservations.java" to "package grove.equip;\n\nimport net.minecraft.world.entity.EquipmentSlot;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveequip\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class EquipmentObservations {\n    @SubscribeEvent\n    public static void observeEquipment(LivingEquipmentChangeEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        EquipmentObservations.defer(event);\n        EquipmentSlot slot = event.getSlot();\n        ItemStack before = event.getFrom();\n        ItemStack after = event.getTo();\n        EquipmentObservations.record(subject, slot, before, after);\n    }\n\n    private static void defer(Object event) {}\n    private static void record(LivingEntity subject, EquipmentSlot slot, ItemStack before, ItemStack after) {}\n}\n",
            "src/main/java/grove/equip/GroveEquip.java" to "package grove.equip;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveequip\")\npublic final class GroveEquip {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/equip/EquipmentObservations.java" to "package grove.equip;\n\nimport net.minecraft.world.entity.EquipmentSlot;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveequip\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class EquipmentObservations {\n    @SubscribeEvent\n    public static void observeEquipment(LivingEquipmentChangeEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        EquipmentSlot slot = event.getSlot();\n        boolean alive = event.getEntity().isAlive();\n        ItemStack before = event.getFrom();\n        ItemStack after = event.getTo();\n        EquipmentObservations.record(subject, slot, before, after);\n    }\n\n    private static void record(LivingEntity subject, EquipmentSlot slot, ItemStack before, ItemStack after) {}\n}\n",
            "src/main/java/grove/equip/GroveEquip.java" to "package grove.equip;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveequip\")\npublic final class GroveEquip {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/equip/EquipmentObservations.java" to "package grove.equip;\n\nimport net.minecraft.world.entity.EquipmentSlot;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveequip\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class EquipmentObservations {\n    @SubscribeEvent\n    public static void observeEquipment(LivingEquipmentChangeEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        EquipmentSlot slot = event.getSlot();\n        java.util.function.Supplier<ItemStack> prior = event::getFrom;\n        ItemStack before = prior.get();\n        ItemStack after = event.getTo();\n        EquipmentObservations.record(subject, slot, before, after);\n    }\n\n    private static void record(LivingEntity subject, EquipmentSlot slot, ItemStack before, ItemStack after) {}\n}\n",
            "src/main/java/grove/equip/GroveEquip.java" to "package grove.equip;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveequip\")\npublic final class GroveEquip {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/equip/EquipmentObservations.java" to "package grove.equip;\n\nimport net.minecraft.world.entity.EquipmentSlot;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"groveequip\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class EquipmentObservations {\n    @SubscribeEvent\n    public static void observeEquipment(LivingEquipmentChangeEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        EquipmentSlot slot = event.getSlot();\n        ItemStack before = event.getFrom();\n        ItemStack after = event.getTo();\n        EquipmentObservations.record(subject, slot, before, after);\n    }\n\n    private static void record(LivingEntity subject, EquipmentSlot slot, ItemStack before, ItemStack after) {}\n}\n",
            "src/main/java/grove/equip/GroveEquip.java" to "package grove.equip;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"groveequip\")\npublic final class GroveEquip {}\n",
            "src/main/java/grove/equip/Wiring.java" to "package grove.equip;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(EquipmentObservations::observeEquipment); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeLivingEquipmentChangeReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeLivingEquipmentChangeReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeLivingEquipmentChangeReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeLivingEquipmentChangeReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-living-equipment-change" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/equip/EquipmentObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock living equipment change subscriber; source retained") else emptyList(),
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

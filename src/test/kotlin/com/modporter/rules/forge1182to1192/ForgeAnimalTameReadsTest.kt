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

class ForgeAnimalTameReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/taming/TameObservations.java" to "package grove.taming;\n\nimport net.minecraft.world.entity.animal.Animal;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.AnimalTameEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovetaming\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class TameObservations {\n    @SubscribeEvent\n    public static void observeTaming(AnimalTameEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        Player tamer = event.getTamer();\n        Animal animal = event.getAnimal();\n        TameObservations.record(subject, tamer, animal);\n    }\n\n    private static void record(LivingEntity subject, Player tamer, Animal animal) {}\n}\n",
            "src/main/java/grove/taming/GroveTaming.java" to "package grove.taming;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovetaming\")\npublic final class GroveTaming {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/taming/TameObservations.java" to "package grove.taming;\n\nimport net.minecraft.world.entity.animal.Animal;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.AnimalTameEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovetaming\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class TameObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeTaming(AnimalTameEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        Player tamer = event.isCanceled() ? null : event.getTamer();\n        Animal animal = event.getAnimal();\n        TameObservations.record(subject, tamer, animal);\n    }\n\n    private static void record(LivingEntity subject, Player tamer, Animal animal) {}\n}\n",
            "src/main/java/grove/taming/GroveTaming.java" to "package grove.taming;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovetaming\")\npublic final class GroveTaming {}\n",
        ),
    )

    @Test
    fun escapePreservesExactBytesAndDisposition() = checkCase(
        "escape", 0,
        mapOf(
            "src/main/java/grove/taming/TameObservations.java" to "package grove.taming;\n\nimport net.minecraft.world.entity.animal.Animal;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.AnimalTameEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovetaming\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class TameObservations {\n    @SubscribeEvent\n    public static void observeTaming(AnimalTameEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        Player tamer = event.getTamer();\n        TameObservations.keep(event);\n        Animal animal = event.getAnimal();\n        TameObservations.record(subject, tamer, animal);\n    }\n\n    private static void keep(Object event) {}\n    private static void record(LivingEntity subject, Player tamer, Animal animal) {}\n}\n",
            "src/main/java/grove/taming/GroveTaming.java" to "package grove.taming;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovetaming\")\npublic final class GroveTaming {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/taming/TameObservations.java" to "package grove.taming;\n\nimport net.minecraft.world.entity.animal.Animal;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.AnimalTameEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovetaming\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class TameObservations {\n    @SubscribeEvent\n    public static void observeTaming(AnimalTameEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        Player tamer = event.getTamer();\n        boolean alive = event.getEntity().isAlive();\n        Animal animal = event.getAnimal();\n        TameObservations.record(subject, tamer, animal);\n    }\n\n    private static void record(LivingEntity subject, Player tamer, Animal animal) {}\n}\n",
            "src/main/java/grove/taming/GroveTaming.java" to "package grove.taming;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovetaming\")\npublic final class GroveTaming {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/taming/TameObservations.java" to "package grove.taming;\n\nimport net.minecraft.world.entity.animal.Animal;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.AnimalTameEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovetaming\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class TameObservations {\n    @SubscribeEvent\n    public static void observeTaming(AnimalTameEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        Player tamer = event.getTamer();\n        java.util.function.Supplier<Animal> readAnimal = event::getAnimal;\n        Animal animal = readAnimal.get();\n        TameObservations.record(subject, tamer, animal);\n    }\n\n    private static void record(LivingEntity subject, Player tamer, Animal animal) {}\n}\n",
            "src/main/java/grove/taming/GroveTaming.java" to "package grove.taming;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovetaming\")\npublic final class GroveTaming {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/taming/TameObservations.java" to "package grove.taming;\n\nimport net.minecraft.world.entity.animal.Animal;\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.AnimalTameEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovetaming\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class TameObservations {\n    @SubscribeEvent\n    public static void observeTaming(AnimalTameEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        Player tamer = event.getTamer();\n        Animal animal = event.getAnimal();\n        TameObservations.record(subject, tamer, animal);\n    }\n\n    private static void record(LivingEntity subject, Player tamer, Animal animal) {}\n}\n",
            "src/main/java/grove/taming/GroveTaming.java" to "package grove.taming;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovetaming\")\npublic final class GroveTaming {}\n",
            "src/main/java/grove/taming/Wiring.java" to "package grove.taming;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(TameObservations::observeTaming); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeAnimalTameReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeAnimalTameReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeAnimalTameReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeAnimalTameReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-animal-tame" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/taming/TameObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock animal tame subscriber; source retained") else emptyList(),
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

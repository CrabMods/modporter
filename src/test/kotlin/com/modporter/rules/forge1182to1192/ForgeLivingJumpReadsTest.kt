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

class ForgeLivingJumpReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/jump/JumpObservations.java" to "package grove.jump;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingEvent.LivingJumpEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovejump\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class JumpObservations {\n    @SubscribeEvent\n    public static void observeJump(LivingJumpEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        JumpObservations.record(subject);\n    }\n\n    private static void record(LivingEntity subject) {}\n}\n",
            "src/main/java/grove/jump/GroveJump.java" to "package grove.jump;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovejump\")\npublic final class GroveJump {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/jump/JumpObservations.java" to "package grove.jump;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingEvent.LivingJumpEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovejump\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class JumpObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeJump(LivingJumpEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        JumpObservations.record(subject);\n    }\n\n    private static void record(LivingEntity subject) {}\n}\n",
            "src/main/java/grove/jump/GroveJump.java" to "package grove.jump;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovejump\")\npublic final class GroveJump {}\n",
        ),
    )

    @Test
    fun escapePreservesExactBytesAndDisposition() = checkCase(
        "escape", 0,
        mapOf(
            "src/main/java/grove/jump/JumpObservations.java" to "package grove.jump;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingEvent.LivingJumpEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovejump\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class JumpObservations {\n    @SubscribeEvent\n    public static void observeJump(LivingJumpEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        JumpObservations.record(subject);\n        JumpObservations.recordEvent(event);\n    }\n\n    private static void recordEvent(Object event) {}\n    private static void record(LivingEntity subject) {}\n}\n",
            "src/main/java/grove/jump/GroveJump.java" to "package grove.jump;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovejump\")\npublic final class GroveJump {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/jump/JumpObservations.java" to "package grove.jump;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingEvent.LivingJumpEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovejump\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class JumpObservations {\n    @SubscribeEvent\n    public static void observeJump(LivingJumpEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        JumpObservations.record(subject);\n        boolean alive = event.getEntity().isAlive();\n    }\n\n    private static void record(LivingEntity subject) {}\n}\n",
            "src/main/java/grove/jump/GroveJump.java" to "package grove.jump;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovejump\")\npublic final class GroveJump {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/jump/JumpObservations.java" to "package grove.jump;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingEvent.LivingJumpEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovejump\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class JumpObservations {\n    @SubscribeEvent\n    public static void observeJump(LivingJumpEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        JumpObservations.record(subject);\n        java.util.function.Supplier<LivingEntity> later = event::getEntityLiving;\n    }\n\n    private static void record(LivingEntity subject) {}\n}\n",
            "src/main/java/grove/jump/GroveJump.java" to "package grove.jump;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovejump\")\npublic final class GroveJump {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/jump/JumpObservations.java" to "package grove.jump;\n\nimport net.minecraft.world.entity.LivingEntity;\nimport net.minecraftforge.event.entity.living.LivingEvent.LivingJumpEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovejump\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class JumpObservations {\n    @SubscribeEvent\n    public static void observeJump(LivingJumpEvent event) {\n        LivingEntity subject = event.getEntityLiving();\n        JumpObservations.record(subject);\n    }\n\n    private static void record(LivingEntity subject) {}\n}\n",
            "src/main/java/grove/jump/GroveJump.java" to "package grove.jump;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovejump\")\npublic final class GroveJump {}\n",
            "src/main/java/grove/jump/Wiring.java" to "package grove.jump;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(JumpObservations::observeJump); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgeLivingJumpReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgeLivingJumpReads.select(context(), ForwardOutput(), true))
        assertNull(ForgeLivingJumpReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgeLivingJumpReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-living-jump" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/jump/JumpObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock living jump subscriber; source retained") else emptyList(),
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

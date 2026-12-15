package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeLegacyBiomeManualBindingNoticeTest {
    @TempDir lateinit var root: Path
    private val java = "src/main/java/"
    private val callback = java + "grove/biomes/BiomeHooks.java"
    private val reason = "$callback: stock legacy BiomeLoadingEvent method-reference registration has no automatic Forge 1.19.2 replacement; source retained"
    private val input = """
        package grove.biomes;
        import net.minecraftforge.event.world.BiomeLoadingEvent;
        import net.minecraftforge.eventbus.api.EventPriority;
        import net.minecraftforge.eventbus.api.IEventBus;
        public class BiomeHooks {
            public static void attach(IEventBus bus) {
                bus.addListener(EventPriority.LOWEST, BiomeHooks :: BiomeLoadingEvent);
            }
            public static void BiomeLoadingEvent(final BiomeLoadingEvent event) {
                event.getGeneration();
            }
        }
    """.trimIndent() + "\n"

    @Test fun reportsStockPriorityBindingWithoutWriting() = check(mapOf(callback to input), listOf(reason))
    @Test fun reportsStockDefaultBindingWithoutWriting() =
        check(mapOf(callback to input.replace("EventPriority.LOWEST, ", "")), listOf(reason))
    @Test fun foreignNamesakeIsNotForge() =
        check(mapOf(callback to input.replace("net.minecraftforge.event.world", "grove.other")), emptyList())
    @Test fun nameReferenceWithoutRegistrationIsNotABinding() =
        check(mapOf(callback to input.replace("addListener", "saveCallback")), emptyList())
    @Test fun projectOwnedEventIsNotForge() = check(
        mapOf(callback to input, java + "net/minecraftforge/event/world/BiomeLoadingEvent.java" to
            "package net.minecraftforge.event.world; public class BiomeLoadingEvent {}\n"), emptyList())
    @Test fun userReviewedRouteRemainsSeparate() {
        assertNull(ForgeLegacyBiomeManualBindingNotice.select(context(), true))
    }

    private fun check(files: Map<String, String>, expected: List<String>) {
        for ((name, bytes) in files) {
            val path = root.resolve(name)
            Files.createDirectories(path.parent)
            Files.writeString(path, bytes)
        }
        val pass = assertNotNull(ForgeLegacyBiomeManualBindingNotice.select(context(), false))
        val a = pass.analyze(root)
        assertEquals(expected, a.skipped)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(emptyList(), a.acceptedMatches)
        assertEquals(a, pass.apply(root))
        for ((name, bytes) in files) assertContentEquals(bytes.toByteArray(), Files.readAllBytes(root.resolve(name)))
    }

    private fun context() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}

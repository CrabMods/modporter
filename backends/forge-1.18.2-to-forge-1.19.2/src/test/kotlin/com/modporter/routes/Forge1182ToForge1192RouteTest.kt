package com.modporter.routes

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.rules.RulePackProvider
import com.modporter.rules.RulePacks
import java.util.ServiceLoader
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1182ToForge1192RouteTest {
    @Test fun `route resolves unified forge1182-forge1192 provider as experimental`() {
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.18.2"),
            PlatformCoordinate("forge", "1.19.2"),
        )
        assertEquals(listOf("forge-1.18.2-to-forge-1.19.2"), plan.steps.map { it.id })
        assertEquals(RouteStatus.EXPERIMENTAL, plan.steps.single().status)
        assertFalse(MigrationRoutes.all.any { it.id == "forge-1.18.2-to-forge-1.19.2" && it.status == RouteStatus.AVAILABLE })

        val providers = ServiceLoader.load(RulePackProvider::class.java).map { it.id }
        assertTrue("forge1182-forge1192" in providers)

        val context = MigrationEngine.context(plan, allowExperimental = true)
        val passes = RulePacks.create("forge1182-forge1192", context, PipelineOptions(offline = true))
        assertEquals(5, passes.size)
        assertEquals(listOf(10, 20, 30, 40, 41), passes.map { it.order })
    }

    @Test fun `inspector accepts forge 1_18_1 source when targeting forge 1_18_2 route`(@org.junit.jupiter.api.io.TempDir temp: java.nio.file.Path) {
        java.nio.file.Files.writeString(temp.resolve("build.gradle"), "apply plugin: 'net.minecraftforge.gradle'\n")
        java.nio.file.Files.writeString(temp.resolve("gradle.properties"), "minecraft_version=1.18.1\nforge_version=39.0.36\n")
        val resolved = com.modporter.platforms.ProjectInspector.inspect(temp).resolve(PlatformCoordinate("forge", "1.18.2"))
        assertEquals(PlatformCoordinate("forge", "1.18.2"), resolved)
    }
}

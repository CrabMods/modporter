package com.modporter.architecture

import com.github.javaparser.ParserConfiguration
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationPlan
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import com.modporter.rules.RulePackProvider
import com.modporter.rules.RulePacks
import java.util.ServiceLoader
import org.junit.jupiter.api.Test
import kotlin.test.*

class VersionBackendIsolationTest {
    @Test fun `every executable route resolves its bundled rule packs`() {
        val providers = ServiceLoader.load(RulePackProvider::class.java).groupingBy { it.id }.eachCount()
        for (route in MigrationRoutes.all.filter { it.status != RouteStatus.PLANNED }) {
            val plan = MigrationPlan(route.source, route.target, listOf(route))
            val context = MigrationEngine.context(plan, allowExperimental = true)
            for (id in route.rulePacks) {
                assertEquals(1, providers[id], id)
                assertTrue(RulePacks.create(id, context, PipelineOptions(offline = true)).isNotEmpty(), id)
            }
        }
    }

    @Test fun `Java 25 backend does not replace the accepted legacy parser`() {
        assertFalse(ParserConfiguration.LanguageLevel.values().any { it.name == "JAVA_25" })
        val backend = Class.forName("com.modporter.backends.neoforge2612.internal.javaparser.ParserConfiguration\$LanguageLevel")
        assertTrue(backend.enumConstants.any { (it as Enum<*>).name == "JAVA_25" })
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val passes = RulePacks.create("neoforge1211-neoforge2612", context, PipelineOptions(offline = true))
        assertTrue(passes.any { it.name == "NeoForge 26.1.2 API types" })
    }
}

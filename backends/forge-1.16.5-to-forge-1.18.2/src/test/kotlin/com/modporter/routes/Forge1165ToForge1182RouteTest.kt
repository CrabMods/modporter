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

class Forge1165ToForge1182RouteTest {
    @Test fun `route resolves unified forge1165-forge1182 provider as experimental`() {
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.16.5"),
            PlatformCoordinate("forge", "1.18.2"),
        )
        assertEquals(listOf("forge-1.16.5-to-forge-1.18.2"), plan.steps.map { it.id })
        assertEquals(RouteStatus.EXPERIMENTAL, plan.steps.single().status)
        assertFalse(MigrationRoutes.all.any { it.id == "forge-1.16.5-to-forge-1.18.2" && it.status == RouteStatus.AVAILABLE })

        val providers = ServiceLoader.load(RulePackProvider::class.java).map { it.id }
        assertTrue("forge1165-forge1182" in providers)

        val context = MigrationEngine.context(plan, allowExperimental = true)
        val passes = RulePacks.create("forge1165-forge1182", context, PipelineOptions(offline = true))
        assertTrue(passes.isNotEmpty())
    }
}

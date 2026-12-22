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

class Forge1192ToForge1201RouteTest {
    @Test fun `route resolves unified forge1192-forge1201 provider as experimental`() {
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.19.2"),
            PlatformCoordinate("forge", "1.20.1"),
        )
        assertEquals(listOf("forge-1.19.2-to-forge-1.20.1"), plan.steps.map { it.id })
        assertEquals(RouteStatus.EXPERIMENTAL, plan.steps.single().status)
        assertFalse(MigrationRoutes.all.any { it.id == "forge-1.19.2-to-forge-1.20.1" && it.status == RouteStatus.AVAILABLE })

        val providers = ServiceLoader.load(RulePackProvider::class.java).map { it.id }
        assertTrue("forge1192-forge1201" in providers)

        val context = MigrationEngine.context(plan, allowExperimental = true)
        val passes = RulePacks.create("forge1192-forge1201", context, PipelineOptions(offline = true))
        assertEquals(5, passes.size)
        assertEquals(listOf(10, 20, 30, 40, 41), passes.map { it.order })
    }
}

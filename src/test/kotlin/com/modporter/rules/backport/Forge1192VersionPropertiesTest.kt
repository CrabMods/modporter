package com.modporter.rules.backport

import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.PlatformProfiles
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Forge1192VersionPropertiesTest {
    @TempDir lateinit var directory: Path
    private val props get() = directory.resolve("gradle.properties")
    private val source = "mcversion=1.20.1\nforgeversion=47.0.19\nmcp_channel=official\nmcp_mappings=1.20.1\n"
    private val rule = Forge1192VersionProperties

    @Test fun `backport requires explicit experimental opt-in and retains its validation gates`() {
        val old = PlatformCoordinate("forge", "1.20.1")
        val target = PlatformCoordinate("forge", "1.19.2")
        val plan = MigrationRoutes.planner.plan(old, target)
        val route = plan.steps.single()
        assertEquals(RouteStatus.EXPERIMENTAL, route.status)
        assertEquals("forge-1.20.1-to-forge-1.19.2", route.id)
        assertEquals(listOf("forge1201-forge1192"), route.rulePacks)
        assertEquals("forge-1.19.2-strict11", route.validationProfile)
        assertEquals("43.5.0", PlatformProfiles.get(target).loaderVersion)

        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(plan) }
        val context = MigrationEngine.context(plan, allowExperimental = true)
        assertEquals(route, context.route)
        assertTrue(context.allowExperimental)
        assertEquals(listOf("modporter.dimension-visits.v1", "modporter.world-content.v1"), context.route.requiredWorldGates)

        val planned = plan.copy(steps = listOf(route.copy(status = RouteStatus.PLANNED)))
        assertFailsWith<IllegalArgumentException> { planned.requireExecutable(allowExperimental = true) }
    }

    @Test fun `changes only exact Forge and mapping properties preserves other bytes and is idempotent`() {
        val old = (source + "# Docs: 1.20.1\nname=Concrete 1.20.1\nbotania=1.20.1-441-FORGE-SNAPSHOT\n").replace("\n", "\r\n")
        val expected = old.replace("mcversion=1.20.1", "mcversion=1.19.2")
            .replace("forgeversion=47.0.19", "forgeversion=43.5.0")
            .replace("mcp_mappings=1.20.1", "mcp_mappings=1.19.2")
        props.writeText(old)
        assertEquals(3, rule.analyze(directory).changes.size)
        assertEquals(old, props.readText())
        assertEquals(3, rule.apply(directory).changes.size)
        assertEquals(expected, props.readText())
        assertTrue(rule.apply(directory).changes.isEmpty())
    }

    @Test fun `known ranges keep whitespace and target the exact old loader boundary`() {
        props.writeText(source + "minecraft_version_range=[1.20.1,1.21)\nforge_version_range = [47,)  \nloader_version_range=[47,)\n")
        val report = rule.apply(directory)
        assertTrue(report.errors.isEmpty(), report.errors.toString())
        assertEquals(6, report.changes.size)
        assertTrue("forge_version_range = [43,)  \n" in props.readText())
        assertTrue("minecraft_version_range=[1.19.2]\n" in props.readText())
    }

    @Test fun `ambiguous escaped incompatible and mixed inputs fail atomically`() {
        for (invalid in listOf(
            source + "minecraft_version=1.20.1\n",
            source + "mcversion : 1.20.1\n",
            source + "mcver\\sion=1.20.1\n",
            source.replace("mcp_channel=official", "mcp_channel=parchment"),
            source.replace("mcversion=1.20.1", "mcversion=1.19.2"),
            source + "minecraft_version_range=[1.20.4,1.21)\n"
        )) {
            props.writeText(invalid)
            val report = rule.apply(directory)
            assertTrue(report.errors.isNotEmpty(), invalid)
            assertTrue(report.changes.isEmpty(), invalid)
            assertEquals(invalid, props.readText())
        }
    }
}

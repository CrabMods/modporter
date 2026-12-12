package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165ModBusEventTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("project")
    private val old = "net.minecraftforge.fml.event.lifecycle.IModBusEvent"
    private val target = "net.minecraftforge.fml.event.IModBusEvent"
    private val profile = Forge1165ModBusEventPass.profile
    private val context get() = MigrationEngine.context(MigrationRoutes.planner.plan(
        PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")
    ), allowExperimental = true)

    private val data = """
        package messages;
        import net.minecraftforge.eventbus.api.Event;
        import $old;
        public final class Changed extends Event implements IModBusEvent {
            public int code;
        }
    """.trimIndent()
    private val other = """
        package net.example.events;
        public final class Ready extends net.minecraftforge.eventbus.api.Event implements $old {}
    """.trimIndent()

    private fun source(path: String, text: String): Path {
        val file = project.resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }
    private fun first(text: String = data) = source("src/main/java/messages/Changed.java", text)
    private fun second() = source("src/main/java/net/example/events/Ready.java", other)
    private fun marker(swap: Boolean = false): Path {
        val roles = listOf("old", "target", "oldBus", "targetBus")
        val input = roles.map { System.getProperty("modporter.modBus.$it") }
        assumeTrue(input.all { it != null }, "Supply authentic old Forge, target FMLCore and both EventBus components")
        val ordered = if (swap) listOf(input[0], input[1], input[3], input[2]) else input
        return Files.writeString(root.resolve("marker"), (listOf(profile) + ordered + "").joinToString("\n"))
    }
    private fun checked(mark: Path, preview: Boolean = false, named: Path? = null) =
        MigrationEngine.run(project, context, PipelineOptions(
            offline = true, routeRuleInputs = mark, namedApiInputs = named
        ), dryRun = preview)

    @Test fun defaultStillRequiresNamedMinecraftInputs() {
        val src = first()
        val result = MigrationEngine.run(project, context, PipelineOptions(offline = true))
        assertEquals(0, result.totalChanges)
        assertEquals(11, result.totalSkipped)
        assertTrue(result.passResults.none { profile in it.registeredRuleIds })
        assertEquals(data, Files.readString(src))
    }

    @Test fun noAuthorityCannotDisableAnyMinecraftPass() {
        val src = first()
        val mark = Files.writeString(root.resolve("marker"), "$profile\n")
        val result = checked(mark)
        assertTrue(result.totalErrors > 0)
        assertEquals(11, result.totalSkipped)
        assertEquals(0, result.totalChanges)
        assertEquals(data, Files.readString(src))
    }

    @Test fun bindsBothOwnersThroughTheRegisteredRouteAndDoesNotRepeat() {
        val a = first()
        val b = second()
        val inputs = marker()
        val preview = checked(inputs, true)
        assertEquals(2, preview.totalChanges)
        assertEquals(data, Files.readString(a))
        assertEquals(other, Files.readString(b))
        val applied = checked(inputs)
        assertEquals(0, applied.totalErrors + applied.totalSkipped)
        assertEquals(11, applied.unrunPasses.size)
        assertEquals(2, applied.totalChanges)
        assertEquals(listOf(profile, profile), applied.passResults.flatMap { it.acceptedMatches })
        assertEquals(data.replace("import $old;", "").replace("implements IModBusEvent", "implements $target"), Files.readString(a))
        assertEquals(other.replace(old, target), Files.readString(b))
        val repeat = checked(inputs)
        assertEquals(0, repeat.totalErrors + repeat.totalSkipped + repeat.totalChanges)
    }

    @Test fun stockIdentityAndRoleAreRequiredForTheEntireCohort() {
        val good = second()
        val inputs = marker()
        for (bad in listOf(
            data.replace("final class", "class"),
            data.replace("extends Event ", ""),
            data.replace("public int code;", "private Changed(){}"),
            data.replace("public int code;", "public Changed(int value){}"),
            data.replace("implements IModBusEvent", "implements IModBusEvent, java.io.Serializable"),
            data.replace("public int code;", "Class<?> escaped=IModBusEvent.class;"),
            data.replace("public int code;", "public boolean isCancelable(){return true;}"),
            data.replace("public int code;", "String reflected=\"$old\";")
        )) {
            val probe = first(bad)
            val result = checked(inputs)
            assertEquals(0, result.totalChanges)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == profile })
            assertEquals(other, Files.readString(good))
            assertEquals(bad, Files.readString(probe))
        }
    }

    @Test fun noMissingClasspathExemptionForAnUnresolvedOrAuthoredGameOwner() {
        val src = first()
        val inputs = marker()
        source("src/main/java/test/Use.java", "package test; class Use {net.minecraft.entity.Entity e;}")
        for (provideShadow in listOf(false, true)) {
            if (provideShadow) source("src/main/java/net/minecraft/entity/Entity.java",
                "package net.minecraft.entity; public class Entity {}")
            val result = checked(inputs)
            assertEquals(0, result.totalChanges)
            assertEquals(11, result.passResults.count { pass -> pass.skipped.any { "named" in it } })
            assertEquals(data, Files.readString(src))
        }
    }

    @Test fun explicitlyBadInputsAndUnmodeledProducersCannotPartiallyPublish() {
        val src = first()
        val swapped = checked(marker(swap = true))
        assertTrue(swapped.totalErrors > 0)
        assertEquals(data, Files.readString(src))
        val inputs = marker()
        val badNamed = checked(inputs, named = Files.createDirectory(root.resolve("no-receipts")))
        assertTrue(badNamed.totalErrors > 0)
        assertEquals(data, Files.readString(src))
        source("helper/src/main/java/More.java", "class More {}")
        val unmodeled = checked(inputs)
        assertTrue(unmodeled.totalErrors > 0)
        assertEquals(data, Files.readString(src))
    }

    @Test fun sourceDriftAfterInventoryCannotBePublished() {
        val src = first()
        val inputs = marker()
        val opts = PipelineOptions(offline = true, routeRuleInputs = inputs, validatedRouteRuleInputProfile = profile)
        val passes = RulePacks.create("forge1165-forge1182", context, opts)
        val proof = passes.filterIsInstance<ProjectScopedPass>().single()
        val rule = passes.filterIsInstance<Forge1165ModBusEventPass>().single()
        try {
            proof.analyze(project)
            val changed = data + "\n// independently edited after validation"
            Files.writeString(src, changed)
            val result = rule.apply(project)
            assertTrue(result.errors.isNotEmpty())
            assertEquals(0, result.changes.size)
            assertEquals(changed, Files.readString(src))
        } finally {
            proof.finishProject(project)
        }
    }
}

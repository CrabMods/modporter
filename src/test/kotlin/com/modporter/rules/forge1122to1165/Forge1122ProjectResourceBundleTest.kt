package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.PassResult
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122ProjectResourceBundleTest {
    @TempDir lateinit var project: Path
    private val assets get() = project.resolve("src/main/resources/assets/demo")
    private val model get() = assets.resolve("models/block/cube.json")
    private val state get() = assets.resolve("blockstates/example.json")
    private val translated get() = assets.resolve("lang/en_us.json")
    private val source get() = assets.resolve("lang/en_us.lang")
    private val legacy = """{"variants":{"normal":{"model":"demo:cube"}}}"""
    private val converted = """{"variants":{"":{"model":"demo:block/cube"}}}"""
    private val variants = Forge1122ProjectVariantsPass.RULE
    private val languages = Forge1122ProjectLanguagesPass.RULE

    private fun write(path: Path, text: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
    }
    private fun models() {
        write(model, """{"parent":"block/cube_all"}""")
        write(state, legacy)
    }
    private fun both() {
        models()
        write(source, "label=Start")
    }

    // Observe the real writers after the last write and before any final snapshot check.
    private class Checkpoint(private val observe: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val order = 108
        override val name = "Test observation"
        override val scopes = listOf(Scope("test.observation") {
            Plan(emptyList(), null, { installed, _ -> if (installed) observe() }, { it() })
        })
    }

    private fun bundle(observe: (() -> Unit)? = null): Forge1122ProjectResourcesPass {
        val settings = listOf(Forge1122ProjectVariantsPass.OLD_CLIENT, Forge1122ProjectVariantsPass.NEW_CLIENT,
            Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(settings.all { !System.getenv(it).isNullOrBlank() }, "Requires the authenticated clients")
        return Forge1122ProjectResourcesPass.combine(listOfNotNull(
            Forge1122ProjectLanguagesPass("closed"), Forge1122ProjectVariantsPass("closed"),
            observe?.let { Checkpoint(it) },
        ))
    }

    @Test fun oneDryPlanAndTwoResolvedRolesWithIdempotentReplay() {
        both()
        val pass = bundle()
        assertEquals(setOf(variants, languages), pass.registeredRuleIds)
        val plan = pass.analyze(project)
        assertEquals(listOf(variants, languages), plan.acceptedMatches)
        assertEquals(listOf(variants, languages), plan.changes.map { it.ruleId })
        assertEquals(legacy, Files.readString(state))
        assertFalse(Files.exists(translated))
        assertEquals(plan, pass.apply(project))
        assertEquals(converted, Files.readString(state))
        assertEquals("{\"label\":\"Start\"}\n", Files.readString(translated))
        val replay = pass.apply(project)
        assertEquals(0, replay.changeCount)
        assertEquals(0, replay.errorCount)
        assertEquals(plan.acceptedMatches, replay.acceptedMatches)
    }

    @Test fun conflictingSecondRoleDoesNotLeaveFirstRoleApplied() {
        both()
        write(source.resolveSibling("fr_fr.lang"), "label=Allez")
        val conflict = translated.resolveSibling("fr_fr.json")
        write(conflict, "external")
        val pass = bundle()
        val plan = pass.analyze(project)
        assertEquals(plan, pass.apply(project))
        assertEquals(setOf(variants, languages), plan.refusals.map { it.ruleId }.toSet())
        assertTrue(plan.refusals.single { it.ruleId == languages }.reason.contains("Conflicting"))
        assertTrue(plan.acceptedMatches.isEmpty() && plan.fallbacks.isEmpty())
        assertEquals(0, plan.changeCount)
        assertEquals(legacy, Files.readString(state))
        assertEquals("external", Files.readString(conflict))
        assertFalse(Files.exists(translated))
    }

    @Test fun malformedFirstRoleCannotProduceALanguageOnlySuccess() {
        both()
        Files.delete(model)
        val refusal = bundle().apply(project)
        assertEquals(variants, refusal.refusals.single().ruleId)
        assertTrue(refusal.acceptedMatches.isEmpty())
        assertEquals(legacy, Files.readString(state))
        assertFalse(Files.exists(translated))
    }

    @Test fun priorSkipAndEmptyCohortCannotManufactureASuccess() {
        val pass = Forge1122ProjectResourcesPass.combine(listOf(Forge1122ProjectLanguagesPass("closed", null),
            Forge1122ProjectVariantsPass("closed", null, null, null)))
        assertEquals(PassResult(pass.name, emptyList()), pass.apply(project))
        both()
        val held = pass.apply(project, listOf(PassResult("prior", emptyList(), skipped = listOf("unsupported"))))
        assertTrue(held.acceptedMatches.isEmpty() && held.refusals.isEmpty())
        assertTrue(held.notes.single().text.startsWith("Not run"))
        assertEquals(legacy, Files.readString(state))
        assertFalse(Files.exists(translated))
    }

    @Test fun finalCompanionMutationRestoresBothRolesAndPreservesExistingOutputs() {
        both()
        val preexisting = translated.resolveSibling("de_de.json")
        write(source.resolveSibling("de_de.lang"), "label=Anfang")
        write(preexisting, "{\"label\":\"Anfang\"}\n")
        val result = bundle {
            assertEquals(converted, Files.readString(state))
            assertEquals("{\"label\":\"Start\"}\n", Files.readString(translated))
            write(model, "external")
        }.apply(project)
        assertEquals(2, result.refusals.size)
        assertEquals(0, result.changeCount)
        assertTrue(result.acceptedMatches.isEmpty())
        assertEquals("external", Files.readString(model))
        assertEquals(legacy, Files.readString(state))
        assertFalse(Files.exists(translated))
        assertEquals("{\"label\":\"Anfang\"}\n", Files.readString(preexisting))
    }

    @Test fun sameInodeExternalEditSurvivesRollbackAndIsReported() {
        both()
        write(source.resolveSibling("fr_fr.lang"), "label=Allez")
        val result = bundle { write(translated, "mine now") }.apply(project)
        assertEquals(2, result.refusals.size)
        assertTrue(result.refusals.single { it.ruleId == languages }.reason.contains("Language rollback incomplete"))
        assertEquals(legacy, Files.readString(state))
        assertEquals("mine now", Files.readString(translated))
        assertFalse(Files.exists(translated.resolveSibling("fr_fr.json")))
    }

    @Test fun lateArrivalInAnAbsentRoleInvalidatesTheOtherRole() {
        models()
        val result = bundle { write(source, "label=appeared") }.apply(project)
        assertEquals(2, result.refusals.size)
        assertEquals(legacy, Files.readString(state))
        assertEquals("label=appeared", Files.readString(source))
        assertFalse(Files.exists(translated))
    }

    @Test fun aRoleWithoutInputsDoesNotNeedItsOwnSdkOrReportAMatch() {
        val abi = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(!abi.isNullOrBlank(), "Requires the authenticated language ABI")
        write(source, "label=Start")
        val pass = Forge1122ProjectResourcesPass.combine(listOf(Forge1122ProjectLanguagesPass("closed", abi),
            Forge1122ProjectVariantsPass("closed", null, null, null)))
        val result = pass.apply(project)
        assertEquals(listOf(languages), result.acceptedMatches)
        assertEquals(1, result.changeCount)
        assertEquals(0, result.errorCount)
        assertTrue(Files.exists(translated))
    }
}

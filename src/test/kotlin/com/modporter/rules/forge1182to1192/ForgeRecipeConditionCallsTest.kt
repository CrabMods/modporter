package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeRecipeConditionCallsTest {
    @TempDir lateinit var project: Path
    private val path = "src/main/java/catalog/Rules.java"
    private val rule = "forge-recipe-conditions-empty-context"
    private val empty = "ICondition.IContext.EMPTY"
    private val declarations = """
        package catalog;
        import net.minecraftforge.common.crafting.CraftingHelper;
        import net.minecraftforge.common.crafting.conditions.ICondition;
        import com.google.gson.JsonObject;
        import com.google.gson.JsonArray;
    """.trimIndent()
    private val array = "CraftingHelper.processConditions(entries)"
    private val obj = "CraftingHelper.processConditions(definition, key)"
    private val longArray = "CraftingHelper.processConditions(entries, $empty)"
    private val longObject = "CraftingHelper.processConditions(definition, key, $empty)"
    private val signature = "JsonObject definition, String key, JsonArray entries"

    private fun context(source: String = "forge@1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate.parse(source), PlatformCoordinate.parse("forge@1.19.2")),
        allowExperimental = true
    )

    private fun pass() = requireNotNull(ForgeRecipeConditionCalls.select(context(), ProjectCopy.PortOutput(), false))
    private fun group(first: String, second: String) = """
        public final class Rules {
            public static boolean all($signature) { return $first; }
            public static boolean any($signature) { return $second; }
        }
    """.trimIndent().let { "$declarations\n$it\n" }

    private val source = group("$longObject && $array", "$longArray || $obj")
    private val expected = group("$longObject && $longArray", "$longArray || $longObject")

    private fun put(text: String, name: String = path): Path {
        val file = project.resolve(name)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }

    private fun held(text: String) {
        val file = put(text)
        val stage = pass()
        val result = stage.analyze(project)
        assertEquals(listOf("${project.relativize(file)}: unproved legacy recipe condition caller group"), result.skipped)
        assertEquals(0, result.changeCount)
        assertEquals(0, result.errorCount)
        assertTrue(result.acceptedMatches.isEmpty())
        assertEquals(text, Files.readString(file))
        assertEquals(result, stage.apply(project))
        assertEquals(text, Files.readString(file))
    }

    private fun untouched(text: String) {
        val file = put(text)
        val stage = pass()
        val plan = stage.analyze(project)
        assertEquals(0, plan.changeCount)
        assertEquals(0, plan.errorCount)
        assertTrue(plan.skipped.isEmpty())
        assertEquals(plan, stage.apply(project))
        assertEquals(text, Files.readString(file))
    }

    @Test fun previewThenApplyThroughTheRegisteredRoute() {
        val file = put(source)
        val context = context()
        for (preview in listOf(true, false)) {
            val result = MigrationEngine.run(project, context, PipelineOptions(offline = true), dryRun = preview)
            assertEquals(2, result.totalChanges)
            assertEquals(0, result.totalErrors)
            assertEquals(0, result.totalSkipped)
            val stage = result.passResults.single { rule in it.registeredRuleIds }
            assertEquals(listOf(rule, rule), stage.acceptedMatches)
            assertEquals(listOf(7, 8), stage.changes.map { it.line })
            assertEquals(listOf(array, obj), stage.changes.map { it.before })
            assertEquals(listOf(longArray, longObject), stage.changes.map { it.after })
            assertTrue(stage.changes.all { it.ruleId == rule && it.confidence == Confidence.HIGH })
            assertEquals(if (preview) source else expected, Files.readString(file))
        }
        val again = MigrationEngine.run(project, context, PipelineOptions(offline = true))
        assertEquals(0, again.totalChanges)
        assertEquals(0, again.totalErrors)
        assertEquals(0, again.totalSkipped)
        assertEquals(expected, Files.readString(file))
    }

    @Test fun literalKeyAndLayoutStayInPlace() {
        val before = source.replace("definition, key", "definition, \"condition\"")
            .replace("(entries)", "(\r\n\tentries /* kept */)")
            .replace("\r\n", "\n").replace("\n", "\r\n")
        val after = before.replace("/* kept */)", "/* kept */, $empty)")
            .replace("definition, \"condition\")", "definition, \"condition\", $empty)")
        val file = put(before)
        val stage = pass()
        val result = stage.analyze(project)
        assertEquals(2, result.changeCount)
        assertEquals(before, Files.readString(file))
        assertEquals(result, stage.apply(project))
        assertEquals(after, Files.readString(file))
    }

    @Test fun theLeftOperandMayAlreadyUseTheSameOverload() {
        val before = group("$longArray || $array", "$longObject && $obj")
        val file = put(before)
        assertEquals(2, pass().apply(project).changeCount)
        assertEquals(group("$longArray || $longArray", "$longObject && $longObject"), Files.readString(file))
    }

    @Test fun noShortOverloadsMeansNoClaim() {
        untouched(expected)
    }

    @Test fun theNativeArrayContextPairIsNotAnObjectAndKey() {
        untouched(group("$longObject && $longArray", "$longArray || $longArray")
            .replace("$signature)", "$signature, ICondition.IContext context)")
            .replace("entries, $empty", "entries, context"))
    }

    @Test fun neverAssumeAContextParameterIsTheNativeEmptySingleton() {
        held(source.replaceFirst("$signature)", "$signature, ICondition.IContext state)")
            .replaceFirst(empty, "state"))
    }

    @Test fun aBareFirstCallMustNotChangeInitializationOrder() {
        held(source.replace("$longObject && ", ""))
    }

    @Test fun aLaterExplicitReadDoesNotWitnessAnEarlierOne() {
        held(source.replace("$longObject && $array", "$array && $longObject"))
    }

    @Test fun anotherExpressionCannotStandInForTheLeftCall() {
        held(source.replace("$longObject && ", "entries != null && "))
    }

    @Test fun noEvaluatingOrHoistingAComputedKey() {
        held(source.replace(obj, "CraftingHelper.processConditions(definition, key.trim())"))
    }

    @Test fun noChangingCallSitesThatCollectArgumentsWithEffects() {
        held(source.replace(array, "CraftingHelper.processConditions(definition.getAsJsonArray(key))"))
    }

    @Test fun noSpeculationAboutAdditionalDeclarations() {
        held(source.replace("class Rules {", "class Rules { private Rules() {}"))
    }

    @Test fun theHelperIsNotAnInheritedField() {
        held(source.replace("class Rules {", "class Rules extends Base {"))
    }

    @Test fun anAuthoredContextTypeInGeneratedSourcesKeepsBothMethods() {
        put("package net.minecraftforge.common.crafting.conditions; public interface ICondition {}",
            "src/generated/java/net/minecraftforge/common/crafting/conditions/ICondition.java")
        held(source)
    }

    @Test fun anAuthoredHelperInMainKeepsBothMethods() {
        put("package net.minecraftforge.common.crafting; public class CraftingHelper {}",
            "src/main/java/net/minecraftforge/common/crafting/CraftingHelper.java")
        held(source)
    }

    @Test fun anUnclosedCensusCannotProveStockImports() {
        put("package catalog; class Pending {", "src/generated/java/catalog/Pending.java")
        held(source)
    }

    @Test fun anUnqualifiedStringHasToBeTheNativeType() {
        put("package catalog; public class String {}", "src/main/java/catalog/String.java")
        held(source)
    }

    @Test fun aDifferentHelperIsNotOurRule() {
        untouched(source.replace("net.minecraftforge.common.crafting.CraftingHelper", "recipes.CraftingHelper"))
    }

    @Test fun privateAndOtherRoutesCannotOptInThroughTheOrdinarySelector() {
        val out = ProjectCopy.PortOutput()
        assertNull(ForgeRecipeConditionCalls.select(context(), out, claimed = true))
        assertNull(ForgeRecipeConditionCalls.select(context("forge@1.18.1"), out, claimed = false))
    }
}

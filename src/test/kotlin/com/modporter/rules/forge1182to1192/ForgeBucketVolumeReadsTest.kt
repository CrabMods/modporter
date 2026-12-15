package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Confidence
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeBucketVolumeReadsTest {
    @TempDir lateinit var project: Path
    private val path = "src/main/java/orchard/TankLimits.java"
    private val rule = "forge-native-bucket-volume-constant"
    private val source = """
        package orchard;

        import net.minecraftforge.fluids.FluidAttributes;

        public final class TankLimits {
            private static final int LIMIT = 4 * FluidAttributes.BUCKET_VOLUME;

            public static int capacity() {
                return LIMIT;
            }

            public static boolean canExtract(int stored, int requested) {
                return requested > 0 && stored >= FluidAttributes.BUCKET_VOLUME
                    && requested <= stored / FluidAttributes.BUCKET_VOLUME;
            }
        }
    """.trimIndent() + "\n"

    private val staticImport = source.replace("import net.minecraftforge.fluids.FluidAttributes;",
        "import static net.minecraftforge.fluids.FluidAttributes.BUCKET_VOLUME;")
        .replace(" * FluidAttributes.", " * ").replace(">= FluidAttributes.", ">= ")
        .replace("/ FluidAttributes.", "/ ")

    private fun context(version: String = "forge@1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate.parse(version), PlatformCoordinate.parse("forge@1.19.2")),
        allowExperimental = true
    )

    private fun stage() = requireNotNull(ForgeBucketVolumeReads.select(context(), ForwardOutput(), false))

    private fun put(text: String, name: String = path): Path {
        val file = project.resolve(name)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }

    private fun hold(text: String) {
        val file = put(text)
        val pass = stage()
        val result = pass.analyze(project)
        assertEquals(listOf("$path: unproved Forge bucket volume binding"), result.skipped)
        assertEquals(0, result.changeCount)
        assertEquals(0, result.errorCount)
        assertTrue(result.acceptedMatches.isEmpty())
        assertEquals(text, Files.readString(file))
        assertEquals(result, pass.apply(project))
        assertEquals(text, Files.readString(file))
    }

    private fun route(text: String, lines: List<Int>, after: String = text.replace("FluidAttributes", "FluidType")) {
        val file = put(text)
        val context = context()
        for (preview in listOf(true, false)) {
            val run = MigrationEngine.run(project, context, PipelineOptions(offline = true), dryRun = preview)
            assertEquals(0, run.totalSkipped)
            assertEquals(0, run.totalErrors)
            assertEquals(lines.size, run.totalChanges)
            val pass = run.passResults.single { rule in it.registeredRuleIds }
            assertEquals(lines, pass.changes.map { it.line })
            assertEquals(List(lines.size) { rule }, pass.acceptedMatches)
            assertTrue(pass.changes.all { it.ruleId == rule && it.confidence == Confidence.HIGH &&
                it.before == "FluidAttributes" && it.after == "FluidType" })
            assertEquals(if (preview) text else after, Files.readString(file))
        }
        val repeated = MigrationEngine.run(project, context, PipelineOptions(offline = true), dryRun = true)
        assertEquals(0, repeated.totalChanges)
        assertEquals(0, repeated.totalSkipped)
        assertEquals(0, repeated.totalErrors)
    }

    @Test fun capacityAndShortCircuitUseTheSameNativeConstant() = route(source, listOf(3, 6, 13, 14))

    @Test fun explicitStaticMemberUsesRequireOnlyOneImportEdit() = route(staticImport, listOf(3))

    @Test fun callsAndConditionsKeepTheirOriginalArgumentsAndEvaluation() {
        val text = source.replace("return LIMIT;", "return Math.min(LIMIT, FluidAttributes.BUCKET_VOLUME);")
            .replace("requested <= stored / FluidAttributes.BUCKET_VOLUME;",
                "requested <= (stored > LIMIT ? LIMIT : (FluidAttributes.BUCKET_VOLUME));")
        route(text, listOf(3, 6, 9, 13, 14))
    }

    @Test fun twoSitesOneLineAndCommentTextKeepTheirCoordinates() {
        val text = source.replace(" * FluidAttributes.BUCKET_VOLUME;",
            " * FluidAttributes.BUCKET_VOLUME\t+ FluidAttributes.BUCKET_VOLUME;")
            .replace("\n", "\r\n")
        val suffix = "// FluidAttributes.BUCKET_VOLUME\r\n"
        route(text + suffix, listOf(3, 6, 6, 13, 14), text.replace("FluidAttributes", "FluidType") + suffix)
    }

    @Test fun anEvaluatedReceiverDoesNotAuthorizeChangingAnyOtherRead() {
        hold(source.replace("capacity() {\n        return LIMIT;",
            "capacity(FluidAttributes active) {\n        return active.BUCKET_VOLUME;"))
        hold(source.replace("return LIMIT;", "return next().BUCKET_VOLUME;"))
    }

    @Test fun dynamicFluidApisAndNonValueUsesAreNotInThisContract() {
        for (body in listOf(
            "Object type = FluidAttributes.class;",
            "FluidAttributes local = null;",
            "Object builder = FluidAttributes.builder(null, null);",
            "int count = FluidAttributes.OTHER;",
            "FluidAttributes.BUCKET_VOLUME++;",
            "FluidAttributes.BUCKET_VOLUME = 1;",
        )) hold(source.replace("return LIMIT;", "$body return LIMIT;"))
    }

    @Test fun explicitImportsCannotRetargetExistingCode() {
        hold(source.replace("public final", "import other.FluidType;\npublic final"))
        hold(source.replace("public final", "import static other.Values.*;\npublic final"))
        hold(source.replace("public final", "import net.minecraftforge.fluids.FluidType;\npublic final"))
        hold(source.replace("return LIMIT;", "Object old = FluidType.class; return LIMIT;"))
    }

    @Test fun sourceAndDestinationQualifiersMustBothBeUnshadowed() {
        for (token in listOf("FluidAttributes", "FluidType", "BUCKET_VOLUME")) {
            hold(source.replace("int stored", "Object $token, int stored"))
            hold(source.replace("return LIMIT;", "Object $token = null; return LIMIT;"))
            hold(source.replace("TankLimits {", "TankLimits { static class $token {}"))
        }
    }

    @Test fun theStaticMemberMustBeTheOriginalBindingEverywhere() {
        for (change in listOf(
            "private static int BUCKET_VOLUME;",
            "private static class BUCKET_VOLUME {}",
            "static int size(int BUCKET_VOLUME) { return BUCKET_VOLUME; }",
            "static final int other = Foreign.BUCKET_VOLUME;",
        )) hold(staticImport.replace("TankLimits {", "TankLimits { $change"))
        hold(staticImport.replace("FluidAttributes.BUCKET_VOLUME;", "FluidAttributes.*;"))
    }

    @Test fun ambiguousOwnerAndUnwitnessedImportsAreHeld() {
        hold(source.replace("TankLimits {", "TankLimits extends Parent {"))
        hold(source.replace("TankLimits {", "TankLimits implements Size {"))
        hold(source.replace("FluidAttributes.BUCKET_VOLUME", "1000 /* BUCKET_VOLUME */"))
        hold(staticImport.replace("4 * BUCKET_VOLUME", "4 * Other.BUCKET_VOLUME"))
    }

    @Test fun aProjectOwnedSourceIsNotTheForgeConstant() {
        val text = "package net.minecraftforge.fluids; public class FluidAttributes { public static final int BUCKET_VOLUME = 250; }"
        val other = put(text, "src/main/java/net/minecraftforge/fluids/FluidAttributes.java")
        hold(source)
        assertEquals(text, Files.readString(other))
    }

    @Test fun aGeneratedTypeCannotTakeOwnershipOfTheNewConstant() {
        val text = "package net.minecraftforge.fluids; public class FluidType { public static final int BUCKET_VOLUME = 250; }"
        val other = put(text, "src/generated/java/net/minecraftforge/fluids/FluidType.java")
        hold(source)
        hold(staticImport)
        assertEquals(text, Files.readString(other))
    }

    @Test fun mixedOrBrokenProductionSourcesCannotCloseTheOwnerCensus() {
        put("package other; class Missing {", "src/generated/java/other/Missing.java")
        hold(source)
    }

    @Test fun productionLanguagesOutsideTheCensusAreNotIgnored() {
        put("package other\nclass Volume", "src/main/kotlin/other/Volume.kt")
        hold(source)
    }

    @Test fun anUnrelatedConstantAndTheNewOwnerAreNotCandidates() {
        for (text in listOf(source.replace("net.minecraftforge.fluids.", "other."),
            source.replace("FluidAttributes", "FluidType"))) {
            val file = put(text)
            val pass = stage()
            val preview = pass.analyze(project)
            assertEquals(preview, pass.apply(project))
            assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty() && preview.skipped.isEmpty())
            assertEquals(0, preview.errorCount)
            assertEquals(text, Files.readString(file))
        }
    }

    @Test fun claimedGraphsAndTheCommonRouteRemainSeparate() {
        val output = ForwardOutput()
        assertNull(ForgeBucketVolumeReads.select(context(), output, claimed = true))
        assertNull(ForgeBucketVolumeReads.select(context("forge@1.18.1"), output, claimed = false))
    }
}

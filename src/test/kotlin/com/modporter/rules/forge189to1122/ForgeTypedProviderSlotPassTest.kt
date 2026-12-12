package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedProviderSlotPassTest {
    @TempDir lateinit var temp: Path
    private val profile = ForgeTypedProviderSlot.profile
    private fun manifest(): Path {
        val manifest = System.getenv("MODPORTER_FORGE189_PROVIDER_SLOT_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return Path.of(requireNotNull(manifest))
    }
    private fun rule(path: Path = manifest()) = ForgeTypedPartialMathCohortPass(path, biomeNames = true, providerSlot = true)
    private fun java(root: Path, name: String, text: String): Path {
        val dir = Files.createDirectories(root.resolve("src/main/java"))
        return Files.writeString(dir.resolve("$name.java"), text)
    }

    @Test fun explicitSelectionReplacesOnlyInheritedLexicalRules() {
        val route = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
            listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL)
        val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
            allowExperimental = true)
        val provider = Forge189ToForge1122RulePackProvider()
        assertTrue(profile in provider.routeRuleInputProfiles)
        fun select(name: String) = provider.create(context, PipelineOptions(
            routeRuleInputs = temp.resolve("manifest"), validatedRouteRuleInputProfile = name))
        val previous = select(ForgeTypedBiomeNames.profile)
        val selected = select(profile)
        assertEquals(setOf(profile), selected.first().registeredRuleIds)
        assertEquals(setOf(ForgeTypedBiomeNames.profile), previous.first().registeredRuleIds)
        assertEquals(previous.drop(1).filterNot { it is ForgeWorldProviderDimensionPass }.map { it.name }, selected.drop(1).map { it.name })
        assertTrue(previous.any { it is ForgeWorldProviderDimensionPass })
        assertTrue(selected.none { it is ForgeWorldProviderDimensionPass })
        assertTrue(selected.none { it is ForgeMathHelperSignaturePass || it is ForgeBlocksStaticFieldPass ||
            it is ForgeItemsStaticFieldPass || it is ForgeEntityWorldFieldPass })
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
    }

    private fun source(expression: String = "w.provider.getDimensionId()") = """
        package fixture;
        import net.minecraft.world.World;
        import net.minecraft.world.WorldProvider;
        public class Sample {
            private World w;
            private WorldProvider p;
            public int getDimensionId() { return $expression; }
            public int qualified() { return this.w.provider.getDimensionId(); }
            public int field() { return p.getDimensionId(); }
            public int formal(WorldProvider arg) { return arg.getDimensionId(); }
            public int local(World arg) { World copy = arg; return copy.provider.getDimensionId(); }
            public int own(Sample sample) { return sample.getDimensionId(); }
        }
    """.trimIndent()

    @Test fun directSlotPreservesTheOriginalReceiverAndDoesNotEditAnAuthorMethod() {
        val original = source()
        val path = java(temp, "Sample", original)
        val pass = rule()
        val analysis = pass.analyze(temp)
        assertEquals(5, analysis.acceptedMatches.size, analysis.toString())
        assertEquals(original, Files.readString(path))
        val result = pass.apply(temp)
        assertEquals(5, result.acceptedMatches.size, result.toString())
        val target = Files.readString(path)
        val expected = listOf("this.w.provider", "w.provider", "p", "arg", "copy.provider")
        for (v in expected) {
            assertTrue("return " + ForgeTypedProviderSlot.replacement(v) + ";" in target, target)
        }
        assertTrue("return sample.getDimensionId();" in target)
        assertTrue("getDimension()" !in target)
        assertTrue(result.notes.any { "separate early mod" in it.toString() })
    }

    private fun refuse(index: Int, source: String) {
        val folder = temp.resolve("negative-$index")
        val path = java(folder, "Sample", source)
        val pass = rule()
        val result = pass.apply(folder)
        assertEquals(0, result.changeCount, result.toString())
        assertTrue(result.refusals.isNotEmpty() || result.errors.isNotEmpty(), result.toString())
        assertEquals(source, Files.readString(path))
    }

    @Test fun ambiguousOrEvaluatedReceiversBlockEverySite() {
        listOf(
            source("world().provider.getDimensionId()").replace("private World w;", "private World w; World world(){return w;}"),
            source("w.provider./*keep*/getDimensionId()"),
            source("w./*keep*/provider.getDimensionId()"),
            source("((WorldProvider)p).getDimensionId()"),
            source("((java.util.function.IntSupplier) p::getDimensionId).getAsInt()"),
            source("((java.util.function.IntSupplier) () -> p.getDimensionId()).getAsInt()"),
            source().replace("private World w;", "public World w;"),
            source().replace("private WorldProvider p;", "private static WorldProvider p;")
        ).forEachIndexed(::refuse)
    }

    @Test fun sourceOverridesOrShadowedHelpersAreNotTreatedAsExternalEvidence() {
        listOf(
            source() + "\nclass Owner extends net.minecraft.world.WorldProviderSurface { public int getDimensionId(){return -1;} }",
            source().replace("public class Sample {", "public class Sample { static class com {}"),
            source().replace("package fixture;", "package com.modporter.impostor;"),
            source().replace("private World w;", "private World w; String link = \"modporter_provider_slot_1122\";")
        ).forEachIndexed(::refuse)
    }

    @Test fun missingOrSelfSelectedRuntimeCannotAuthorizeAnEdit() {
        val original = source()
        val path = java(temp, "Sample", original)
        val lines = Files.readAllLines(manifest())
        for ((i, input) in listOf(lines.take(12), lines.dropLast(1) + lines[2],
            lines.take(12) + listOf("other", lines.last())).withIndex()) {
            val manifest = Files.write(temp.resolve("wrong-$i.txt"), input)
            val result = rule(manifest).apply(temp)
            assertTrue(result.errors.isNotEmpty())
            assertEquals(0, result.changeCount)
            assertEquals(original, Files.readString(path))
        }
    }
}

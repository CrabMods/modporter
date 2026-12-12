package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedBiomeMembershipPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeTypedBiomeMembership.profile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_BIOME_MEMBERSHIP_INPUTS")
        val catalog = System.getenv("MODPORTER_FORGE189_DECORATION_CATALOG")
        assumeTrue(!manifest.isNullOrBlank() && !catalog.isNullOrBlank())
        return PipelineOptions(portCandidates = PortCandidateCatalog.load(Path.of(requireNotNull(catalog))),
            routeRuleInputs = Path.of(requireNotNull(manifest)), validatedRouteRuleInputProfile = profile)
    }
    private fun rule() = provider.create(context, options()).first()

    private val source = """
        package sample;
        import java.util.HashSet;
        import java.util.Set;
        import net.minecraft.world.biome.BiomeGenBase;
        import net.minecraftforge.common.BiomeDictionary;
        public class Filter {
            private Set<BiomeDictionary.Type> accepted = new HashSet<BiomeDictionary.Type>();
            public void configure(String[] labels) { accepted = read(labels); }
            private Set<BiomeDictionary.Type> read(String[] labels) {
                Set<BiomeDictionary.Type> out = new HashSet<BiomeDictionary.Type>();
                for (String label : labels) out.add(BiomeDictionary.Type.valueOf(label));
                return out;
            }
            public boolean test(BiomeGenBase biome, BiomeGenBase edge) {
                BiomeDictionary.Type[] actual = BiomeDictionary.getTypesForBiome(biome);
                if (biome.biomeID != edge.biomeID) return false;
                if ("river".equals(biome.biomeName.toLowerCase())) return true;
                if (accepted.isEmpty()) return false;
                for (BiomeDictionary.Type t : actual) if (accepted.contains(t)) return true;
                return false;
            }
        }
    """.trimIndent()

    private val caller = """
        package sample;
        import net.minecraft.world.biome.BiomeGenBase;
        final class Query {
            static boolean use(Filter f, BiomeGenBase first, BiomeGenBase second) {
                return f.test(first, second);
            }
        }
    """.trimIndent()

    private fun write(dir: Path, text: String, name: String = "Filter") =
        Files.writeString(Files.createDirectories(dir.resolve("src/main/java/sample")).resolve("$name.java"), text)

    @Test fun optInWithAllDeploymentRolesOnly() {
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
        assertFailsWith<IllegalArgumentException> {
            provider.create(context, PipelineOptions(routeRuleInputs = temp, validatedRouteRuleInputProfile = profile))
        }
        val passes = provider.create(context, options())
        assertEquals(setOf(profile), passes.first().registeredRuleIds)
        assertTrue(passes.any { it.name == ForgeWorldGeneratorSignaturePass().name })
        assertTrue(passes.any { it.name == ForgeMaterialStaticFieldPass().name })
    }

    @Test fun privateSetMembershipAndConsumerSignaturesRebindTogether() {
        val f = write(temp, source)
        val q = write(temp, caller, "Query")
        val pass = rule()
        val before = pass.analyze(temp)
        assertEquals(List(18) { profile }, before.acceptedMatches, before.toString())
        assertEquals(source, Files.readString(f))
        assertEquals(caller, Files.readString(q))
        val done = pass.apply(temp)
        assertEquals(before.acceptedMatches, done.acceptedMatches, done.toString())
        assertTrue(done.errors.isEmpty() && done.refusals.isEmpty() && done.fallbacks.isEmpty())
        val lines = Files.readAllLines(requireNotNull(options().routeRuleInputs))
        val pins = Forge189BiomeRegistryInputs.read(lines.subList(26, 30)).pins
        val prefix = ForgeTypedBiomeMembership.helper
        val token = ForgeTypedBiomeMembership.token
        val abi = ForgeTypedBiomeMembership.abi
        val expected = source.replace("BiomeGenBase", "Biome")
            .replace("BiomeDictionary.Type.valueOf(label)", "$prefix.parse(\"$abi\", label)")
            .replace("BiomeDictionary.Type", token)
            .replace("BiomeDictionary.getTypesForBiome(biome)", "$prefix.types(\"$abi\", \"$pins\", biome)")
            .replace("biome.biomeID", "$prefix.id(\"$abi\", biome)")
            .replace("edge.biomeID", "$prefix.id(\"$abi\", edge)")
            .replace("biome.biomeName", "$prefix.name(\"$abi\", biome)")
        assertEquals(expected, Files.readString(f))
        assertEquals(caller.replace("BiomeGenBase", "Biome"), Files.readString(q))
        for (bad in listOf("getType(", "getBiomeName(", "getClass(", "java.lang.reflect"))
            assertFalse(bad in expected)
        assertTrue(done.notes.any { pins in it.toString() })
    }

    @Test fun neitherOpenTokensNorOverloadsCanLeakThroughTheProfile() {
        val controls = listOf(
            source.replace("private Set", "public Set"),
            source.replace("accepted.isEmpty()", "accepted.iterator().hasNext()"),
            source.replace("Type.valueOf(label)", "Type.valueOf(label.toUpperCase())"),
            source.replace("return out;", "Object leaked = out; return out;"),
            source.replace("if (accepted.isEmpty())", "actual[0] = null; if (accepted.isEmpty())"),
            source.replace("if (accepted.isEmpty())", "Object leaked = actual; if (accepted.isEmpty())"),
            source.replace("edge.biomeID", "1"),
            source.replace("biome.biomeName.toLowerCase()", "biome.biomeName"),
            source.replace("public boolean test", "public boolean test(String a) { return true; } public boolean test"),
            source + "\nclass Other extends Filter {}",
            source.replace("return out;", "BiomeDictionary.registerBiomeType(BiomeGenBase.ocean, BiomeDictionary.Type.HOT); return out;")
        )
        val chain = provider.create(context, options())
        for ((index, body) in controls.withIndex()) {
            val root = Files.createDirectory(temp.resolve("case$index"))
            val file = write(root, body)
            val extra = write(root, "package sample; import net.minecraft.block.material.Material;\n" +
                "class OtherRead { Material m = Material.rock; }", "OtherRead")
            val original = Files.readString(extra)
            val result = chain.first().apply(root)
            assertTrue(result.refusals.isNotEmpty() && result.acceptedMatches.isEmpty(), "$index: $result")
            for (pass in chain.drop(1)) assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(body, Files.readString(file))
            assertEquals(original, Files.readString(extra))
        }
    }

    @Test fun orderingRegistrationAndLabelIdentityAreNotGuessed() {
        val paths = Files.readAllLines(requireNotNull(options().routeRuleInputs)).subList(26, 30)
        val text = Files.readString(Path.of(paths.last()))
        for ((i, sample) in listOf(
            text.replace("\tOcean\t", "\tocean\t"),
            text.replace("\tHOT\tDRY\tSANDY\n", "\tDRY\tHOT\tSANDY\n"),
            text.replace("\tHOT\tDRY\tSANDY\n", "\tHOT\tHOT\tSANDY\n"),
            text.replace("\tHOT\tDRY\tSANDY\n", "\tHOT\tVOID\tSANDY\n"),
            text + "127\tThe Void\tEND\n", text.dropLast(1)
        ).withIndex()) {
            assertTrue(sample != text)
            val changed = Files.writeString(temp.resolve("$i.tsv"), sample)
            assertFailsWith<IllegalArgumentException> {
                Forge189BiomeRegistryInputs.read(paths.take(3) + changed.toString())
            }
        }
        assertFailsWith<IllegalArgumentException> { Forge189BiomeRegistryInputs.read(paths.reversed()) }
    }

    @Test fun missingAndMixedRuntimeInputsNeverAdmitAnUnrelatedRewrite() {
        val options = options()
        val lines = Files.readAllLines(requireNotNull(options.routeRuleInputs))
        for ((i, sample) in listOf(lines.dropLast(1), lines.toMutableList().apply { this[24] = this[17] },
            lines.toMutableList().apply { this[23] = ForgeTypedStateViews.module },
            lines.toMutableList().apply { this[29] = this[26] }).withIndex()) {
            val root = Files.createDirectory(temp.resolve("tree$i"))
            val original = write(root, source)
            val manifest = Files.write(temp.resolve("input$i"), sample)
            val out = provider.create(context, options.copy(routeRuleInputs = manifest)).first().apply(root)
            assertTrue(out.errors.isNotEmpty() || out.refusals.isNotEmpty())
            assertTrue(out.acceptedMatches.isEmpty() && out.changes.isEmpty())
            assertEquals(source, Files.readString(original))
        }
    }
}

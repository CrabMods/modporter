package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedBlockLabelsPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeTypedBlockLabels.profile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_BLOCK_LABEL_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return PipelineOptions(routeRuleInputs = Path.of(requireNotNull(manifest)),
            validatedRouteRuleInputProfile = profile)
    }
    private val source = """
        package sample;
        import net.minecraft.block.Block;
        import net.minecraftforge.fml.common.registry.LanguageRegistry;
        public class Label {
            public static void put(Block tag, String title) {
                LanguageRegistry.addName(tag, title);
            }
        }
    """.trimIndent()
    private val operation = "LanguageRegistry.addName(tag, title);"
    private val rewritten = """NativeLabels.addName("forge1122-native-language-labels/1", tag, title);"""
    private fun write(root: Path, text: String) =
        Files.writeString(Files.createDirectories(root.resolve("src/main/java/sample")).resolve("Label.java"), text)

    @Test fun standaloneAndGameplayAreBothOptIn() {
        for (selector in listOf(profile, ForgeTypedBlockLabels.gameplay)) {
            assertTrue(selector in provider.routeRuleInputProfiles)
            assertTrue(provider.create(context, PipelineOptions()).none { selector in it.registeredRuleIds })
        }
        assertEquals(setOf(profile), provider.create(context, options()).single().registeredRuleIds)
    }

    @Test fun directOperandsPreserveTheirBindingsAndDefaultLabelOrder() {
        val body = source.replace(operation, operation + "\n        String other = title;\n        LanguageRegistry.addName(tag, other);")
        val f = write(temp, body)
        val pass = provider.create(context, options()).single()
        val scan = pass.analyze(temp)
        assertEquals(List(3) { profile }, scan.acceptedMatches, scan.toString())
        assertEquals(body, Files.readString(f))
        val run = pass.apply(temp)
        assertEquals(scan.acceptedMatches, run.acceptedMatches)
        assertEquals(body.replace("net.minecraftforge.fml.common.registry.LanguageRegistry", ForgeTypedBlockLabels.helper)
            .replace(operation, rewritten).replace("LanguageRegistry.addName(tag, other);", rewritten.replace("title", "other")),
            Files.readString(f))
        assertTrue(pass.apply(temp).changes.isEmpty())
    }

    @Test fun retainedArgumentTriviaAndLineBreaks() {
        val body = source.replace(operation, "LanguageRegistry.addName( /* owner | */ tag,\n                /* author */ title);")
        val f = write(temp, body)
        val out = provider.create(context, options()).single().apply(temp)
        assertEquals(List(2) { profile }, out.acceptedMatches, out.toString())
        assertEquals(body.replace("net.minecraftforge.fml.common.registry.LanguageRegistry", ForgeTypedBlockLabels.helper)
            .replace("LanguageRegistry.addName(", "NativeLabels.addName(\"forge1122-native-language-labels/1\", "),
            Files.readString(f))
    }

    @Test fun otherReceiversOverloadsAndEscapesDoNotPartiallyWrite() {
        val cases = listOf(
            source.replace(operation, "LanguageRegistry.addName((Object) tag, title);"),
            source.replace("Block tag", "net.minecraft.item.Item tag"),
            source.replace("Block tag", "Object tag"),
            source.replace(operation, "LanguageRegistry.addName(tag, title.trim());"),
            source.replace(operation, "LanguageRegistry.instance().addName(tag, title);"),
            source.replace(operation, operation + " LanguageRegistry.instance().getStringLocalization(title);"),
            source.replace(operation, operation + " Class<?> other = LanguageRegistry.class;"),
            source.replace(operation, operation + " java.util.function.BiConsumer<Block, String> f = LanguageRegistry::addName;"),
            source.replace("import net.minecraftforge", "import static net.minecraftforge")
                .replace(".LanguageRegistry;", ".LanguageRegistry.addName;").replace(operation, "addName(tag, title);"),
            source.replace(operation, "int NativeLabels = 1; " + operation),
            source.replace(operation, "LanguageRegistry.addName((Block)null, title);")
        )
        for ((i, text) in cases.withIndex()) {
            val root = Files.createDirectory(temp.resolve("test$i"))
            val f = write(root, text)
            val out = provider.create(context, options()).single().apply(root)
            assertTrue(out.refusals.isNotEmpty() || out.errors.isNotEmpty(), "$i $out")
            assertTrue(out.acceptedMatches.isEmpty() && out.changes.isEmpty())
            assertEquals(text, Files.readString(f))
        }
    }

    @Test fun manifestCannotSupplyACompetingRuntime() {
        val options = options()
        val rows = Files.readAllLines(requireNotNull(options.routeRuleInputs))
        assertEquals(14, rows.size)
        for ((i, lines) in listOf(rows.dropLast(1), rows + "extra", rows.toMutableList().apply { this[13] = this[2] },
            rows.toMutableList().apply { this[12] = ForgeTypedBiomeMembership.module }).withIndex()) {
            val root = Files.createDirectory(temp.resolve("test$i"))
            val f = write(root, source)
            val manifest = Files.write(temp.resolve("manifest$i"), lines)
            val out = provider.create(context, options.copy(routeRuleInputs = manifest)).single().apply(root)
            assertFalse(out.errors.isEmpty() && out.refusals.isEmpty())
            assertTrue(out.acceptedMatches.isEmpty() && out.changes.isEmpty())
            assertEquals(source, Files.readString(f))
        }
    }
}

package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612ExternalCreateInterop
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612NoModSpecificRulesTest {
    @TempDir
    lateinit var temp: Path

    private fun backendRoot(): Path {
        val cwd = Path.of("").toAbsolutePath().normalize()
        val candidate = cwd.resolve("backends/neoforge-1.21.1-to-neoforge-26.1.2")
        return if (Files.isDirectory(candidate)) candidate else cwd
    }

    private fun stripComments(source: String): String =
        source.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("(?m)^\\s*//.*$"), "")

    @Test
    fun `no benchmark target-mod rule or template files exist in 26_1_2 backend`() {
        val srcMain = backendRoot().resolve("src/main")
        val allowedNames = setOf(
            "Neo2612ExternalCreateInterop.kt",
            "LegacyGameRuleRecreateMixin.java.template"
        )
        val forbiddenFilePattern = Regex(
            "^(Neo2612(?:Create|Aether)|(?:Create|Aether).*\\.java\\.template$)"
        )
        val offenders = Files.walk(srcMain).use { stream ->
            stream.filter { it.isRegularFile() }
                .map { it.fileName.toString() }
                .filter { name -> name !in allowedNames && forbiddenFilePattern.containsMatchIn(name) }
                .toList()
        }
        assertTrue(
            offenders.isEmpty(),
            "Found mod-specific rule or template files in 26.1.2 backend: $offenders"
        )
    }

    @Test
    fun `api-surfaces schema and allowedFiles are valid`() {
        val root = backendRoot()
        val surfacesFile = root.resolve("src/main/resources/rules/neoforge1211to2612/api-surfaces.json")
        assertTrue(surfacesFile.isRegularFile(), "Missing api-surfaces.json at $surfacesFile")
        val entries = Json.parseToJsonElement(surfacesFile.readText()).jsonArray
        assertTrue(entries.isNotEmpty(), "api-surfaces.json must declare external library surfaces")

        val mainFiles = Files.walk(root.resolve("src/main")).use { stream ->
            stream.filter { it.isRegularFile() }.map { it.name }.toList().toSet()
        }
        val seenIds = mutableSetOf<String>()
        for (element in entries) {
            val obj = element.jsonObject
            val id = obj["id"]?.jsonPrimitive?.content.orEmpty()
            val type = obj["type"]?.jsonPrimitive?.content.orEmpty()
            val packages = obj["packagePrefixes"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            val coords = obj["coordinatePrefixes"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            val rationale = obj["rationale"]?.jsonPrimitive?.content.orEmpty()
            assertTrue(id.isNotBlank() && seenIds.add(id), "Duplicate or blank surface id: $id")
            assertTrue(type == "library-api", "Surface $id has unexpected type: $type")
            assertTrue(packages.isNotEmpty(), "Surface $id must declare packagePrefixes")
            assertTrue(coords.isNotEmpty(), "Surface $id must declare coordinatePrefixes")
            assertTrue(rationale.isNotBlank(), "Surface $id must include a rationale")
            val allowedFiles = obj["allowedFiles"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            for (allowed in allowedFiles) {
                assertTrue(allowed in mainFiles, "Surface $id references missing allowedFile: $allowed")
            }
        }
    }

    @Test
    fun `no benchmark target-mod packages or snapshot hashes leak into 26_1_2 rules`() {
        val root = backendRoot()
        val surfacesFile = root.resolve("src/main/resources/rules/neoforge1211to2612/api-surfaces.json")
        val createAllowedFiles = Json.parseToJsonElement(surfacesFile.readText()).jsonArray
            .firstOrNull { it.jsonObject["id"]?.jsonPrimitive?.content == "create-addon-api" }
            ?.jsonObject?.get("allowedFiles")?.jsonArray
            ?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet()

        val targetModPatterns = listOf(
            Regex("""com\.aetherteam\.aether"""),
            Regex("""twilightforest\."""),
            Regex("""cn\.mcmod\.sakura"""),
            Regex("""instantworldmirror"""),
            Regex("""showercore"""),
            Regex("""hotbath"""),
            Regex("""beyondtheveil"""),
            Regex("""starmeowcraft"""),
            Regex("""constructionwand"""),
            Regex("""com\.sk89q\.worldedit"""),
            Regex("""Neo2612CreateSourceSnapshot"""),
            Regex("""pinnedCreate"""),
            Regex("""create-strict-"""),
            Regex("""LegacyAetherDatagen""")
        )
        val createPkgPattern = Regex("""com\.simibubi\.create\.""")
        val srcMain = root.resolve("src/main")
        val textExtensions = setOf("kt", "java", "template", "json")
        val offenders = mutableListOf<String>()

        Files.walk(srcMain).use { stream ->
            stream.filter { it.isRegularFile() && it.extension in textExtensions }.forEach { path ->
                val rel = srcMain.relativize(path).invariantSeparatorsPathString
                val fileName = path.name
                if (fileName == "dependencies.json" || fileName == "api-surfaces.json") return@forEach
                val raw = path.readText()
                val scannable = if (fileName.endsWith(".kt") || fileName.endsWith(".java.template")) {
                    stripComments(raw)
                } else raw
                for (pattern in targetModPatterns) {
                    if (pattern.containsMatchIn(scannable)) {
                        offenders += "$rel matches ${pattern.pattern}"
                    }
                }
                if (fileName !in createAllowedFiles && createPkgPattern.containsMatchIn(scannable)) {
                    offenders += "$rel references com.simibubi.create outside api-surfaces.json allowedFiles"
                }
            }
        }
        assertTrue(
            offenders.isEmpty(),
            "Benchmark target-mod references leaked into 26.1.2 rule sources: $offenders"
        )
    }

    @Test
    fun `Neo2612ExternalCreateInterop skips project-declared types and rewrites external addon calls`() {
        val api = temp.resolve("api").createDirectories()
        fun putApi(rel: String, text: String) {
            val file = api.resolve(rel)
            file.parent.createDirectories()
            file.writeText(text.trimIndent())
        }
        putApi(
            "net/neoforged/neoforge/fluids/crafting/SizedFluidIngredient.java",
            """
            package net.neoforged.neoforge.fluids.crafting;
            public class SizedFluidIngredient {}
            """
        )
        putApi(
            "com/simibubi/create/foundation/fluid/FluidIngredient.java",
            """
            package com.simibubi.create.foundation.fluid;
            public class FluidIngredient {}
            """
        )
        putApi(
            "com/simibubi/create/content/processing/recipe/ProcessingRecipe.java",
            """
            package com.simibubi.create.content.processing.recipe;
            import java.util.List;
            import net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient;
            public class ProcessingRecipe {
                public List<SizedFluidIngredient> getFluidIngredients() { return List.of(); }
            }
            """
        )
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), ReflectionTypeSolver())
        val parser = JavaParser(
            ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
                .setSymbolResolver(JavaSymbolSolver(solver))
        )
        val source = """
            package com.example.addon;
            import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
            import net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient;
            public class AddonReader {
                void read(ProcessingRecipe recipe) {
                    for (SizedFluidIngredient ing : recipe.getFluidIngredients()) {}
                }
            }
        """.trimIndent()

        val externalUnit = parser.parse(source).result.orElseThrow()
        val externalActions = Neo2612ExternalCreateInterop.plan(externalUnit, solver, emptySet())
        assertTrue(externalActions.isNotEmpty(), "External Create library call must trigger addon interop plan")

        val declaredUnit = parser.parse(source).result.orElseThrow()
        val declaredActions = Neo2612ExternalCreateInterop.plan(
            declaredUnit,
            solver,
            setOf("com.simibubi.create.content.processing.recipe.ProcessingRecipe")
        )
        assertFalse(declaredActions.isNotEmpty(), "Project-declared Create type must bypass external addon interop")
    }
}

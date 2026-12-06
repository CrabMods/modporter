package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.neoforge.ResolvedSourceModule
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.*
import kotlin.test.*

/**
 * A consumer class extending a linked library's provider names the library's generated model-generator replicas
 * (library round 6B: Sakura's SakuraBlockStateProvider extends MMLib's AbstractBlockStateProvider).
 */
class Neo2612LinkedDatagenTypesTest {
    @TempDir lateinit var temp: Path
    private val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private val generators = "net/neoforged/neoforge/client/model/generators"
    private val libraryReplicas = "com.modporter.generated.lib.v2612.datagen"
    private val ownReplicas = "com.modporter.generated.example.v2612.datagen"

    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    /** The 1.21.1 model-generator API and the 1.21.1 view of the library provider. */
    private fun sources(): Path = temp.resolve("api").also { api ->
        if (api.exists()) return@also
        put(api, "$generators/ModelFile.java", "package net.neoforged.neoforge.client.model.generators; public abstract class ModelFile {}")
        put(api, "$generators/BlockModelBuilder.java", "package net.neoforged.neoforge.client.model.generators; public class BlockModelBuilder extends ModelFile {}")
        put(api, "$generators/ConfiguredModel.java", "package net.neoforged.neoforge.client.model.generators; public class ConfiguredModel { public ConfiguredModel(ModelFile model) {} }")
        put(api, "$generators/BlockStateProvider.java", """
            package net.neoforged.neoforge.client.model.generators;
            public abstract class BlockStateProvider {
                public BlockModelBuilder cube(String name) { return null; }
                public void simpleBlock(String block, ConfiguredModel... models) {}
            }
        """)
        put(api, "example/lib/AbstractStates.java", "package example.lib; public abstract class AbstractStates extends net.neoforged.neoforge.client.model.generators.BlockStateProvider {}")
    }

    /** The pinned 26.1.2 library jar: AbstractStates extends the library's own LegacyBlockStateProvider replica. */
    private fun catalog(replicas: List<String> = listOf("ModelFile", "BlockModelBuilder", "ConfiguredModel"),
                        prefixes: List<String> = listOf("example.lib.", "com.modporter.generated.lib.")): Pair<PortCandidateCatalog, Path> {
        val base = temp.resolve("catalog-${replicas.size}-${prefixes.size}").createDirectories()
        val jar = base.resolve("maven/org/example/lib-port/1.0/lib-port-1.0.jar").also { it.parent.createDirectories() }
        val pool = javassist.ClassPool(true)
        val provider = pool.makeClass("$libraryReplicas.LegacyBlockStateProvider")
        val classes = listOf(provider, pool.makeClass("example.lib.AbstractStates", provider)) + replicas.map { pool.makeClass("$libraryReplicas.$it") }
        ZipOutputStream(jar.outputStream()).use { zip ->
            for (type in classes) { zip.putNextEntry(ZipEntry(type.name.replace('.', '/') + ".class")); zip.write(type.toBytecode()); zip.closeEntry() }
        }
        val receipt = put(base, "receipt.json", "{}")
        fun sha(file: Path) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        val file = put(base, "ports.json", """
            {"schemaVersion":1,"candidates":[{"sourceModule":"example:lib","targetPlatform":"neoforge@26.1.2","coordinate":"org.example:lib-port:1.0",
             "repository":"maven","sha256":"${sha(jar)}","upstreamUrl":"https://example.invalid/lib","sourceRevision":"${"a".repeat(40)}",
             "license":"MIT","packagePrefixes":[${prefixes.joinToString { "\"$it\"" }}],"validationReceipt":"receipt.json","validationReceiptSha256":"${sha(receipt)}"}]}
        """)
        return PortCandidateCatalog.load(file) to jar
    }

    private val states = """
        package example;
        import example.lib.AbstractStates;
        import net.neoforged.neoforge.client.model.generators.ConfiguredModel;
        import net.neoforged.neoforge.client.model.generators.ModelFile;
        public class States extends AbstractStates {
            void register() {
                ModelFile model = cube("flower");
                simpleBlock("flower", new ConfiguredModel(model));
            }
        }
    """
    private val ownModels = """
        package example;
        import net.neoforged.neoforge.client.model.generators.ModelFile;
        public class OwnModels { ModelFile file; }
    """

    private fun consumer(name: String, files: Map<String, String>): Path = temp.resolve(name).createDirectories().also { root ->
        put(root, "gradle.properties", "mod_id=example\n")
        files.forEach { (file, code) -> put(root, "src/main/java/example/$file", code) }
    }

    private fun port(root: Path, catalog: Pair<PortCandidateCatalog, Path> = catalog()): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(sources(), config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val (pins, jar) = catalog
        val linked = Neo2612LinkedClientContracts(pins, PlatformCoordinate("neoforge", "26.1.2")) {
            listOf(ResolvedSourceModule("example", "lib", "1.0", jar, "compileClasspath"))
        }
        return Neo2612ApiTypesPass(context, { config }, { solver }, Neo2612ItemVisuals(), linked = linked).apply(root)
    }

    private fun snapshot(root: Path) = Files.walk(root).use { it.filter { p -> p.isRegularFile() }.toList().associate { p -> root.relativize(p).toString() to p.readText() } }

    @Test fun `a class extending a linked library provider names the library's model-generator replicas`() {
        val root = consumer("consumer", mapOf("States.java" to states, "OwnModels.java" to ownModels))
        val result = port(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val java = root.resolve("src/main/java")
        val linked = java.resolve("example/States.java").readText()
        assertTrue(linked.contains("import $libraryReplicas.ModelFile;") && linked.contains("import $libraryReplicas.ConfiguredModel;"), linked)
        assertFalse(linked.contains(ownReplicas) || linked.contains("client.model.generators"), linked)
        // A unit that inherits nothing from the library keeps this project's own replicas, which are still generated for it.
        val own = java.resolve("example/OwnModels.java").readText()
        assertTrue(own.contains("import $ownReplicas.ModelFile;"), own)
        assertTrue(java.resolve("${ownReplicas.replace('.', '/')}/ModelFile.java").isRegularFile())
    }

    @Test fun `a project whose model-generator units all inherit the library generates no replicas of its own`() {
        val root = consumer("linked-only", mapOf("States.java" to states))
        val result = port(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(root.resolve("src/main/java/example/States.java").readText().contains("import $libraryReplicas.ModelFile;"))
        assertFalse(root.resolve("src/main/java/${ownReplicas.replace('.', '/')}").exists())
        // The linked builder may emit cutout material requests under the consumer's namespace even
        // when this input has no cached model JSON. Its runtime belongs to the consumer, not the library.
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model/LegacyCutoutSprites.java").isRegularFile())
        assertTrue(root.resolve("src/main/resources/assets/example/modporter/cutout-contract.json").isRegularFile())
    }

    @Test fun `a replica the library jar does not ship or a replica outside every pinned candidate fails closed`() {
        for ((name, pins, expected) in listOf(
            Triple("missing", catalog(replicas = listOf("ModelFile", "BlockModelBuilder")), "ships no generated $libraryReplicas.ConfiguredModel"),
            Triple("unpinned", catalog(prefixes = listOf("example.lib.")), "no pinned port candidate's package prefixes cover"))) {
            val root = consumer("refused-$name", mapOf("States.java" to states))
            val before = snapshot(root)
            val result = port(root, pins)
            assertTrue(result.errors.any { expected in it }, "$name: " + result.errors.joinToString())
            assertEquals(before, snapshot(root), name)
        }
    }
}

package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612CompileInputs
import com.modporter.rules.neoforge1211to2612.Neo2612ProbeCompiler
import com.modporter.rules.neoforge1211to2612.Neo2612TargetCompileGate
import com.modporter.rules.neoforge1211to2612.Neo2612TargetCompileInputs
import com.modporter.rules.neoforge1211to2612.Neo2612TargetCompiler
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

/**
 * The target compile gate closes the hole where a port reports no gate while its compile fails: no rule checks that
 * every member the migrated code uses still exists in 26.1.2 with the used signature. The unit tests run on Java 17, so
 * the "26.1.2" API is a stub compiled for Java 17 and the probe runs on the test JDK; the real path (a Java 25 JDK
 * resolved from the migrated build's own toolchain) is proven on real ports.
 */
class Neo2612TargetCompileGateTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, content: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(content) }

    /** 1.21.1: static RecipeProvider helpers and the cooking serializer constants. */
    private fun api1211(): Path {
        val api = temp.resolve("api-1211")
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/minecraft/data/recipes/RecipeOutput.java", "package net.minecraft.data.recipes; public interface RecipeOutput {}")
        put(api, "net/minecraft/data/recipes/RecipeCategory.java", "package net.minecraft.data.recipes; public enum RecipeCategory { MISC, BUILDING_BLOCKS }")
        put(api, "net/minecraft/data/recipes/RecipeProvider.java", """
            package net.minecraft.data.recipes;
            import net.minecraft.world.level.ItemLike;
            public abstract class RecipeProvider {
                protected RecipeProvider() {}
                protected abstract void buildRecipes(RecipeOutput output);
                protected static void threeByThreePacker(RecipeOutput output, RecipeCategory category, ItemLike packed, ItemLike unpacked) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", """
            package net.minecraft.world.item.crafting;
            public interface RecipeSerializer<T> {
                RecipeSerializer<Object> SHAPED_RECIPE = null;
            }
        """.trimIndent())
        return api
    }

    /** 26.1.2: the helper became an instance method reading the provider's output; the constant is gone. */
    private fun classes2612(): Path {
        val api = temp.resolve("api-2612")
        val sources = listOf(
            put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}"),
            put(api, "net/minecraft/data/recipes/RecipeOutput.java", "package net.minecraft.data.recipes; public interface RecipeOutput {}"),
            put(api, "net/minecraft/data/recipes/RecipeCategory.java", "package net.minecraft.data.recipes; public enum RecipeCategory { MISC, BUILDING_BLOCKS }"),
            put(api, "net/minecraft/data/recipes/RecipeProvider.java", """
                package net.minecraft.data.recipes;
                import net.minecraft.world.level.ItemLike;
                public abstract class RecipeProvider {
                    protected final RecipeOutput output;
                    protected RecipeProvider() { this(null); }
                    protected RecipeProvider(RecipeOutput output) { this.output = output; }
                    protected abstract void buildRecipes();
                    protected void threeByThreePacker(RecipeCategory category, ItemLike packed, ItemLike unpacked) {}
                }
            """.trimIndent()),
            put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T> {}"))
        val classes = temp.resolve("api-2612-classes").createDirectories()
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, null, null, *(listOf("-d", classes.toString()) + sources.map { it.toString() }).toTypedArray()))
        return classes
    }

    private fun inputs(sources: List<Path>, classpath: List<Path>) = Neo2612CompileInputs(
        task = ":compileJava", sources = sources, classpath = classpath, sourcepath = null, release = Runtime.version().feature(),
        sourceCompatibility = null, targetCompatibility = null, encoding = "UTF-8", compilerArgs = listOf("-processorpath", "/nowhere", "-Xlint:none"),
        failOnError = true, javaHome = Path.of(System.getProperty("java.home")))

    private fun migrate(source: Path, api: Path): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `a port without rule gates whose migrated sources do not compile is gated with javac's errors`() {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\nminecraft_version=1.21.1\n")
        val recipes = put(source, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.data.recipes.*;
            import net.minecraft.world.level.ItemLike;
            public abstract class Recipes extends RecipeProvider {
                protected void pack(RecipeOutput output, ItemLike block, ItemLike ingot) {
                    threeByThreePacker(output, RecipeCategory.BUILDING_BLOCKS, block, ingot);
                }
            }
        """.trimIndent())
        val serializers = put(source, "src/main/java/example/Serializers.java", """
            package example;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public final class Serializers {
                public static Object smelting() {
                    return RecipeSerializer.SHAPED_RECIPE;
                }
            }
        """.trimIndent())
        // Before the gate: the rule passes accept both sources, so the port reports no gate.
        val migrated = migrate(source, api1211())
        assertTrue(migrated.errors.isEmpty() && migrated.skipped.isEmpty(), migrated.errors.joinToString())
        val sources = listOf(recipes, serializers)
        val classes = classes2612()
        val gate = Neo2612TargetCompileGate({ project -> assertEquals(source, project); inputs(sources, listOf(classes)) }, Neo2612ProbeCompiler)
        val result = gate.apply(source, listOf(migrated))
        assertEquals(2, result.errors.size, result.errors.joinToString("\n"))
        val packLine = recipes.readLines().indexOfFirst { "threeByThreePacker(" in it } + 1
        val constantLine = serializers.readLines().indexOfFirst { "SHAPED_RECIPE" in it } + 1
        assertTrue(result.errors.any { it.startsWith("src/main/java/example/Recipes.java:$packLine: error: method threeByThreePacker in class " +
            "net.minecraft.data.recipes.RecipeProvider cannot be applied to given types;") }, result.errors.joinToString("\n"))
        assertTrue(result.errors.any { it.startsWith("src/main/java/example/Serializers.java:$constantLine: error: cannot find symbol") &&
            "symbol:   variable SHAPED_RECIPE" in it }, result.errors.joinToString("\n"))
        val note = result.notes.single { it.section == Neo2612TargetCompileGate.SECTION && it.text.startsWith("javac ") }
        assertTrue("2 errors" in note.text && "-proc:none" in note.text, note.text)
        // The compile writes no class file anywhere in the project or the stage.
        Files.walk(source).use { paths -> assertTrue(paths.noneMatch { it.extension == "class" }) }
    }

    @Test fun `sources that compile pass with an explicit note and nothing written`() {
        val project = temp.resolve("clean").createDirectories()
        val file = put(project, "src/main/java/example/Fine.java", """
            package example;
            import net.minecraft.data.recipes.*;
            import net.minecraft.world.level.ItemLike;
            public abstract class Fine extends RecipeProvider {
                protected Fine(RecipeOutput output) { super(output); }
                protected void pack(ItemLike block, ItemLike ingot) { threeByThreePacker(RecipeCategory.BUILDING_BLOCKS, block, ingot); }
            }
        """.trimIndent())
        val result = Neo2612TargetCompileGate({ inputs(listOf(file), listOf(classes2612())) }, Neo2612ProbeCompiler).apply(project, emptyList())
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertTrue(result.notes.single().text.contains(": 0 errors"), result.notes.single().text)
        Files.walk(project).use { paths -> assertTrue(paths.noneMatch { it.extension == "class" }) }
    }

    @Test fun `a library's test mod compiles with its main sources, a mod's tests do not`() {
        val library = temp.resolve("library").createDirectories()
        put(library, "settings.gradle", "rootProject.name = 'shared'\n")
        put(library, "src/test/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"testmod\"\n")
        val main = put(library, "src/main/java/shared/Api.java", "package shared; public class Api { public static int value() { return 1; } }")
        val test = put(library, "src/test/java/shared/test/TestMod.java", "package shared.test; public class TestMod { int v = shared.Api.value(); String w = shared.Api.missing(); }")
        val withTests = inputs(listOf(main), emptyList()).copy(testTask = ":compileTestJava", testSources = listOf(test), testClasspath = emptyList())
        val result = Neo2612TargetCompileGate({ withTests }, Neo2612ProbeCompiler).apply(library, emptyList())
        assertEquals(1, result.errors.size, result.errors.joinToString("\n"))
        assertTrue(result.errors.single().startsWith("src/test/java/shared/test/TestMod.java:1: error: cannot find symbol"), result.errors.single())
        assertTrue(result.notes.any { ":compileTestJava (the library's test mod" in it.text }, result.notes.joinToString { it.text })
        // A mod (its own mod id) keeps the main compile only: its test source set is not what its gate runs.
        val mod = temp.resolve("mod").createDirectories()
        put(mod, "gradle.properties", "mod_id=example\n")
        put(mod, "src/test/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n")
        val modMain = put(mod, "src/main/java/example/Api.java", "package example; public class Api {}")
        val modTest = put(mod, "src/test/java/example/ApiTest.java", "package example; class ApiTest { Object o = Missing.x; }")
        val modResult = Neo2612TargetCompileGate({ inputs(listOf(modMain), emptyList()).copy(testTask = ":compileTestJava", testSources = listOf(modTest),
            testClasspath = emptyList()) }, Neo2612ProbeCompiler).apply(mod, emptyList())
        assertTrue(modResult.errors.isEmpty(), modResult.errors.joinToString("\n"))
    }

    @Test fun `earlier gates keep javac from running and the report says so`() {
        val never = Neo2612TargetCompiler { _, _, _ -> fail("javac must not run after earlier gates") }
        val gate = Neo2612TargetCompileGate({ fail("compile inputs must not resolve after earlier gates") }, never)
        val preceding = listOf(PassResult("a", emptyList(), errors = listOf("one", "two")), PassResult("b", emptyList(), skipped = listOf("three")))
        val result = gate.apply(temp, preceding)
        assertTrue(result.errors.isEmpty())
        assertEquals("compile gate not run: 3 gates", result.notes.single().text)
    }

    @Test fun `a pass that aborts the pipeline still leaves the compile gate's note`() {
        val project = temp.resolve("aborted").createDirectories()
        var later = false
        val failing = object : ProjectScopedPass {
            override val name = "failing"; override val order = 0
            override fun finishProject(projectDir: Path) = Unit
            override fun analyze(projectDir: Path) = PassResult(name, emptyList(), errors = listOf("fail closed"))
            override fun apply(projectDir: Path) = analyze(projectDir)
        }
        val next = object : ProjectScopedPass {
            override val name = "next"; override val order = 1
            override fun finishProject(projectDir: Path) = Unit
            override fun analyze(projectDir: Path) = PassResult(name, emptyList()).also { later = true }
            override fun apply(projectDir: Path) = analyze(projectDir)
        }
        val gate = Neo2612TargetCompileGate({ fail("compile inputs must not resolve after an abort") }, { _, _, _ -> fail("javac must not run after an abort") })
        val result = Pipeline(listOf(gate, next, failing)).run(project)
        assertFalse(later)
        assertEquals(listOf("failing", gate.name), result.passResults.map { it.passName })
        assertEquals(1, result.totalErrors)
        assertEquals("compile gate not run: 1 gates", result.passResults.last().notes.single().text)
    }

    @Test fun `unresolvable compile inputs or a failing compiler fail closed`() {
        val missing = Neo2612TargetCompileGate({ throw IllegalArgumentException("Resolving the 26.1.2 runtime closure needs Java 25; set MODPORTER_JAVA_25_HOME") },
            { _, _, _ -> fail("javac must not run without inputs") }).apply(temp, emptyList())
        assertEquals(listOf("compile gate could not run: Resolving the 26.1.2 runtime closure needs Java 25; set MODPORTER_JAVA_25_HOME"), missing.errors)
        val file = put(temp, "src/main/java/example/A.java", "package example; class A {}")
        val crashed = Neo2612TargetCompileGate({ inputs(listOf(file), emptyList()) }, { _, _, _ -> error("javac failed to run (exit 3)") }).apply(temp, emptyList())
        assertEquals(listOf("compile gate could not run: javac failed to run (exit 3)"), crashed.errors)
        val dry = Neo2612TargetCompileGate({ fail("a dry run resolves nothing") }, { _, _, _ -> fail("a dry run compiles nothing") }).analyze(temp, emptyList())
        assertTrue(dry.errors.isEmpty() && dry.notes.single().text.startsWith("compile gate not run"))
    }

    @Test fun `javac options follow the compile task and replace only outputs, processors and the error limit`() {
        val options = Neo2612TargetCompileGate.javacOptions(inputs(emptyList(), listOf(temp.resolve("a.jar"), temp.resolve("b.jar"))).copy(
            compilerArgs = listOf("-d", "out", "-processorpath", "lombok.jar", "-proc:only", "-Xlint:all", "-Werror", "-Xmaxerrs", "5", "-Akey=value")))
        assertEquals(listOf("--release", Runtime.version().feature().toString()), options.take(2))
        assertEquals(temp.resolve("a.jar").toString() + java.io.File.pathSeparator + temp.resolve("b.jar"), options[options.indexOf("-classpath") + 1])
        assertEquals("", options[options.indexOf("-sourcepath") + 1])
        assertTrue("-proc:none" in options && "-proc:only" !in options && "-d" !in options && "-processorpath" !in options, options.joinToString(" "))
        assertTrue(options.containsAll(listOf("-Xlint:all", "-Werror", "-Akey=value")), options.joinToString(" "))
        assertEquals(listOf("-Xmaxerrs", "1000000"), options.takeLast(2))
        assertEquals(1, options.count { it == "-Xmaxerrs" })
        val legacy = Neo2612TargetCompileGate.javacOptions(inputs(emptyList(), emptyList()).copy(release = null, sourceCompatibility = "21", targetCompatibility = "21"))
        assertEquals(listOf("-source", "21", "-target", "21"), legacy.take(4))
    }

    @Test fun `shared resources use the selected loader copy inputs and retain the original module`() {
        val root = temp.resolve("packaged").createDirectories()
        val loader = root.resolve("loader").createDirectories()
        val java = root.resolve("common/src/main/java").createDirectories()
        val tree = java.resolveSibling("resources").createDirectories()
        val json = """{"type":"minecraft:crafting_shaped","pattern":["ps"],"key":{"p":{"item":"minecraft:paper"},"s":{"tag":"minecraft:wooden_slabs"}},"result":{"id":"sample:test"}}"""
        val recipe = put(tree, "data/sample/recipe/sample.json", json)
        val ignored = put(root, "fabric/src/main/resources/data/sample/recipe/sample.json", json)
        val text = put(tree, "notes.txt", "Keep this file.")
        fun selected(vararg files: Path) = com.modporter.platforms.neoforge.sharedResourceRoots(root, listOf(java), files.toList())
        assertTrue(selected(ignored).isEmpty())
        assertFailsWith<IllegalArgumentException> { selected(recipe) }
        val roots = selected(recipe, text, ignored)
        assertEquals(listOf(tree), roots)
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"),
            PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val pass = com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass(context, sharedResources = { roots })
        val preview = pass.analyze(loader)
        assertTrue(preview.errors.isEmpty(), preview.errors.joinToString())
        assertEquals(json, recipe.readText())
        val result = pass.apply(loader)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(result.changes.any { it.file == recipe })
        assertContains(recipe.readText(), "\"#minecraft:wooden_slabs\"")
        assertFalse("\"item\"" in recipe.readText())
        assertEquals("Keep this file.", text.readText())
        assertEquals(json, ignored.readText())
        assertEquals(0, pass.apply(loader).changeCount)
    }

    @Test fun `only whole in-build Java trees from the selected compile task join migration`() {
        val root = temp.resolve("multi").createDirectories()
        val mod = root.resolve("loader").createDirectories()
        val main = mod.resolve("src/main/java").createDirectories()
        val shared = root.resolve("common/src/main/java").createDirectories()
        val other = root.resolve("sibling/src/main/java").createDirectories()
        other.resolve("Ignored.java").writeText("class Ignored {}")
        val first = shared.resolve("A.java").also { it.writeText("class A {}") }
        val second = shared.resolve("B.java").also { it.writeText("class B {}") }
        val external = temp.resolve("outside/src/main/java").createDirectories()
            .resolve("Foreign.java").also { it.writeText("class Foreign {}") }
        fun roots(vararg files: Path) = com.modporter.platforms.neoforge.sharedCompileRoots(root, mod, listOf(main), files.toList())
        assertEquals(listOf(shared), roots(second, first))
        assertEquals(emptyList(), roots())
        assertFailsWith<IllegalArgumentException> { roots(first) }
        assertFailsWith<IllegalArgumentException> { roots(external) }
    }

    @Test fun `compile inputs resolve from the build root for the mod module and only this run's record is accepted`() {
        val root = temp.resolve("worldedit").createDirectories()
        root.resolve("settings.gradle.kts").writeText("include(\"worldedit-core\", \"worldedit-forge\")\n")
        root.resolve("gradlew").writeText("#!/bin/sh\n"); root.resolve("gradlew.bat").writeText("@echo off\n")
        val module = root.resolve("worldedit-forge").createDirectories()
        val invocation = Neo2612TargetCompileInputs.invocation(module, temp.resolve("i.gradle"), temp.resolve("o.json"), "n1", temp.resolve("jdk"), offline = true)
        val command = invocation.command()
        assertEquals(root.toAbsolutePath().normalize(), invocation.directory().toPath())
        assertTrue(Neo2612TargetCompileInputs.TASK in command && command.none { it.endsWith(":" + Neo2612TargetCompileInputs.TASK) }, command.joinToString(" "))
        assertTrue("-Dmodporter.targetCompileProject=${module.toAbsolutePath().normalize()}" in command && "-Dmodporter.targetCompileNonce=n1" in command)
        val manifest = root.resolve(".modporter/source-sdk/classpath-current.json")
        manifest.parent.createDirectories()
        val javaRoot = module.resolve("src/main/java").toAbsolutePath().toString().replace('\\', '/')
        manifest.writeText("""{"project":":worldedit-forge","sourceRoots":["$javaRoot"]}""")
        val scoped = Neo2612TargetCompileInputs.invocation(module, temp.resolve("i.gradle"), temp.resolve("o.json"), "n2", temp.resolve("jdk"), true).command()
        assertTrue(":worldedit-forge:${Neo2612TargetCompileInputs.TASK}" in scoped && "--configure-on-demand" in scoped, scoped.toString())
        manifest.writeText("""{"project":":different","sourceRoots":["$javaRoot"]}""")
        val mismatch = Neo2612TargetCompileInputs.invocation(module, temp.resolve("i.gradle"), temp.resolve("o.json"), "n3", temp.resolve("jdk"), true).command()
        assertTrue(Neo2612TargetCompileInputs.TASK in mismatch && "--configure-on-demand" !in mismatch, mismatch.toString())
        val java = Path.of(System.getProperty("java.home"))
        fun record(dir: Path, nonce: String) = kotlinx.serialization.json.buildJsonObject {
            put("schema", kotlinx.serialization.json.JsonPrimitive(Neo2612TargetCompileInputs.SCHEMA)); put("nonce", kotlinx.serialization.json.JsonPrimitive(nonce))
            put("project", kotlinx.serialization.json.JsonPrimitive(":worldedit-forge")); put("projectDir", kotlinx.serialization.json.JsonPrimitive(dir.toString()))
            put("task", kotlinx.serialization.json.JsonPrimitive(":worldedit-forge:compileJava"))
            put("sources", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(module.resolve("src/main/java/A.java").toString()))))
            put("classpath", kotlinx.serialization.json.JsonArray(emptyList())); put("sourcepath", kotlinx.serialization.json.JsonNull)
            put("release", kotlinx.serialization.json.JsonPrimitive(25)); put("sourceCompatibility", kotlinx.serialization.json.JsonPrimitive("25"))
            put("targetCompatibility", kotlinx.serialization.json.JsonPrimitive("25")); put("encoding", kotlinx.serialization.json.JsonPrimitive("UTF-8"))
            put("compilerArgs", kotlinx.serialization.json.JsonArray(emptyList())); put("failOnError", kotlinx.serialization.json.JsonPrimitive(true))
            put("javaHome", kotlinx.serialization.json.JsonPrimitive(java.toString())); put("javaLanguageVersion", kotlinx.serialization.json.JsonPrimitive(25))
        }.toString()
        val parsed = Neo2612TargetCompileInputs.parse(record(module, "n1"), module, "n1")
        assertEquals(25, parsed.release); assertEquals(java, parsed.javaHome); assertEquals(":worldedit-forge:compileJava", parsed.task)
        assertTrue(assertFailsWith<IllegalArgumentException> { Neo2612TargetCompileInputs.parse(record(root, "n1"), module, "n1") }.message!!.contains("instead of the mod module"))
        assertTrue(assertFailsWith<IllegalArgumentException> { Neo2612TargetCompileInputs.parse(record(module, "stale"), module, "n1") }.message!!.contains("not this run's"))
        val script = requireNotNull(Neo2612TargetCompileGate::class.java.getResourceAsStream("/rules/neoforge1211to2612/target-compile-inputs.init.gradle")).use { it.readBytes().decodeToString() }
        assertTrue(script.contains("if (project.projectDir.canonicalFile != targetProject) return") && script.contains("dependsOn(compile.classpath)") &&
            script.contains("compile.javaCompiler.orNull") && script.contains("p.evaluationDependsOn(child.path)") &&
            script.contains("p != p.rootProject && !p.subprojects.isEmpty()") &&
            script.contains("p.subprojects.sort { it.path.count(':') }"), script)
        val runtimeScript = requireNotNull(Neo2612TargetCompileGate::class.java.getResourceAsStream("/rules/neoforge1211to2612/target-runtime-classpath.init.gradle")).use { it.readBytes().decodeToString() }
        assertTrue(runtimeScript.contains("p.evaluationDependsOn(child.path)") &&
            runtimeScript.contains("p != p.rootProject && !p.subprojects.isEmpty()") &&
            runtimeScript.contains("p.subprojects.sort { it.path.count(':') }"), runtimeScript)
    }
}

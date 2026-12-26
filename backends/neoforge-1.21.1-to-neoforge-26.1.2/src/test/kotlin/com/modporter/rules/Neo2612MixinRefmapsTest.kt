package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612MixinRefmaps
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.*
import kotlin.test.*

/**
 * A project mixin configuration's refmap declaration is removed only when the migrated build provably emits no map of
 * that name: no Mixin annotation processor, refmap argument, refmap-generating extension or file of that name.
 */
class Neo2612MixinRefmapsTest {
    @TempDir lateinit var temp: Path

    private fun context() = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)

    private val config = """
        {
            "required": true,
            "package": "com.example.mixin",
            "compatibilityLevel": "JAVA_17",
            "mixins": [
                "MixinExample"
            ],
            "injectors": {
                "defaultRequire": 1
            },
            "refmap": "example.mixins.refmap.json"
        }
    """.trimIndent() + "\n"

    /** A multi-project build whose mod module `example-neoforge` declares `example.mixins.json`. */
    private fun project(json: String = config): Path {
        val root = temp.resolve("build-root")
        root.resolve("settings.gradle.kts").also { it.parent.createDirectories() }.writeText("include(\"example-neoforge\")\n")
        val module = root.resolve("example-neoforge")
        module.resolve("src/main/resources/META-INF").createDirectories()
        module.resolve("gradle.properties").writeText("mod_id=example\n")
        module.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText("""
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"
            [[mods]]
            modId="example"
            version="1.0"
            [[mixins]]
            config="example.mixins.json"
        """.trimIndent() + "\n")
        module.resolve("src/main/resources/example.mixins.json").writeText(json)
        return module
    }

    private fun jar(name: String, vararg entries: Pair<String, String>): Path {
        val file = temp.resolve("processors/$name").also { it.parent.createDirectories() }
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((entry, content) in entries) { zip.putNextEntry(ZipEntry(entry)); zip.write(content.toByteArray()); zip.closeEntry() }
        }
        return file
    }

    private fun build(module: Path, processors: List<Path>? = listOf(jar("auto-value.jar",
            "META-INF/services/javax.annotation.processing.Processor" to "com.google.auto.value.processor.AutoValueProcessor\n")),
                      args: List<String> = listOf("-parameters"), extensions: List<String> = listOf("base", "java", "neoForge", "sourceSets")) =
        Neo2612MixinRefmaps.Build(module.parent, listOf(Neo2612MixinRefmaps.Project(":example-neoforge", module, extensions, listOf(
            Neo2612MixinRefmaps.SourceSet("main", listOf(module.resolve("src/main/resources")), ":example-neoforge:compileJava", processors, args),
            Neo2612MixinRefmaps.SourceSet("test", listOf(module.resolve("src/test/resources")), ":example-neoforge:compileTestJava", emptyList(), emptyList())))))

    private fun run(module: Path, build: Neo2612MixinRefmaps.Build, write: Boolean = true) = Neo2612ResourcesPass(context(), refmapBuild = { dir ->
        assertEquals(module, dir)
        build
    }).let { pass -> if (write) pass.apply(module) else pass.analyze(module) }

    private fun configText(module: Path) = module.resolve("src/main/resources/example.mixins.json").readText()

    @Test fun `a refmap the migrated build provably does not emit is no longer declared`() {
        val module = project()
        val result = run(module, build(module))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        // Only the member and its separating comma go; every other byte of the configuration stays.
        assertEquals(config.replace(",\n    \"refmap\": \"example.mixins.refmap.json\"", ""), configText(module))
        assertEquals("neo2612-mixin-refmap", result.changes.single { it.file.fileName.toString() == "example.mixins.json" }.ruleId)
        val note = result.notes.single { it.section == Neo2612MixinRefmaps.SECTION }
        assertTrue(note.text.contains("no longer declares refmap `example.mixins.refmap.json`") && note.text.contains(":example-neoforge"), note.text)
    }

    @Test fun `the Mixin annotation processor on a processor path keeps the declaration`() {
        val module = project()
        val processor = jar("mixin-processor.jar", "org/spongepowered/tools/obfuscation/MixinObfuscationProcessorInjection.class" to "")
        val result = run(module, build(module, processors = listOf(processor)))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(config, configText(module))
        val note = result.notes.single { it.section == Neo2612MixinRefmaps.SECTION }
        assertTrue(note.text.contains("keeps its refmap declaration") && note.text.contains("mixin-processor.jar"), note.text)
        // A processor registered only by its service file counts as well.
        val service = jar("mixin-service.jar", "META-INF/services/javax.annotation.processing.Processor" to
            "# Mixin\norg.spongepowered.tools.obfuscation.MixinObfuscationProcessorTargets\n")
        assertNotNull(Neo2612MixinRefmaps.generation(build(module, processors = listOf(service)), module, "example.mixins.refmap.json"))
    }

    @Test fun `refmap arguments, refmap extensions, classpath discovery and unreadable processors keep the declaration`() {
        val module = project()
        val refmap = "example.mixins.refmap.json"
        assertTrue(Neo2612MixinRefmaps.generation(build(module, args = listOf("-AoutRefMapFile=build/x.json")), module, refmap)!!.contains("-AoutRefMapFile"))
        assertTrue(Neo2612MixinRefmaps.generation(build(module, extensions = listOf("java", "mixin")), module, refmap)!!.contains("`mixin`"))
        assertTrue(Neo2612MixinRefmaps.generation(build(module, extensions = listOf("java", "loom")), module, refmap)!!.contains("`loom`"))
        assertTrue(Neo2612MixinRefmaps.generation(build(module, processors = null), module, refmap)!!.contains("compile classpath"))
        assertTrue(Neo2612MixinRefmaps.generation(build(module, processors = listOf(temp.resolve("missing.jar"))), module, refmap)!!.contains("does not exist"))
        // The resolved build must contain the mod module itself.
        assertTrue(Neo2612MixinRefmaps.generation(build(module), module.resolveSibling("other"), refmap)!!.contains("no Java project"))
        assertNull(Neo2612MixinRefmaps.generation(build(module), module, refmap))
    }

    @Test fun `a file of the refmap's name anywhere in the build tree keeps the declaration`() {
        val module = project()
        val core = module.resolveSibling("example-core").resolve("src/main/resources/example.mixins.refmap.json")
        core.parent.createDirectories(); core.writeText("{\"mappings\":{}}")
        val result = run(module, build(module))
        assertEquals(config, configText(module))
        assertTrue(result.notes.single { it.section == Neo2612MixinRefmaps.SECTION }.text.contains("example-core"), result.notes.joinToString())
        // Build outputs are not sources of the jar's resources.
        core.moveTo(module.resolve("build/resources/main/example.mixins.refmap.json").also { it.parent.createDirectories() })
        assertNull(Neo2612MixinRefmaps.generation(build(module), module, "example.mixins.refmap.json"))
        // A resource directory of a source set outside the tree counts.
        val outside = temp.resolve("shared-resources/example.mixins.refmap.json").also { it.parent.createDirectories() }
        outside.writeText("{}")
        val shared = build(module).let { it.copy(projects = it.projects.map { project ->
            project.copy(sourceSets = project.sourceSets + Neo2612MixinRefmaps.SourceSet("shared", listOf(outside.parent), ":example-neoforge:compileSharedJava", emptyList(), emptyList()))
        }) }
        assertTrue(Neo2612MixinRefmaps.generation(shared, module, "example.mixins.refmap.json")!!.contains("shared-resources"))
    }

    @Test fun `a configuration plugin keeps the declaration and the build is not resolved`() {
        val module = project(config.replace("\"required\": true,", "\"required\": true,\n    \"plugin\": \"com.example.mixin.Plugin\","))
        val before = configText(module)
        val result = Neo2612ResourcesPass(context(), refmapBuild = { fail("A configuration plugin needs no build resolution") }).apply(module)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(before, configText(module))
        assertTrue(result.notes.single { it.section == Neo2612MixinRefmaps.SECTION }.text.contains("com.example.mixin.Plugin"))
    }

    @Test fun `a plugin with a side effect free null refmap lookup uses the default mapper`() {
        val withPlugin = config.replace("\"required\": true,", "\"required\": true,\n    \"plugin\": \"com.example.mixin.Plugin\",")
        val module = project(withPlugin)
        val plugin = module.resolve("src/main/java/com/example/mixin/Plugin.java")
        plugin.parent.createDirectories()
        plugin.writeText("""
            package com.example.mixin;
            import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
            public class Plugin implements IMixinConfigPlugin {
                @Override public String getRefMapperConfig() { return null; }
            }
        """.trimIndent())
        val result = run(module, build(module))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(Neo2612MixinRefmaps.withoutRefmap(withPlugin), configText(module))
    }

    @Test fun `a configuration without the member is left alone, lenient syntax included`() {
        val lenient = "{\n    // sponge-mixin reads this through Gson\n    \"package\": \"com.example.mixin\",\n    \"mixins\": [\"MixinExample\",],\n}\n"
        val module = project(lenient)
        val result = Neo2612ResourcesPass(context(), refmapBuild = { fail("No refmap declaration needs no build resolution") }).apply(module)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(lenient, configText(module))
        assertTrue(result.notes.none { it.section == Neo2612MixinRefmaps.SECTION })
    }

    @Test fun `a dry run keeps the declaration since the migrated build exists only in a port output`() {
        val module = project()
        val result = run(module, build(module), write = false)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(result.changes.none { it.file.fileName.toString() == "example.mixins.json" })
        assertTrue(result.notes.single { it.section == Neo2612MixinRefmaps.SECTION }.text.contains("port output"))
    }

    @Test fun `the member is removed wherever it stands and only at the top level`() {
        assertEquals("{\n  \"package\": \"a\",\n  \"mixins\": []\n}", Neo2612MixinRefmaps.withoutRefmap("{\n  \"refmap\": \"r.json\",\n  \"package\": \"a\",\n  \"mixins\": []\n}"))
        assertEquals("{\n  \"package\": \"a\",\n  \"mixins\": []\n}", Neo2612MixinRefmaps.withoutRefmap("{\n  \"package\": \"a\",\n  \"refmap\": \"r.json\",\n  \"mixins\": []\n}"))
        assertEquals("{\"package\":\"a\"}", Neo2612MixinRefmaps.withoutRefmap("{\"package\":\"a\",\"refmap\":\"r.json\"}"))
        // A nested member of the same name stays; the top-level one goes.
        assertEquals("{\"injectors\":{\"refmap\":\"x\"}}", Neo2612MixinRefmaps.withoutRefmap("{\"injectors\":{\"refmap\":\"x\"},\"refmap\":\"r.json\"}"))
        assertEquals(listOf("a.mixins.json", "b.mixins.json"), Neo2612MixinRefmaps.declared(
            "[[mods]]\nconfig=\"not-a-mixin.json\"\n[[mixins]]\nconfig=\"a.mixins.json\"\n# config=\"c.json\"\n[[mixins]]\n    config = 'b.mixins.json'\n"))
        assertEquals(listOf("demo.mixins.json", "demo_forge.mixins.json"), Neo2612MixinRefmaps.declared(
            "[[mixins]]\nconfig = \"\${mod_id}.mixins.json\"\n[[mixins]]\nconfig = \"\${mod_id}_forge.mixins.json\"\n",
            mapOf("mod_id" to "demo")))
    }

    @Test fun `template mods toml mixin entries expand gradle properties and drop unemitted refmaps`() {
        val root = temp.resolve("template-root")
        root.resolve("settings.gradle.kts").also { it.parent.createDirectories() }.writeText("include(\"demo\")\n")
        val module = root.resolve("demo")
        module.resolve("src/main/templates/META-INF").createDirectories()
        module.resolve("src/main/resources").createDirectories()
        module.resolve("gradle.properties").writeText("mod_id=demo\n")
        module.resolve("src/main/templates/META-INF/neoforge.mods.toml").writeText("""
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"
            [[mods]]
            modId="${'$'}{mod_id}"
            version="1.0"
            [[mixins]]
            config="${'$'}{mod_id}.mixins.json"
        """.trimIndent() + "\n")
        module.resolve("src/main/resources/demo.mixins.json").writeText(config)
        val templateBuild = Neo2612MixinRefmaps.Build(root, listOf(Neo2612MixinRefmaps.Project(":demo", module, listOf("java", "neoForge"), listOf(
            Neo2612MixinRefmaps.SourceSet("main", listOf(module.resolve("src/main/resources")), ":demo:compileJava", emptyList(), emptyList())))))
        val result = run(module, templateBuild)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(Neo2612MixinRefmaps.withoutRefmap(config), module.resolve("src/main/resources/demo.mixins.json").readText())
    }

    @Test fun `the build facts written by the init script parse with explicit and absent processor paths`() {
        val build = Neo2612MixinRefmaps.parse("""
            {"schema":"modporter.mixin-refmap-build.v1","rootDir":"S:/w","projects":[{"path":":m","projectDir":"S:/w/m","extensions":["java"],
             "sourceSets":[{"name":"main","resources":["S:/w/m/src/main/resources"],"compileTask":":m:compileJava","annotationProcessorPath":[],"compilerArgs":["-parameters"]},
                           {"name":"test","resources":[],"compileTask":":m:compileTestJava","annotationProcessorPath":null,"compilerArgs":[]}]}]}
        """.trimIndent())
        assertEquals(":m", build.projects.single().path)
        assertEquals(emptyList(), build.projects.single().sourceSets[0].processorPath)
        assertNull(build.projects.single().sourceSets[1].processorPath)
        // The init script registers the resolving task on the root project only.
        val script = requireNotNull(Neo2612MixinRefmaps::class.java.getResourceAsStream("/rules/neoforge1211to2612/mixin-refmap-build.init.gradle")).use { it.readBytes().decodeToString() }
        assertTrue(script.contains("rootProject {") && script.contains("tasks.register('modporterMixinRefmapBuild')") && script.contains("modporter.mixin-refmap-build.v1"))
    }

    @Test fun `processed-mod json supplies expanded mixin configs when neoforge mods toml uses buildSrc placeholders`() {
        val root = temp.resolve("processed-mod-root")
        root.resolve("settings.gradle.kts").also { it.parent.createDirectories() }.writeText("include(\"common\", \"neoforge\", \"fabric\")\n")
        val neoforge = root.resolve("neoforge")
        neoforge.resolve("src/main/resources/META-INF").createDirectories()
        val templateToml = "modLoader=\"javafml\"\nloaderVersion=\"[4,)\"\n[[mods]]\nmodId=\"\${MOD_ID}\"\nversion=\"1.0\"\n[[mixins]]\nconfig=\"\${MOD_ID}.mixins.json\"\n[[mixins]]\nconfig=\"\${MOD_ID}.neoforge.mixins.json\"\n"
        val resultToml = templateToml.replace("\${MOD_ID}", "craft")
        neoforge.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText(templateToml)
        root.resolve(".modporter/source-sdk").createDirectories()
        root.resolve(".modporter/source-sdk/processed-mod.json").writeText(
            """{"module":${kotlinx.serialization.json.JsonPrimitive(neoforge.toString())},"template":${kotlinx.serialization.json.JsonPrimitive(templateToml)},"result":${kotlinx.serialization.json.JsonPrimitive(resultToml)}}"""
        )
        val commonRes = root.resolve("common/src/main/resources").also { it.createDirectories() }
        commonRes.resolve("craft.mixins.json").writeText(config.replace("example", "craft"))
        neoforge.resolve("src/main/resources/craft.neoforge.mixins.json").writeText(config.replace("example", "craft.neoforge"))

        val resolvedBuild = Neo2612MixinRefmaps.Build(root, listOf(
            Neo2612MixinRefmaps.Project(":neoforge", neoforge, listOf("java", "neoForge"), listOf(
                Neo2612MixinRefmaps.SourceSet("main", listOf(neoforge.resolve("src/main/resources"), commonRes), ":neoforge:compileJava", emptyList(), emptyList()))),
            Neo2612MixinRefmaps.Project(":common", root.resolve("common"), listOf("java"), listOf(
                Neo2612MixinRefmaps.SourceSet("main", listOf(commonRes), ":common:compileJava", emptyList(), emptyList())))
        ))
        val pass = Neo2612ResourcesPass(
            context(),
            refmapBuild = { resolvedBuild },
            sharedResources = { listOf(commonRes) }
        )
        val result = pass.apply(neoforge)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse("\"refmap\"" in commonRes.resolve("craft.mixins.json").readText())
        assertFalse("\"refmap\"" in neoforge.resolve("src/main/resources/craft.neoforge.mixins.json").readText())
    }

    @Test fun `scopedTask selects subproject configure-on-demand task when classpath-current json binds a multi-loader module`() {
        val root = temp.resolve("scoped-refmap-root")
        root.resolve("settings.gradle.kts").also { it.parent.createDirectories() }.writeText("include(\"neoforge\", \"fabric\")\n")
        val neoforge = root.resolve("neoforge").also { it.createDirectories() }
        assertEquals(listOf(":modporterMixinRefmapBuild"), Neo2612MixinRefmaps.scopedTask(root, neoforge))

        root.resolve(".modporter/source-sdk").createDirectories()
        val srcDir = neoforge.resolve("src/main/java").also { it.createDirectories() }
        root.resolve(".modporter/source-sdk/classpath-current.json").writeText(
            """{"project":":neoforge","sourceRoots":[${kotlinx.serialization.json.JsonPrimitive(srcDir.toString())}]}"""
        )
        assertEquals(
            listOf("--configure-on-demand", "--no-configuration-cache", ":neoforge:modporterMixinRefmapBuild"),
            Neo2612MixinRefmaps.scopedTask(root, neoforge)
        )
        assertEquals(listOf(":modporterMixinRefmapBuild"), Neo2612MixinRefmaps.scopedTask(root, root))
    }

    @Test fun `init script evaluates intermediate ancestor projects before binding cross-project dependsOn`() {
        val script = requireNotNull(Neo2612MixinRefmaps::class.java.getResourceAsStream("/rules/neoforge1211to2612/mixin-refmap-build.init.gradle")).use { it.readBytes().decodeToString() }
        val evalIdx = script.indexOf("project.evaluationDependsOn(ancestor.path)")
        val configureIdx = script.indexOf("factsTask.configure {")
        val depIdx = script.indexOf("dependsOn(depPaths.collect")
        assertTrue(evalIdx > 0, "Expected ancestor evaluationDependsOn guard in mixin-refmap-build.init.gradle")
        assertTrue(configureIdx > evalIdx, "Ancestor evaluation must run eagerly in afterEvaluate before factsTask.configure")
        assertTrue(depIdx > configureIdx, "Cross-project dependsOn must remain inside factsTask.configure after ancestor evaluation")
        assertTrue(script.contains("!ancestor.state.executed && ancestor != project"), "Guard must skip already-executed ancestors and self")
        assertTrue(script.contains("while (cursor != null && cursor != project.rootProject)"), "Guard must walk all intermediate ancestors below rootProject")
    }
}

package com.modporter.routes

import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.modporter.cli.*
import com.modporter.core.pipeline.*
import com.modporter.platforms.*
import com.modporter.registry.PipelineOptions
import com.modporter.registry.PipelineRegistry
import com.modporter.rules.RulePacks
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class VersionedMigrationTest {
    @TempDir lateinit var temp: Path
    private val forge = PlatformCoordinate.parse("forge@1.20.1")
    private val neo = PlatformCoordinate.parse("neoforge@1.21.1")
    private val next = PlatformCoordinate.parse("neoforge@26.1.2")

    private fun mod(name: String, loader: String = "forge"): Path {
        val root = temp.resolve(name)
        val source = root.resolve("src/main/java/example/Example.java")
        source.parent.createDirectories()
        val namespace = if (loader == "forge") "net.minecraftforge.common.MinecraftForge" else "net.neoforged.neoforge.common.NeoForge"
        val bus = if (loader == "forge") "MinecraftForge" else "NeoForge"
        source.writeText("package example; import $namespace; public class Example { void init() { $bus.EVENT_BUS.register(this); } }")
        return root
    }

    private fun snapshot(root: Path): Map<String, String> = Files.walk(root).use { files ->
        files.filter { it.isRegularFile() }.toList().associate { root.relativize(it).toString() to it.readText() }
    }

    @Test fun `engine refuses traversal before preview copying or apply`() {
        val root = mod("project")
        val alias = root.resolve("src/..")
        val before = snapshot(root)
        val direct = MigrationEngine.context(MigrationRoutes.planner.plan(forge, neo))
        val copied = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate.parse("forge@1.7.10"), PlatformCoordinate.parse("forge@1.8.9")
        ), allowExperimental = true)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        for (context in listOf(direct, copied)) {
            for (preview in listOf(true, false)) {
                val error = assertFailsWith<IllegalArgumentException> {
                    MigrationEngine.run(alias, context, options, dryRun = preview)
                }
                assertContains(error.message.orEmpty(), "Project root must not contain '..'")
                assertEquals(before, snapshot(root))
            }
        }
    }

    @Test fun `engine requires the registered SDK pair before preview or apply`() {
        val root = mod("project")
        val before = snapshot(root)
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate.parse("forge@1.7.10"), PlatformCoordinate.parse("forge@1.8.9")
        ), allowExperimental = true)
        for (preview in listOf(true, false)) {
            val error = assertFailsWith<IllegalArgumentException> {
                MigrationEngine.run(root, context, PipelineOptions(offline = true), dryRun = preview)
            }
            assertContains(error.message.orEmpty(), "${context.route.id} requires an SDK pair")
            assertEquals(before, snapshot(root))
        }
    }

    @Test fun `CLI rejects traversal before inspection and before creating output`() {
        val root = mod("project")
        val args = listOf("--from", "$forge", "--to", "$neo")
        val alias = root.resolve("src/..")
        val output = temp.resolve("output")
        assertFailsWith<UsageError> { AnalyzeCommand().parse(args + listOf("--src", "$alias")) }
        assertFailsWith<UsageError> {
            PortCommand().parse(args + listOf("--src", "$alias", "--out", "$output"))
        }
        assertFailsWith<UsageError> {
            PortCommand().parse(args + listOf("--src", "$root", "--out", root.resolve("../output").toString()))
        }
        assertFalse(output.exists())
    }

    @Test fun `ordinary port preview and analyze validate both reports before writing anything`() {
        val root = mod("project")
        val before = snapshot(root)
        val output = temp.resolve("output")
        val reports = temp.resolve("reports")
        val args = listOf("--src", "$root", "--from", "$forge", "--to", "$neo")
        fun reject(path: Path, reason: String) {
            for (option in listOf("--report", "--rule-report")) {
                val other = if (option == "--report") "--rule-report" else "--report"
                val inputs = args + listOf(other, reports.resolve("valid").toString(), option, "$path")
                val port = inputs + listOf("--out", "$output", "--offline", "--no-resolve-deps")
                for (error in listOf(
                    assertFailsWith<UsageError> { PortCommand().parse(port) },
                    assertFailsWith<UsageError> { PortCommand().parse(port + "--dry-run") },
                    assertFailsWith<UsageError> { AnalyzeCommand().parse(inputs) }
                )) {
                    assertContains(error.message.orEmpty(), reason)
                }
                assertFalse(output.exists())
                assertFalse(reports.exists())
                assertEquals(before, snapshot(root))
            }
        }
        reject(temp.resolve("missing/../report.md"), "must not contain '..'")
        assertFalse(temp.resolve("report.md").exists())
        if (temp.fileSystem.separator == "/") {
            val alias = Files.createSymbolicLink(temp.resolve("alias"), temp)
            reject(alias.resolve("nested/report.md"), "unlinked")
            assertFalse(temp.resolve("nested").exists())
            val existing = temp.resolve("existing").apply { writeText("original") }
            reject(Files.createSymbolicLink(temp.resolve("report-link"), existing), "unlinked")
            assertEquals("original", existing.readText())
        }
    }

    @Test fun `refused plans protect the selected module and retain its discovered Gradle root`() {
        val module = mod("build-root/loader", "neoforge")
        val root = module.parent
        val settings = root.resolve("settings.gradle")
        settings.writeText("include ':loader'\n")
        root.resolve("gradle.properties").writeText("minecraft_version=1.21.1\n")
        module.resolve("build.gradle").writeText("plugins { id 'net.neoforged.moddev' }")
        val inspection = ProjectInspector.inspectMigrationSource(module)
        assertEquals(root, inspection.root)
        assertEquals(neo, inspection.resolve())
        assertFailsWith<IllegalArgumentException> { inspection.resolve(forge) }

        val before = snapshot(root)
        fun plan(source: Path, target: Path) {
            MultiHopCommand().parse(listOf("--plan-json", "--src", "$source", "--from", "$forge",
                "--to", "$next", "--experimental", "--plan-out", "$target"))
        }
        for ((source, target) in listOf(
            module to settings,
            module to root.resolve("reports/plan.json"),
            module to module.resolve("build.gradle"),
            module.resolve("src/..") to module.resolve("reports/plan.json")
        )) {
            val error = assertFailsWith<UsageError> { plan(source, target) }
            assertContains(error.message.orEmpty(), "--plan-out must not be inside the source project")
            assertFalse(root.resolve("reports").exists())
            assertFalse(module.resolve("reports").exists())
            assertEquals(before, snapshot(root))
        }
        val outside = temp.resolve("plan.json")
        assertEquals(1, assertFailsWith<ProgramResult> { plan(module, outside) }.statusCode)
        val report = MultiHopComposer.prettyJson.decodeFromString(MultiHopPlanReport.serializer(), outside.readText())
        assertEquals(root.invariantSeparatorsPathString, report.sourceDir)
        assertTrue(report.refusals.any { it.code == MultiHopRefusalCode.SOURCE_INSPECTION_CONFLICT })
        assertEquals(before, snapshot(root))
    }

    @Test fun `linked Java evidence after parent discovery prevents all plan file writes`() {
        org.junit.jupiter.api.Assumptions.assumeTrue(temp.fileSystem.separator == "/")
        val module = mod("build-root/loader")
        val root = module.parent
        val settings = root.resolve("settings.gradle")
        settings.writeText("include ':loader'\n")
        module.resolve("build.gradle").writeText("plugins { id 'net.minecraftforge.gradle' }")
        assertEquals(root, ProjectInspector.inspectMigrationSource(module).root)

        val external = mod("external").resolve("src/main/java/example/Example.java")
        Files.createSymbolicLink(module.resolve("src/main/java/Linked.java"), external)
        assertEquals(module, GradleModLayout.modModule(root))
        val before = snapshot(temp)
        val outside = temp.resolve("reports/plan.json")
        for (target in listOf(settings, outside)) {
            val error = assertFailsWith<UsageError> {
                MultiHopCommand().parse(listOf("--plan-json", "--src", "$module", "--from", "$forge",
                    "--to", "$next", "--experimental", "--plan-out", "$target"))
            }
            assertContains(error.message.orEmpty(), "--plan-out requires a verified source project root")
            assertContains(error.message.orEmpty(), "Linked.java")
            assertEquals("include ':loader'\n", settings.readText())
            assertFalse(outside.parent.exists())
            assertEquals(before, snapshot(temp))
        }
    }

    @Test fun `inspection refuses every linked source prefix at the root and in subprojects`() {
        org.junit.jupiter.api.Assumptions.assumeTrue(temp.fileSystem.separator == "/")
        val external = mod("external")
        for (set in listOf("resources", "templates")) {
            external.resolve("src/main/$set/META-INF").createDirectories().resolve("mods.toml").writeText("modLoader='javafml'")
        }
        val prefixes = listOf("src", "src/main", "src/main/java", "src/main/resources",
            "src/main/resources/META-INF", "src/main/templates", "src/main/templates/META-INF")
        for ((index, prefix) in prefixes.withIndex()) {
            val root = temp.resolve("project-$index").createDirectories()
            val module = root.resolve("loader").createDirectories()
            root.resolve("settings.gradle").writeText("include ':loader'")
            module.resolve("build.gradle").writeText("plugins { id 'net.minecraftforge.gradle' }")
            val link = module.resolve(prefix)
            link.parent.createDirectories()
            Files.createSymbolicLink(link, external.resolve(prefix))
            if ("resources" in prefix || "templates" in prefix) module.resolve("src/main/java").createDirectories()
            for (dir in listOf(module, root)) {
                assertFailsWith<IllegalArgumentException>(prefix) { GradleModLayout.modModule(dir) }
                assertFailsWith<IllegalArgumentException>(prefix) { ProjectInspector.inspect(dir) }
            }
            assertFailsWith<IllegalArgumentException>(prefix) { ProjectInspector.inspectMigrationSource(module) }
            assertFailsWith<IllegalArgumentException>(prefix) { ProjectInspector.inspectCanonicalStageModule(module) }
            assertFailsWith<UsageError>(prefix) { InspectCommand().parse(listOf("--src", "$module")) }
        }
    }

    @Test fun `linked files cannot supply build Java or descriptor evidence`() {
        org.junit.jupiter.api.Assumptions.assumeTrue(temp.fileSystem.separator == "/")
        val external = mod("external")
        val build = external.resolve("build.gradle").apply { writeText("plugins { id 'net.minecraftforge.gradle' }") }
        val project = temp.resolve("project").createDirectories()
        Files.createSymbolicLink(project.resolve("build.gradle"), build)
        assertFailsWith<IllegalArgumentException> { GradleModLayout.modModule(project) }
        assertFailsWith<IllegalArgumentException> { ProjectInspector.inspectMigrationSource(project) }

        val source = mod("source")
        val java = "src/main/java/example/Example.java"
        Files.createSymbolicLink(source.resolve("src/main/java/Linked.java"), external.resolve(java))
        assertFailsWith<IllegalArgumentException> { ProjectInspector.inspect(source) }

        val library = mod("aggregate/library")
        library.resolve("build.gradle").writeText("""jar { manifest { attributes(
            "FMLModType": "LIBRARY"
        ) } }""")
        val metadata = library.resolve("src/main/templates/META-INF").createDirectories()
        Files.createSymbolicLink(metadata.resolve("mods.toml"), external.resolve("missing.toml"))
        assertFailsWith<IllegalArgumentException> { GradleModLayout.modModule(library.parent) }
        assertFailsWith<IllegalArgumentException> { ProjectInspector.inspect(library) }
    }

    @Test fun `standalone inspection rejects traversal and linked roots or module candidates`() {
        val root = temp.resolve("build-root").createDirectories()
        fun reject(path: Path) {
            assertFailsWith<IllegalArgumentException> { ProjectInspector.inspect(path) }
            assertFailsWith<UsageError> { InspectCommand().parse(listOf("--src", "$path")) }
        }
        reject(root.resolve("..").resolve(root.fileName))
        if (temp.fileSystem.separator == "/") {
            val external = mod("external")
            external.resolve("build.gradle").writeText("plugins { id 'net.minecraftforge.gradle' }")
            reject(Files.createSymbolicLink(temp.resolve("root-link"), external))
            Files.createSymbolicLink(root.resolve("group").createDirectories().resolve("module"), external)
            reject(root)
            assertFailsWith<IllegalArgumentException> { GradleModLayout.modModule(root) }

            val owner = mod("owner")
            owner.resolve("settings.gradle").writeText("include ':group:nested:module'")
            val nested = owner.resolve("group/nested").createDirectories()
            assertEquals(listOf(owner), ProjectInspector.inspect(owner).modules.map { it.directory })
            Files.createSymbolicLink(nested.resolve("module"), external)
            reject(owner)
        }
    }

    @Test fun `opt-in stage validates the original output spelling in CLI and engine`() {
        val source = mod("stage")
        source.resolve("gradle.properties").writeText("minecraft_version=1.12.2\n")
        val input = Files.createFile(temp.resolve("input.json"))
        val output = temp.resolve("absent/../stage-output")
        val stage = "legacy-lang-resource"
        val args = listOf("--from", "forge@1.12.2", "--to", "forge@1.16.5", "--experimental",
            "--src", "$source", "--stage", stage, "--stage-input", "$input", "--out", "$output")
        val error = assertFailsWith<UsageError> { PortCommand().parse(args) }
        assertContains(error.message.orEmpty(), "must not contain '..'")
        val ctx = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate.parse("forge@1.12.2"), PlatformCoordinate.parse("forge@1.16.5")
        ), allowExperimental = true)
        val request = com.modporter.rules.OptInPortStage(stage, input, output)
        assertFailsWith<IllegalArgumentException> { MigrationEngine.runOptInStage(source, ctx, request) }
        assertFalse(output.normalize().exists())
    }

    @Test fun `destinations distinguish file leaves from directory prefixes and use native path syntax`() {
        val file = Files.createFile(temp.resolve("receipt.json"))
        assertEquals(file, ProjectRoot.fileDestination(file))
        assertFailsWith<IllegalArgumentException> { ProjectRoot.destination(file) }
        assertFailsWith<IllegalArgumentException> { ProjectRoot.fileDestination(temp) }
        assertFailsWith<IllegalArgumentException> { ProjectRoot.fileDestination(file.resolve("child")) }
        if (temp.fileSystem.separator == "\\") {
            for (raw in listOf("C:project", "C:project\\receipt.json", "C:\\root/..\\project")) {
                assertFailsWith<IllegalArgumentException> { ProjectRoot.destination(Path.of(raw)) }
                assertFailsWith<IllegalArgumentException> { ProjectRoot.fileDestination(Path.of(raw)) }
            }
        } else {
            val native = temp.resolve("C:project\\..\\literal")
            assertEquals(native, ProjectRoot.destination(native))
            assertEquals(native, ProjectRoot.fileDestination(native))
        }
    }

    @Test fun `pipeline accepts dot segments and refuses traversal and non-directories`() {
        val pipeline = Pipeline(emptyList(), dryRun = true)
        val root = mod("project..name")
        assertEquals(0, pipeline.run(root.resolve(".")).totalErrors)
        for (bad in listOf(root.resolve("src/.."), root.resolve("missing"), root.resolve("src/main/java/example/Example.java"))) {
            assertFailsWith<IllegalArgumentException> { pipeline.run(bad) }
        }
    }

    @Test fun `engine rejects linked roots and linked ancestors before preview`() {
        val root = mod("project")
        val link = temp.resolve("link")
        org.junit.jupiter.api.Assumptions.assumeTrue(runCatching { Files.createSymbolicLink(link, root) }.isSuccess)
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(forge, neo))
        for (path in listOf(link, link.resolve("src"))) {
            assertFailsWith<IllegalArgumentException> {
                MigrationEngine.run(path, context, PipelineOptions(offline = true), dryRun = true)
            }
        }
    }

    @Test fun `calendar versions are exact IDs and aliases retain the old endpoints`() {
        assertNotEquals(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "1.21.11"))
        assertEquals("neoforge@26.1.2", next.toString())
        assertFailsWith<IllegalArgumentException> { PlatformCoordinate.parse("26.1.2") }
        assertFailsWith<IllegalArgumentException> { PlatformCoordinate.parse("forge@1.20.1@other") }
        val route = assertNotNull(MigrationRoutes.get("forge2neo"))
        assertEquals(forge, route.source)
        assertEquals(neo, route.target)
        assertEquals(route.id, PipelineRegistry.get("forge2neo")?.id)
    }

    @Test fun `planned and missing routes never become executable by graph search`() {
        val direct = MigrationRoutes.planner.plan(neo, next)
        assertEquals(RouteStatus.EXPERIMENTAL, direct.steps.single().status)
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(direct) }
        val chain = MigrationRoutes.planner.plan(forge, next)
        assertEquals(2, chain.steps.size)
        assertFailsWith<IllegalArgumentException> { chain.requireExecutable() }
        val reverseChain = MigrationRoutes.planner.plan(next, forge)
        assertEquals(2, reverseChain.steps.size)
        assertFailsWith<IllegalArgumentException> { reverseChain.requireExecutable() }
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(reverseChain) }
        assertFailsWith<IllegalArgumentException> {
            MigrationRoutes.planner.plan(next, PlatformCoordinate.parse("neoforge@99.99.99"))
        }
        assertFailsWith<IllegalArgumentException> { MigrationRoutes.planner.plan(neo, neo) }
    }

    @Test fun `strict world gates follow every route including new loaders and reverse edges`() {
        val requirements = listOf("modporter.dimension-visits.v1", "modporter.world-content.v1")
        for (route in MigrationRoutes.all) {
            assertEquals(requirements, route.requiredWorldGates)
            assertEquals(requirements, route.copy(from = route.to, to = route.from).requiredWorldGates)
        }
        val external = MigrationRoutes.all.first().copy(id = "custom-loader", from = "fabric@1.20.1",
            to = "fabric@1.21.1", validationProfile = "custom-native")
        assertEquals(requirements, external.requiredWorldGates)
    }

    @Test fun `planner prefers available paths and handles cycles without implying composition support`() {
        val base = assertNotNull(MigrationRoutes.get("forge2neo"))
        val second = base.copy(id = "second", from = neo.toString(), to = next.toString(), aliases = emptyList())
        val directPlanned = base.copy(id = "planned", to = next.toString(), status = RouteStatus.PLANNED, aliases = emptyList())
        val back = base.copy(id = "back", from = neo.toString(), to = forge.toString(), aliases = emptyList())
        val plan = RoutePlanner(listOf(directPlanned, base, back, second)).plan(forge, next)
        assertEquals(listOf(base.id, "second"), plan.steps.map { it.id })
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(plan) }
    }

    @Test fun `inspection requires exact version evidence and rejects explicit conflicts`() {
        val source = mod("inspect")
        assertFailsWith<IllegalArgumentException> { ProjectInspector.inspect(source).resolve() }
        source.resolve("gradle.properties").writeText("minecraft_version=1.20.1\n")
        assertEquals(forge, ProjectInspector.inspect(source).resolve())
        assertFailsWith<IllegalArgumentException> { ProjectInspector.inspect(source).resolve(neo) }
        assertFailsWith<IllegalArgumentException> { ProjectInspector.inspect(source).resolve(PlatformCoordinate("forge", "1.20.4")) }
    }

    @Test fun `the 1_20_1 NeoGradle forge coordinate uses the Forge migration route`() {
        val source = mod("legacy-neo-gradle")
        source.resolve("gradle.properties").writeText("mc_version=1.20.1\nneoforge_version=47.1.106\n")
        val build = source.resolve("build.gradle")
        build.writeText("""
            import net.minecraftforge.gradle.userdev.tasks.JarJar
            plugins { id 'net.neoforged.gradle' version '[6.0.13, 6.2)' }
            dependencies {
                minecraft "net.neoforged:forge:${'$'}{project.mc_version}-${'$'}{project.neoforge_version}"
            }
        """.trimIndent())
        val request = resolveMigrationRequest(source, forge.toString(), neo.toString(), null)
        assertEquals(forge, request.context.source.coordinate)
        assertEquals(neo, request.context.target.coordinate)

        build.writeText(build.readText().replace("net.neoforged:forge:", "net.neoforged:neoforge:"))
        assertFailsWith<IllegalArgumentException> { ProjectInspector.inspect(source).resolve(forge) }
    }

    @Test fun `comments and documentation cannot invent a source platform`() {
        val source = temp.resolve("comments").createDirectories()
        source.resolve("build.gradle").writeText("""
            // plugins { id 'net.neoforged.moddev' }
            /* minecraft_version = "26.1.2" */
            repositories { maven { url = 'https://example.org/repo' } }
        """.trimIndent())
        val java = source.resolve("src/main/java/Docs.java")
        java.parent.createDirectories()
        java.writeText("""
            class Docs {
                // import net.minecraftforge.common.MinecraftForge;
                String doc = "import net.neoforged.neoforge.common.NeoForge;";
            }
        """.trimIndent())
        val result = ProjectInspector.inspect(source)
        assertTrue(result.modules.single().loaders.isEmpty())
        assertTrue(result.modules.single().minecraftVersions.isEmpty())
    }

    @Test fun `author and generated neoforge inputs use build facts without requiring a tool marker`() {
        for (generated in listOf(false, true)) {
            val source = mod("neo-$generated", "neoforge")
            source.resolve("build.gradle").writeText("plugins { id 'net.neoforged.moddev' version '2.0.140' }")
            source.resolve("gradle.properties").writeText("minecraft_version=1.21.1\n")
            if (generated) source.resolve("src/main/java/example/Compat.java")
                .writeText("import net.minecraftforge.legacy.Shim; class Compat {}")
            assertEquals(neo, ProjectInspector.inspect(source).resolve())
        }
    }

    @Test fun `multiple loader modules must be selected explicitly by source directory`() {
        val root = temp.resolve("multi").createDirectories()
        val first = mod("multi/forge")
        val second = mod("multi/neoforge", "neoforge")
        first.resolve("gradle.properties").writeText("minecraft_version=1.20.1")
        second.resolve("gradle.properties").writeText("minecraft_version=1.21.1")
        assertFailsWith<IllegalArgumentException> { ProjectInspector.inspect(root).resolve(forge) }
        assertEquals(forge, ProjectInspector.inspect(first).resolve())
        assertEquals(neo, ProjectInspector.inspect(second).resolve())
    }

    @Test fun `a selected module keeps its wrapper when another loader descriptor is outside settings`() {
        val root = temp.resolve("inactive").createDirectories()
        val neoModule = mod("inactive/neoforge", "neoforge")
        val forgeModule = mod("inactive/forge")
        neoModule.resolve("build.gradle.kts").writeText("plugins { id(\"net.neoforged.moddev\") }")
        forgeModule.resolve("build.gradle.kts").writeText("plugins { id(\"net.minecraftforge.gradle\") }")
        for ((module, file) in listOf(neoModule to "neoforge.mods.toml", forgeModule to "mods.toml")) {
            val descriptor = module.resolve("src/main/resources/META-INF/$file")
            descriptor.parent.createDirectories()
            descriptor.writeText("modLoader=\"javafml\"\n")
        }
        val settings = root.resolve("settings.gradle.kts")
        settings.writeText("include(\"common\")\n//include(\"forge\")\ninclude(\"neoforge\")\n")
        assertEquals(neoModule, GradleModLayout.modModule(root))
        assertEquals(root, ProjectInspector.inspectMigrationSource(neoModule).root)
        assertEquals(forgeModule, ProjectInspector.inspectMigrationSource(forgeModule).root)
        assertFailsWith<IllegalArgumentException> { ProjectInspector.inspect(root).resolve() }
        settings.writeText("include(\"forge\", \"neoforge\")")
        assertEquals(root, GradleModLayout.modModule(root))
        settings.writeText("include(\"common\")")
        assertEquals(root, GradleModLayout.modModule(root))
    }

    @Test fun `selected NeoForge module keeps its Gradle root and ignores an unrelated loader in that root`() {
        val root = temp.resolve("multiloader").createDirectories()
        val module = mod("multiloader/minecraft/neoforge", "neoforge")
        module.resolve("build.gradle.kts").writeText("plugins { alias(libs.plugins.moddevgradle) }")
        val metadata = module.resolve("src/main/resources/META-INF/neoforge.mods.toml")
        metadata.parent.createDirectories()
        metadata.writeText("modLoader=\"javafml\"\n")
        val fabric = mod("multiloader/minecraft/fabric")
        fabric.resolve("build.gradle.kts").writeText("plugins { id(\"fabric-loom\") }")
        val common = mod("multiloader/minecraft/common", "neoforge")
        common.resolve("build.gradle.kts").writeText("plugins { id(\"net.neoforged.moddev\") }")
        root.resolve("build.gradle.kts").writeText("""
            plugins {
                id("net.neoforged.moddev") version "2.0.49-beta" apply(false)
                id 'fabric-loom' version '1.8-SNAPSHOT' apply false
            }
        """.trimIndent())
        root.resolve("settings.gradle.kts").writeText("""
            include(
                ":minecraft:neoforge",
                ":minecraft:fabric",
                ":minecraft:common",
            )
        """.trimIndent())
        root.resolve("gradle.properties").writeText("minecraft_version=1.21.1\n")

        val inspection = ProjectInspector.inspect(root)
        assertTrue(inspection.modules.single { it.directory == root }.loaders.isEmpty())
        assertFailsWith<IllegalArgumentException> { inspection.resolve(neo) }
        val request = resolveMigrationRequest(module, neo.toString(), next.toString(), null, allowExperimental = true)
        assertEquals(root, request.sourceRoot)
        assertEquals(module, GradleModLayout.modModule(request.sourceRoot))
        assertEquals(neo, request.context.source.coordinate)
        val before = snapshot(root)
        assertFailsWith<UsageError> {
            PortCommand().parse(listOf("--src", module.toString(), "--out", root.toString(),
                "--from", neo.toString(), "--to", next.toString(), "--experimental"))
        }
        assertEquals(before, snapshot(root))

        root.resolve("settings.gradle.kts").writeText("// include(\":minecraft:neoforge\")\ninclude(\":minecraft:fabric\")")
        val standalone = resolveMigrationRequest(module, neo.toString(), next.toString(), null, allowExperimental = true)
        assertEquals(module, standalone.sourceRoot)
    }

    @Test fun `included FML library using loader classes does not count as a second mod`() {
        val source = mod("with-transformer-library", "neoforge")
        source.resolve("build.gradle").writeText("plugins { id 'net.neoforged.moddev' version '2.0.140' }")
        source.resolve("gradle.properties").writeText("minecraft_version=1.21.1\n")
        source.resolve("settings.gradle").writeText("include ':transformers'")
        val library = source.resolve("transformers").createDirectories()
        library.resolve("build.gradle").writeText("""
            import net.neoforged.moddevgradle.internal.IntelliJOutputDirectoryValueSource
            plugins { id 'java-library' }
            jar {
                manifest {
                    attributes(
                        'FMLModType': "LIBRARY",
                        'Specification-Title': "transformers"
                    )
                }
            }
        """.trimIndent())
        library.resolve("src/main/java/example").createDirectories().resolve("Transformer.java")
            .writeText("import net.neoforged.neoforgespi.locating.IModFile; class Transformer {}")
        assertEquals(neo, ProjectInspector.inspect(source).resolve(neo))
        library.resolve("src/main/resources/META-INF").createDirectories().resolve("neoforge.mods.toml")
            .writeText("modLoader=\"javafml\"\n[[mods]]\nmodId=\"second\"\n")
        assertFailsWith<IllegalArgumentException> { ProjectInspector.inspect(source).resolve(neo) }
    }

    @Test fun `neoforge optional fabric API dependency does not invent a second loader`() {
        val source = mod("neo-with-fabric-api", "neoforge")
        source.resolve("build.gradle").writeText("""
            plugins { id 'net.neoforged.moddev' version '2.0.140' }
            dependencies { compileOnly "net.fabricmc:fabric-loader:0.16.14" }
        """.trimIndent())
        source.resolve("gradle.properties").writeText("minecraft_version=1.21.1\n")
        assertEquals(neo, ProjectInspector.inspect(source).resolve())
        assertEquals(neo, ProjectInspector.inspect(source).resolve(neo))
        assertFailsWith<IllegalArgumentException> {
            ProjectInspector.inspect(source).resolve(PlatformCoordinate("fabric", "1.21.1"))
        }
    }

    @Test fun `applied fabric build still conflicts and standalone fabric dependency is detected`() {
        val mixed = mod("mixed-build", "neoforge")
        mixed.resolve("build.gradle").writeText("""
            plugins {
                id 'net.neoforged.moddev' version '2.0.140'
                id 'fabric-loom' version '1.10'
            }
        """.trimIndent())
        mixed.resolve("gradle.properties").writeText("minecraft_version=1.21.1\n")
        assertFailsWith<IllegalArgumentException> { ProjectInspector.inspect(mixed).resolve(neo) }
        val fabric = temp.resolve("fabric-api-only").createDirectories()
        fabric.resolve("build.gradle.kts").writeText("dependencies { implementation(\"net.fabricmc:fabric-loader:0.16.14\") }")
        fabric.resolve("gradle.properties").writeText("minecraft_version=1.21.1\n")
        assertEquals(PlatformCoordinate("fabric", "1.21.1"), ProjectInspector.inspect(fabric).resolve())
    }

    @Test fun `versioned port matches legacy output and reports its exact route`() {
        val source = mod("source")
        val before = snapshot(source)
        val legacy = temp.resolve("legacy")
        val versioned = temp.resolve("versioned")
        PortCommand().parse(listOf("--src", "$source", "--out", "$legacy", "--pipeline", "forge2neo", "--offline"))
        val report = temp.resolve("report.md")
        PortCommand().parse(listOf("--src", "$source", "--out", "$versioned", "--from", "$forge", "--to", "$neo", "--offline", "--report", "$report"))
        assertEquals(snapshot(legacy), snapshot(versioned))
        assertEquals(before, snapshot(source))
        assertTrue(report.readText().contains("forge-1.20.1-to-neoforge-1.21.1"))
        assertTrue(report.readText().contains("forge1201-neoforge1211"))
    }

    @Test fun `planned route and conflicting source fail before creating outputs`() {
        val source = mod("future", "neoforge")
        source.resolve("gradle.properties").writeText("minecraft_version=1.21.1")
        val before = snapshot(source)
        val output = temp.resolve("must-not-exist")
        assertFailsWith<UsageError> {
            PortCommand().parse(listOf("--src", "$source", "--out", "$output", "--from", "$neo", "--to", "$next"))
        }
        assertFailsWith<UsageError> {
            PortCommand().parse(listOf("--src", "$source", "--out", "$output", "--from", "$forge", "--to", "$neo"))
        }
        PlanCommand().parse(listOf("--src", "$source", "--to", "$next"))
        assertFalse(output.exists())
        assertEquals(before, snapshot(source))
    }

    @Test fun `endpoint selection requires a target and cannot be mixed with aliases`() {
        val source = mod("options")
        assertFailsWith<UsageError> { PortCommand().parse(listOf("--src", "$source", "--from", "$forge")) }
        assertFailsWith<UsageError> {
            PortCommand().parse(listOf("--src", "$source", "--from", "$forge", "--to", "$neo", "--pipeline", "forge2neo"))
        }
    }

    @Test fun `legacy rules refuse a different source or target profile`() {
        val route = assertNotNull(MigrationRoutes.get("forge2neo"))
        val wrong = route.copy(to = next.toString())
        val context = MigrationContext(wrong, PlatformProfiles.forge1201, PlatformProfiles.get(next))
        assertFailsWith<IllegalArgumentException> { RulePacks.create(route.rulePacks.single(), context, PipelineOptions()) }
        assertFailsWith<IllegalArgumentException> { MigrationContext(route, PlatformProfiles.forge1201, PlatformProfiles.get(next)) }
    }

    @Test fun `pipeline passes receive version context without changing lifecycle contracts`() {
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(forge, neo))
        var observed: MigrationContext? = null
        val pass = object : Pass {
            override val name = "context probe"
            override val order = 0
            override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean {
                observed = context
                return true
            }
            override fun analyze(projectDir: Path) = PassResult(name, emptyList())
            override fun apply(projectDir: Path) = error("dry run only")
        }
        val result = Pipeline(listOf(pass), dryRun = true, migrationContext = context).run(temp)
        assertSame(context, observed)
        assertSame(context, result.migrationContext)
    }

    @Test fun `versioned residual validation selects the applied route on target sources`() {
        val source = mod("validated", "neoforge")
        ValidateCommand().parse(listOf("--src", "$source", "--from", "$forge", "--to", "$neo"))
        assertFailsWith<UsageError> {
            ValidateCommand().parse(listOf("--src", "$source", "--from", "$neo", "--to", "$next"))
        }
    }

    @Test fun `ambiguous aggregate roots cannot send semantic passes to the wrong module`() {
        val source = mod("aggregate/forge")
        val root = source.parent
        root.resolve("build.gradle").writeText("plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' apply false }")
        source.resolve("build.gradle").writeText("plugins { id 'net.minecraftforge.gradle' }")
        source.resolve("gradle.properties").writeText("minecraft_version=1.20.1")
        assertFailsWith<IllegalArgumentException> { ProjectInspector.inspect(root).resolve(forge) }
        assertEquals(forge, ProjectInspector.inspect(source).resolve())
    }
}

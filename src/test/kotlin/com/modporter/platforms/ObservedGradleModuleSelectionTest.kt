package com.modporter.platforms

import com.modporter.core.pipeline.OutcomeGatePass
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.platforms.ObservedGradleModuleSelection.Archive
import com.modporter.platforms.ObservedGradleModuleSelection.Graph
import com.modporter.platforms.ObservedGradleModuleSelection.Module
import com.modporter.platforms.ObservedGradleModuleSelection.SourceSet
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ObservedGradleModuleSelectionTest {
    @TempDir
    lateinit var temp: Path

    private val origin = PlatformCoordinate("forge", "1.12.2")
    private val launchNonce = "81f188760b604c53bcf891c714ec11a1"
    private val dependent = ":companion"
    private val rootArchive = Archive(":", ":jar", "build/libs/primary.jar")
    private val companionArchive = Archive(dependent, "$dependent:jar", "companion/build/libs/companion.jar")

    @Test
    fun `default resolver refuses multiple loader modules but a native graph exposes both in producer order`() {
        val graph = fixture()
        val inspection = ProjectInspector.inspect(graph.root)
        rejected { inspection.resolve(origin) }
        val selection = select(graph, inspection = inspection)
        equal(listOf(dependent, ":"), selection.dependencyFirst.map { it.module.path })
        equal(setOf(dependent), selection.dependencyFirst.last().dependencies)
        equal(listOf(companionArchive, companionArchive, companionArchive),
            selection.dependencyFirst.last().module.sourceSets.flatMap { it.projectArchives })
        // This verifies identity in the task graph, not native task completion or output bytes.
        check(!Files.exists(graph.root.resolve(companionArchive.relativeOutput)))
    }

    @Test
    fun `archive filename alone cannot substitute for the declared project task`() {
        val graph = fixture()
        val observations = listOf(emptyList(), listOf(companionArchive.copy(taskPath = "$dependent:otherJar")),
            listOf(companionArchive.copy(producerModule = ":")),
            listOf(companionArchive.copy(relativeOutput = "companion/other/companion.jar")))
        for (archives in observations) {
            reject(graph.withSourceSets(":") { it.copy(projectArchives = archives) })
        }
    }

    @Test
    fun `producer selection cannot omit the real consumer or accept a cyclic graph`() {
        val graph = fixture()
        rejected { select(graph, entry = dependent) }
        reject(graph.withSourceSets(dependent) { it.copy(directProjects = setOf(":"), projectArchives = listOf(rootArchive)) })
        reject(graph.copy(includedBuilds = listOf("unobserved")))
    }

    @Test
    fun `nested source roots cannot be claimed by a second module`() {
        val graph = fixture()
        reject(graph.withSourceSets(":") { it.copy(javaRoots = listOf("companion/src/main/java")) })
        reject(graph.withSourceSets(dependent) { it.copy(javaRoots = listOf("../src/main/java")) })
    }

    @Test
    fun `stale launch nonce or original Gradle input invalidates selection`() {
        val graph = fixture()
        reject(graph.copy(nonce = "0".repeat(32)))
        val original = graph.root.resolve("settings.gradle")
        Files.writeString(original, Files.readString(original) + "\n// changed after inventory\n")
        reject(graph)
    }

    @Test
    fun `verified graph does not erase conflicting loader or SDK evidence`() {
        val graph = fixture()
        val inspection = ProjectInspector.inspect(graph.root)
        val mixed = inspection.copy(modules = inspection.modules.map {
            if (it.directory == graph.root.resolve("companion")) it.copy(loaders = setOf("fabric")) else it
        })
        rejected { select(graph, inspection = mixed) }
        rejected {
            ObservedGradleModuleSelection.select(inspection, PlatformCoordinate("forge", "1.16.5"),
                graph, launchNonce, ":")
        }
    }

    @Test
    fun `module phases and one build root gate use exact paths and clean up the same paths`() {
        val graph = fixture()
        val scopes = select(graph).dependencyFirst
        val calls = mutableListOf<Pair<String, Path>>()
        val cleanup = mutableListOf<Pair<String, Path>>()
        val passes: List<Pass> = listOf(Probe(false, calls, cleanup), Probe(true, calls, cleanup))
        val planner = Pipeline(passes, dryRun = true)
        val prior = scopes.flatMap { planner.analyzeObservedScope(graph.root, it, Pipeline.ObservedPhase.MODULE).passResults }
        val rootGate = planner.analyzeObservedScope(graph.root, scopes.last(), Pipeline.ObservedPhase.BUILD_ROOT, prior)
        equal(listOf("root"), rootGate.passResults.map { it.passName })
        equal(listOf("module" to graph.root.resolve("companion"), "module" to graph.root,
            "root" to graph.root), calls)
        equal(calls, cleanup)
    }

    @Test
    fun `observed scope phase rejects alias paths and any attempt to apply`() {
        val graph = fixture()
        val scopes = select(graph).dependencyFirst
        val wrong = scopes.last().copy(directory = scopes.first().directory)
        rejected {
            Pipeline(emptyList(), dryRun = true).analyzeObservedScope(graph.root, wrong, Pipeline.ObservedPhase.MODULE)
        }
        rejected {
            Pipeline(emptyList()).analyzeObservedScope(graph.root, scopes.last(), Pipeline.ObservedPhase.MODULE)
        }
    }

    private fun select(graph: Graph, entry: String = ":", inspection: ProjectInspection = ProjectInspector.inspect(graph.root)) =
        ObservedGradleModuleSelection.select(inspection, origin, graph, launchNonce, entry)

    private fun reject(graph: Graph) {
        rejected { select(graph) }
    }

    private fun Graph.withSourceSets(path: String, edit: (SourceSet) -> SourceSet): Graph =
        copy(modules = modules.map { if (it.path == path) it.copy(sourceSets = it.sourceSets.map(edit)) else it })

    private fun fixture(): Graph {
        val root = temp.toRealPath()
        val names = listOf("api", "main", "test")
        val files = mapOf(
            "settings.gradle" to "include(':companion')\n",
            "build.gradle" to "dependencies { implementation 'net.minecraftforge:forge:1.12.2-14.23.4.2705' }\n",
            "companion/build.gradle" to "dependencies { implementation 'net.minecraftforge:forge:1.12.2-14.23.4.2705' }\n",
        )
        val hashes = files.mapValues { (name, src) ->
            val p = root.resolve(name)
            Files.createDirectories(p.parent)
            Files.writeString(p, src)
            val sha = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p))
            HexFormat.of().formatHex(sha)
        }
        Files.createDirectories(root.resolve("src/main/java"))
        Files.createDirectories(root.resolve("companion/src/main/java"))
        val modules = listOf(
            Module(":", "", "build.gradle",
                names.map { SourceSet(it, listOf("src/$it/java"), listOf("src/$it/resources"),
                    setOf(dependent), listOf(companionArchive)) },
                listOf(rootArchive)),
            Module(dependent, "companion", "companion/build.gradle",
                names.map { SourceSet(it, listOf("companion/src/$it/java"),
                    listOf("companion/src/$it/resources"), emptySet(), emptyList()) },
                listOf(companionArchive)),
        )
        return Graph(root, launchNonce, emptyList(), hashes, modules)
    }

    private class Probe(
        private val rootOnly: Boolean,
        private val calls: MutableList<Pair<String, Path>>,
        private val cleanup: MutableList<Pair<String, Path>>,
    ) : OutcomeGatePass, ProjectScopedPass {
        override val name = if (rootOnly) "root" else "module"
        override val order = if (rootOnly) 2 else 1
        override val migratesBuildRoot = rootOnly
        override fun analyze(projectDir: Path) = error("Expected outcome gate entry point")
        override fun apply(projectDir: Path) = error("Observed scope analysis may not apply")
        override fun apply(projectDir: Path, precedingResults: List<PassResult>) = error("Observed scope analysis may not apply")
        override fun analyze(projectDir: Path, precedingResults: List<PassResult>): PassResult {
            equal(if (rootOnly) listOf("module", "module") else emptyList(), precedingResults.map { it.passName })
            calls += name to projectDir
            return PassResult(name, emptyList())
        }
        override fun finishProject(projectDir: Path) { cleanup += name to projectDir }
    }
}

private fun equal(expected: Any?, actual: Any?) {
    check(expected == actual) { "Expected <$expected>, got <$actual>" }
}

private fun rejected(block: () -> Unit) {
    try {
        block()
    } catch (_: IllegalArgumentException) {
        return
    }
    error("Unproved Gradle graph or scope was accepted")
}

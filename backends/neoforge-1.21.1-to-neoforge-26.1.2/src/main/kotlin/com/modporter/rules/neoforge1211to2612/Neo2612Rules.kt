package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.pipeline.*
import com.modporter.platforms.SourceMask
import com.modporter.routes.MigrationContext
import com.modporter.registry.PipelineOptions
import com.modporter.platforms.neoforge.NeoForgeSourceClasspath
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

object Neo2612Rules {
    fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        // Typed API analysis, access transformer evidence and dependency decisions read the resolved source classpath.
        val dependencyEvidence = Neo2612Dependencies(context.target.coordinate, options.portCandidates)
        val symbols = NeoForgeSourceClasspath(
            context.source,
            options.offline || !options.resolveDeps,
            resolveMissingJar = { module, missing -> dependencyEvidence.resolveMissingSourceClasspathJar(module, missing) }
        ) { module ->
            Neo2612ApiTypesPass.needsSymbols(module) || Neo2612AccessTransformers.files(module).isNotEmpty() || dependencyEvidence.needsSourceEvidence(module) ||
                Neo2612Coremods.declared(module)
        }
        val visuals = Neo2612ItemVisuals()
        val spawnEggs = Neo2612SpawnEggs()
        val gameTestStructures = Neo2612GameTestStructures()
        val itemModels = Neo2612LegacyItemModels()
        val carried = Neo2612CarriedOutputs()
        val mixins = Neo2612GeneratedMixins()
        val widenings = Neo2612AccessWidenings()
        val staticFields = Neo2612StaticFieldObligations()
        val coremods = Neo2612Coremods()
        val equipment = Neo2612EquipmentAssets()
        val cutoutAtlas = Neo2612CutoutAtlas()
        val legacyGeometry = Neo2612LegacyGeometryResources()
        val dimensionTypes = Neo2612DimensionTypes()
        val gameRuleFunctions = Neo2612GameRuleFunctions()
        val tagProviders = Neo2612TagProviderContracts()
        val targetRuntime = { project: Path -> Neo2612TargetRuntime.resolve(project, options.offline || !options.resolveDeps) }
        val targetGeckoLibPinned = dependencyEvidence.selectsUpstream(Neo2612GeckoLibControllers.MODULE, Neo2612GeckoLibControllers.TARGET)
        return listOf(Neo1211SyntaxGate(), Neo2612BenchmarkScaffoldingPass(), symbols,
            Neo2612BuildPass(context, options.portCandidates, { symbols.loaderVersion }, { symbols.modules }, carried, { symbols.javaRoots }),
            // Same order as the build pass and after it: the coremod proofs need only the resolved 1.21.1 closure.
            Neo2612CoremodPass(coremods, { symbols.modules }, { symbols.artifacts }),
            Neo2612ApiTypesPass(context, { symbols.parserConfiguration() }, { requireNotNull(symbols.solver) }, visuals, tags = tagProviders,
                gameTestStructures = gameTestStructures,
                javaRoots = { project -> symbols.javaRoots.ifEmpty { Neo2612SourceSets.conventionalJavaRoots(project) } },
                mainJavaRoots = { project -> symbols.mainJavaRoots.ifEmpty { setOf(project.resolve("src/main/java").toAbsolutePath().normalize()) } },
                legacyItemModels = itemModels, mixins = mixins, widenings = widenings,
                withheld = Neo2612WithheldMembers(options.portCandidates, context.target.coordinate) { symbols.modules },
                linked = Neo2612LinkedClientContracts(options.portCandidates, context.target.coordinate) { symbols.modules },
                staticFields = staticFields, equipmentAssets = equipment, dimensionTypes = dimensionTypes, cutoutAtlas = cutoutAtlas, legacyGeometry = legacyGeometry,
                hasCutoutAtlasConsumer = true, gameRuleFunctions = gameRuleFunctions, sourceModules = { symbols.modules }, libraryReplicas = Neo2612LibraryReplicas({ symbols.modules }), spawnEggs = spawnEggs,
                targetPonderPinned = dependencyEvidence.selectsUpstream(Neo2612LibraryApiSurfaces.PONDER_MODULE, Neo2612LibraryApiSurfaces.TARGET_PONDER),
                targetFtbPinned = dependencyEvidence.selectsUpstream(Neo2612FtbMapOverlay.FTB_CHUNKS, Neo2612FtbMapOverlay.TARGET_CHUNKS) &&
                    dependencyEvidence.selectsUpstream(Neo2612FtbMapOverlay.FTB_LIBRARY, Neo2612FtbMapOverlay.TARGET_LIBRARY),
                targetComputerDetailsPinned = dependencyEvidence.selectsUpstream(Neo2612ComputerDetails.SOURCE_API,
                    Neo2612ComputerDetails.TARGET_API),
                targetXaeroWorldMapPinned = dependencyEvidence.selectsUpstream(Neo2612XaeroWorldMap.MODULE, Neo2612XaeroWorldMap.TARGET),
                targetFlywheelModelsPinned = dependencyEvidence.selectsUpstream(Neo2612FlywheelModels.SOURCE_API,
                    Neo2612FlywheelModels.TARGET_API),
                targetBotaniaPinned = dependencyEvidence.selectsUpstream(Neo2612LibraryApiSurfaces.BOTANIA_MODULE,
                    Neo2612LibraryApiSurfaces.TARGET_BOTANIA),
                targetGeckoLibPinned = targetGeckoLibPinned),
            // Same order as the API pass and after it: annotation uses of removed 1.21.1 annotation types.
            Neo2612RemovedAnnotationsPass(),
            Neo2612AccessTransformerPass(sourceArtifacts = { symbols.artifacts }, widenings = widenings, sourceJavaRoots = { symbols.javaRoots }),
            // Same order as the access transformer pass and after it: the migrated build configures only once its entries are migrated.
            Neo2612StaticFieldProofPass(staticFields, targetRuntime),
            Neo2612ResourcesPass(context, visuals, gameTestStructures, itemModels, mixins, coremods, targetRuntime, equipment,
                refmapBuild = { module -> Neo2612MixinRefmaps.resolve(module, options.offline || !options.resolveDeps) }, dimensionTypes = dimensionTypes,
                cutoutAtlas = cutoutAtlas, legacyGeometry = legacyGeometry, gameRuleFunctions = gameRuleFunctions, spawnEggs = spawnEggs,
                tagProviders = tagProviders, sharedResources = { symbols.sharedResources },
                moveGeckoLibAssets = { targetGeckoLibPinned && Neo2612LibraryApiSurfaces.hasModule(symbols.modules, Neo2612GeckoLibControllers.MODULE) }),
            // Same order as the resources pass and after it, before provenance records the generated guards: linked library
            // ports' generated mixins, declared by this mod under its own name with their version guard.
            Neo2612LibraryMixinGuards(options.portCandidates, context.target.coordinate) { symbols.modules },
            Neo2612ProvenancePass(context, carried),
            // Last: the migrated sources compile against the resolved 26.1.2 compile classpath, or every javac error gates.
            Neo2612TargetCompileGate(options.offline || !options.resolveDeps, options.portCandidates, context.target.coordinate))
    }
}

/**
 * Unstages ModPorter's own 1.21.1 benchmark validation harnesses (`ModPorterBenchmarkGameTests`,
 * `ModPorterClientWorldHarness`, etc.) when porting a kept 1.21.1 benchmark worktree into 26.1.2.
 * Those classes call 1.21.1 test-only signatures and are never part of the mod's own sources; the 26.1.2
 * native validation lanes supply their own exact-JAR runtime harness.
 */
internal class Neo2612BenchmarkScaffoldingPass : ProjectScopedPass {
    override val name = "NeoForge 1.21.1 benchmark scaffolding"
    override val order = -2
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = process(projectDir, write = false)
    override fun apply(projectDir: Path) = process(projectDir, write = true)

    private fun process(project: Path, write: Boolean): PassResult {
        val targets = findTargets(project)
        val changes = targets.map { file ->
            Change(file, 1, "Unstage ModPorter 1.21.1 benchmark scaffolding before 26.1.2 migration",
                file.readText(), "", Confidence.HIGH, RULE_ID)
        }
        if (write) {
            for (file in targets) {
                file.deleteIfExists()
                pruneEmptyParents(project, file.parent)
            }
        }
        return PassResult(name, changes)
    }

    private fun pruneEmptyParents(project: Path, start: Path?) {
        var dir = start
        val root = project.toAbsolutePath().normalize()
        while (dir != null) {
            val normalized = dir.toAbsolutePath().normalize()
            if (normalized == root || normalized.fileName?.toString() in STOP_DIRS) break
            val empty = dir.isDirectory() && Files.list(dir).use { !it.findFirst().isPresent }
            if (!empty) break
            dir.deleteIfExists()
            dir = dir.parent
        }
    }

    internal companion object {
        const val RULE_ID = "neo2612-unstage-benchmark-harness"
        private val HARNESS_FILES = setOf(
            "ModPorterBenchmarkGameTests.java",
            "ModPorterClientWorldHarness.java",
            "ModPorterStrictSpawnHarness.java",
            "ModPorterStrictStationMapHarness.java",
            "ModPorterLegacyCapabilityNativeHarness.java"
        )
        private val BENCHMARK_PACKAGE = Regex("""(?m)^\s*package\s+com\.modporter\.generated\.[A-Za-z0-9_.]+\.benchmark\s*;""")
        private val STOP_DIRS = setOf("src", "main", "java", "generated", "modporter", "com")

        fun isBenchmarkHarness(project: Path, file: Path): Boolean {
            if (!file.isRegularFile()) return false
            val modules = listOf(project, GradleModLayout.modModule(project)).map { it.toAbsolutePath().normalize() }.distinct()
            val normalized = file.toAbsolutePath().normalize()
            return modules.any { mod ->
                val rel = runCatching { mod.relativize(normalized).toString().replace('\\', '/') }.getOrNull() ?: return@any false
                when {
                    rel == "run/gameteststructures/modporter_benchmark_empty.snbt" -> true
                    normalized.fileName.toString() in HARNESS_FILES &&
                        rel.startsWith("src/main/java/com/modporter/generated/") &&
                        rel.endsWith("/benchmark/${normalized.fileName}") ->
                        BENCHMARK_PACKAGE.containsMatchIn(SourceMask.mask(normalized.readText(), literals = false))
                    else -> false
                }
            }
        }

        fun findTargets(project: Path): List<Path> {
            val modules = listOf(project, GradleModLayout.modModule(project)).map { it.toAbsolutePath().normalize() }.distinct()
            val found = linkedSetOf<Path>()
            for (mod in modules) {
                val generated = mod.resolve("src/main/java/com/modporter/generated")
                if (generated.isDirectory()) {
                    Files.walk(generated).use { paths ->
                        paths.filter { it.isRegularFile() && isBenchmarkHarness(project, it) }.sorted().forEach { found.add(it) }
                    }
                }
                val emptyStruct = mod.resolve("run/gameteststructures/modporter_benchmark_empty.snbt")
                if (isBenchmarkHarness(project, emptyStruct)) found.add(emptyStruct.toAbsolutePath().normalize())
            }
            return found.toList()
        }
    }
}

/** Reject broken source before build/source writes; the target compiler owns API compatibility. */
private class Neo1211SyntaxGate : ProjectScopedPass {
    override val name = "NeoForge 1.21.1 source syntax"
    override val order = -3
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = inspect(projectDir)
    override fun apply(projectDir: Path) = inspect(projectDir)
    private fun inspect(project: Path): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val errors = mutableListOf<String>()
        // Every source set's Java is migrated, so every source set must parse.
        for (file in Neo2612SourceSets.conventionalJavaRoots(project).flatMap { Neo2612SourceSets.javaFiles(it) }) {
            if (Neo2612BenchmarkScaffoldingPass.isBenchmarkHarness(project, file)) continue
            val result = parser.parse(file)
            if (!result.isSuccessful) errors += "$file: ${result.problems.joinToString()}"
        }
        return PassResult(name, emptyList(), errors)
    }
}

package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.pipeline.*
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
        val symbols = NeoForgeSourceClasspath(context.source, options.offline || !options.resolveDeps) { module ->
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
        val targetRuntime = { project: Path -> Neo2612TargetRuntime.resolve(project, options.offline || !options.resolveDeps) }
        return listOf(Neo1211SyntaxGate(), symbols, Neo2612BuildPass(context, options.portCandidates, { symbols.loaderVersion }, { symbols.modules }, carried),
            // Same order as the build pass and after it: the coremod proofs need only the resolved 1.21.1 closure.
            Neo2612CoremodPass(coremods, { symbols.modules }, { symbols.artifacts }),
            Neo2612ApiTypesPass(context, { symbols.parserConfiguration() }, { requireNotNull(symbols.solver) }, visuals,
                gameTestStructures = gameTestStructures,
                javaRoots = { project -> symbols.javaRoots.ifEmpty { Neo2612SourceSets.conventionalJavaRoots(project) } },
                legacyItemModels = itemModels, mixins = mixins, widenings = widenings,
                withheld = Neo2612WithheldMembers(options.portCandidates, context.target.coordinate) { symbols.modules },
                linked = Neo2612LinkedClientContracts(options.portCandidates, context.target.coordinate) { symbols.modules },
                staticFields = staticFields, equipmentAssets = equipment, dimensionTypes = dimensionTypes, cutoutAtlas = cutoutAtlas, legacyGeometry = legacyGeometry,
                gameRuleFunctions = gameRuleFunctions, sourceModules = { symbols.modules }, libraryReplicas = Neo2612LibraryReplicas({ symbols.modules }), spawnEggs = spawnEggs,
                targetPonderPinned = dependencyEvidence.selectsUpstream(Neo2612CreateSourceSnapshot.PONDER_MODULE, Neo2612CreateSourceSnapshot.TARGET_PONDER),
                targetFtbTrainMapPinned = dependencyEvidence.selectsUpstream(Neo2612CreateTrainMapOverlay.FTB_CHUNKS, Neo2612CreateTrainMapOverlay.TARGET_CHUNKS) &&
                    dependencyEvidence.selectsUpstream(Neo2612CreateTrainMapOverlay.FTB_LIBRARY, Neo2612CreateTrainMapOverlay.TARGET_LIBRARY),
                targetComputerDetailsPinned = dependencyEvidence.selectsUpstream(Neo2612CreateComputerDetails.SOURCE_API,
                    Neo2612CreateComputerDetails.TARGET_API),
                targetXaeroWorldMapPinned = dependencyEvidence.selectsUpstream(Neo2612XaeroWorldMap.MODULE, Neo2612XaeroWorldMap.TARGET),
                targetFlywheelModelsPinned = dependencyEvidence.selectsUpstream(Neo2612CreateFlywheelModels.SOURCE_API,
                    Neo2612CreateFlywheelModels.TARGET_API)),
            // Same order as the API pass and after it: annotation uses of removed 1.21.1 annotation types.
            Neo2612RemovedAnnotationsPass(),
            Neo2612AccessTransformerPass(sourceArtifacts = { symbols.artifacts }, widenings = widenings),
            // Same order as the access transformer pass and after it: the migrated build configures only once its entries are migrated.
            Neo2612StaticFieldProofPass(staticFields, targetRuntime),
            Neo2612ResourcesPass(context, visuals, gameTestStructures, itemModels, mixins, coremods, targetRuntime, equipment,
                refmapBuild = { module -> Neo2612MixinRefmaps.resolve(module, options.offline || !options.resolveDeps) }, dimensionTypes = dimensionTypes,
                cutoutAtlas = cutoutAtlas, legacyGeometry = legacyGeometry, gameRuleFunctions = gameRuleFunctions, spawnEggs = spawnEggs),
            // Same order as the resources pass and after it, before provenance records the generated guards: linked library
            // ports' generated mixins, declared by this mod under its own name with their version guard.
            Neo2612LibraryMixinGuards(options.portCandidates, context.target.coordinate) { symbols.modules },
            Neo2612ProvenancePass(context, carried),
            // Last: the migrated sources compile against the resolved 26.1.2 compile classpath, or every javac error gates.
            Neo2612TargetCompileGate(options.offline || !options.resolveDeps, options.portCandidates, context.target.coordinate))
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
            val result = parser.parse(file)
            if (!result.isSuccessful) errors += "$file: ${result.problems.joinToString()}"
        }
        return PassResult(name, emptyList(), errors)
    }
}

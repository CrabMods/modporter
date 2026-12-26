package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * General Minecraft/NeoForge API moves that no other family owns. Plain type moves and renames are `api-types.json`
 * deltas; this binds the virtual renames (`overrides`) and the contracts beyond a rename, one family per file.
 *
 * Actions run innermost node first: a contract that moves a node into a new expression (a result offset, a helper
 * call, an `orElseGet`) then moves an already rewritten subtree, which the lexical printer reproduces.
 */
class Neo2612GeneralContracts {
    private val kindPatterns = java.util.Collections.newSetFromMap(
        java.util.IdentityHashMap<com.github.javaparser.ast.expr.InstanceOfExpr, Boolean>())
    /** Actual admitted entity-kind plans own their whole pattern; generic type deltas must not compete with them. */
    fun ownsPattern(test: com.github.javaparser.ast.expr.InstanceOfExpr): Boolean = test in kindPatterns
    private val renames = Neo2612MemberRenames()
    private val payloads = Neo2612PayloadContracts()
    private val nbt = Neo2612NbtValues()
    private val catnipNbt = Neo2612CatnipNbt()
    private val levelData = Neo2612LevelDataContracts()
    private val gson = Neo2612GsonContracts()
    private val states = Neo2612StateValues()
    private val entities = Neo2612EntityData()
    private val reloadListeners = Neo2612JsonReloadListeners()
    private val componentReloads = Neo2612ComponentReloads()
    private val handSlots = Neo2612HandSlots()
    private val jeiTooltips = Neo2612JeiTooltips()
    private val randomPatches = Neo2612RandomPatches()
    private val propertyCopies = Neo2612BlockPropertyCopies()
    private val weightedRandom = Neo2612WeightedRandom()
    private val lootAndWorldgen = Neo2612LootAndWorldgenContracts()
    private val serverAndDatagen = Neo2612ServerAndDatagenContracts()
    private val batchA26ClientAndCompat = Neo2612BatchA26ClientAndCompatContracts()
    private val nbtCollections = Neo2612NbtCollectionContracts()
    private val dataComponents = Neo2612DataComponentContracts()
    private val vanillaValues = Neo2612VanillaValueAndContextContracts()
    private val serverAndEntity = Neo2612LegacyServerAndEntityContracts()
    private val fluidAndNeoEvents = Neo2612FluidAndNeoEventContracts()

    fun bindMixins(mixins: Neo2612GeneratedMixins) {
        serverAndDatagen.bindMixins(mixins)
    }

    fun bindModFilePacks(hasModFilePackCandidates: () -> Boolean) {
        serverAndDatagen.bindModFilePacks(hasModFilePackCandidates)
    }

    fun usesRecipeCompat(project: Path): Boolean = serverAndDatagen.usesRecipeCompat(project)
    fun markRecipeCompatUsed(project: Path) = serverAndDatagen.markRecipeCompatUsed(project)
    fun markVillagerTradesUsed(project: Path) = serverAndDatagen.markVillagerTradesUsed(project)

    fun ownsWeatherCall(call: com.github.javaparser.ast.expr.MethodCallExpr, types: TypeSolver): Boolean =
        levelData.ownsWeatherCall(call, types)

    /** [replaced]: calls another contract replaces as a whole, which no rename binds. */
    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver,
        replaced: (com.github.javaparser.ast.expr.MethodCallExpr) -> Boolean = { false },
        reprints: MutableList<com.github.javaparser.ast.expr.Expression> = mutableListOf(),
        inventoryRenderCall: (com.github.javaparser.ast.expr.MethodCallExpr) -> Boolean = { false },
        projectDeclaredTypes: Set<String> = emptySet(),
        claimedCustomModelData: Set<Node> = emptySet(),
        claimedLevelDataCall: (com.github.javaparser.ast.expr.MethodCallExpr) -> Boolean = { false }): List<() -> Unit> {
        val entityKinds = Neo2612EntityKinds.plan(unit)
        entityKinds.mapNotNull { it.first as? com.github.javaparser.ast.expr.InstanceOfExpr }.forEach { kindPatterns += it }
        val spawnerWrapperWeights = unit.imports.any { it.nameAsString == "net.minecraft.util.random.WeightedEntry.Wrapper" } &&
            unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                it.identifier == "data" && it.scope.toString() == "Wrapper"
            }
        val weights = if (spawnerWrapperWeights) emptyList() else weightedRandom.plan(project, unit, types)
        val shared = renames.plan(unit, types, replaced) + entityKinds + Neo2612ChunkContracts.plan(unit, types) +
            Neo2612LoaderContracts.plan(unit, types) + payloads.plan(project, unit, types) + nbt.plan(project, unit, types) + catnipNbt.plan(project, unit, types) +
            levelData.plan(project, unit, types) + gson.plan(project, unit, types) + states.plan(project, unit, types) +
            entities.plan(project, unit, types) + Neo2612VillagerProfessions.plan(unit, types) + Neo2612HolderLookups.plan(unit, types) + Neo2612ContainerUsers.plan(unit) +
            reloadListeners.plan(project, unit, types) + handSlots.plan(project, unit, types) + jeiTooltips.plan(project, unit, types) + randomPatches.plan(project, unit, types) + Neo2612BlockTagRenames.plan(unit, types) + propertyCopies.plan(project, unit, types) +
            weights + lootAndWorldgen.plan(project, unit, types)
        val planned = shared + componentReloads.itemNames(project, unit) +
            nbtCollections.plan(project, unit, types) +
            dataComponents.plan(project, unit, types, claimedCustomModelData) +
            vanillaValues.plan(project, unit, types, reprints) +
            serverAndEntity.plan(project, unit, types) { call -> levelData.ownsWeatherCall(call, types) || claimedLevelDataCall(call) } +
            fluidAndNeoEvents.plan(project, unit, types) +
            Neo2612WorldAndUiContracts.plan(project, unit, types, componentReloads) +
            serverAndDatagen.plan(project, unit, types, reprints, replaced) + batchA26ClientAndCompat.plan(project, unit, types, reprints, inventoryRenderCall) +
            Neo2612ExternalCreateInterop.plan(unit, types, projectDeclaredTypes)
        return planned.withIndex().sortedWith(compareByDescending<IndexedValue<Pair<Node, () -> Unit>>> { depth(it.value.first) }
            .thenBy { it.index }).map { it.value.second }
    }

    fun generated(project: Path): Map<Path, String> = payloads.generated(project) + nbt.generated(project) + catnipNbt.generated(project) + levelData.generated(project) +
        gson.generated(project) + states.generated(project) + entities.generated(project) + reloadListeners.generated(project) + handSlots.generated(project) + jeiTooltips.generated(project) + randomPatches.generated(project) + propertyCopies.generated(project) +
        weightedRandom.generated(project) + lootAndWorldgen.generated(project) + serverAndDatagen.generated(project) +
        componentReloads.generated(project) + batchA26ClientAndCompat.generated(project) +
        nbtCollections.generated(project) + dataComponents.generated(project) + vanillaValues.generated(project) +
        serverAndEntity.generated(project) + fluidAndNeoEvents.generated(project)

    private fun depth(node: Node): Int {
        var depth = 0
        var current: Node? = node
        while (current != null) { depth++; current = current.parentNode.orElse(null) }
        return depth
    }

    companion object {
        /** Source APIs these families migrate, for the per-file symbol gate. */
        val names: List<String> = listOf("byNameCodec") + Neo2612EntityKinds.names + Neo2612ChunkContracts.names + Neo2612LoaderContracts.names +
            Neo2612PayloadContracts.names + Neo2612NbtValues.names + Neo2612CatnipNbt.names + Neo2612LevelDataContracts.names + Neo2612GsonContracts.names +
            Neo2612StateValues.names + Neo2612EntityData.names + Neo2612VillagerProfessions.names + Neo2612HolderLookups.names +
            Neo2612JsonReloadListeners.names + Neo2612HandSlots.names + Neo2612JeiTooltips.names + Neo2612RandomPatches.names + Neo2612BlockTagRenames.names + Neo2612BlockPropertyCopies.names + Neo2612ContainerUsers.names + Neo2612WeightedRandom.names + Neo2612LootAndWorldgenContracts.names + Neo2612WorldAndUiContracts.names + Neo2612ServerAndDatagenContracts.names + Neo2612BatchA26ClientAndCompatContracts.names + Neo2612ExternalCreateInterop.names +
            Neo2612NbtCollectionContracts.names + Neo2612DataComponentContracts.names +
            Neo2612VanillaValueAndContextContracts.names + Neo2612LegacyServerAndEntityContracts.names +
            Neo2612FluidAndNeoEventContracts.names
    }
}

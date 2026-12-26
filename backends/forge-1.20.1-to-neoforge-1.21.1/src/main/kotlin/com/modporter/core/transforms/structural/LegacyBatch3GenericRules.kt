package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.transforms.util.JavaProjectIndex
import com.modporter.core.transforms.util.JavaSourceText
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Generic, SDK-backed AST migrations for Forge 1.20.1 -> NeoForge 1.21.1 API changes
 * verified against `target-members-1.21.1.tsv.gz`:
 *
 * 1. `Holder<T>.get()` (Forge 1.20.1 `IForgeHolder.get()`) -> `Holder<T>.value()`
 * 2. `StructureManager.checkStructurePresence(chunkPos, structure, skipKnown)` ->
 *    `checkStructurePresence(chunkPos, structure, placement, skipKnown)` with unique in-scope
 *    `StructurePlacement` (refuses `[AMBIGUOUS_TARGET]` when 0 or >1 candidates exist)
 * 3. `CommonHooks.getBurnTime(stack, recipeType)` -> `stack.getBurnTime(recipeType)`
 * 4. `Capabilities.ENERGY` on `ItemStack` / `BlockEntity` (`this`) -> `Capabilities.EnergyStorage.ITEM` /
 *    `Capabilities.EnergyStorage.BLOCK` with `Optional.ofNullable(...)` for `LazyOptional`-chained calls
 * 5. `LootTableProvider#validate(WritableRegistry<LootTable>, ValidationContext, ProblemReporter.Collector)`
 *    legacy `map.forEach(... new LootDataId<...>(...))` body -> `super.validate(reg, ctx, collector);`
 * 6. `BlockBehaviour#isPathfindable(BlockState, BlockGetter, BlockPos, PathComputationType)` ->
 *    `isPathfindable(BlockState, PathComputationType)` when level/pos unused (refuses `[NON_LOSSLESS_FEATURE]` if used)
 * 7. `SimpleWaterloggedBlock` / `LiquidBlockContainer` 4-arg `canPlaceLiquid(BlockGetter, BlockPos, BlockState, Fluid)` ->
 *    5-arg with `@Nullable Player` prepended and forwarded into `super.canPlaceLiquid(...)`
 * 8. `Item` subclass static `Multimap<Attribute, AttributeModifier>` + `getDefaultAttributeModifiers(EquipmentSlot)` ->
 *    `ItemAttributeModifiers` + `ItemAttributeModifiers.builder().add(..., EquipmentSlotGroup.<SLOT>).build()`
 * 9. `<reg>.getEntries().forEach(this::<helper>)` where `<helper>(Supplier<T>)` only reads `.get()` ->
 *    widen parameter to `Supplier<? extends T>`
 * 10. `RecipeProvider` `InventoryChangeTrigger.TriggerInstance X = has(...)` -> `Criterion<InventoryChangeTrigger.TriggerInstance>`,
 *     and drop `@Override` on removed no-op `saveAdvancement(...)` returning `null`
 * 11. `RecipeManager.getRecipes()` collection/stream lambda `recipe.getId()` -> `recipe.id()` (`RecipeHolder` record).
 */
internal object LegacyBatch3GenericRules {
    const val RULE_HOLDER_GET = "forge-1.20.1-to-neoforge-1.21.1.structural.holder-get-to-value"
    const val RULE_STRUCTURE_PRESENCE = "forge-1.20.1-to-neoforge-1.21.1.structural.structure-check-presence-placement"
    const val RULE_BURN_TIME = "forge-1.20.1-to-neoforge-1.21.1.structural.common-hooks-get-burn-time"
    const val RULE_ENERGY_CAP = "forge-1.20.1-to-neoforge-1.21.1.structural.energy-capability-access"
    const val RULE_LOOT_VALIDATE = "forge-1.20.1-to-neoforge-1.21.1.structural.loot-table-provider-validate"
    const val RULE_IS_PATHFINDABLE = "forge-1.20.1-to-neoforge-1.21.1.structural.block-is-pathfindable-override"
    const val RULE_CAN_PLACE_LIQUID = "forge-1.20.1-to-neoforge-1.21.1.structural.waterlogged-can-place-liquid-override"
    const val RULE_ITEM_STATIC_ATTRS = "forge-1.20.1-to-neoforge-1.21.1.structural.item-static-default-attribute-modifiers"
    const val RULE_ENTRIES_SUPPLIER = "forge-1.20.1-to-neoforge-1.21.1.structural.deferred-entries-supplier-wildcard"
    const val RULE_RECIPE_CRITERION = "forge-1.20.1-to-neoforge-1.21.1.structural.recipe-provider-criterion-fields-and-save-advancement"
    const val RULE_RECIPE_HOLDER_ID = "forge-1.20.1-to-neoforge-1.21.1.structural.recipe-holder-id"
    const val RULE_ITEM_STACK_IS_EDIBLE = "forge-1.20.1-to-neoforge-1.21.1.structural.item-stack-is-edible"
    const val RULE_PROJECTILE_CROSSBOW = "forge-1.20.1-to-neoforge-1.21.1.structural.projectile-crossbow-121-apis"
    const val RULE_MOD_BUS_INIT_HELPER = "forge-1.20.1-to-neoforge-1.21.1.structural.mod-bus-init-helper"
    const val RULE_CONFIG_SPEC_SET_CONFIG = "forge-1.20.1-to-neoforge-1.21.1.structural.mod-config-spec-accept-config"
    const val RULE_SCREEN_RENDER_DIRT_BG = "forge-1.20.1-to-neoforge-1.21.1.structural.screen-render-dirt-background"
    const val RULE_CONFIG_SCREEN_HELPER = "forge-1.20.1-to-neoforge-1.21.1.structural.config-screen-factory-helper"
    const val RULE_MOD_CONFIG_UNLOADING_GUARD = "forge-1.20.1-to-neoforge-1.21.1.structural.mod-config-event-guard-unloading"
    const val RULE_DEFERRED_HOLDER_STREAM_TO_LIST_VARIANCE = "forge-1.20.1-to-neoforge-1.21.1.structural.deferred-holder-stream-to-list-variance"
    const val RULE_FINALIZE_SPAWN_SPAWNER_OWNER = "forge-1.20.1-to-neoforge-1.21.1.structural.finalize-spawn-spawner-owner"

    data class Result(
        val changes: List<Change> = emptyList(),
        val errors: List<String> = emptyList()
    )

    private val LAZY_OPTIONAL_CHAIN_METHODS = setOf("ifPresent", "map", "orElse", "orElseGet", "orElseThrow", "filter", "isPresent")

    fun migrate(pass: StructuralRefactorPass, projectDir: Path, dryRun: Boolean): Result {
        val srcDir = projectDir.resolve("src/main/java")
        val javaFiles = JavaSourceText.walkJavaSourceRoots(srcDir).use { stream ->
            stream.filter { it.extension == "java" }.toList()
        }
        if (javaFiles.isEmpty()) return Result()

        val parser = JavaParser(
            ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
                .setTabSize(1)
        )
        val index = JavaProjectIndex.build(javaFiles)

        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        // Project-level rule: thread IEventBus from @Mod constructor into 0-arg static init() helpers calling FMLJavaModLoadingContext.
        applyModBusInitHelperThreading(pass, parser, javaFiles, dryRun, changes)

        for (file in javaFiles) {
            val original = runCatching { file.readText() }.getOrNull() ?: continue
            var current = original
            val fileChanges = mutableListOf<Change>()

            current = applyHolderGetToValue(parser, file, current, fileChanges)
            current = applyStructureCheckPresence(parser, file, current, fileChanges, errors)
            current = applyCommonHooksGetBurnTime(parser, file, current, fileChanges)
            current = applyEnergyCapabilityAccess(pass, parser, index, file, current, fileChanges)
            current = applyLootTableProviderValidate(parser, file, current, fileChanges)
            current = applyBlockIsPathfindableOverride(parser, index, file, current, fileChanges, errors)
            current = applyWaterloggedCanPlaceLiquidOverride(pass, parser, index, file, current, fileChanges)
            current = applyStaticItemDefaultAttributeModifiers(pass, parser, index, file, current, fileChanges)
            current = applyDeferredEntriesSupplierWildcard(parser, file, current, fileChanges)
            current = applyRecipeProviderCriterionAndSaveAdvancement(pass, parser, file, current, fileChanges)
            current = applyRecipeHolderId(parser, file, current, fileChanges)
            current = applyItemStackIsEdible(parser, index, file, current, fileChanges)
            current = applyProjectileAndCrossbowApis(pass, parser, index, file, current, fileChanges)
            current = applyModConfigSpecSetConfig(parser, file, current, errors)
            current = applyScreenRenderDirtBackground(parser, index, file, current, fileChanges)
            current = applyConfigScreenFactoryHelper(pass, parser, file, current, fileChanges, errors)
            current = applyModConfigEventUnloadingGuard(parser, file, current, fileChanges)
            current = applyDeferredHolderStreamToListVariance(parser, file, current, fileChanges)
            current = applyFinalizeSpawnSpawnerOwner(pass, parser, file, current, fileChanges, errors)

            if (current != original && fileChanges.isNotEmpty()) {
                check(parser.parse(current).isSuccessful) { "LegacyBatch3GenericRules emitted invalid Java: $file" }
                if (!dryRun) file.writeText(current)
                changes.addAll(fileChanges)
            }
        }
        return Result(changes, errors)
    }

    // 1. Holder<T>.get() -> Holder<T>.value()
    private fun applyHolderGetToValue(
        parser: JavaParser,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains(".get()")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var firstLine = Int.MAX_VALUE

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "get" || call.arguments.isNotEmpty()) continue
            val scope = call.scope.orElse(null) ?: continue
            val isProvenHolder = when (scope) {
                is MethodCallExpr -> {
                    if (scope.nameAsString == "structure" && scope.arguments.isEmpty()) {
                        val entryScope = scope.scope.orElse(null)
                        entryScope is NameExpr && resolveLocalOrFieldType(call, entryScope.nameAsString)
                            ?.substringAfterLast('.')?.let { it == "StructureSelectionEntry" } == true
                    } else {
                        false
                    }
                }
                is NameExpr -> {
                    val t = resolveLocalOrFieldType(call, scope.nameAsString)
                    t != null && t.substringBefore('<').substringAfterLast('.') == "Holder"
                }
                else -> false
            }
            if (!isProvenHolder) continue
            val nameRange = call.name.range.orElse(null) ?: continue
            val start = lineColToOffset(lineStarts, nameRange.begin.line, nameRange.begin.column) ?: continue
            val end = lineColToOffset(lineStarts, nameRange.end.line, nameRange.end.column) ?: continue
            if (start <= end && end < source.length) {
                edits += (start..end) to "value"
                if (nameRange.begin.line < firstLine) firstLine = nameRange.begin.line
            }
        }
        if (edits.isEmpty()) return source
        changes += Change(
            file = file,
            line = firstLine,
            description = "Migrate Forge IForgeHolder.get() to vanilla Holder.value()",
            before = "holder.get()",
            after = "holder.value()",
            confidence = Confidence.HIGH,
            ruleId = RULE_HOLDER_GET
        )
        return applyEdits(source, edits)
    }

    // 2. StructureManager.checkStructurePresence(chunkPos, structure, skipKnown) -> add unique in-scope StructurePlacement
    private fun applyStructureCheckPresence(
        parser: JavaParser,
        file: Path,
        source: String,
        changes: MutableList<Change>,
        errors: MutableList<String>
    ): String {
        if (!source.contains("checkStructurePresence(")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var firstLine = Int.MAX_VALUE

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "checkStructurePresence" || call.arguments.size != 3) continue
            val scopeText = call.scope.map { it.toString() }.orElse("")
            val isStructureManager = scopeText.endsWith("structureManager()") ||
                (call.scope.orElse(null) is NameExpr &&
                    resolveLocalOrFieldType(call, (call.scope.get() as NameExpr).nameAsString)
                        ?.substringAfterLast('.') == "StructureManager")
            if (!isStructureManager) continue

            val placementCandidates = findInScopeNamesOfType(call, "StructurePlacement")
            if (placementCandidates.size != 1) {
                val line = call.begin.map { it.line }.orElse(1)
                errors += "[AMBIGUOUS_TARGET] $file:$line checkStructurePresence requires StructurePlacement (found ${placementCandidates.size} candidates in scope) ($RULE_STRUCTURE_PRESENCE)"
                continue
            }
            val placementName = placementCandidates.single()
            val arg2Range = call.arguments[1].range.orElse(null) ?: continue
            val insertAt = lineColToOffset(lineStarts, arg2Range.end.line, arg2Range.end.column)?.plus(1) ?: continue
            if (insertAt <= source.length) {
                edits += (insertAt until insertAt) to ", $placementName"
                val line = call.begin.map { it.line }.orElse(1)
                if (line < firstLine) firstLine = line
            }
        }
        if (edits.isEmpty()) return source
        changes += Change(
            file = file,
            line = firstLine,
            description = "Pass in-scope StructurePlacement into StructureManager.checkStructurePresence",
            before = "checkStructurePresence(chunkPos, structure, skipKnown)",
            after = "checkStructurePresence(chunkPos, structure, placement, skipKnown)",
            confidence = Confidence.HIGH,
            ruleId = RULE_STRUCTURE_PRESENCE
        )
        return applyEdits(source, edits)
    }

    // 3. CommonHooks.getBurnTime(stack, recipeType) -> stack.getBurnTime(recipeType)
    private fun applyCommonHooksGetBurnTime(
        parser: JavaParser,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains("CommonHooks.getBurnTime(")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var firstLine = Int.MAX_VALUE

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getBurnTime" || call.arguments.size != 2) continue
            val scope = call.scope.map { it.toString().substringAfterLast('.') }.orElse("")
            if (scope != "CommonHooks") continue
            val range = call.range.orElse(null) ?: continue
            val start = lineColToOffset(lineStarts, range.begin.line, range.begin.column) ?: continue
            val end = lineColToOffset(lineStarts, range.end.line, range.end.column) ?: continue
            val stackExpr = call.arguments[0]
            val recipeTypeExpr = call.arguments[1]
            val stackText = sliceNode(source, lineStarts, stackExpr) ?: stackExpr.toString()
            val recipeText = sliceNode(source, lineStarts, recipeTypeExpr) ?: recipeTypeExpr.toString()
            val receiver = if (stackExpr is NameExpr || stackExpr is FieldAccessExpr || stackExpr is MethodCallExpr) {
                stackText
            } else {
                "($stackText)"
            }
            edits += (start..end) to "$receiver.getBurnTime($recipeText)"
            if (range.begin.line < firstLine) firstLine = range.begin.line
        }
        if (edits.isEmpty()) return source
        changes += Change(
            file = file,
            line = firstLine,
            description = "Migrate CommonHooks.getBurnTime(stack, recipeType) to ItemStack.getBurnTime(recipeType)",
            before = "CommonHooks.getBurnTime(stack, recipeType)",
            after = "stack.getBurnTime(recipeType)",
            confidence = Confidence.HIGH,
            ruleId = RULE_BURN_TIME
        )
        return applyEdits(source, edits)
    }

    // 4. Capabilities.ENERGY on ItemStack / BlockEntity (`this`)
    private fun applyEnergyCapabilityAccess(
        pass: StructuralRefactorPass,
        parser: JavaParser,
        index: JavaProjectIndex,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains("Capabilities.ENERGY")) return source
        var current = source
        var changed = false
        var firstLine = Int.MAX_VALUE

        // Loop innermost-first so nested `this.getCapability(Capabilities.ENERGY).ifPresent(... stack.getCapability(Capabilities.ENERGY).ifPresent(...))`
        // both migrate cleanly without overlapping ranges.
        while (true) {
            val unit = parser.parse(current).result.orElse(null) ?: break
            val lineStarts = computeLineStartOffsets(current)
            val energyCalls = unit.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "getCapability" &&
                    call.arguments.size in 1..2 &&
                    call.arguments[0].toString().let { it == "Capabilities.ENERGY" || it.endsWith(".Capabilities.ENERGY") }
            }
            // Pick deepest (innermost) eligible call first
            val target = energyCalls
                .sortedByDescending { nodeDepth(it) }
                .firstOrNull { call -> resolveEnergyCapReceiverKind(call, index) != EnergyReceiverKind.UNKNOWN }
                ?: break

            val kind = resolveEnergyCapReceiverKind(target, index)
            val callRange = target.range.orElse(null) ?: break
            val start = lineColToOffset(lineStarts, callRange.begin.line, callRange.begin.column) ?: break
            val end = lineColToOffset(lineStarts, callRange.end.line, callRange.end.column) ?: break
            val parentCall = target.parentNode.orElse(null) as? MethodCallExpr
            val isChainedLazyOptional = parentCall != null &&
                parentCall.scope.orElse(null) === target &&
                parentCall.nameAsString in LAZY_OPTIONAL_CHAIN_METHODS

            val baseLookup = when (kind) {
                EnergyReceiverKind.ITEM_STACK -> {
                    val recv = target.scope.orElse(null) ?: break
                    val recvText = sliceNode(current, lineStarts, recv) ?: recv.toString()
                    "$recvText.getCapability(Capabilities.EnergyStorage.ITEM)"
                }
                EnergyReceiverKind.BLOCK_ENTITY_THIS -> {
                    val sideArg = if (target.arguments.size == 2) {
                        sliceNode(current, lineStarts, target.arguments[1]) ?: target.arguments[1].toString()
                    } else {
                        "null"
                    }
                    "(this.getLevel() != null ? this.getLevel().getCapability(Capabilities.EnergyStorage.BLOCK, this.getBlockPos(), $sideArg) : null)"
                }
                EnergyReceiverKind.UNKNOWN -> break
            }
            val replacement = if (isChainedLazyOptional) {
                "java.util.Optional.ofNullable($baseLookup)"
            } else {
                baseLookup
            }
            current = current.replaceRange(start..end, replacement)
            changed = true
            if (callRange.begin.line < firstLine) firstLine = callRange.begin.line
        }

        if (!changed) return source
        current = pass.addImportIfMissing(current, "net.neoforged.neoforge.capabilities.Capabilities")
        changes += Change(
            file = file,
            line = firstLine,
            description = "Migrate Capabilities.ENERGY lookups to Capabilities.EnergyStorage.ITEM / BLOCK",
            before = "getCapability(Capabilities.ENERGY)",
            after = "getCapability(Capabilities.EnergyStorage.ITEM / BLOCK)",
            confidence = Confidence.HIGH,
            ruleId = RULE_ENERGY_CAP
        )
        return current
    }

    private enum class EnergyReceiverKind { ITEM_STACK, BLOCK_ENTITY_THIS, UNKNOWN }

    private fun resolveEnergyCapReceiverKind(call: MethodCallExpr, index: JavaProjectIndex): EnergyReceiverKind {
        val scope = call.scope.orElse(null)
        if (scope == null || scope is ThisExpr) {
            val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return EnergyReceiverKind.UNKNOWN
            return if (inheritsFromAny(enclosing, index, setOf("BlockEntity", "BaseContainerBlockEntity", "RandomizableContainerBlockEntity"))) {
                EnergyReceiverKind.BLOCK_ENTITY_THIS
            } else {
                EnergyReceiverKind.UNKNOWN
            }
        }
        if (scope is NameExpr) {
            val typeName = resolveLocalOrFieldType(call, scope.nameAsString)?.substringBefore('<')?.substringAfterLast('.')
            if (typeName == "ItemStack") return EnergyReceiverKind.ITEM_STACK
        }
        return EnergyReceiverKind.UNKNOWN
    }

    // 5. LootTableProvider#validate legacy `map.forEach(... new LootDataId<...>(...))` -> super.validate(...)
    private fun applyLootTableProviderValidate(
        parser: JavaParser,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains("LootTableProvider") || !source.contains("LootDataId")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var firstLine = Int.MAX_VALUE

        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.extendedTypes.none { it.nameAsString == "LootTableProvider" }) continue
            for (method in cls.methods) {
                if (method.nameAsString != "validate" || method.parameters.size != 3) continue
                val p0Type = method.parameters[0].typeAsString.substringBefore('<').substringAfterLast('.')
                val p1Type = method.parameters[1].typeAsString.substringBefore('<').substringAfterLast('.')
                val p2Type = method.parameters[2].typeAsString.substringBefore('<').substringAfterLast('.')
                if (p0Type != "WritableRegistry" || p1Type != "ValidationContext" || p2Type != "Collector") continue
                val body = method.body.orElse(null) ?: continue
                if (body.statements.size != 1) continue
                val stmt = body.statements[0]
                val stmtText = stmt.toString()
                if (!stmtText.contains("map.forEach(") || !stmtText.contains("LootDataId")) continue
                val stmtRange = stmt.range.orElse(null) ?: continue
                val start = lineColToOffset(lineStarts, stmtRange.begin.line, stmtRange.begin.column) ?: continue
                val end = lineColToOffset(lineStarts, stmtRange.end.line, stmtRange.end.column) ?: continue
                val p0 = method.parameters[0].nameAsString
                val p1 = method.parameters[1].nameAsString
                val p2 = method.parameters[2].nameAsString
                edits += (start..end) to "super.validate($p0, $p1, $p2);"
                if (stmtRange.begin.line < firstLine) firstLine = stmtRange.begin.line
            }
        }
        if (edits.isEmpty()) return source
        changes += Change(
            file = file,
            line = firstLine,
            description = "Replace legacy 1.20.1 LootTableProvider.validate map.forEach(LootDataId) body with super.validate(...)",
            before = "map.forEach((name, table) -> table.validate(... new LootDataId<>(...)))",
            after = "super.validate(reg, ctx, collector);",
            confidence = Confidence.HIGH,
            ruleId = RULE_LOOT_VALIDATE
        )
        return applyEdits(source, edits)
    }

    // 6. BlockBehaviour#isPathfindable(BlockState, BlockGetter, BlockPos, PathComputationType) -> (BlockState, PathComputationType)
    private fun applyBlockIsPathfindableOverride(
        parser: JavaParser,
        index: JavaProjectIndex,
        file: Path,
        source: String,
        changes: MutableList<Change>,
        errors: MutableList<String>
    ): String {
        if (!source.contains("isPathfindable(")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var firstLine = Int.MAX_VALUE

        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!inheritsFromAny(cls, index, setOf("Block", "BlockBehaviour", "HorizontalDirectionalBlock", "DirectionalBlock", "RotatedPillarBlock", "SlabBlock", "StairBlock", "FenceBlock", "WallBlock"))) continue
            for (method in cls.methods) {
                if (method.nameAsString != "isPathfindable" || method.parameters.size != 4) continue
                val t0 = method.parameters[0].typeAsString.substringAfterLast('.')
                val t1 = method.parameters[1].typeAsString.substringAfterLast('.')
                val t2 = method.parameters[2].typeAsString.substringAfterLast('.')
                val t3 = method.parameters[3].typeAsString.substringAfterLast('.')
                if (t0 != "BlockState" || t1 != "BlockGetter" || t2 != "BlockPos" || t3 != "PathComputationType") continue

                val body = method.body.orElse(null) ?: continue
                val levelParam = method.parameters[1].nameAsString
                val posParam = method.parameters[2].nameAsString
                val usedNames = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                if (levelParam in usedNames || posParam in usedNames) {
                    val line = method.begin.map { it.line }.orElse(1)
                    errors += "[NON_LOSSLESS_FEATURE] $file:$line isPathfindable override uses removed BlockGetter/BlockPos parameters ($levelParam/$posParam) ($RULE_IS_PATHFINDABLE)"
                    continue
                }
                val p0Text = sliceNode(source, lineStarts, method.parameters[0]) ?: method.parameters[0].toString()
                val p3Text = sliceNode(source, lineStarts, method.parameters[3]) ?: method.parameters[3].toString()
                val firstParamRange = method.parameters[0].range.orElse(null) ?: continue
                val lastParamRange = method.parameters[3].range.orElse(null) ?: continue
                val start = lineColToOffset(lineStarts, firstParamRange.begin.line, firstParamRange.begin.column) ?: continue
                val end = lineColToOffset(lineStarts, lastParamRange.end.line, lastParamRange.end.column) ?: continue
                edits += (start..end) to "$p0Text, $p3Text"
                val line = method.begin.map { it.line }.orElse(1)
                if (line < firstLine) firstLine = line
            }
        }
        if (edits.isEmpty()) return source
        changes += Change(
            file = file,
            line = firstLine,
            description = "Migrate BlockBehaviour.isPathfindable(BlockState, BlockGetter, BlockPos, PathComputationType) to 1.21.1 2-arg signature",
            before = "isPathfindable(BlockState, BlockGetter, BlockPos, PathComputationType)",
            after = "isPathfindable(BlockState, PathComputationType)",
            confidence = Confidence.HIGH,
            ruleId = RULE_IS_PATHFINDABLE
        )
        return applyEdits(source, edits)
    }

    // 7. SimpleWaterloggedBlock / LiquidBlockContainer 4-arg canPlaceLiquid -> 5-arg with @Nullable Player
    private fun applyWaterloggedCanPlaceLiquidOverride(
        pass: StructuralRefactorPass,
        parser: JavaParser,
        index: JavaProjectIndex,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains("canPlaceLiquid(")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var firstLine = Int.MAX_VALUE

        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!inheritsFromAny(cls, index, setOf("SimpleWaterloggedBlock", "LiquidBlockContainer"))) continue
            for (method in cls.methods) {
                if (method.nameAsString != "canPlaceLiquid") continue
                val playerParamName: String
                if (method.parameters.size == 4 &&
                    method.parameters[0].typeAsString.substringAfterLast('.') == "BlockGetter" &&
                    method.parameters[1].typeAsString.substringAfterLast('.') == "BlockPos" &&
                    method.parameters[2].typeAsString.substringAfterLast('.') == "BlockState" &&
                    method.parameters[3].typeAsString.substringAfterLast('.') == "Fluid"
                ) {
                    val p0Range = method.parameters[0].range.orElse(null) ?: continue
                    val p0Start = lineColToOffset(lineStarts, p0Range.begin.line, p0Range.begin.column) ?: continue
                    playerParamName = "modporterPlayer"
                    edits += (p0Start until p0Start) to "@javax.annotation.Nullable Player $playerParamName, "
                    val line = method.begin.map { it.line }.orElse(1)
                    if (line < firstLine) firstLine = line
                } else if (method.parameters.size == 5 &&
                    method.parameters[0].typeAsString.substringAfterLast('.') == "Player" &&
                    method.parameters[1].typeAsString.substringAfterLast('.') == "BlockGetter" &&
                    method.parameters[2].typeAsString.substringAfterLast('.') == "BlockPos" &&
                    method.parameters[3].typeAsString.substringAfterLast('.') == "BlockState" &&
                    method.parameters[4].typeAsString.substringAfterLast('.') == "Fluid"
                ) {
                    playerParamName = method.parameters[0].nameAsString
                } else {
                    continue
                }

                val body = method.body.orElse(null) ?: continue
                for (call in body.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "canPlaceLiquid" || call.arguments.size != 4) continue
                    val scopeText = call.scope.map { it.toString() }.orElse("")
                    if (scopeText == "super" || scopeText.endsWith(".super")) {
                        val a0Range = call.arguments[0].range.orElse(null) ?: continue
                        val a0Start = lineColToOffset(lineStarts, a0Range.begin.line, a0Range.begin.column) ?: continue
                        edits += (a0Start until a0Start) to "$playerParamName, "
                        val line = call.begin.map { it.line }.orElse(1)
                        if (line < firstLine) firstLine = line
                    }
                }
            }
        }
        if (edits.isEmpty()) return source
        var updated = applyEdits(source, edits)
        updated = pass.addImportIfMissing(updated, "net.minecraft.world.entity.player.Player")
        changes += Change(
            file = file,
            line = firstLine,
            description = "Migrate 4-arg SimpleWaterloggedBlock/LiquidBlockContainer.canPlaceLiquid override to 1.21.1 5-arg signature with @Nullable Player",
            before = "canPlaceLiquid(BlockGetter, BlockPos, BlockState, Fluid)",
            after = "canPlaceLiquid(@Nullable Player, BlockGetter, BlockPos, BlockState, Fluid)",
            confidence = Confidence.HIGH,
            ruleId = RULE_CAN_PLACE_LIQUID
        )
        return updated
    }

    // 8. Item subclass static Multimap<Attribute, AttributeModifier> + getDefaultAttributeModifiers(EquipmentSlot)
    private fun applyStaticItemDefaultAttributeModifiers(
        pass: StructuralRefactorPass,
        parser: JavaParser,
        index: JavaProjectIndex,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains("getDefaultAttributeModifiers") || !source.contains("ImmutableMultimap.builder()")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var firstLine = Int.MAX_VALUE

        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!inheritsFromAny(cls, index, setOf("Item", "BlockItem", "TieredItem", "DiggerItem", "SwordItem"))) continue
            val overrideMethod = cls.methods.firstOrNull { m ->
                m.nameAsString == "getDefaultAttributeModifiers" &&
                    m.parameters.size == 1 &&
                    m.parameters[0].typeAsString.substringAfterLast('.') == "EquipmentSlot" &&
                    m.typeAsString.contains("Multimap")
            } ?: continue
            val slotParam = overrideMethod.parameters[0].nameAsString
            val body = overrideMethod.body.orElse(null) ?: continue
            if (body.statements.size != 1) continue
            val retStmt = body.statements[0] as? ReturnStmt ?: continue
            val condExpr = retStmt.expression.orElse(null) as? ConditionalExpr ?: continue
            val binCond = condExpr.condition as? BinaryExpr ?: continue
            if (binCond.operator != BinaryExpr.Operator.EQUALS) continue

            val slotConstant = extractSlotComparisonConstant(binCond, slotParam) ?: continue
            val fieldExpr = condExpr.thenExpr as? NameExpr ?: continue
            val fieldName = fieldExpr.nameAsString
            val elseText = condExpr.elseExpr.toString()
            if (!elseText.contains("super.getDefaultAttributeModifiers($slotParam)")) continue

            val fieldDecl = cls.fields.firstOrNull { f ->
                f.variables.any { it.nameAsString == fieldName } && f.elementType.asString().contains("Multimap")
            } ?: continue

            val ctor = cls.constructors.firstOrNull { c ->
                c.body.toString().contains("ImmutableMultimap.builder()") &&
                    c.body.toString().contains("$fieldName =")
            } ?: continue

            val builderVar = ctor.body.findAll(VariableDeclarator::class.java).firstOrNull { v ->
                v.initializer.map { it.toString().contains("ImmutableMultimap.builder()") }.orElse(false)
            } ?: continue
            val builderName = builderVar.nameAsString
            val builderDeclExpr = builderVar.parentNode.orElse(null) as? VariableDeclarationExpr ?: continue

            val putCalls = ctor.body.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "put" &&
                    call.arguments.size == 2 &&
                    call.scope.map { it.toString() }.orElse("") == builderName
            }
            if (putCalls.isEmpty()) continue

            // Edit 1: builder declaration -> ItemAttributeModifiers.Builder <builderName> = ItemAttributeModifiers.builder()
            val builderDeclRange = builderDeclExpr.range.orElse(null) ?: continue
            val bStart = lineColToOffset(lineStarts, builderDeclRange.begin.line, builderDeclRange.begin.column) ?: continue
            val bEnd = lineColToOffset(lineStarts, builderDeclRange.end.line, builderDeclRange.end.column) ?: continue
            edits += (bStart..bEnd) to "ItemAttributeModifiers.Builder $builderName = ItemAttributeModifiers.builder()"

            // Edit 2: each builder.put(attr, new AttributeModifier(...)) -> builder.add(attr, new AttributeModifier(...), EquipmentSlotGroup.<SLOT>)
            for (put in putCalls) {
                val pRange = put.range.orElse(null) ?: continue
                val pStart = lineColToOffset(lineStarts, pRange.begin.line, pRange.begin.column) ?: continue
                val pEnd = lineColToOffset(lineStarts, pRange.end.line, pRange.end.column) ?: continue
                val attrText = sliceNode(source, lineStarts, put.arguments[0]) ?: put.arguments[0].toString()
                var modText = sliceNode(source, lineStarts, put.arguments[1]) ?: put.arguments[1].toString()
                // Normalize legacy 4-arg AttributeModifier(BASE_ATTACK_*_UUID, "desc", amount, Operation.ADDITION) if not yet migrated
                modText = normalizeLegacyAttributeModifierCtor(modText)
                edits += (pStart..pEnd) to "$builderName.add($attrText, $modText, EquipmentSlotGroup.$slotConstant)"
            }

            // Edit 3: field type Multimap<...> -> ItemAttributeModifiers
            val fieldTypeRange = fieldDecl.elementType.range.orElse(null) ?: continue
            val fStart = lineColToOffset(lineStarts, fieldTypeRange.begin.line, fieldTypeRange.begin.column) ?: continue
            val fEnd = lineColToOffset(lineStarts, fieldTypeRange.end.line, fieldTypeRange.end.column) ?: continue
            edits += (fStart..fEnd) to "ItemAttributeModifiers"

            // Edit 4: override method -> getDefaultAttributeModifiers(ItemStack stack) { return <fieldName>; }
            val mTypeRange = overrideMethod.type.range.orElse(null) ?: continue
            val mtStart = lineColToOffset(lineStarts, mTypeRange.begin.line, mTypeRange.begin.column) ?: continue
            val mtEnd = lineColToOffset(lineStarts, mTypeRange.end.line, mTypeRange.end.column) ?: continue
            edits += (mtStart..mtEnd) to "ItemAttributeModifiers"

            val mpRange = overrideMethod.parameters[0].range.orElse(null) ?: continue
            val mpStart = lineColToOffset(lineStarts, mpRange.begin.line, mpRange.begin.column) ?: continue
            val mpEnd = lineColToOffset(lineStarts, mpRange.end.line, mpRange.end.column) ?: continue
            edits += (mpStart..mpEnd) to "ItemStack stack"

            val retExprRange = condExpr.range.orElse(null) ?: continue
            val rStart = lineColToOffset(lineStarts, retExprRange.begin.line, retExprRange.begin.column) ?: continue
            val rEnd = lineColToOffset(lineStarts, retExprRange.end.line, retExprRange.end.column) ?: continue
            edits += (rStart..rEnd) to fieldName

            val line = overrideMethod.begin.map { it.line }.orElse(1)
            if (line < firstLine) firstLine = line
        }

        if (edits.isEmpty()) return source
        var updated = applyEdits(source, edits)
        updated = pass.addImportIfMissing(updated, "net.minecraft.world.entity.EquipmentSlotGroup")
        updated = pass.addImportIfMissing(updated, "net.minecraft.world.item.ItemStack")
        updated = pass.addImportIfMissing(updated, "net.minecraft.world.item.component.ItemAttributeModifiers")
        val masked = pass.maskJavaCommentsAndLiterals(updated)
        for ((simple, fqn) in listOf(
            "ImmutableMultimap" to "com.google.common.collect.ImmutableMultimap",
            "Multimap" to "com.google.common.collect.Multimap",
            "EquipmentSlot" to "net.minecraft.world.entity.EquipmentSlot",
            "Attribute" to "net.minecraft.world.entity.ai.attributes.Attribute"
        )) {
            if (!Regex("""\b${Regex.escape(simple)}\b""").containsMatchIn(pass.removeImportIfPresent(masked, fqn))) {
                updated = pass.removeImportIfPresent(updated, fqn)
            }
        }
        changes += Change(
            file = file,
            line = firstLine,
            description = "Migrate Item static Multimap getDefaultAttributeModifiers(EquipmentSlot) to ItemAttributeModifiers",
            before = "Multimap<Attribute, AttributeModifier> getDefaultAttributeModifiers(EquipmentSlot)",
            after = "ItemAttributeModifiers getDefaultAttributeModifiers(ItemStack)",
            confidence = Confidence.HIGH,
            ruleId = RULE_ITEM_STATIC_ATTRS
        )
        return updated
    }

    private fun extractSlotComparisonConstant(bin: BinaryExpr, slotParam: String): String? {
        val left = bin.left.toString().trim()
        val right = bin.right.toString().trim()
        val other = when {
            left == slotParam -> right
            right == slotParam -> left
            else -> return null
        }
        val m = Regex("""^(?:EquipmentSlot\.)(MAINHAND|OFFHAND|HEAD|CHEST|LEGS|FEET|BODY)$""").find(other) ?: return null
        return m.groupValues[1]
    }

    private fun normalizeLegacyAttributeModifierCtor(modText: String): String {
        var result = modText
        val m = Regex(
            """new\s+AttributeModifier\s*\(\s*(BASE_ATTACK_DAMAGE_UUID|BASE_ATTACK_SPEED_UUID)\s*,\s*"[^"]*"\s*,\s*([^,]+?)\s*,\s*(?:AttributeModifier\.Operation\.)?(ADDITION|MULTIPLY_BASE|MULTIPLY_TOTAL|ADD_VALUE|ADD_MULTIPLIED_BASE|ADD_MULTIPLIED_TOTAL)\s*\)"""
        ).find(result)
        if (m != null) {
            val idConst = if (m.groupValues[1] == "BASE_ATTACK_DAMAGE_UUID") "BASE_ATTACK_DAMAGE_ID" else "BASE_ATTACK_SPEED_ID"
            val opConst = when (m.groupValues[3]) {
                "ADDITION" -> "ADD_VALUE"
                "MULTIPLY_BASE" -> "ADD_MULTIPLIED_BASE"
                "MULTIPLY_TOTAL" -> "ADD_MULTIPLIED_TOTAL"
                else -> m.groupValues[3]
            }
            result = result.replaceRange(
                m.range,
                "new AttributeModifier($idConst, ${m.groupValues[2].trim()}, AttributeModifier.Operation.$opConst)"
            )
        }
        return result
    }

    // 9. <reg>.getEntries().forEach(this::<helper>) where helper takes Supplier<T> -> Supplier<? extends T>
    private fun applyDeferredEntriesSupplierWildcard(
        parser: JavaParser,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains(".getEntries()") || !source.contains("Supplier<")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var firstLine = Int.MAX_VALUE

        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val referencedHelpers = linkedSetOf<String>()
            for (call in cls.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "forEach" || call.arguments.size != 1) continue
                val scopeText = call.scope.map { it.toString() }.orElse("")
                if (!scopeText.endsWith(".getEntries()")) continue
                val ref = call.arguments[0] as? MethodReferenceExpr ?: continue
                if (ref.scope is ThisExpr) referencedHelpers += ref.identifier
            }
            if (referencedHelpers.isEmpty()) continue
            for (method in cls.methods) {
                if (method.nameAsString !in referencedHelpers || method.parameters.size != 1) continue
                val param = method.parameters[0]
                val paramType = param.type as? ClassOrInterfaceType ?: continue
                if (paramType.nameAsString != "Supplier") continue
                val typeArgs = paramType.typeArguments.orElse(null) ?: continue
                if (typeArgs.size != 1) continue
                val inner = typeArgs[0]
                if (inner.isWildcardType) continue
                val innerRange = inner.range.orElse(null) ?: continue
                val start = lineColToOffset(lineStarts, innerRange.begin.line, innerRange.begin.column) ?: continue
                val end = lineColToOffset(lineStarts, innerRange.end.line, innerRange.end.column) ?: continue
                val innerText = sliceNode(source, lineStarts, inner) ?: inner.toString()
                edits += (start..end) to "? extends $innerText"
                if (innerRange.begin.line < firstLine) firstLine = innerRange.begin.line
            }
        }
        if (edits.isEmpty()) return source
        changes += Change(
            file = file,
            line = firstLine,
            description = "Widen Supplier<T> helper parameter to Supplier<? extends T> for DeferredRegister.getEntries().forEach(...)",
            before = "Supplier<T>",
            after = "Supplier<? extends T>",
            confidence = Confidence.HIGH,
            ruleId = RULE_ENTRIES_SUPPLIER
        )
        return applyEdits(source, edits)
    }

    // 10. RecipeProvider: InventoryChangeTrigger.TriggerInstance X = has(...) -> Criterion<...>,
    //     and drop @Override on removed no-op saveAdvancement(...) returning null.
    private fun applyRecipeProviderCriterionAndSaveAdvancement(
        pass: StructuralRefactorPass,
        parser: JavaParser,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains("RecipeProvider") && !source.contains("RecipeBuilder")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        if (unit.findAll(ClassOrInterfaceDeclaration::class.java).none { cls ->
                cls.extendedTypes.any { it.nameAsString in setOf("RecipeProvider", "ShapedRecipeBuilder", "ShapelessRecipeBuilder") }
            }
        ) {
            return source
        }
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var needsCriterionImport = false
        var firstLine = Int.MAX_VALUE

        for (field in unit.findAll(FieldDeclaration::class.java)) {
            val typeStr = field.elementType.asString()
            if (typeStr != "InventoryChangeTrigger.TriggerInstance" && typeStr != "TriggerInstance") continue
            val initializedByHas = field.variables.all { v ->
                val init = v.initializer.orElse(null) as? MethodCallExpr ?: return@all false
                init.nameAsString == "has" || init.nameAsString == "inventoryTrigger"
            }
            if (!initializedByHas) continue
            val tRange = field.elementType.range.orElse(null) ?: continue
            val start = lineColToOffset(lineStarts, tRange.begin.line, tRange.begin.column) ?: continue
            val end = lineColToOffset(lineStarts, tRange.end.line, tRange.end.column) ?: continue
            edits += (start..end) to "Criterion<$typeStr>"
            needsCriterionImport = true
            if (tRange.begin.line < firstLine) firstLine = tRange.begin.line
        }

        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "saveAdvancement" || method.parameters.size != 3) continue
            val overrideAnn = method.annotations.firstOrNull { it.nameAsString == "Override" } ?: continue
            val body = method.body.orElse(null) ?: continue
            if (body.statements.size != 1) continue
            val ret = body.statements[0] as? ReturnStmt ?: continue
            val retExpr = ret.expression.map { it.toString().trim() }.orElse("")
            if (retExpr != "null" && retExpr != "CompletableFuture.completedFuture(null)") continue
            val annRange = overrideAnn.range.orElse(null) ?: continue
            val start = lineColToOffset(lineStarts, annRange.begin.line, annRange.begin.column) ?: continue
            var end = lineColToOffset(lineStarts, annRange.end.line, annRange.end.column) ?: continue
            if (end + 1 < source.length && source[end + 1] == '\r') end++
            if (end + 1 < source.length && source[end + 1] == '\n') end++
            edits += (start..end) to ""
            if (annRange.begin.line < firstLine) firstLine = annRange.begin.line
        }

        if (edits.isEmpty()) return source
        var updated = applyEdits(source, edits)
        if (needsCriterionImport) {
            updated = pass.addImportIfMissing(updated, "net.minecraft.advancements.Criterion")
        }
        changes += Change(
            file = file,
            line = firstLine,
            description = "Migrate RecipeProvider TriggerInstance has(...) fields to Criterion<...> and remove @Override on removed no-op saveAdvancement",
            before = "InventoryChangeTrigger.TriggerInstance = has(...) / @Override saveAdvancement",
            after = "Criterion<InventoryChangeTrigger.TriggerInstance> = has(...)",
            confidence = Confidence.HIGH,
            ruleId = RULE_RECIPE_CRITERION
        )
        return updated
    }

    // 11. RecipeManager.getRecipes() collections hold RecipeHolder<?> -> recipe.id() instead of recipe.getId()
    private fun applyRecipeHolderId(
        parser: JavaParser,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains("getRecipeManager().getRecipes()") || !source.contains(".getId()")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var firstLine = Int.MAX_VALUE

        for (method in unit.findAll(CallableDeclaration::class.java)) {
            val recipeCollectionVars = linkedSetOf<String>()
            for (v in method.findAll(VariableDeclarator::class.java)) {
                val init = v.initializer.map { it.toString() }.orElse("")
                if (init.contains("getRecipeManager().getRecipes()")) {
                    recipeCollectionVars += v.nameAsString
                }
            }
            if (recipeCollectionVars.isEmpty()) continue

            for (call in method.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString !in setOf("removeIf", "forEach", "filter", "map", "anyMatch", "allMatch", "noneMatch")) continue
                val scopeText = call.scope.map { it.toString() }.orElse("")
                val matchesCollection = recipeCollectionVars.any { v ->
                    scopeText == v || scopeText.startsWith("$v.")
                }
                if (!matchesCollection) continue
                for (rawArg in call.arguments) {
                    var unwrapped: Expression = rawArg
                    while (unwrapped is EnclosedExpr) {
                        unwrapped = unwrapped.inner
                    }
                    val lambda = unwrapped as? LambdaExpr ?: continue
                    if (lambda.parameters.size != 1) continue
                    val paramName = lambda.parameters[0].nameAsString
                    for (innerCall in lambda.body.findAll(MethodCallExpr::class.java)) {
                        if (innerCall.nameAsString != "getId" || innerCall.arguments.isNotEmpty()) continue
                        if (innerCall.scope.map { it.toString() }.orElse("") != paramName) continue
                        val nr = innerCall.name.range.orElse(null) ?: continue
                        val start = lineColToOffset(lineStarts, nr.begin.line, nr.begin.column) ?: continue
                        val end = lineColToOffset(lineStarts, nr.end.line, nr.end.column) ?: continue
                        edits += (start..end) to "id"
                        if (nr.begin.line < firstLine) firstLine = nr.begin.line
                    }
                }
            }

            for (loop in method.findAll(ForEachStmt::class.java)) {
                val iter = loop.iterable.toString().trim()
                if (iter !in recipeCollectionVars) continue
                val elemName = loop.variable.variables.firstOrNull()?.nameAsString ?: continue
                for (innerCall in loop.body.findAll(MethodCallExpr::class.java)) {
                    if (innerCall.nameAsString != "getId" || innerCall.arguments.isNotEmpty()) continue
                    if (innerCall.scope.map { it.toString() }.orElse("") != elemName) continue
                    val nr = innerCall.name.range.orElse(null) ?: continue
                    val start = lineColToOffset(lineStarts, nr.begin.line, nr.begin.column) ?: continue
                    val end = lineColToOffset(lineStarts, nr.end.line, nr.end.column) ?: continue
                    edits += (start..end) to "id"
                    if (nr.begin.line < firstLine) firstLine = nr.begin.line
                }
            }
        }

        if (edits.isEmpty()) return source
        changes += Change(
            file = file,
            line = firstLine,
            description = "Migrate RecipeHolder.getId() to RecipeHolder.id() on RecipeManager.getRecipes() collections",
            before = "recipe.getId()",
            after = "recipe.id()",
            confidence = Confidence.HIGH,
            ruleId = RULE_RECIPE_HOLDER_ID
        )
        return applyEdits(source, edits)
    }

    // 12. ItemStack#isEdible() -> stack.getFoodProperties(null) != null (SDK-verified IItemStackExtension#getFoodProperties)
    private fun applyItemStackIsEdible(
        parser: JavaParser,
        index: JavaProjectIndex,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains(".isEdible()")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var firstLine = Int.MAX_VALUE

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "isEdible" || call.arguments.isNotEmpty()) continue
            val scope = call.scope.orElse(null) ?: continue
            val isItemStack = when (scope) {
                is NameExpr -> resolveLocalOrFieldType(call, scope.nameAsString)?.substringBefore('<')?.substringAfterLast('.') == "ItemStack"
                is FieldAccessExpr -> {
                    val fieldName = scope.nameAsString
                    val recv = scope.scope
                    if (recv is ThisExpr) {
                        val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        fieldName == "useItem" && enclosing != null && inheritsFromAny(enclosing, index, setOf("LivingEntity", "Mob", "PathfinderMob", "Monster", "Villager", "AbstractVillager", "Player")) ||
                            resolveLocalOrFieldType(call, fieldName)?.substringBefore('<')?.substringAfterLast('.') == "ItemStack"
                    } else {
                        false
                    }
                }
                else -> false
            }
            if (!isItemStack) continue
            val range = call.range.orElse(null) ?: continue
            val start = lineColToOffset(lineStarts, range.begin.line, range.begin.column) ?: continue
            val end = lineColToOffset(lineStarts, range.end.line, range.end.column) ?: continue
            val scopeText = sliceNode(source, lineStarts, scope) ?: scope.toString()
            edits += (start..end) to "($scopeText.getFoodProperties(null) != null)"
            if (range.begin.line < firstLine) firstLine = range.begin.line
        }
        if (edits.isEmpty()) return source
        changes += Change(
            file = file,
            line = firstLine,
            description = "Migrate removed ItemStack.isEdible() to (stack.getFoodProperties(null) != null)",
            before = "stack.isEdible()",
            after = "(stack.getFoodProperties(null) != null)",
            confidence = Confidence.HIGH,
            ruleId = RULE_ITEM_STACK_IS_EDIBLE
        )
        return applyEdits(source, edits)
    }

    // 13. ProjectileUtil.getMobArrow (3->4 args), CrossbowItem.performShooting (6->7 args),
    //     CrossbowItem.setCharged(stack, false) -> DataComponents.CHARGED_PROJECTILES,
    //     CrossbowItem.getChargeDuration(stack) -> getChargeDuration(stack, living)
    private fun applyProjectileAndCrossbowApis(
        pass: StructuralRefactorPass,
        parser: JavaParser,
        index: JavaProjectIndex,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains("getMobArrow(") &&
            !source.contains("performShooting(") &&
            !source.contains("setCharged(") &&
            !source.contains("getChargeDuration(")
        ) {
            return source
        }
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var needsDataComponents = false
        var needsChargedProjectiles = false
        var firstLine = Int.MAX_VALUE

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val scopeSimple = call.scope.map { it.toString().substringAfterLast('.') }.orElse("")
            when {
                call.nameAsString == "getMobArrow" && scopeSimple == "ProjectileUtil" && call.arguments.size == 3 -> {
                    val lastRange = call.arguments[2].range.orElse(null) ?: continue
                    val insertAt = lineColToOffset(lineStarts, lastRange.end.line, lastRange.end.column)?.plus(1) ?: continue
                    edits += (insertAt until insertAt) to ", null"
                    val line = call.begin.map { it.line }.orElse(1)
                    if (line < firstLine) firstLine = line
                }
                call.nameAsString == "performShooting" && scopeSimple == "CrossbowItem" && call.arguments.size == 6 -> {
                    val callRange = call.range.orElse(null) ?: continue
                    val start = lineColToOffset(lineStarts, callRange.begin.line, callRange.begin.column) ?: continue
                    val end = lineColToOffset(lineStarts, callRange.end.line, callRange.end.column) ?: continue
                    val argsText = call.arguments.map { sliceNode(source, lineStarts, it) ?: it.toString() }
                    val stackExpr = argsText[3]
                    edits += (start..end) to "((CrossbowItem) $stackExpr.getItem()).performShooting(${argsText.joinToString(", ")}, null)"
                    val line = call.begin.map { it.line }.orElse(1)
                    if (line < firstLine) firstLine = line
                }
                call.nameAsString == "setCharged" && scopeSimple == "CrossbowItem" && call.arguments.size == 2 -> {
                    val boolArg = call.arguments[1] as? BooleanLiteralExpr ?: continue
                    if (boolArg.value) continue // only false -> ChargedProjectiles.EMPTY is lossless without projectile list
                    val callRange = call.range.orElse(null) ?: continue
                    val start = lineColToOffset(lineStarts, callRange.begin.line, callRange.begin.column) ?: continue
                    val end = lineColToOffset(lineStarts, callRange.end.line, callRange.end.column) ?: continue
                    val stackText = sliceNode(source, lineStarts, call.arguments[0]) ?: call.arguments[0].toString()
                    edits += (start..end) to "$stackText.set(DataComponents.CHARGED_PROJECTILES, ChargedProjectiles.EMPTY)"
                    needsDataComponents = true
                    needsChargedProjectiles = true
                    if (callRange.begin.line < firstLine) firstLine = callRange.begin.line
                }
                call.nameAsString == "getChargeDuration" && scopeSimple == "CrossbowItem" && call.arguments.size == 1 -> {
                    val entityExpr = resolveUniqueLivingEntityInScope(call, index) ?: continue
                    val argRange = call.arguments[0].range.orElse(null) ?: continue
                    val insertAt = lineColToOffset(lineStarts, argRange.end.line, argRange.end.column)?.plus(1) ?: continue
                    edits += (insertAt until insertAt) to ", $entityExpr"
                    val line = call.begin.map { it.line }.orElse(1)
                    if (line < firstLine) firstLine = line
                }
            }
        }
        if (edits.isEmpty()) return source
        var updated = applyEdits(source, edits)
        if (needsDataComponents) updated = pass.addImportIfMissing(updated, "net.minecraft.core.component.DataComponents")
        if (needsChargedProjectiles) updated = pass.addImportIfMissing(updated, "net.minecraft.world.item.component.ChargedProjectiles")
        changes += Change(
            file = file,
            line = firstLine,
            description = "Migrate MC 1.21.1 ProjectileUtil.getMobArrow and CrossbowItem API signatures",
            before = "ProjectileUtil.getMobArrow(3) / CrossbowItem.performShooting(6) / setCharged(false) / getChargeDuration(1)",
            after = "MC 1.21.1 4-arg getMobArrow / 7-arg performShooting / CHARGED_PROJECTILES / 2-arg getChargeDuration",
            confidence = Confidence.HIGH,
            ruleId = RULE_PROJECTILE_CROSSBOW
        )
        return updated
    }

    private fun resolveUniqueLivingEntityInScope(call: MethodCallExpr, index: JavaProjectIndex): String? {
        val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        if (enclosing != null && inheritsFromAny(enclosing, index, setOf("LivingEntity", "Mob", "PathfinderMob", "Monster", "Player"))) {
            return "this"
        }
        val candidates = linkedSetOf<String>()
        val livingRoots = setOf("LivingEntity", "Mob", "PathfinderMob", "Monster", "Player", "CrossbowAttackMob", "RangedAttackMob")
        val typeParamBounds = linkedSetOf<String>()
        if (enclosing != null) {
            for (tp in enclosing.typeParameters) {
                if (tp.typeBound.any { b -> b.nameAsString in livingRoots }) {
                    typeParamBounds += tp.nameAsString
                }
            }
            for (field in enclosing.fields) {
                val fType = field.elementType.asString().substringBefore('<').substringAfterLast('.')
                if (fType in livingRoots || fType in typeParamBounds) {
                    field.variables.forEach { candidates += it.nameAsString }
                }
            }
        }
        return candidates.singleOrNull()
    }

    // 14. Thread IEventBus from @Mod constructor into 0-arg static init() helper using FMLJavaModLoadingContext.get().getModEventBus()
    private fun applyModBusInitHelperThreading(
        pass: StructuralRefactorPass,
        parser: JavaParser,
        javaFiles: List<Path>,
        dryRun: Boolean,
        changes: MutableList<Change>
    ) {
        data class InitHelper(val file: Path, val className: String, val methodName: String, val busVarName: String)
        val helpers = mutableListOf<InitHelper>()
        val sources = linkedMapOf<Path, String>()
        for (file in javaFiles) {
            val text = runCatching { file.readText() }.getOrNull() ?: continue
            sources[file] = text
            if (!text.contains("FMLJavaModLoadingContext.get().getModEventBus()")) continue
            val unit = parser.parse(text).result.orElse(null) ?: continue
            val topCls = unit.types.firstOrNull { it is ClassOrInterfaceDeclaration } as? ClassOrInterfaceDeclaration ?: continue
            for (m in topCls.methods) {
                if (!m.isStatic || m.parameters.isNotEmpty() || !m.type.isVoidType) continue
                val body = m.body.orElse(null) ?: continue
                val firstStmt = body.statements.firstOrNull() as? ExpressionStmt ?: continue
                val vde = firstStmt.expression as? VariableDeclarationExpr ?: continue
                val v = vde.variables.singleOrNull() ?: continue
                if (v.type.asString().substringAfterLast('.') != "IEventBus") continue
                val initStr = v.initializer.map { it.toString().replace("\\s+".toRegex(), "") }.orElse("")
                if (initStr != "FMLJavaModLoadingContext.get().getModEventBus()") continue
                helpers += InitHelper(file, topCls.nameAsString, m.nameAsString, v.nameAsString)
            }
        }
        if (helpers.isEmpty()) return

        for (helper in helpers) {
            val callPattern = Regex("""\b${Regex.escape(helper.className)}\.${Regex.escape(helper.methodName)}\s*\(\s*\)""")
            data class ModCtorSite(val file: Path, val className: String, val busParamName: String, val needsInjectBusParam: Boolean)
            val callSites = mutableListOf<ModCtorSite>()
            var hasNonModCtorCaller = false

            for ((file, src) in sources) {
                if (!callPattern.containsMatchIn(src)) continue
                val unit = parser.parse(src).result.orElse(null)
                if (unit == null) {
                    hasNonModCtorCaller = true
                    break
                }
                val calls = unit.findAll(MethodCallExpr::class.java).filter { c ->
                    c.nameAsString == helper.methodName &&
                        c.arguments.isEmpty() &&
                        c.scope.map { it.toString().substringAfterLast('.') }.orElse("") == helper.className
                }
                for (c in calls) {
                    val ctor = c.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)
                    val cls = c.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val hasModAnnotation = cls?.annotations?.any { it.nameAsString == "Mod" } == true
                    if (ctor != null && hasModAnnotation && cls != null) {
                        val existingBusParam = ctor.parameters.firstOrNull { it.typeAsString.substringAfterLast('.') == "IEventBus" }?.nameAsString
                        if (existingBusParam != null) {
                            callSites += ModCtorSite(file, cls.nameAsString, existingBusParam, needsInjectBusParam = false)
                        } else if (cls.constructors.size == 1) {
                            callSites += ModCtorSite(file, cls.nameAsString, "modEventBus", needsInjectBusParam = true)
                        } else {
                            hasNonModCtorCaller = true
                        }
                    } else {
                        hasNonModCtorCaller = true
                    }
                }
            }
            if (hasNonModCtorCaller || callSites.isEmpty()) continue

            // Rewrite helper method: add `IEventBus <busVarName>` param and remove local FMLJavaModLoadingContext statement + import
            var helperSrc = sources[helper.file] ?: continue
            val sigRegex = Regex("""(\bstatic\s+void\s+${Regex.escape(helper.methodName)}\s*\()\s*(\)\s*\{)""")
            val sigMatch = sigRegex.find(helperSrc) ?: continue
            helperSrc = helperSrc.replaceRange(
                sigMatch.range,
                "${sigMatch.groupValues[1]}IEventBus ${helper.busVarName}${sigMatch.groupValues[2]}"
            )
            helperSrc = Regex("""(?m)^[ \t]*(?:final\s+)?IEventBus\s+${Regex.escape(helper.busVarName)}\s*=\s*FMLJavaModLoadingContext\.get\(\)\.getModEventBus\(\)\s*;\s*\r?\n?""")
                .replace(helperSrc, "")
            val helperWithoutImports = Regex("""(?m)^\s*import\s+[^;]+;\s*$""")
                .replace(pass.maskJavaCommentsAndLiterals(helperSrc), "")
            if (!helperWithoutImports.contains("FMLJavaModLoadingContext")) {
                helperSrc = pass.removeImportIfPresent(helperSrc, "net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext")
                helperSrc = pass.removeImportIfPresent(helperSrc, "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext")
            }
            if (!parser.parse(helperSrc).isSuccessful) continue

            val updatedCallers = linkedMapOf<Path, String>()
            var callersOk = true
            for (site in callSites.distinct()) {
                var modSrc = updatedCallers[site.file] ?: sources[site.file] ?: continue
                if (site.needsInjectBusParam) {
                    val ctorRegex = Regex("""(\b(?:public|protected|private)?\s*${Regex.escape(site.className)}\s*\()([^)]*)(\)\s*\{)""")
                    val ctorMatch = ctorRegex.find(modSrc)
                    if (ctorMatch == null) {
                        callersOk = false
                        break
                    }
                    val existingParams = ctorMatch.groupValues[2].trim()
                    val newParams = if (existingParams.isEmpty()) {
                        "IEventBus ${site.busParamName}"
                    } else {
                        "IEventBus ${site.busParamName}, $existingParams"
                    }
                    modSrc = modSrc.replaceRange(
                        ctorMatch.range,
                        "${ctorMatch.groupValues[1]}$newParams${ctorMatch.groupValues[3]}"
                    )
                    modSrc = pass.addImportIfMissing(modSrc, "net.neoforged.bus.api.IEventBus")
                }
                modSrc = callPattern.replace(modSrc, "${helper.className}.${helper.methodName}(${site.busParamName})")
                if (!parser.parse(modSrc).isSuccessful) {
                    callersOk = false
                    break
                }
                updatedCallers[site.file] = modSrc
            }
            if (!callersOk) continue

            if (!dryRun) {
                helper.file.writeText(helperSrc)
                updatedCallers.forEach { (p, txt) -> p.writeText(txt) }
            }
            sources[helper.file] = helperSrc
            updatedCallers.forEach { (p, txt) -> sources[p] = txt }
            changes += Change(
                file = helper.file,
                line = 1,
                description = "Thread IEventBus from @Mod constructor into static init helper ${helper.className}.${helper.methodName}",
                before = "${helper.className}.${helper.methodName}() calling FMLJavaModLoadingContext.get().getModEventBus()",
                after = "${helper.className}.${helper.methodName}(IEventBus ${helper.busVarName})",
                confidence = Confidence.HIGH,
                ruleId = RULE_MOD_BUS_INIT_HELPER
            )
        }
    }

    // 15. ModConfigSpec#setConfig(...) has NO public lossless replacement in NeoForge 1.21.1:
    //     `ModConfigSpec#acceptConfig(IConfigSpec.ILoadedConfig)` takes a sealed interface whose only
    //     permitted implementation (`LoadedConfig`) is package-private in `net.neoforged.fml.config`.
    //     Fail closed with `[UNSUPPORTED_LOADER_API]` on proven ModConfigSpec/ForgeConfigSpec receivers;
    //     leave unrelated `.setConfig(...)` receivers untouched.
    private fun applyModConfigSpecSetConfig(
        parser: JavaParser,
        file: Path,
        source: String,
        errors: MutableList<String>
    ): String {
        if (!source.contains(".setConfig(")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "setConfig" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null) ?: continue
            val scopeType = when (scope) {
                is NameExpr -> resolveLocalOrFieldType(call, scope.nameAsString)
                is FieldAccessExpr -> resolveLocalOrFieldType(call, scope.nameAsString)
                else -> null
            }?.substringBefore('<')?.substringAfterLast('.')
            if (scopeType != "ModConfigSpec" && scopeType != "ForgeConfigSpec") continue

            val line = call.begin.map { it.line }.orElse(1)
            errors += "[UNSUPPORTED_LOADER_API] $RULE_CONFIG_SPEC_SET_CONFIG: $file:$line calls $scope.setConfig(${call.arguments[0]}); " +
                "NeoForge 1.21.1 removed ModConfigSpec#setConfig and sealed IConfigSpec.ILoadedConfig to package-private LoadedConfig, " +
                "so eager direct config binding has no public lossless replacement (use ModContainer#registerConfig)."
        }
        return source
    }

    // 16. Screen#renderDirtBackground(GuiGraphics) -> Screen#renderMenuBackground(GuiGraphics)
    //     SDK-verified: net.minecraft.client.gui.screens.Screen#renderMenuBackground(GuiGraphics) protected void.
    private fun applyScreenRenderDirtBackground(
        parser: JavaParser,
        index: JavaProjectIndex,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains("renderDirtBackground(")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var firstLine = Int.MAX_VALUE
        val screenRoots = setOf("Screen", "AbstractContainerScreen", "OptionsSubScreen", "ConfirmScreen", "CreateWorldScreen")

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "renderDirtBackground" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null)
            if (scope != null && scope !is ThisExpr) continue
            val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            if (!inheritsFromAny(enclosing, index, screenRoots)) continue
            val nameRange = call.name.range.orElse(null) ?: continue
            val start = lineColToOffset(lineStarts, nameRange.begin.line, nameRange.begin.column) ?: continue
            val end = lineColToOffset(lineStarts, nameRange.end.line, nameRange.end.column) ?: continue
            edits += (start..end) to "renderMenuBackground"
            if (nameRange.begin.line < firstLine) firstLine = nameRange.begin.line
        }
        if (edits.isEmpty()) return source
        changes += Change(
            file = file,
            line = firstLine,
            description = "Migrate removed Screen.renderDirtBackground(GuiGraphics) to Screen.renderMenuBackground(GuiGraphics)",
            before = "renderDirtBackground(guiGraphics)",
            after = "renderMenuBackground(guiGraphics)",
            confidence = Confidence.HIGH,
            ruleId = RULE_SCREEN_RENDER_DIRT_BG
        )
        return applyEdits(source, edits)
    }

    // 17. Helper/cross-file ConfigScreenHandler.ConfigScreenFactory -> IConfigScreenFactory
    //     SDK-verified: net.neoforged.neoforge.client.gui.IConfigScreenFactory#createScreen(ModContainer, Screen).
    //     Only fires in files explicitly importing Forge/NeoForge ConfigScreenHandler.ConfigScreenFactory
    //     (never touches ModMenu's com.terraformersmc.modmenu.api.ConfigScreenFactory).
    private fun applyConfigScreenFactoryHelper(
        pass: StructuralRefactorPass,
        parser: JavaParser,
        file: Path,
        source: String,
        changes: MutableList<Change>,
        errors: MutableList<String>
    ): String {
        if (!source.contains("ConfigScreenHandler.ConfigScreenFactory")) return source
        val oldImportPattern = Regex("""(?m)^[ \t]*import\s+net\.(?:minecraftforge|neoforged\.neoforge)\.client\.ConfigScreenHandler\.ConfigScreenFactory\s*;\s*$""")
        if (!oldImportPattern.containsMatchIn(source)) return source

        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        val replacedRanges = mutableListOf<IntRange>()
        var firstLine = Int.MAX_VALUE
        var hasRefusal = false

        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "ConfigScreenFactory") continue
            val line = creation.begin.map { it.line }.orElse(1)
            if (creation.arguments.size != 1) {
                errors += "[NON_LOSSLESS_FEATURE] $RULE_CONFIG_SCREEN_HELPER: $file:$line unexpected ConfigScreenFactory constructor arity ${creation.arguments.size}"
                hasRefusal = true
                continue
            }
            val arg = creation.arguments[0]
            val repl = when {
                arg is LambdaExpr && arg.parameters.size == 2 -> {
                    val mcParam = arg.parameters[0].nameAsString
                    val screenParam = arg.parameters[1].nameAsString
                    val usesMc = arg.body.findAll(NameExpr::class.java).any { it.nameAsString == mcParam }
                    if (usesMc) {
                        errors += "[NON_LOSSLESS_FEATURE] $RULE_CONFIG_SCREEN_HELPER: $file:$line ConfigScreenFactory lambda uses legacy Minecraft parameter '$mcParam'; cannot replace with ModContainer without semantic proof"
                        hasRefusal = true
                        null
                    } else if (arg.parameters.any { !it.type.isUnknownType }) {
                        val bodyText = sliceNode(source, lineStarts, arg.body) ?: arg.body.toString()
                        "($mcParam, $screenParam) -> $bodyText"
                    } else {
                        sliceNode(source, lineStarts, arg) ?: arg.toString()
                    }
                }
                arg is LambdaExpr && arg.parameters.size == 1 -> {
                    val screenParam = arg.parameters[0].nameAsString
                    val bodyText = sliceNode(source, lineStarts, arg.body) ?: arg.body.toString()
                    "(modporterContainer, $screenParam) -> $bodyText"
                }
                else -> {
                    errors += "[NON_LOSSLESS_FEATURE] $RULE_CONFIG_SCREEN_HELPER: $file:$line ConfigScreenFactory wraps non-lambda expression '$arg'"
                    hasRefusal = true
                    null
                }
            } ?: continue
            val r = creation.range.orElse(null) ?: continue
            val start = lineColToOffset(lineStarts, r.begin.line, r.begin.column) ?: continue
            val end = lineColToOffset(lineStarts, r.end.line, r.end.column) ?: continue
            edits += (start..end) to repl
            replacedRanges += (start..end)
            if (line < firstLine) firstLine = line
        }
        if (hasRefusal) return source

        fun insideReplaced(offset: Int): Boolean = replacedRanges.any { offset in it }

        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (t.nameAsString != "ConfigScreenFactory") continue
            val r = t.name.range.orElse(null) ?: continue
            val start = lineColToOffset(lineStarts, r.begin.line, r.begin.column) ?: continue
            val end = lineColToOffset(lineStarts, r.end.line, r.end.column) ?: continue
            if (insideReplaced(start)) continue
            edits += (start..end) to "IConfigScreenFactory"
            if (r.begin.line < firstLine) firstLine = r.begin.line
        }

        if (edits.isEmpty()) return source
        var updated = applyEdits(source, edits)
        updated = pass.removeImportIfPresent(updated, "net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory")
        updated = pass.removeImportIfPresent(updated, "net.neoforged.neoforge.client.ConfigScreenHandler.ConfigScreenFactory")
        updated = pass.addImportIfMissing(updated, "net.neoforged.neoforge.client.gui.IConfigScreenFactory")
        changes += Change(
            file = file,
            line = firstLine,
            description = "Migrate ConfigScreenHandler.ConfigScreenFactory helper/reference to IConfigScreenFactory",
            before = "ConfigScreenHandler.ConfigScreenFactory",
            after = "net.neoforged.neoforge.client.gui.IConfigScreenFactory",
            confidence = Confidence.HIGH,
            ruleId = RULE_CONFIG_SCREEN_HELPER
        )
        return updated
    }

    // 18. Guard subscribed base `ModConfigEvent` listeners against `ModConfigEvent.Unloading`.
    //     In NeoForge 1.21.1, `ModConfigEvent.Unloading` fires after `ModConfigSpec` clears its
    //     loaded config, so reading `ConfigValue#get()` inside a base `ModConfigEvent` handler
    //     throws `IllegalStateException: Cannot get config value before config is loaded` on shutdown.
    private fun applyModConfigEventUnloadingGuard(
        parser: JavaParser,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains("ModConfigEvent")) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        var firstLine = Int.MAX_VALUE

        val listenerRefs = unit.findAll(MethodCallExpr::class.java)
            .filter { it.nameAsString == "addListener" }
            .flatMap { call -> call.arguments.filterIsInstance<MethodReferenceExpr>() }
            .map { it.identifier }
            .toSet()

        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.parameters.size != 1 || !method.type.isVoidType) continue
            val param = method.parameters[0]
            val rawType = param.typeAsString.trim()
            val isExactBaseModConfigEvent = rawType == "ModConfigEvent" ||
                rawType == "net.neoforged.fml.event.config.ModConfigEvent" ||
                rawType == "net.minecraftforge.fml.event.config.ModConfigEvent"
            if (!isExactBaseModConfigEvent) continue

            val hasSubscribeEvent = method.annotations.any { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" }
            val isAddedListener = method.nameAsString in listenerRefs
            if (!hasSubscribeEvent && !isAddedListener) continue

            val body = method.body.orElse(null) ?: continue
            if (body.statements.isEmpty()) continue
            if (body.toString().contains("Unloading")) continue

            val bodyRange = body.range.orElse(null) ?: continue
            val openBraceOffset = lineColToOffset(lineStarts, bodyRange.begin.line, bodyRange.begin.column) ?: continue
            if (openBraceOffset >= source.length || source[openBraceOffset] != '{') continue
            val insertAt = openBraceOffset + 1
            val paramName = param.nameAsString
            val guardType = if (rawType.contains('.')) "$rawType.Unloading" else "ModConfigEvent.Unloading"
            edits += (insertAt until insertAt) to "\n        if ($paramName instanceof $guardType) return;"
            val line = method.begin.map { it.line }.orElse(1)
            if (line < firstLine) firstLine = line
        }
        if (edits.isEmpty()) return source
        changes += Change(
            file = file,
            line = firstLine,
            description = "Guard base ModConfigEvent listener against ModConfigEvent.Unloading shutdown dispatch",
            before = "ModConfigEvent handler reads config on all subtypes including Unloading",
            after = "Early return when event instanceof ModConfigEvent.Unloading",
            confidence = Confidence.HIGH,
            ruleId = RULE_MOD_CONFIG_UNLOADING_GUARD
        )
        return applyEdits(source, edits)
    }

    // 19. Insert explicit element type witness on `.getEntries().stream().map(DeferredHolder::get)`
    //     when collected into an invariant `Iterable<T>` / `Collection<T>` / `List<T>` / `Set<T>`.
    //     In NeoForge 1.21.1, `DeferredRegister<T>.getEntries()` yields `DeferredHolder<T, ? extends T>`,
    //     so `.map(DeferredHolder::get).toList()` infers `List<CAP#1>` instead of `List<T>`.
    private fun applyDeferredHolderStreamToListVariance(
        parser: JavaParser,
        file: Path,
        source: String,
        changes: MutableList<Change>
    ): String {
        if (!source.contains(".getEntries()") ||
            (!source.contains("DeferredHolder::get") &&
                !source.contains("DeferredHolder::value") &&
                !source.contains("Holder::value") &&
                !source.contains("RegistryObject::get") &&
                !source.contains("Supplier::get"))
        ) return source
        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val edits = mutableListOf<Pair<IntRange, String>>()
        val seenOffsets = mutableSetOf<Int>()
        var firstLine = Int.MAX_VALUE

        fun extractInvariantElementType(type: Type): String? {
            val cit = type as? ClassOrInterfaceType ?: return null
            val rawName = cit.nameAsString.substringAfterLast('.')
            if (rawName !in setOf("Iterable", "Collection", "List", "Set")) return null
            val args = cit.typeArguments.orElse(null) ?: return null
            if (args.size != 1) return null
            val elem = args[0]
            if (elem.isWildcardType) return null
            return elem.toString().trim()
        }

        fun findUnwitnessedMapCall(expr: Expression): MethodCallExpr? {
            val terminal = expr as? MethodCallExpr ?: return null
            val isCollectTerminal = (terminal.nameAsString == "toList" && terminal.arguments.isEmpty()) ||
                (terminal.nameAsString == "collect" && terminal.arguments.size == 1 &&
                    terminal.arguments[0].toString().let { it.contains("toList") || it.contains("toSet") || it.contains("toCollection") })
            if (!isCollectTerminal) return null
            val mapCall = terminal.scope.orElse(null) as? MethodCallExpr ?: return null
            if (mapCall.nameAsString != "map") return null
            if (mapCall.typeArguments.isPresent && mapCall.typeArguments.get().isNotEmpty()) return null
            if (mapCall.arguments.size != 1) return null
            val arg = mapCall.arguments[0] as? MethodReferenceExpr ?: return null
            val refScope = arg.scope.toString().substringAfterLast('.')
            val isHolderGetter = (arg.identifier == "get" && refScope in setOf("DeferredHolder", "RegistryObject", "Supplier")) ||
                (arg.identifier == "value" && refScope in setOf("DeferredHolder", "Holder"))
            if (!isHolderGetter) return null
            val streamCall = mapCall.scope.orElse(null) as? MethodCallExpr ?: return null
            if (streamCall.nameAsString != "stream") return null
            val entriesCall = streamCall.scope.orElse(null) as? MethodCallExpr ?: return null
            if (entriesCall.nameAsString != "getEntries") return null
            return mapCall
        }

        fun recordMapWitness(mapCall: MethodCallExpr, elemType: String) {
            val nameRange = mapCall.name.range.orElse(null) ?: return
            val nameStart = lineColToOffset(lineStarts, nameRange.begin.line, nameRange.begin.column) ?: return
            if (!seenOffsets.add(nameStart)) return
            edits += (nameStart until nameStart) to "<$elemType>"
            val line = nameRange.begin.line
            if (line < firstLine) firstLine = line
        }

        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val elemType = extractInvariantElementType(method.type) ?: continue
            val body = method.body.orElse(null) ?: continue
            for (ret in body.findAll(ReturnStmt::class.java)) {
                val enclosingCallable = ret.findAncestor(CallableDeclaration::class.java).orElse(null)
                if (enclosingCallable !== method) continue
                val enclosingLambda = ret.findAncestor(LambdaExpr::class.java).orElse(null)
                if (enclosingLambda != null && enclosingLambda.findAncestor(CallableDeclaration::class.java).orElse(null) === method) continue
                val retExpr = ret.expression.orElse(null) ?: continue
                val mapCall = findUnwitnessedMapCall(retExpr) ?: continue
                recordMapWitness(mapCall, elemType)
            }
        }

        for (decl in unit.findAll(VariableDeclarator::class.java)) {
            val elemType = extractInvariantElementType(decl.type) ?: continue
            val init = decl.initializer.orElse(null) ?: continue
            val mapCall = findUnwitnessedMapCall(init) ?: continue
            recordMapWitness(mapCall, elemType)
        }

        if (edits.isEmpty()) return source
        changes += Change(
            file = file,
            line = firstLine,
            description = "Add explicit Stream.<T>map type witness for DeferredHolder::get collection into invariant type",
            before = ".getEntries().stream().map(DeferredHolder::get)",
            after = ".getEntries().stream().<T>map(DeferredHolder::get)",
            confidence = Confidence.HIGH,
            ruleId = RULE_DEFERRED_HOLDER_STREAM_TO_LIST_VARIANCE
        )
        return applyEdits(source, edits)
    }

    // 20. Migrate NeoForge 1.21.1 `FinalizeSpawnEvent#getSpawner()` (`@Nullable Either<BlockEntity, Entity>`)
    //     and removed `BaseSpawner#getSpawnerBlockEntity()` / `BaseSpawner#getSpawnerEntity()`.
    //     Verified against target-members-1.21.1.tsv.gz:
    //       FinalizeSpawnEvent#spawner : Either<BlockEntity, Entity>
    //       BaseSpawner#getOwner() : Either<BlockEntity, Entity>
    private fun applyFinalizeSpawnSpawnerOwner(
        pass: StructuralRefactorPass,
        parser: JavaParser,
        file: Path,
        source: String,
        changes: MutableList<Change>,
        errors: MutableList<String>
    ): String {
        if (!source.contains("getSpawnerBlockEntity") &&
            !source.contains("getSpawnerEntity") &&
            !(source.contains("FinalizeSpawnEvent") && source.contains(".getSpawner("))
        ) return source

        val unit = parser.parse(source).result.orElse(null) ?: return source
        val lineStarts = computeLineStartOffsets(source)
        val methods = unit.findAll(MethodDeclaration::class.java)

        fun isBaseSpawnerType(typeName: String): Boolean {
            val simple = typeName.trim().substringAfterLast('.')
            return simple == "BaseSpawner"
        }

        fun isFinalizeSpawnEventType(typeName: String): Boolean {
            val simple = typeName.trim().substringAfterLast('.')
            return simple == "FinalizeSpawnEvent"
        }

        // Track `(method, paramIndex)` pairs typed `BaseSpawner` that receive `FinalizeSpawnEvent#getSpawner()`.
        val methodsByKey = methods.groupBy { it.nameAsString to it.parameters.size }
        val spawnerOwnerParams = linkedSetOf<Pair<MethodDeclaration, Int>>()
        val queue = ArrayDeque<Pair<MethodDeclaration, Int>>()

        fun enqueueMatchingHelpers(call: MethodCallExpr, argIndex: Int) {
            val scope = call.scope.orElse(null)
            if (scope != null && scope !is ThisExpr) return
            val candidates = methodsByKey[call.nameAsString to call.arguments.size].orEmpty()
            for (cand in candidates) {
                val param = cand.parameters.getOrNull(argIndex) ?: continue
                if (isBaseSpawnerType(param.typeAsString)) {
                    val key = cand to argIndex
                    if (spawnerOwnerParams.add(key)) queue.add(key)
                }
            }
        }

        // Seed 1: Direct calls `helper(..., event.getSpawner(), ...)` inside methods taking FinalizeSpawnEvent
        for (method in methods) {
            val eventParamNames = method.parameters
                .filter { isFinalizeSpawnEventType(it.typeAsString) }
                .map { it.nameAsString }
                .toSet()
            if (eventParamNames.isEmpty()) continue
            val body = method.body.orElse(null) ?: continue
            for (call in body.findAll(MethodCallExpr::class.java)) {
                call.arguments.forEachIndexed { idx, arg ->
                    if (arg is MethodCallExpr &&
                        arg.nameAsString == "getSpawner" &&
                        arg.arguments.isEmpty() &&
                        arg.scope.map { it.toString() }.orElse("") in eventParamNames
                    ) {
                        enqueueMatchingHelpers(call, idx)
                    }
                }
            }
        }

        // Propagate through same-file helpers forwarding the `BaseSpawner` parameter
        while (queue.isNotEmpty()) {
            val (m, pIdx) = queue.removeFirst()
            val paramName = m.parameters[pIdx].nameAsString
            val body = m.body.orElse(null) ?: continue
            for (call in body.findAll(MethodCallExpr::class.java)) {
                call.arguments.forEachIndexed { idx, arg ->
                    if (arg is NameExpr && arg.nameAsString == paramName) {
                        enqueueMatchingHelpers(call, idx)
                    }
                }
            }
        }

        val edits = mutableListOf<Pair<IntRange, String>>()
        val seenStarts = mutableSetOf<Int>()
        var firstLine = Int.MAX_VALUE
        var needEitherImports = false
        var hasRefusal = false

        fun addEdit(range: IntRange, replacement: String, line: Int) {
            if (!seenStarts.add(range.first)) return
            edits += range to replacement
            if (line < firstLine) firstLine = line
        }

        // Validate every FinalizeSpawnEvent-fed BaseSpawner parameter: only null-checks, helper forwarding,
        // or `.getSpawnerBlockEntity()` / `.getSpawnerEntity()` are losslessly supported on `Either<BlockEntity, Entity>`.
        for ((m, pIdx) in spawnerOwnerParams) {
            val param = m.parameters[pIdx]
            val paramName = param.nameAsString
            val body = m.body.orElse(null) ?: continue
            for (nameExpr in body.findAll(NameExpr::class.java)) {
                if (nameExpr.nameAsString != paramName) continue
                val parent = nameExpr.parentNode.orElse(null)
                val safeUse = when (parent) {
                    is MethodCallExpr -> {
                        if (parent.scope.orElse(null) === nameExpr) {
                            parent.nameAsString in setOf("getSpawnerBlockEntity", "getSpawnerEntity") && parent.arguments.isEmpty()
                        } else {
                            // Passed as an argument to another propagated helper
                            val argIdx = parent.arguments.indexOfFirst { it === nameExpr }
                            val scope = parent.scope.orElse(null)
                            argIdx >= 0 && (scope == null || scope is ThisExpr) &&
                                methodsByKey[parent.nameAsString to parent.arguments.size].orEmpty()
                                    .any { cand -> (cand to argIdx) in spawnerOwnerParams }
                        }
                    }
                    is BinaryExpr -> parent.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS)
                    else -> false
                }
                if (!safeUse) {
                    val line = nameExpr.begin.map { it.line }.orElse(1)
                    errors += "[NON_LOSSLESS_FEATURE] $RULE_FINALIZE_SPAWN_SPAWNER_OWNER: $file:$line parameter '$paramName' receives FinalizeSpawnEvent#getSpawner() (Either<BlockEntity, Entity> on NeoForge 1.21.1) and uses unsupported BaseSpawner operation '${parent ?: nameExpr}'"
                    hasRefusal = true
                }
            }
        }
        if (hasRefusal) return source

        // Rewrite validated parameters to Either<BlockEntity, Entity> and rewrite their .getSpawnerBlockEntity()/.getSpawnerEntity() calls.
        // For non-private methods whose single BaseSpawner parameter changes to Either<BlockEntity, Entity>,
        // emit a BaseSpawner bridge overload forwarding `spawner != null ? spawner.getOwner() : null`
        // so cross-file callers (such as mixins targeting BaseSpawner) remain source-compatible.
        val eitherParamNamesByMethod = spawnerOwnerParams.groupBy({ it.first }, { it.first.parameters[it.second].nameAsString })
            .mapValues { it.value.toSet() }
        val paramIndicesByMethod = spawnerOwnerParams.groupBy({ it.first }, { it.second })

        for ((m, pIndices) in paramIndicesByMethod) {
            for (pIdx in pIndices) {
                val paramType = m.parameters[pIdx].type
                val r = paramType.range.orElse(null) ?: continue
                val start = lineColToOffset(lineStarts, r.begin.line, r.begin.column) ?: continue
                val end = lineColToOffset(lineStarts, r.end.line, r.end.column) ?: continue
                addEdit(start..end, "Either<BlockEntity, Entity>", r.begin.line)
                needEitherImports = true
            }
            if (!m.isPrivate && pIndices.size == 1) {
                val pIdx = pIndices.single()
                val owner = m.parentNode.orElse(null) as? TypeDeclaration<*>
                val alreadyHasBaseSpawnerOverload = owner != null && owner.methods.any { other ->
                    other !== m &&
                        other.nameAsString == m.nameAsString &&
                        other.parameters.size == m.parameters.size &&
                        isBaseSpawnerType(other.parameters[pIdx].typeAsString)
                }
                val mRange = m.range.orElse(null)
                val mEnd = if (mRange != null) lineColToOffset(lineStarts, mRange.end.line, mRange.end.column) else null
                if (!alreadyHasBaseSpawnerOverload && mRange != null && mEnd != null && mEnd < source.length && source[mEnd] == '}') {
                    val lineStart = lineColToOffset(lineStarts, mRange.begin.line, 1) ?: mEnd
                    val declStart = lineColToOffset(lineStarts, mRange.begin.line, mRange.begin.column) ?: lineStart
                    val indent = source.substring(lineStart, declStart.coerceAtLeast(lineStart)).takeWhile { it == ' ' || it == '\t' }
                    val mods = m.modifiers.joinToString(" ") { it.keyword.asString() }
                    val modsPrefix = if (mods.isNotEmpty()) "$mods " else ""
                    val typeParams = if (m.typeParameters.isNotEmpty()) {
                        "<" + m.typeParameters.joinToString(", ") { sliceNode(source, lineStarts, it) ?: it.toString() } + "> "
                    } else ""
                    val returnType = sliceNode(source, lineStarts, m.type) ?: m.typeAsString
                    val origParams = m.parameters.joinToString(", ") { sliceNode(source, lineStarts, it) ?: it.toString() }
                    val throwsClause = if (m.thrownExceptions.isNotEmpty()) {
                        " throws " + m.thrownExceptions.joinToString(", ") { sliceNode(source, lineStarts, it) ?: it.toString() }
                    } else ""
                    val forwardArgs = m.parameters.mapIndexed { idx, p ->
                        if (idx == pIdx) "${p.nameAsString} != null ? ${p.nameAsString}.getOwner() : null"
                        else p.nameAsString
                    }.joinToString(", ")
                    val callPrefix = if (m.type.isVoidType) "" else "return "
                    val bridge = "\n\n$indent$modsPrefix$typeParams$returnType ${m.nameAsString}($origParams)$throwsClause {\n$indent    $callPrefix${m.nameAsString}($forwardArgs);\n$indent}"
                    addEdit(mEnd..mEnd, "}$bridge", mRange.end.line)
                }
            }
        }

        for (method in methods) {
            val body = method.body.orElse(null) ?: continue
            val eitherParams = eitherParamNamesByMethod[method].orEmpty()
            for (call in body.findAll(MethodCallExpr::class.java)) {
                if (call.arguments.isNotEmpty()) continue
                val isBlockEntityGetter = call.nameAsString == "getSpawnerBlockEntity"
                val isEntityGetter = call.nameAsString == "getSpawnerEntity"
                if (!isBlockEntityGetter && !isEntityGetter) continue
                val scope = call.scope.orElse(null) ?: continue
                val side = if (isBlockEntityGetter) "left" else "right"
                val callRange = call.range.orElse(null) ?: continue
                val start = lineColToOffset(lineStarts, callRange.begin.line, callRange.begin.column) ?: continue
                val end = lineColToOffset(lineStarts, callRange.end.line, callRange.end.column) ?: continue
                val scopeText = sliceNode(source, lineStarts, scope) ?: scope.toString()

                if (scope is NameExpr && scope.nameAsString in eitherParams) {
                    addEdit(start..end, "$scopeText.$side().orElse(null)", callRange.begin.line)
                } else if (scope is NameExpr && resolveLocalOrFieldType(scope, scope.nameAsString)?.substringAfterLast('.') == "BaseSpawner") {
                    addEdit(start..end, "java.util.Optional.ofNullable($scopeText.getOwner()).flatMap(com.mojang.datafixers.util.Either::$side).orElse(null)", callRange.begin.line)
                }
            }
        }

        if (edits.isEmpty()) return source
        var updated = applyEdits(source, edits)
        if (needEitherImports) {
            updated = pass.addImportIfMissing(updated, "com.mojang.datafixers.util.Either")
            updated = pass.addImportIfMissing(updated, "net.minecraft.world.level.block.entity.BlockEntity")
            updated = pass.addImportIfMissing(updated, "net.minecraft.world.entity.Entity")
            val withoutBaseSpawnerImport = pass.removeImportIfPresent(updated, "net.minecraft.world.level.BaseSpawner")
            if (!Regex("""\bBaseSpawner\b""").containsMatchIn(pass.maskJavaCommentsAndLiterals(withoutBaseSpawnerImport))) {
                updated = withoutBaseSpawnerImport
            }
        }
        changes += Change(
            file = file,
            line = firstLine,
            description = "Migrate FinalizeSpawnEvent#getSpawner() / BaseSpawner owner access to Either<BlockEntity, Entity>",
            before = "BaseSpawner#getSpawnerBlockEntity() / getSpawnerEntity()",
            after = "Either<BlockEntity, Entity>#left()/right().orElse(null)",
            confidence = Confidence.HIGH,
            ruleId = RULE_FINALIZE_SPAWN_SPAWNER_OWNER
        )
        return updated
    }

    // --- Shared AST helpers ---

    private fun inheritsFromAny(
        cls: ClassOrInterfaceDeclaration,
        index: JavaProjectIndex,
        targets: Set<String>
    ): Boolean {
        val queue = ArrayDeque<String>()
        cls.extendedTypes.forEach { queue.add(it.nameAsString) }
        cls.implementedTypes.forEach { queue.add(it.nameAsString) }
        val seen = mutableSetOf<String>()
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst().substringAfterLast('.')
            if (!seen.add(cur)) continue
            if (cur in targets) return true
            val decl = index.declaration(cur) ?: continue
            decl.directSuper?.let(queue::add)
            decl.interfaces.forEach(queue::add)
        }
        return false
    }

    private fun resolveLocalOrFieldType(site: Node, name: String): String? {
        val sitePos = site.begin.orElse(null)
        var current: Node? = site.parentNode.orElse(null)
        while (current != null) {
            when (current) {
                is ForEachStmt -> {
                    val v = current.variable.variables.firstOrNull { it.nameAsString == name }
                    if (v != null) return v.type.asString()
                }
                is BlockStmt -> {
                    for (stmt in current.statements) {
                        val sp = stmt.begin.orElse(null)
                        if (sitePos != null && sp != null && !sp.isBefore(sitePos)) continue
                        val exprStmt = stmt as? ExpressionStmt ?: continue
                        val vde = exprStmt.expression as? VariableDeclarationExpr ?: continue
                        val v = vde.variables.firstOrNull { it.nameAsString == name }
                        if (v != null) return v.type.asString()
                    }
                }
                is CallableDeclaration<*> -> {
                    val p = current.parameters.firstOrNull { it.nameAsString == name }
                    if (p != null) return p.typeAsString
                }
                is ClassOrInterfaceDeclaration -> {
                    val f = current.fields.flatMap { it.variables }.firstOrNull { it.nameAsString == name }
                    if (f != null) return f.type.asString()
                }
            }
            current = current.parentNode.orElse(null)
        }
        return null
    }

    private fun findInScopeNamesOfType(site: Node, simpleTypeName: String): Set<String> {
        // Collect in-scope type parameters whose upper bound matches `simpleTypeName`
        // (e.g., `class StructureSearchWorker<T extends StructurePlacement>` with field `protected T placement`).
        val matchingTypeNames = linkedSetOf(simpleTypeName)
        var tpCur: Node? = site.parentNode.orElse(null)
        while (tpCur != null) {
            when (tpCur) {
                is CallableDeclaration<*> -> {
                    tpCur.typeParameters
                        .filter { tp -> tp.typeBound.any { it.nameAsString == simpleTypeName } }
                        .forEach { matchingTypeNames += it.nameAsString }
                }
                is ClassOrInterfaceDeclaration -> {
                    tpCur.typeParameters
                        .filter { tp -> tp.typeBound.any { it.nameAsString == simpleTypeName } }
                        .forEach { matchingTypeNames += it.nameAsString }
                }
            }
            tpCur = tpCur.parentNode.orElse(null)
        }

        val found = linkedSetOf<String>()
        val sitePos = site.begin.orElse(null)
        var current: Node? = site.parentNode.orElse(null)
        while (current != null) {
            when (current) {
                is ForEachStmt -> {
                    current.variable.variables
                        .filter { it.type.asString().substringBefore('<').substringAfterLast('.') in matchingTypeNames }
                        .forEach { found += it.nameAsString }
                }
                is BlockStmt -> {
                    for (stmt in current.statements) {
                        val sp = stmt.begin.orElse(null)
                        if (sitePos != null && sp != null && !sp.isBefore(sitePos)) continue
                        val exprStmt = stmt as? ExpressionStmt ?: continue
                        val vde = exprStmt.expression as? VariableDeclarationExpr ?: continue
                        vde.variables
                            .filter { it.type.asString().substringBefore('<').substringAfterLast('.') in matchingTypeNames }
                            .forEach { found += it.nameAsString }
                    }
                }
                is CallableDeclaration<*> -> {
                    current.parameters
                        .filter { it.typeAsString.substringBefore('<').substringAfterLast('.') in matchingTypeNames }
                        .forEach { found += it.nameAsString }
                }
                is ClassOrInterfaceDeclaration -> {
                    current.fields.flatMap { it.variables }
                        .filter { it.type.asString().substringBefore('<').substringAfterLast('.') in matchingTypeNames }
                        .forEach { found += it.nameAsString }
                }
            }
            current = current.parentNode.orElse(null)
        }
        return found
    }

    private fun nodeDepth(node: Node): Int {
        var d = 0
        var cur = node.parentNode.orElse(null)
        while (cur != null) {
            d++
            cur = cur.parentNode.orElse(null)
        }
        return d
    }

    private fun computeLineStartOffsets(source: String): IntArray {
        val starts = mutableListOf(0)
        for (i in source.indices) {
            if (source[i] == '\n') starts.add(i + 1)
        }
        return starts.toIntArray()
    }

    private fun lineColToOffset(lineStarts: IntArray, line: Int, col: Int): Int? {
        if (line < 1 || line > lineStarts.size || col < 1) return null
        return lineStarts[line - 1] + (col - 1)
    }

    private fun sliceNode(source: String, lineStarts: IntArray, node: Node): String? {
        val r = node.range.orElse(null) ?: return null
        val start = lineColToOffset(lineStarts, r.begin.line, r.begin.column) ?: return null
        val end = lineColToOffset(lineStarts, r.end.line, r.end.column) ?: return null
        return if (start <= end && end < source.length) source.substring(start, end + 1) else null
    }

    private fun applyEdits(source: String, edits: List<Pair<IntRange, String>>): String {
        var out = source
        for ((range, repl) in edits.sortedByDescending { it.first.first }) {
            out = out.replaceRange(range, repl)
        }
        return out
    }
}

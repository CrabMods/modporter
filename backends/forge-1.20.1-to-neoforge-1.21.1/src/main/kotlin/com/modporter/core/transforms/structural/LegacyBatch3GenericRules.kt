package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BinaryExpr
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

    data class Result(
        val changes: List<Change> = emptyList(),
        val errors: List<String> = emptyList()
    )

    private val LAZY_OPTIONAL_CHAIN_METHODS = setOf("ifPresent", "map", "orElse", "orElseGet", "orElseThrow", "filter", "isPresent")

    fun migrate(pass: StructuralRefactorPass, projectDir: Path, dryRun: Boolean): Result {
        val srcDir = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(srcDir)) return Result()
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

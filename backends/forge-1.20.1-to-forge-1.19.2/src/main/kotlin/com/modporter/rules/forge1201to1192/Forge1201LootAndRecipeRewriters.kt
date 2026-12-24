package com.modporter.rules.forge1201to1192

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.LongLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * Transports native Forge 1.20.1 `AnyOfCondition.anyOf(...)` loot condition builders to Forge 1.19.2
 * `AlternativeLootItemCondition.alternative(...)`, preserving ordered short-circuit evaluation and
 * rejecting shadowed owners or unproved shapes.
 */
internal object Forge1201LootAndRecipeRewriters {
    const val RULE_LOOT_OR = "forge1201-1192.loot-native-or"
    const val RULE_LOOT_PARAMS_BUILDER = "forge1201-1192.loot-params-builder"
    private const val NATIVE_PKG = "net.minecraft.world.level.storage.loot.predicates"
    private const val LOOT_PKG = "net.minecraft.world.level.storage.loot"
    private const val OLD_SIMPLE = "AnyOfCondition"
    private const val DST_SIMPLE = "AlternativeLootItemCondition"
    private const val OLD_FQN = "$NATIVE_PKG.$OLD_SIMPLE"
    private const val DST_FQN = "$NATIVE_PKG.$DST_SIMPLE"
    private const val LOOT_PARAMS_SIMPLE = "LootParams"
    private const val LOOT_CONTEXT_SIMPLE = "LootContext"
    private const val LOOT_PARAMS_FQN = "$LOOT_PKG.$LOOT_PARAMS_SIMPLE"
    private const val LOOT_CONTEXT_FQN = "$LOOT_PKG.$LOOT_CONTEXT_SIMPLE"

    data class RewriteOutcome(
        val updatedSource: String? = null,
        val changes: List<Change> = emptyList(),
        val refusals: List<RuleRefusal> = emptyList(),
    )

    fun rewrite(
        file: Path,
        source: String,
        unit: CompilationUnit,
        sdkContext: Forge1201BackportSdkContext? = null,
        projectTypeIndex: Forge1201NameResolution.ProjectTypeIndex? = null,
    ): RewriteOutcome {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        var changed = false

        if (OLD_SIMPLE in source) {
            val explicit = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == OLD_SIMPLE }
            val wildcards = unit.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }
            val relevant = (explicit.isEmpty() && NATIVE_PKG in wildcards) || explicit.singleOrNull()?.nameAsString == OLD_FQN
            if (relevant) {
                val simpleUses = unit.findAll(NameExpr::class.java).filter { it.nameAsString == OLD_SIMPLE }
                val hasExplicit = explicit.singleOrNull()?.nameAsString == OLD_FQN
                val anyOfAnalysis = Forge1201NameResolution.analyzeSourceReferences(
                    file = file, unit = unit, srcFqn = OLD_FQN,
                    hasExplicitImport = hasExplicit, hasWildcardImport = !hasExplicit && NATIVE_PKG in wildcards,
                    sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
                if (simpleUses.isNotEmpty() || explicit.isNotEmpty()) {
                    if (anyOfAnalysis.topLevelClash) {
                        return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_LOOT_OR, file, 1,
                            "Source type AnyOfCondition is shadowed by a top-level project declaration")))
                    }
                    if (anyOfAnalysis.hasAmbiguity) {
                        val (ambNode, ambReason) = anyOfAnalysis.ambiguousNodes.first()
                        return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_LOOT_OR, file, ambNode.begin.map { it.line }.orElse(1), ambReason)))
                    }
                    val hasStaticImp = unit.imports.any { it.isStatic && (it.nameAsString == OLD_FQN || it.nameAsString.startsWith("$OLD_FQN.")) }
                    if (hasStaticImp) {
                        return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_LOOT_OR, file, 1,
                            "Unsupported static import from AnyOfCondition")))
                    }
                    if (!anyOfAnalysis.hasMcRefs && hasExplicit && (anyOfAnalysis.hasUserRefs || Forge1201NameResolution.hasAnyUnitTypeOrTypeParamDecl(unit, OLD_SIMPLE))) {
                        val oldImport = explicit.single()
                        oldImport.remove()
                        changes += Change(file, oldImport.begin.map { it.line }.orElse(1),
                            "Remove unused 1.20.1 SDK import $OLD_FQN (all references bind to project declarations)",
                            OLD_FQN, "(removed)", Confidence.HIGH, RULE_LOOT_OR)
                        changed = true
                    } else if (anyOfAnalysis.hasMcRefs || hasExplicit) {
                        val dstPlan = Forge1201NameResolution.planTargetType(
                            file, unit, DST_FQN, needExprPosition = anyOfAnalysis.mcNameRefs.isNotEmpty(),
                            srcSimpleBeingReplaced = OLD_SIMPLE, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                            srcFqnBeingReplaced = OLD_FQN,
                        )
                        if (dstPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                            return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_LOOT_OR, file, 1,
                                dstPlan.reason ?: "AlternativeLootItemCondition is shadowed")))
                        }
                        if (anyOfAnalysis.mcTypeRefs.isNotEmpty()) {
                            return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_LOOT_OR, file, anyOfAnalysis.mcTypeRefs.first().begin.map { it.line }.orElse(1),
                                "Unsupported AnyOfCondition type usage outside static anyOf(...) factory call")))
                        }
                        for (scope in anyOfAnalysis.mcNameRefs) {
                            val call = scope.parentNode.orElse(null) as? MethodCallExpr
                            if (call == null || call.scope.orElse(null) !== scope || call.nameAsString != "anyOf" || call.typeArguments.isPresent) {
                                return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_LOOT_OR, file, scope.begin.map { it.line }.orElse(1),
                                    "Unsupported AnyOfCondition usage outside static anyOf(...) factory call")))
                            }
                            Forge1201NameResolution.replaceNameExprWithTypeRef(scope, dstPlan.refText)
                            call.setName("alternative")
                            changes += Change(file, call.begin.map { it.line }.orElse(1),
                                "Keep ordered short-circuit loot OR in native 1.19.2",
                                "$OLD_SIMPLE.anyOf", "${dstPlan.refText}.alternative", Confidence.HIGH, RULE_LOOT_OR)
                            changed = true
                        }
                        val oldImport = explicit.singleOrNull()
                        if (oldImport != null) {
                            if (dstPlan.mode == Forge1201NameResolution.TargetRefMode.USE_FQN ||
                                unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == DST_FQN }
                            ) {
                                oldImport.remove()
                            } else {
                                oldImport.setName(DST_FQN)
                            }
                            changes += Change(file, oldImport.begin.map { it.line }.orElse(1),
                                "Rewrite AnyOfCondition import to ${dstPlan.refText}",
                                OLD_FQN, dstPlan.refText, Confidence.HIGH, RULE_LOOT_OR)
                            changed = true
                        }
                    }
                }
            }
        }

        if (LOOT_PARAMS_SIMPLE in source) {
            changed = rewriteLootParamsBuilder(file, unit, sdkContext, projectTypeIndex, changes, refusals) || changed
        }

        if ("getResolver" in source && "getLootTable" in source) {
            changed = rewriteLootContextGetResolver(file, unit, changes) || changed
        }

        if (!changed) return RewriteOutcome(refusals = refusals)
        return RewriteOutcome(updatedSource = unit.toString(), changes = changes, refusals = refusals)
    }

    private fun rewriteLootContextGetResolver(
        file: Path,
        unit: CompilationUnit,
        changes: MutableList<Change>,
    ): Boolean {
        val hasLootContextImport = unit.imports.any {
            !it.isStatic && ((it.isAsterisk && it.nameAsString == LOOT_PKG) || it.nameAsString == LOOT_CONTEXT_FQN)
        }
        if (!hasLootContextImport) return false
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == LOOT_CONTEXT_SIMPLE } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString == LOOT_CONTEXT_SIMPLE }
        ) {
            return false
        }
        val lootContextVars = buildSet {
            for (p in unit.findAll(Parameter::class.java)) {
                val t = p.typeAsString
                if (t == LOOT_CONTEXT_SIMPLE || t == LOOT_CONTEXT_FQN) add(p.nameAsString)
            }
            for (v in unit.findAll(VariableDeclarator::class.java)) {
                val t = v.typeAsString
                if (t == LOOT_CONTEXT_SIMPLE || t == LOOT_CONTEXT_FQN) add(v.nameAsString)
            }
        }
        var changed = false
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "getLootTable" || call.arguments.size != 1) continue
            val inner = call.scope.orElse(null) as? MethodCallExpr ?: continue
            if (inner.nameAsString != "getResolver" || inner.arguments.isNotEmpty()) continue
            val ctx = inner.scope.orElse(null) ?: continue
            val resolvedFqn = runCatching {
                val t = ctx.calculateResolvedType()
                if (t.isReferenceType) t.asReferenceType().qualifiedName else null
            }.getOrNull()
            val isLootContext = resolvedFqn == LOOT_CONTEXT_FQN ||
                (resolvedFqn == null && ctx is NameExpr && ctx.nameAsString in lootContextVars)
            if (!isLootContext) continue
            call.setScope(ctx.clone())
            changes += Change(
                file, call.begin.map { it.line }.orElse(1),
                "Lower LootContext.getResolver().getLootTable(id) -> LootContext.getLootTable(id)",
                "getResolver().getLootTable", "getLootTable", Confidence.HIGH, RULE_LOOT_PARAMS_BUILDER,
            )
            changed = true
        }
        return changed
    }

    private fun rewriteLootParamsBuilder(
        file: Path,
        unit: CompilationUnit,
        sdkContext: Forge1201BackportSdkContext?,
        projectTypeIndex: Forge1201NameResolution.ProjectTypeIndex?,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val explicit = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == LOOT_PARAMS_SIMPLE }
        val wildcards = unit.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }
        val hasImportedOwner = explicit.singleOrNull()?.nameAsString == LOOT_PARAMS_FQN ||
            (explicit.isEmpty() && LOOT_PKG in wildcards)
        val fqnTypeUses = unit.findAll(ClassOrInterfaceType::class.java).filter {
            it.nameAsString == LOOT_PARAMS_SIMPLE && it.scope.orElse(null)?.toString() == LOOT_PKG
        }
        if (!hasImportedOwner && fqnTypeUses.isEmpty()) return false

        val hasExplicit = explicit.singleOrNull()?.nameAsString == LOOT_PARAMS_FQN
        val lpAnalysis = Forge1201NameResolution.analyzeSourceReferences(
            file = file, unit = unit, srcFqn = LOOT_PARAMS_FQN,
            hasExplicitImport = hasExplicit, hasWildcardImport = !hasExplicit && LOOT_PKG in wildcards,
            sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
        )
        if (lpAnalysis.topLevelClash) {
            refusals += RuleRefusal(RULE_LOOT_PARAMS_BUILDER, file, 1,
                "Shadowed or conflicting LootParams owner")
            return false
        }
        if (lpAnalysis.hasAmbiguity) {
            val (ambNode, ambReason) = lpAnalysis.ambiguousNodes.first()
            refusals += RuleRefusal(RULE_LOOT_PARAMS_BUILDER, file, ambNode.begin.map { it.line }.orElse(1), ambReason)
            return false
        }
        if (unit.imports.any { it.isStatic && it.nameAsString.startsWith("$LOOT_PARAMS_FQN.") }) {
            refusals += RuleRefusal(RULE_LOOT_PARAMS_BUILDER, file, 1,
                "Shadowed or conflicting LootParams static import")
            return false
        }
        if (!lpAnalysis.hasMcRefs && fqnTypeUses.isEmpty()) {
            if (hasExplicit && (lpAnalysis.hasUserRefs || Forge1201NameResolution.hasAnyUnitTypeOrTypeParamDecl(unit, LOOT_PARAMS_SIMPLE))) {
                val oldImport = explicit.single()
                oldImport.remove()
                changes += Change(file, oldImport.begin.map { it.line }.orElse(1),
                    "Remove unused 1.20.1 SDK import $LOOT_PARAMS_FQN (all references bind to project declarations)",
                    LOOT_PARAMS_FQN, "(removed)", Confidence.HIGH, RULE_LOOT_PARAMS_BUILDER)
                return true
            }
            if (!hasExplicit) return false
        }
        val dstPlan = Forge1201NameResolution.planTargetType(
            file, unit, LOOT_CONTEXT_FQN, needExprPosition = false,
            srcSimpleBeingReplaced = LOOT_PARAMS_SIMPLE, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
            srcFqnBeingReplaced = LOOT_PARAMS_FQN,
        )
        if (dstPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
            refusals += RuleRefusal(RULE_LOOT_PARAMS_BUILDER, file, 1,
                dstPlan.reason ?: "LootContext is shadowed")
            return false
        }

        if (lpAnalysis.mcNameRefs.isNotEmpty()) {
            refusals += RuleRefusal(RULE_LOOT_PARAMS_BUILDER, file, lpAnalysis.mcNameRefs.first().begin.map { it.line }.orElse(1),
                "Unsupported LootParams static reference outside LootParams/LootParams.Builder")
            return false
        }

        val typeUses = (lpAnalysis.mcTypeRefs + fqnTypeUses).distinctBy { System.identityHashCode(it) }
        if (typeUses.isEmpty() && explicit.isEmpty()) return false

        val mcTypeSet = lpAnalysis.mcTypeSet
        val directCtor = unit.findAll(ObjectCreationExpr::class.java).firstOrNull { creation ->
            val t = creation.type
            (t in mcTypeSet) ||
                (t.nameAsString == LOOT_PARAMS_SIMPLE && t.scope.orElse(null)?.toString() == LOOT_PKG)
        }
        if (directCtor != null) {
            refusals += RuleRefusal(RULE_LOOT_PARAMS_BUILDER, file, directCtor.begin.map { it.line }.orElse(1),
                "Direct new LootParams(...) constructor has no lossless Forge 1.19.2 equivalent")
            return false
        }

        val standaloneUses = typeUses.filter { typeNode ->
            val parent = typeNode.parentNode.orElse(null) as? ClassOrInterfaceType
            parent == null || parent.scope.orElse(null) !== typeNode || parent.nameAsString != "Builder"
        }

        if (standaloneUses.isNotEmpty()) {
            val lootParamsVars = LinkedHashSet<String>()
            val lootTableVars = LinkedHashSet<String>()
            for (v in unit.findAll(VariableDeclarator::class.java)) {
                val ts = v.typeAsString
                if (ts == LOOT_PARAMS_SIMPLE || ts == LOOT_PARAMS_FQN) lootParamsVars += v.nameAsString
                if (ts == "LootTable" || ts == "$LOOT_PKG.LootTable") lootTableVars += v.nameAsString
            }
            for (p in unit.findAll(Parameter::class.java)) {
                val ts = p.typeAsString
                if (ts == LOOT_PARAMS_SIMPLE || ts == LOOT_PARAMS_FQN) lootParamsVars += p.nameAsString
                if (ts == "LootTable" || ts == "$LOOT_PKG.LootTable") lootTableVars += p.nameAsString
            }

            fun isLootTableScope(scope: com.github.javaparser.ast.expr.Expression?): Boolean {
                if (scope == null) return false
                val resolved = runCatching {
                    val t = scope.calculateResolvedType()
                    if (t.isReferenceType) t.asReferenceType().qualifiedName else null
                }.getOrNull()
                if (resolved != null) return resolved == "$LOOT_PKG.LootTable"
                return (scope is NameExpr && scope.nameAsString in lootTableVars) ||
                    (scope is MethodCallExpr && scope.nameAsString == "getLootTable")
            }

            fun isLootParamsScope(scope: com.github.javaparser.ast.expr.Expression?): Boolean {
                if (scope == null) return false
                val resolved = runCatching {
                    val t = scope.calculateResolvedType()
                    if (t.isReferenceType) t.asReferenceType().qualifiedName else null
                }.getOrNull()
                if (resolved != null) return resolved == LOOT_PARAMS_FQN
                return scope is NameExpr && scope.nameAsString in lootParamsVars
            }

            fun isSeedArg(expr: com.github.javaparser.ast.expr.Expression): Boolean {
                if (expr is LongLiteralExpr) return true
                if (expr is LambdaExpr || expr is MethodReferenceExpr) return false
                val resolved = runCatching { expr.calculateResolvedType().describe() }.getOrNull()
                return resolved == "long" || resolved == "java.lang.Long" ||
                    (expr is MethodCallExpr && expr.nameAsString == "getLootTableSeed")
            }

            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val scope = call.scope.orElse(null)
                if (isLootTableScope(scope)) {
                    val seededFill = call.nameAsString == "fill" && call.arguments.size == 3
                    val seededRandom = call.nameAsString == "getRandomItems" &&
                        (call.arguments.size == 3 || (call.arguments.size == 2 && isSeedArg(call.getArgument(1))))
                    if (seededFill || seededRandom) {
                        refusals += RuleRefusal(
                            RULE_LOOT_PARAMS_BUILDER, file, call.begin.map { it.line }.orElse(1),
                            "Seeded LootTable.${call.nameAsString}(..., seed) has no lossless Forge 1.19.2 equivalent; refusing LootParams -> LootContext lowering",
                        )
                        return false
                    }
                }
                if (isLootParamsScope(scope) && call.nameAsString !in setOf(
                        "getParameter", "getOptionalParameter", "hasParam", "getParamOrNull", "getLuck", "getLevel",
                    )
                ) {
                    refusals += RuleRefusal(
                        RULE_LOOT_PARAMS_BUILDER, file, call.begin.map { it.line }.orElse(1),
                        "Unsupported LootParams.${call.nameAsString}(...) call has no verified Forge 1.19.2 LootContext equivalent",
                    )
                    return false
                }
            }

            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val scope = call.scope.orElse(null)
                if (!isLootParamsScope(scope)) continue
                val replacement = when (call.nameAsString) {
                    "getParameter" -> "getParam"
                    "getOptionalParameter" -> "getParamOrNull"
                    else -> continue
                }
                val old = call.nameAsString
                call.setName(replacement)
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Rewrite LootParams.$old -> LootContext.$replacement",
                    old, replacement, Confidence.HIGH, RULE_LOOT_PARAMS_BUILDER,
                )
            }
        }

        var changed = false
        for (t in typeUses) {
            val isBuilder = (t.parentNode.orElse(null) as? ClassOrInterfaceType)?.let {
                it.scope.orElse(null) === t && it.nameAsString == "Builder"
            } == true
            val isAlreadyFqn = t.scope.orElse(null)?.toString() == LOOT_PKG
            val targetText = if (isAlreadyFqn) LOOT_CONTEXT_FQN else dstPlan.refText
            Forge1201NameResolution.applyTypeTarget(t, targetText)
            changes += Change(
                file, t.begin.map { it.line }.orElse(1),
                if (isBuilder) "Rewrite LootParams.Builder -> $targetText.Builder (signature-identical on 1.19.2)"
                else "Rewrite standalone unseeded LootParams -> $targetText (verified lossless on 1.19.2)",
                if (isBuilder) "$LOOT_PARAMS_SIMPLE.Builder" else LOOT_PARAMS_SIMPLE,
                if (isBuilder) "$targetText.Builder" else targetText,
                Confidence.HIGH, RULE_LOOT_PARAMS_BUILDER,
            )
            changed = true
        }
        val oldImport = explicit.singleOrNull()
        if (oldImport != null) {
            if (dstPlan.mode == Forge1201NameResolution.TargetRefMode.USE_FQN ||
                unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == LOOT_CONTEXT_FQN }
            ) {
                oldImport.remove()
            } else {
                oldImport.setName(LOOT_CONTEXT_FQN)
            }
            changes += Change(file, oldImport.begin.map { it.line }.orElse(1),
                "Rewrite LootParams import to ${dstPlan.refText}",
                LOOT_PARAMS_FQN, dstPlan.refText, Confidence.HIGH, RULE_LOOT_PARAMS_BUILDER)
            changed = true
        }
        return changed
    }
}

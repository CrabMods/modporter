package com.modporter.rules.forge1201to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * Guarded 1:1 type renames and JOML <-> com.mojang.math method/type rewrites for Forge 1.20.1 -> 1.19.2.
 * Always verifies ownership against the declared imports / source 1.20.1 SDK and refuses shadowed owners.
 */
internal object Forge1201TypeAndMemberRewriters {
    const val RULE_CLASS_RENAME = "forge1201-1192.class-rename"
    const val RULE_JOML_MATH = "forge1201-1192.joml-math"
    const val RULE_ITEM_DISPLAY_CONTEXT = "forge1201-1192.item-display-context"

    private val TYPE_RENAMES = mapOf(
        "net.minecraft.world.level.material.MapColor" to "net.minecraft.world.level.material.MaterialColor",
        "net.minecraft.client.gui.components.Renderable" to "net.minecraft.client.gui.components.Widget",
        "net.minecraftforge.common.extensions.IForgeTransformation" to "net.minecraftforge.client.extensions.IForgeTransformation",
        "net.minecraft.client.telemetry.ClientTelemetryManager" to "net.minecraft.client.ClientTelemetryManager",
        "net.minecraft.client.resources.model.AtlasSet" to "net.minecraft.client.renderer.texture.AtlasSet",
        "net.minecraft.world.level.block.BambooStalkBlock" to "net.minecraft.world.level.block.BambooBlock",
        "org.joml.Matrix3f" to "com.mojang.math.Matrix3f",
        "org.joml.Matrix4f" to "com.mojang.math.Matrix4f",
        "org.joml.Quaternionf" to "com.mojang.math.Quaternion",
        "org.joml.Vector3d" to "com.mojang.math.Vector3d",
        "org.joml.Vector3f" to "com.mojang.math.Vector3f",
        "org.joml.Vector4f" to "com.mojang.math.Vector4f",
    )

    private const val ITEM_DISPLAY_CONTEXT_SRC = "net.minecraft.world.item.ItemDisplayContext"
    private const val TRANSFORM_TYPE_DST = "net.minecraft.client.renderer.block.model.ItemTransforms.TransformType"
    private const val TRANSFORM_TYPE_DESC_DST = "Lnet/minecraft/client/renderer/block/model/ItemTransforms\$TransformType;"
    private val MIXIN_DESCRIPTOR_ANNOTATIONS = setOf(
        "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable",
        "ModifyConstant", "WrapOperation", "At", "Overwrite", "Accessor", "Invoker",
    )

    private data class DescriptorMapping(
        val srcFqn: String,
        val dstFqn: String,
        val srcDesc: String,
        val dstDesc: String,
        val ruleId: String,
    )

    private val MIXIN_DESCRIPTOR_MAPPINGS: List<DescriptorMapping> = buildList {
        for ((src, dst) in TYPE_RENAMES) {
            val rule = if (src.startsWith("org.joml.")) RULE_JOML_MATH else RULE_CLASS_RENAME
            add(DescriptorMapping(src, dst, "L${src.replace('.', '/')};", "L${dst.replace('.', '/')};", rule))
        }
        add(
            DescriptorMapping(
                ITEM_DISPLAY_CONTEXT_SRC,
                TRANSFORM_TYPE_DST,
                "L${ITEM_DISPLAY_CONTEXT_SRC.replace('.', '/')};",
                TRANSFORM_TYPE_DESC_DST,
                RULE_ITEM_DISPLAY_CONTEXT,
            ),
        )
    }

    private fun rewriteMixinDescriptors(
        file: Path,
        unit: CompilationUnit,
        srcIdx: Forge1201BackportSdkIndex?,
        dstIdx: Forge1201BackportSdkIndex?,
        changes: MutableList<Change>,
    ): Boolean {
        val hasMixinImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "org.spongepowered.asm.mixin.Mixin" }
        val activeMappings = MIXIN_DESCRIPTOR_MAPPINGS.filter { m ->
            (srcIdx == null || srcIdx.hasSourceOrBinary(m.srcFqn)) &&
                (dstIdx == null || dstIdx.hasSourceOrBinary(m.dstFqn))
        }
        if (activeMappings.isEmpty()) return false
        var changed = false
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val isMixinClass = cls.annotations.any { ann ->
                ann.nameAsString == "org.spongepowered.asm.mixin.Mixin" ||
                    (hasMixinImport && ann.nameAsString == "Mixin")
            }
            if (!isMixinClass) continue
            for (ann in cls.findAll(AnnotationExpr::class.java)) {
                val annSimple = ann.nameAsString.substringAfterLast('.')
                if (annSimple !in MIXIN_DESCRIPTOR_ANNOTATIONS) continue
                for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                    var value = lit.asString()
                    var updated = value
                    val matchedRules = linkedSetOf<String>()
                    for (m in activeMappings) {
                        if (m.srcDesc in updated) {
                            updated = updated.replace(m.srcDesc, m.dstDesc)
                            matchedRules += m.ruleId
                        }
                    }
                    if (updated != value) {
                        lit.setString(updated)
                        val ruleId = matchedRules.first()
                        changes += Change(
                            file,
                            lit.begin.map { it.line }.orElse(1),
                            "Rewrite Mixin descriptor type(s) $value -> $updated",
                            value,
                            updated,
                            Confidence.HIGH,
                            ruleId,
                        )
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    data class RewriteOutcome(
        val updatedSource: String? = null,
        val changes: List<Change> = emptyList(),
        val refusals: List<RuleRefusal> = emptyList(),
    )

    fun rewrite(
        file: Path,
        unit: CompilationUnit,
        sdkContext: Forge1201BackportSdkContext,
        projectTypeIndex: Forge1201NameResolution.ProjectTypeIndex? = null,
    ): RewriteOutcome {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        var changed = false

        val srcIdx = sdkContext.sourceIndex
        val dstIdx = sdkContext.targetIndex

        // Pre-detect owned type renames and JOML member/ctor rewrites BEFORE mutating imports,
        // so calculateResolvedType() still sees original 1.20.1 org.joml.* types on same-file and cross-file expressions.
        val activeTypeRenames = linkedMapOf<String, String>()
        val renamedSimple = linkedMapOf<String, String>()
        val renamePlans = linkedMapOf<String, Forge1201NameResolution.TargetRefPlan>()
        val mcTypeSets = linkedMapOf<String, Set<ClassOrInterfaceType>>()
        val mcNameSets = linkedMapOf<String, Set<NameExpr>>()
        val importNodesToRename = mutableListOf<Triple<com.github.javaparser.ast.ImportDeclaration, String, Forge1201NameResolution.TargetRefPlan>>()
        val unusedImportsToRemove = mutableListOf<Triple<com.github.javaparser.ast.ImportDeclaration, String, String>>()
        val wildcardImportsToAdd = linkedSetOf<String>()

        val unitPkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: ""
        val wildcardPkgs = unit.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }.toSet()

        fun registerRename(fqn: String, target: String, imp: com.github.javaparser.ast.ImportDeclaration?, line: Int): Boolean {
            val srcSimple = fqn.substringAfterLast('.')
            val ruleId = if (fqn.startsWith("org.joml.")) RULE_JOML_MATH else RULE_CLASS_RENAME
            if (srcIdx != null && !srcIdx.hasSourceOrBinary(fqn)) return false
            if (dstIdx != null && !dstIdx.hasSourceOrBinary(target)) {
                refusals += RuleRefusal(ruleId, file, line,
                    "Target type $target missing from Forge 1.19.2 SDK")
                return false
            }
            val analysis = Forge1201NameResolution.analyzeSourceReferences(
                file = file,
                unit = unit,
                srcFqn = fqn,
                hasExplicitImport = imp != null,
                hasWildcardImport = imp == null,
                sdkContext = sdkContext,
                projectTypeIndex = projectTypeIndex,
            )
            if (analysis.topLevelClash) {
                refusals += RuleRefusal(ruleId, file, line,
                    "Source type $srcSimple is shadowed by a top-level project declaration")
                return false
            }
            if (analysis.hasAmbiguity) {
                val (ambNode, ambReason) = analysis.ambiguousNodes.first()
                refusals += RuleRefusal(ruleId, file, ambNode.begin.map { it.line }.orElse(line), ambReason)
                return false
            }
            if (!analysis.hasMcRefs) {
                if (imp != null && (analysis.hasUserRefs || Forge1201NameResolution.hasAnyUnitTypeOrTypeParamDecl(unit, srcSimple))) {
                    unusedImportsToRemove += Triple(imp, fqn, ruleId)
                    return false
                }
                if (imp == null) {
                    return false
                }
            }
            val plan = Forge1201NameResolution.planTargetType(
                file = file,
                unit = unit,
                targetTopLevelFqn = target,
                needExprPosition = analysis.mcNameRefs.isNotEmpty(),
                srcSimpleBeingReplaced = srcSimple,
                sdkContext = sdkContext,
                projectTypeIndex = projectTypeIndex,
                srcFqnBeingReplaced = fqn,
            )
            if (plan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                refusals += RuleRefusal(ruleId, file, line, plan.reason ?: "Target type $target is shadowed")
                return false
            }
            activeTypeRenames[fqn] = target
            renamedSimple[srcSimple] = plan.refText
            renamePlans[fqn] = plan
            mcTypeSets[srcSimple] = analysis.mcTypeSet
            mcNameSets[srcSimple] = analysis.mcNameSet
            if (imp != null) {
                importNodesToRename += Triple(imp, fqn, plan)
            } else if (plan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) {
                val targetPkg = target.substringBeforeLast('.', "")
                if (targetPkg != unitPkg && targetPkg !in wildcardPkgs &&
                    unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == target }
                ) {
                    wildcardImportsToAdd += target
                }
            }
            return true
        }

        for (imp in unit.imports.toList()) {
            if (imp.isStatic || imp.isAsterisk) continue
            val fqn = imp.nameAsString
            val target = TYPE_RENAMES[fqn] ?: continue
            registerRename(fqn, target, imp, imp.begin.map { it.line }.orElse(1))
        }

        // Also handle wildcard imports covering TYPE_RENAMES source packages (e.g. import net.minecraft.world.level.material.*;)
        if (wildcardPkgs.isNotEmpty()) {
            for ((fqn, target) in TYPE_RENAMES) {
                if (fqn in activeTypeRenames) continue
                val srcPkg = fqn.substringBeforeLast('.', "")
                if (srcPkg !in wildcardPkgs) continue
                val srcSimple = fqn.substringAfterLast('.')
                val hasExplicitSameSimple = unit.imports.any {
                    !it.isStatic && !it.isAsterisk && it.name.identifier == srcSimple
                }
                if (hasExplicitSameSimple) continue
                val isReferenced = unit.findAll(ClassOrInterfaceType::class.java).any { !it.scope.isPresent && it.nameAsString == srcSimple } ||
                    unit.findAll(NameExpr::class.java).any { it.nameAsString == srcSimple }
                if (!isReferenced) continue
                val firstLine = unit.findAll(ClassOrInterfaceType::class.java)
                    .firstOrNull { !it.scope.isPresent && it.nameAsString == srcSimple }?.begin?.map { it.line }?.orElse(1)
                    ?: unit.findAll(NameExpr::class.java).firstOrNull { it.nameAsString == srcSimple }?.begin?.map { it.line }?.orElse(1) ?: 1
                registerRename(fqn, target, imp = null, line = firstLine)
            }
        }

        changed = rewriteJomlPreImportMutation(file, unit, activeTypeRenames, mcTypeSets, changes, refusals) || changed

        for ((imp, fqn, ruleId) in unusedImportsToRemove) {
            val line = imp.begin.map { it.line }.orElse(1)
            imp.remove()
            changes += Change(
                file, line,
                "Remove unused 1.20.1 SDK import $fqn (all references bind to project declarations)",
                fqn, "(removed)", Confidence.HIGH, ruleId,
            )
            changed = true
        }

        for ((imp, fqn, plan) in importNodesToRename) {
            val target = plan.fqn
            val ruleId = if (fqn.startsWith("org.joml.")) RULE_JOML_MATH else RULE_CLASS_RENAME
            if (plan.mode == Forge1201NameResolution.TargetRefMode.USE_FQN) {
                imp.remove()
                changes += Change(file, imp.begin.map { it.line }.orElse(1),
                    "Remove import $fqn (using FQN $target to avoid target-name collision)",
                    fqn, "(removed; use $target)", Confidence.HIGH, ruleId)
                changed = true
            } else {
                val alreadyHasTarget = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == target }
                if (alreadyHasTarget) {
                    imp.remove()
                } else {
                    imp.setName(target)
                }
                changes += Change(file, imp.begin.map { it.line }.orElse(1),
                    "Rename import $fqn -> $target", fqn, target, Confidence.HIGH, ruleId)
                changed = true
            }
        }
        for (target in wildcardImportsToAdd) {
            if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == target }) {
                unit.addImport(target)
                changed = true
            }
        }

        // Handle ItemDisplayContext -> ItemTransforms.TransformType (explicit or wildcard import, lexical scope)
        val displayImport = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == ITEM_DISPLAY_CONTEXT_SRC }
        val displayWildcard = displayImport == null &&
            "net.minecraft.world.item" in wildcardPkgs &&
            unit.imports.none { !it.isStatic && !it.isAsterisk && it.name.identifier == "ItemDisplayContext" } &&
            (unit.findAll(ClassOrInterfaceType::class.java).any { !it.scope.isPresent && it.nameAsString == "ItemDisplayContext" } ||
                unit.findAll(NameExpr::class.java).any { it.nameAsString == "ItemDisplayContext" })
        val itemTransformsFqn = "net.minecraft.client.renderer.block.model.ItemTransforms"
        var displayMcTypes: Set<ClassOrInterfaceType> = emptySet()
        var displayMcNames: Set<NameExpr> = emptySet()
        val displayPlan: Forge1201NameResolution.TargetRefPlan? = if (displayImport != null || displayWildcard) {
            val line = displayImport?.begin?.map { it.line }?.orElse(1) ?: 1
            val analysis = Forge1201NameResolution.analyzeSourceReferences(
                file = file, unit = unit, srcFqn = ITEM_DISPLAY_CONTEXT_SRC,
                hasExplicitImport = displayImport != null, hasWildcardImport = displayImport == null,
                sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
            )
            when {
                analysis.topLevelClash -> {
                    refusals += RuleRefusal(RULE_ITEM_DISPLAY_CONTEXT, file, line,
                        "Source type ItemDisplayContext is shadowed by a top-level project declaration")
                    null
                }
                analysis.hasAmbiguity -> {
                    val (ambNode, ambReason) = analysis.ambiguousNodes.first()
                    refusals += RuleRefusal(RULE_ITEM_DISPLAY_CONTEXT, file, ambNode.begin.map { it.line }.orElse(line), ambReason)
                    null
                }
                !analysis.hasMcRefs && displayImport != null &&
                    (analysis.hasUserRefs || Forge1201NameResolution.hasAnyUnitTypeOrTypeParamDecl(unit, "ItemDisplayContext")) -> {
                    displayImport.remove()
                    changes += Change(file, line,
                        "Remove unused 1.20.1 SDK import $ITEM_DISPLAY_CONTEXT_SRC (all references bind to project declarations)",
                        ITEM_DISPLAY_CONTEXT_SRC, "(removed)", Confidence.HIGH, RULE_ITEM_DISPLAY_CONTEXT)
                    changed = true
                    null
                }
                !analysis.hasMcRefs && displayImport == null -> null
                else -> {
                    displayMcTypes = analysis.mcTypeSet
                    displayMcNames = analysis.mcNameSet
                    val p = Forge1201NameResolution.planTargetType(
                        file, unit, itemTransformsFqn, needExprPosition = analysis.mcNameRefs.isNotEmpty(),
                        srcSimpleBeingReplaced = "ItemDisplayContext",
                        sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                        srcFqnBeingReplaced = ITEM_DISPLAY_CONTEXT_SRC,
                    )
                    if (p.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                        refusals += RuleRefusal(RULE_ITEM_DISPLAY_CONTEXT, file, line, p.reason ?: "Target $itemTransformsFqn is shadowed")
                        null
                    } else {
                        p
                    }
                }
            }
        } else null
        val renameDisplayContext = displayPlan != null
        val displayTargetText = if (displayPlan?.mode == Forge1201NameResolution.TargetRefMode.USE_FQN) {
            TRANSFORM_TYPE_DST
        } else {
            "ItemTransforms.TransformType"
        }
        if (displayPlan != null) {
            if (displayPlan.mode == Forge1201NameResolution.TargetRefMode.USE_FQN) {
                if (displayImport != null) {
                    displayImport.remove()
                    changes += Change(file, displayImport.begin.map { it.line }.orElse(1),
                        "Remove ItemDisplayContext import (using FQN $TRANSFORM_TYPE_DST)",
                        ITEM_DISPLAY_CONTEXT_SRC, "(removed; use $TRANSFORM_TYPE_DST)",
                        Confidence.HIGH, RULE_ITEM_DISPLAY_CONTEXT)
                    changed = true
                }
            } else if (displayImport != null) {
                if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == itemTransformsFqn }) {
                    displayImport.setName(itemTransformsFqn)
                } else {
                    displayImport.remove()
                }
                changes += Change(file, displayImport.begin.map { it.line }.orElse(1),
                    "Rename ItemDisplayContext import to ItemTransforms",
                    ITEM_DISPLAY_CONTEXT_SRC, itemTransformsFqn,
                    Confidence.HIGH, RULE_ITEM_DISPLAY_CONTEXT)
                changed = true
            } else if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == itemTransformsFqn }) {
                unit.addImport(itemTransformsFqn)
                changed = true
            }
        }

        // Handle static imports of renamed types (e.g. import static net.minecraft.world.level.material.MapColor.STONE;).
        // Static imports do not bind the owner simple name itself, so a nested class of the same name does not conflict.
        for (imp in unit.imports.toList()) {
            if (!imp.isStatic) continue
            val nameStr = imp.nameAsString
            if (imp.isAsterisk) {
                val mapped = TYPE_RENAMES[nameStr]
                if (mapped != null) {
                    val ruleId = if (nameStr.startsWith("org.joml.")) RULE_JOML_MATH else RULE_CLASS_RENAME
                    imp.setName(mapped)
                    changes += Change(file, imp.begin.map { it.line }.orElse(1),
                        "Rename static import $nameStr.* -> $mapped.*", "$nameStr.*", "$mapped.*", Confidence.HIGH, ruleId)
                    changed = true
                } else if (nameStr == ITEM_DISPLAY_CONTEXT_SRC) {
                    imp.setName(TRANSFORM_TYPE_DST)
                    changes += Change(file, imp.begin.map { it.line }.orElse(1),
                        "Rename static import $nameStr.* -> $TRANSFORM_TYPE_DST.*",
                        "$nameStr.*", "$TRANSFORM_TYPE_DST.*", Confidence.HIGH, RULE_ITEM_DISPLAY_CONTEXT)
                    changed = true
                }
            } else {
                val dot = nameStr.lastIndexOf('.')
                if (dot <= 0) continue
                val owner = nameStr.substring(0, dot)
                val member = nameStr.substring(dot + 1)
                val mapped = TYPE_RENAMES[owner]
                if (mapped != null) {
                    val ruleId = if (owner.startsWith("org.joml.")) RULE_JOML_MATH else RULE_CLASS_RENAME
                    imp.setName("$mapped.$member")
                    changes += Change(file, imp.begin.map { it.line }.orElse(1),
                        "Rename static import $nameStr -> $mapped.$member", nameStr, "$mapped.$member", Confidence.HIGH, ruleId)
                    changed = true
                } else if (owner == ITEM_DISPLAY_CONTEXT_SRC) {
                    imp.setName("$TRANSFORM_TYPE_DST.$member")
                    changes += Change(file, imp.begin.map { it.line }.orElse(1),
                        "Rename static import $nameStr -> $TRANSFORM_TYPE_DST.$member",
                        nameStr, "$TRANSFORM_TYPE_DST.$member", Confidence.HIGH, RULE_ITEM_DISPLAY_CONTEXT)
                    changed = true
                }
            }
        }

        // Rewrite JVM descriptors inside @Mixin annotations (e.g. Lorg/joml/Matrix4f; -> Lcom/mojang/math/Matrix4f;)
        changed = rewriteMixinDescriptors(file, unit, srcIdx, dstIdx, changes) || changed

        // Single unified pass: rename FQN & proven-MC simple type references (never touching proven-user symbols)
        for (t in unit.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.scope.isPresent) {
                val full = t.toString().substringBefore('<')
                val mappedFqn = TYPE_RENAMES[full]
                if (mappedFqn != null) {
                    val line = t.begin.map { it.line }.orElse(1)
                    val rootSeg = mappedFqn.substringBefore('.')
                    val ruleId = if (full.startsWith("org.joml.")) RULE_JOML_MATH else RULE_CLASS_RENAME
                    if (!Forge1201NameResolution.canUseFqnRoot(file, unit, rootSeg, needExprPosition = true, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex)) {
                        refusals += RuleRefusal(ruleId, file, line,
                            "Target FQN $mappedFqn root package '$rootSeg' is shadowed; refusing rewrite")
                        continue
                    }
                    Forge1201NameResolution.applyTypeTarget(t, mappedFqn)
                    changes += Change(file, line,
                        "Rename FQN type $full -> $mappedFqn", full, mappedFqn, Confidence.HIGH, ruleId)
                    changed = true
                } else if (full == ITEM_DISPLAY_CONTEXT_SRC) {
                    val line = t.begin.map { it.line }.orElse(1)
                    val rootSeg = TRANSFORM_TYPE_DST.substringBefore('.')
                    if (!Forge1201NameResolution.canUseFqnRoot(file, unit, rootSeg, needExprPosition = false, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex)) {
                        refusals += RuleRefusal(RULE_ITEM_DISPLAY_CONTEXT, file, line,
                            "Target FQN $TRANSFORM_TYPE_DST root package '$rootSeg' is shadowed; refusing rewrite")
                        continue
                    }
                    Forge1201NameResolution.applyTypeTarget(t, TRANSFORM_TYPE_DST)
                    changes += Change(file, line,
                        "Rename FQN type $ITEM_DISPLAY_CONTEXT_SRC -> $TRANSFORM_TYPE_DST",
                        ITEM_DISPLAY_CONTEXT_SRC, TRANSFORM_TYPE_DST, Confidence.HIGH, RULE_ITEM_DISPLAY_CONTEXT)
                    changed = true
                }
                continue
            }
            val name = t.nameAsString
            if (name == "ItemDisplayContext" && renameDisplayContext && t in displayMcTypes) {
                Forge1201NameResolution.applyTypeTarget(t, displayTargetText)
                changes += Change(file, t.begin.map { it.line }.orElse(1),
                    "Rename ItemDisplayContext -> $displayTargetText",
                    "ItemDisplayContext", displayTargetText, Confidence.HIGH, RULE_ITEM_DISPLAY_CONTEXT)
                changed = true
            } else {
                val dstRef = renamedSimple[name] ?: continue
                val allowedNodes = mcTypeSets[name] ?: continue
                if (t in allowedNodes && dstRef != name) {
                    val ruleId = if (activeTypeRenames.entries.any { it.key.substringAfterLast('.') == name && it.key.startsWith("org.joml.") }) RULE_JOML_MATH else RULE_CLASS_RENAME
                    Forge1201NameResolution.applyTypeTarget(t, dstRef)
                    changes += Change(file, t.begin.map { it.line }.orElse(1),
                        "Rename type $name -> $dstRef", name, dstRef, Confidence.HIGH, ruleId)
                    changed = true
                }
            }
        }

        // Rename FQN FieldAccessExpr qualifiers (e.g. net.minecraft.world.level.material.MapColor.GRASS)
        for (fa in unit.findAll(FieldAccessExpr::class.java).toList()) {
            val full = fa.toString()
            val mappedFqn = TYPE_RENAMES[full] ?: (if (full == ITEM_DISPLAY_CONTEXT_SRC) TRANSFORM_TYPE_DST else null) ?: continue
            val rule = when {
                full == ITEM_DISPLAY_CONTEXT_SRC -> RULE_ITEM_DISPLAY_CONTEXT
                full.startsWith("org.joml.") -> RULE_JOML_MATH
                else -> RULE_CLASS_RENAME
            }
            val line = fa.begin.map { it.line }.orElse(1)
            val rootSeg = mappedFqn.substringBefore('.')
            if (!Forge1201NameResolution.canUseFqnRoot(file, unit, rootSeg, needExprPosition = true, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex)) {
                refusals += RuleRefusal(rule, file, line,
                    "Target FQN $mappedFqn root package '$rootSeg' is shadowed; refusing rewrite")
                continue
            }
            fa.replace(Forge1201NameResolution.parseExprNode(mappedFqn))
            changes += Change(file, line,
                "Rename FQN qualifier $full -> $mappedFqn", full, mappedFqn, Confidence.HIGH, rule)
            changed = true
        }

        // Rename proven-MC static qualifier NameExpr (use FieldAccessExpr for compound names, never setName("A.B"))
        for (ne in unit.findAll(NameExpr::class.java).toList()) {
            val name = ne.nameAsString
            if (name == "ItemDisplayContext" && renameDisplayContext && ne in displayMcNames) {
                val line = ne.begin.map { it.line }.orElse(1)
                Forge1201NameResolution.replaceNameExprWithTypeRef(ne, displayTargetText)
                changes += Change(file, line,
                    "Rename qualifier ItemDisplayContext -> $displayTargetText",
                    "ItemDisplayContext", displayTargetText, Confidence.HIGH, RULE_ITEM_DISPLAY_CONTEXT)
                changed = true
            } else {
                val dstRef = renamedSimple[name] ?: continue
                val allowedNodes = mcNameSets[name] ?: continue
                if (ne in allowedNodes && dstRef != name) {
                    val ruleId = if (activeTypeRenames.entries.any { it.key.substringAfterLast('.') == name && it.key.startsWith("org.joml.") }) RULE_JOML_MATH else RULE_CLASS_RENAME
                    Forge1201NameResolution.replaceNameExprWithTypeRef(ne, dstRef)
                    changes += Change(file, ne.begin.map { it.line }.orElse(1),
                        "Rename static qualifier $name -> $dstRef", name, dstRef, Confidence.HIGH, ruleId)
                    changed = true
                }
            }
        }

        // Rewrite com.mojang.math.Axis.<XP|XN|YP|YN|ZP|ZN>.rotationDegrees/rotation(...) -> Vector3f.<axis>.rotationDegrees/rotation(...)
        // Gated on Axis import or FQN (NOT on org.joml.Vector3f import), using lexical scope for Axis and FQN when Vector3f is shadowed.
        val axisFqn = "com.mojang.math.Axis"
        val hasAxisImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == axisFqn }
        val axisAnalysis = if (hasAxisImport) {
            Forge1201NameResolution.analyzeSourceReferences(
                file = file, unit = unit, srcFqn = axisFqn,
                hasExplicitImport = true, hasWildcardImport = false,
                sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
            )
        } else null
        val axisMcNames = axisAnalysis?.mcNameSet ?: emptySet()
        val axisAmbMap = axisAnalysis?.ambiguousNodes?.associateBy({ it.first }, { it.second }) ?: emptyMap()
        val validAxes = setOf("XP", "XN", "YP", "YN", "ZP", "ZN")
        var rewroteAxis = false
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            val mName = call.nameAsString
            if (mName !in setOf("rotationDegrees", "rotation") || call.arguments.size != 1 || !call.scope.isPresent) continue
            val scopeExpr = call.scope.get()
            if (scopeExpr !is FieldAccessExpr) continue
            val axis = scopeExpr.nameAsString
            if (axis !in validAxes) continue
            val ownerExpr = scopeExpr.scope
            val ownerText = ownerExpr.toString()
            val isOwnedFqnAxis = ownerText == axisFqn
            val isOwnedSimpleAxis = ownerText == "Axis" && hasAxisImport
            if (!isOwnedFqnAxis && !isOwnedSimpleAxis) continue
            val line = call.begin.map { it.line }.orElse(1)
            if (isOwnedSimpleAxis) {
                if (axisAnalysis!!.topLevelClash) {
                    refusals += RuleRefusal(RULE_JOML_MATH, file, line,
                        "Axis is shadowed by a top-level project declaration; refusing $mName rewrite")
                    continue
                }
                val ambReason = axisAmbMap[scopeExpr] ?: axisAmbMap[ownerExpr]
                if (ambReason != null) {
                    refusals += RuleRefusal(RULE_JOML_MATH, file, line, ambReason)
                    continue
                }
                if (ownerExpr !is NameExpr || ownerExpr !in axisMcNames) {
                    // Proven user reference; leave untouched.
                    continue
                }
            }
            val newScope = if (isOwnedFqnAxis) {
                if (!Forge1201NameResolution.canUseFqnRoot(file, unit, "com", needExprPosition = true, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex)) {
                    refusals += RuleRefusal(RULE_JOML_MATH, file, line,
                        "Package root 'com' is shadowed; refusing com.mojang.math.Axis.$axis.$mName rewrite")
                    continue
                }
                FieldAccessExpr(Forge1201NameResolution.parseExprNode("com.mojang.math.Vector3f"), axis)
            } else {
                val vecPlan = Forge1201NameResolution.planTargetType(
                    file, unit, "com.mojang.math.Vector3f", needExprPosition = true,
                    srcSimpleBeingReplaced = null, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
                when (vecPlan.mode) {
                    Forge1201NameResolution.TargetRefMode.REFUSE -> {
                        refusals += RuleRefusal(RULE_JOML_MATH, file, line, vecPlan.reason ?: "Vector3f is shadowed")
                        continue
                    }
                    Forge1201NameResolution.TargetRefMode.USE_FQN -> {
                        FieldAccessExpr(Forge1201NameResolution.parseExprNode("com.mojang.math.Vector3f"), axis)
                    }
                    Forge1201NameResolution.TargetRefMode.USE_SIMPLE -> {
                        rewroteAxis = true
                        FieldAccessExpr(NameExpr("Vector3f"), axis)
                    }
                }
            }
            call.setScope(newScope)
            changes += Change(file, line,
                "Map com.mojang.math.Axis.$axis.$mName -> $newScope.$mName",
                "$ownerText.$axis.$mName", "$newScope.$mName", Confidence.HIGH, RULE_JOML_MATH)
            changed = true
        }
        if (rewroteAxis && unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == "com.mojang.math.Vector3f" }) {
            unit.addImport("com.mojang.math.Vector3f")
        }

        // Remove com.mojang.math.Axis import if no proven-MC references remain and no ambiguities exist
        if (hasAxisImport && axisAnalysis != null && !axisAnalysis.hasAmbiguity) {
            val stillUsedByMc = axisAnalysis.mcNameRefs.any { it.findAncestor(CompilationUnit::class.java).orElse(null) === unit } ||
                axisAnalysis.mcTypeRefs.any { it.findAncestor(CompilationUnit::class.java).orElse(null) === unit }
            if (!stillUsedByMc) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == axisFqn }.forEach { it.remove() }
                changed = true
            }
        }

        // Rewrite JOML quaternion factories on `(new Quaternionf()).rotation*` (with or without parens):
        //   rotationX/Y/Z(a) -> Vector3f.XP/YP/ZP.rotation(a)
        //   rotationAxis(a, v) -> modporter$rotationAxis(a, v)
        //   rotationXYZ(x, y, z) -> new Quaternion(x, y, z, false)
        //   rotationYXZ(y, x, z) -> Quaternion.fromYXZ(y, x, z)
        val primaryClass = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull()
        val hasQuatRename = "org.joml.Quaternionf" in activeTypeRenames
        val hasVec3fRename = "org.joml.Vector3f" in activeTypeRenames
        val hasMat4Rename = "org.joml.Matrix4f" in activeTypeRenames
        var needsVec3fImport = false
        var needsRotationAxisHelper = false
        var needsNormalizeHelper = false
        var needsMat4ElemHelper = false

        fun unwrapParens(expr: com.github.javaparser.ast.expr.Expression): com.github.javaparser.ast.expr.Expression {
            var cur = expr
            while (cur is EnclosedExpr) cur = cur.inner
            return cur
        }

        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            val mName = call.nameAsString
            if (mName !in setOf("rotationX", "rotationY", "rotationZ", "rotationAxis", "rotationXYZ", "rotationYXZ")) continue
            val rawScope = call.scope.orElse(null) ?: continue
            val creation = unwrapParens(rawScope) as? ObjectCreationExpr ?: continue
            if (creation.arguments.isNotEmpty()) continue
            val rawType = creation.type.toString()
            val isOwnedQuat = ((rawType == "Quaternionf" || rawType == "Quaternion") && hasQuatRename &&
                (rawType != "Quaternionf" || Forge1201NameResolution.findLexicalTypeShadow(creation, "Quaternionf") == null)) ||
                rawType == "org.joml.Quaternionf" || rawType == "com.mojang.math.Quaternion"
            if (!isOwnedQuat) continue
            val isFqn = rawType.startsWith("org.joml.") || rawType.startsWith("com.mojang.")
            val line = call.begin.map { it.line }.orElse(1)
            when (mName) {
                "rotationX", "rotationY", "rotationZ" -> if (call.arguments.size == 1) {
                    val axisField = when (mName) {
                        "rotationX" -> "XP"
                        "rotationY" -> "YP"
                        else -> "ZP"
                    }
                    val v3Scope: com.github.javaparser.ast.expr.Expression = if (isFqn) {
                        FieldAccessExpr(NameExpr("com.mojang.math.Vector3f"), axisField)
                    } else {
                        needsVec3fImport = true
                        FieldAccessExpr(NameExpr("Vector3f"), axisField)
                    }
                    call.replace(MethodCallExpr(v3Scope, "rotation", NodeList(call.getArgument(0).clone())))
                    changes += Change(file, line,
                        "Lower new Quaternionf().$mName(a) -> Vector3f.$axisField.rotation(a)",
                        "new Quaternionf().$mName", "Vector3f.$axisField.rotation", Confidence.HIGH, RULE_JOML_MATH)
                    changed = true
                }
                "rotationAxis" -> if (call.arguments.size == 2 && primaryClass != null) {
                    call.replace(MethodCallExpr(null, "modporter\$rotationAxis", NodeList(call.getArgument(0).clone(), call.getArgument(1).clone())))
                    needsRotationAxisHelper = true
                    changes += Change(file, line,
                        "Lower new Quaternionf().rotationAxis(a, v) -> modporter\$rotationAxis(a, v)",
                        "new Quaternionf().rotationAxis", "modporter\$rotationAxis", Confidence.HIGH, RULE_JOML_MATH)
                    changed = true
                }
                "rotationXYZ" -> if (call.arguments.size == 3) {
                    val targetType = if (isFqn) ClassOrInterfaceType(null, "com.mojang.math.Quaternion") else ClassOrInterfaceType(null, "Quaternion")
                    call.replace(ObjectCreationExpr(
                        null, targetType,
                        NodeList(call.getArgument(0).clone(), call.getArgument(1).clone(), call.getArgument(2).clone(), BooleanLiteralExpr(false)),
                    ))
                    changes += Change(file, line,
                        "Lower new Quaternionf().rotationXYZ(x, y, z) -> new Quaternion(x, y, z, false)",
                        "new Quaternionf().rotationXYZ", "new Quaternion(..., false)", Confidence.HIGH, RULE_JOML_MATH)
                    changed = true
                }
                "rotationYXZ" -> if (call.arguments.size == 3) {
                    val qOwner = if (isFqn) NameExpr("com.mojang.math.Quaternion") else NameExpr("Quaternion")
                    call.replace(MethodCallExpr(
                        qOwner, "fromYXZ",
                        NodeList(call.getArgument(0).clone(), call.getArgument(1).clone(), call.getArgument(2).clone()),
                    ))
                    changes += Change(file, line,
                        "Lower new Quaternionf().rotationYXZ(y, x, z) -> Quaternion.fromYXZ(y, x, z)",
                        "new Quaternionf().rotationYXZ", "Quaternion.fromYXZ", Confidence.HIGH, RULE_JOML_MATH)
                    changed = true
                }
            }
        }

        // Value-used JOML Vector3f.normalize() returns `this`, whereas 1.19.2 com.mojang.math.Vector3f.normalize() returns boolean.
        if (hasVec3fRename && primaryClass != null) {
            val vecVars = buildSet {
                for (p in unit.findAll(Parameter::class.java)) {
                    val t = p.typeAsString.substringAfterLast('.')
                    if (t == "Vector3f") add(p.nameAsString)
                }
                for (v in unit.findAll(VariableDeclarator::class.java)) {
                    val t = v.typeAsString.substringAfterLast('.')
                    if (t == "Vector3f") add(v.nameAsString)
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "normalize" || call.arguments.isNotEmpty()) continue
                if (call.parentNode.orElse(null) is ExpressionStmt) continue
                val rawScope = call.scope.orElse(null) ?: continue
                val innerScope = unwrapParens(rawScope)
                val isVec3f = (innerScope is ObjectCreationExpr && innerScope.type.nameAsString in setOf("Vector3f", "Vector3f")) ||
                    (innerScope is NameExpr && innerScope.nameAsString in vecVars) ||
                    runCatching {
                        val t = innerScope.calculateResolvedType()
                        t.isReferenceType && t.asReferenceType().qualifiedName in setOf("org.joml.Vector3f", "com.mojang.math.Vector3f")
                    }.getOrDefault(false)
                if (!isVec3f) continue
                call.replace(MethodCallExpr(null, "modporter\$normalizeVec3f", NodeList(innerScope.clone())))
                needsNormalizeHelper = true
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Lower value-used Vector3f.normalize() -> modporter\$normalizeVec3f(v)",
                    "normalize()", "modporter\$normalizeVec3f", Confidence.HIGH, RULE_JOML_MATH)
                changed = true
            }
        }

        // JOML Matrix4f.m<col><row>() -> Mojang 1.19.2 Matrix4f.store(FloatBuffer).get(col * 4 + row) (zero AT/reflection)
        if (hasMat4Rename && primaryClass != null) {
            val matVars = buildSet {
                for (p in unit.findAll(Parameter::class.java)) {
                    val t = p.typeAsString.substringAfterLast('.')
                    if (t == "Matrix4f") add(p.nameAsString)
                }
                for (v in unit.findAll(VariableDeclarator::class.java)) {
                    val t = v.typeAsString.substringAfterLast('.')
                    if (t == "Matrix4f") add(v.nameAsString)
                }
            }
            val elemRe = Regex("""^m([0-3])([0-3])$""")
            for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                if (call.arguments.isNotEmpty()) continue
                val m = elemRe.matchEntire(call.nameAsString) ?: continue
                val rawScope = call.scope.orElse(null) ?: continue
                val isMat4 = (rawScope is NameExpr && rawScope.nameAsString in matVars) ||
                    runCatching {
                        val t = rawScope.calculateResolvedType()
                        t.isReferenceType && t.asReferenceType().qualifiedName in setOf("org.joml.Matrix4f", "com.mojang.math.Matrix4f")
                    }.getOrDefault(false)
                if (!isMat4) continue
                val col = m.groupValues[1]
                val row = m.groupValues[2]
                call.replace(MethodCallExpr(
                    null, "modporter\$mat4Elem",
                    NodeList(rawScope.clone(), IntegerLiteralExpr(col), IntegerLiteralExpr(row)),
                ))
                needsMat4ElemHelper = true
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Lower JOML Matrix4f.${call.nameAsString}() -> modporter\$mat4Elem(m, $col, $row)",
                    "${call.nameAsString}()", "modporter\$mat4Elem", Confidence.HIGH, RULE_JOML_MATH)
                changed = true
            }
        }

        if (needsVec3fImport && unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == "com.mojang.math.Vector3f" }) {
            unit.addImport("com.mojang.math.Vector3f")
        }
        if (needsRotationAxisHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == "modporter\$rotationAxis" }) {
            primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(
                """private static com.mojang.math.Quaternion modporter${'$'}rotationAxis(float angle, com.mojang.math.Vector3f axis) { com.mojang.math.Vector3f unit = axis.copy(); unit.normalize(); return new com.mojang.math.Quaternion(unit, angle, false); }"""
            ))
        }
        if (needsNormalizeHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == "modporter\$normalizeVec3f" }) {
            primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(
                """private static com.mojang.math.Vector3f modporter${'$'}normalizeVec3f(com.mojang.math.Vector3f v) { v.normalize(); return v; }"""
            ))
        }
        if (needsMat4ElemHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == "modporter\$mat4Elem" }) {
            primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(
                """private static float modporter${'$'}mat4Elem(com.mojang.math.Matrix4f m, int col, int row) { java.nio.FloatBuffer buf = java.nio.FloatBuffer.allocate(16); m.store(buf); return buf.get(col * 4 + row); }"""
            ))
        }

        // Rewrite `new Quaternion(x, y, z, w)` -> already same constructor in 1.19.2; `mulPose` uses same name

        // Guarded TransientCraftingContainer -> CraftingContainer (1.19.2 lacks 4-arg ctor & getItems())
        val transientFqn = "net.minecraft.world.inventory.TransientCraftingContainer"
        val craftingFqn = "net.minecraft.world.inventory.CraftingContainer"
        val transientImport = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == transientFqn }
        val hasTransientFqnUse = unit.findAll(ClassOrInterfaceType::class.java).any { it.toString() == transientFqn } ||
            unit.findAll(NameExpr::class.java).any { it.toString() == transientFqn }
        if (transientImport != null || hasTransientFqnUse) {
            val line = transientImport?.begin?.map { it.line }?.orElse(1) ?: 1
            val srcPresent = srcIdx == null || srcIdx.hasSourceOrBinary(transientFqn)
            val dstPresent = dstIdx == null || dstIdx.hasSourceOrBinary(craftingFqn)
            if (srcPresent && !dstPresent) {
                refusals += RuleRefusal(RULE_CLASS_RENAME, file, line,
                    "Target type $craftingFqn missing from Forge 1.19.2 SDK")
            } else if (srcPresent) {
                val tcAnalysis = Forge1201NameResolution.analyzeSourceReferences(
                    file = file, unit = unit, srcFqn = transientFqn,
                    hasExplicitImport = transientImport != null, hasWildcardImport = false,
                    sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
                if (tcAnalysis.topLevelClash) {
                    refusals += RuleRefusal(RULE_CLASS_RENAME, file, line,
                        "TransientCraftingContainer is shadowed by a top-level project declaration")
                } else if (tcAnalysis.hasAmbiguity) {
                    val (ambNode, ambReason) = tcAnalysis.ambiguousNodes.first()
                    refusals += RuleRefusal(RULE_CLASS_RENAME, file, ambNode.begin.map { it.line }.orElse(line), ambReason)
                } else if (!tcAnalysis.hasMcRefs && !hasTransientFqnUse && transientImport != null &&
                    (tcAnalysis.hasUserRefs || Forge1201NameResolution.hasAnyUnitTypeOrTypeParamDecl(unit, "TransientCraftingContainer"))
                ) {
                    transientImport.remove()
                    changes += Change(file, line,
                        "Remove unused 1.20.1 SDK import $transientFqn (all references bind to project declarations)",
                        transientFqn, "(removed)", Confidence.HIGH, RULE_CLASS_RENAME)
                    changed = true
                } else {
                    val tcMcTypes = tcAnalysis.mcTypeSet
                    val tcMcNames = tcAnalysis.mcNameSet
                    val craftPlan = Forge1201NameResolution.planTargetType(
                        file, unit, craftingFqn,
                        needExprPosition = tcAnalysis.mcNameRefs.isNotEmpty(),
                        srcSimpleBeingReplaced = "TransientCraftingContainer",
                        sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                        srcFqnBeingReplaced = transientFqn,
                    )
                    val subclasses = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { cls ->
                        cls.extendedTypes.any { ext ->
                            ext in tcMcTypes || ext.toString() == transientFqn
                        }
                    }
                    val hasFourArgNew = unit.findAll(ObjectCreationExpr::class.java).any { oce ->
                        (oce.type in tcMcTypes || oce.type.toString() == transientFqn) &&
                            oce.arguments.size == 4
                    }
                    val hasFourArgSuper = subclasses.any { cls ->
                        cls.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).any { stmt ->
                            !stmt.isThis && stmt.arguments.size == 4
                        }
                    }
                    val hasGetItemsCall = unit.findAll(MethodCallExpr::class.java).any { mc ->
                        if (mc.nameAsString != "getItems" || mc.arguments.isNotEmpty()) return@any false
                        val scope = mc.scope.orElse(null)
                        if (scope == null) {
                            val enc = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                            enc != null && enc in subclasses
                        } else if (scope is com.github.javaparser.ast.expr.ThisExpr || scope is com.github.javaparser.ast.expr.SuperExpr) {
                            val enc = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                            enc != null && enc in subclasses
                        } else {
                            val resolved = runCatching {
                                val t = scope.calculateResolvedType()
                                if (t.isReferenceType) t.asReferenceType().qualifiedName else null
                            }.getOrNull()
                            resolved == transientFqn
                        }
                    }
                    when {
                        craftPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE -> refusals += RuleRefusal(RULE_CLASS_RENAME, file, line,
                            craftPlan.reason ?: "CraftingContainer is shadowed")
                        hasFourArgNew || hasFourArgSuper -> refusals += RuleRefusal(RULE_CLASS_RENAME, file, line,
                            "TransientCraftingContainer 4-arg constructor has no equivalent on Forge 1.19.2 CraftingContainer")
                        hasGetItemsCall -> refusals += RuleRefusal(RULE_CLASS_RENAME, file, line,
                            "TransientCraftingContainer.getItems() does not exist on Forge 1.19.2 CraftingContainer")
                        else -> {
                            val dstText = craftPlan.refText
                            if (transientImport != null) {
                                if (craftPlan.mode == Forge1201NameResolution.TargetRefMode.USE_FQN) {
                                    transientImport.remove()
                                } else if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == craftingFqn }) {
                                    transientImport.setName(craftingFqn)
                                } else {
                                    transientImport.remove()
                                }
                                changes += Change(file, line,
                                    "Rewrite $transientFqn -> $dstText",
                                    transientFqn, dstText, Confidence.HIGH, RULE_CLASS_RENAME)
                                changed = true
                            }
                            for (t in unit.findAll(ClassOrInterfaceType::class.java).toList()) {
                                if (t in tcMcTypes) {
                                    Forge1201NameResolution.applyTypeTarget(t, dstText)
                                    changes += Change(file, t.begin.map { it.line }.orElse(1),
                                        "Rename type TransientCraftingContainer -> $dstText",
                                        "TransientCraftingContainer", dstText, Confidence.HIGH, RULE_CLASS_RENAME)
                                    changed = true
                                } else if (t.toString() == transientFqn) {
                                    Forge1201NameResolution.applyTypeTarget(t, craftingFqn)
                                    changes += Change(file, t.begin.map { it.line }.orElse(1),
                                        "Rename type $transientFqn -> $craftingFqn",
                                        transientFqn, craftingFqn, Confidence.HIGH, RULE_CLASS_RENAME)
                                    changed = true
                                }
                            }
                            for (ne in unit.findAll(NameExpr::class.java).toList()) {
                                if (ne in tcMcNames) {
                                    Forge1201NameResolution.replaceNameExprWithTypeRef(ne, dstText)
                                    changes += Change(file, ne.begin.map { it.line }.orElse(1),
                                        "Rename qualifier TransientCraftingContainer -> $dstText",
                                        "TransientCraftingContainer", dstText, Confidence.HIGH, RULE_CLASS_RENAME)
                                    changed = true
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!changed) return RewriteOutcome(refusals = refusals)
        return RewriteOutcome(updatedSource = unit.toString(), changes = changes, refusals = refusals)
    }

    private fun rewriteJomlPreImportMutation(
        file: Path,
        unit: CompilationUnit,
        activeTypeRenames: Map<String, String>,
        mcTypeSets: Map<String, Set<ClassOrInterfaceType>>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val primaryClass = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull()
        val hasJomlWildcard = unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "org.joml" }
        val hasVec3fRename = "org.joml.Vector3f" in activeTypeRenames || hasJomlWildcard
        val hasVec4fRename = "org.joml.Vector4f" in activeTypeRenames || hasJomlWildcard
        val hasMat3Rename = "org.joml.Matrix3f" in activeTypeRenames || hasJomlWildcard
        val hasMat4Rename = "org.joml.Matrix4f" in activeTypeRenames || hasJomlWildcard
        val hasQuatRename = "org.joml.Quaternionf" in activeTypeRenames || hasJomlWildcard
        val hasAnyJoml = hasVec3fRename || hasVec4fRename || hasMat3Rename || hasMat4Rename || hasQuatRename
        if (!hasAnyJoml && unit.findAll(ObjectCreationExpr::class.java).none { it.type.toString().startsWith("org.joml.") } &&
            unit.findAll(MethodCallExpr::class.java).none { it.nameAsString == "transform" || it.nameAsString == "rotationZYX" }
        ) {
            return false
        }

        val vec3Types = setOf("org.joml.Vector3f", "org.joml.Vector3fc", "com.mojang.math.Vector3f")
        val vec4Types = setOf("org.joml.Vector4f", "org.joml.Vector4fc", "com.mojang.math.Vector4f")
        val mat3Types = setOf("org.joml.Matrix3f", "org.joml.Matrix3fc", "com.mojang.math.Matrix3f")
        val mat4Types = setOf("org.joml.Matrix4f", "org.joml.Matrix4fc", "com.mojang.math.Matrix4f")

        fun isOwnedJomlTypeNode(t: com.github.javaparser.ast.type.Type, simpleName: String): Boolean {
            if (t !is ClassOrInterfaceType) return false
            if (t.scope.isPresent) return false
            if (t.nameAsString != simpleName) return false
            val allowed = mcTypeSets[simpleName] ?: return true
            return t in allowed
        }

        fun declaredVarsOf(simpleNames: Set<String>): Set<String> = buildSet {
            for (p in unit.findAll(Parameter::class.java)) {
                val s = p.typeAsString.substringAfterLast('.')
                if (s in simpleNames && (p.type.toString().startsWith("org.joml.") || isOwnedJomlTypeNode(p.type, s))) {
                    add(p.nameAsString)
                }
            }
            for (v in unit.findAll(VariableDeclarator::class.java)) {
                val s = v.typeAsString.substringAfterLast('.')
                if (s in simpleNames && (v.type.toString().startsWith("org.joml.") || isOwnedJomlTypeNode(v.type, s))) {
                    add(v.nameAsString)
                }
            }
        }
        val vec3Vars = if (hasVec3fRename) declaredVarsOf(setOf("Vector3f", "Vector3fc")) else emptySet()
        val vec4Vars = if (hasVec4fRename) declaredVarsOf(setOf("Vector4f", "Vector4fc")) else emptySet()
        val mat3Vars = if (hasMat3Rename) declaredVarsOf(setOf("Matrix3f", "Matrix3fc")) else emptySet()
        val mat4Vars = if (hasMat4Rename) declaredVarsOf(setOf("Matrix4f", "Matrix4fc")) else emptySet()

        fun resolvedFqn(expr: com.github.javaparser.ast.expr.Expression): String? = runCatching {
            val t = expr.calculateResolvedType()
            if (t.isReferenceType) t.asReferenceType().qualifiedName else null
        }.getOrNull()

        fun unwrapParens(expr: com.github.javaparser.ast.expr.Expression): com.github.javaparser.ast.expr.Expression {
            var cur = expr
            while (cur is EnclosedExpr) cur = cur.inner
            return cur
        }

        fun needsParensForMember(expr: com.github.javaparser.ast.expr.Expression): Boolean =
            expr !is NameExpr && expr !is FieldAccessExpr && expr !is MethodCallExpr &&
                expr !is com.github.javaparser.ast.expr.ArrayAccessExpr && expr !is com.github.javaparser.ast.expr.ThisExpr &&
                expr !is EnclosedExpr && expr !is ObjectCreationExpr

        fun isVec3Expr(expr: com.github.javaparser.ast.expr.Expression): Boolean {
            val e = unwrapParens(expr)
            if (e is ObjectCreationExpr && ((e.type.nameAsString == "Vector3f" && hasVec3fRename && isOwnedJomlTypeNode(e.type, "Vector3f")) || e.type.toString() == "org.joml.Vector3f")) {
                return true
            }
            if (e is NameExpr && e.nameAsString in vec3Vars) return true
            if (e is FieldAccessExpr && e.scope is com.github.javaparser.ast.expr.ThisExpr && e.nameAsString in vec3Vars) return true
            val fqn = resolvedFqn(e)
            return fqn != null && fqn in vec3Types
        }

        fun isVec4Expr(expr: com.github.javaparser.ast.expr.Expression): Boolean {
            val e = unwrapParens(expr)
            if (e is ObjectCreationExpr && ((e.type.nameAsString == "Vector4f" && hasVec4fRename && isOwnedJomlTypeNode(e.type, "Vector4f")) || e.type.toString() == "org.joml.Vector4f")) {
                return true
            }
            if (e is NameExpr && e.nameAsString in vec4Vars) return true
            if (e is FieldAccessExpr && e.scope is com.github.javaparser.ast.expr.ThisExpr && e.nameAsString in vec4Vars) return true
            val fqn = resolvedFqn(e)
            return fqn != null && fqn in vec4Types
        }

        fun isMat3Expr(expr: com.github.javaparser.ast.expr.Expression): Boolean {
            val e = unwrapParens(expr)
            if (e is NameExpr && e.nameAsString in mat3Vars) return true
            val fqn = resolvedFqn(e)
            return fqn != null && fqn in mat3Types
        }

        fun isMat4Expr(expr: com.github.javaparser.ast.expr.Expression): Boolean {
            val e = unwrapParens(expr)
            if (e is NameExpr && e.nameAsString in mat4Vars) return true
            val fqn = resolvedFqn(e)
            return fqn != null && fqn in mat4Types
        }

        var changed = false
        var needsRotationZyxHelper = false
        var needsVec4fHelper = false
        var needsTransformVec3Helper = false
        var needsTransformVec4Helper = false

        // Pre-classify matrix.transform(vec) calls while original AST types are intact
        val transformTargets = mutableListOf<Pair<MethodCallExpr, Boolean>>() // (call, isMat3)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "transform" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null) ?: continue
            val arg = call.getArgument(0)
            if (isMat3Expr(scope) && isVec3Expr(arg)) {
                transformTargets += call to true
            } else if (isMat4Expr(scope) && isVec4Expr(arg)) {
                transformTargets += call to false
            }
        }

        // 1. (new Quaternionf()).rotationZYX(z, y, x) -> modporter$rotationZYX(z, y, x)
        if (primaryClass != null) {
            for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "rotationZYX" || call.arguments.size != 3) continue
                val rawScope = call.scope.orElse(null) ?: continue
                val creation = unwrapParens(rawScope) as? ObjectCreationExpr ?: continue
                if (creation.arguments.isNotEmpty()) continue
                val rawType = creation.type.toString()
                val isOwnedQuat = ((rawType == "Quaternionf" || rawType == "Quaternion") && hasQuatRename &&
                    (rawType != "Quaternionf" || isOwnedJomlTypeNode(creation.type, "Quaternionf"))) ||
                    rawType == "org.joml.Quaternionf" || rawType == "com.mojang.math.Quaternion"
                if (!isOwnedQuat) continue
                val line = call.begin.map { it.line }.orElse(1)
                call.replace(MethodCallExpr(null, "modporter\$rotationZYX", NodeList(
                    call.getArgument(0).clone(), call.getArgument(1).clone(), call.getArgument(2).clone()
                )))
                needsRotationZyxHelper = true
                changes += Change(file, line,
                    "Lower new Quaternionf().rotationZYX(z, y, x) -> modporter\$rotationZYX(z, y, x)",
                    "new Quaternionf().rotationZYX", "modporter\$rotationZYX", Confidence.HIGH, RULE_JOML_MATH)
                changed = true
            }
        }

        // 2. new Vector3f(v) copy constructor -> v.copy()
        for (oce in unit.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.arguments.size != 1) continue
            val rawType = oce.type.toString()
            val isOwnedVec3 = (rawType == "Vector3f" && hasVec3fRename && isOwnedJomlTypeNode(oce.type, "Vector3f")) || rawType == "org.joml.Vector3f"
            if (!isOwnedVec3) continue
            val arg = oce.getArgument(0)
            if (!isVec3Expr(arg)) continue
            val line = oce.begin.map { it.line }.orElse(1)
            val recv = if (needsParensForMember(arg)) EnclosedExpr(arg.clone()) else arg.clone()
            oce.replace(MethodCallExpr(recv, "copy"))
            changes += Change(file, line,
                "Lower new Vector3f(v) -> v.copy()",
                "new Vector3f(v)", "v.copy()", Confidence.HIGH, RULE_JOML_MATH)
            changed = true
        }

        // 3. new Vector4f(vec3f, w) -> modporter$vec4f(vec3f, w)
        if (primaryClass != null) {
            for (oce in unit.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.arguments.size != 2) continue
                val rawType = oce.type.toString()
                val isOwnedVec4 = (rawType == "Vector4f" && hasVec4fRename && isOwnedJomlTypeNode(oce.type, "Vector4f")) || rawType == "org.joml.Vector4f"
                if (!isOwnedVec4) continue
                val arg0 = oce.getArgument(0)
                if (!isVec3Expr(arg0)) continue
                val line = oce.begin.map { it.line }.orElse(1)
                oce.replace(MethodCallExpr(null, "modporter\$vec4f", NodeList(arg0.clone(), oce.getArgument(1).clone())))
                needsVec4fHelper = true
                changes += Change(file, line,
                    "Lower new Vector4f(v3, w) -> modporter\$vec4f(v3, w)",
                    "new Vector4f(v3, w)", "modporter\$vec4f", Confidence.HIGH, RULE_JOML_MATH)
                changed = true
            }
        }

        // 4. Vector4f public field reads v.x/y/z/w -> v.x()/y()/z()/w(); refuse writes
        if (hasVec4fRename) {
            val vec4Fields = setOf("x", "y", "z", "w")
            for (fa in unit.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString !in vec4Fields) continue
                if (!isVec4Expr(fa.scope)) continue
                val line = fa.begin.map { it.line }.orElse(1)
                val parent = fa.parentNode.orElse(null)
                val isWrite = (parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa) ||
                    (parent is com.github.javaparser.ast.expr.UnaryExpr && parent.operator in setOf(
                        com.github.javaparser.ast.expr.UnaryExpr.Operator.POSTFIX_INCREMENT,
                        com.github.javaparser.ast.expr.UnaryExpr.Operator.POSTFIX_DECREMENT,
                        com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_INCREMENT,
                        com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_DECREMENT,
                    ))
                if (isWrite) {
                    refusals += RuleRefusal(RULE_JOML_MATH, file, line,
                        "Vector4f.${fa.nameAsString} write target cannot be lowered to getter ${fa.nameAsString}()")
                    continue
                }
                val recv = if (needsParensForMember(fa.scope)) EnclosedExpr(fa.scope.clone()) else fa.scope.clone()
                fa.replace(MethodCallExpr(recv, fa.nameAsString))
                changes += Change(file, line,
                    "Lower Vector4f.${fa.nameAsString} field read -> ${fa.nameAsString}()",
                    "Vector4f.${fa.nameAsString}", "${fa.nameAsString}()", Confidence.HIGH, RULE_JOML_MATH)
                changed = true
            }
        }

        // 5. matrix3f.transform(vec3f) & matrix4f.transform(vec4f) -> modporter$transformVec3f/4f
        if (primaryClass != null) {
            for ((call, isMat3) in transformTargets) {
                if (!call.parentNode.isPresent) continue
                val scope = call.scope.orElse(null) ?: continue
                val arg = call.getArgument(0)
                val line = call.begin.map { it.line }.orElse(1)
                val helper = if (isMat3) "modporter\$transformVec3f" else "modporter\$transformVec4f"
                call.replace(MethodCallExpr(null, helper, NodeList(scope.clone(), arg.clone())))
                if (isMat3) needsTransformVec3Helper = true else needsTransformVec4Helper = true
                changes += Change(file, line,
                    "Lower Matrix${if (isMat3) "3" else "4"}f.transform(v) -> $helper(m, v)",
                    "transform(v)", helper, Confidence.HIGH, RULE_JOML_MATH)
                changed = true
            }
        }

        if (needsRotationZyxHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == "modporter\$rotationZYX" }) {
            primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(
                """private static com.mojang.math.Quaternion modporter${'$'}rotationZYX(float z, float y, float x) { com.mojang.math.Quaternion q = com.mojang.math.Vector3f.ZP.rotation(z); q.mul(com.mojang.math.Vector3f.YP.rotation(y)); q.mul(com.mojang.math.Vector3f.XP.rotation(x)); return q; }"""
            ))
        }
        if (needsVec4fHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == "modporter\$vec4f" }) {
            primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(
                """private static com.mojang.math.Vector4f modporter${'$'}vec4f(com.mojang.math.Vector3f v, float w) { return new com.mojang.math.Vector4f(v.x(), v.y(), v.z(), w); }"""
            ))
        }
        if (needsTransformVec3Helper && primaryClass != null && primaryClass.methods.none { it.nameAsString == "modporter\$transformVec3f" }) {
            primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(
                """private static com.mojang.math.Vector3f modporter${'$'}transformVec3f(com.mojang.math.Matrix3f m, com.mojang.math.Vector3f v) { v.transform(m); return v; }"""
            ))
        }
        if (needsTransformVec4Helper && primaryClass != null && primaryClass.methods.none { it.nameAsString == "modporter\$transformVec4f" }) {
            primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(
                """private static com.mojang.math.Vector4f modporter${'$'}transformVec4f(com.mojang.math.Matrix4f m, com.mojang.math.Vector4f v) { v.transform(m); return v; }"""
            ))
        }
        return changed
    }
}

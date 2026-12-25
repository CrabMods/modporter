package com.modporter.rules.forge1122to189

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.ProjectTypeIndex
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.RefusalCategory
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.TargetRefMode
import java.nio.file.Path

/**
 * SDK-verified type, static constant, and member (field/method) rewriters for
 * Forge 1.12.2 -> Forge 1.8.9. Every rewrite verifies ownership via JavaSymbolSolver
 * and the paired 1.12.2 / 1.8.9 bytecode indices, leaving unrelated user symbols untouched.
 */
internal object Forge1122TypeAndMemberRewriters {
    const val RULE_CLASS_RENAME = "forge1122-189.type.class-rename"
    const val RULE_FIELD_RENAME = "forge1122-189.member.field-rename"
    const val RULE_METHOD_RENAME = "forge1122-189.member.method-rename"
    const val RULE_BIOME_CONSTANT = "forge1122-189.constant.biome"
    const val RULE_SOUND_TYPE_CONSTANT = "forge1122-189.constant.sound-type"
    const val RULE_MOB_EFFECT_CONSTANT = "forge1122-189.constant.mob-effect"
    const val RULE_ENCHANTMENT_CONSTANT = "forge1122-189.constant.enchantment"

    val REGISTERED_RULE_IDS = setOf(
        RULE_CLASS_RENAME,
        RULE_FIELD_RENAME,
        RULE_METHOD_RENAME,
        RULE_BIOME_CONSTANT,
        RULE_SOUND_TYPE_CONSTANT,
        RULE_MOB_EFFECT_CONSTANT,
        RULE_ENCHANTMENT_CONSTANT,
    )

    data class ConstantSpec(
        val ruleId: String,
        val sourceOwner: String,
        val targetOwner: String,
        val mapping: Map<String, String>,
    )

    private val CONSTANT_SPECS = listOf(
        ConstantSpec(
            RULE_BIOME_CONSTANT,
            "net.minecraft.init.Biomes",
            "net.minecraft.world.biome.BiomeGenBase",
            Forge1122BackportMappings.BIOME_CONSTANTS,
        ),
        ConstantSpec(
            RULE_SOUND_TYPE_CONSTANT,
            "net.minecraft.block.SoundType",
            "net.minecraft.block.Block",
            Forge1122BackportMappings.SOUND_TYPE_CONSTANTS,
        ),
        ConstantSpec(
            RULE_MOB_EFFECT_CONSTANT,
            "net.minecraft.init.MobEffects",
            "net.minecraft.potion.Potion",
            Forge1122BackportMappings.MOB_EFFECT_CONSTANTS,
        ),
        ConstantSpec(
            RULE_ENCHANTMENT_CONSTANT,
            "net.minecraft.init.Enchantments",
            "net.minecraft.enchantment.Enchantment",
            Forge1122BackportMappings.ENCHANTMENT_CONSTANTS,
        ),
    )

    data class Output(
        val modified: Boolean,
        val changes: List<Change>,
        val refusals: List<RuleRefusal>,
    )

    fun rewrite(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        projectIndex: ProjectTypeIndex?,
    ): Output {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        var modified = false

        // 1. Static constant owners (Biomes, SoundType, MobEffects, Enchantments)
        if (rewriteStaticConstants(relFile, cu, sdkContext, projectIndex, changes, refusals)) {
            modified = true
        }

        // 2. SDK-verified field & method renames (must run while source 1.12.2 types still resolve!)
        if (rewriteMembers(relFile, cu, sdkContext, changes)) {
            modified = true
        }

        // 3. Strictly injective class renames (imports, type references, qualified names)
        if (rewriteClassRenames(relFile, cu, sdkContext, projectIndex, changes, refusals)) {
            modified = true
        }

        return Output(modified, changes, refusals)
    }

    private fun rewriteStaticConstants(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        projectIndex: ProjectTypeIndex?,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val targetIndex = sdkContext.targetIndex ?: return false
        var modified = false
        val replacedSourceOwners = hashSetOf<String>()

        for (spec in CONSTANT_SPECS) {
            val sourceSimple = spec.sourceOwner.substringAfterLast('.')
            val importsOwner = cu.imports.any { !it.isStatic && (it.nameAsString == spec.sourceOwner || (it.isAsterisk && spec.sourceOwner.startsWith(it.nameAsString + "."))) }
            val staticImports = cu.imports.filter { it.isStatic && (it.nameAsString == spec.sourceOwner || it.nameAsString.startsWith(spec.sourceOwner + ".")) }

            // Rewrite FieldAccessExpr: Biomes.PLAINS or net.minecraft.init.Biomes.PLAINS
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val scopeStr = fa.scope.toString()
                val matchesScope = scopeStr == spec.sourceOwner ||
                    (scopeStr == sourceSimple && importsOwner && !Forge1122BackportNameResolution.isLocalParameterOrField(fa, sourceSimple))
                if (!matchesScope) continue

                val resolvedOwner = resolveOwnerType(fa.scope)
                if (resolvedOwner != null && resolvedOwner != spec.sourceOwner) continue

                val fieldName = fa.nameAsString
                val line = fa.begin.map { it.line }.orElse(1)
                val mappedField = spec.mapping[fieldName]
                if (mappedField == null) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        spec.ruleId, relFile, line,
                        RefusalCategory.MISSING_TARGET_SDK,
                        "${spec.sourceOwner}.$fieldName has no verified 1.8.9 equivalent on ${spec.targetOwner}",
                    )
                    continue
                }
                if (targetIndex.visibleField(spec.targetOwner, mappedField) == null) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        spec.ruleId, relFile, line,
                        RefusalCategory.MISSING_TARGET_SDK,
                        "Target field ${spec.targetOwner}.$mappedField is absent from the pinned Forge 1.8.9 SDK",
                    )
                    continue
                }
                val plan = Forge1122BackportNameResolution.planTargetTypeRef(cu, fa, spec.targetOwner, projectIndex)
                if (plan.mode == TargetRefMode.REFUSE) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        spec.ruleId, relFile, line,
                        plan.category ?: RefusalCategory.SHADOWED_OWNER,
                        plan.reason ?: "Target owner ${spec.targetOwner} is shadowed",
                    )
                    continue
                }
                val before = fa.toString()
                val replacement = StaticJavaParser.parseExpression<Expression>("${plan.refText}.$mappedField")
                fa.replace(replacement)
                if (plan.mode == TargetRefMode.USE_SIMPLE) {
                    ensureImport(cu, spec.targetOwner)
                }
                replacedSourceOwners += spec.sourceOwner
                changes += Change(
                    relFile, line,
                    "Rewrite ${spec.sourceOwner}.$fieldName -> ${plan.refText}.$mappedField",
                    before, replacement.toString(), Confidence.HIGH, spec.ruleId,
                )
                modified = true
            }

            // Rewrite static-imported bare constants (e.g. `import static net.minecraft.init.Biomes.PLAINS;`)
            if (staticImports.isNotEmpty()) {
                for (nameExpr in cu.findAll(NameExpr::class.java).toList()) {
                    val parent = nameExpr.parentNode.orElse(null)
                    if (parent is FieldAccessExpr && parent.nameAsString == nameExpr.nameAsString) continue
                    val fieldName = nameExpr.nameAsString
                    val matchedStatic = staticImports.any {
                        (it.isAsterisk && it.nameAsString == spec.sourceOwner) ||
                            (!it.isAsterisk && it.nameAsString == "${spec.sourceOwner}.$fieldName")
                    }
                    if (!matchedStatic) continue
                    if (Forge1122BackportNameResolution.isLocalParameterOrField(nameExpr, fieldName)) continue
                    val mappedField = spec.mapping[fieldName] ?: continue
                    if (targetIndex.visibleField(spec.targetOwner, mappedField) == null) continue
                    val plan = Forge1122BackportNameResolution.planTargetTypeRef(cu, nameExpr, spec.targetOwner, projectIndex)
                    if (plan.mode == TargetRefMode.REFUSE) continue
                    val line = nameExpr.begin.map { it.line }.orElse(1)
                    val replacement = StaticJavaParser.parseExpression<Expression>("${plan.refText}.$mappedField")
                    nameExpr.replace(replacement)
                    if (plan.mode == TargetRefMode.USE_SIMPLE) ensureImport(cu, spec.targetOwner)
                    replacedSourceOwners += spec.sourceOwner
                    changes += Change(
                        relFile, line,
                        "Rewrite static-imported ${spec.sourceOwner}.$fieldName -> ${plan.refText}.$mappedField",
                        fieldName, replacement.toString(), Confidence.HIGH, spec.ruleId,
                    )
                    modified = true
                }
            }
        }

        // Remove unused imports of replaced 1.12.2-only constant holder classes (`Biomes`, `MobEffects`, `Enchantments`, `SoundType`)
        for (owner in replacedSourceOwners) {
            val simple = owner.substringAfterLast('.')
            val stillUsed = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple } ||
                cu.findAll(NameExpr::class.java).any { it.nameAsString == simple }
            if (!stillUsed) {
                val toRemove = cu.imports.filter {
                    it.nameAsString == owner || (it.isStatic && it.nameAsString.startsWith("$owner."))
                }
                for (imp in toRemove) {
                    imp.remove()
                    modified = true
                }
            }
        }
        return modified
    }

    private fun rewriteMembers(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        val mappings = sdkContext.mappings
        var modified = false

        // Collect all verified renames BEFORE mutating AST names so chained accesses
        // like `entity.world.spawnEntity(entity)` resolve every link against the 1.12.2 SDK.
        val fieldEdits = mutableListOf<Triple<FieldAccessExpr, String, String>>()
        for (fa in cu.findAll(FieldAccessExpr::class.java)) {
            val fieldName = fa.nameAsString
            val ancestors = resolveSdkAncestors(fa.scope, cu, sourceIndex)
            if (ancestors.isEmpty()) continue
            val renamed = lookupFieldRename(ancestors, fieldName, targetIndex, mappings) ?: continue
            fieldEdits += Triple(fa, ancestors.first(), renamed)
        }

        val callEdits = mutableListOf<Triple<MethodCallExpr, String, String>>()
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            val methodName = call.nameAsString
            val arity = call.arguments.size
            val ancestors = call.scope.map { resolveSdkAncestors(it, cu, sourceIndex) }
                .orElseGet { resolveEnclosingSdkAncestors(cu, call, sourceIndex) }
            if (ancestors.isEmpty()) continue
            val renamed = lookupMethodRename(ancestors, methodName, arity, targetIndex, mappings) ?: continue
            callEdits += Triple(call, ancestors.first(), renamed)
        }

        val declEdits = mutableListOf<Pair<MethodDeclaration, String>>()
        for (decl in cu.findAll(MethodDeclaration::class.java)) {
            val encl = decl.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val ancestors = resolveClassSdkAncestors(cu, encl, sourceIndex)
            if (ancestors.isEmpty()) continue
            val arity = decl.parameters.size
            val methodName = decl.nameAsString
            val renamed = lookupMethodRename(ancestors, methodName, arity, targetIndex, mappings) ?: continue
            declEdits += decl to renamed
        }

        for ((fa, ownerFqn, renamed) in fieldEdits) {
            val line = fa.begin.map { it.line }.orElse(1)
            val before = fa.toString()
            val oldName = fa.nameAsString
            fa.setName(renamed)
            changes += Change(
                relFile, line,
                "Rename 1.12.2 field $ownerFqn#$oldName -> $renamed",
                before, fa.toString(), Confidence.HIGH, RULE_FIELD_RENAME,
            )
            modified = true
        }

        for ((call, ownerFqn, renamed) in callEdits) {
            val line = call.begin.map { it.line }.orElse(1)
            val before = call.toString()
            val oldName = call.nameAsString
            call.setName(renamed)
            changes += Change(
                relFile, line,
                "Rename 1.12.2 method $ownerFqn#$oldName -> $renamed",
                before, call.toString(), Confidence.HIGH, RULE_METHOD_RENAME,
            )
            modified = true
        }

        for ((decl, renamed) in declEdits) {
            val line = decl.begin.map { it.line }.orElse(1)
            val oldName = decl.nameAsString
            decl.setName(renamed)
            changes += Change(
                relFile, line,
                "Rename overridden 1.12.2 method $oldName -> $renamed",
                oldName, renamed, Confidence.HIGH, RULE_METHOD_RENAME,
            )
            modified = true
        }

        return modified
    }

    private fun lookupFieldRename(
        sdkAncestors: List<String>,
        fieldName: String,
        targetIndex: Forge1122BackportSdkIndex,
        mappings: Forge1122BackportMappings,
    ): String? {
        for (anc in sdkAncestors) {
            val targetField = mappings.fieldRenames[anc to fieldName] ?: continue
            val targetOwner = mappings.classRenames[anc] ?: anc
            if (targetIndex.visibleField(targetOwner, targetField) != null) {
                return targetField
            }
        }
        return null
    }

    private fun lookupMethodRename(
        sdkAncestors: List<String>,
        methodName: String,
        arity: Int,
        targetIndex: Forge1122BackportSdkIndex,
        mappings: Forge1122BackportMappings,
    ): String? {
        for (anc in sdkAncestors) {
            val entries = mappings.methodRenames[Triple(anc, methodName, arity)] ?: continue
            val distinctTargets = entries.map { it.toName }.distinct()
            if (distinctTargets.size != 1) continue
            val targetMethod = distinctTargets.single()
            val targetOwner = mappings.classRenames[anc] ?: anc
            if (targetIndex.findMethodByArity(targetOwner, targetMethod, arity).any { it.isVisible }) {
                return targetMethod
            }
        }
        return null
    }

    private fun rewriteClassRenames(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        projectIndex: ProjectTypeIndex?,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val targetIndex = sdkContext.targetIndex ?: return false
        val mappings = sdkContext.mappings
        var modified = false

        // Map simple name -> (source1122Fqn, target189BinaryFqn) for explicitly imported classes in this file
        val activeImports = linkedMapOf<String, Pair<String, String>>()
        val wildcardPackages = cu.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }.toSet()

        // Track imports that map simpleName -> targetFqn where simpleName changes or package moves
        val importRewrites = mutableListOf<Triple<ImportDeclaration, String, String>>()
        for (imp in cu.imports.toList()) {
            if (imp.isAsterisk) continue
            val impName = imp.nameAsString
            if (imp.isStatic) {
                // Static import of a member on a moved class, e.g. `import static net.minecraft.util.math.MathHelper.floor;`
                val ownerPart = impName.substringBeforeLast('.', "")
                val memberPart = impName.substringAfterLast('.')
                val targetOwnerBinary = mappings.targetClassFor(ownerPart) ?: continue
                if (!targetIndex.hasSourceOrBinary(targetOwnerBinary)) continue
                val targetOwnerSource = targetOwnerBinary.replace('$', '.')
                val line = imp.begin.map { it.line }.orElse(1)
                imp.setName("$targetOwnerSource.$memberPart")
                changes += Change(
                    relFile, line,
                    "Relocate static import $impName -> $targetOwnerSource.$memberPart",
                    impName, "$targetOwnerSource.$memberPart", Confidence.HIGH, RULE_CLASS_RENAME,
                )
                modified = true
                continue
            }
            val targetBinary = mappings.targetClassFor(impName) ?: continue
            if (!targetIndex.hasSourceOrBinary(targetBinary)) continue
            val sourceSimple = impName.substringAfterLast('.')
            activeImports[sourceSimple] = impName to targetBinary
            importRewrites += Triple(imp, impName, targetBinary)
        }

        // Also detect wildcard-imported moved classes used in this compilation unit
        for (pkg in wildcardPackages) {
            for ((srcBinary, tgtBinary) in mappings.classRenames) {
                if ('$' in srcBinary) continue
                if (srcBinary.substringBeforeLast('.', "") == pkg && targetIndex.hasSourceOrBinary(tgtBinary)) {
                    val simple = srcBinary.substringAfterLast('.')
                    activeImports.putIfAbsent(simple, srcBinary to tgtBinary)
                }
            }
        }

        // Determine if any import needs FQN fallback due to target simple-name collision
        val simpleNameCollisions = hashSetOf<String>()
        for ((imp, srcFqn, tgtBinary) in importRewrites) {
            val tgtSource = tgtBinary.replace('$', '.')
            val plan = Forge1122BackportNameResolution.planTargetTypeRef(cu, imp, tgtBinary, projectIndex, replacingSourceFqn = srcFqn)
            val line = imp.begin.map { it.line }.orElse(1)
            when (plan.mode) {
                TargetRefMode.USE_SIMPLE -> {
                    val alreadyImported = cu.imports.any {
                        it !== imp && !it.isStatic && !it.isAsterisk && it.nameAsString == tgtSource
                    }
                    if (alreadyImported) imp.remove() else imp.setName(tgtSource)
                    changes += Change(
                        relFile, line,
                        "Relocate import $srcFqn -> $tgtSource",
                        srcFqn, tgtSource, Confidence.HIGH, RULE_CLASS_RENAME,
                    )
                    modified = true
                }
                TargetRefMode.USE_FQN -> {
                    simpleNameCollisions += srcFqn
                    imp.remove()
                    changes += Change(
                        relFile, line,
                        "Qualify colliding target type $srcFqn -> $tgtSource",
                        srcFqn, tgtSource, Confidence.HIGH, RULE_CLASS_RENAME,
                    )
                    modified = true
                }
                TargetRefMode.REFUSE -> {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_CLASS_RENAME, relFile, line,
                        plan.category ?: RefusalCategory.SHADOWED_OWNER,
                        plan.reason ?: "Target type $tgtSource cannot be referenced safely",
                    )
                }
            }
        }

        // Rewrite ClassOrInterfaceType references (both simple and FQN)
        for (typeNode in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            // Only visit the outermost ClassOrInterfaceType (avoid processing scope prefixes separately)
            if (typeNode.parentNode.orElse(null) is ClassOrInterfaceType) continue
            val fullStr = typeNode.nameWithScope
            val directTarget = mappings.targetClassFor(fullStr)
            if (directTarget != null && targetIndex.hasSourceOrBinary(directTarget)) {
                val tgtSource = directTarget.replace('$', '.')
                val line = typeNode.begin.map { it.line }.orElse(1)
                val replacement = StaticJavaParser.parseClassOrInterfaceType(tgtSource)
                typeNode.typeArguments.ifPresent { replacement.setTypeArguments(it) }
                typeNode.replace(replacement)
                changes += Change(
                    relFile, line,
                    "Rename fully-qualified type $fullStr -> $tgtSource",
                    fullStr, tgtSource, Confidence.HIGH, RULE_CLASS_RENAME,
                )
                modified = true
                continue
            }

            // Simple name imported from a moved 1.12.2 class
            if (!typeNode.scope.isPresent) {
                val simple = typeNode.nameAsString
                val entry = activeImports[simple] ?: continue
                val (srcFqn, tgtBinary) = entry
                if (Forge1122BackportNameResolution.hasLexicalTypeShadow(typeNode, simple)) continue
                val tgtSource = tgtBinary.replace('$', '.')
                val tgtSimple = tgtSource.substringAfterLast('.')
                val useFqn = srcFqn in simpleNameCollisions || '$' in tgtBinary ||
                    Forge1122BackportNameResolution.planTargetTypeRef(cu, typeNode, tgtBinary, projectIndex, replacingSourceFqn = srcFqn).mode == TargetRefMode.USE_FQN
                if (!useFqn && tgtSimple == simple) continue
                val newText = if (useFqn) tgtSource else tgtSimple
                val line = typeNode.begin.map { it.line }.orElse(1)
                val replacement = StaticJavaParser.parseClassOrInterfaceType(newText)
                typeNode.typeArguments.ifPresent { replacement.setTypeArguments(it) }
                typeNode.replace(replacement)
                if (!useFqn && simple !in importRewrites.map { it.second.substringAfterLast('.') }) {
                    ensureImport(cu, tgtSource)
                }
                changes += Change(
                    relFile, line,
                    "Rename type reference $simple -> $newText",
                    simple, newText, Confidence.HIGH, RULE_CLASS_RENAME,
                )
                modified = true
            }
        }

        // Rewrite static type qualifiers in expressions (`TextFormatting.RED`, `RayTraceResult.Type.BLOCK`, etc.)
        for (nameExpr in cu.findAll(NameExpr::class.java).toList()) {
            val simple = nameExpr.nameAsString
            val entry = activeImports[simple] ?: continue
            val (srcFqn, tgtBinary) = entry
            val parent = nameExpr.parentNode.orElse(null)
            // Only rewrite when NameExpr is the scope of a FieldAccessExpr or MethodCallExpr (type qualifier)
            val isTypeScope = (parent is FieldAccessExpr && parent.scope === nameExpr) ||
                (parent is MethodCallExpr && parent.scope.orElse(null) === nameExpr)
            if (!isTypeScope) continue
            if (Forge1122BackportNameResolution.isLocalParameterOrField(nameExpr, simple)) continue
            val tgtSource = tgtBinary.replace('$', '.')
            val tgtSimple = tgtSource.substringAfterLast('.')
            val useFqn = srcFqn in simpleNameCollisions || '$' in tgtBinary ||
                Forge1122BackportNameResolution.planTargetTypeRef(cu, nameExpr, tgtBinary, projectIndex, replacingSourceFqn = srcFqn).mode == TargetRefMode.USE_FQN
            if (!useFqn && tgtSimple == simple) continue
            val newText = if (useFqn) tgtSource else tgtSimple
            val line = nameExpr.begin.map { it.line }.orElse(1)
            nameExpr.replace(StaticJavaParser.parseExpression<Expression>(newText))
            if (!useFqn) ensureImport(cu, tgtSource)
            changes += Change(
                relFile, line,
                "Rename static type qualifier $simple -> $newText",
                simple, newText, Confidence.HIGH, RULE_CLASS_RENAME,
            )
            modified = true
        }

        // Rewrite fully-qualified expression prefixes like `net.minecraft.util.text.TextFormatting.RED`
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val fullScope = fa.scope.toString()
            val tgtBinary = mappings.targetClassFor(fullScope) ?: continue
            if (!targetIndex.hasSourceOrBinary(tgtBinary)) continue
            val tgtSource = tgtBinary.replace('$', '.')
            val line = fa.begin.map { it.line }.orElse(1)
            fa.setScope(StaticJavaParser.parseExpression(tgtSource))
            changes += Change(
                relFile, line,
                "Rename fully-qualified static owner $fullScope -> $tgtSource",
                fullScope, tgtSource, Confidence.HIGH, RULE_CLASS_RENAME,
            )
            modified = true
        }

        // Clean up wildcard imports for moved packages if target package differs (add target wildcard if needed)
        val movedWildcards = mapOf(
            "net.minecraft.util.math" to "net.minecraft.util",
            "net.minecraft.util.text" to "net.minecraft.util",
            "net.minecraft.util.registry" to "net.minecraft.util",
        )
        for (imp in cu.imports.toList()) {
            if (!imp.isStatic && imp.isAsterisk) {
                val targetPkg = movedWildcards[imp.nameAsString] ?: continue
                val line = imp.begin.map { it.line }.orElse(1)
                val oldName = imp.nameAsString
                imp.setName(targetPkg)
                changes += Change(
                    relFile, line,
                    "Relocate wildcard import $oldName.* -> $targetPkg.*",
                    "$oldName.*", "$targetPkg.*", Confidence.HIGH, RULE_CLASS_RENAME,
                )
                modified = true
            }
        }

        return modified
    }

    internal fun resolveSdkAncestors(
        expr: Expression,
        cu: CompilationUnit,
        sourceIndex: Forge1122BackportSdkIndex,
    ): List<String> {
        val out = linkedSetOf<String>()
        val direct = resolveOwnerType(expr)
        if (direct != null) {
            sourceIndex.resolveBinaryName(direct)?.let { bin -> out.addAll(sourceIndex.ancestors(bin)) }
        }
        if (out.isEmpty()) {
            // Walk JavaSymbolSolver ancestors for mod subclasses extending SDK types (e.g. `this` in `class MyBlock extends Block`)
            val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
            if (resolved != null && resolved.isReferenceType) {
                val ref = resolved.asReferenceType()
                runCatching { ref.allAncestors }.getOrNull().orEmpty().forEach { anc ->
                    sourceIndex.resolveBinaryName(anc.qualifiedName)?.let { bin -> out.addAll(sourceIndex.ancestors(bin)) }
                }
            }
        }
        if (out.isEmpty() && (expr is com.github.javaparser.ast.expr.ThisExpr || expr is com.github.javaparser.ast.expr.SuperExpr)) {
            out.addAll(resolveEnclosingSdkAncestors(cu, expr, sourceIndex))
        }
        return out.toList()
    }

    internal fun resolveEnclosingSdkAncestors(
        cu: CompilationUnit,
        node: Node,
        sourceIndex: Forge1122BackportSdkIndex,
    ): List<String> {
        val encl = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return emptyList()
        return resolveClassSdkAncestors(cu, encl, sourceIndex)
    }

    internal fun resolveClassSdkAncestors(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        sourceIndex: Forge1122BackportSdkIndex,
    ): List<String> {
        val out = linkedSetOf<String>()
        for (sup in resolveDirectSupertypes(cu, cls)) {
            sourceIndex.resolveBinaryName(sup)?.let { bin -> out.addAll(sourceIndex.ancestors(bin)) }
        }
        if (out.isEmpty()) {
            val resolved = runCatching { cls.resolve() }.getOrNull()
            if (resolved != null) {
                runCatching { resolved.allAncestors }.getOrNull().orEmpty().forEach { anc ->
                    sourceIndex.resolveBinaryName(anc.qualifiedName)?.let { bin -> out.addAll(sourceIndex.ancestors(bin)) }
                }
            }
        }
        return out.toList()
    }

    internal fun isSdkSubtype(
        expr: Expression,
        cu: CompilationUnit,
        sourceIndex: Forge1122BackportSdkIndex,
        ancestorBinary: String,
    ): Boolean = ancestorBinary in resolveSdkAncestors(expr, cu, sourceIndex)

    internal fun resolveOwnerType(expr: Expression): String? {
        val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
        if (resolved != null && resolved.isReferenceType) {
            return resolved.asReferenceType().qualifiedName
        }
        // Static class reference like `Material.ROCK`: resolve as type name
        if (expr is NameExpr) {
            val cu = expr.findCompilationUnit().orElse(null) ?: return null
            if (Forge1122BackportNameResolution.isLocalParameterOrField(expr, expr.nameAsString)) return null
            val imp = cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".${expr.nameAsString}") }
            if (imp != null) return imp.nameAsString
        }
        if (expr is FieldAccessExpr) {
            val text = expr.toString()
            if (text.startsWith("net.minecraft.") || text.startsWith("net.minecraftforge.")) {
                return text
            }
        }
        return null
    }

    private fun resolveEnclosingClassFqn(cu: CompilationUnit, node: Node): String? {
        val encl = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        val superFqns = resolveDirectSupertypes(cu, encl)
        return superFqns.firstOrNull()
    }

    internal fun resolveDirectSupertypes(cu: CompilationUnit, cls: ClassOrInterfaceDeclaration): List<String> {
        val out = mutableListOf<String>()
        for (ref in cls.extendedTypes + cls.implementedTypes) {
            val resolved = runCatching { ref.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (resolved != null) {
                out += resolved
            } else {
                val simple = ref.nameAsString
                val imp = cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$simple") }
                if (imp != null) out += imp.nameAsString
            }
        }
        return out
    }

    internal fun ensureImport(cu: CompilationUnit, fqn: String) {
        val clean = fqn.replace('$', '.')
        if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == clean }) {
            cu.addImport(clean)
        }
    }
}

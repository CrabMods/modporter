package com.modporter.rules.forge1122to189

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.declarations.ResolvedFieldDeclaration
import com.github.javaparser.resolution.types.ResolvedType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.ProjectAccessTransformers
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.ProjectTypeIndex
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.RefusalCategory
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.TargetRefMode
import java.nio.file.Path

/**
 * SDK-verified type, static constant, and full-descriptor member (field/method) rewriters
 * for Forge 1.12.2 -> Forge 1.8.9. Every rewrite verifies ownership and full JVM descriptors
 * via JavaSymbolSolver and the paired 1.12.2 / 1.8.9 bytecode indices.
 */
internal object Forge1122TypeAndMemberRewriters {
    const val RULE_CLASS_RENAME = "forge1122-189.type.class-rename"
    const val RULE_FIELD_RENAME = "forge1122-189.member.field-rename"
    const val RULE_METHOD_RENAME = "forge1122-189.member.method-rename"
    const val RULE_GETTER_TO_FIELD = "forge1122-189.member.getter-to-field"
    const val RULE_SERVER_SINGLETON = "forge1122-189.server.get-server"
    const val RULE_BIOME_CONSTANT = "forge1122-189.constant.biome"
    const val RULE_SOUND_TYPE_CONSTANT = "forge1122-189.constant.sound-type"
    const val RULE_MOB_EFFECT_CONSTANT = "forge1122-189.constant.mob-effect"
    const val RULE_ENCHANTMENT_CONSTANT = "forge1122-189.constant.enchantment"

    val REGISTERED_RULE_IDS = setOf(
        RULE_CLASS_RENAME,
        RULE_FIELD_RENAME,
        RULE_METHOD_RENAME,
        RULE_GETTER_TO_FIELD,
        RULE_SERVER_SINGLETON,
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
        projectAt: ProjectAccessTransformers = ProjectAccessTransformers.EMPTY,
    ): Output {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        var modified = false

        // 1. Static constant owners (Biomes, SoundType, MobEffects, Enchantments)
        if (rewriteStaticConstants(relFile, cu, sdkContext, projectIndex, changes, refusals)) {
            modified = true
        }

        // 2. SDK-verified field & method renames (verified against full JVM descriptors while 1.12.2 types still resolve!)
        if (rewriteMembers(relFile, cu, sdkContext, projectAt, changes, refusals)) {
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
        val migratedOwners = hashSetOf<String>()
        val unmigratedStaticMembers = hashSetOf<String>()
        val ownersWithUnmigratedMembers = hashSetOf<String>()

        for (spec in CONSTANT_SPECS) {
            val sourceSimple = spec.sourceOwner.substringAfterLast('.')
            val importsOwner = cu.imports.any {
                !it.isStatic && (it.nameAsString == spec.sourceOwner ||
                    (it.isAsterisk && spec.sourceOwner.startsWith(it.nameAsString + ".")))
            }
            val staticImports = cu.imports.filter {
                it.isStatic && (it.nameAsString == spec.sourceOwner || it.nameAsString.startsWith(spec.sourceOwner + "."))
            }

            // 1. Qualified accesses: `Biomes.PLAINS` or `net.minecraft.init.Biomes.PLAINS`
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
                    ownersWithUnmigratedMembers += spec.sourceOwner
                    refusals += Forge1122BackportNameResolution.refusal(
                        spec.ruleId, relFile, line,
                        RefusalCategory.MISSING_TARGET_SDK,
                        "${spec.sourceOwner}.$fieldName has no verified 1.8.9 equivalent on ${spec.targetOwner}",
                    )
                    continue
                }
                if (targetIndex.publicField(spec.targetOwner, mappedField) == null) {
                    ownersWithUnmigratedMembers += spec.sourceOwner
                    refusals += Forge1122BackportNameResolution.refusal(
                        spec.ruleId, relFile, line,
                        RefusalCategory.MISSING_TARGET_SDK,
                        "Target field ${spec.targetOwner}.$mappedField is absent from the pinned Forge 1.8.9 SDK",
                    )
                    continue
                }
                val plan = Forge1122BackportNameResolution.planTargetTypeRef(cu, fa, spec.targetOwner, projectIndex)
                if (plan.mode == TargetRefMode.REFUSE) {
                    ownersWithUnmigratedMembers += spec.sourceOwner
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
                migratedOwners += spec.sourceOwner
                changes += Change(
                    relFile, line,
                    "Rewrite ${spec.sourceOwner}.$fieldName -> ${plan.refText}.$mappedField",
                    before, replacement.toString(), Confidence.HIGH, spec.ruleId,
                )
                modified = true
            }

            // 2. Static-imported bare constants (e.g. `import static net.minecraft.init.Biomes.PLAINS;`)
            if (staticImports.isNotEmpty()) {
                val explicitStaticNames = staticImports.filter { !it.isAsterisk }
                    .map { it.nameAsString.substringAfterLast('.') }
                    .toSet()
                val hasWildcardStatic = staticImports.any { it.isAsterisk && it.nameAsString == spec.sourceOwner }
                val sourceSdkFields = sdkContext.sourceIndex?.declaredFields(spec.sourceOwner)
                    ?.mapTo(hashSetOf()) { it.name }.orEmpty()

                for (nameExpr in cu.findAll(NameExpr::class.java).toList()) {
                    val parent = nameExpr.parentNode.orElse(null)
                    if (parent is FieldAccessExpr && parent.nameAsString == nameExpr.nameAsString && parent.scope !== nameExpr) continue
                    val fieldName = nameExpr.nameAsString
                    val matchedStatic = fieldName in explicitStaticNames ||
                        (hasWildcardStatic && (fieldName in spec.mapping || fieldName in sourceSdkFields))
                    if (!matchedStatic) continue
                    if (Forge1122BackportNameResolution.isLocalParameterOrField(nameExpr, fieldName)) continue

                    val line = nameExpr.begin.map { it.line }.orElse(1)
                    val mappedField = spec.mapping[fieldName]
                    if (mappedField == null) {
                        unmigratedStaticMembers += "${spec.sourceOwner}.$fieldName"
                        ownersWithUnmigratedMembers += spec.sourceOwner
                        refusals += Forge1122BackportNameResolution.refusal(
                            spec.ruleId, relFile, line,
                            RefusalCategory.MISSING_TARGET_SDK,
                            "Static-imported ${spec.sourceOwner}.$fieldName has no verified 1.8.9 equivalent on ${spec.targetOwner}",
                        )
                        continue
                    }
                    if (targetIndex.publicField(spec.targetOwner, mappedField) == null) {
                        unmigratedStaticMembers += "${spec.sourceOwner}.$fieldName"
                        ownersWithUnmigratedMembers += spec.sourceOwner
                        refusals += Forge1122BackportNameResolution.refusal(
                            spec.ruleId, relFile, line,
                            RefusalCategory.MISSING_TARGET_SDK,
                            "Target field ${spec.targetOwner}.$mappedField for static-imported $fieldName is absent from the pinned Forge 1.8.9 SDK",
                        )
                        continue
                    }
                    val plan = Forge1122BackportNameResolution.planTargetTypeRef(cu, nameExpr, spec.targetOwner, projectIndex)
                    if (plan.mode == TargetRefMode.REFUSE) {
                        unmigratedStaticMembers += "${spec.sourceOwner}.$fieldName"
                        ownersWithUnmigratedMembers += spec.sourceOwner
                        refusals += Forge1122BackportNameResolution.refusal(
                            spec.ruleId, relFile, line,
                            plan.category ?: RefusalCategory.SHADOWED_OWNER,
                            plan.reason ?: "Target owner ${spec.targetOwner} is shadowed for static-imported $fieldName",
                        )
                        continue
                    }
                    val replacement = StaticJavaParser.parseExpression<Expression>("${plan.refText}.$mappedField")
                    nameExpr.replace(replacement)
                    if (plan.mode == TargetRefMode.USE_SIMPLE) ensureImport(cu, spec.targetOwner)
                    migratedOwners += spec.sourceOwner
                    changes += Change(
                        relFile, line,
                        "Rewrite static-imported ${spec.sourceOwner}.$fieldName -> ${plan.refText}.$mappedField",
                        fieldName, replacement.toString(), Confidence.HIGH, spec.ruleId,
                    )
                    modified = true
                }

                // Also fail-closed on explicit static import of an unmapped 1.12.2 constant even if unused
                for (imp in staticImports) {
                    if (imp.isAsterisk) continue
                    val member = imp.nameAsString.substringAfterLast('.')
                    if (member !in spec.mapping) {
                        unmigratedStaticMembers += imp.nameAsString
                        ownersWithUnmigratedMembers += spec.sourceOwner
                        val line = imp.begin.map { it.line }.orElse(1)
                        if (refusals.none { it.ruleId == spec.ruleId && it.file == relFile && it.reason.contains(member) }) {
                            refusals += Forge1122BackportNameResolution.refusal(
                                spec.ruleId, relFile, line,
                                RefusalCategory.MISSING_TARGET_SDK,
                                "Explicit static import '${imp.nameAsString}' has no verified 1.8.9 equivalent on ${spec.targetOwner}",
                            )
                        }
                    }
                }
            }
        }

        // Remove ONLY fully-migrated imports; NEVER strip any static or owner import whose symbol was not migrated.
        for (owner in migratedOwners) {
            val simple = owner.substringAfterLast('.')
            val stillUsed = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple } ||
                cu.findAll(NameExpr::class.java).any { it.nameAsString == simple }
            for (imp in cu.imports.toList()) {
                if (imp.isStatic) {
                    if (imp.isAsterisk && imp.nameAsString == owner) {
                        if (owner !in ownersWithUnmigratedMembers) {
                            imp.remove()
                            modified = true
                        }
                    } else if (!imp.isAsterisk && imp.nameAsString.startsWith("$owner.")) {
                        if (imp.nameAsString !in unmigratedStaticMembers) {
                            val memberName = imp.nameAsString.substringAfterLast('.')
                            val memberStillUsed = cu.findAll(NameExpr::class.java).any { it.nameAsString == memberName }
                            if (!memberStillUsed) {
                                imp.remove()
                                modified = true
                            }
                        }
                    }
                } else if (!imp.isAsterisk && imp.nameAsString == owner && !stillUsed && owner !in ownersWithUnmigratedMembers) {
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
        projectAt: ProjectAccessTransformers,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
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
            val line = fa.begin.map { it.line }.orElse(1)
            val renamed = lookupFieldRename(
                fa, fa.scope, cu, ancestors, fieldName, sourceIndex, targetIndex, mappings, projectAt, relFile, line, refusals,
            ) ?: continue
            fieldEdits += Triple(fa, ancestors.first(), renamed)
        }

        // Also collect unqualified inherited/static SDK field references (`NameExpr`, e.g. `BUTTON_TEXTURES` inside `GuiButton` subclass)
        val bareFieldEdits = mutableListOf<Triple<NameExpr, String, String>>()
        for (nameExpr in cu.findAll(NameExpr::class.java)) {
            val parent = nameExpr.parentNode.orElse(null)
            if (parent is FieldAccessExpr && parent.scope === nameExpr) continue
            if (parent is MethodCallExpr && parent.scope.orElse(null) === nameExpr) continue
            val fieldName = nameExpr.nameAsString
            if (Forge1122BackportNameResolution.isLocalParameterOrField(nameExpr, fieldName)) continue
            val ancestors = resolveEnclosingSdkAncestors(cu, nameExpr, sourceIndex)
            if (ancestors.isEmpty()) continue
            val line = nameExpr.begin.map { it.line }.orElse(1)
            val renamed = lookupFieldRename(
                nameExpr, null, cu, ancestors, fieldName, sourceIndex, targetIndex, mappings, projectAt, relFile, line, refusals,
            ) ?: continue
            bareFieldEdits += Triple(nameExpr, ancestors.first(), renamed)
        }

        val callEdits = mutableListOf<Triple<MethodCallExpr, String, String>>()
        val getterFieldEdits = mutableListOf<Triple<MethodCallExpr, String, String>>()
        val setterFieldEdits = mutableListOf<Triple<MethodCallExpr, String, String>>()
        val serverSingletonEdits = mutableListOf<Pair<MethodCallExpr, String>>()
        val hasGetServer = targetIndex.publicMethod("net.minecraft.server.MinecraftServer", "getServer", "()") != null
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            val methodName = call.nameAsString
            val ancestors = call.scope.map { resolveSdkAncestors(it, cu, sourceIndex) }
                .orElseGet { resolveEnclosingSdkAncestors(cu, call, sourceIndex) }
            if (ancestors.isEmpty()) continue
            val line = call.begin.map { it.line }.orElse(1)

            // 0. World#getMinecraftServer() / ICommandSender#getServer() / Entity#getServer() -> MinecraftServer.getServer()
            // Collected BEFORE applying method renames so chained `.getPlayerList()` / `.getWorld(dim)` resolve against 1.12.2 SDK first!
            if (hasGetServer && call.arguments.isEmpty() &&
                ((methodName == "getMinecraftServer" && "net.minecraft.world.World" in ancestors) ||
                    (methodName == "getServer" && ("net.minecraft.command.ICommandSender" in ancestors || "net.minecraft.entity.Entity" in ancestors)))
            ) {
                serverSingletonEdits += call to ancestors.first()
                continue
            }

            // 1. SDK-verified 1.12.2 getter/setter -> 1.8.9 public field rewrites (e.g. OnConfigChangedEvent#getModID -> .modID)
            if (call.arguments.isEmpty()) {
                val targetField = lookupGetterToField(ancestors, methodName, sourceIndex, targetIndex, mappings)
                if (targetField != null) {
                    getterFieldEdits += Triple(call, ancestors.first(), targetField)
                    continue
                }
            } else if (call.arguments.size == 1) {
                val targetField = lookupSetterToField(ancestors, methodName, sourceIndex, targetIndex, mappings)
                if (targetField != null) {
                    if (call.parentNode.orElse(null) is ExpressionStmt) {
                        setterFieldEdits += Triple(call, ancestors.first(), targetField)
                    } else {
                        refusals += Forge1122BackportNameResolution.refusal(
                            RULE_GETTER_TO_FIELD, relFile, line,
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "Setter ${ancestors.first()}#$methodName outside statement context cannot be rewritten cleanly to field assignment .$targetField",
                        )
                    }
                    continue
                }
            }

            // 2. SDK-verified method renames (full descriptor + JLS most-specific overload + JLS §6.6.2 caller visibility)
            val renamed = lookupMethodRenameForCall(
                call, cu, ancestors, methodName, sourceIndex, targetIndex, mappings, projectAt, relFile, line, refusals,
            ) ?: continue
            callEdits += Triple(call, ancestors.first(), renamed)
        }

        val declEdits = mutableListOf<Pair<MethodDeclaration, String>>()
        val redundantBridgeRemovals = mutableListOf<Pair<MethodDeclaration, String>>()
        for (decl in cu.findAll(MethodDeclaration::class.java)) {
            val encl = decl.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val ancestors = resolveClassSdkAncestors(cu, encl, sourceIndex)
            if (ancestors.isEmpty()) continue
            val line = decl.begin.map { it.line }.orElse(1)
            val renamed = lookupMethodRenameForOverride(
                cu, ancestors, decl.nameAsString, decl.parameters.map { it.type }, targetIndex, mappings, projectAt, relFile, line, refusals,
            ) ?: continue
            val existingTarget = encl.methods.firstOrNull { other ->
                other !== decl && other.nameAsString == renamed && other.parameters.size == decl.parameters.size
            }
            if (existingTarget != null) {
                val identicalBody = decl.body.isPresent && existingTarget.body.isPresent &&
                    decl.type.asString() == existingTarget.type.asString() &&
                    decl.parameters.map { it.type.asString() to it.nameAsString } ==
                        existingTarget.parameters.map { it.type.asString() to it.nameAsString } &&
                    decl.body.get() == existingTarget.body.get()
                if (isSingleStatementDelegatingBridge(decl, renamed) || identicalBody) {
                    redundantBridgeRemovals += decl to renamed
                } else {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_METHOD_RENAME, relFile, line,
                        RefusalCategory.AMBIGUOUS_TARGET,
                        "Renaming overridden method ${decl.nameAsString} -> $renamed collides with existing declaration $renamed in ${encl.nameAsString}",
                    )
                }
            } else {
                declEdits += decl to renamed
            }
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

        for ((nameExpr, ownerFqn, renamed) in bareFieldEdits) {
            val line = nameExpr.begin.map { it.line }.orElse(1)
            val oldName = nameExpr.nameAsString
            nameExpr.setName(renamed)
            changes += Change(
                relFile, line,
                "Rename inherited 1.12.2 field $ownerFqn#$oldName -> $renamed",
                oldName, renamed, Confidence.HIGH, RULE_FIELD_RENAME,
            )
            modified = true
        }

        for ((call, ownerFqn, fieldName) in getterFieldEdits) {
            val line = call.begin.map { it.line }.orElse(1)
            val before = call.toString()
            val replacement: Expression = if (call.scope.isPresent) {
                FieldAccessExpr(call.scope.get().clone(), fieldName)
            } else {
                NameExpr(fieldName)
            }
            call.replace(replacement)
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 getter $ownerFqn#${call.nameAsString}() -> .$fieldName for Forge 1.8.9",
                before, replacement.toString(), Confidence.HIGH, RULE_GETTER_TO_FIELD,
            )
            modified = true
        }

        for ((call, ownerFqn, fieldName) in setterFieldEdits) {
            val line = call.begin.map { it.line }.orElse(1)
            val before = call.toString()
            val targetExpr: Expression = if (call.scope.isPresent) {
                FieldAccessExpr(call.scope.get().clone(), fieldName)
            } else {
                NameExpr(fieldName)
            }
            val replacement = AssignExpr(targetExpr, call.getArgument(0).clone(), AssignExpr.Operator.ASSIGN)
            call.replace(replacement)
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 setter $ownerFqn#${call.nameAsString}(...) -> .$fieldName = ... for Forge 1.8.9",
                before, replacement.toString(), Confidence.HIGH, RULE_GETTER_TO_FIELD,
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

        // Apply World#getMinecraftServer() / ICommandSender#getServer() -> MinecraftServer.getServer() AFTER outer chained calls were renamed!
        for ((call, ownerFqn) in serverSingletonEdits) {
            val line = call.begin.map { it.line }.orElse(1)
            val before = call.toString()
            val replacement = StaticJavaParser.parseExpression<Expression>("net.minecraft.server.MinecraftServer.getServer()")
            call.replace(replacement)
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 $ownerFqn#${call.nameAsString}() -> MinecraftServer.getServer() for Forge 1.8.9",
                before, replacement.toString(), Confidence.HIGH, RULE_SERVER_SINGLETON,
            )
            modified = true
        }

        for ((decl, targetName) in redundantBridgeRemovals) {
            val line = decl.begin.map { it.line }.orElse(1)
            val oldName = decl.nameAsString
            decl.remove()
            changes += Change(
                relFile, line,
                "Remove redundant 1.12.2 delegating bridge method $oldName -> existing 1.8.9 $targetName",
                oldName, "(removed bridge to $targetName)", Confidence.HIGH, RULE_METHOD_RENAME,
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

    private fun isSingleStatementDelegatingBridge(decl: MethodDeclaration, targetMethodName: String): Boolean {
        val body = decl.body.orElse(null) ?: return false
        if (body.statements.size != 1) return false
        val stmt = body.statements[0]
        val call: MethodCallExpr = when (stmt) {
            is ReturnStmt -> stmt.expression.orElse(null) as? MethodCallExpr ?: return false
            is ExpressionStmt -> stmt.expression as? MethodCallExpr ?: return false
            else -> return false
        }
        if (call.nameAsString != targetMethodName) return false
        val scope = call.scope.orElse(null)
        return scope == null || scope is ThisExpr
    }

    private fun lookupGetterToField(
        sdkAncestors: List<String>,
        methodName: String,
        sourceIndex: Forge1122BackportSdkIndex,
        targetIndex: Forge1122BackportSdkIndex,
        mappings: Forge1122BackportMappings,
    ): String? {
        for (anc in sdkAncestors) {
            val fieldName = Forge1122BackportMappings.GETTER_TO_FIELD_RENAMES[anc to methodName] ?: continue
            if (sourceIndex.findMethodByArity(anc, methodName, 0).isEmpty()) continue
            val targetOwner = mappings.classRenames[anc] ?: anc
            if (targetIndex.findMethodByArity(targetOwner, methodName, 0).isNotEmpty()) continue
            if (targetIndex.publicField(targetOwner, fieldName) != null) return fieldName
        }
        return null
    }

    private fun lookupSetterToField(
        sdkAncestors: List<String>,
        methodName: String,
        sourceIndex: Forge1122BackportSdkIndex,
        targetIndex: Forge1122BackportSdkIndex,
        mappings: Forge1122BackportMappings,
    ): String? {
        for (anc in sdkAncestors) {
            val fieldName = Forge1122BackportMappings.SETTER_TO_FIELD_RENAMES[anc to methodName] ?: continue
            if (sourceIndex.findMethodByArity(anc, methodName, 1).isEmpty()) continue
            val targetOwner = mappings.classRenames[anc] ?: anc
            if (targetIndex.findMethodByArity(targetOwner, methodName, 1).isNotEmpty()) continue
            if (targetIndex.publicField(targetOwner, fieldName) != null) return fieldName
        }
        return null
    }

    /**
     * JLS §6.6.2 caller-site accessibility check (strictly separate from subclass override rules):
     * allows `public`, `public` Access Transformer widening, same-package non-private, or `protected`
     * strictly when the enclosing class is a subclass of [sourceOwner] and the receiver satisfies JLS §6.6.2.
     */
    private fun isAccessibleAtCallSite(
        member: Forge1122BackportSdkIndex.Member,
        targetOwner: String,
        sourceOwner: String,
        scope: Expression?,
        node: Node,
        cu: CompilationUnit,
        sourceIndex: Forge1122BackportSdkIndex,
        projectAt: ProjectAccessTransformers,
        isMethod: Boolean,
    ): Boolean {
        if (member.isPublic) return true
        val openedByAt = if (isMethod) {
            projectAt.opensMethod(targetOwner, member.name)
        } else {
            projectAt.opensField(targetOwner, member.name)
        }
        if (openedByAt) return true
        val targetPkg = targetOwner.substringBeforeLast('.', "")
        val callerPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        if (!member.isPrivate && callerPkg == targetPkg) return true
        if (member.isProtected) {
            // Walk all enclosing ClassOrInterfaceDeclarations to support JLS §6.6.2 protected access
            // from nested/inner classes via `OuterSubclass.this.member`, `OuterSubclass.super.member`,
            // unqualified `member`, or qualified receiver assignable to an enclosing subclass of `sourceOwner`.
            val enclosingClasses = mutableListOf<ClassOrInterfaceDeclaration>()
            var cur: Node? = node
            while (cur != null) {
                val ancCls = cur.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: break
                enclosingClasses += ancCls
                cur = ancCls
            }
            if (enclosingClasses.isEmpty()) return false

            if (scope is ThisExpr && scope.typeName.isPresent) {
                val targetName = scope.typeName.get().asString()
                val match = enclosingClasses.firstOrNull { it.nameAsString == targetName } ?: return false
                return sourceOwner in resolveClassSdkAncestors(cu, match, sourceIndex)
            }
            if (scope is SuperExpr && scope.typeName.isPresent) {
                val targetName = scope.typeName.get().asString()
                val match = enclosingClasses.firstOrNull { it.nameAsString == targetName } ?: return false
                return sourceOwner in resolveClassSdkAncestors(cu, match, sourceIndex)
            }

            val subclassEnclosers = enclosingClasses.filter { sourceOwner in resolveClassSdkAncestors(cu, it, sourceIndex) }
            if (subclassEnclosers.isEmpty()) return false
            if (member.isStatic || scope == null) return true
            if (scope is ThisExpr || scope is SuperExpr) {
                return enclosingClasses.first() in subclassEnclosers
            }
            val scopeType = runCatching { scope.calculateResolvedType() }.getOrNull() ?: return false
            if (scopeType.isReferenceType) {
                val ref = scopeType.asReferenceType()
                val refAncestors = runCatching { ref.allAncestors.map { it.qualifiedName }.toSet() }.getOrNull().orEmpty()
                for (encl in subclassEnclosers) {
                    val enclQName = runCatching { encl.resolve().qualifiedName }.getOrNull() ?: continue
                    if (ref.qualifiedName == enclQName || enclQName in refAncestors) return true
                }
            }
            return false
        }
        return false
    }

    private fun lookupFieldRename(
        node: Node,
        scope: Expression?,
        cu: CompilationUnit,
        sdkAncestors: List<String>,
        fieldName: String,
        sourceIndex: Forge1122BackportSdkIndex,
        targetIndex: Forge1122BackportSdkIndex,
        mappings: Forge1122BackportMappings,
        projectAt: ProjectAccessTransformers,
        relFile: Path,
        line: Int,
        refusals: MutableList<RuleRefusal>,
    ): String? {
        for (anc in sdkAncestors) {
            val entry = mappings.fieldRenames[anc to fieldName] ?: continue
            val srcField = sourceIndex.findField(anc, fieldName) ?: continue
            if (srcField.desc != entry.descriptor1122) continue
            val targetOwner = mappings.classRenames[anc] ?: anc
            val tgtField = targetIndex.findField(targetOwner, entry.toName) ?: continue
            if (isAccessibleAtCallSite(tgtField, targetOwner, anc, scope, node, cu, sourceIndex, projectAt, isMethod = false)) {
                return entry.toName
            }
            val unrenamed = targetIndex.findField(targetOwner, fieldName)
            val unrenamedOk = unrenamed != null &&
                isAccessibleAtCallSite(unrenamed, targetOwner, anc, scope, node, cu, sourceIndex, projectAt, isMethod = false)
            if (!unrenamedOk) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_FIELD_RENAME, relFile, line,
                    RefusalCategory.MISSING_TARGET_SDK,
                    "Target Forge 1.8.9 field $targetOwner#${entry.toName} has inaccessible visibility at this access site (not public and not widened by a public Access Transformer)",
                )
            }
            return null
        }

        // Fail-closed check for unrenamed 1.12.2 SDK fields whose visibility narrowed or were removed in Forge 1.8.9
        // (e.g. MinecraftServer#commandManager: public -> protected; Biome#REGISTRY: absent on BiomeGenBase).
        if (node is FieldAccessExpr) {
            val resolvedDeclOwner = runCatching {
                (node.resolve() as? ResolvedFieldDeclaration)?.declaringType()?.qualifiedName
            }.getOrNull()
            if (resolvedDeclOwner != null && !sourceIndex.has(resolvedDeclOwner)) return null
        }
        for (anc in sdkAncestors) {
            val srcField = sourceIndex.declaredFields(anc).firstOrNull { it.name == fieldName } ?: continue
            // Skip private fields of superclasses for unqualified/subclass access (a subclass may shadow them),
            // but DO verify private fields declared directly on an SDK receiver type (e.g., 1.12.2 AT-widened fields).
            if (srcField.isPrivate && (node !is FieldAccessExpr || anc != sdkAncestors.first())) continue
            val targetOwner = mappings.classRenames[anc] ?: anc
            val tgtField = targetIndex.findField(targetOwner, fieldName)
            if (tgtField != null) {
                if (!isAccessibleAtCallSite(tgtField, tgtField.owner, anc, scope, node, cu, sourceIndex, projectAt, isMethod = false)) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_FIELD_RENAME, relFile, line,
                        RefusalCategory.MISSING_TARGET_SDK,
                        "Target Forge 1.8.9 field ${tgtField.owner}#$fieldName has inaccessible visibility at this access site (not public and not widened by a public Access Transformer)",
                    )
                }
                return null
            }
            if (targetIndex.has(targetOwner)) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_FIELD_RENAME, relFile, line,
                    RefusalCategory.MISSING_TARGET_SDK,
                    "1.12.2 field $anc#$fieldName does not exist on target Forge 1.8.9 type $targetOwner",
                )
                return null
            }
        }
        return null
    }

    private fun lookupMethodRenameForCall(
        call: MethodCallExpr,
        cu: CompilationUnit,
        sdkAncestors: List<String>,
        methodName: String,
        sourceIndex: Forge1122BackportSdkIndex,
        targetIndex: Forge1122BackportSdkIndex,
        mappings: Forge1122BackportMappings,
        projectAt: ProjectAccessTransformers,
        relFile: Path,
        line: Int,
        refusals: MutableList<RuleRefusal>,
    ): String? {
        val arguments = call.arguments
        val arity = arguments.size
        val resolvedDecl = runCatching { call.resolve() }.getOrNull()
        val resolvedArity = resolvedDecl?.numberOfParams ?: arity
        val resolvedParams: List<String>? = resolvedDecl?.let { decl ->
            val n = decl.numberOfParams
            if (!decl.hasVariadicParameter() && n == arity) {
                (0 until n).map { describeErasedResolvedType(decl.getParam(it).type) }
            } else if (decl.hasVariadicParameter() && arity >= n - 1) {
                (0 until n).map { i ->
                    val desc = describeErasedResolvedType(decl.getParam(i).type)
                    if (i == n - 1 && !desc.endsWith("[]")) "$desc[]" else desc
                }
            } else null
        }

        for (anc in sdkAncestors) {
            val directCandidates = mappings.methodRenames[Triple(anc, methodName, resolvedArity)].orEmpty()
            val varargFallbackCandidates = if (resolvedDecl == null) {
                (1..(arity + 1)).filter { it != resolvedArity }.flatMap { candArity ->
                    mappings.methodRenames[Triple(anc, methodName, candArity)].orEmpty()
                        .filter { it.paramTypes1122.lastOrNull()?.endsWith("[]") == true }
                }
            } else emptyList()
            val candidates = directCandidates + varargFallbackCandidates
            if (candidates.isEmpty()) continue
            val exactMatched = if (resolvedParams != null) {
                candidates.filter { entry ->
                    entry.paramTypes1122.size == resolvedParams.size &&
                        entry.paramTypes1122.indices.all { i ->
                            entry.paramTypes1122[i].replace('$', '.') == resolvedParams[i]
                        }
                }
            } else emptyList()

            val matched = if (exactMatched.isNotEmpty()) {
                exactMatched
            } else {
                candidates.filter { entry ->
                    val expectedParams = entry.paramTypes1122
                    if (expectedParams.size == arity && arguments.indices.all { i ->
                        argMatchesDescriptorType(arguments[i], expectedParams[i], sourceIndex)
                    }
                    ) {
                        true
                    } else if (expectedParams.isNotEmpty() && expectedParams.last().endsWith("[]") && arity >= expectedParams.size - 1) {
                        val fixedCount = expectedParams.size - 1
                        val varElem = expectedParams.last().removeSuffix("[]")
                        (0 until fixedCount).all { i -> argMatchesDescriptorType(arguments[i], expectedParams[i], sourceIndex) } &&
                            (fixedCount until arity).all { i ->
                                argMatchesDescriptorType(arguments[i], varElem, sourceIndex) ||
                                    (arity == expectedParams.size && argMatchesDescriptorType(arguments[i], expectedParams.last(), sourceIndex))
                            }
                    } else {
                        false
                    }
                }
            }
            if (matched.isEmpty()) continue
            val scopeExpr = call.scope.orElse(null)
            val verified = mutableListOf<Forge1122BackportMappings.MethodRenameEntry>()
            val inaccessible = mutableListOf<Pair<String, Forge1122BackportMappings.MethodRenameEntry>>()
            for (entry in matched) {
                val targetOwner = mappings.classRenames[anc] ?: anc
                val params189 = entry.descriptor189.substringBefore(')') + ")"
                val tgtMethod = targetIndex.findMethod(targetOwner, entry.toName, params189) ?: continue
                if (isAccessibleAtCallSite(tgtMethod, targetOwner, anc, scopeExpr, call, cu, sourceIndex, projectAt, isMethod = true)) {
                    verified += entry
                } else {
                    inaccessible += targetOwner to entry
                }
            }
            if (verified.isEmpty() && inaccessible.isNotEmpty()) {
                val (targetOwner, entry) = inaccessible.first()
                val params189 = entry.descriptor189.substringBefore(')') + ")"
                val unrenamed = targetIndex.findMethod(targetOwner, methodName, params189)
                val unrenamedOk = unrenamed != null &&
                    isAccessibleAtCallSite(unrenamed, targetOwner, anc, scopeExpr, call, cu, sourceIndex, projectAt, isMethod = true)
                if (!unrenamedOk) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_METHOD_RENAME, relFile, line,
                        RefusalCategory.MISSING_TARGET_SDK,
                        "Target Forge 1.8.9 method $targetOwner#${entry.toName} has inaccessible visibility at this call site (not public and not widened by a public Access Transformer)",
                    )
                }
                return null
            }
            val best = selectMostSpecific(verified, sourceIndex)
            val distinctTargets = best.map { it.toName }.distinct()
            if (distinctTargets.size == 1) return distinctTargets.single()
            if (distinctTargets.size > 1) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_METHOD_RENAME, relFile, line,
                    RefusalCategory.AMBIGUOUS_TARGET,
                    "Ambiguous method rename candidates for $anc#$methodName(arity=$arity): ${distinctTargets.joinToString(", ")}",
                )
                return null
            }
        }

        // Fail-closed check for unrenamed 1.12.2 SDK methods whose visibility narrowed or that were removed on Forge 1.8.9.
        val resolvedDeclOwner = resolvedDecl?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() }
        if (resolvedDeclOwner != null && !sourceIndex.has(resolvedDeclOwner)) return null
        val scopeExpr = call.scope.orElse(null)
        val enclDeclaresSameName = scopeExpr == null && call.findAncestor(ClassOrInterfaceDeclaration::class.java)
            .map { cls -> cls.methods.any { it.nameAsString == methodName } }
            .orElse(false)
        if (enclDeclaresSameName && resolvedDeclOwner == null) return null
        for (anc in sdkAncestors) {
            val srcMethods = sourceIndex.declaredMethods(anc).filter {
                it.name == methodName && !it.isPrivate &&
                    (it.arity == resolvedArity || it.arity == arity || (it.isVarargs && arity >= it.arity - 1))
            }
            if (srcMethods.isEmpty()) continue
            val targetOwner = mappings.classRenames[anc] ?: anc
            val tgtMethods = targetIndex.findMethodsByName(targetOwner, methodName).filter {
                it.arity == resolvedArity || it.arity == arity || (it.isVarargs && arity >= it.arity - 1)
            }
            if (tgtMethods.isEmpty()) {
                if (targetIndex.has(targetOwner)) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_METHOD_RENAME, relFile, line,
                        RefusalCategory.MISSING_TARGET_SDK,
                        "1.12.2 method $anc#$methodName(arity=$arity) has no matching method on target Forge 1.8.9 type $targetOwner",
                    )
                    return null
                }
                continue
            }
            val accessibleTgt = tgtMethods.filter { m ->
                isAccessibleAtCallSite(m, m.owner, anc, scopeExpr, call, cu, sourceIndex, projectAt, isMethod = true)
            }
            if (accessibleTgt.isEmpty()) {
                val m = tgtMethods.first()
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_METHOD_RENAME, relFile, line,
                    RefusalCategory.MISSING_TARGET_SDK,
                    "Target Forge 1.8.9 method ${m.owner}#${m.name} has inaccessible visibility at this call site (not public and not widened by a public Access Transformer)",
                )
                return null
            }
            // Fail-closed check for same-name SDK methods whose return type changed incompatibly between 1.12.2 and 1.8.9
            // (e.g. Item/Block#getRegistryName(): ResourceLocation in 1.12.2 -> String in 1.8.9) in value-consuming position.
            if (call.parentNode.orElse(null) !is ExpressionStmt) {
                val srcToCheck = resolvedDecl?.let { d ->
                    runCatching { d.toDescriptor() }.getOrNull()?.let { desc ->
                        srcMethods.filter { it.desc == desc }.ifEmpty { srcMethods }
                    }
                } ?: srcMethods
                val anyReturnCompatible = srcToCheck.any { sm ->
                    accessibleTgt.any { tm ->
                        isReturnTypeCompatible(sm.returnType, tm.returnType, mappings, targetIndex)
                    }
                }
                if (!anyReturnCompatible) {
                    val sm = srcToCheck.first()
                    val tm = accessibleTgt.first()
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_METHOD_RENAME, relFile, line,
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "1.12.2 method $anc#$methodName returns ${sm.returnType}, whereas target Forge 1.8.9 ${tm.owner}#${tm.name} returns incompatible ${tm.returnType}; value-consuming call cannot be backported losslessly",
                    )
                }
            }
            return null
        }

        // Fail-closed check for unresolved calls directly on a pure SDK receiver (e.g. non-snapshot_20171003 MCP names
        // like stable_39 World#getChunk(BlockPos) or ResourceLocation#getNamespace()) that do not exist on target 1.8.9 SDK.
        if (resolvedDecl == null && scopeExpr != null && sdkAncestors.isNotEmpty()) {
            val receiverBin = runCatching {
                val t = scopeExpr.calculateResolvedType()
                if (t.isReferenceType) sourceIndex.resolveBinaryName(t.asReferenceType().qualifiedName) else null
            }.getOrNull()
            if (receiverBin != null && receiverBin == sdkAncestors.first()) {
                val targetOwner = mappings.classRenames[receiverBin] ?: receiverBin
                val objectMethods = setOf("toString", "hashCode", "equals", "getClass", "notify", "notifyAll", "wait", "clone")
                if (methodName !in objectMethods && targetIndex.has(targetOwner)) {
                    val existsOnTarget = targetIndex.findMethodsByName(targetOwner, methodName).any {
                        it.arity == arity || (it.isVarargs && arity >= it.arity - 1)
                    }
                    if (!existsOnTarget) {
                        refusals += Forge1122BackportNameResolution.refusal(
                            RULE_METHOD_RENAME, relFile, line,
                            RefusalCategory.MISSING_TARGET_SDK,
                            "Unresolved 1.12.2 method call $receiverBin#$methodName(arity=$arity) does not exist on target Forge 1.8.9 type $targetOwner",
                        )
                    }
                }
            }
        }
        return null
    }

    private fun isReturnTypeCompatible(
        srcRetDesc: String,
        tgtRetDesc: String,
        mappings: Forge1122BackportMappings,
        targetIndex: Forge1122BackportSdkIndex,
    ): Boolean {
        val mappedSrc = mapJvmTypeDescriptor(srcRetDesc, mappings)
        if (mappedSrc == tgtRetDesc) return true
        if (mappedSrc == "Ljava/lang/Object;" && (tgtRetDesc.startsWith("L") || tgtRetDesc.startsWith("["))) return true
        if (mappedSrc.startsWith("L") && mappedSrc.endsWith(";") && tgtRetDesc.startsWith("L") && tgtRetDesc.endsWith(";")) {
            val srcBin = mappedSrc.substring(1, mappedSrc.length - 1).replace('/', '.')
            val tgtBin = tgtRetDesc.substring(1, tgtRetDesc.length - 1).replace('/', '.')
            if (targetIndex.isSubtype(tgtBin, srcBin)) return true
        }
        return false
    }

    private fun mapJvmTypeDescriptor(desc: String, mappings: Forge1122BackportMappings): String {
        var i = 0
        while (i < desc.length && desc[i] == '[') i++
        if (i < desc.length && desc[i] == 'L' && desc.endsWith(";")) {
            val dot = desc.substring(i + 1, desc.length - 1).replace('/', '.')
            val mapped = mappings.classRenames[dot] ?: dot
            return desc.substring(0, i) + "L" + mapped.replace('.', '/') + ";"
        }
        return desc
    }

    private fun describeErasedResolvedType(type: ResolvedType): String = when {
        type.isPrimitive -> type.asPrimitive().describe()
        type.isArray -> describeErasedResolvedType(type.asArrayType().componentType) + "[]"
        type.isReferenceType -> type.asReferenceType().qualifiedName
        type.isTypeVariable -> {
            val bounds = runCatching { type.asTypeVariable().asTypeParameter().bounds }.getOrNull().orEmpty()
            bounds.firstOrNull()?.type?.let { describeErasedResolvedType(it) } ?: "java.lang.Object"
        }
        else -> type.describe()
    }

    private fun selectMostSpecific(
        entries: List<Forge1122BackportMappings.MethodRenameEntry>,
        sourceIndex: Forge1122BackportSdkIndex,
    ): List<Forge1122BackportMappings.MethodRenameEntry> {
        if (entries.size <= 1) return entries
        return entries.filter { candidate ->
            entries.none { other ->
                other !== candidate && isStrictlyMoreSpecific(other, candidate, sourceIndex)
            }
        }
    }

    private fun isStrictlyMoreSpecific(
        a: Forge1122BackportMappings.MethodRenameEntry,
        b: Forge1122BackportMappings.MethodRenameEntry,
        sourceIndex: Forge1122BackportSdkIndex,
    ): Boolean {
        if (a.paramTypes1122.size != b.paramTypes1122.size) return false
        var strictlyBetter = false
        for (i in a.paramTypes1122.indices) {
            val ta = a.paramTypes1122[i]
            val tb = b.paramTypes1122[i]
            if (ta == tb) continue
            if (!isTypeMoreSpecific(ta, tb, sourceIndex)) return false
            strictlyBetter = true
        }
        return strictlyBetter
    }

    private fun isTypeMoreSpecific(
        subType: String,
        superType: String,
        sourceIndex: Forge1122BackportSdkIndex,
    ): Boolean {
        if (subType == superType) return false
        if (subType in PRIMITIVE_TYPES && superType in PRIMITIVE_TYPES) {
            return superType in WIDENING_PRIMITIVES[subType].orEmpty()
        }
        if (subType in PRIMITIVE_TYPES || superType in PRIMITIVE_TYPES) return false
        if (superType == "java.lang.Object") return true
        if (subType.endsWith("[]") && superType.endsWith("[]")) {
            return isTypeMoreSpecific(subType.removeSuffix("[]"), superType.removeSuffix("[]"), sourceIndex)
        }
        val subBin = sourceIndex.resolveBinaryName(subType) ?: return false
        val supBin = sourceIndex.resolveBinaryName(superType) ?: return false
        return subBin != supBin && sourceIndex.isSubtype(subBin, supBin)
    }

    private fun lookupMethodRenameForOverride(
        cu: CompilationUnit,
        sdkAncestors: List<String>,
        methodName: String,
        paramTypes: List<Type>,
        targetIndex: Forge1122BackportSdkIndex,
        mappings: Forge1122BackportMappings,
        projectAt: ProjectAccessTransformers,
        relFile: Path,
        line: Int,
        refusals: MutableList<RuleRefusal>,
    ): String? {
        val arity = paramTypes.size
        for (anc in sdkAncestors) {
            val candidates = mappings.methodRenames[Triple(anc, methodName, arity)] ?: continue
            val matched = candidates.filter { entry ->
                val expectedParams = entry.paramTypes1122
                expectedParams.size == arity && paramTypes.indices.all { i ->
                    declaredTypeMatchesDescriptor(cu, paramTypes[i], expectedParams[i])
                }
            }
            if (matched.isEmpty()) continue
            val verified = mutableListOf<Forge1122BackportMappings.MethodRenameEntry>()
            val inaccessible = mutableListOf<Pair<String, Forge1122BackportMappings.MethodRenameEntry>>()
            for (entry in matched) {
                val targetOwner = mappings.classRenames[anc] ?: anc
                val params189 = entry.descriptor189.substringBefore(')') + ")"
                val tgtMethod = targetIndex.findMethod(targetOwner, entry.toName, params189) ?: continue
                // Subclass override declarations may override public, protected, or public-AT-widened target methods.
                if (tgtMethod.isPublic || tgtMethod.isProtected || projectAt.opensMethod(targetOwner, entry.toName)) {
                    verified += entry
                } else {
                    inaccessible += targetOwner to entry
                }
            }
            if (verified.isEmpty() && inaccessible.isNotEmpty()) {
                val (targetOwner, entry) = inaccessible.first()
                val params189 = entry.descriptor189.substringBefore(')') + ")"
                val unrenamed = targetIndex.findMethod(targetOwner, methodName, params189)
                val unrenamedOk = unrenamed != null &&
                    (unrenamed.isPublic || unrenamed.isProtected || projectAt.opensMethod(targetOwner, methodName))
                if (!unrenamedOk) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_METHOD_RENAME, relFile, line,
                        RefusalCategory.MISSING_TARGET_SDK,
                        "Target Forge 1.8.9 method $targetOwner#${entry.toName} cannot be overridden (private and not widened by a public Access Transformer)",
                    )
                }
                return null
            }
            val distinctTargets = verified.map { it.toName }.distinct()
            if (distinctTargets.size == 1) return distinctTargets.single()
            if (distinctTargets.size > 1) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_METHOD_RENAME, relFile, line,
                    RefusalCategory.AMBIGUOUS_TARGET,
                    "Ambiguous overridden method rename for $anc#$methodName: ${distinctTargets.joinToString(", ")}",
                )
                return null
            }
        }
        return null
    }

    private fun argMatchesDescriptorType(
        arg: Expression,
        expectedType: String,
        sourceIndex: Forge1122BackportSdkIndex,
    ): Boolean {
        if (arg is NullLiteralExpr) {
            return expectedType !in PRIMITIVE_TYPES
        }
        val resolved: ResolvedType = runCatching { arg.calculateResolvedType() }.getOrNull() ?: return false
        return resolvedTypeAssignableTo(resolved, expectedType, sourceIndex)
    }

    private fun resolvedTypeAssignableTo(
        resolved: ResolvedType,
        expectedType: String,
        sourceIndex: Forge1122BackportSdkIndex,
    ): Boolean {
        if (resolved.isNull) return expectedType !in PRIMITIVE_TYPES
        if (resolved.isPrimitive) {
            val actual = resolved.asPrimitive().describe()
            if (actual == expectedType) return true
            if (expectedType in WIDENING_PRIMITIVES[actual].orEmpty()) return true
            if (expectedType == BOXED_TYPES[actual] || expectedType == "java.lang.Object" || expectedType == "java.lang.Number") {
                return expectedType != "java.lang.Number" || actual != "boolean" && actual != "char"
            }
            return false
        }
        if (resolved.isArray) {
            if (expectedType == "java.lang.Object") return true
            if (!expectedType.endsWith("[]")) return false
            return resolvedTypeAssignableTo(
                resolved.asArrayType().componentType,
                expectedType.removeSuffix("[]"),
                sourceIndex,
            )
        }
        if (resolved.isReferenceType) {
            val ref = resolved.asReferenceType()
            val actualQName = ref.qualifiedName
            val normExpected = expectedType.replace('$', '.')
            if (actualQName == normExpected || normExpected == "java.lang.Object") return true
            // Unboxing match (e.g. Integer -> int)
            if (expectedType in PRIMITIVE_TYPES && BOXED_TYPES[expectedType] == actualQName) return true
            // Check SDK bytecode hierarchy
            val actualBin = sourceIndex.resolveBinaryName(actualQName)
            val expectedBin = sourceIndex.resolveBinaryName(expectedType)
            if (actualBin != null && expectedBin != null && sourceIndex.isSubtype(actualBin, expectedBin)) {
                return true
            }
            // Check JavaSymbolSolver ancestors (handles user subclasses of SDK types & JDK interfaces)
            val solverAncs = runCatching { ref.allAncestors }.getOrNull().orEmpty()
            return solverAncs.any { anc ->
                anc.qualifiedName == normExpected ||
                    (expectedBin != null && sourceIndex.resolveBinaryName(anc.qualifiedName)?.let { sourceIndex.isSubtype(it, expectedBin) } == true)
            }
        }
        return false
    }

    private fun declaredTypeMatchesDescriptor(
        cu: CompilationUnit,
        type: Type,
        expectedType: String,
    ): Boolean {
        val normExpected = expectedType.replace('$', '.')
        if (type.isPrimitiveType) return type.asString() == normExpected
        if (type.isArrayType) {
            return normExpected.endsWith("[]") &&
                declaredTypeMatchesDescriptor(cu, type.asArrayType().componentType, normExpected.removeSuffix("[]"))
        }
        val resolved = runCatching { type.resolve() }.getOrNull()
        if (resolved != null && resolved.isReferenceType) {
            return resolved.asReferenceType().qualifiedName == normExpected
        }
        if (type is ClassOrInterfaceType) {
            val raw = type.nameWithScope
            if (raw == normExpected) return true
            val simple = type.nameAsString
            val expectedSimple = normExpected.substringAfterLast('.')
            if (simple == expectedSimple) {
                val imp = cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == normExpected }
                if (imp != null) return true
                if (normExpected.startsWith("java.lang.")) return true
                val expectedPkg = normExpected.substringBeforeLast('.', "")
                if (cu.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == expectedPkg }) return true
            }
        }
        return false
    }

    private val PRIMITIVE_TYPES = setOf("boolean", "byte", "char", "short", "int", "long", "float", "double")
    private val BOXED_TYPES = mapOf(
        "boolean" to "java.lang.Boolean",
        "byte" to "java.lang.Byte",
        "char" to "java.lang.Character",
        "short" to "java.lang.Short",
        "int" to "java.lang.Integer",
        "long" to "java.lang.Long",
        "float" to "java.lang.Float",
        "double" to "java.lang.Double",
    )
    private val WIDENING_PRIMITIVES = mapOf(
        "byte" to setOf("short", "int", "long", "float", "double"),
        "short" to setOf("int", "long", "float", "double"),
        "char" to setOf("int", "long", "float", "double"),
        "int" to setOf("long", "float", "double"),
        "long" to setOf("float", "double"),
        "float" to setOf("double"),
    )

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

        val activeImports = linkedMapOf<String, Pair<String, String>>()
        val wildcardPackages = cu.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }.toSet()

        val importRewrites = mutableListOf<Triple<ImportDeclaration, String, String>>()
        for (imp in cu.imports.toList()) {
            if (imp.isAsterisk) continue
            val impName = imp.nameAsString
            if (imp.isStatic) {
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

        for (pkg in wildcardPackages) {
            for ((srcBinary, tgtBinary) in mappings.classRenames) {
                if ('$' in srcBinary) continue
                if (srcBinary.substringBeforeLast('.', "") == pkg && targetIndex.hasSourceOrBinary(tgtBinary)) {
                    val simple = srcBinary.substringAfterLast('.')
                    activeImports.putIfAbsent(simple, srcBinary to tgtBinary)
                }
            }
        }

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

        for (typeNode in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            val parentType = typeNode.parentNode.orElse(null) as? ClassOrInterfaceType
            if (parentType != null && parentType.scope.orElse(null) === typeNode) continue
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
            } else {
                // Handle nested type references whose qualifier is a renamed outer class (e.g. `Biome.SpawnListEntry` -> `BiomeGenBase.SpawnListEntry`)
                val scopeNode = typeNode.scope.get()
                if (!scopeNode.scope.isPresent) {
                    val outerSimple = scopeNode.nameAsString
                    val outerEntry = activeImports[outerSimple] ?: continue
                    val (outerSrcFqn, outerTgtBinary) = outerEntry
                    val nestedSrcBinary = "$outerSrcFqn\$${typeNode.nameAsString}"
                    val nestedTgtBinary = mappings.targetClassFor(nestedSrcBinary)
                        ?: "$outerTgtBinary\$${typeNode.nameAsString}"
                    if (!targetIndex.hasSourceOrBinary(nestedTgtBinary)) continue
                    val outerTgtSource = outerTgtBinary.replace('$', '.')
                    val outerTgtSimple = outerTgtSource.substringAfterLast('.')
                    val useFqn = outerSrcFqn in simpleNameCollisions || '$' in outerTgtBinary ||
                        Forge1122BackportNameResolution.planTargetTypeRef(cu, scopeNode, outerTgtBinary, projectIndex, replacingSourceFqn = outerSrcFqn).mode == TargetRefMode.USE_FQN
                    if (!useFqn && outerTgtSimple == outerSimple) continue
                    val newOuter = if (useFqn) outerTgtSource else outerTgtSimple
                    val line = typeNode.begin.map { it.line }.orElse(1)
                    val replacement = StaticJavaParser.parseClassOrInterfaceType("$newOuter.${typeNode.nameAsString}")
                    typeNode.typeArguments.ifPresent { replacement.setTypeArguments(it) }
                    typeNode.replace(replacement)
                    if (!useFqn) ensureImport(cu, outerTgtSource)
                    changes += Change(
                        relFile, line,
                        "Rename nested type qualifier $outerSimple.${typeNode.nameAsString} -> $newOuter.${typeNode.nameAsString}",
                        "$outerSimple.${typeNode.nameAsString}", "$newOuter.${typeNode.nameAsString}", Confidence.HIGH, RULE_CLASS_RENAME,
                    )
                    modified = true
                }
            }
        }

        for (nameExpr in cu.findAll(NameExpr::class.java).toList()) {
            val simple = nameExpr.nameAsString
            val entry = activeImports[simple] ?: continue
            val (srcFqn, tgtBinary) = entry
            val parent = nameExpr.parentNode.orElse(null)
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

        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            val sc = call.scope.orElse(null) ?: continue
            val fullScope = sc.toString()
            if ('.' !in fullScope) continue
            val tgtBinary = mappings.targetClassFor(fullScope) ?: continue
            if (!targetIndex.hasSourceOrBinary(tgtBinary)) continue
            val tgtSource = tgtBinary.replace('$', '.')
            val line = call.begin.map { it.line }.orElse(1)
            call.setScope(StaticJavaParser.parseExpression(tgtSource))
            changes += Change(
                relFile, line,
                "Rename fully-qualified static call owner $fullScope -> $tgtSource",
                fullScope, tgtSource, Confidence.HIGH, RULE_CLASS_RENAME,
            )
            modified = true
        }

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
            val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
            if (resolved != null && resolved.isReferenceType) {
                val ref = resolved.asReferenceType()
                runCatching { ref.allAncestors }.getOrNull().orEmpty().forEach { anc ->
                    sourceIndex.resolveBinaryName(anc.qualifiedName)?.let { bin -> out.addAll(sourceIndex.ancestors(bin)) }
                }
            }
        }
        if (out.isEmpty() && (expr is ThisExpr || expr is SuperExpr)) {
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
        if (expr is MethodCallExpr && expr.nameAsString == "getServer" && expr.arguments.isEmpty()) {
            val s = expr.scope.orElse(null)?.toString()
            if (s == "MinecraftServer" || s == "net.minecraft.server.MinecraftServer") {
                return "net.minecraft.server.MinecraftServer"
            }
        }
        val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
        if (resolved != null && resolved.isReferenceType) {
            return resolved.asReferenceType().qualifiedName
        }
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

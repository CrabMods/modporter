package com.modporter.rules.forge1122to189

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.RefusalCategory
import java.nio.file.Path

/**
 * SDK-verified gameplay, FML, and explicit fail-closed refusal rewriters for
 * Forge 1.12.2 -> Forge 1.8.9.
 *
 * Scans imports AND full AST (`ClassOrInterfaceType`, `AnnotationExpr`, `FieldAccessExpr`,
 * `NameExpr`) so FQN references and wildcard imports for absent 1.9-1.12 APIs ALWAYS fail closed.
 */
internal object Forge1122GameplayAndFmlRewriters {
    const val RULE_MOD_MCVERSION = "forge1122-189.fml.mod-mcversion"
    const val RULE_PLAYER_SEND_MESSAGE = "forge1122-189.player.send-message"
    const val RULE_ITEMSTACK_EMPTY = "forge1122-189.itemstack.empty"
    const val RULE_ITEMSTACK_COUNT = "forge1122-189.itemstack.count"
    const val RULE_WORLD_GET_BIOME = "forge1122-189.world.get-biome"
    const val RULE_BLOCK_SOUND_TYPE = "forge1122-189.block.sound-type"
    const val RULE_BLOCK_ACTIVATED = "forge1122-189.block.on-block-activated"
    const val RULE_WORLDGEN_SIGNATURE = "forge1122-189.worldgen.generate-signature"

    const val RULE_REFUSE_OFFHAND = "forge1122-189.refusal.offhand"
    const val RULE_REFUSE_ADVANCEMENTS = "forge1122-189.refusal.advancements"
    const val RULE_REFUSE_LOOT_TABLES = "forge1122-189.refusal.loot-tables"
    const val RULE_REFUSE_FORGE_ENERGY = "forge1122-189.refusal.forge-energy"
    const val RULE_REFUSE_REMOVED_VANILLA = "forge1122-189.refusal.removed-vanilla-api"
    const val RULE_REFUSE_SOUND_EVENTS = "forge1122-189.refusal.sound-events"
    const val RULE_REFUSE_CONFIG_ANNOTATION = "forge1122-189.refusal.config-annotation"
    const val RULE_REFUSE_REGISTRY_EVENT = "forge1122-189.refusal.registry-event"
    const val RULE_REFUSE_FLUID_CAPABILITY = "forge1122-189.refusal.fluid-capability"
    const val RULE_REFUSE_NON_NULL_LIST = "forge1122-189.refusal.non-null-list"
    const val RULE_REFUSE_ACTION_RESULT = "forge1122-189.refusal.action-result"

    val REGISTERED_RULE_IDS = setOf(
        RULE_MOD_MCVERSION,
        RULE_PLAYER_SEND_MESSAGE,
        RULE_ITEMSTACK_EMPTY,
        RULE_ITEMSTACK_COUNT,
        RULE_WORLD_GET_BIOME,
        RULE_BLOCK_SOUND_TYPE,
        RULE_BLOCK_ACTIVATED,
        RULE_WORLDGEN_SIGNATURE,
        RULE_REFUSE_OFFHAND,
        RULE_REFUSE_ADVANCEMENTS,
        RULE_REFUSE_LOOT_TABLES,
        RULE_REFUSE_FORGE_ENERGY,
        RULE_REFUSE_REMOVED_VANILLA,
        RULE_REFUSE_SOUND_EVENTS,
        RULE_REFUSE_CONFIG_ANNOTATION,
        RULE_REFUSE_REGISTRY_EVENT,
        RULE_REFUSE_FLUID_CAPABILITY,
        RULE_REFUSE_NON_NULL_LIST,
        RULE_REFUSE_ACTION_RESULT,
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
    ): Output {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        var modified = false

        // 1. Fail-closed checks across imports AND full AST (FQN + wildcard + direct usages)
        checkUnsupportedApisAcrossAst(relFile, cu, sdkContext, refusals)

        // 2. @Mod(acceptedMinecraftVersions = "...") -> "[1.8.9]"
        if (rewriteModAnnotation(relFile, cu, changes)) modified = true

        // 3. EntityPlayer#sendMessage(ITextComponent) -> addChatMessage(IChatComponent)
        if (rewritePlayerSendMessage(relFile, cu, sdkContext, changes)) modified = true

        // 4. ItemStack.EMPTY, isEmpty(), getCount(), setCount(), grow(), shrink()
        if (rewriteItemStackApis(relFile, cu, sdkContext, changes, refusals)) modified = true

        // 5. World#getBiome(BlockPos) -> getBiomeGenForCoords(BlockPos)
        if (rewriteWorldGetBiome(relFile, cu, sdkContext, changes)) modified = true

        // 6. Block#setSoundType(...) -> setStepSound(...)
        if (rewriteBlockSetSoundType(relFile, cu, sdkContext, changes)) modified = true

        // 7. Block#onBlockActivated 9-param (EnumHand) -> 8-param when hand is unused
        if (rewriteBlockOnBlockActivated(relFile, cu, sdkContext, changes, refusals)) modified = true

        // 8. IWorldGenerator#generate(..., IChunkGenerator, IChunkProvider) -> (..., IChunkProvider, IChunkProvider)
        if (rewriteWorldGeneratorSignature(relFile, cu, sdkContext, changes)) modified = true

        return Output(modified, changes, refusals)
    }

    private fun checkUnsupportedApisAcrossAst(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        refusals: MutableList<RuleRefusal>,
    ) {
        val targetIndex = sdkContext.targetIndex
        val seenRefusalKeys = hashSetOf<Triple<String, Int, String>>()

        fun emitAbsent(ruleId: String, line: Int, symbol: String, category: RefusalCategory, detail: String) {
            if (seenRefusalKeys.add(Triple(ruleId, line, symbol))) {
                refusals += Forge1122BackportNameResolution.refusal(ruleId, relFile, line, category, detail)
            }
        }

        fun checkQualifiedSymbol(fqnRaw: String, line: Int, isWildcardPkg: Boolean = false) {
            val fqn = fqnRaw.replace('$', '.')
            // 1. Removed 1.9-1.12 packages
            for ((pkgPrefix, ruleId) in Forge1122BackportMappings.REMOVED_VANILLA_PACKAGES) {
                if (fqn.startsWith(pkgPrefix) || (isWildcardPkg && "$fqn." == pkgPrefix)) {
                    emitAbsent(
                        ruleId, line, fqn, RefusalCategory.MISSING_TARGET_SDK,
                        "1.12.2 API '$fqn' does not exist in Forge 1.8.9",
                    )
                    return
                }
            }
            // 2. Absent 1.9-1.12 specific types (exact or nested like RegistryEvent.Register, Config.Comment, Mod.EventBusSubscriber)
            for ((absentFqn, ruleId) in Forge1122BackportMappings.ABSENT_API_TYPES) {
                if (fqn == absentFqn || fqn.startsWith("$absentFqn.")) {
                    if (targetIndex == null || !targetIndex.hasSourceOrBinary(absentFqn)) {
                        val cat = if (ruleId == RULE_REFUSE_CONFIG_ANNOTATION || ruleId == RULE_REFUSE_REGISTRY_EVENT) {
                            RefusalCategory.UNSUPPORTED_LOADER_API
                        } else if (ruleId == RULE_REFUSE_OFFHAND) {
                            RefusalCategory.NON_LOSSLESS_FEATURE
                        } else {
                            RefusalCategory.MISSING_TARGET_SDK
                        }
                        emitAbsent(
                            ruleId, line, absentFqn, cat,
                            "1.9-1.12 API '$fqn' does not exist in Forge 1.8.9 and has no lossless automatic backport",
                        )
                    }
                    return
                }
            }
        }

        // Collect wildcard packages & simple->fqn map from imports for resolving wildcard-imported absent types
        val wildcardPackages = cu.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }.toSet()
        val explicitImports = cu.imports.filter { !it.isStatic && !it.isAsterisk }
            .associate { it.nameAsString.substringAfterLast('.') to it.nameAsString }
        val staticWildcards = cu.imports.filter { it.isStatic && it.isAsterisk }.map { it.nameAsString }.toSet()
        val staticExplicit = cu.imports.filter { it.isStatic && !it.isAsterisk }
            .associate { it.nameAsString.substringAfterLast('.') to it.nameAsString }

        fun resolveTypeNameCandidates(rawName: String, node: com.github.javaparser.ast.Node): List<String> {
            val out = mutableListOf<String>()
            if ('.' in rawName) {
                out += rawName
                val head = rawName.substringBefore('.')
                val tail = rawName.substringAfter('.')
                explicitImports[head]?.let { out += "$it.$tail" }
                for (pkg in wildcardPackages) out += "$pkg.$rawName"
            } else {
                if (!Forge1122BackportNameResolution.hasLexicalTypeShadow(node, rawName)) {
                    explicitImports[rawName]?.let { out += it }
                    for (pkg in wildcardPackages) out += "$pkg.$rawName"
                }
            }
            return out
        }

        // A. Imports (explicit, static, and wildcard)
        for (imp in cu.imports) {
            val line = imp.begin.map { it.line }.orElse(1)
            val name = imp.nameAsString
            if (imp.isStatic && !imp.isAsterisk) {
                checkQualifiedSymbol(name.substringBeforeLast('.', name), line)
                if (name == "net.minecraft.util.EnumHand.OFF_HAND" || name == "net.minecraft.inventory.EntityEquipmentSlot.OFFHAND") {
                    emitAbsent(
                        RULE_REFUSE_OFFHAND, line, name, RefusalCategory.NON_LOSSLESS_FEATURE,
                        "Static import of offhand constant '$name' has no 1.8.9 equivalent",
                    )
                }
            } else {
                checkQualifiedSymbol(name, line, isWildcardPkg = imp.isAsterisk)
            }
        }

        // B. AST ClassOrInterfaceType (catches FQN without import AND wildcard-imported absent types!)
        for (typeNode in cu.findAll(ClassOrInterfaceType::class.java)) {
            if (typeNode.parentNode.orElse(null) is ClassOrInterfaceType) continue
            val line = typeNode.begin.map { it.line }.orElse(1)
            val resolved = runCatching { typeNode.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (resolved != null) {
                checkQualifiedSymbol(resolved, line)
            }
            for (cand in resolveTypeNameCandidates(typeNode.nameWithScope, typeNode)) {
                checkQualifiedSymbol(cand, line)
            }
        }

        // C. AST Annotations (catches `@net.minecraftforge.common.config.Config`, `@Config` under wildcard, `@Mod.EventBusSubscriber`)
        for (ann in cu.findAll(AnnotationExpr::class.java)) {
            val line = ann.begin.map { it.line }.orElse(1)
            val resolved = runCatching { ann.resolve().qualifiedName }.getOrNull()
            if (resolved != null) {
                checkQualifiedSymbol(resolved, line)
            }
            for (cand in resolveTypeNameCandidates(ann.nameAsString, ann)) {
                checkQualifiedSymbol(cand, line)
            }
        }

        // D. AST FieldAccessExpr (catches FQN static accesses like `net.minecraft.init.SoundEvents.BLOCK_ANVIL_LAND`, `EnumHand.OFF_HAND`, etc.)
        for (fa in cu.findAll(FieldAccessExpr::class.java)) {
            val line = fa.begin.map { it.line }.orElse(1)
            val fullText = fa.toString()
            val scopeStr = fa.scope.toString()
            val name = fa.nameAsString
            if (fullText.startsWith("net.minecraft.") || fullText.startsWith("net.minecraftforge.")) {
                checkQualifiedSymbol(fullText, line)
                checkQualifiedSymbol(scopeStr, line)
            }
            val resolvedScope = Forge1122TypeAndMemberRewriters.resolveOwnerType(fa.scope)
            if (resolvedScope != null) {
                checkQualifiedSymbol(resolvedScope, line)
            }
            for (cand in resolveTypeNameCandidates(scopeStr, fa)) {
                checkQualifiedSymbol(cand, line)
            }
            if ((name == "OFF_HAND" && (scopeStr == "EnumHand" || scopeStr == "net.minecraft.util.EnumHand" || resolvedScope == "net.minecraft.util.EnumHand")) ||
                (name == "OFFHAND" && (scopeStr == "EntityEquipmentSlot" || scopeStr == "net.minecraft.inventory.EntityEquipmentSlot" || resolvedScope == "net.minecraft.inventory.EntityEquipmentSlot"))
            ) {
                emitAbsent(
                    RULE_REFUSE_OFFHAND, line, "$scopeStr.$name", RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Dual-wielding offhand reference '$fa' cannot be losslessly lowered to Minecraft 1.8.9 (single hand only)",
                )
            }
        }

        // E. AST NameExpr (catches static-imported OFF_HAND/OFFHAND and wildcard-imported absent static owners)
        for (nameExpr in cu.findAll(NameExpr::class.java)) {
            val line = nameExpr.begin.map { it.line }.orElse(1)
            val ident = nameExpr.nameAsString
            if (Forge1122BackportNameResolution.isLocalParameterOrField(nameExpr, ident)) continue
            if (ident == "OFF_HAND" && ("net.minecraft.util.EnumHand" in staticWildcards || staticExplicit[ident] == "net.minecraft.util.EnumHand.OFF_HAND")) {
                emitAbsent(
                    RULE_REFUSE_OFFHAND, line, "EnumHand.OFF_HAND", RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Static-imported EnumHand.OFF_HAND cannot be losslessly lowered to Minecraft 1.8.9",
                )
            }
            if (ident == "OFFHAND" && ("net.minecraft.inventory.EntityEquipmentSlot" in staticWildcards || staticExplicit[ident] == "net.minecraft.inventory.EntityEquipmentSlot.OFFHAND")) {
                emitAbsent(
                    RULE_REFUSE_OFFHAND, line, "EntityEquipmentSlot.OFFHAND", RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Static-imported EntityEquipmentSlot.OFFHAND cannot be losslessly lowered to Minecraft 1.8.9",
                )
            }
            val parent = nameExpr.parentNode.orElse(null)
            val isTypeQualifier = (parent is FieldAccessExpr && parent.scope === nameExpr) ||
                (parent is MethodCallExpr && parent.scope.orElse(null) === nameExpr)
            if (isTypeQualifier) {
                for (cand in resolveTypeNameCandidates(ident, nameExpr)) {
                    checkQualifiedSymbol(cand, line)
                }
            }
        }

        // F. Direct offhand method calls (`getHeldItemOffhand`)
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getHeldItemOffhand") {
                val srcIdx = sdkContext.sourceIndex
                val scope = call.scope.orElse(null)
                val isLiving = when {
                    srcIdx == null -> true
                    scope != null -> Forge1122TypeAndMemberRewriters.isSdkSubtype(scope, cu, srcIdx, "net.minecraft.entity.EntityLivingBase")
                    else -> "net.minecraft.entity.EntityLivingBase" in Forge1122TypeAndMemberRewriters.resolveEnclosingSdkAncestors(cu, call, srcIdx)
                }
                if (isLiving) {
                    emitAbsent(
                        RULE_REFUSE_OFFHAND,
                        call.begin.map { it.line }.orElse(1),
                        "getHeldItemOffhand",
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "EntityLivingBase#getHeldItemOffhand() has no 1.8.9 equivalent (offhand added in 1.9)",
                    )
                }
            }
        }
    }

    private fun rewriteModAnnotation(
        relFile: Path,
        cu: CompilationUnit,
        changes: MutableList<Change>,
    ): Boolean {
        val importsFmlMod = cu.imports.any {
            !it.isStatic && (it.nameAsString == "net.minecraftforge.fml.common.Mod" ||
                (it.isAsterisk && it.nameAsString == "net.minecraftforge.fml.common"))
        }
        var modified = false
        for (ann in cu.findAll(NormalAnnotationExpr::class.java)) {
            val isModAnn = ann.nameAsString == "net.minecraftforge.fml.common.Mod" ||
                (ann.nameAsString == "Mod" && importsFmlMod)
            if (!isModAnn) continue
            val verPair = ann.pairs.firstOrNull { it.nameAsString == "acceptedMinecraftVersions" } ?: continue
            val lit = verPair.value as? StringLiteralExpr ?: continue
            val prev = lit.asString()
            if ("1.12" in prev && "1.8.9" !in prev) {
                lit.replace(StringLiteralExpr("[1.8.9]"))
                changes += Change(
                    relFile, ann.begin.map { it.line }.orElse(1),
                    "Update @Mod acceptedMinecraftVersions to [1.8.9]",
                    prev, "[1.8.9]", Confidence.HIGH, RULE_MOD_MCVERSION,
                )
                modified = true
            }
        }
        return modified
    }

    private fun rewritePlayerSendMessage(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        if (targetIndex.findMethodByArity("net.minecraft.command.ICommandSender", "addChatMessage", 1).isEmpty()) return false
        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "sendMessage" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null)
            val isSender = if (scope != null) {
                Forge1122TypeAndMemberRewriters.isSdkSubtype(scope, cu, sourceIndex, "net.minecraft.command.ICommandSender")
            } else {
                "net.minecraft.command.ICommandSender" in Forge1122TypeAndMemberRewriters.resolveEnclosingSdkAncestors(cu, call, sourceIndex)
            }
            if (!isSender) continue
            val before = call.toString()
            call.setName("addChatMessage")
            changes += Change(
                relFile, call.begin.map { it.line }.orElse(1),
                "Rewrite ICommandSender#sendMessage -> addChatMessage for Forge 1.8.9",
                before, call.toString(), Confidence.HIGH, RULE_PLAYER_SEND_MESSAGE,
            )
            modified = true
        }
        return modified
    }

    private fun rewriteItemStackApis(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        if (targetIndex.visibleField("net.minecraft.item.ItemStack", "stackSize") == null) return false
        var modified = false

        fun isItemStackExpr(expr: Expression): Boolean =
            Forge1122TypeAndMemberRewriters.isSdkSubtype(expr, cu, sourceIndex, "net.minecraft.item.ItemStack")

        // 1. ItemStack.EMPTY -> null
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "EMPTY") continue
            val scopeStr = fa.scope.toString()
            val owner = Forge1122TypeAndMemberRewriters.resolveOwnerType(fa.scope)
            val isItemStackOwner = owner == "net.minecraft.item.ItemStack" ||
                (scopeStr == "ItemStack" && cu.imports.any { !it.isStatic && it.nameAsString == "net.minecraft.item.ItemStack" })
            if (!isItemStackOwner) continue
            val parent = fa.parentNode.orElse(null)
            val line = fa.begin.map { it.line }.orElse(1)
            if ((parent is MethodCallExpr && parent.scope.orElse(null) === fa) ||
                (parent is FieldAccessExpr && parent.scope === fa)
            ) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_ITEMSTACK_EMPTY, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Direct dereference of ItemStack.EMPTY ('$parent') cannot be rewritten to null without NPE",
                )
                continue
            }
            val before = fa.toString()
            fa.replace(NullLiteralExpr())
            changes += Change(
                relFile, line,
                "Rewrite ItemStack.EMPTY -> null for 1.8.9 nullable ItemStack model",
                before, "null", Confidence.HIGH, RULE_ITEMSTACK_EMPTY,
            )
            modified = true
        }

        // 2. stack.isEmpty(), getCount(), setCount(), grow(), shrink()
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = call.scope.orElse(null) ?: continue
            if (!isItemStackExpr(scope)) continue
            val line = call.begin.map { it.line }.orElse(1)
            when (call.nameAsString) {
                "isEmpty" -> if (call.arguments.isEmpty()) {
                    val parent = call.parentNode.orElse(null)
                    if (parent is UnaryExpr && parent.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
                        val before = parent.toString()
                        val replacement = EnclosedExpr(BinaryExpr(scope.clone(), NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS))
                        parent.replace(replacement)
                        changes += Change(
                            relFile, line,
                            "Rewrite !ItemStack#isEmpty() -> (stack != null)",
                            before, replacement.toString(), Confidence.HIGH, RULE_ITEMSTACK_EMPTY,
                        )
                        modified = true
                    } else {
                        val before = call.toString()
                        val replacement = EnclosedExpr(BinaryExpr(scope.clone(), NullLiteralExpr(), BinaryExpr.Operator.EQUALS))
                        call.replace(replacement)
                        changes += Change(
                            relFile, line,
                            "Rewrite ItemStack#isEmpty() -> (stack == null)",
                            before, replacement.toString(), Confidence.HIGH, RULE_ITEMSTACK_EMPTY,
                        )
                        modified = true
                    }
                }
                "getCount" -> if (call.arguments.isEmpty()) {
                    val before = call.toString()
                    val replacement = FieldAccessExpr(scope.clone(), "stackSize")
                    call.replace(replacement)
                    changes += Change(
                        relFile, line,
                        "Rewrite ItemStack#getCount() -> stackSize",
                        before, replacement.toString(), Confidence.HIGH, RULE_ITEMSTACK_COUNT,
                    )
                    modified = true
                }
                "setCount", "grow", "shrink" -> if (call.arguments.size == 1) {
                    val parent = call.parentNode.orElse(null)
                    if (parent !is ExpressionStmt) {
                        refusals += Forge1122BackportNameResolution.refusal(
                            RULE_ITEMSTACK_COUNT, relFile, line,
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "ItemStack#${call.nameAsString} outside statement context cannot be rewritten cleanly to assignment",
                        )
                        continue
                    }
                    val op = when (call.nameAsString) {
                        "setCount" -> AssignExpr.Operator.ASSIGN
                        "grow" -> AssignExpr.Operator.PLUS
                        else -> AssignExpr.Operator.MINUS
                    }
                    val before = call.toString()
                    val replacement = AssignExpr(FieldAccessExpr(scope.clone(), "stackSize"), call.getArgument(0).clone(), op)
                    call.replace(replacement)
                    changes += Change(
                        relFile, line,
                        "Rewrite ItemStack#${call.nameAsString} -> stackSize assignment",
                        before, replacement.toString(), Confidence.HIGH, RULE_ITEMSTACK_COUNT,
                    )
                    modified = true
                }
            }
        }
        return modified
    }

    private fun rewriteWorldGetBiome(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        if (targetIndex.findMethodByArity("net.minecraft.world.World", "getBiomeGenForCoords", 1).isEmpty()) return false
        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "getBiome" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null)
            val isBlockAccess = if (scope != null) {
                Forge1122TypeAndMemberRewriters.isSdkSubtype(scope, cu, sourceIndex, "net.minecraft.world.IBlockAccess")
            } else {
                "net.minecraft.world.IBlockAccess" in Forge1122TypeAndMemberRewriters.resolveEnclosingSdkAncestors(cu, call, sourceIndex)
            }
            if (!isBlockAccess) continue
            val before = call.toString()
            call.setName("getBiomeGenForCoords")
            changes += Change(
                relFile, call.begin.map { it.line }.orElse(1),
                "Rewrite World#getBiome(BlockPos) -> getBiomeGenForCoords(BlockPos)",
                before, call.toString(), Confidence.HIGH, RULE_WORLD_GET_BIOME,
            )
            modified = true
        }
        return modified
    }

    private fun rewriteBlockSetSoundType(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        if (targetIndex.findMethodByArity("net.minecraft.block.Block", "setStepSound", 1).isEmpty()) return false
        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "setSoundType" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null)
            val isBlock = if (scope != null) {
                Forge1122TypeAndMemberRewriters.isSdkSubtype(scope, cu, sourceIndex, "net.minecraft.block.Block")
            } else {
                "net.minecraft.block.Block" in Forge1122TypeAndMemberRewriters.resolveEnclosingSdkAncestors(cu, call, sourceIndex)
            }
            if (!isBlock) continue
            val before = call.toString()
            call.setName("setStepSound")
            changes += Change(
                relFile, call.begin.map { it.line }.orElse(1),
                "Rewrite Block#setSoundType -> setStepSound for Forge 1.8.9",
                before, call.toString(), Confidence.HIGH, RULE_BLOCK_SOUND_TYPE,
            )
            modified = true
        }
        return modified
    }

    private fun rewriteBlockOnBlockActivated(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        var modified = false
        for (decl in cu.findAll(MethodDeclaration::class.java).toList()) {
            if (decl.nameAsString != "onBlockActivated" || decl.parameters.size != 9) continue
            val handParam = decl.getParameter(4)
            if (handParam.type.asString().substringAfterLast('.') != "EnumHand") continue
            val encl = decl.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val isBlockSubclass = "net.minecraft.block.Block" in
                Forge1122TypeAndMemberRewriters.resolveClassSdkAncestors(cu, encl, sourceIndex)
            if (!isBlockSubclass) continue
            val line = decl.begin.map { it.line }.orElse(1)
            val handName = handParam.nameAsString
            val body = decl.body.orElse(null)
            val usedInBody = body?.findAll(NameExpr::class.java)?.any { it.nameAsString == handName } == true
            if (usedInBody) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_BLOCK_ACTIVATED, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Block#onBlockActivated uses EnumHand parameter '$handName' which does not exist in 1.8.9",
                )
                continue
            }
            decl.parameters.removeAt(4)
            changes += Change(
                relFile, line,
                "Drop unused EnumHand parameter from Block#onBlockActivated for 1.8.9 8-arg signature",
                "onBlockActivated(..., EnumHand $handName, ...)",
                "onBlockActivated(World, BlockPos, IBlockState, EntityPlayer, EnumFacing, float, float, float)",
                Confidence.HIGH, RULE_BLOCK_ACTIVATED,
            )
            modified = true
        }
        if (modified && cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "EnumHand" } &&
            cu.findAll(NameExpr::class.java).none { it.nameAsString == "EnumHand" }
        ) {
            cu.imports.filter { !it.isStatic && it.nameAsString == "net.minecraft.util.EnumHand" }.forEach { it.remove() }
        }
        return modified
    }

    private fun rewriteWorldGeneratorSignature(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val targetIndex = sdkContext.targetIndex ?: return false
        if (!targetIndex.has("net.minecraft.world.chunk.IChunkProvider")) return false
        var modified = false
        for (decl in cu.findAll(MethodDeclaration::class.java).toList()) {
            if (decl.nameAsString != "generate" || decl.parameters.size != 6) continue
            val genParam = decl.getParameter(4)
            if (genParam.type.asString().substringAfterLast('.') != "IChunkGenerator") continue
            val encl = decl.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val implsWorldGen = Forge1122TypeAndMemberRewriters.resolveDirectSupertypes(cu, encl).any {
                it == "net.minecraftforge.fml.common.IWorldGenerator" || it.endsWith(".IWorldGenerator")
            }
            if (!implsWorldGen) continue
            val line = decl.begin.map { it.line }.orElse(1)
            genParam.setType(StaticJavaParser.parseClassOrInterfaceType("IChunkProvider"))
            Forge1122TypeAndMemberRewriters.ensureImport(cu, "net.minecraft.world.chunk.IChunkProvider")
            changes += Change(
                relFile, line,
                "Rewrite IWorldGenerator#generate param 5 from IChunkGenerator -> IChunkProvider for Forge 1.8.9",
                "IChunkGenerator", "IChunkProvider", Confidence.HIGH, RULE_WORLDGEN_SIGNATURE,
            )
            modified = true
        }
        if (modified && cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "IChunkGenerator" }) {
            cu.imports.filter { !it.isStatic && it.nameAsString == "net.minecraft.world.gen.IChunkGenerator" }
                .forEach { it.remove() }
        }
        return modified
    }
}

package com.modporter.rules.forge1122to189

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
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
 * Refuses 1.9-1.12 features that have no provable lossless 1.8.9 equivalent
 * (offhand/dual-wielding, advancements, loot tables, Forge Energy, @Config,
 * 1.9-1.12-only vanilla entities/blocks/items, unlowered SoundEvent/RegistryEvent).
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

        // 1. Fail-closed checks for 1.9-1.12-only APIs with no lossless 1.8.9 mapping
        checkUnsupportedImportsAndUses(relFile, cu, sdkContext, refusals)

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

    private fun checkUnsupportedImportsAndUses(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        refusals: MutableList<RuleRefusal>,
    ) {
        val targetIndex = sdkContext.targetIndex
        for (imp in cu.imports) {
            val name = imp.nameAsString
            val line = imp.begin.map { it.line }.orElse(1)
            for ((pkgPrefix, ruleId) in Forge1122BackportMappings.REMOVED_VANILLA_PACKAGES) {
                if (name.startsWith(pkgPrefix) || (imp.isAsterisk && "$name." == pkgPrefix)) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        ruleId, relFile, line,
                        RefusalCategory.MISSING_TARGET_SDK,
                        "1.12.2 package '$name' does not exist in Forge 1.8.9",
                    )
                }
            }
            if (name in Forge1122BackportMappings.REMOVED_VANILLA_TYPES) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_REFUSE_REMOVED_VANILLA, relFile, line,
                    RefusalCategory.MISSING_TARGET_SDK,
                    "1.9-1.12 vanilla type '$name' does not exist in Forge 1.8.9",
                )
            }
            if (name == "net.minecraft.util.SoundEvent" || name == "net.minecraft.init.SoundEvents" || name == "net.minecraft.util.SoundCategory") {
                if (targetIndex == null || !targetIndex.hasSourceOrBinary(name)) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_REFUSE_SOUND_EVENTS, relFile, line,
                        RefusalCategory.MISSING_TARGET_SDK,
                        "1.9+ SoundEvent API '$name' is not present in Forge 1.8.9 and has no lossless automatic mapping",
                    )
                }
            }
            if (name == "net.minecraftforge.common.config.Config" || name.startsWith("net.minecraftforge.common.config.Config.")) {
                if (targetIndex == null || !targetIndex.hasSourceOrBinary("net.minecraftforge.common.config.Config")) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Forge @Config annotation ('$name') does not exist in Forge 1.8.9",
                    )
                }
            }
            if (name == "net.minecraftforge.event.RegistryEvent" ||
                name.startsWith("net.minecraftforge.event.RegistryEvent.") ||
                name == "net.minecraftforge.client.event.ModelRegistryEvent"
            ) {
                if (targetIndex == null || !targetIndex.hasSourceOrBinary(name.substringBeforeLast('.'))) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_REFUSE_REGISTRY_EVENT, relFile, line,
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Forge 1.12.2 registry event '$name' does not exist in Forge 1.8.9",
                    )
                }
            }
        }

        // Direct offhand usages (EnumHand.OFF_HAND, EntityEquipmentSlot.OFFHAND, getHeldItemOffhand)
        for (fa in cu.findAll(FieldAccessExpr::class.java)) {
            val line = fa.begin.map { it.line }.orElse(1)
            val name = fa.nameAsString
            val scope = fa.scope.toString()
            if ((name == "OFF_HAND" && (scope == "EnumHand" || scope == "net.minecraft.util.EnumHand")) ||
                (name == "OFFHAND" && (scope == "EntityEquipmentSlot" || scope == "net.minecraft.inventory.EntityEquipmentSlot"))
            ) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_REFUSE_OFFHAND, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Dual-wielding offhand reference '$fa' cannot be losslessly lowered to Minecraft 1.8.9 (single hand only)",
                )
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getHeldItemOffhand") {
                val owner = call.scope.map { Forge1122TypeAndMemberRewriters.resolveOwnerType(it) }.orElse(null)
                val srcIdx = sdkContext.sourceIndex
                if (owner == null || srcIdx == null || srcIdx.isSubtype(owner, "net.minecraft.entity.EntityLivingBase")) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_REFUSE_OFFHAND, relFile, call.begin.map { it.line }.orElse(1),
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

        fun isItemStackExpr(expr: Expression): Boolean {
            val owner = Forge1122TypeAndMemberRewriters.resolveOwnerType(expr) ?: return false
            val binary = sourceIndex.resolveBinaryName(owner) ?: return false
            return sourceIndex.isSubtype(binary, "net.minecraft.item.ItemStack")
        }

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
            val isBlockSubclass = Forge1122TypeAndMemberRewriters.resolveDirectSupertypes(cu, encl).any { sup ->
                val bin = sourceIndex.resolveBinaryName(sup)
                bin != null && sourceIndex.isSubtype(bin, "net.minecraft.block.Block")
            }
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
        // Remove unused EnumHand import if no EnumHand references remain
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

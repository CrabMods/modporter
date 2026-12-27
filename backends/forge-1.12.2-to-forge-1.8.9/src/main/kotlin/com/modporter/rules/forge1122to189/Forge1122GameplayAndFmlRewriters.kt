package com.modporter.rules.forge1122to189

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.DoubleLiteralExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.VoidType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.ProjectTypeIndex
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.RefusalCategory
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.TargetRefMode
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
    const val RULE_STRIP_MCP_NULLABILITY = "forge1122-189.annotation.mcp-nonnull"
    const val RULE_ICOMMAND_BRIDGE = "forge1122-189.command.icommand-189"
    const val RULE_MOD_GUI_FACTORY = "forge1122-189.fml.mod-gui-factory"
    const val RULE_ITEM_CREATOR_MODID = "forge1122-189.item.creator-modid"
    const val RULE_GUI_WIDGET_SIGNATURES = "forge1122-189.gui.widget-signatures"
    const val RULE_NBT_WRITE_VOID = "forge1122-189.nbt.write-to-nbt-void"
    const val RULE_VEC3I_GET_DISTANCE = "forge1122-189.math.vec3i-get-distance"
    const val RULE_PLAYER_INTERACT_SUBEVENT = "forge1122-189.event.player-interact-subevent"
    const val RULE_REFLECTION_HELPER = "forge1122-189.fml.reflection-helper"
    const val RULE_ENTITY_CHANGE_DIMENSION = "forge1122-189.entity.change-dimension"
    const val RULE_RENDER_MANAGER_ENTITY = "forge1122-189.client.render-manager-entity"
    const val RULE_NET_HANDLER_DISCONNECT = "forge1122-189.network.disconnect-text"
    const val RULE_BYTEBUF_WRITE_CHAR_SEQUENCE = "forge1122-189.network.bytebuf-write-char-sequence"
    const val RULE_ENTITY_CACHED_UUID_STRING = "forge1122-189.entity.cached-uuid-string"
    const val RULE_PLAYER_ARMOR_INVENTORY_LIST = "forge1122-189.player.armor-inventory-list"
    const val RULE_PLAYER_ADD_ITEMSTACK = "forge1122-189.player.add-itemstack-to-inventory"
    const val RULE_ITEM_TOOLTIP_FLAGS = "forge1122-189.event.item-tooltip-flags"
    const val RULE_FMLLOG_GET_LOGGER = "forge1122-189.fml.fmllog-get-logger"
    const val RULE_POTION_EFFECT_CTOR = "forge1122-189.potion.potion-effect-ctor"
    const val RULE_ENTITY_VIEW_RENDER_STATE = "forge1122-189.event.entity-view-render-state"
    const val RULE_GL_STATE_MANAGER_FOG_MODE = "forge1122-189.client.gl-fog-mode"
    const val RULE_GL_STATE_MANAGER_BLEND_FACTOR = "forge1122-189.client.gl-blend-factor"
    const val RULE_REFUSE_ASM_COREMOD = "forge1122-189.refusal.asm-coremod"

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
        RULE_STRIP_MCP_NULLABILITY,
        RULE_ICOMMAND_BRIDGE,
        RULE_MOD_GUI_FACTORY,
        RULE_ITEM_CREATOR_MODID,
        RULE_GUI_WIDGET_SIGNATURES,
        RULE_NBT_WRITE_VOID,
        RULE_VEC3I_GET_DISTANCE,
        RULE_PLAYER_INTERACT_SUBEVENT,
        RULE_REFLECTION_HELPER,
        RULE_ENTITY_CHANGE_DIMENSION,
        RULE_RENDER_MANAGER_ENTITY,
        RULE_NET_HANDLER_DISCONNECT,
        RULE_BYTEBUF_WRITE_CHAR_SEQUENCE,
        RULE_ENTITY_CACHED_UUID_STRING,
        RULE_PLAYER_ARMOR_INVENTORY_LIST,
        RULE_PLAYER_ADD_ITEMSTACK,
        RULE_ITEM_TOOLTIP_FLAGS,
        RULE_FMLLOG_GET_LOGGER,
        RULE_POTION_EFFECT_CTOR,
        RULE_ENTITY_VIEW_RENDER_STATE,
        RULE_GL_STATE_MANAGER_FOG_MODE,
        RULE_GL_STATE_MANAGER_BLEND_FACTOR,
        RULE_REFUSE_ASM_COREMOD,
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
        projectIndex: ProjectTypeIndex? = null,
        runAbsentApiScan: Boolean = true,
    ): Output {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        var modified = false

        // 1. Fail-closed checks across imports AND full AST (FQN + wildcard + direct usages)
        if (runAbsentApiScan) {
            checkUnsupportedApisAcrossAst(relFile, cu, sdkContext, refusals)
        }

        // 2. @Mod(acceptedMinecraftVersions = "...") -> "[1.8.9]" and strip compile-only @mcp.MethodsReturnNonnullByDefault
        if (rewriteModAnnotation(relFile, cu, changes)) modified = true
        if (stripMcpNullabilityAnnotation(relFile, cu, sdkContext, changes)) modified = true

        // 3. EntityPlayer#sendMessage(ITextComponent) / sendStatusMessage(msg, false) -> addChatMessage(IChatComponent)
        if (rewritePlayerSendMessage(relFile, cu, sdkContext, changes, refusals)) modified = true

        // 4. ItemStack.EMPTY, isEmpty(), getCount(), setCount(), grow(), shrink() & Item#getCreatorModId
        if (rewriteItemStackApis(relFile, cu, sdkContext, changes, refusals)) modified = true
        if (rewriteItemCreatorModId(relFile, cu, sdkContext, changes, refusals)) modified = true

        // 5. World#getBiome(BlockPos) -> getBiomeGenForCoords(BlockPos)
        if (rewriteWorldGetBiome(relFile, cu, sdkContext, changes)) modified = true

        // 6. Block#setSoundType(...) -> setStepSound(...)
        if (rewriteBlockSetSoundType(relFile, cu, sdkContext, changes)) modified = true

        // 7. Block#onBlockActivated 9-param (EnumHand) -> 8-param when hand is unused
        if (rewriteBlockOnBlockActivated(relFile, cu, sdkContext, changes, refusals)) modified = true

        // 8. IWorldGenerator#generate(..., IChunkGenerator, IChunkProvider) -> (..., IChunkProvider, IChunkProvider)
        if (rewriteWorldGeneratorSignature(relFile, cu, sdkContext, changes)) modified = true

        // 9. ICommand 1.12.2 (MinecraftServer param) -> 1.8.9, IModGuiFactory, GUI widget signatures, TileEntity/WorldSavedData#writeToNBT -> void, Vec3i#getDistance, and PlayerInteractEvent subevents
        if (rewriteICommandMethods(relFile, cu, sdkContext, changes, refusals)) modified = true
        if (rewriteModGuiFactory(relFile, cu, sdkContext, changes, refusals)) modified = true
        if (rewriteGuiWidgetSignatures(relFile, cu, sdkContext, changes, refusals)) modified = true
        if (rewriteWriteToNbtVoid(relFile, cu, sdkContext, changes, refusals)) modified = true
        if (rewriteVec3iGetDistance(relFile, cu, sdkContext, changes)) modified = true
        if (rewritePlayerInteractSubevents(relFile, cu, sdkContext, projectIndex, changes, refusals)) modified = true
        if (rewriteReflectionHelperCalls(relFile, cu, sdkContext, changes, refusals)) modified = true
        if (rewriteReturnSignatureMethodCalls(relFile, cu, sdkContext, changes, refusals)) modified = true
        if (rewriteNetHandlerDisconnect(relFile, cu, sdkContext, changes, refusals)) modified = true
        if (rewriteByteBufWriteCharSequence(relFile, cu, sdkContext, changes, refusals)) modified = true
        if (rewriteEntityCachedUniqueIdString(relFile, cu, sdkContext, changes)) modified = true
        if (rewritePlayerArmorInventoryList(relFile, cu, sdkContext, changes)) modified = true
        if (rewritePlayerAddItemStackToInventory(relFile, cu, sdkContext, changes)) modified = true
        if (rewriteItemTooltipFlags(relFile, cu, sdkContext, changes)) modified = true
        if (rewriteFmlLogField(relFile, cu, sdkContext, changes)) modified = true
        if (rewritePotionEffectConstructors(relFile, cu, sdkContext, changes, refusals)) modified = true
        if (rewriteEntityViewRenderState(relFile, cu, sdkContext, changes)) modified = true
        if (rewriteGlStateManagerFogMode(relFile, cu, sdkContext, changes)) modified = true
        if (rewriteGlStateManagerBlendFactors(relFile, cu, sdkContext, changes)) modified = true

        return Output(modified, changes, refusals)
    }

    fun checkUnsupportedApis(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
    ): List<RuleRefusal> {
        val refusals = mutableListOf<RuleRefusal>()
        checkUnsupportedApisAcrossAst(relFile, cu, sdkContext, refusals)
        return refusals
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
            // 1b. 1.12.2 ASM coremods (patch 1.12.2 bytecode/obf internals directly; non-lossless across MC versions)
            if (fqn == "net.minecraftforge.fml.relauncher.IFMLLoadingPlugin" ||
                fqn.startsWith("net.minecraftforge.fml.relauncher.IFMLLoadingPlugin.") ||
                fqn == "net.minecraft.launchwrapper.IClassTransformer"
            ) {
                emitAbsent(
                    RULE_REFUSE_ASM_COREMOD, line, fqn, RefusalCategory.NON_LOSSLESS_FEATURE,
                    "1.12.2 ASM coremod interface '$fqn' patches 1.12.2 bytecode directly and cannot be losslessly backported to 1.8.9",
                )
                return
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

        // B. AST ClassOrInterfaceType (catches FQN without import, generic type args, AND wildcard-imported absent types!)
        for (typeNode in cu.findAll(ClassOrInterfaceType::class.java)) {
            val pt = typeNode.parentNode.orElse(null) as? ClassOrInterfaceType
            if (pt != null && pt.scope.orElse(null) === typeNode) continue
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
            val line = ann.begin.map { it.line }.orElse(1)
            val verPair = ann.pairs.firstOrNull { it.nameAsString == "acceptedMinecraftVersions" }
            val verLit = verPair?.value as? StringLiteralExpr
            if (verLit != null) {
                val prev = verLit.asString()
                if ("1.12" in prev && "1.8.9" !in prev) {
                    verLit.replace(StringLiteralExpr("[1.8.9]"))
                    changes += Change(
                        relFile, line,
                        "Update @Mod acceptedMinecraftVersions to [1.8.9]",
                        prev, "[1.8.9]", Confidence.HIGH, RULE_MOD_MCVERSION,
                    )
                    modified = true
                }
            }
            // Forge 1.8.9 modid is case-sensitive "Forge" (1.12.2 lowercased it to "forge"); clamp 12.x-14.x Forge bounds to 11.15.1.2318
            val depPair = ann.pairs.firstOrNull { it.nameAsString == "dependencies" }
            val depLits = depPair?.value?.let { v ->
                if (v is StringLiteralExpr) listOf(v) else v.findAll(StringLiteralExpr::class.java)
            }.orEmpty()
            for (depLit in depLits) {
                val prevDep = depLit.asString()
                val fixedDep = Regex("""(\b(?:required-)?(?:after|before):)forge(\b|@)""")
                    .replace(prevDep) { m -> "${m.groupValues[1]}Forge${m.groupValues[2]}" }
                    .let { s ->
                        Regex("""(\bForge@\[)(?:12|13|14)\.\d+\.\d+\.\d+""")
                            .replace(s) { m -> "${m.groupValues[1]}11.15.1.2318" }
                    }
                if (fixedDep != prevDep) {
                    depLit.replace(StringLiteralExpr(fixedDep))
                    changes += Change(
                        relFile, line,
                        "Rewrite @Mod dependencies Forge modid casing and 1.9-1.12 version bound for Forge 1.8.9",
                        prevDep, fixedDep, Confidence.HIGH, RULE_MOD_MCVERSION,
                    )
                    modified = true
                }
            }
        }
        return modified
    }

    private fun stripMcpNullabilityAnnotation(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val targetIndex = sdkContext.targetIndex ?: return false
        if (targetIndex.has("mcp.MethodsReturnNonnullByDefault")) return false
        val importsMcp = cu.imports.any { !it.isStatic && it.nameAsString == "mcp.MethodsReturnNonnullByDefault" }
        var modified = false
        for (ann in cu.findAll(AnnotationExpr::class.java).toList()) {
            val name = ann.nameAsString
            if (name == "mcp.MethodsReturnNonnullByDefault" || (name == "MethodsReturnNonnullByDefault" && importsMcp)) {
                val line = ann.begin.map { it.line }.orElse(1)
                ann.remove()
                changes += Change(
                    relFile, line,
                    "Remove compile-time-only @mcp.MethodsReturnNonnullByDefault absent in Forge 1.8.9",
                    "@$name", "", Confidence.HIGH, RULE_STRIP_MCP_NULLABILITY,
                )
                modified = true
            }
        }
        for (imp in cu.imports.toList()) {
            if (!imp.isStatic && imp.nameAsString == "mcp.MethodsReturnNonnullByDefault") {
                val line = imp.begin.map { it.line }.orElse(1)
                imp.remove()
                changes += Change(
                    relFile, line,
                    "Remove import mcp.MethodsReturnNonnullByDefault absent in Forge 1.8.9",
                    "import mcp.MethodsReturnNonnullByDefault;", "", Confidence.HIGH, RULE_STRIP_MCP_NULLABILITY,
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
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        if (targetIndex.findMethodByArity("net.minecraft.command.ICommandSender", "addChatMessage", 1).isEmpty()) return false
        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = call.scope.orElse(null)
            if (call.nameAsString == "sendMessage" && call.arguments.size == 1) {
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
            } else if (call.nameAsString == "sendStatusMessage" && call.arguments.size == 2) {
                val isPlayer = if (scope != null) {
                    Forge1122TypeAndMemberRewriters.isSdkSubtype(scope, cu, sourceIndex, "net.minecraft.entity.player.EntityPlayer")
                } else {
                    "net.minecraft.entity.player.EntityPlayer" in Forge1122TypeAndMemberRewriters.resolveEnclosingSdkAncestors(cu, call, sourceIndex)
                }
                if (!isPlayer) continue
                val line = call.begin.map { it.line }.orElse(1)
                val actionBarArg = call.getArgument(1)
                if (actionBarArg is BooleanLiteralExpr && !actionBarArg.value) {
                    val before = call.toString()
                    call.setName("addChatMessage")
                    call.arguments.removeAt(1)
                    changes += Change(
                        relFile, line,
                        "Rewrite EntityPlayer#sendStatusMessage(msg, false) -> addChatMessage(msg) for Forge 1.8.9",
                        before, call.toString(), Confidence.HIGH, RULE_PLAYER_SEND_MESSAGE,
                    )
                    modified = true
                } else {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_PLAYER_SEND_MESSAGE, relFile, line,
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "EntityPlayer#sendStatusMessage with actionBar=$actionBarArg cannot be losslessly lowered to addChatMessage in 1.8.9",
                    )
                }
            }
        }
        return modified
    }

    private fun rewriteItemCreatorModId(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        val hasFindUid = targetIndex.publicMethod(
            "net.minecraftforge.fml.common.registry.GameRegistry",
            "findUniqueIdentifierFor",
            "(Lnet/minecraft/item/Item;)",
        ) != null
        if (!hasFindUid) return false
        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "getCreatorModId" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null)
            val isItem = if (scope != null) {
                Forge1122TypeAndMemberRewriters.isSdkSubtype(scope, cu, sourceIndex, "net.minecraft.item.Item")
            } else {
                "net.minecraft.item.Item" in Forge1122TypeAndMemberRewriters.resolveEnclosingSdkAncestors(cu, call, sourceIndex)
            }
            if (!isItem) continue
            val line = call.begin.map { it.line }.orElse(1)
            val receiver: Expression = scope ?: ThisExpr()
            val arg0: Expression = call.getArgument(0)
            if (!isSideEffectFreeExpr(receiver)) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_ITEM_CREATOR_MODID, relFile, line,
                    RefusalCategory.EVALUATION_ORDER_UNSAFE,
                    "Item#getCreatorModId receiver '$receiver' may have side effects and cannot be duplicated safely for null-checked GameRegistry lookup",
                )
                continue
            }
            if (!isSideEffectFreeExpr(arg0)) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_ITEM_CREATOR_MODID, relFile, line,
                    RefusalCategory.EVALUATION_ORDER_UNSAFE,
                    "Item#getCreatorModId argument '$arg0' may have side effects and cannot be dropped safely when lowering to GameRegistry.findUniqueIdentifierFor",
                )
                continue
            }
            val before = call.toString()
            val recvText = receiver.toString()
            val exprText = "(net.minecraftforge.fml.common.registry.GameRegistry.findUniqueIdentifierFor($recvText) == null ? null : net.minecraftforge.fml.common.registry.GameRegistry.findUniqueIdentifierFor($recvText).modId)"
            val replacement = StaticJavaParser.parseExpression<Expression>(exprText)
            call.replace(replacement)
            changes += Change(
                relFile, line,
                "Rewrite Item#getCreatorModId -> GameRegistry.findUniqueIdentifierFor($recvText).modId for Forge 1.8.9",
                before, replacement.toString(), Confidence.HIGH, RULE_ITEM_CREATOR_MODID,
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
        if (targetIndex.publicField("net.minecraft.item.ItemStack", "stackSize") == null) return false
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

    private fun rewriteICommandMethods(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        val hasGetServer = targetIndex.publicMethod("net.minecraft.server.MinecraftServer", "getServer", "()") != null
        var modified = false
        val mapping = mapOf(
            ("execute" to 3) to "processCommand",
            ("checkPermission" to 2) to "canCommandSenderUseCommand",
            ("getTabCompletions" to 4) to "addTabCompletionOptions",
        )
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            if ("net.minecraft.command.ICommand" !in Forge1122TypeAndMemberRewriters.resolveClassSdkAncestors(cu, cls, sourceIndex)) {
                continue
            }
            for (decl in cls.methods.toList()) {
                val targetName = mapping[decl.nameAsString to decl.parameters.size] ?: continue
                val firstParam = decl.getParameter(0)
                if (firstParam.type.asString().substringAfterLast('.') != "MinecraftServer") continue
                val line = decl.begin.map { it.line }.orElse(1)
                val targetArity = decl.parameters.size - 1
                val existing189 = cls.methods.any { other ->
                    other !== decl && other.nameAsString == targetName && other.parameters.size == targetArity
                }
                val body = decl.body.orElse(null)
                val serverParamName = firstParam.nameAsString
                val usesServerDirect = body?.findAll(NameExpr::class.java)?.any { it.nameAsString == serverParamName } == true
                if (existing189) {
                    val isBridge = body != null && body.statements.size == 1 && run {
                        val stmt = body.statements[0]
                        val call = when (stmt) {
                            is ReturnStmt -> stmt.expression.orElse(null) as? MethodCallExpr
                            is ExpressionStmt -> stmt.expression as? MethodCallExpr
                            else -> null
                        }
                        call != null && call.nameAsString == targetName && !usesServerDirect &&
                            call.scope.let { !it.isPresent || it.get() is ThisExpr }
                    }
                    if (isBridge) {
                        val oldName = decl.nameAsString
                        decl.remove()
                        changes += Change(
                            relFile, line,
                            "Remove redundant 1.12.2 ICommand bridge $oldName -> existing 1.8.9 $targetName",
                            oldName, "(removed bridge to $targetName)", Confidence.HIGH, RULE_ICOMMAND_BRIDGE,
                        )
                        modified = true
                    } else {
                        refusals += Forge1122BackportNameResolution.refusal(
                            RULE_ICOMMAND_BRIDGE, relFile, line,
                            RefusalCategory.AMBIGUOUS_TARGET,
                            "ICommand method ${decl.nameAsString} conflicts with existing $targetName in ${cls.nameAsString}",
                        )
                    }
                } else {
                    // Check if server parameter is ever mutated; if mutated, refuse fail-closed
                    val serverMutated = body?.findAll(AssignExpr::class.java)?.any {
                        (it.target as? NameExpr)?.nameAsString == serverParamName
                    } == true
                    if (serverMutated) {
                        refusals += Forge1122BackportNameResolution.refusal(
                            RULE_ICOMMAND_BRIDGE, relFile, line,
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "ICommand#${decl.nameAsString} reassigns MinecraftServer parameter '$serverParamName'",
                        )
                        continue
                    }
                    // Rewrite `super.execute/checkPermission/getTabCompletions(server, ...)` -> `super.processCommand/canCommandSenderUseCommand/addTabCompletionOptions(...)`
                    if (body != null) {
                        for (superCall in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (superCall.scope.orElse(null) is SuperExpr &&
                                superCall.nameAsString == decl.nameAsString &&
                                superCall.arguments.size == decl.parameters.size
                            ) {
                                superCall.setName(targetName)
                                superCall.arguments.removeAt(0)
                            }
                        }
                    }
                    val remainingServerRefs = body?.findAll(NameExpr::class.java)
                        ?.filter { it.nameAsString == serverParamName }.orEmpty()
                    if (remainingServerRefs.isNotEmpty() && !hasGetServer) {
                        refusals += Forge1122BackportNameResolution.refusal(
                            RULE_ICOMMAND_BRIDGE, relFile, line,
                            RefusalCategory.MISSING_TARGET_SDK,
                            "ICommand#${decl.nameAsString} uses MinecraftServer '$serverParamName' and MinecraftServer.getServer() is absent from target SDK",
                        )
                        continue
                    }
                    for (ref in remainingServerRefs) {
                        ref.replace(StaticJavaParser.parseExpression("net.minecraft.server.MinecraftServer.getServer()"))
                    }
                    val oldName = decl.nameAsString
                    decl.parameters.removeAt(0)
                    decl.setName(targetName)
                    changes += Change(
                        relFile, line,
                        "Rewrite 1.12.2 ICommand#$oldName(MinecraftServer, ...) -> 1.8.9 $targetName(...)",
                        oldName, targetName, Confidence.HIGH, RULE_ICOMMAND_BRIDGE,
                    )
                    modified = true
                }
            }
        }

        // Also lower 1.12.2 static CommandBase helpers that added a leading MinecraftServer argument
        // (verified 1:1 against 1.8.9 CommandBase bytecode; requires pure server arg to avoid dropping side effects).
        val staticCmdHelpers = listOf(
            Triple("getPlayer", 3, "getPlayer" to "(Lnet/minecraft/command/ICommandSender;Ljava/lang/String;)"),
            Triple("getEntity", 3, "getEntity" to "(Lnet/minecraft/command/ICommandSender;Ljava/lang/String;)"),
            Triple("getEntity", 4, "getEntity" to "(Lnet/minecraft/command/ICommandSender;Ljava/lang/String;Ljava/lang/Class;)"),
            Triple("getPlayerName", 3, "getPlayerName" to "(Lnet/minecraft/command/ICommandSender;Ljava/lang/String;)"),
            Triple("getEntityName", 3, "getEntityName" to "(Lnet/minecraft/command/ICommandSender;Ljava/lang/String;)"),
            Triple("getEntityList", 3, "func_175763_c" to "(Lnet/minecraft/command/ICommandSender;Ljava/lang/String;)"),
        )
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            val spec = staticCmdHelpers.firstOrNull { it.first == call.nameAsString && it.second == call.arguments.size }
                ?: continue
            val (targetName, targetParamPrefix) = spec.third
            val tgtMethod = targetIndex.publicMethod("net.minecraft.command.CommandBase", targetName, targetParamPrefix)
                ?: continue
            val resolvedDeclOwner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
            val ownerIsCmdBase = when {
                resolvedDeclOwner != null -> resolvedDeclOwner == "net.minecraft.command.CommandBase"
                call.scope.isPresent -> {
                    val sc = call.scope.get().toString()
                    sc == "CommandBase" || sc == "net.minecraft.command.CommandBase"
                }
                else -> {
                    val encl = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    encl != null && "net.minecraft.command.CommandBase" in Forge1122TypeAndMemberRewriters.resolveClassSdkAncestors(cu, encl, sourceIndex)
                }
            }
            if (!ownerIsCmdBase) continue
            val arg0 = call.getArgument(0)
            val arg0Type = runCatching { arg0.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
            if (arg0Type != null && arg0Type != "net.minecraft.server.MinecraftServer") continue
            val line = call.begin.map { it.line }.orElse(1)
            val isPureServerArg = isSideEffectFreeExpr(arg0) ||
                (arg0 is MethodCallExpr && arg0.arguments.isEmpty() && arg0.nameAsString == "getServer" &&
                    arg0.scope.map { it.toString() == "MinecraftServer" || it.toString() == "net.minecraft.server.MinecraftServer" }.orElse(false))
            if (!isPureServerArg) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_ICOMMAND_BRIDGE, relFile, line,
                    RefusalCategory.EVALUATION_ORDER_UNSAFE,
                    "CommandBase#${call.nameAsString} MinecraftServer argument '$arg0' is not provably pure and cannot be dropped safely",
                )
                continue
            }
            val before = call.toString()
            call.arguments.removeAt(0)
            if (tgtMethod.name != call.nameAsString) call.setName(tgtMethod.name)
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 CommandBase#${spec.first}(MinecraftServer, ...) -> 1.8.9 ${tgtMethod.name}(...)",
                before, call.toString(), Confidence.HIGH, RULE_ICOMMAND_BRIDGE,
            )
            modified = true
        }

        // Also lower instance call sites to 1.12.2 ICommand#checkPermission(MinecraftServer, ICommandSender)
        // -> 1.8.9 ICommand#canCommandSenderUseCommand(ICommandSender) (strictly when server arg is pure).
        val hasTargetCanUse = targetIndex.publicMethod(
            "net.minecraft.command.ICommand",
            "canCommandSenderUseCommand",
            "(Lnet/minecraft/command/ICommandSender;)",
        ) != null
        if (hasTargetCanUse) {
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "checkPermission" || call.arguments.size != 2) continue
                val isICommandReceiver = runCatching {
                    val decl = call.resolve()
                    if (decl.isStatic || decl.numberOfParams != 2) return@runCatching false
                    val bin = sourceIndex.resolveBinaryName(decl.declaringType().qualifiedName) ?: return@runCatching false
                    sourceIndex.isSubtype(bin, "net.minecraft.command.ICommand")
                }.getOrElse {
                    val sc = call.scope.orElse(null)
                    if (sc == null || sc is ThisExpr || sc is SuperExpr) {
                        val encl = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        encl != null && "net.minecraft.command.ICommand" in Forge1122TypeAndMemberRewriters.resolveClassSdkAncestors(cu, encl, sourceIndex)
                    } else {
                        val rType = runCatching { sc.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
                        val bin = rType?.let { sourceIndex.resolveBinaryName(it) }
                        bin != null && sourceIndex.isSubtype(bin, "net.minecraft.command.ICommand")
                    }
                }
                if (!isICommandReceiver) continue
                val arg0 = call.getArgument(0)
                val line = call.begin.map { it.line }.orElse(1)
                val isPureServerArg = isSideEffectFreeExpr(arg0) ||
                    (arg0 is MethodCallExpr && arg0.arguments.isEmpty() && arg0.nameAsString == "getServer" &&
                        arg0.scope.map { it.toString() == "MinecraftServer" || it.toString() == "net.minecraft.server.MinecraftServer" }.orElse(false))
                if (!isPureServerArg) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_ICOMMAND_BRIDGE, relFile, line,
                        RefusalCategory.EVALUATION_ORDER_UNSAFE,
                        "ICommand#checkPermission MinecraftServer argument '$arg0' is not provably pure and cannot be dropped safely",
                    )
                    continue
                }
                val before = call.toString()
                call.arguments.removeAt(0)
                call.setName("canCommandSenderUseCommand")
                changes += Change(
                    relFile, line,
                    "Rewrite 1.12.2 ICommand#checkPermission(MinecraftServer, ICommandSender) -> 1.8.9 canCommandSenderUseCommand(ICommandSender)",
                    before, call.toString(), Confidence.HIGH, RULE_ICOMMAND_BRIDGE,
                )
                modified = true
            }
        }
        return modified
    }

    private fun isSideEffectFreeExpr(expr: Expression): Boolean =
        expr is NameExpr || expr is ThisExpr || expr is NullLiteralExpr || expr is com.github.javaparser.ast.expr.ClassExpr ||
            (expr is FieldAccessExpr && isSideEffectFreeExpr(expr.scope))

    /**
     * Lower Forge 1.12.2 ReflectionHelper.findMethod(Class, String, @Nullable String, Class...) and
     * ObfuscationReflectionHelper.findField(Class, String) to bytecode-verified Forge 1.8.9 equivalents,
     * verifying any SRG name against the pinned 1.8.9 mcp_stable/22 SRG->MCP table (fail-closed otherwise).
     */
    private fun rewriteReflectionHelperCalls(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val targetIndex = sdkContext.targetIndex ?: return false
        val mappings = sdkContext.mappings
        val hasRhFindMethod189 = targetIndex.publicMethod(
            "net.minecraftforge.fml.relauncher.ReflectionHelper",
            "findMethod",
            "(Ljava/lang/Class;Ljava/lang/Object;[Ljava/lang/String;[Ljava/lang/Class;)",
        ) != null
        val hasRhFindField189 = targetIndex.publicMethod(
            "net.minecraftforge.fml.relauncher.ReflectionHelper",
            "findField",
            "(Ljava/lang/Class;[Ljava/lang/String;)",
        ) != null
        val hasOrhRemap189 = targetIndex.publicMethod(
            "net.minecraftforge.fml.common.ObfuscationReflectionHelper",
            "remapFieldNames",
            "(Ljava/lang/String;[Ljava/lang/String;)",
        ) != null
        val importsRh = cu.imports.any {
            !it.isStatic && (it.nameAsString == "net.minecraftforge.fml.relauncher.ReflectionHelper" ||
                (it.isAsterisk && it.nameAsString == "net.minecraftforge.fml.relauncher"))
        }
        val importsOrh = cu.imports.any {
            !it.isStatic && (it.nameAsString == "net.minecraftforge.fml.common.ObfuscationReflectionHelper" ||
                (it.isAsterisk && it.nameAsString == "net.minecraftforge.fml.common"))
        }
        val srgMethodRe = Regex("""^func_\d+_[a-zA-Z0-9_]+$""")
        val srgFieldRe = Regex("""^field_\d+_[a-zA-Z0-9_]+$""")
        var modified = false

        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scopeStr = call.scope.map { it.toString() }.orElse("")
            val resolvedOwner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()

            // 1. ReflectionHelper.findMethod(Class<?> clazz, String methodName, @Nullable String methodObfName, Class<?>... parameterTypes)
            val isRh = resolvedOwner == "net.minecraftforge.fml.relauncher.ReflectionHelper" ||
                scopeStr == "net.minecraftforge.fml.relauncher.ReflectionHelper" ||
                (scopeStr == "ReflectionHelper" && importsRh)
            if (isRh && call.nameAsString == "findMethod" && call.arguments.size >= 3 && hasRhFindMethod189) {
                val arg1 = call.getArgument(1)
                val arg2 = call.getArgument(2)
                val is1122Signature = arg1 is StringLiteralExpr && (arg2 is StringLiteralExpr || arg2 is NullLiteralExpr)
                if (is1122Signature) {
                    val line = call.begin.map { it.line }.orElse(1)
                    val mcpName = (arg1 as StringLiteralExpr).asString()
                    val obfName = (arg2 as? StringLiteralExpr)?.asString()
                    if (obfName != null && srgMethodRe.matches(obfName) && obfName !in mappings.srgToMcpMethods) {
                        refusals += Forge1122BackportNameResolution.refusal(
                            RULE_REFLECTION_HELPER, relFile, line,
                            RefusalCategory.MISSING_TARGET_SDK,
                            "ReflectionHelper.findMethod SRG name '$obfName' is not present in pinned Forge 1.8.9 mcp_stable/22 mappings",
                        )
                        continue
                    }
                    val namesArr = if (obfName != null && obfName.isNotEmpty() && obfName != mcpName) {
                        "new String[] { \"${escapeJava(mcpName)}\", \"${escapeJava(obfName)}\" }"
                    } else {
                        "new String[] { \"${escapeJava(mcpName)}\" }"
                    }
                    val before = call.toString()
                    val tailArgs = (3 until call.arguments.size).map { call.getArgument(it).toString() }
                    val newArgs = mutableListOf(call.getArgument(0).toString(), "null", namesArr)
                    newArgs += tailArgs
                    val replacement = StaticJavaParser.parseExpression<Expression>(
                        "${call.scope.map { "$it." }.orElse("")}findMethod(${newArgs.joinToString(", ")})"
                    )
                    call.replace(replacement)
                    changes += Change(
                        relFile, line,
                        "Rewrite 1.12.2 ReflectionHelper.findMethod(Class, String, String, ...) -> 1.8.9 ReflectionHelper.findMethod(Class, null, String[], ...)",
                        before, replacement.toString(), Confidence.HIGH, RULE_REFLECTION_HELPER,
                    )
                    modified = true
                    continue
                }
            }

            // 2. ObfuscationReflectionHelper.findField(Class<?> clazz, String srgFieldName)
            val isOrh = resolvedOwner == "net.minecraftforge.fml.common.ObfuscationReflectionHelper" ||
                scopeStr == "net.minecraftforge.fml.common.ObfuscationReflectionHelper" ||
                (scopeStr == "ObfuscationReflectionHelper" && importsOrh)
            if (isOrh && call.nameAsString == "findField" && call.arguments.size == 2 && hasRhFindField189 && hasOrhRemap189) {
                val line = call.begin.map { it.line }.orElse(1)
                val clsArg = call.getArgument(0)
                val nameArg = call.getArgument(1)
                if (!isSideEffectFreeExpr(clsArg)) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_REFLECTION_HELPER, relFile, line,
                        RefusalCategory.EVALUATION_ORDER_UNSAFE,
                        "ObfuscationReflectionHelper.findField class argument '$clsArg' is not provably pure",
                    )
                    continue
                }
                val srgLit = (nameArg as? StringLiteralExpr)?.asString()
                if (srgLit == null || !srgFieldRe.matches(srgLit) || srgLit !in mappings.srgToMcpFields) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_REFLECTION_HELPER, relFile, line,
                        RefusalCategory.MISSING_TARGET_SDK,
                        "ObfuscationReflectionHelper.findField field '$nameArg' is not a verified Forge 1.8.9 mcp_stable/22 SRG field",
                    )
                    continue
                }
                val mcp189 = mappings.srgToMcpFields.getValue(srgLit)
                val before = call.toString()
                val clsText = clsArg.toString()
                val expr = "net.minecraftforge.fml.relauncher.ReflectionHelper.findField($clsText, " +
                    "net.minecraftforge.fml.common.ObfuscationReflectionHelper.remapFieldNames($clsText.getName(), \"${escapeJava(srgLit)}\", \"${escapeJava(mcp189)}\"))"
                val replacement = StaticJavaParser.parseExpression<Expression>(expr)
                call.replace(replacement)
                changes += Change(
                    relFile, line,
                    "Rewrite 1.12.2 ObfuscationReflectionHelper.findField($clsText, \"$srgLit\") -> 1.8.9 ReflectionHelper.findField + remapFieldNames",
                    before, expr, Confidence.HIGH, RULE_REFLECTION_HELPER,
                )
                modified = true
            }
        }
        return modified
    }

    private fun escapeJava(raw: String): String =
        raw.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun rewriteModGuiFactory(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        if (targetIndex.findMethodByArity("net.minecraftforge.fml.client.IModGuiFactory", "mainConfigGuiClass", 0).isEmpty()) {
            return false
        }
        var modified = false
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            if ("net.minecraftforge.fml.client.IModGuiFactory" !in Forge1122TypeAndMemberRewriters.resolveClassSdkAncestors(cu, cls, sourceIndex)) {
                continue
            }
            val hasConfigGui = cls.methods.firstOrNull { it.nameAsString == "hasConfigGui" && it.parameters.isEmpty() }
            val createConfigGui = cls.methods.firstOrNull { it.nameAsString == "createConfigGui" && it.parameters.size == 1 }
            if (hasConfigGui == null && createConfigGui == null) continue
            val line = (createConfigGui ?: hasConfigGui)!!.begin.map { it.line }.orElse(1)

            // Verify trivial `return new SomeGui(parent);` pattern; refuse custom factories fail-closed
            val guiClassTypeName: String? = createConfigGui?.let { m ->
                val stmts = m.body.orElse(null)?.statements ?: return@let null
                if (stmts.size != 1) return@let null
                val ret = stmts[0] as? ReturnStmt ?: return@let null
                val ctor = ret.expression.orElse(null) as? ObjectCreationExpr ?: return@let null
                if (ctor.anonymousClassBody.isPresent) return@let null
                val parentParamName = m.getParameter(0).nameAsString
                if (ctor.arguments.size == 1 && (ctor.getArgument(0) as? NameExpr)?.nameAsString == parentParamName) {
                    ctor.type.nameWithScope
                } else null
            }
            val hasIsFalse = hasConfigGui?.body?.orElse(null)?.statements?.singleOrNull()
                ?.let { (it as? ReturnStmt)?.expression?.orElse(null) as? BooleanLiteralExpr }
                ?.value == false

            if (guiClassTypeName == null && !hasIsFalse) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_MOD_GUI_FACTORY, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Custom IModGuiFactory#createConfigGui in ${cls.nameAsString} cannot be losslessly lowered to 1.8.9 mainConfigGuiClass()",
                )
                continue
            }

            hasConfigGui?.remove()
            createConfigGui?.remove()
            val returnExpr = if (hasIsFalse) "null" else "$guiClassTypeName.class"
            if (cls.methods.none { it.nameAsString == "mainConfigGuiClass" && it.parameters.isEmpty() }) {
                val mainGuiMethod = StaticJavaParser.parseBodyDeclaration(
                    "@Override\npublic Class<? extends GuiScreen> mainConfigGuiClass() {\n    return $returnExpr;\n}",
                ).asMethodDeclaration()
                cls.addMember(mainGuiMethod)
                Forge1122TypeAndMemberRewriters.ensureImport(cu, "net.minecraft.client.gui.GuiScreen")
            }
            if (cls.methods.none { it.nameAsString == "getHandlerFor" && it.parameters.size == 1 }) {
                val runtimeCats = cls.methods.firstOrNull { it.nameAsString == "runtimeGuiCategories" && it.parameters.isEmpty() }
                val returnsNull = runtimeCats?.body?.orElse(null)?.statements?.singleOrNull()
                    ?.let { (it as? ReturnStmt)?.expression?.orElse(null) is NullLiteralExpr } == true
                if (!returnsNull && runtimeCats != null) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_MOD_GUI_FACTORY, relFile, line,
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "IModGuiFactory#${cls.nameAsString} implements non-null runtimeGuiCategories() without a 1.8.9 getHandlerFor implementation",
                    )
                    continue
                }
                val handlerMethod = StaticJavaParser.parseBodyDeclaration(
                    "@Override\npublic RuntimeOptionGuiHandler getHandlerFor(RuntimeOptionCategoryElement element) {\n    return null;\n}",
                ).asMethodDeclaration()
                cls.addMember(handlerMethod)
            }
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 IModGuiFactory (hasConfigGui/createConfigGui) -> 1.8.9 mainConfigGuiClass/getHandlerFor",
                "createConfigGui", "mainConfigGuiClass -> $returnExpr", Confidence.HIGH, RULE_MOD_GUI_FACTORY,
            )
            modified = true
        }
        return modified
    }

    private fun rewriteGuiWidgetSignatures(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        var modified = false

        // 1. GuiButton#drawButton(Minecraft, int, int, float) -> 3-arg drawButton(Minecraft, int, int) in 1.8.9
        if (targetIndex.findMethod("net.minecraft.client.gui.GuiButton", "drawButton", "(Lnet/minecraft/client/Minecraft;II)") != null) {
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "drawButton" || call.arguments.size != 4) continue
                val scope = call.scope.orElse(null)
                val isBtn = if (scope != null) {
                    Forge1122TypeAndMemberRewriters.isSdkSubtype(scope, cu, sourceIndex, "net.minecraft.client.gui.GuiButton")
                } else {
                    "net.minecraft.client.gui.GuiButton" in Forge1122TypeAndMemberRewriters.resolveEnclosingSdkAncestors(cu, call, sourceIndex)
                }
                if (!isBtn) continue
                val line = call.begin.map { it.line }.orElse(1)
                val partialArg = call.getArgument(3)
                val pureArg = partialArg is DoubleLiteralExpr || partialArg is IntegerLiteralExpr || partialArg is NameExpr
                if (!pureArg) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_GUI_WIDGET_SIGNATURES, relFile, line,
                        RefusalCategory.EVALUATION_ORDER_UNSAFE,
                        "GuiButton#drawButton 4th argument '$partialArg' may have side effects and cannot be dropped for 1.8.9 3-arg drawButton",
                    )
                    continue
                }
                val before = call.toString()
                call.arguments.removeAt(3)
                changes += Change(
                    relFile, line,
                    "Drop 1.12.2 partialTicks argument from GuiButton#drawButton for 1.8.9 3-arg signature",
                    before, call.toString(), Confidence.HIGH, RULE_GUI_WIDGET_SIGNATURES,
                )
                modified = true
            }

            // 1b. GuiButton#drawButton(Minecraft, int, int, float) subclass overrides -> 3-arg override in 1.8.9
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                if ("net.minecraft.client.gui.GuiButton" !in Forge1122TypeAndMemberRewriters.resolveClassSdkAncestors(cu, cls, sourceIndex)) {
                    continue
                }
                for (decl in cls.methods.toList()) {
                    if (decl.nameAsString != "drawButton" || decl.parameters.size != 4) continue
                    if (decl.getParameter(3).type.asString() != "float") continue
                    val line = decl.begin.map { it.line }.orElse(1)
                    val ptName = decl.getParameter(3).nameAsString
                    val body = decl.body.orElse(null)
                    val usesPt = body?.findAll(NameExpr::class.java)?.any { it.nameAsString == ptName } == true
                    val has3Arg = cls.methods.any { other ->
                        other !== decl && other.nameAsString == "drawButton" && other.parameters.size == 3
                    }
                    if (has3Arg) {
                        val isBridge = body != null && body.statements.size == 1 &&
                            (body.statements[0] as? ExpressionStmt)?.expression?.let { expr ->
                                expr is MethodCallExpr && expr.nameAsString == "drawButton" && expr.arguments.size == 3 && !usesPt
                            } == true
                        if (isBridge) {
                            decl.remove()
                            changes += Change(
                                relFile, line,
                                "Remove redundant 1.12.2 4-arg GuiButton#drawButton bridge",
                                "drawButton(4 args)", "(removed bridge to 3-arg drawButton)", Confidence.HIGH, RULE_GUI_WIDGET_SIGNATURES,
                            )
                            modified = true
                        } else {
                            refusals += Forge1122BackportNameResolution.refusal(
                                RULE_GUI_WIDGET_SIGNATURES, relFile, line,
                                RefusalCategory.AMBIGUOUS_TARGET,
                                "GuiButton#drawButton(4 args) conflicts with existing 3-arg drawButton in ${cls.nameAsString}",
                            )
                        }
                    } else if (!usesPt) {
                        decl.parameters.removeAt(3)
                        changes += Change(
                            relFile, line,
                            "Drop unused partialTicks parameter from GuiButton#drawButton override for 1.8.9 3-arg signature",
                            "drawButton(4 args)", "drawButton(3 args)", Confidence.HIGH, RULE_GUI_WIDGET_SIGNATURES,
                        )
                        modified = true
                    } else {
                        refusals += Forge1122BackportNameResolution.refusal(
                            RULE_GUI_WIDGET_SIGNATURES, relFile, line,
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "GuiButton#drawButton override uses 1.12.2 partialTicks parameter '$ptName' which does not exist in 1.8.9",
                        )
                    }
                }
            }
        }

        // 2. IGuiListEntry#drawEntry(9 args ending in float) -> 8 args in 1.8.9 (prune redundant bridge or drop unused partialTicks)
        if (targetIndex.findMethodByArity("net.minecraft.client.gui.GuiListExtended\$IGuiListEntry", "drawEntry", 8).isNotEmpty()) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                if ("net.minecraft.client.gui.GuiListExtended\$IGuiListEntry" !in Forge1122TypeAndMemberRewriters.resolveClassSdkAncestors(cu, cls, sourceIndex)) {
                    continue
                }
                for (decl in cls.methods.toList()) {
                    if (decl.nameAsString != "drawEntry" || decl.parameters.size != 9) continue
                    if (decl.getParameter(8).type.asString() != "float") continue
                    val line = decl.begin.map { it.line }.orElse(1)
                    val ptName = decl.getParameter(8).nameAsString
                    val body = decl.body.orElse(null)
                    val usesPt = body?.findAll(NameExpr::class.java)?.any { it.nameAsString == ptName } == true
                    val has8Arg = cls.methods.any { other ->
                        other !== decl && other.nameAsString == "drawEntry" && other.parameters.size == 8
                    }
                    if (has8Arg) {
                        val isBridge = body != null && body.statements.size == 1 &&
                            (body.statements[0] as? ExpressionStmt)?.expression?.let { expr ->
                                expr is MethodCallExpr && expr.nameAsString == "drawEntry" && expr.arguments.size == 8 && !usesPt
                            } == true
                        if (isBridge) {
                            decl.remove()
                            changes += Change(
                                relFile, line,
                                "Remove redundant 1.12.2 9-arg IGuiListEntry#drawEntry bridge",
                                "drawEntry(9 args)", "(removed bridge to 8-arg drawEntry)", Confidence.HIGH, RULE_GUI_WIDGET_SIGNATURES,
                            )
                            modified = true
                        } else {
                            refusals += Forge1122BackportNameResolution.refusal(
                                RULE_GUI_WIDGET_SIGNATURES, relFile, line,
                                RefusalCategory.AMBIGUOUS_TARGET,
                                "IGuiListEntry#drawEntry(9 args) conflicts with existing 8-arg drawEntry in ${cls.nameAsString}",
                            )
                        }
                    } else if (!usesPt) {
                        decl.parameters.removeAt(8)
                        changes += Change(
                            relFile, line,
                            "Drop unused partialTicks parameter from IGuiListEntry#drawEntry for 1.8.9 8-arg signature",
                            "drawEntry(9 args)", "drawEntry(8 args)", Confidence.HIGH, RULE_GUI_WIDGET_SIGNATURES,
                        )
                        modified = true
                    } else {
                        refusals += Forge1122BackportNameResolution.refusal(
                            RULE_GUI_WIDGET_SIGNATURES, relFile, line,
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "IGuiListEntry#drawEntry uses 1.12.2 partialTicks parameter '$ptName' which does not exist in 1.8.9",
                        )
                    }
                }
            }
        }

        // 3. GuiSlot#drawSlot(int, int, int, int, int, int, float) -> 6-arg drawSlot(int, int, int, int, int, int) in 1.8.9
        if (targetIndex.findMethod("net.minecraft.client.gui.GuiSlot", "drawSlot", "(IIIIII)") != null) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                if ("net.minecraft.client.gui.GuiSlot" !in Forge1122TypeAndMemberRewriters.resolveClassSdkAncestors(cu, cls, sourceIndex)) {
                    continue
                }
                for (decl in cls.methods.toList()) {
                    if (decl.nameAsString != "drawSlot" || decl.parameters.size != 7) continue
                    if (decl.getParameter(6).type.asString() != "float") continue
                    val line = decl.begin.map { it.line }.orElse(1)
                    val ptName = decl.getParameter(6).nameAsString
                    val body = decl.body.orElse(null)
                    val usesPt = body?.findAll(NameExpr::class.java)?.any { it.nameAsString == ptName } == true
                    val has6Arg = cls.methods.any { other ->
                        other !== decl && other.nameAsString == "drawSlot" && other.parameters.size == 6
                    }
                    if (has6Arg) {
                        val isBridge = body != null && body.statements.size == 1 &&
                            (body.statements[0] as? ExpressionStmt)?.expression?.let { expr ->
                                expr is MethodCallExpr && expr.nameAsString == "drawSlot" && expr.arguments.size == 6 && !usesPt
                            } == true
                        if (isBridge) {
                            decl.remove()
                            changes += Change(
                                relFile, line,
                                "Remove redundant 1.12.2 7-arg GuiSlot#drawSlot bridge",
                                "drawSlot(7 args)", "(removed bridge to 6-arg drawSlot)", Confidence.HIGH, RULE_GUI_WIDGET_SIGNATURES,
                            )
                            modified = true
                        } else {
                            refusals += Forge1122BackportNameResolution.refusal(
                                RULE_GUI_WIDGET_SIGNATURES, relFile, line,
                                RefusalCategory.AMBIGUOUS_TARGET,
                                "GuiSlot#drawSlot(7 args) conflicts with existing 6-arg drawSlot in ${cls.nameAsString}",
                            )
                        }
                    } else if (!usesPt) {
                        decl.parameters.removeAt(6)
                        changes += Change(
                            relFile, line,
                            "Drop unused partialTicks parameter from GuiSlot#drawSlot override for 1.8.9 6-arg signature",
                            "drawSlot(7 args)", "drawSlot(6 args)", Confidence.HIGH, RULE_GUI_WIDGET_SIGNATURES,
                        )
                        modified = true
                    } else {
                        refusals += Forge1122BackportNameResolution.refusal(
                            RULE_GUI_WIDGET_SIGNATURES, relFile, line,
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "GuiSlot#drawSlot override uses 1.12.2 partialTicks parameter '$ptName' which does not exist in 1.8.9",
                        )
                    }
                }
            }
        }
        return modified
    }

    /**
     * Rewrites 1.12.2 `NBTTagCompound writeToNBT(NBTTagCompound compound)` on `TileEntity` / `WorldSavedData`
     * subclasses to 1.8.9 `void writeToNBT(NBTTagCompound compound)` when every return statement returns
     * the parameter directly (and `super.writeToNBT(compound)` return values are unused). Refuses fail-closed
     * if a non-parameter value is returned.
     */
    private fun rewriteWriteToNbtVoid(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        val eligibleOwners = listOf(
            "net.minecraft.tileentity.TileEntity",
            "net.minecraft.world.WorldSavedData",
        ).filter { owner ->
            targetIndex.findMethod(owner, "writeToNBT", "(Lnet/minecraft/nbt/NBTTagCompound;)")?.desc?.endsWith(")V") == true
        }.toSet()
        if (eligibleOwners.isEmpty()) return false

        var modified = false
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            val ancestors = Forge1122TypeAndMemberRewriters.resolveClassSdkAncestors(cu, cls, sourceIndex)
            if (ancestors.none { it in eligibleOwners }) continue
            for (decl in cls.methods.toList()) {
                if (decl.nameAsString != "writeToNBT" || decl.parameters.size != 1) continue
                if (decl.type.asString().substringAfterLast('.') != "NBTTagCompound") continue
                if (decl.getParameter(0).type.asString().substringAfterLast('.') != "NBTTagCompound") continue
                val line = decl.begin.map { it.line }.orElse(1)
                val paramName = decl.getParameter(0).nameAsString
                val body = decl.body.orElse(null) ?: continue

                // Collect return statements belonging strictly to this method (stopping at LambdaExpr / nested class / nested method boundaries)
                fun belongsDirectlyToDecl(ret: ReturnStmt): Boolean {
                    var cur: Node? = ret.parentNode.orElse(null)
                    while (cur != null) {
                        if (cur === decl) return true
                        if (cur is LambdaExpr || cur is MethodDeclaration || cur is ClassOrInterfaceDeclaration ||
                            (cur is ObjectCreationExpr && cur.anonymousClassBody.isPresent)
                        ) {
                            return false
                        }
                        cur = cur.parentNode.orElse(null)
                    }
                    return false
                }
                val returns = body.findAll(ReturnStmt::class.java).filter { belongsDirectlyToDecl(it) }
                val validReturns = returns.all { ret ->
                    val expr = ret.expression.orElse(null)
                    (expr is NameExpr && expr.nameAsString == paramName) ||
                        (expr is MethodCallExpr && expr.scope.orElse(null) is SuperExpr && expr.nameAsString == "writeToNBT")
                }
                if (!validReturns) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_NBT_WRITE_VOID, relFile, line,
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "writeToNBT(NBTTagCompound) in ${cls.nameAsString} returns an expression other than '$paramName' and cannot be losslessly lowered to 1.8.9 void",
                    )
                    continue
                }
                // Rewrite `return super.writeToNBT(compound);` preserving control-flow on early returns, and lower `return compound;`
                for (ret in returns) {
                    val expr = ret.expression.orElse(null)
                    val isFinalBodyStmt = ret.parentNode.orElse(null) === body && ret === body.statements.lastOrNull()
                    if (expr is MethodCallExpr && expr.scope.orElse(null) is SuperExpr && expr.nameAsString == "writeToNBT") {
                        val superStmt = ExpressionStmt(expr.clone())
                        if (isFinalBodyStmt) {
                            ret.replace(superStmt)
                        } else {
                            val parentBlock = ret.parentNode.orElse(null) as? BlockStmt
                            if (parentBlock != null) {
                                val idx = parentBlock.statements.indexOf(ret)
                                ret.setExpression(null)
                                if (idx >= 0) {
                                    parentBlock.statements.add(idx, superStmt)
                                }
                            } else {
                                ret.replace(BlockStmt(NodeList(superStmt, ReturnStmt())))
                            }
                        }
                    } else if (isFinalBodyStmt) {
                        ret.remove()
                    } else {
                        ret.setExpression(null)
                    }
                }
                // Also drop assignment from `super.writeToNBT(compound)` if assigned to `compound = super.writeToNBT(compound);`
                for (stmt in body.findAll(ExpressionStmt::class.java).toList()) {
                    val assign = stmt.expression as? AssignExpr ?: continue
                    val rhs = assign.value as? MethodCallExpr ?: continue
                    if (rhs.scope.orElse(null) is SuperExpr && rhs.nameAsString == "writeToNBT" &&
                        (assign.target as? NameExpr)?.nameAsString == paramName
                    ) {
                        stmt.setExpression(rhs.clone())
                    }
                }
                decl.setType(VoidType())
                changes += Change(
                    relFile, line,
                    "Rewrite 1.12.2 NBTTagCompound writeToNBT(NBTTagCompound) -> 1.8.9 void writeToNBT(NBTTagCompound)",
                    "NBTTagCompound writeToNBT", "void writeToNBT", Confidence.HIGH, RULE_NBT_WRITE_VOID,
                )
                modified = true
            }
        }

        // Refuse value-consuming call sites of TileEntity/WorldSavedData#writeToNBT(tag) (parent is not ExpressionStmt)
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "writeToNBT" || call.arguments.size != 1) continue
            if (call.parentNode.orElse(null) is ExpressionStmt) continue
            val scope = call.scope.orElse(null)
            val ancestors = if (scope != null) {
                Forge1122TypeAndMemberRewriters.resolveSdkAncestors(scope, cu, sourceIndex)
            } else {
                Forge1122TypeAndMemberRewriters.resolveEnclosingSdkAncestors(cu, call, sourceIndex)
            }
            if (ancestors.none { it in eligibleOwners }) continue
            val line = call.begin.map { it.line }.orElse(1)
            refusals += Forge1122BackportNameResolution.refusal(
                RULE_NBT_WRITE_VOID, relFile, line,
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "Call site '$call' consumes the NBTTagCompound return value of writeToNBT(NBTTagCompound), which returns void in Forge 1.8.9",
            )
        }
        return modified
    }

    /** Rewrites 1.12.2 `Vec3i#getDistance(int x, int y, int z)` -> `Math.sqrt(pos.distanceSq(x, y, z))` for 1.8.9. */
    private fun rewriteVec3iGetDistance(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        if (targetIndex.findMethod("net.minecraft.util.Vec3i", "distanceSq", "(DDD)") == null) return false
        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "getDistance" || call.arguments.size != 3) continue
            val scope = call.scope.orElse(null)
            val isVec3i = if (scope != null) {
                Forge1122TypeAndMemberRewriters.isSdkSubtype(scope, cu, sourceIndex, "net.minecraft.util.math.Vec3i")
            } else {
                "net.minecraft.util.math.Vec3i" in Forge1122TypeAndMemberRewriters.resolveEnclosingSdkAncestors(cu, call, sourceIndex)
            }
            if (!isVec3i) continue
            val line = call.begin.map { it.line }.orElse(1)
            val before = call.toString()
            val innerCall = call.clone()
            innerCall.setName("distanceSq")
            val replacement = StaticJavaParser.parseExpression<Expression>("Math.sqrt($innerCall)")
            call.replace(replacement)
            changes += Change(
                relFile, line,
                "Rewrite Vec3i#getDistance(x, y, z) -> Math.sqrt(distanceSq(x, y, z)) for Forge 1.8.9",
                before, replacement.toString(), Confidence.HIGH, RULE_VEC3I_GET_DISTANCE,
            )
            modified = true
        }
        return modified
    }

    /**
     * Lowers 1.12.2 `@SubscribeEvent` handlers taking `PlayerInteractEvent.RightClickBlock`,
     * `LeftClickBlock`, or `RightClickItem` to 1.8.9 `PlayerInteractEvent` with an early guard
     * `if (event.action != PlayerInteractEvent.Action.<ACTION>) return;`. Refuses fail-closed if
     * 1.9+-only subevent methods (`getHand`, `getItemStack`, `getHitVec`, `getUseBlock`, `getUseItem`)
     * are accessed or if the event is passed to another method expecting the 1.12.2 subtype.
     */
    private fun rewritePlayerInteractSubevents(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        projectIndex: ProjectTypeIndex?,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val targetIndex = sdkContext.targetIndex ?: return false
        if (targetIndex.publicField("net.minecraftforge.event.entity.player.PlayerInteractEvent", "action") == null) {
            return false
        }
        val hasGetHeldItem = targetIndex.publicMethod("net.minecraft.entity.player.EntityPlayer", "getCurrentEquippedItem", "()") != null
        val hasEntityInteractTarget = targetIndex.publicField("net.minecraftforge.event.entity.player.EntityInteractEvent", "target") != null
        val hasEntityWorldObj = targetIndex.publicField("net.minecraft.entity.Entity", "worldObj") != null
        val subeventToAction = mapOf(
            "RightClickBlock" to "RIGHT_CLICK_BLOCK",
            "LeftClickBlock" to "LEFT_CLICK_BLOCK",
            "RightClickItem" to "RIGHT_CLICK_AIR",
        )
        val unsupportedMethods = setOf(
            "getHand", "getItemStack", "getHitVec",
            "getUseBlock", "setUseBlock", "getUseItem", "setUseItem",
            "getCancellationResult", "setCancellationResult",
        )
        val entityInteractUnsupportedMethods = unsupportedMethods + setOf("getPos", "getFace", "getSide")
        var modified = false
        for (decl in cu.findAll(MethodDeclaration::class.java).toList()) {
            if (decl.parameters.size != 1) continue
            val hasSubscribe = decl.annotations.any { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" }
            if (!hasSubscribe) continue
            val param = decl.getParameter(0)
            val paramType = param.type as? ClassOrInterfaceType ?: continue
            val rawTypeName = paramType.nameWithScope
            val simpleSub = paramType.nameAsString
            val isEntityInteract = simpleSub == "EntityInteract"
            val actionConst = subeventToAction[simpleSub]
            if (!isEntityInteract && actionConst == null) continue
            val isPlayerInteract = rawTypeName.endsWith("PlayerInteractEvent.$simpleSub") ||
                cu.imports.any { !it.isStatic && it.nameAsString == "net.minecraftforge.event.entity.player.PlayerInteractEvent.$simpleSub" }
            if (!isPlayerInteract) continue

            val line = decl.begin.map { it.line }.orElse(1)
            val body = decl.body.orElse(null) ?: continue
            val evName = param.nameAsString

            // Check every call on `evName` for 1.9+-only subevent methods
            val forbiddenForSub = if (isEntityInteract) entityInteractUnsupportedMethods else unsupportedMethods
            var blocked = false
            for (call in body.findAll(MethodCallExpr::class.java)) {
                val scopeName = (call.scope.orElse(null) as? NameExpr)?.nameAsString
                if (scopeName == evName && call.nameAsString in forbiddenForSub) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_PLAYER_INTERACT_SUBEVENT, relFile, call.begin.map { it.line }.orElse(line),
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "PlayerInteractEvent.$simpleSub#${call.nameAsString}() has no 1.8.9 equivalent",
                    )
                    blocked = true
                }
            }
            // Refuse fail-closed if `evName` escapes receiver position (e.g. passed to a helper, assigned, returned)
            for (ne in body.findAll(NameExpr::class.java)) {
                if (ne.nameAsString != evName) continue
                val parent = ne.parentNode.orElse(null)
                val isReceiver = (parent is MethodCallExpr && parent.scope.orElse(null) === ne) ||
                    (parent is FieldAccessExpr && parent.scope === ne)
                if (!isReceiver) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_PLAYER_INTERACT_SUBEVENT, relFile, ne.begin.map { it.line }.orElse(line),
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "PlayerInteractEvent.$simpleSub parameter '$evName' escapes receiver position and cannot be proven compatible with 1.8.9",
                    )
                    blocked = true
                }
            }
            if (isEntityInteract && !hasEntityInteractTarget) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_PLAYER_INTERACT_SUBEVENT, relFile, line,
                    RefusalCategory.MISSING_TARGET_SDK,
                    "PlayerInteractEvent.EntityInteract requires EntityInteractEvent#target on target SDK",
                )
                blocked = true
            }
            if (simpleSub == "RightClickItem" && !hasGetHeldItem) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_PLAYER_INTERACT_SUBEVENT, relFile, line,
                    RefusalCategory.MISSING_TARGET_SDK,
                    "PlayerInteractEvent.RightClickItem non-empty-hand guard requires EntityPlayer#getCurrentEquippedItem() on target SDK",
                )
                blocked = true
            }
            val targetFqn = if (isEntityInteract) {
                "net.minecraftforge.event.entity.player.EntityInteractEvent"
            } else {
                "net.minecraftforge.event.entity.player.PlayerInteractEvent"
            }
            val typePlan = Forge1122BackportNameResolution.planTargetTypeRef(
                cu, param, targetFqn, projectIndex,
            )
            if (typePlan.mode == TargetRefMode.REFUSE) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_PLAYER_INTERACT_SUBEVENT, relFile, line,
                    typePlan.category ?: RefusalCategory.SHADOWED_OWNER,
                    typePlan.reason ?: "Target type $targetFqn cannot be referenced safely",
                )
                blocked = true
            }
            if (blocked) continue

            // Change parameter type to 1.8.9 target event (respecting lexical shadowing via planTargetTypeRef)
            param.setType(StaticJavaParser.parseClassOrInterfaceType(typePlan.refText))
            if (typePlan.mode == TargetRefMode.USE_SIMPLE) {
                Forge1122TypeAndMemberRewriters.ensureImport(cu, targetFqn)
            }
            if (isEntityInteract) {
                // EntityInteractEvent does not exist in 1.12.2 source SDK, so rewrite event getters directly to 1.8.9 fields here.
                for (call in body.findAll(MethodCallExpr::class.java).toList()) {
                    val scopeName = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: continue
                    if (scopeName != evName || call.arguments.isNotEmpty()) continue
                    val replacement = when (call.nameAsString) {
                        "getTarget" -> "$evName.target"
                        "getEntityPlayer" -> "$evName.entityPlayer"
                        "getEntity" -> "$evName.entity"
                        "getWorld" -> if (hasEntityWorldObj) "$evName.entityPlayer.worldObj" else null
                        else -> null
                    } ?: continue
                    call.replace(StaticJavaParser.parseExpression(replacement))
                }
                changes += Change(
                    relFile, line,
                    "Lower 1.12.2 PlayerInteractEvent.EntityInteract handler -> 1.8.9 EntityInteractEvent",
                    "PlayerInteractEvent.EntityInteract", "EntityInteractEvent", Confidence.HIGH, RULE_PLAYER_INTERACT_SUBEVENT,
                )
            } else {
                val guardText = if (simpleSub == "RightClickItem") {
                    "if ($evName.action != net.minecraftforge.event.entity.player.PlayerInteractEvent.Action.RIGHT_CLICK_AIR || $evName.entityPlayer == null || $evName.entityPlayer.getCurrentEquippedItem() == null) return;"
                } else {
                    "if ($evName.action != net.minecraftforge.event.entity.player.PlayerInteractEvent.Action.$actionConst) return;"
                }
                val guardStmt = StaticJavaParser.parseStatement(guardText)
                body.statements.add(0, guardStmt)
                changes += Change(
                    relFile, line,
                    "Lower 1.12.2 PlayerInteractEvent.$simpleSub handler -> 1.8.9 PlayerInteractEvent with Action.$actionConst guard",
                    "PlayerInteractEvent.$simpleSub", "PlayerInteractEvent (Action.$actionConst)", Confidence.HIGH, RULE_PLAYER_INTERACT_SUBEVENT,
                )
            }
            modified = true
        }
        // Clean up explicit subevent (and unused PlayerInteractEvent) imports if no longer referenced
        if (modified) {
            for (sub in subeventToAction.keys + "EntityInteract") {
                val fqn = "net.minecraftforge.event.entity.player.PlayerInteractEvent.$sub"
                if (cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == sub }) {
                    cu.imports.filter { !it.isStatic && it.nameAsString == fqn }.forEach { it.remove() }
                }
            }
            if (cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "PlayerInteractEvent" } &&
                cu.findAll(NameExpr::class.java).none { it.nameAsString == "PlayerInteractEvent" }
            ) {
                cu.imports.filter {
                    !it.isStatic && it.nameAsString == "net.minecraftforge.event.entity.player.PlayerInteractEvent"
                }.forEach { it.remove() }
            }
        }
        return modified
    }

    /**
     * SDK-verified call-site rewrites where the 1.12.2 and 1.8.9 method signatures have identical
     * parameter types but differ in return type:
     * - `Entity#changeDimension(int)` (`(I)LEntity;`) -> `Entity#travelToDimension(int)` (`(I)V`),
     *   strictly in statement position (`ExpressionStmt`); value-consuming call sites refuse fail-closed.
     * - `RenderManager#renderEntity(Entity, D, D, D, F, F, Z)` (`(...)V`) ->
     *   `RenderManager#doRenderEntity(Entity, D, D, D, F, F, Z)` (`(...)Z`), strictly lossless because
     *   the 1.12.2 method returns `void` and cannot be consumed as a value.
     */
    private fun rewriteReturnSignatureMethodCalls(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false

        // A project subclass may add an overload of the same arity, even for an implicit
        // receiver. Bind the call before changing its name or deciding it consumes a value.
        fun matchesSdkCall(
            call: MethodCallExpr,
            owner: String,
            sourceDesc: String,
            targetName: String,
            targetDesc: String,
        ): Boolean {
            val actualOwner = runCatching {
                val declaration = call.resolve()
                if (declaration.isStatic || declaration.toDescriptor() != sourceDesc) return false
                sourceIndex.resolveBinaryName(declaration.declaringType().qualifiedName)
            }.getOrNull() ?: return false
            if (!sourceIndex.isSubtype(actualOwner, owner)) return false
            return sourceIndex.declaredMethods(actualOwner).any {
                it.name == call.nameAsString && it.desc == sourceDesc && it.isPublic && !it.isStatic
            } && targetIndex.declaredMethods(owner).any {
                it.name == targetName && it.desc == targetDesc && it.isPublic && !it.isStatic
            }
        }

        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            val name = call.nameAsString
            val arity = call.arguments.size
            if (name == "changeDimension" && arity == 1) {
                if (!matchesSdkCall(
                        call, "net.minecraft.entity.Entity", "(I)Lnet/minecraft/entity/Entity;",
                        "travelToDimension", "(I)V",
                    )) continue
                val line = call.begin.map { it.line }.orElse(1)
                if (call.parentNode.orElse(null) !is ExpressionStmt) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_ENTITY_CHANGE_DIMENSION, relFile, line,
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "1.12.2 Entity#changeDimension(int) returns Entity, whereas 1.8.9 Entity#travelToDimension(int) returns void; value-consuming call '$call' cannot be backported losslessly",
                    )
                    continue
                }
                val before = call.toString()
                call.setName("travelToDimension")
                changes += Change(
                    relFile, line,
                    "Rewrite statement-position 1.12.2 Entity#changeDimension(int) -> 1.8.9 Entity#travelToDimension(int)",
                    before, call.toString(), Confidence.HIGH, RULE_ENTITY_CHANGE_DIMENSION,
                )
                modified = true
            } else if (name == "renderEntity" && arity == 7) {
                if (!matchesSdkCall(
                        call, "net.minecraft.client.renderer.entity.RenderManager", "(Lnet/minecraft/entity/Entity;DDDFFZ)V",
                        "doRenderEntity", "(Lnet/minecraft/entity/Entity;DDDFFZ)Z",
                    )) continue
                val line = call.begin.map { it.line }.orElse(1)
                val before = call.toString()
                call.setName("doRenderEntity")
                changes += Change(
                    relFile, line,
                    "Rewrite 1.12.2 RenderManager#renderEntity(7 args) -> 1.8.9 RenderManager#doRenderEntity(7 args)",
                    before, call.toString(), Confidence.HIGH, RULE_RENDER_MANAGER_ENTITY,
                )
                modified = true
            }
        }
        return modified
    }

    /**
     * SDK-verified `NetHandlerPlayServer#disconnect(ITextComponent)` -> 1.8.9
     * `NetHandlerPlayServer#kickPlayerFromServer(String)`:
     * - Strictly lossless when the argument is `new TextComponentString(msg)` (1.8.9 wraps `msg` in
     *   `new ChatComponentText(msg)` and sends `S40PacketDisconnect`).
     * - Refuses fail-closed (`NON_LOSSLESS_FEATURE`) for arbitrary `ITextComponent` values (which may
     *   carry translation keys, styles, or siblings that `kickPlayerFromServer(String)` cannot preserve).
     */
    private fun rewriteNetHandlerDisconnect(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        val owner = "net.minecraft.network.NetHandlerPlayServer"
        val srcDesc = "(Lnet/minecraft/util/text/ITextComponent;)V"
        val tgtDesc = "(Ljava/lang/String;)V"
        if (targetIndex.declaredMethods(owner).none { it.name == "kickPlayerFromServer" && it.desc == tgtDesc && it.isPublic && !it.isStatic }) {
            return false
        }

        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "disconnect" || call.arguments.size != 1) continue
            val actualOwner = runCatching {
                val decl = call.resolve()
                if (decl.isStatic || decl.toDescriptor() != srcDesc) return@runCatching null
                sourceIndex.resolveBinaryName(decl.declaringType().qualifiedName)
            }.getOrNull() ?: continue
            if (!sourceIndex.isSubtype(actualOwner, owner)) continue

            val line = call.begin.map { it.line }.orElse(1)
            val arg = call.getArgument(0)
            val unwrapped = unwrapPlainTextComponentString(arg, cu)
            if (unwrapped == null) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_NET_HANDLER_DISCONNECT, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "1.12.2 NetHandlerPlayServer#disconnect(ITextComponent) only backports losslessly to 1.8.9 kickPlayerFromServer(String) for plain `new TextComponentString(msg)`; call '$call' may lose formatting or translation",
                )
                continue
            }
            val before = call.toString()
            call.setName("kickPlayerFromServer")
            call.setArgument(0, unwrapped.clone())
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 NetHandlerPlayServer#disconnect(new TextComponentString(msg)) -> 1.8.9 kickPlayerFromServer(msg)",
                before, call.toString(), Confidence.HIGH, RULE_NET_HANDLER_DISCONNECT,
            )
            modified = true
        }
        return modified
    }

    private fun unwrapPlainTextComponentString(expr: Expression, cu: CompilationUnit): Expression? {
        val inner = if (expr is EnclosedExpr) expr.inner else expr
        val creation = inner as? ObjectCreationExpr ?: return null
        if (creation.arguments.size != 1 || creation.anonymousClassBody.isPresent) return null
        val typeName = creation.type.nameWithScope
        val isTextComponentString = typeName == "net.minecraft.util.text.TextComponentString" ||
            (typeName == "TextComponentString" && cu.imports.any {
                !it.isStatic && (it.nameAsString == "net.minecraft.util.text.TextComponentString" ||
                    (it.isAsterisk && it.nameAsString == "net.minecraft.util.text"))
            })
        if (!isTextComponentString) return null
        return creation.getArgument(0)
    }

    /**
     * SDK-verified Netty 4.1 `ByteBuf#writeCharSequence(CharSequence, Charset)` -> Netty 4.0 (1.8.9)
     * `ByteBuf#writeBytes(seq.toString().getBytes(charset))`:
     * - Strictly lossless in statement position (`ExpressionStmt`) where the `int` byte-count return is unused.
     * - Refuses fail-closed (`NON_LOSSLESS_FEATURE`) in value-consuming positions because `writeBytes(byte[])` returns `ByteBuf`.
     */
    private fun rewriteByteBufWriteCharSequence(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        val owner = "io.netty.buffer.ByteBuf"
        val srcDesc = "(Ljava/lang/CharSequence;Ljava/nio/charset/Charset;)I"
        val tgtDesc = "([B)Lio/netty/buffer/ByteBuf;"
        if (targetIndex.findMethod(owner, "writeBytes", "([B)")?.let { it.desc == tgtDesc && it.isPublic && !it.isStatic } != true) {
            return false
        }

        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "writeCharSequence" || call.arguments.size != 2) continue
            val actualOwner = runCatching {
                val decl = call.resolve()
                if (decl.isStatic || decl.toDescriptor() != srcDesc) return@runCatching null
                sourceIndex.resolveBinaryName(decl.declaringType().qualifiedName)
            }.getOrNull() ?: continue
            if (!sourceIndex.isSubtype(actualOwner, owner)) continue

            val line = call.begin.map { it.line }.orElse(1)
            if (call.parentNode.orElse(null) !is ExpressionStmt) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_BYTEBUF_WRITE_CHAR_SEQUENCE, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Netty 4.1 ByteBuf#writeCharSequence(CharSequence, Charset) returns int byte count, whereas 1.8.9 Netty 4.0 ByteBuf#writeBytes(byte[]) returns ByteBuf; value-consuming call '$call' cannot be backported losslessly",
                )
                continue
            }
            val seqArg = call.getArgument(0)
            val csArg = call.getArgument(1)
            val isAlreadyString = runCatching {
                val t = seqArg.calculateResolvedType()
                t.isReferenceType && t.asReferenceType().qualifiedName == "java.lang.String"
            }.getOrDefault(false)
            val bytesExpr = if (isAlreadyString) {
                StaticJavaParser.parseExpression<Expression>("($seqArg).getBytes($csArg)")
            } else {
                StaticJavaParser.parseExpression<Expression>("($seqArg).toString().getBytes($csArg)")
            }
            val before = call.toString()
            call.setName("writeBytes")
            call.setArguments(NodeList(bytesExpr))
            changes += Change(
                relFile, line,
                "Rewrite statement-position Netty 4.1 ByteBuf#writeCharSequence(seq, cs) -> Netty 4.0 ByteBuf#writeBytes(bytes)",
                before, call.toString(), Confidence.HIGH, RULE_BYTEBUF_WRITE_CHAR_SEQUENCE,
            )
            modified = true
        }
        return modified
    }

    /**
     * SDK-verified 1.12.2 `Entity#getCachedUniqueIdString()` (`()Ljava/lang/String;`) -> 1.8.9
     * `Entity#getUniqueID().toString()` (1.12.2 `cachedUniqueIdString` is a direct cache of
     * `entityUniqueID.toString()`, strictly lossless).
     */
    private fun rewriteEntityCachedUniqueIdString(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        val owner = "net.minecraft.entity.Entity"
        val srcDesc = "()Ljava/lang/String;"
        val tgtGetUuid = targetIndex.publicMethod(owner, "getUniqueID", "()") ?: return false
        if (tgtGetUuid.returnType != "Ljava/util/UUID;") return false

        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "getCachedUniqueIdString" || call.arguments.isNotEmpty()) continue
            val actualOwner = runCatching {
                val decl = call.resolve()
                if (decl.isStatic || decl.toDescriptor() != srcDesc) return@runCatching null
                sourceIndex.resolveBinaryName(decl.declaringType().qualifiedName)
            }.getOrNull() ?: continue
            if (!sourceIndex.isSubtype(actualOwner, owner)) continue

            val line = call.begin.map { it.line }.orElse(1)
            val before = call.toString()
            val uuidCall = call.clone().apply { setName("getUniqueID") }
            val replacement = MethodCallExpr(uuidCall, "toString")
            call.replace(replacement)
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 Entity#getCachedUniqueIdString() -> 1.8.9 Entity#getUniqueID().toString()",
                before, replacement.toString(), Confidence.HIGH, RULE_ENTITY_CACHED_UUID_STRING,
            )
            modified = true
        }
        return modified
    }

    /**
     * SDK-verified 1.12.2 `EntityPlayer#getArmorInventoryList()` (`()Ljava/lang/Iterable;`) -> 1.8.9
     * `java.util.Arrays.asList(player.getInventory())`. Both return the exact 4-slot `inventory.armorInventory`
     * in identical order; strictly restricted to `EntityPlayer` (never general `Entity`/`EntityLivingBase`).
     */
    private fun rewritePlayerArmorInventoryList(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        val playerOwner = "net.minecraft.entity.player.EntityPlayer"
        val srcDesc = "()Ljava/lang/Iterable;"
        val tgtGetInv = targetIndex.publicMethod(playerOwner, "getInventory", "()") ?: return false
        if (tgtGetInv.returnType != "[Lnet/minecraft/item/ItemStack;") return false

        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "getArmorInventoryList" || call.arguments.isNotEmpty()) continue
            val isPlayerReceiver = runCatching {
                val decl = call.resolve()
                if (decl.isStatic || decl.toDescriptor() != srcDesc) return@runCatching false
                val scope = call.scope.orElse(null)
                val recvQName = if (scope != null) {
                    scope.calculateResolvedType().asReferenceType().qualifiedName
                } else {
                    decl.declaringType().qualifiedName
                }
                val recvBin = sourceIndex.resolveBinaryName(recvQName) ?: return@runCatching false
                sourceIndex.isSubtype(recvBin, playerOwner)
            }.getOrDefault(false)
            if (!isPlayerReceiver) continue

            val line = call.begin.map { it.line }.orElse(1)
            val before = call.toString()
            val invCall = call.clone().apply { setName("getInventory") }
            val replacement = StaticJavaParser.parseExpression<Expression>("java.util.Arrays.asList($invCall)")
            call.replace(replacement)
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 EntityPlayer#getArmorInventoryList() -> 1.8.9 java.util.Arrays.asList(getInventory())",
                before, replacement.toString(), Confidence.HIGH, RULE_PLAYER_ARMOR_INVENTORY_LIST,
            )
            modified = true
        }
        return modified
    }

    /**
     * SDK-verified 1.12.2 `EntityPlayer#addItemStackToInventory(ItemStack)` (`(Lnet/minecraft/item/ItemStack;)Z`)
     * -> 1.8.9 `player.inventory.addItemStackToInventory(ItemStack)`.
     */
    private fun rewritePlayerAddItemStackToInventory(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        val playerOwner = "net.minecraft.entity.player.EntityPlayer"
        val invOwner = "net.minecraft.entity.player.InventoryPlayer"
        val desc = "(Lnet/minecraft/item/ItemStack;)Z"
        val tgtInvField = targetIndex.publicField(playerOwner, "inventory") ?: return false
        if (tgtInvField.desc != "Lnet/minecraft/entity/player/InventoryPlayer;") return false
        val tgtAddMethod = targetIndex.publicMethod(invOwner, "addItemStackToInventory", "(Lnet/minecraft/item/ItemStack;)") ?: return false
        if (tgtAddMethod.returnType != "Z") return false

        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "addItemStackToInventory" || call.arguments.size != 1) continue
            val actualOwner = runCatching {
                val decl = call.resolve()
                if (decl.isStatic || decl.toDescriptor() != desc) return@runCatching null
                sourceIndex.resolveBinaryName(decl.declaringType().qualifiedName)
            }.getOrNull() ?: continue
            if (!sourceIndex.isSubtype(actualOwner, playerOwner)) continue

            val line = call.begin.map { it.line }.orElse(1)
            val before = call.toString()
            val scope = call.scope.orElse(null)
            val newScope: Expression = if (scope != null) {
                FieldAccessExpr(scope.clone(), "inventory")
            } else {
                NameExpr("inventory")
            }
            call.setScope(newScope)
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 EntityPlayer#addItemStackToInventory(ItemStack) -> 1.8.9 inventory.addItemStackToInventory(ItemStack)",
                before, call.toString(), Confidence.HIGH, RULE_PLAYER_ADD_ITEMSTACK,
            )
            modified = true
        }
        return modified
    }

    /**
     * SDK-verified 1.12.2 `ItemTooltipEvent#getFlags().isAdvanced()` -> 1.8.9 `ItemTooltipEvent#showAdvancedItemTooltips`.
     * Standalone `event.getFlags()` without `.isAdvanced()` is left untouched and refused fail-closed by member validation.
     */
    private fun rewriteItemTooltipFlags(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        val owner = "net.minecraftforge.event.entity.player.ItemTooltipEvent"
        if (targetIndex.publicField(owner, "showAdvancedItemTooltips")?.desc != "Z") return false

        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "isAdvanced" || call.arguments.isNotEmpty()) continue
            val inner = call.scope.orElse(null) as? MethodCallExpr ?: continue
            if (inner.nameAsString != "getFlags" || inner.arguments.isNotEmpty()) continue
            val innerOwner = runCatching {
                val decl = inner.resolve()
                if (decl.isStatic || decl.numberOfParams != 0) return@runCatching null
                sourceIndex.resolveBinaryName(decl.declaringType().qualifiedName)
            }.getOrNull() ?: continue
            if (!sourceIndex.isSubtype(innerOwner, owner)) continue

            val line = call.begin.map { it.line }.orElse(1)
            val before = call.toString()
            val innerScope = inner.scope.orElse(null)
            val replacement: Expression = if (innerScope != null) {
                FieldAccessExpr(innerScope.clone(), "showAdvancedItemTooltips")
            } else {
                NameExpr("showAdvancedItemTooltips")
            }
            call.replace(replacement)
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 ItemTooltipEvent#getFlags().isAdvanced() -> 1.8.9 showAdvancedItemTooltips",
                before, replacement.toString(), Confidence.HIGH, RULE_ITEM_TOOLTIP_FLAGS,
            )
            modified = true
        }
        return modified
    }

    /**
     * SDK-verified 1.12.2 `FMLLog.log` (`org.apache.logging.log4j.Logger` static field) ->
     * 1.8.9 `FMLLog.getLogger()`. Never rewrites `FMLLog.log(...)` static method calls.
     */
    private fun rewriteFmlLogField(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        val owner = "net.minecraftforge.fml.common.FMLLog"
        if (sourceIndex.publicField(owner, "log")?.desc != "Lorg/apache/logging/log4j/Logger;") return false
        if (targetIndex.publicMethod(owner, "getLogger", "()")?.returnType != "Lorg/apache/logging/log4j/Logger;") return false

        var modified = false
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "log") continue
            val parent = fa.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === fa) continue
            val scopeStr = fa.scope.toString()
            val isFmlLog = scopeStr == owner || (scopeStr == "FMLLog" && cu.imports.any {
                !it.isStatic && (it.nameAsString == owner || (it.isAsterisk && it.nameAsString == "net.minecraftforge.fml.common"))
            })
            if (!isFmlLog) continue

            val line = fa.begin.map { it.line }.orElse(1)
            val before = fa.toString()
            val replacement = MethodCallExpr(fa.scope.clone(), "getLogger")
            fa.replace(replacement)
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 FMLLog.log -> 1.8.9 FMLLog.getLogger()",
                before, replacement.toString(), Confidence.HIGH, RULE_FMLLOG_GET_LOGGER,
            )
            modified = true
        }
        return modified
    }

    /**
     * SDK-verified 1.12.2 `new PotionEffect(Potion, ...)` constructors ->
     * 1.8.9 `new PotionEffect(potion.getId(), ...)` for exact matching 2/3/5-arg overloads.
     * 1-arg `new PotionEffect(Potion)` has no 1-arg `(int)` overload on Forge 1.8.9 and refuses fail-closed.
     */
    private fun rewritePotionEffectConstructors(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val targetIndex = sdkContext.targetIndex ?: return false
        val potionOwner = "net.minecraft.potion.Potion"
        val effectOwner = "net.minecraft.potion.PotionEffect"
        if (targetIndex.publicMethod(potionOwner, "getId", "()")?.returnType != "I") return false
        val targetCtorDescs = targetIndex.constructors(effectOwner)
            .filter { it.isPublic }
            .map { it.desc }
            .toSet()
        val descriptorMap = mapOf(
            "(Lnet/minecraft/potion/Potion;I)V" to "(II)V",
            "(Lnet/minecraft/potion/Potion;II)V" to "(III)V",
            "(Lnet/minecraft/potion/Potion;IIZZ)V" to "(IIIZZ)V",
        )

        var modified = false
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.arguments.isEmpty()) continue
            val decl = runCatching { oce.resolve() }.getOrNull() ?: continue
            if (decl.declaringType().qualifiedName != effectOwner) continue
            if (decl.numberOfParams < 1 || decl.getParam(0).type.describe() != potionOwner) continue

            val paramDesc = (0 until decl.numberOfParams).joinToString("") { i ->
                when (val t = decl.getParam(i).type.describe()) {
                    "int" -> "I"
                    "boolean" -> "Z"
                    "byte" -> "B"
                    "short" -> "S"
                    "long" -> "J"
                    "float" -> "F"
                    "double" -> "D"
                    "char" -> "C"
                    else -> "L${t.replace('.', '/')};"
                }
            }
            val srcDesc = "($paramDesc)V"
            val line = oce.begin.map { it.line }.orElse(1)
            val tgtDesc = descriptorMap[srcDesc]
            if (tgtDesc == null || tgtDesc !in targetCtorDescs) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_POTION_EFFECT_CTOR, relFile, line,
                    RefusalCategory.MISSING_TARGET_SDK,
                    "1.12.2 constructor PotionEffect$srcDesc has no exact matching constructor on target Forge 1.8.9",
                )
                continue
            }

            val arg0 = oce.arguments[0]
            if (arg0 is NullLiteralExpr) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_POTION_EFFECT_CTOR, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Cannot call Potion#getId() on literal null argument in PotionEffect$srcDesc",
                )
                continue
            }
            val before = oce.toString()
            val receiver: Expression = when (arg0) {
                is NameExpr, is FieldAccessExpr, is MethodCallExpr, is EnclosedExpr -> arg0.clone()
                else -> EnclosedExpr(arg0.clone())
            }
            oce.setArgument(0, MethodCallExpr(receiver, "getId"))
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 PotionEffect$srcDesc -> 1.8.9 PotionEffect$tgtDesc via Potion#getId()",
                before, oce.toString(), Confidence.HIGH, RULE_POTION_EFFECT_CTOR,
            )
            modified = true
        }
        return modified
    }

    /**
     * SDK-verified 1.12.2 `EntityViewRenderEvent#getState().getBlock()` -> `event.block` and
     * `EntityViewRenderEvent#getState().getMaterial()` -> `event.block.getMaterial()`.
     * Standalone `event.getState()` is left untouched and refused fail-closed by member validation.
     */
    private fun rewriteEntityViewRenderState(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val sourceIndex = sdkContext.sourceIndex ?: return false
        val targetIndex = sdkContext.targetIndex ?: return false
        val owner = "net.minecraftforge.client.event.EntityViewRenderEvent"
        if (targetIndex.publicField(owner, "block")?.desc != "Lnet/minecraft/block/Block;") return false
        val hasBlockMaterial = targetIndex.publicMethod("net.minecraft.block.Block", "getMaterial", "()")
            ?.returnType == "Lnet/minecraft/block/material/Material;"

        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            val outerName = call.nameAsString
            if ((outerName != "getBlock" && outerName != "getMaterial") || call.arguments.isNotEmpty()) continue
            if (outerName == "getMaterial" && !hasBlockMaterial) continue
            val inner = call.scope.orElse(null) as? MethodCallExpr ?: continue
            if (inner.nameAsString != "getState" || inner.arguments.isNotEmpty()) continue
            val innerOwner = runCatching {
                val decl = inner.resolve()
                if (decl.isStatic || decl.numberOfParams != 0) return@runCatching null
                sourceIndex.resolveBinaryName(decl.declaringType().qualifiedName)
            }.getOrNull() ?: continue
            if (!sourceIndex.isSubtype(innerOwner, owner)) continue

            val line = call.begin.map { it.line }.orElse(1)
            val before = call.toString()
            val innerScope = inner.scope.orElse(null)
            val blockExpr: Expression = if (innerScope != null) {
                FieldAccessExpr(innerScope.clone(), "block")
            } else {
                NameExpr("block")
            }
            val replacement: Expression = if (outerName == "getBlock") {
                blockExpr
            } else {
                MethodCallExpr(blockExpr, "getMaterial")
            }
            call.replace(replacement)
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 EntityViewRenderEvent#getState().$outerName() -> 1.8.9 ${if (outerName == "getBlock") "block" else "block.getMaterial()"}",
                before, replacement.toString(), Confidence.HIGH, RULE_ENTITY_VIEW_RENDER_STATE,
            )
            modified = true
        }
        return modified
    }

    /**
     * SDK-verified 1.12.2 `GlStateManager.setFog(GlStateManager.FogMode.LINEAR|EXP|EXP2)` ->
     * 1.8.9 `GlStateManager.setFog(9729|2048|2049)` (exact `FogMode.capabilityId` OpenGL constants).
     * Any other reference to `GlStateManager.FogMode` is left untouched and refused fail-closed.
     */
    private fun rewriteGlStateManagerFogMode(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val targetIndex = sdkContext.targetIndex ?: return false
        val glsmOwner = "net.minecraft.client.renderer.GlStateManager"
        val fogModeFqn = "net.minecraft.client.renderer.GlStateManager.FogMode"
        if (targetIndex.publicMethod(glsmOwner, "setFog", "(I)")?.returnType != "V") return false

        val fogModeInts = mapOf(
            "LINEAR" to 9729,
            "EXP" to 2048,
            "EXP2" to 2049,
        )

        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "setFog" || call.arguments.size != 1) continue
            val resolvedDecl = runCatching { call.resolve() }.getOrNull() ?: continue
            if (!resolvedDecl.isStatic || resolvedDecl.declaringType().qualifiedName != glsmOwner) continue
            if (resolvedDecl.numberOfParams != 1 || resolvedDecl.getParam(0).type.describe().replace('$', '.') != fogModeFqn) continue

            val arg = call.arguments[0]
            val constName: String? = when (arg) {
                is FieldAccessExpr -> arg.nameAsString
                is NameExpr -> arg.nameAsString
                else -> null
            }
            val glInt = constName?.let { fogModeInts[it] } ?: continue
            val argResolved = runCatching {
                when (arg) {
                    is FieldAccessExpr -> arg.resolve()
                    is NameExpr -> arg.resolve()
                    else -> null
                }
            }.getOrNull() ?: continue
            val isStaticFogConst = argResolved.isEnumConstant || (argResolved.isField && argResolved.asField().isStatic)
            if (!isStaticFogConst || argResolved.type.describe().replace('$', '.') != fogModeFqn) continue

            val line = call.begin.map { it.line }.orElse(1)
            val before = call.toString()
            call.setArgument(0, IntegerLiteralExpr(glInt.toString()))
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 GlStateManager.setFog(FogMode.$constName) -> 1.8.9 GlStateManager.setFog($glInt)",
                before, call.toString(), Confidence.HIGH, RULE_GL_STATE_MANAGER_FOG_MODE,
            )
            modified = true
        }

        if (modified) {
            val codeWithoutImports = cu.types.joinToString("\n") { it.toString() }
            if (!Regex("""\bFogMode\b""").containsMatchIn(codeWithoutImports)) {
                for (imp in cu.imports.toList()) {
                    if (!imp.isStatic && imp.nameAsString == fogModeFqn) {
                        imp.remove()
                    } else if (imp.isStatic && (imp.nameAsString == fogModeFqn || imp.nameAsString.startsWith("$fogModeFqn."))) {
                        val member = imp.nameAsString.substringAfterLast('.')
                        if (imp.isAsterisk || !Regex("""\b${Regex.escape(member)}\b""").containsMatchIn(codeWithoutImports)) {
                            imp.remove()
                        }
                    }
                }
            }
        }
        return modified
    }

    /**
     * SDK-verified 1.12.2 `GlStateManager.blendFunc(SourceFactor, DestFactor)` and
     * `GlStateManager.tryBlendFuncSeparate(SourceFactor, DestFactor, SourceFactor, DestFactor)` ->
     * 1.8.9 `int` overloads using exact OpenGL factor constants verified from 1.12.2 bytecode.
     * Any dynamic or non-enum `SourceFactor`/`DestFactor` expression is left untouched and refused fail-closed.
     */
    private fun rewriteGlStateManagerBlendFactors(
        relFile: Path,
        cu: CompilationUnit,
        sdkContext: Forge1122BackportSdkContext,
        changes: MutableList<Change>,
    ): Boolean {
        val targetIndex = sdkContext.targetIndex ?: return false
        val glsmOwner = "net.minecraft.client.renderer.GlStateManager"
        val srcFactorFqn = "net.minecraft.client.renderer.GlStateManager.SourceFactor"
        val dstFactorFqn = "net.minecraft.client.renderer.GlStateManager.DestFactor"
        val hasBlendFunc = targetIndex.publicMethod(glsmOwner, "blendFunc", "(II)")?.returnType == "V"
        val hasTrySeparate = targetIndex.publicMethod(glsmOwner, "tryBlendFuncSeparate", "(IIII)")?.returnType == "V"
        if (!hasBlendFunc && !hasTrySeparate) return false

        val srcFactorInts = mapOf(
            "ZERO" to 0,
            "ONE" to 1,
            "SRC_COLOR" to 768,
            "ONE_MINUS_SRC_COLOR" to 769,
            "SRC_ALPHA" to 770,
            "ONE_MINUS_SRC_ALPHA" to 771,
            "DST_ALPHA" to 772,
            "ONE_MINUS_DST_ALPHA" to 773,
            "DST_COLOR" to 774,
            "ONE_MINUS_DST_COLOR" to 775,
            "SRC_ALPHA_SATURATE" to 776,
            "CONSTANT_COLOR" to 32769,
            "ONE_MINUS_CONSTANT_COLOR" to 32770,
            "CONSTANT_ALPHA" to 32771,
            "ONE_MINUS_CONSTANT_ALPHA" to 32772,
        )
        val dstFactorInts = srcFactorInts - "SRC_ALPHA_SATURATE"

        fun resolveFactorInt(arg: Expression, expectedFqn: String, table: Map<String, Int>): Int? {
            val constName = when (arg) {
                is FieldAccessExpr -> arg.nameAsString
                is NameExpr -> arg.nameAsString
                else -> return null
            }
            val value = table[constName] ?: return null
            val resolved = runCatching {
                when (arg) {
                    is FieldAccessExpr -> arg.resolve()
                    is NameExpr -> arg.resolve()
                    else -> null
                }
            }.getOrNull() ?: return null
            val isStaticConst = resolved.isEnumConstant || (resolved.isField && resolved.asField().isStatic)
            return if (isStaticConst && resolved.type.describe().replace('$', '.') == expectedFqn) value else null
        }

        var modified = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            val mName = call.nameAsString
            val expectedParamFqns: List<String> = when {
                mName == "blendFunc" && call.arguments.size == 2 && hasBlendFunc ->
                    listOf(srcFactorFqn, dstFactorFqn)
                mName == "tryBlendFuncSeparate" && call.arguments.size == 4 && hasTrySeparate ->
                    listOf(srcFactorFqn, dstFactorFqn, srcFactorFqn, dstFactorFqn)
                else -> continue
            }
            val resolvedDecl = runCatching { call.resolve() }.getOrNull() ?: continue
            if (!resolvedDecl.isStatic || resolvedDecl.declaringType().qualifiedName != glsmOwner) continue
            if (resolvedDecl.numberOfParams != expectedParamFqns.size) continue
            val paramsMatch = expectedParamFqns.indices.all { i ->
                resolvedDecl.getParam(i).type.describe().replace('$', '.') == expectedParamFqns[i]
            }
            if (!paramsMatch) continue

            val mappedInts = expectedParamFqns.indices.map { i ->
                val fqn = expectedParamFqns[i]
                val table = if (fqn == srcFactorFqn) srcFactorInts else dstFactorInts
                resolveFactorInt(call.arguments[i], fqn, table)
            }
            if (mappedInts.any { it == null }) continue

            val line = call.begin.map { it.line }.orElse(1)
            val before = call.toString()
            for (i in mappedInts.indices) {
                call.setArgument(i, IntegerLiteralExpr(mappedInts[i]!!.toString()))
            }
            changes += Change(
                relFile, line,
                "Rewrite 1.12.2 GlStateManager.$mName(SourceFactor/DestFactor) -> 1.8.9 int overload",
                before, call.toString(), Confidence.HIGH, RULE_GL_STATE_MANAGER_BLEND_FACTOR,
            )
            modified = true
        }

        if (modified) {
            val codeWithoutImports = cu.types.joinToString("\n") { it.toString() }
            for ((simple, fqn) in listOf("SourceFactor" to srcFactorFqn, "DestFactor" to dstFactorFqn)) {
                if (!Regex("""\b$simple\b""").containsMatchIn(codeWithoutImports)) {
                    for (imp in cu.imports.toList()) {
                        if (!imp.isStatic && imp.nameAsString == fqn) {
                            imp.remove()
                        } else if (imp.isStatic && (imp.nameAsString == fqn || imp.nameAsString.startsWith("$fqn."))) {
                            val member = imp.nameAsString.substringAfterLast('.')
                            if (imp.isAsterisk || !Regex("""\b${Regex.escape(member)}\b""").containsMatchIn(codeWithoutImports)) {
                                imp.remove()
                            }
                        }
                    }
                }
            }
        }
        return modified
    }
}

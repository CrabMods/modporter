package com.modporter.rules.forge1192to1182

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_AMBIGUOUS_TARGET
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_EVALUATION_ORDER_UNSAFE
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_MISSING_TARGET_SDK
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_NON_LOSSLESS_FEATURE
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.isClassExtendingSdk
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.isSubtypeOf
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.isTypeShadowed
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.lineOf
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.matchesTypeRef
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.refusal
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.resolveExprTypeFqn
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.targetTypeRef
import java.nio.file.Path

/**
 * SDK-verified Forge 1.19.2 -> Forge 1.18.2 client rendering and gameplay API rewriters.
 */
internal object Forge1192ClientAndGameplayRewriters {
    const val RULE_MODEL_DATA = "forge1192-1182.client.model-data"
    const val RULE_QUAD_TRANSFORMER = "forge1192-1182.client.quad-transformer"
    const val RULE_BAKED_MODEL = "forge1192-1182.client.baked-model"
    const val RULE_MODEL_EVENTS = "forge1192-1182.client.model-events"
    const val RULE_ITEM_EXTENSIONS = "forge1192-1182.client.item-extensions"
    const val RULE_KEY_MAPPINGS = "forge1192-1182.client.key-mappings"
    const val RULE_TOOLTIP_FACTORIES = "forge1192-1182.client.tooltip-factories"
    const val RULE_GUI_OVERLAYS = "forge1192-1182.client.gui-overlays"
    const val RULE_FLUID_CLIENT_EXT = "forge1192-1182.client.fluid-extensions"
    const val RULE_GAMEPLAY_APIS = "forge1192-1182.gameplay.apis"

    val ALL_RULE_IDS = setOf(
        RULE_MODEL_DATA,
        RULE_QUAD_TRANSFORMER,
        RULE_BAKED_MODEL,
        RULE_MODEL_EVENTS,
        RULE_ITEM_EXTENSIONS,
        RULE_KEY_MAPPINGS,
        RULE_TOOLTIP_FACTORIES,
        RULE_GUI_OVERLAYS,
        RULE_FLUID_CLIENT_EXT,
        RULE_GAMEPLAY_APIS,
    )

    private const val MODEL_DATA_FQN = "net.minecraftforge.client.model.data.ModelData"
    private const val IMODEL_DATA_FQN = "net.minecraftforge.client.model.data.IModelData"
    private const val MODEL_DATA_MAP_FQN = "net.minecraftforge.client.model.data.ModelDataMap"
    private const val EMPTY_MODEL_DATA_FQN = "net.minecraftforge.client.model.data.EmptyModelData"
    private const val IQUAD_TRANSFORMER_FQN = "net.minecraftforge.client.model.IQuadTransformer"
    private const val QUAD_TRANSFORMERS_FQN = "net.minecraftforge.client.model.QuadTransformers"
    private const val QUAD_TRANSFORMER_FQN = "net.minecraftforge.client.model.QuadTransformer"
    private const val CHUNK_RENDER_TYPE_SET_FQN = "net.minecraftforge.client.ChunkRenderTypeSet"
    private const val ICLIENT_ITEM_EXT_FQN = "net.minecraftforge.client.extensions.common.IClientItemExtensions"
    private const val ICLIENT_FLUID_EXT_FQN = "net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions"
    private const val IITEM_RENDER_PROPS_FQN = "net.minecraftforge.client.IItemRenderProperties"
    private const val RENDER_PROPS_FQN = "net.minecraftforge.client.RenderProperties"
    private const val REGISTER_KEY_MAPPINGS_FQN = "net.minecraftforge.client.event.RegisterKeyMappingsEvent"
    private const val REGISTER_TOOLTIP_FACTORIES_FQN = "net.minecraftforge.client.event.RegisterClientTooltipComponentFactoriesEvent"
    private const val REGISTER_GUI_OVERLAYS_FQN = "net.minecraftforge.client.event.RegisterGuiOverlaysEvent"
    private const val VANILLA_GUI_OVERLAY_FQN = "net.minecraftforge.client.gui.overlay.VanillaGuiOverlay"
    private const val OVERLAY_REGISTRY_FQN = "net.minecraftforge.client.gui.OverlayRegistry"
    private const val FORGE_INGAME_GUI_FQN = "net.minecraftforge.client.gui.ForgeIngameGui"
    private const val MINECRAFT_FORGE_CLIENT_FQN = "net.minecraftforge.client.MinecraftForgeClient"
    private const val FML_CLIENT_SETUP_FQN = "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent"
    private const val CLIENT_REGISTRY_FQN = "net.minecraftforge.client.ClientRegistry"

    fun rewrite(
        file: Path,
        cu: CompilationUnit,
        sdkContext: Forge1192BackportSdkContext,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        removableImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        projectAddListeners: Set<Pair<String, String>> = emptySet(),
        projectTooltipHandlers: Set<String> = emptySet(),
        projectDelegatedTooltipMethods: Set<String> = emptySet(),
    ) {
        rewriteModelData(file, cu, sdkContext, explicitImports, wildcardPackages, neededImports, removableImports, changes)
        rewriteQuadTransformer(file, cu, sdkContext, explicitImports, wildcardPackages, neededImports, removableImports, changes, refusals)
        rewriteBakedModelAndAppearance(file, cu, sdkContext, explicitImports, wildcardPackages, neededImports, changes, refusals)
        rewriteModelEvents(file, cu, sdkContext, explicitImports, wildcardPackages, neededImports, changes)
        rewriteItemExtensions(file, cu, sdkContext, explicitImports, wildcardPackages, neededImports, changes)
        rewriteFluidClientExtensions(file, cu, explicitImports, wildcardPackages, removableImports, changes, refusals)
        rewriteKeyMappings(file, cu, explicitImports, wildcardPackages, neededImports, removableImports, changes, refusals, projectAddListeners)
        rewriteTooltipFactories(file, cu, explicitImports, wildcardPackages, neededImports, removableImports, changes, refusals, projectAddListeners, projectTooltipHandlers, projectDelegatedTooltipMethods)
        rewriteGuiOverlays(file, cu, explicitImports, wildcardPackages, neededImports, removableImports, changes, refusals, projectAddListeners)
        rewriteGameplayApis(file, cu, sdkContext, explicitImports, wildcardPackages, neededImports, removableImports, changes, refusals)
    }

    private fun rewriteModelData(
        file: Path,
        cu: CompilationUnit,
        sdkContext: Forge1192BackportSdkContext,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        removableImports: MutableSet<String>,
        changes: MutableList<Change>,
    ) {
        val hasMd = explicitImports["ModelData"] == MODEL_DATA_FQN ||
            "net.minecraftforge.client.model.data" in wildcardPackages ||
            cu.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope.substringBefore('<').startsWith(MODEL_DATA_FQN) }
        if (!hasMd) return

        // 1. ModelData.EMPTY -> EmptyModelData.INSTANCE
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "EMPTY") continue
            val scStr = fa.scope.toString()
            val isMd = scStr == MODEL_DATA_FQN ||
                (scStr == "ModelData" && !isTypeShadowed(fa, "ModelData"))
            if (!isMd) continue
            val before = fa.toString()
            val emptyRef = targetTypeRef(cu, EMPTY_MODEL_DATA_FQN, neededImports)
            val rep = StaticJavaParser.parseExpression<Expression>("$emptyRef.INSTANCE")
            fa.replace(rep)
            changes += Change(file, lineOf(rep), "Rewrite ModelData.EMPTY to $emptyRef.INSTANCE", before, rep.toString(), Confidence.HIGH, RULE_MODEL_DATA)
        }

        // 2. ModelData.builder().with(k, v)... -> new ModelDataMap.Builder().withInitial(k, v)...
        fun isMdBuilderChain(expr: Expression): Boolean {
            if (expr is ObjectCreationExpr && expr.type.nameWithScope.endsWith("ModelDataMap.Builder")) return true
            if (expr is MethodCallExpr) {
                val sc = expr.scope.orElse(null) ?: return false
                if (expr.nameAsString == "builder" && expr.arguments.isEmpty()) {
                    val s = sc.toString()
                    return s == MODEL_DATA_FQN || (s == "ModelData" && !isTypeShadowed(expr, "ModelData"))
                }
                if (expr.nameAsString in setOf("with", "withInitial") && expr.arguments.size == 2) {
                    return isMdBuilderChain(sc)
                }
            }
            val t = resolveExprTypeFqn(expr, cu, explicitImports, wildcardPackages, sdkContext)?.replace('$', '.')
            return t == "$MODEL_DATA_FQN.Builder" || t == "$MODEL_DATA_MAP_FQN.Builder"
        }

        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "with" && mc.arguments.size == 2) {
                val sc = mc.scope.orElse(null) ?: continue
                if (isMdBuilderChain(sc)) {
                    val before = mc.toString()
                    mc.setName("withInitial")
                    changes += Change(file, lineOf(mc), "Rewrite ModelData.Builder#with(...) to ModelDataMap.Builder#withInitial(...)", before, mc.toString(), Confidence.HIGH, RULE_MODEL_DATA)
                }
            }
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "builder" && mc.arguments.isEmpty()) {
                val scStr = mc.scope.map { it.toString() }.orElse("")
                val isMd = scStr == MODEL_DATA_FQN || (scStr == "ModelData" && !isTypeShadowed(mc, "ModelData"))
                if (!isMd) continue
                val before = mc.toString()
                val mapRef = targetTypeRef(cu, MODEL_DATA_MAP_FQN, neededImports)
                val rep = StaticJavaParser.parseExpression<Expression>("new $mapRef.Builder()")
                mc.replace(rep)
                changes += Change(file, lineOf(rep), "Rewrite ModelData.builder() to new $mapRef.Builder()", before, rep.toString(), Confidence.HIGH, RULE_MODEL_DATA)
            }
        }

        // 3. modelData.get(prop) -> modelData.getData(prop)
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "get" || mc.arguments.size != 1) continue
            val sc = mc.scope.orElse(null) ?: continue
            val scFqn = resolveExprTypeFqn(sc, cu, explicitImports, wildcardPackages, sdkContext)?.replace('$', '.')
            if (scFqn == MODEL_DATA_FQN || scFqn == IMODEL_DATA_FQN || scFqn == MODEL_DATA_MAP_FQN) {
                val before = mc.toString()
                mc.setName("getData")
                changes += Change(file, lineOf(mc), "Rewrite ModelData#get(...) to IModelData#getData(...)", before, mc.toString(), Confidence.HIGH, RULE_MODEL_DATA)
            }
        }

        // 4. Type references ModelData.Builder -> ModelDataMap.Builder, ModelData -> IModelData
        for (cit in cu.findAll(ClassOrInterfaceType::class.java).sortedByDescending { it.nameWithScope.length }) {
            val raw = cit.nameWithScope.substringBefore('<')
            if (matchesTypeRef(raw, "$MODEL_DATA_FQN\$Builder", explicitImports, wildcardPackages)) {
                val before = cit.toString()
                val mapRef = targetTypeRef(cu, MODEL_DATA_MAP_FQN, neededImports)
                cit.replace(StaticJavaParser.parseClassOrInterfaceType("$mapRef.Builder"))
                changes += Change(file, lineOf(cit), "Rewrite ModelData.Builder type to $mapRef.Builder", before, "$mapRef.Builder", Confidence.HIGH, RULE_MODEL_DATA)
            } else if (matchesTypeRef(raw, MODEL_DATA_FQN, explicitImports, wildcardPackages)) {
                if (raw == "ModelData" && isTypeShadowed(cit, "ModelData")) continue
                val before = cit.toString()
                val imdRef = targetTypeRef(cu, IMODEL_DATA_FQN, neededImports)
                cit.removeScope()
                cit.setName(imdRef)
                changes += Change(file, lineOf(cit), "Rewrite ModelData type to $imdRef", before, imdRef, Confidence.HIGH, RULE_MODEL_DATA)
            }
        }
        removableImports += MODEL_DATA_FQN
    }

    private fun rewriteQuadTransformer(
        file: Path,
        cu: CompilationUnit,
        sdkContext: Forge1192BackportSdkContext,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        removableImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val hasIqt = explicitImports["IQuadTransformer"] == IQUAD_TRANSFORMER_FQN ||
            explicitImports["QuadTransformers"] == QUAD_TRANSFORMERS_FQN ||
            "net.minecraftforge.client.model" in wildcardPackages
        if (!hasIqt) return

        val quadVars = linkedSetOf<String>()
        for (vd in cu.findAll(VariableDeclarator::class.java)) {
            val raw = vd.typeAsString.substringBefore('<')
            if (matchesTypeRef(raw, IQUAD_TRANSFORMER_FQN, explicitImports, wildcardPackages)) {
                quadVars += vd.nameAsString
            }
        }

        // QuadTransformers.applying(t) -> new QuadTransformer(t)
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "applying" && mc.arguments.size == 1) {
                val scStr = mc.scope.map { it.toString() }.orElse("")
                val isQt = scStr == QUAD_TRANSFORMERS_FQN ||
                    (scStr == "QuadTransformers" && !isTypeShadowed(mc, "QuadTransformers"))
                if (!isQt) continue
                val before = mc.toString()
                val qtRef = targetTypeRef(cu, QUAD_TRANSFORMER_FQN, neededImports)
                val rep = ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType(qtRef), NodeList(mc.arguments[0].clone()))
                mc.replace(rep)
                changes += Change(file, lineOf(rep), "Rewrite QuadTransformers.applying(...) to new $qtRef(...)", before, rep.toString(), Confidence.HIGH, RULE_QUAD_TRANSFORMER)
                continue
            }
            if (mc.nameAsString in setOf("process", "processInPlace") && mc.arguments.size == 1) {
                val sc = mc.scope.orElse(null) ?: continue
                val scName = (sc as? NameExpr)?.nameAsString
                val scFqn = resolveExprTypeFqn(sc, cu, explicitImports, wildcardPackages, sdkContext)
                val isQuadRecv = (scName != null && scName in quadVars) ||
                    scFqn == IQUAD_TRANSFORMER_FQN || scFqn == QUAD_TRANSFORMER_FQN
                if (!isQuadRecv) continue
                val arg = mc.arguments[0]
                val argFqn = resolveExprTypeFqn(arg, cu, explicitImports, wildcardPackages, sdkContext)
                val isSingleQuad = argFqn == "net.minecraft.client.renderer.block.model.BakedQuad"
                val isList = argFqn == "java.util.List" || argFqn == "java.util.ArrayList" ||
                    (arg is MethodCallExpr && arg.nameAsString == "getQuads")
                if (!isSingleQuad && !isList) {
                    refusals += refusal(
                        RULE_QUAD_TRANSFORMER, file, mc, CAT_AMBIGUOUS_TARGET,
                        "Cannot prove whether IQuadTransformer#${mc.nameAsString} argument '$arg' is a BakedQuad or List<BakedQuad>",
                    )
                    continue
                }
                val newName = when {
                    mc.nameAsString == "process" && isSingleQuad -> "processOne"
                    mc.nameAsString == "process" -> "processMany"
                    isSingleQuad -> "processOneInPlace"
                    else -> "processManyInPlace"
                }
                val before = mc.toString()
                mc.setName(newName)
                changes += Change(file, lineOf(mc), "Rewrite IQuadTransformer#${before.substringAfterLast('.').substringBefore('(')} to QuadTransformer#$newName", before, mc.toString(), Confidence.HIGH, RULE_QUAD_TRANSFORMER)
            }
        }

        for (cit in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (matchesTypeRef(cit.nameWithScope, IQUAD_TRANSFORMER_FQN, explicitImports, wildcardPackages)) {
                if (cit.nameAsString == "IQuadTransformer" && isTypeShadowed(cit, "IQuadTransformer")) continue
                val before = cit.toString()
                val qtRef = targetTypeRef(cu, QUAD_TRANSFORMER_FQN, neededImports)
                cit.removeScope()
                cit.setName(qtRef)
                changes += Change(file, lineOf(cit), "Rewrite IQuadTransformer type to $qtRef", before, qtRef, Confidence.HIGH, RULE_QUAD_TRANSFORMER)
            }
        }
        removableImports += IQUAD_TRANSFORMER_FQN
        removableImports += QUAD_TRANSFORMERS_FQN
    }

    private fun rewriteBakedModelAndAppearance(
        file: Path,
        cu: CompilationUnit,
        sdkContext: Forge1192BackportSdkContext,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ) {
        // Explicit refusal for ChunkRenderTypeSet (Forge 1.19 per-BakedModel render layers)
        for (imp in cu.imports) {
            if (imp.nameAsString == CHUNK_RENDER_TYPE_SET_FQN) {
                refusals += refusal(
                    RULE_BAKED_MODEL, file, imp, CAT_NON_LOSSLESS_FEATURE,
                    "$CHUNK_RENDER_TYPE_SET_FQN (Forge 1.19 BakedModel#getRenderTypes) has no lossless 1.18.2 BakedModel equivalent (1.18.2 uses static ItemBlockRenderTypes.setRenderLayer)",
                )
            }
        }

        // Explicit refusal for IForgeBlock#getAppearance / IForgeBlockState#getAppearance (Forge 1.19-only)
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (isClassExtendingSdk(cls, "net.minecraft.world.level.block.Block", cu, explicitImports, wildcardPackages, sdkContext)) {
                for (md in cls.methods) {
                    if (md.nameAsString == "getAppearance" && md.parameters.size == 6) {
                        refusals += refusal(
                            RULE_BAKED_MODEL, file, md, CAT_MISSING_TARGET_SDK,
                            "IForgeBlock#getAppearance (6-arg connected-textures appearance hook) was introduced in Forge 1.19 and does not exist in Forge 1.18.2",
                        )
                    }
                }
            }
            if (isClassExtendingSdk(cls, "net.minecraft.client.resources.model.BakedModel", cu, explicitImports, wildcardPackages, sdkContext)) {
                for (md in cls.methods) {
                    if (md.nameAsString == "getRenderTypes" && md.parameters.size == 3) {
                        refusals += refusal(
                            RULE_BAKED_MODEL, file, md, CAT_NON_LOSSLESS_FEATURE,
                            "IForgeBakedModel#getRenderTypes(BlockState, RandomSource, ModelData) has no lossless 1.18.2 BakedModel equivalent",
                        )
                        continue
                    }
                    // 5-param getQuads(state, side, rand, data, renderType) -> 4-param + MinecraftForgeClient.getRenderType()
                    if (md.nameAsString == "getQuads" && md.parameters.size == 5) {
                        val p4Type = md.parameters[4].typeAsString.substringBefore('<').substringAfterLast('.')
                        if (p4Type == "RenderType") {
                            val before = md.declarationAsString
                            val rtParamName = md.parameters[4].nameAsString
                            md.parameters.removeAt(4)
                            md.body.ifPresent { body ->
                                val usedInBody = body.findAll(NameExpr::class.java).any { it.nameAsString == rtParamName }
                                if (usedInBody) {
                                    val mfcRef = targetTypeRef(cu, "net.minecraftforge.client.MinecraftForgeClient", neededImports)
                                    val rtRef = targetTypeRef(cu, "net.minecraft.client.renderer.RenderType", neededImports)
                                    body.statements.addFirst(StaticJavaParser.parseStatement("$rtRef $rtParamName = $mfcRef.getRenderType();"))
                                }
                            }
                            changes += Change(file, lineOf(md), "Lower 5-arg BakedModel#getQuads to 4-arg with MinecraftForgeClient.getRenderType()", before, md.declarationAsString, Confidence.HIGH, RULE_BAKED_MODEL)
                        }
                    }
                }
            }
        }

        // 5-arg model.getQuads(state, side, rand, data, rt) -> 4-arg + explicit call-site refusal for BakedModel#getRenderTypes + ItemBlockRenderTypes.getRenderLayers(s).contains(rt)
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "getRenderTypes" && mc.arguments.size == 3) {
                val sc = mc.scope.orElse(null) ?: continue
                val scFqn = resolveExprTypeFqn(sc, cu, explicitImports, wildcardPackages, sdkContext)
                if (isSubtypeOf(scFqn, "net.minecraft.client.resources.model.BakedModel", sdkContext)) {
                    refusals += refusal(
                        RULE_BAKED_MODEL, file, mc, CAT_NON_LOSSLESS_FEATURE,
                        "IForgeBakedModel#getRenderTypes(BlockState, RandomSource, ModelData) call site has no lossless 1.18.2 BakedModel equivalent",
                    )
                    continue
                }
            } else if (mc.nameAsString == "getQuads" && mc.arguments.size == 5) {
                val sc = mc.scope.orElse(null) ?: continue
                val scFqn = resolveExprTypeFqn(sc, cu, explicitImports, wildcardPackages, sdkContext)
                if (isSubtypeOf(scFqn, "net.minecraft.client.resources.model.BakedModel", sdkContext)) {
                    val before = mc.toString()
                    mc.arguments.removeAt(4)
                    changes += Change(file, lineOf(mc), "Drop 5th RenderType argument from BakedModel#getQuads", before, mc.toString(), Confidence.HIGH, RULE_BAKED_MODEL)
                }
            } else if (mc.nameAsString == "contains" && mc.arguments.size == 1) {
                val scCall = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                if (scCall.nameAsString == "getRenderLayers" && scCall.arguments.size == 1) {
                    val ibrtScope = scCall.scope.map { it.toString() }.orElse("")
                    val isIbrt = ibrtScope == "net.minecraft.client.renderer.ItemBlockRenderTypes" ||
                        (ibrtScope == "ItemBlockRenderTypes" &&
                            (explicitImports["ItemBlockRenderTypes"] == "net.minecraft.client.renderer.ItemBlockRenderTypes" ||
                                "net.minecraft.client.renderer" in wildcardPackages))
                    if (isIbrt) {
                        val before = mc.toString()
                        val stateArg = scCall.arguments[0].clone()
                        val layerArg = mc.arguments[0].clone()
                        val rep = MethodCallExpr(scCall.scope.get().clone(), "canRenderInLayer", NodeList(stateArg, layerArg))
                        mc.replace(rep)
                        changes += Change(file, lineOf(rep), "Rewrite ItemBlockRenderTypes.getRenderLayers(s).contains(rt) to canRenderInLayer(s, rt)", before, rep.toString(), Confidence.HIGH, RULE_BAKED_MODEL)
                    }
                }
            }
        }
    }

    private fun rewriteModelEvents(
        file: Path,
        cu: CompilationUnit,
        sdkContext: Forge1192BackportSdkContext,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
    ) {
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val sc = mc.scope.orElse(null) ?: continue
            if (mc.nameAsString == "register" && mc.arguments.size == 1) {
                val scFqn = resolveExprTypeFqn(sc, cu, explicitImports, wildcardPackages, sdkContext)?.replace('$', '.')
                if (scFqn == "net.minecraftforge.client.event.ModelEvent.RegisterAdditional" ||
                    scFqn == "net.minecraftforge.client.event.ModelRegistryEvent"
                ) {
                    val before = mc.toString()
                    val fmbRef = targetTypeRef(cu, "net.minecraftforge.client.model.ForgeModelBakery", neededImports)
                    mc.setScope(StaticJavaParser.parseExpression(fmbRef))
                    mc.setName("addSpecialModel")
                    changes += Change(file, lineOf(mc), "Rewrite ModelEvent.RegisterAdditional#register to $fmbRef.addSpecialModel", before, mc.toString(), Confidence.HIGH, RULE_MODEL_EVENTS)
                }
            } else if (mc.nameAsString == "getModels" && mc.arguments.isEmpty()) {
                val scFqn = resolveExprTypeFqn(sc, cu, explicitImports, wildcardPackages, sdkContext)?.replace('$', '.')
                if (scFqn == "net.minecraftforge.client.event.ModelEvent.BakingCompleted" ||
                    scFqn == "net.minecraftforge.client.event.ModelBakeEvent"
                ) {
                    val before = mc.toString()
                    mc.setName("getModelRegistry")
                    changes += Change(file, lineOf(mc), "Rewrite ModelEvent.BakingCompleted#getModels() to ModelBakeEvent#getModelRegistry()", before, mc.toString(), Confidence.HIGH, RULE_MODEL_EVENTS)
                }
            }
        }
    }

    private fun rewriteItemExtensions(
        file: Path,
        cu: CompilationUnit,
        sdkContext: Forge1192BackportSdkContext,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
    ) {
        val hasExt = explicitImports["IClientItemExtensions"] == ICLIENT_ITEM_EXT_FQN ||
            "net.minecraftforge.client.extensions.common" in wildcardPackages ||
            cu.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope.substringBefore('<') == ICLIENT_ITEM_EXT_FQN }
        if (!hasExt) return

        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString == "DEFAULT") {
                val scStr = fa.scope.toString()
                if (scStr == ICLIENT_ITEM_EXT_FQN || (scStr == "IClientItemExtensions" && !isTypeShadowed(fa, "IClientItemExtensions"))) {
                    val before = fa.toString()
                    val ref = targetTypeRef(cu, IITEM_RENDER_PROPS_FQN, neededImports)
                    val rep = StaticJavaParser.parseExpression<Expression>("$ref.DUMMY")
                    fa.replace(rep)
                    changes += Change(file, lineOf(rep), "Rewrite IClientItemExtensions.DEFAULT to $ref.DUMMY", before, rep.toString(), Confidence.HIGH, RULE_ITEM_EXTENSIONS)
                }
            }
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val sc = mc.scope.orElse(null) ?: continue
            if (mc.nameAsString == "of" && mc.arguments.size == 1) {
                val scStr = sc.toString()
                if (scStr == ICLIENT_ITEM_EXT_FQN || (scStr == "IClientItemExtensions" && !isTypeShadowed(mc, "IClientItemExtensions"))) {
                    val before = mc.toString()
                    val ref = targetTypeRef(cu, RENDER_PROPS_FQN, neededImports)
                    mc.setScope(StaticJavaParser.parseExpression(ref))
                    mc.setName("get")
                    changes += Change(file, lineOf(mc), "Rewrite IClientItemExtensions.of(...) to $ref.get(...)", before, mc.toString(), Confidence.HIGH, RULE_ITEM_EXTENSIONS)
                }
            } else if (mc.nameAsString == "getCustomRenderer" && mc.arguments.isEmpty()) {
                val scFqn = resolveExprTypeFqn(sc, cu, explicitImports, wildcardPackages, sdkContext)
                if (scFqn == ICLIENT_ITEM_EXT_FQN || scFqn == IITEM_RENDER_PROPS_FQN) {
                    val before = mc.toString()
                    mc.setName("getItemStackRenderer")
                    changes += Change(file, lineOf(mc), "Rename IClientItemExtensions#getCustomRenderer() to getItemStackRenderer()", before, mc.toString(), Confidence.HIGH, RULE_ITEM_EXTENSIONS)
                }
            } else if (mc.nameAsString == "getHumanoidArmorModel" && mc.arguments.size == 4) {
                val scFqn = resolveExprTypeFqn(sc, cu, explicitImports, wildcardPackages, sdkContext)
                if (scFqn == ICLIENT_ITEM_EXT_FQN || scFqn == IITEM_RENDER_PROPS_FQN) {
                    val before = mc.toString()
                    mc.setName("getArmorModel")
                    changes += Change(file, lineOf(mc), "Rename IClientItemExtensions#getHumanoidArmorModel to getArmorModel", before, mc.toString(), Confidence.HIGH, RULE_ITEM_EXTENSIONS)
                }
            }
        }
        for (md in cu.findAll(MethodDeclaration::class.java)) {
            val inExt = md.findAncestor(ObjectCreationExpr::class.java).map {
                matchesTypeRef(it.type.nameWithScope, ICLIENT_ITEM_EXT_FQN, explicitImports, wildcardPackages)
            }.orElse(false) || md.findAncestor(ClassOrInterfaceDeclaration::class.java).map { cls ->
                cls.implementedTypes.any { matchesTypeRef(it.nameWithScope, ICLIENT_ITEM_EXT_FQN, explicitImports, wildcardPackages) }
            }.orElse(false)
            if (!inExt) continue
            if (md.nameAsString == "getCustomRenderer" && md.parameters.isEmpty()) {
                val before = md.declarationAsString
                md.setName("getItemStackRenderer")
                changes += Change(file, lineOf(md), "Rename override getCustomRenderer() to getItemStackRenderer()", before, md.declarationAsString, Confidence.HIGH, RULE_ITEM_EXTENSIONS)
            } else if (md.nameAsString == "getHumanoidArmorModel" && md.parameters.size == 4) {
                val before = md.declarationAsString
                md.setName("getArmorModel")
                changes += Change(file, lineOf(md), "Rename override getHumanoidArmorModel to getArmorModel", before, md.declarationAsString, Confidence.HIGH, RULE_ITEM_EXTENSIONS)
            }
        }
    }

    private fun rewriteKeyMappings(
        file: Path,
        cu: CompilationUnit,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        removableImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        projectAddListeners: Set<Pair<String, String>>,
    ) {
        val hasKm = explicitImports["RegisterKeyMappingsEvent"] == REGISTER_KEY_MAPPINGS_FQN ||
            "net.minecraftforge.client.event" in wildcardPackages &&
            cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "RegisterKeyMappingsEvent" }
        if (!hasKm) return

        val handlers = cu.findAll(MethodDeclaration::class.java).filter { md ->
            md.parameters.any { p -> matchesTypeRef(p.typeAsString, REGISTER_KEY_MAPPINGS_FQN, explicitImports, wildcardPackages) }
        }
        if (handlers.isEmpty()) {
            val anchor = cu.imports.firstOrNull { it.nameAsString == REGISTER_KEY_MAPPINGS_FQN }
            refusals += refusal(RULE_KEY_MAPPINGS, file, anchor, CAT_NON_LOSSLESS_FEATURE, "RegisterKeyMappingsEvent usage outside a @SubscribeEvent handler cannot be lowered automatically")
            return
        }

        var allOk = true
        for (md in handlers) {
            val hasSub = md.annotations.any { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" }
            val ownerName = md.findAncestor(ClassOrInterfaceDeclaration::class.java).map { it.nameAsString }.orElse(null)
            val hasAddListener = !hasSub && (
                (ownerName != null && (ownerName to md.nameAsString) in projectAddListeners) ||
                    cu.findAll(MethodCallExpr::class.java).any { call ->
                        call.nameAsString == "addListener" && call.arguments.any { arg ->
                            arg is MethodReferenceExpr && arg.identifier == md.nameAsString &&
                                (arg.scope.toString() == "this" || arg.scope.toString() == ownerName || arg.scope.toString() == "$ownerName.this")
                        }
                    }
                )
            val body = md.body.orElse(null)
            if ((!hasSub && !hasAddListener) || md.parameters.size != 1 || body == null || body.statements.isEmpty()) {
                refusals += refusal(RULE_KEY_MAPPINGS, file, md, CAT_NON_LOSSLESS_FEATURE, "RegisterKeyMappingsEvent handler '${md.nameAsString}' is not a single-parameter @SubscribeEvent or addListener method")
                allOk = false
                continue
            }
            val evName = md.parameters[0].nameAsString
            val crRef = targetTypeRef(cu, CLIENT_REGISTRY_FQN, neededImports)
            val loweredStmts = mutableListOf<String>()
            var ok = true
            var sawRegister = false
            for (stmt in body.statements) {
                val call = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr
                if (call != null && call.nameAsString == "register" && call.arguments.size == 1 &&
                    call.scope.map { it.toString() }.orElse("") == evName
                ) {
                    loweredStmts += "    $crRef.registerKeyBinding(${call.arguments[0]});"
                    sawRegister = true
                    continue
                }
                val referencesEvent = stmt.findAll(NameExpr::class.java).any { it.nameAsString == evName }
                if (!referencesEvent) {
                    loweredStmts += "    ${stmt.toString().trim()}"
                    continue
                }
                refusals += refusal(RULE_KEY_MAPPINGS, file, stmt, CAT_NON_LOSSLESS_FEATURE, "RegisterKeyMappingsEvent body statement '${stmt.toString().trim()}' is not a direct $evName.register(...) call")
                ok = false
                break
            }
            if (!ok || !sawRegister) {
                allOk = false
                continue
            }
            val setupRef = targetTypeRef(cu, FML_CLIENT_SETUP_FQN, neededImports)
            val before = md.declarationAsString
            md.parameters[0].setType(StaticJavaParser.parseType(setupRef))
            val innerStmts = loweredStmts.joinToString("\n")
            md.setBody(StaticJavaParser.parseBlock("{\n    $evName.enqueueWork(() -> {\n$innerStmts\n    });\n}"))
            changes += Change(file, lineOf(md), "Lower RegisterKeyMappingsEvent handler to $setupRef + $crRef.registerKeyBinding", before, md.declarationAsString, Confidence.HIGH, RULE_KEY_MAPPINGS)
        }
        if (allOk) {
            removableImports += REGISTER_KEY_MAPPINGS_FQN
        }
    }

    private fun rewriteTooltipFactories(
        file: Path,
        cu: CompilationUnit,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        removableImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        projectAddListeners: Set<Pair<String, String>>,
        projectTooltipHandlers: Set<String>,
        projectDelegatedTooltipMethods: Set<String>,
    ) {
        val hasTip = explicitImports["RegisterClientTooltipComponentFactoriesEvent"] == REGISTER_TOOLTIP_FACTORIES_FQN ||
            ("net.minecraftforge.client.event" in wildcardPackages &&
                cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "RegisterClientTooltipComponentFactoriesEvent" })
        if (!hasTip) return

        val handlers = cu.findAll(MethodDeclaration::class.java).filter { md ->
            md.parameters.any { p -> matchesTypeRef(p.typeAsString, REGISTER_TOOLTIP_FACTORIES_FQN, explicitImports, wildcardPackages) }
        }
        if (handlers.isEmpty()) {
            val anchor = cu.imports.firstOrNull { it.nameAsString == REGISTER_TOOLTIP_FACTORIES_FQN }
            refusals += refusal(RULE_TOOLTIP_FACTORIES, file, anchor, CAT_NON_LOSSLESS_FEATURE, "RegisterClientTooltipComponentFactoriesEvent usage outside a handler method cannot be lowered automatically")
            return
        }

        var allOk = true
        for (md in handlers) {
            val hasSub = md.annotations.any { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" }
            val ownerName = md.findAncestor(ClassOrInterfaceDeclaration::class.java).map { it.nameAsString }.orElse(null)
            val hasAddListener = !hasSub && (
                (ownerName != null && (ownerName to md.nameAsString) in projectAddListeners) ||
                    md.nameAsString in projectDelegatedTooltipMethods ||
                    cu.findAll(MethodCallExpr::class.java).any { call ->
                        call.nameAsString == "addListener" && call.arguments.any { arg ->
                            arg is MethodReferenceExpr && arg.identifier == md.nameAsString &&
                                (arg.scope.toString() == "this" || arg.scope.toString() == ownerName || arg.scope.toString() == "$ownerName.this")
                        }
                    }
                )
            val body = md.body.orElse(null)
            if ((!hasSub && !hasAddListener) || md.parameters.size != 1 || body == null || body.statements.isEmpty()) {
                refusals += refusal(RULE_TOOLTIP_FACTORIES, file, md, CAT_NON_LOSSLESS_FEATURE, "RegisterClientTooltipComponentFactoriesEvent handler '${md.nameAsString}' is not a single-parameter @SubscribeEvent or addListener method")
                allOk = false
                continue
            }
            val evName = md.parameters[0].nameAsString
            val mfcRef = targetTypeRef(cu, MINECRAFT_FORGE_CLIENT_FQN, neededImports)
            val loweredStmts = mutableListOf<String>()
            val delegateStmts = mutableListOf<String>()
            var ok = true
            var sawRegister = false
            for (stmt in body.statements) {
                val call = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr
                if (call != null && call.nameAsString == "register" && call.arguments.size == 2 &&
                    call.scope.map { it.toString() }.orElse("") == evName
                ) {
                    loweredStmts += "    $mfcRef.registerTooltipComponentFactory(${call.arguments[0]}, ${call.arguments[1]});"
                    sawRegister = true
                    continue
                }
                if (call != null && call.arguments.size == 1 && call.arguments[0].toString() == evName &&
                    call.nameAsString in projectTooltipHandlers
                ) {
                    delegateStmts += stmt.toString().trim()
                    continue
                }
                val referencesEvent = stmt.findAll(NameExpr::class.java).any { it.nameAsString == evName }
                if (!referencesEvent) {
                    loweredStmts += "    ${stmt.toString().trim()}"
                    continue
                }
                refusals += refusal(RULE_TOOLTIP_FACTORIES, file, stmt, CAT_NON_LOSSLESS_FEATURE, "RegisterClientTooltipComponentFactoriesEvent statement '${stmt.toString().trim()}' is not a direct $evName.register(cls, factory) or provable handler delegate")
                ok = false
                break
            }
            if (!ok || (!sawRegister && delegateStmts.isEmpty())) {
                allOk = false
                continue
            }
            val setupRef = targetTypeRef(cu, FML_CLIENT_SETUP_FQN, neededImports)
            val before = md.declarationAsString
            md.parameters[0].setType(StaticJavaParser.parseType(setupRef))
            val newBody = buildString {
                append("{\n")
                for (d in delegateStmts) append("    $d\n")
                if (sawRegister) {
                    append("    $evName.enqueueWork(() -> {\n")
                    for (s in loweredStmts) append("$s\n")
                    append("    });\n")
                } else {
                    for (s in loweredStmts) append("$s\n")
                }
                append("}")
            }
            md.setBody(StaticJavaParser.parseBlock(newBody))
            changes += Change(file, lineOf(md), "Lower RegisterClientTooltipComponentFactoriesEvent to $setupRef + $mfcRef.registerTooltipComponentFactory", before, md.declarationAsString, Confidence.HIGH, RULE_TOOLTIP_FACTORIES)
        }
        if (allOk) {
            removableImports += REGISTER_TOOLTIP_FACTORIES_FQN
        }
    }

    private fun rewriteGuiOverlays(
        file: Path,
        cu: CompilationUnit,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        removableImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        projectAddListeners: Set<Pair<String, String>>,
    ) {
        val hasOv = explicitImports["RegisterGuiOverlaysEvent"] == REGISTER_GUI_OVERLAYS_FQN ||
            ("net.minecraftforge.client.event" in wildcardPackages &&
                cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "RegisterGuiOverlaysEvent" })
        if (!hasOv) return

        val handlers = cu.findAll(MethodDeclaration::class.java).filter { md ->
            md.parameters.any { p -> matchesTypeRef(p.typeAsString, REGISTER_GUI_OVERLAYS_FQN, explicitImports, wildcardPackages) }
        }
        if (handlers.isEmpty()) {
            val anchor = cu.imports.firstOrNull { it.nameAsString == REGISTER_GUI_OVERLAYS_FQN }
            refusals += refusal(RULE_GUI_OVERLAYS, file, anchor, CAT_NON_LOSSLESS_FEATURE, "RegisterGuiOverlaysEvent usage outside a handler method cannot be lowered automatically")
            return
        }

        fun lowerVanillaOverlayId(expr: Expression): String? {
            val idCall = expr as? MethodCallExpr ?: return null
            if (idCall.nameAsString != "id" || idCall.arguments.isNotEmpty()) return null
            val fa = idCall.scope.orElse(null) as? FieldAccessExpr ?: return null
            val outer = fa.scope.toString()
            val isVgo = outer == VANILLA_GUI_OVERLAY_FQN ||
                (outer == "VanillaGuiOverlay" &&
                    (explicitImports["VanillaGuiOverlay"] == VANILLA_GUI_OVERLAY_FQN ||
                        "net.minecraftforge.client.gui.overlay" in wildcardPackages))
            if (!isVgo) return null
            val elem = Forge1192RegistryAndEventRewriters.OVERLAY_TO_INGAME_ELEMENT[fa.nameAsString] ?: return null
            val figRef = targetTypeRef(cu, FORGE_INGAME_GUI_FQN, neededImports)
            return "$figRef.$elem"
        }

        var allOk = true
        var rewroteVgo = false
        for (md in handlers) {
            val hasSub = md.annotations.any { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" }
            val ownerName = md.findAncestor(ClassOrInterfaceDeclaration::class.java).map { it.nameAsString }.orElse(null)
            val hasAddListener = !hasSub && (
                (ownerName != null && (ownerName to md.nameAsString) in projectAddListeners) ||
                    cu.findAll(MethodCallExpr::class.java).any { call ->
                        call.nameAsString == "addListener" && call.arguments.any { arg ->
                            arg is MethodReferenceExpr && arg.identifier == md.nameAsString &&
                                (arg.scope.toString() == "this" || arg.scope.toString() == ownerName || arg.scope.toString() == "$ownerName.this")
                        }
                    }
                )
            val body = md.body.orElse(null)
            if ((!hasSub && !hasAddListener) || md.parameters.size != 1 || body == null || body.statements.isEmpty()) {
                refusals += refusal(RULE_GUI_OVERLAYS, file, md, CAT_NON_LOSSLESS_FEATURE, "RegisterGuiOverlaysEvent handler '${md.nameAsString}' is not a single-parameter @SubscribeEvent or addListener method")
                allOk = false
                continue
            }
            val evName = md.parameters[0].nameAsString
            val ovRegRef = targetTypeRef(cu, OVERLAY_REGISTRY_FQN, neededImports)
            val loweredStmts = mutableListOf<String>()
            var ok = true
            var sawRegister = false
            for (stmt in body.statements) {
                val call = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr
                val isEvCall = call != null && call.scope.map { it.toString() }.orElse("") == evName
                if (isEvCall && call != null) {
                    when (call.nameAsString) {
                        "registerAboveAll" -> if (call.arguments.size == 2) {
                            loweredStmts += "    $ovRegRef.registerOverlayTop(${call.arguments[0]}, ${call.arguments[1]});"
                            sawRegister = true
                            continue
                        }
                        "registerBelowAll" -> if (call.arguments.size == 2) {
                            loweredStmts += "    $ovRegRef.registerOverlayBottom(${call.arguments[0]}, ${call.arguments[1]});"
                            sawRegister = true
                            continue
                        }
                        "registerAbove", "registerBelow" -> if (call.arguments.size == 3) {
                            val anchorElem = lowerVanillaOverlayId(call.arguments[0])
                            if (anchorElem != null) {
                                val targetMethod = if (call.nameAsString == "registerAbove") "registerOverlayAbove" else "registerOverlayBelow"
                                loweredStmts += "    $ovRegRef.$targetMethod($anchorElem, ${call.arguments[1]}, ${call.arguments[2]});"
                                rewroteVgo = true
                                sawRegister = true
                                continue
                            }
                            refusals += refusal(RULE_GUI_OVERLAYS, file, call.arguments[0], CAT_NON_LOSSLESS_FEATURE, "RegisterGuiOverlaysEvent.${call.nameAsString} anchor '${call.arguments[0]}' is not a provable VanillaGuiOverlay.<X>.id()")
                            ok = false
                            break
                        }
                    }
                    refusals += refusal(RULE_GUI_OVERLAYS, file, stmt, CAT_NON_LOSSLESS_FEATURE, "Unsupported RegisterGuiOverlaysEvent call '${stmt.toString().trim()}'")
                    ok = false
                    break
                }
                val refsEvent = stmt.findAll(NameExpr::class.java).any { it.nameAsString == evName }
                if (!refsEvent) {
                    loweredStmts += "    ${stmt.toString().trim()}"
                    continue
                }
                refusals += refusal(RULE_GUI_OVERLAYS, file, stmt, CAT_NON_LOSSLESS_FEATURE, "Unsupported RegisterGuiOverlaysEvent statement '${stmt.toString().trim()}'")
                ok = false
                break
            }
            if (!ok || !sawRegister) {
                allOk = false
                continue
            }
            val setupRef = targetTypeRef(cu, FML_CLIENT_SETUP_FQN, neededImports)
            val before = md.declarationAsString
            md.parameters[0].setType(StaticJavaParser.parseType(setupRef))
            val innerStmts = loweredStmts.joinToString("\n")
            md.setBody(StaticJavaParser.parseBlock("{\n    $evName.enqueueWork(() -> {\n$innerStmts\n    });\n}"))
            changes += Change(file, lineOf(md), "Lower RegisterGuiOverlaysEvent handler to $setupRef + $ovRegRef", before, md.declarationAsString, Confidence.HIGH, RULE_GUI_OVERLAYS)
        }
        if (allOk) {
            removableImports += REGISTER_GUI_OVERLAYS_FQN
            if (rewroteVgo && cu.findAll(NameExpr::class.java).none { it.nameAsString == "VanillaGuiOverlay" }) {
                removableImports += VANILLA_GUI_OVERLAY_FQN
            }
        }
    }

    private fun rewriteFluidClientExtensions(
        file: Path,
        cu: CompilationUnit,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        removableImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val hasExt = explicitImports["IClientFluidTypeExtensions"] == ICLIENT_FLUID_EXT_FQN ||
            ("net.minecraftforge.client.extensions.common" in wildcardPackages &&
                cu.findAll(NameExpr::class.java).any { it.nameAsString == "IClientFluidTypeExtensions" }) ||
            cu.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope.substringBefore('<') == ICLIENT_FLUID_EXT_FQN }
        if (!hasExt) return

        val supportedMethods = mapOf(
            "getStillTexture" to "getStillTexture",
            "getFlowingTexture" to "getFlowingTexture",
            "getOverlayTexture" to "getOverlayTexture",
            "getTintColor" to "getColor",
        )
        var allLowered = true
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "of" || mc.arguments.size != 1) continue
            val scStr = mc.scope.map { it.toString() }.orElse("")
            val isFluidExt = scStr == ICLIENT_FLUID_EXT_FQN ||
                (scStr == "IClientFluidTypeExtensions" && !isTypeShadowed(mc, "IClientFluidTypeExtensions"))
            if (!isFluidExt) continue
            val parentCall = mc.parentNode.orElse(null) as? MethodCallExpr
            val mappedMethod = parentCall?.takeIf { it.scope.orElse(null) === mc }?.let { supportedMethods[it.nameAsString] }
            if (parentCall != null && mappedMethod != null) {
                val before = parentCall.toString()
                val argExpr = mc.arguments[0].clone()
                val getAttrs = MethodCallExpr(argExpr, "getAttributes")
                parentCall.setScope(getAttrs)
                parentCall.setName(mappedMethod)
                changes += Change(file, lineOf(parentCall), "Lower IClientFluidTypeExtensions.of(...).${parentCall.nameAsString} to Fluid#getAttributes().$mappedMethod", before, parentCall.toString(), Confidence.HIGH, RULE_FLUID_CLIENT_EXT)
            } else {
                allLowered = false
                refusals += refusal(RULE_FLUID_CLIENT_EXT, file, mc, CAT_NON_LOSSLESS_FEATURE, "IClientFluidTypeExtensions usage '${parentCall ?: mc}' has no direct 1.18.2 FluidAttributes lowering")
            }
        }
        val remainingRefs = cu.findAll(ClassOrInterfaceType::class.java).any {
            matchesTypeRef(it.nameWithScope, ICLIENT_FLUID_EXT_FQN, explicitImports, wildcardPackages)
        }
        if (allLowered && !remainingRefs) {
            removableImports += ICLIENT_FLUID_EXT_FQN
        } else if (remainingRefs) {
            refusals += refusal(RULE_FLUID_CLIENT_EXT, file, null, CAT_NON_LOSSLESS_FEATURE, "IClientFluidTypeExtensions type reference has no direct 1.18.2 FluidAttributes lowering")
        }
    }

    private fun rewriteGameplayApis(
        file: Path,
        cu: CompilationUnit,
        sdkContext: Forge1192BackportSdkContext,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        removableImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ) {
        // FluidType.BUCKET_VOLUME -> FluidAttributes.BUCKET_VOLUME (1:1 constant 1000 in both Forge 1.19.2 and 1.18.2)
        val fluidTypeFqn = "net.minecraftforge.fluids.FluidType"
        val fluidAttrsFqn = "net.minecraftforge.fluids.FluidAttributes"
        for (imp in cu.imports.toList()) {
            if (imp.isStatic && !imp.isAsterisk && imp.nameAsString == "$fluidTypeFqn.BUCKET_VOLUME") {
                val before = imp.toString().trim()
                imp.setName("$fluidAttrsFqn.BUCKET_VOLUME")
                changes += Change(file, lineOf(imp), "Rewrite static import FluidType.BUCKET_VOLUME to FluidAttributes.BUCKET_VOLUME", before, imp.toString().trim(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
            }
        }
        var rewroteFluidBucketConst = false
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "BUCKET_VOLUME") continue
            val scStr = fa.scope.toString()
            val isFt = scStr == fluidTypeFqn ||
                (scStr == "FluidType" &&
                    (explicitImports["FluidType"] == fluidTypeFqn || "net.minecraftforge.fluids" in wildcardPackages) &&
                    !isTypeShadowed(fa, "FluidType"))
            if (!isFt) continue
            val before = fa.toString()
            val faRef = targetTypeRef(cu, fluidAttrsFqn, neededImports)
            fa.setScope(StaticJavaParser.parseExpression(faRef))
            rewroteFluidBucketConst = true
            changes += Change(file, lineOf(fa), "Rewrite FluidType.BUCKET_VOLUME to $faRef.BUCKET_VOLUME", before, fa.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
        }
        if (rewroteFluidBucketConst &&
            cu.findAll(NameExpr::class.java).none { it.nameAsString == "FluidType" } &&
            cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "FluidType" }
        ) {
            removableImports += fluidTypeFqn
        }

        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val mName = mc.nameAsString
            val scope = mc.scope.orElse(null)

            // ConfigScreenHandler.getScreenFactoryFor(...) -> ConfigGuiHandler.getGuiFactoryFor(...)
            if (mName == "getScreenFactoryFor" && mc.arguments.size == 1 && scope != null) {
                val scStr = scope.toString()
                val isCsh = scStr == "net.minecraftforge.client.ConfigScreenHandler" ||
                    scStr == "net.minecraftforge.client.ConfigGuiHandler" ||
                    (scStr == "ConfigScreenHandler" &&
                        (explicitImports["ConfigScreenHandler"] == "net.minecraftforge.client.ConfigScreenHandler" ||
                            "net.minecraftforge.client" in wildcardPackages) &&
                        !isTypeShadowed(mc, "ConfigScreenHandler"))
                if (isCsh) {
                    val before = mc.toString()
                    mc.setName("getGuiFactoryFor")
                    changes += Change(file, lineOf(mc), "Rewrite ConfigScreenHandler.getScreenFactoryFor(...) to ConfigGuiHandler.getGuiFactoryFor(...)", before, mc.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    continue
                }
            }

            // LevelStorageSource#loadLevelSummaries(source.findLevelCandidates()).join() -> source.getLevelList()
            if (mName == "join" && mc.arguments.isEmpty() && scope is MethodCallExpr &&
                scope.nameAsString == "loadLevelSummaries" && scope.arguments.size == 1 && scope.scope.isPresent
            ) {
                val srcExpr = scope.scope.get()
                val innerArg = scope.arguments[0] as? MethodCallExpr
                val srcFqn = resolveExprTypeFqn(srcExpr, cu, explicitImports, wildcardPackages, sdkContext)
                if (srcFqn == "net.minecraft.world.level.storage.LevelStorageSource" &&
                    innerArg != null && innerArg.nameAsString == "findLevelCandidates" &&
                    innerArg.arguments.isEmpty() && innerArg.scope.map { it.toString() == srcExpr.toString() }.orElse(false)
                ) {
                    val before = mc.toString()
                    val rep = MethodCallExpr(srcExpr.clone(), "getLevelList")
                    mc.replace(rep)
                    changes += Change(file, lineOf(rep), "Rewrite LevelStorageSource#loadLevelSummaries(findLevelCandidates()).join() to getLevelList()", before, rep.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    continue
                }
            }

            // LevelSummary#getIcon() returns Path in 1.19.2 vs File in 1.18.2 -> append .toPath() when Path is expected
            if (mName == "getIcon" && mc.arguments.isEmpty() && scope != null) {
                val scFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext)
                if (scFqn == "net.minecraft.world.level.storage.LevelSummary") {
                    val parent = mc.parentNode.orElse(null)
                    val alreadyConverted = parent is MethodCallExpr && parent.scope.orElse(null) === mc &&
                        parent.nameAsString in setOf("toPath", "toFile")
                    val expectsPath = when (parent) {
                        is AssignExpr -> parent.value === mc &&
                            resolveExprTypeFqn(parent.target, cu, explicitImports, wildcardPackages, sdkContext) == "java.nio.file.Path"
                        is VariableDeclarator -> parent.initializer.orElse(null) === mc &&
                            parent.typeAsString.substringBefore('<').substringAfterLast('.') == "Path"
                        else -> false
                    }
                    if (!alreadyConverted && expectsPath) {
                        val before = mc.toString()
                        val rep = MethodCallExpr(mc.clone(), "toPath")
                        mc.replace(rep)
                        changes += Change(file, lineOf(rep), "Adapt 1.18.2 LevelSummary#getIcon() (File) to Path via .toPath()", before, rep.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                        continue
                    }
                }
            }

            // Explicit refusal: ForgeConfigSpec.ConfigValue#getDefault() was introduced in Forge 1.19 and does not exist in 1.18.2
            if (mName == "getDefault" && mc.arguments.isEmpty() && scope != null) {
                val scFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext)?.replace('$', '.')
                val isConfigValue = scFqn != null && (
                    scFqn == "net.minecraftforge.common.ForgeConfigSpec.ConfigValue" ||
                        scFqn == "net.minecraftforge.common.ForgeConfigSpec.BooleanValue" ||
                        scFqn == "net.minecraftforge.common.ForgeConfigSpec.IntValue" ||
                        scFqn == "net.minecraftforge.common.ForgeConfigSpec.LongValue" ||
                        scFqn == "net.minecraftforge.common.ForgeConfigSpec.DoubleValue" ||
                        scFqn == "net.minecraftforge.common.ForgeConfigSpec.EnumValue" ||
                        isSubtypeOf(scFqn.replace(".ConfigValue", "\$ConfigValue"), "net.minecraftforge.common.ForgeConfigSpec\$ConfigValue", sdkContext)
                    )
                if (isConfigValue) {
                    refusals += refusal(
                        RULE_GAMEPLAY_APIS, file, mc, CAT_MISSING_TARGET_SDK,
                        "ForgeConfigSpec.ConfigValue#getDefault() was introduced in Forge 1.19 and does not exist in Forge 1.18.2",
                    )
                    continue
                }
            }

            // NetworkHooks.openScreen(...) -> NetworkHooks.openGui(...)
            if (mName == "openScreen" && scope != null) {
                val scStr = scope.toString()
                val isNh = scStr == "net.minecraftforge.network.NetworkHooks" ||
                    (scStr == "NetworkHooks" &&
                        (explicitImports["NetworkHooks"] == "net.minecraftforge.network.NetworkHooks" ||
                            "net.minecraftforge.network" in wildcardPackages) &&
                        !isTypeShadowed(mc, "NetworkHooks"))
                if (isNh) {
                    val before = mc.toString()
                    mc.setName("openGui")
                    changes += Change(file, lineOf(mc), "Rewrite NetworkHooks.openScreen to NetworkHooks.openGui", before, mc.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    continue
                }
            }

            // SimpleChannel.MessageBuilder#consumerNetworkThread(...) -> consumer(...)
            if (mName == "consumerNetworkThread" && mc.arguments.size == 1 && scope != null) {
                val scFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext)?.replace('$', '.')
                val isMsgBuilder = scFqn == "net.minecraftforge.network.simple.SimpleChannel.MessageBuilder" ||
                    ("messageBuilder(" in scope.toString() &&
                        (explicitImports["SimpleChannel"] == "net.minecraftforge.network.simple.SimpleChannel" ||
                            "net.minecraftforge.network.simple" in wildcardPackages))
                if (isMsgBuilder) {
                    val before = mc.toString()
                    mc.setName("consumer")
                    changes += Change(file, lineOf(mc), "Rewrite SimpleChannel.MessageBuilder#consumerNetworkThread to consumer", before, mc.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    continue
                }
            }

            // DataProvider.saveStable(cache, json, path) -> DataProvider.save(new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create(), cache, json, path)
            if (mName == "saveStable" && mc.arguments.size == 3 && scope != null) {
                val scStr = scope.toString()
                val isDp = scStr == "net.minecraft.data.DataProvider" ||
                    (scStr == "DataProvider" &&
                        (explicitImports["DataProvider"] == "net.minecraft.data.DataProvider" ||
                            "net.minecraft.data" in wildcardPackages) &&
                        !isTypeShadowed(mc, "DataProvider"))
                if (isDp) {
                    val before = mc.toString()
                    val gbRef = targetTypeRef(cu, "com.google.gson.GsonBuilder", neededImports)
                    mc.setName("save")
                    mc.arguments.add(0, StaticJavaParser.parseExpression("new $gbRef().setPrettyPrinting().disableHtmlEscaping().create()"))
                    changes += Change(file, lineOf(mc), "Rewrite DataProvider.saveStable(...) to 1.18.2 DataProvider.save(Gson, ...)", before, mc.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    continue
                }
            }

            // BufferUploader.drawWithShader(buf.end()) / BufferUploader.draw(buf.end()) -> buf.end(); BufferUploader.end(buf);
            if ((mName == "drawWithShader" || mName == "draw") && mc.arguments.size == 1 && scope != null) {
                val scStr = scope.toString()
                val isBu = scStr == "com.mojang.blaze3d.vertex.BufferUploader" ||
                    (scStr == "BufferUploader" &&
                        (explicitImports["BufferUploader"] == "com.mojang.blaze3d.vertex.BufferUploader" ||
                            "com.mojang.blaze3d.vertex" in wildcardPackages) &&
                        !isTypeShadowed(mc, "BufferUploader"))
                if (isBu) {
                    val argCall = mc.arguments[0] as? MethodCallExpr
                    val parentStmt = mc.parentNode.orElse(null) as? ExpressionStmt
                    val parentBlock = parentStmt?.parentNode?.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt
                    if (argCall != null && argCall.nameAsString == "end" && argCall.arguments.isEmpty() && argCall.scope.isPresent && parentStmt != null && parentBlock != null) {
                        val bufExpr = argCall.scope.get()
                        if (bufExpr is NameExpr || bufExpr is FieldAccessExpr) {
                            val before = parentStmt.toString().trim()
                            val idx = parentBlock.statements.indexOf(parentStmt)
                            if (idx >= 0) {
                                parentBlock.statements.add(idx, StaticJavaParser.parseStatement("$bufExpr.end();"))
                                mc.setName("end")
                                mc.setArguments(NodeList(bufExpr.clone()))
                                changes += Change(file, lineOf(mc), "Lower BufferUploader.$mName($bufExpr.end()) to $bufExpr.end(); BufferUploader.end($bufExpr);", before, "$bufExpr.end(); $mc;", Confidence.HIGH, RULE_GAMEPLAY_APIS)
                            }
                        } else {
                            refusals += refusal(RULE_GAMEPLAY_APIS, file, mc, CAT_EVALUATION_ORDER_UNSAFE, "BufferUploader.$mName($bufExpr.end()) has a non-simple buffer receiver expression that cannot be evaluated twice safely")
                        }
                    } else {
                        refusals += refusal(RULE_GAMEPLAY_APIS, file, mc, CAT_NON_LOSSLESS_FEATURE, "BufferUploader.$mName(...) without direct BufferBuilder#end() receiver cannot be lowered losslessly to 1.18.2 BufferUploader.end(BufferBuilder)")
                    }
                    continue
                }
            }

            // Entity/Player/ServerPlayer#sendSystemMessage(comp[, actionBar])
            if (mName == "sendSystemMessage" && mc.arguments.size in 1..2) {
                val isEntity = if (scope != null) {
                    val scFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext)
                    isSubtypeOf(scFqn, "net.minecraft.world.entity.Entity", sdkContext)
                } else {
                    val enc = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    enc != null && isClassExtendingSdk(enc, "net.minecraft.world.entity.Entity", cu, explicitImports, wildcardPackages, sdkContext)
                }
                if (isEntity) {
                    val before = mc.toString()
                    if (mc.arguments.size == 1) {
                        val utilRef = targetTypeRef(cu, "net.minecraft.Util", neededImports)
                        mc.setName("sendMessage")
                        mc.addArgument(StaticJavaParser.parseExpression("$utilRef.NIL_UUID"))
                        changes += Change(file, lineOf(mc), "Rewrite Entity#sendSystemMessage(Component) to sendMessage(Component, $utilRef.NIL_UUID)", before, mc.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    } else {
                        mc.setName("displayClientMessage")
                        changes += Change(file, lineOf(mc), "Rewrite ServerPlayer#sendSystemMessage(Component, boolean) to displayClientMessage(Component, boolean)", before, mc.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    }
                    continue
                }
            }

            // Item/ItemStack getCraftingRemainingItem / hasCraftingRemainingItem -> getContainerItem / hasContainerItem
            if (mName == "getCraftingRemainingItem" || mName == "hasCraftingRemainingItem") {
                val isItemOrStack = if (scope != null) {
                    val scFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext)
                    scFqn == "net.minecraft.world.item.ItemStack" || isSubtypeOf(scFqn, "net.minecraft.world.item.Item", sdkContext)
                } else {
                    val enc = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    enc != null && isClassExtendingSdk(enc, "net.minecraft.world.item.Item", cu, explicitImports, wildcardPackages, sdkContext)
                }
                if (isItemOrStack) {
                    val before = mc.toString()
                    mc.setName(if (mName == "getCraftingRemainingItem") "getContainerItem" else "hasContainerItem")
                    changes += Change(file, lineOf(mc), "Rewrite $mName to ${mc.nameAsString}", before, mc.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    continue
                }
            }

            // Entity#getLightLevelDependentMagicValue() -> getBrightness()
            if (mName == "getLightLevelDependentMagicValue" && mc.arguments.isEmpty()) {
                val isEntity = if (scope != null) {
                    val scFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext)
                    isSubtypeOf(scFqn, "net.minecraft.world.entity.Entity", sdkContext)
                } else {
                    val enc = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    enc != null && isClassExtendingSdk(enc, "net.minecraft.world.entity.Entity", cu, explicitImports, wildcardPackages, sdkContext)
                }
                if (isEntity) {
                    val before = mc.toString()
                    mc.setName("getBrightness")
                    changes += Change(file, lineOf(mc), "Rewrite Entity#getLightLevelDependentMagicValue() to getBrightness()", before, mc.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    continue
                }
            }

            // Minecraft#getEntityRenderDispatcher().getItemInHandRenderer() -> Minecraft#getItemInHandRenderer()
            if (mName == "getItemInHandRenderer" && mc.arguments.isEmpty() && scope is MethodCallExpr &&
                scope.nameAsString == "getEntityRenderDispatcher" && scope.arguments.isEmpty() && scope.scope.isPresent
            ) {
                val innerSc = scope.scope.get()
                val innerFqn = resolveExprTypeFqn(innerSc, cu, explicitImports, wildcardPackages, sdkContext)
                if (innerFqn == "net.minecraft.client.Minecraft" || innerSc.toString().endsWith("Minecraft.getInstance()")) {
                    val before = mc.toString()
                    mc.setScope(innerSc.clone())
                    changes += Change(file, lineOf(mc), "Route getEntityRenderDispatcher().getItemInHandRenderer() directly to Minecraft#getItemInHandRenderer()", before, mc.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    continue
                }
            }

            // DataGenerator#addProvider(boolean, provider) -> addProvider(provider) / if (cond) addProvider(provider)
            if (mName == "addProvider" && mc.arguments.size == 2 && scope != null) {
                val scFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext)
                if (scFqn == "net.minecraft.data.DataGenerator") {
                    val cond = mc.arguments[0]
                    val provider = mc.arguments[1].clone()
                    val before = mc.toString()
                    if (cond is BooleanLiteralExpr && cond.value) {
                        mc.setArguments(NodeList(provider))
                        changes += Change(file, lineOf(mc), "Rewrite DataGenerator#addProvider(true, provider) to addProvider(provider)", before, mc.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    } else {
                        val stmt = mc.parentNode.orElse(null) as? ExpressionStmt
                        if (stmt != null) {
                            val newCall = MethodCallExpr(scope.clone(), "addProvider", NodeList(provider))
                            val ifStmt = IfStmt(cond.clone(), ExpressionStmt(newCall), null)
                            stmt.replace(ifStmt)
                            changes += Change(file, lineOf(ifStmt), "Guard DataGenerator#addProvider(cond, provider) with if (cond)", before, ifStmt.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                        } else {
                            refusals += refusal(RULE_GAMEPLAY_APIS, file, mc, CAT_NON_LOSSLESS_FEATURE, "Non-statement DataGenerator#addProvider(cond, provider) cannot be lowered cleanly")
                        }
                    }
                    continue
                }
            }

            // BlockRenderDispatcher#renderSingleBlock(7 args with null trailing RenderType) -> 6 args
            if (mName == "renderSingleBlock" && mc.arguments.size == 7 && scope != null) {
                val scFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext)
                if (scFqn == "net.minecraft.client.renderer.block.BlockRenderDispatcher") {
                    if (mc.arguments[6] is NullLiteralExpr) {
                        val before = mc.toString()
                        mc.arguments.removeAt(6)
                        changes += Change(file, lineOf(mc), "Drop trailing null RenderType from BlockRenderDispatcher#renderSingleBlock", before, mc.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    } else {
                        refusals += refusal(RULE_GAMEPLAY_APIS, file, mc, CAT_NON_LOSSLESS_FEATURE, "BlockRenderDispatcher#renderSingleBlock with non-null RenderType has no lossless 1.18.2 6-arg equivalent")
                    }
                    continue
                }
            }

            // VertexConsumer#putBulkData(9 args with false trailing readExistingColor) -> 8 args
            if (mName == "putBulkData" && mc.arguments.size == 9 && scope != null) {
                val scFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext)
                if (isSubtypeOf(scFqn, "com.mojang.blaze3d.vertex.VertexConsumer", sdkContext)) {
                    val last = mc.arguments[8]
                    if (last is BooleanLiteralExpr && !last.value) {
                        val before = mc.toString()
                        mc.arguments.removeAt(8)
                        changes += Change(file, lineOf(mc), "Drop trailing false readExistingColor from VertexConsumer#putBulkData", before, mc.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    } else {
                        refusals += refusal(RULE_GAMEPLAY_APIS, file, mc, CAT_NON_LOSSLESS_FEATURE, "VertexConsumer#putBulkData with non-false readExistingColor has no lossless 1.18.2 8-arg equivalent")
                    }
                    continue
                }
            }

            // ResourceManager#getResource(rl).isPresent() -> hasResource(rl)
            if (mName == "isPresent" && mc.arguments.isEmpty() && scope is MethodCallExpr &&
                scope.nameAsString == "getResource" && scope.arguments.size == 1 && scope.scope.isPresent
            ) {
                val rmExpr = scope.scope.get()
                val rmFqn = resolveExprTypeFqn(rmExpr, cu, explicitImports, wildcardPackages, sdkContext)
                if (isSubtypeOf(rmFqn, "net.minecraft.server.packs.resources.ResourceManager", sdkContext)) {
                    val before = mc.toString()
                    val rep = MethodCallExpr(rmExpr.clone(), "hasResource", NodeList(scope.arguments[0].clone()))
                    mc.replace(rep)
                    changes += Change(file, lineOf(rep), "Rewrite ResourceManager#getResource(rl).isPresent() to hasResource(rl)", before, rep.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    continue
                }
            }

            // ResourceManager#getResource(rl).orElseThrow().open() -> getResource(rl).getInputStream()
            if (mName == "open" && mc.arguments.isEmpty() && scope is MethodCallExpr &&
                scope.nameAsString == "orElseThrow" && scope.arguments.isEmpty() && scope.scope.isPresent
            ) {
                val getRes = scope.scope.get() as? MethodCallExpr
                if (getRes != null && getRes.nameAsString == "getResource" && getRes.arguments.size == 1 && getRes.scope.isPresent) {
                    val rmExpr = getRes.scope.get()
                    val rmFqn = resolveExprTypeFqn(rmExpr, cu, explicitImports, wildcardPackages, sdkContext)
                    if (isSubtypeOf(rmFqn, "net.minecraft.server.packs.resources.ResourceProvider", sdkContext) ||
                        isSubtypeOf(rmFqn, "net.minecraft.server.packs.resources.ResourceManager", sdkContext)
                    ) {
                        val before = mc.toString()
                        val rep = MethodCallExpr(getRes.clone(), "getInputStream")
                        mc.replace(rep)
                        changes += Change(file, lineOf(rep), "Rewrite ResourceManager#getResource(rl).orElseThrow().open() to getResource(rl).getInputStream()", before, rep.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                        continue
                    }
                }
            }

            // ICondition#test(ICondition.IContext.EMPTY) -> test()
            if (mName == "test" && mc.arguments.size == 1 && scope != null) {
                val scFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext)
                if (isSubtypeOf(scFqn, "net.minecraftforge.common.crafting.conditions.ICondition", sdkContext)) {
                    val argStr = mc.arguments[0].toString()
                    if (argStr.endsWith("IContext.EMPTY")) {
                        val before = mc.toString()
                        mc.arguments.clear()
                        changes += Change(file, lineOf(mc), "Rewrite ICondition#test(IContext.EMPTY) to test()", before, mc.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    }
                }
            }
        }

        // Override method renames on Item subclasses & ICondition subclasses
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (isClassExtendingSdk(cls, "net.minecraft.world.item.Item", cu, explicitImports, wildcardPackages, sdkContext)) {
                for (md in cls.methods) {
                    if (md.nameAsString == "getCraftingRemainingItem" || md.nameAsString == "hasCraftingRemainingItem") {
                        val before = md.declarationAsString
                        md.setName(if (md.nameAsString == "getCraftingRemainingItem") "getContainerItem" else "hasContainerItem")
                        changes += Change(file, lineOf(md), "Rename Item override ${before.substringBefore('(')} to ${md.nameAsString}", before, md.declarationAsString, Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    } else if (md.nameAsString == "getEnchantmentValue" && md.parameters.size == 1 &&
                        md.parameters[0].typeAsString.substringAfterLast('.') == "ItemStack"
                    ) {
                        val pName = md.parameters[0].nameAsString
                        val usesParam = md.body.map { b -> b.findAll(NameExpr::class.java).any { it.nameAsString == pName } }.orElse(true)
                        if (usesParam) {
                            refusals += refusal(
                                RULE_GAMEPLAY_APIS, file, md, CAT_MISSING_TARGET_SDK,
                                "IForgeItem#getEnchantmentValue(ItemStack) reads stack parameter '$pName' which has no 1.18.2 Item#getEnchantmentValue() equivalent",
                            )
                        } else {
                            val before = md.declarationAsString
                            md.parameters.clear()
                            changes += Change(file, lineOf(md), "Lower unused-param IForgeItem#getEnchantmentValue(ItemStack) override to 0-arg Item#getEnchantmentValue()", before, md.declarationAsString, Confidence.HIGH, RULE_GAMEPLAY_APIS)
                        }
                    }
                }
            }
            if (isClassExtendingSdk(cls, "net.minecraftforge.common.crafting.conditions.ICondition", cu, explicitImports, wildcardPackages, sdkContext)) {
                for (md in cls.methods) {
                    if (md.nameAsString == "test" && md.parameters.size == 1 && "IContext" in md.parameters[0].typeAsString) {
                        val pName = md.parameters[0].nameAsString
                        val body = md.body.orElse(null)
                        val usedNonForwarding = body?.findAll(NameExpr::class.java)?.any { ne ->
                            if (ne.nameAsString != pName) return@any false
                            val parentCall = ne.parentNode.orElse(null) as? MethodCallExpr
                            val isForwarding = parentCall != null && parentCall.nameAsString == "test" && parentCall.arguments.size == 1
                            !isForwarding
                        } == true
                        if (usedNonForwarding) {
                            refusals += refusal(RULE_GAMEPLAY_APIS, file, md, CAT_NON_LOSSLESS_FEATURE, "ICondition#test(IContext) reads IContext parameter '$pName' which does not exist in Forge 1.18.2")
                        } else {
                            val before = md.declarationAsString
                            body?.findAll(MethodCallExpr::class.java)?.forEach { inner ->
                                if (inner.nameAsString == "test" && inner.arguments.size == 1 && inner.arguments[0].toString() == pName) {
                                    inner.arguments.clear()
                                }
                            }
                            md.parameters.clear()
                            changes += Change(file, lineOf(md), "Lower ICondition#test(IContext) override to 0-arg test()", before, md.declarationAsString, Confidence.HIGH, RULE_GAMEPLAY_APIS)
                        }
                    }
                }
            }
            // AbstractTickableSoundInstance / AbstractSoundInstance 3-arg super(sound, source, rand) -> 2-arg
            val isSoundSub = cls.extendedTypes.any {
                val n = it.nameWithScope.substringBefore('<').substringAfterLast('.')
                n == "AbstractTickableSoundInstance" || n == "AbstractSoundInstance"
            }
            if (isSoundSub) {
                for (ctor in cls.constructors) {
                    val sup = ctor.findAll(ExplicitConstructorInvocationStmt::class.java)
                        .firstOrNull { !it.isThis && it.arguments.size == 3 } ?: continue
                    val before = sup.toString()
                    sup.arguments.removeAt(2)
                    changes += Change(file, lineOf(sup), "Drop 3rd RandomSource arg from sound instance super(...)", before, sup.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                }
            }

            // Slot#initialize(ItemStack) was introduced in 1.19 (defaulting to set(ItemStack)); strip @Override when lossless
            val isSlotSub = isClassExtendingSdk(cls, "net.minecraft.world.inventory.Slot", cu, explicitImports, wildcardPackages, sdkContext)
            if (isSlotSub) {
                val initMethod = cls.methods.firstOrNull {
                    it.nameAsString == "initialize" && it.parameters.size == 1 &&
                        it.parameters[0].typeAsString.substringAfterLast('.') == "ItemStack" &&
                        it.annotations.any { ann -> ann.nameAsString.substringAfterLast('.') == "Override" }
                }
                if (initMethod != null) {
                    val setMethod = cls.methods.firstOrNull {
                        it.nameAsString == "set" && it.parameters.size == 1 &&
                            it.parameters[0].typeAsString.substringAfterLast('.') == "ItemStack"
                    }
                    val initBodyNorm = initMethod.body.map { it.toString().replace(Regex("""\s+"""), " ").trim() }.orElse("")
                    val setBodyNorm = setMethod?.body?.map { it.toString().replace(Regex("""\s+"""), " ").trim() }?.orElse("") ?: ""
                    val initParam = initMethod.parameters[0].nameAsString
                    val delegatesToSet = initBodyNorm == "{ set($initParam); }" || initBodyNorm == "{ this.set($initParam); }"
                    if ((setMethod != null && initBodyNorm == setBodyNorm) || delegatesToSet) {
                        val before = initMethod.declarationAsString
                        initMethod.annotations.removeIf { it.nameAsString.substringAfterLast('.') == "Override" }
                        changes += Change(file, lineOf(initMethod), "Remove @Override from 1.19 Slot#initialize(ItemStack) whose behavior matches set(ItemStack)", before, initMethod.declarationAsString, Confidence.HIGH, RULE_GAMEPLAY_APIS)
                    } else {
                        refusals += refusal(RULE_GAMEPLAY_APIS, file, initMethod, CAT_NON_LOSSLESS_FEATURE, "Slot#initialize(ItemStack) override diverges from Slot#set(ItemStack) and has no 1.18.2 hook")
                    }
                }
            }
        }

        // Constructor rewrites: ItemInHandLayer(parent, renderer) -> (parent), AbstractSoundInstance 3-arg -> 2-arg, ItemInput(item.builtInRegistryHolder(), nbt) -> ItemInput(item, nbt)
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val simple = oce.type.nameWithScope.substringBefore('<').substringAfterLast('.')
            if (simple == "ItemInHandLayer" && oce.arguments.size == 2) {
                val before = oce.toString()
                oce.arguments.removeAt(1)
                changes += Change(file, lineOf(oce), "Drop 2nd ItemInHandRenderer arg from ItemInHandLayer constructor", before, oce.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
            } else if ((simple == "AbstractTickableSoundInstance" || simple == "AbstractSoundInstance") && oce.arguments.size == 3) {
                val before = oce.toString()
                oce.arguments.removeAt(2)
                changes += Change(file, lineOf(oce), "Drop 3rd RandomSource arg from $simple constructor", before, oce.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
            } else if (simple == "ItemInput" && oce.arguments.size == 2) {
                val arg0 = oce.arguments[0] as? MethodCallExpr
                if (arg0 != null && arg0.nameAsString == "builtInRegistryHolder" && arg0.arguments.isEmpty() && arg0.scope.isPresent) {
                    val before = oce.toString()
                    oce.arguments[0] = arg0.scope.get().clone()
                    changes += Change(file, lineOf(oce), "Unwrap Item#builtInRegistryHolder() in 1.18.2 ItemInput(Item, CompoundTag)", before, oce.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
                }
            }
        }

        // ItemParser.ItemResult r = ItemParser.parseForItem(HolderLookup.forRegistry(Registry.ITEM), reader) -> ItemParser r = new ItemParser(reader, false).parse()
        var rewroteItemParser = false
        for (vd in cu.findAll(VariableDeclarator::class.java).toList()) {
            val tName = vd.typeAsString.substringBefore('<')
            if (tName != "ItemParser.ItemResult" && tName != "net.minecraft.commands.arguments.item.ItemParser.ItemResult") continue
            val initCall = vd.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (initCall.nameAsString != "parseForItem" || initCall.arguments.size != 2) continue
            val readerArg = initCall.arguments[1].clone()
            val varName = vd.nameAsString
            val before = vd.toString()
            val ipRef = targetTypeRef(cu, "net.minecraft.commands.arguments.item.ItemParser", neededImports)
            vd.setType(StaticJavaParser.parseType(ipRef))
            vd.setInitializer(StaticJavaParser.parseExpression("new $ipRef($readerArg, false).parse()"))
            val parentBlock = vd.findAncestor(com.github.javaparser.ast.stmt.BlockStmt::class.java).orElse(null)
            if (parentBlock != null) {
                for (mc in parentBlock.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString in setOf("value", "get") && mc.arguments.isEmpty()) {
                        val inner = mc.scope.orElse(null) as? MethodCallExpr
                        if (inner != null && inner.nameAsString == "item" && inner.arguments.isEmpty() &&
                            inner.scope.map { it.toString() == varName }.orElse(false)
                        ) {
                            mc.replace(MethodCallExpr(NameExpr(varName), "getItem"))
                        }
                    } else if (mc.nameAsString == "item" && mc.arguments.isEmpty() &&
                        mc.scope.map { it.toString() == varName }.orElse(false)
                    ) {
                        mc.setName("getItem")
                    } else if (mc.nameAsString == "nbt" && mc.arguments.isEmpty() &&
                        mc.scope.map { it.toString() == varName }.orElse(false)
                    ) {
                        mc.setName("getNbt")
                    }
                }
            }
            rewroteItemParser = true
            changes += Change(file, lineOf(vd), "Rewrite 1.19 ItemParser.parseForItem(...) to 1.18.2 new ItemParser(reader, false).parse()", before, vd.toString(), Confidence.HIGH, RULE_GAMEPLAY_APIS)
        }
        if (rewroteItemParser && cu.findAll(NameExpr::class.java).none { it.nameAsString == "HolderLookup" }) {
            removableImports += "net.minecraft.core.HolderLookup"
        }
    }
}

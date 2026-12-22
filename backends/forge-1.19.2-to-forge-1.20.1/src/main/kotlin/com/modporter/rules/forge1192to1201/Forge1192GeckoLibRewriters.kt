package com.modporter.rules.forge1192to1201

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.FileRewriteContext
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_GECKOLIB4
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_MIXIN_DESCRIPTORS
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.isLocalOrParamNamed
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.isSubtypeOf
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.resolveExprType
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.resolveTypeName
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.typeFqn

/**
 * Universal GeckoLib 3 -> GeckoLib 4 AST migration rules.
 * Strictly guarded by target catalog bytecode proof (only runs when GeckoLib 3 is absent
 * and GeckoLib 4 `GeoAnimatable` is present in the resolved target SDK/catalog).
 */
internal object Forge1192GeckoLibRewriters {

    private val TYPE_RENAMES: Map<String, String> = linkedMapOf(
        "software.bernie.geckolib3.GeckoLib" to "software.bernie.geckolib.GeckoLib",
        "software.bernie.geckolib3.core.PlayState" to "software.bernie.geckolib.core.object.PlayState",
        "software.bernie.geckolib3.core.util.Color" to "software.bernie.geckolib.core.object.Color",
        "software.bernie.geckolib3.core.builder.AnimationBuilder" to "software.bernie.geckolib.core.animation.RawAnimation",
        "software.bernie.geckolib3.core.builder.ILoopType.EDefaultLoopTypes" to "software.bernie.geckolib.core.animation.Animation.LoopType",
        "software.bernie.geckolib3.core.builder.ILoopType" to "software.bernie.geckolib.core.animation.Animation.LoopType",
        "software.bernie.geckolib3.core.controller.AnimationController" to "software.bernie.geckolib.core.animation.AnimationController",
        "software.bernie.geckolib3.core.event.predicate.AnimationEvent" to "software.bernie.geckolib.core.animation.AnimationState",
        "software.bernie.geckolib3.core.manager.AnimationData" to "software.bernie.geckolib.core.animation.AnimatableManager.ControllerRegistrar",
        "software.bernie.geckolib3.core.manager.AnimationFactory" to "software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache",
        "software.bernie.geckolib3.core.molang.MolangParser" to "software.bernie.geckolib.core.molang.MolangParser",
        "software.bernie.geckolib3.core.processor.IBone" to "software.bernie.geckolib.core.animatable.model.CoreGeoBone",
        "software.bernie.geckolib3.geo.render.built.GeoBone" to "software.bernie.geckolib.cache.object.GeoBone",
        "software.bernie.geckolib3.geo.render.built.GeoCube" to "software.bernie.geckolib.cache.object.GeoCube",
        "software.bernie.geckolib3.model.AnimatedGeoModel" to "software.bernie.geckolib.model.GeoModel",
        "software.bernie.geckolib3.model.provider.GeoModelProvider" to "software.bernie.geckolib.model.GeoModel",
        "software.bernie.geckolib3.model.provider.data.EntityModelData" to "software.bernie.geckolib.model.data.EntityModelData",
        "software.bernie.geckolib3.renderers.geo.GeoArmorRenderer" to "software.bernie.geckolib.renderer.GeoArmorRenderer",
        "software.bernie.geckolib3.renderers.geo.GeoEntityRenderer" to "software.bernie.geckolib.renderer.GeoEntityRenderer",
        "software.bernie.geckolib3.renderers.geo.ExtendedGeoEntityRenderer" to "software.bernie.geckolib.renderer.DynamicGeoEntityRenderer",
        "software.bernie.geckolib3.renderers.geo.GeoProjectilesRenderer" to "software.bernie.geckolib.renderer.GeoEntityRenderer",
        "software.bernie.geckolib3.renderers.geo.GeoLayerRenderer" to "software.bernie.geckolib.renderer.layer.GeoRenderLayer",
        "software.bernie.geckolib3.renderers.geo.IGeoRenderer" to "software.bernie.geckolib.renderer.GeoRenderer",
        "software.bernie.geckolib3.renderers.geo.GeoItemRenderer" to "software.bernie.geckolib.renderer.GeoItemRenderer",
        "software.bernie.geckolib3.resource.GeckoLibCache" to "software.bernie.geckolib.cache.GeckoLibCache",
        "software.bernie.geckolib3.util.GeckoLibUtil" to "software.bernie.geckolib.util.GeckoLibUtil",
        "software.bernie.geckolib3.util.RenderUtils" to "software.bernie.geckolib.util.RenderUtils",
    )

    private val LEGACY_RENDER_UTILS_SWAPS: Map<String, String> = mapOf(
        "translate" to "translateMatrixToBone",
        "moveToPivot" to "translateToPivotPoint",
        "rotate" to "rotateMatrixAroundBone",
        "scale" to "scaleMatrixForBone",
        "moveBackFromPivot" to "translateAwayFromPivotPoint",
    )

    private val DEFAULT_BIPED_BONE_IDENTS: Map<String, String> = mapOf(
        "LEFT_HAND_BONE_IDENT" to "bipedHandLeft",
        "RIGHT_HAND_BONE_IDENT" to "bipedHandRight",
        "POTION_BONE_IDENT" to "bipedPotionSlot",
        "HEAD_BONE_IDENT" to "bipedHead",
        "BODY_BONE_IDENT" to "bipedBody",
        "LEFT_ARM_BONE_IDENT" to "bipedArmLeft",
        "RIGHT_ARM_BONE_IDENT" to "bipedArmRight",
        "LEFT_LEG_BONE_IDENT" to "bipedLegLeft",
        "RIGHT_LEG_BONE_IDENT" to "bipedLegRight",
        "LEFT_BOOT_BONE_IDENT" to "bipedBootLeft",
        "RIGHT_BOOT_BONE_IDENT" to "bipedBootRight",
        "CAPE_BONE_IDENT" to "bipedCape",
        "HAT_BONE_IDENT" to "bipedHat",
    )

    private val EXTENDED_RENDERER_REMOVED_HOOKS: Set<String> = setOf(
        "isArmorBone",
        "getTextureForBone",
        "getHeldItemForBone",
        "getCameraTransformForItemAtBone",
        "preRenderItem",
        "postRenderItem",
        "getHeldBlockForBone",
        "preRenderBlock",
        "postRenderBlock",
        "getArmorForBone",
        "getEquipmentSlotForBone",
        "getEquipmentSlotForArmorBone",
        "getArmorPartForBone",
        "prepareArmorPositionAndScale",
        "setLimbBoneVisible",
        "preparePositionRotationScale",
    )

    private val EXTENDED_RENDERER_EQUIP_FIELDS: List<Pair<String, String>> = listOf(
        "mainHand" to "MAINHAND",
        "offHand" to "OFFHAND",
        "helmet" to "HEAD",
        "chestplate" to "CHEST",
        "leggings" to "LEGS",
        "boots" to "FEET",
    )

    fun isGeckoLib4MigrationActive(ctx: FileRewriteContext): Boolean {
        val targetIndex = ctx.sdkContext.targetIndex ?: return false
        return !targetIndex.has("software.bernie.geckolib3.core.IAnimatable") &&
            targetIndex.has("software.bernie.geckolib.core.animatable.GeoAnimatable")
    }

    fun rewriteFile(ctx: FileRewriteContext) {
        if (!isGeckoLib4MigrationActive(ctx)) return
        val hasGeckoImportOrRef = ctx.cu.imports.any {
            it.nameAsString.startsWith("software.bernie.geckolib3") ||
                it.nameAsString == "software.bernie.example.client.DefaultBipedBoneIdents"
        } ||
            ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java).any { td ->
                val fqn = typeFqn(ctx.cu, td)
                isSubtypeOf(fqn, "software.bernie.geckolib3.core.IAnimatable", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib3.renderers.geo.GeoArmorRenderer", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib3.renderers.geo.GeoEntityRenderer", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib3.renderers.geo.GeoProjectilesRenderer", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib3.renderers.geo.ExtendedGeoEntityRenderer", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib3.model.AnimatedGeoModel", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib3.item.GeoArmorItem", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib.core.animatable.GeoAnimatable", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib.renderer.GeoArmorRenderer", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib.model.GeoModel", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib.renderer.GeoEntityRenderer", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib.renderer.DynamicGeoEntityRenderer", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib.renderer.layer.GeoRenderLayer", ctx)
            }
        if (!hasGeckoImportOrRef) return

        val hadArmorItemBase = ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)
            .filter { td -> td.extendedTypes.any { it.nameAsString.substringAfterLast('.') == "GeoArmorItem" } }
            .map { typeFqn(ctx.cu, it) }
            .toSet()
        val armorRendererClasses = ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)
            .filter { td ->
                val fqn = typeFqn(ctx.cu, td)
                td.extendedTypes.any { it.nameAsString.substringAfterLast('.') == "GeoArmorRenderer" } ||
                    isSubtypeOf(fqn, "software.bernie.geckolib3.renderers.geo.GeoArmorRenderer", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib.renderer.GeoArmorRenderer", ctx)
            }
            .toSet()
        val geoModelClasses = ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)
            .filter { td ->
                val fqn = typeFqn(ctx.cu, td)
                td.extendedTypes.any {
                    val s = it.nameAsString.substringAfterLast('.')
                    s == "AnimatedGeoModel" || s == "GeoModelProvider" || s == "GeoModel"
                } || isSubtypeOf(fqn, "software.bernie.geckolib3.model.AnimatedGeoModel", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib.model.GeoModel", ctx)
            }
            .toSet()
        val geoEntityRendererClasses = ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)
            .filter { td ->
                val fqn = typeFqn(ctx.cu, td)
                td.extendedTypes.any {
                    val s = it.nameAsString.substringAfterLast('.')
                    s == "GeoEntityRenderer" || s == "GeoProjectilesRenderer" || s == "ExtendedGeoEntityRenderer"
                } || isSubtypeOf(fqn, "software.bernie.geckolib3.renderers.geo.GeoEntityRenderer", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib3.renderers.geo.GeoProjectilesRenderer", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib3.renderers.geo.ExtendedGeoEntityRenderer", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib.renderer.GeoEntityRenderer", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib.renderer.DynamicGeoEntityRenderer", ctx)
            }
            .toSet()
        val geoLayerClasses = ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)
            .filter { td ->
                val fqn = typeFqn(ctx.cu, td)
                td.extendedTypes.any { it.nameAsString.substringAfterLast('.') in setOf("GeoLayerRenderer", "GeoRenderLayer") } ||
                    isSubtypeOf(fqn, "software.bernie.geckolib3.renderers.geo.GeoLayerRenderer", ctx) ||
                    isSubtypeOf(fqn, "software.bernie.geckolib.renderer.layer.GeoRenderLayer", ctx)
            }
            .toSet()

        val extendedRendererClasses = ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)
            .filter { td ->
                td.extendedTypes.any { it.nameAsString.substringAfterLast('.') == "ExtendedGeoEntityRenderer" }
            }
            .toSet()

        rewriteArmorRendererRegistrations(ctx)
        rewriteGeoArmorItemAndAnimatable(ctx, hadArmorItemBase)
        rewriteGeoArmorRendererBodies(ctx, armorRendererClasses)
        rewriteGeoEntityRendererBodies(ctx, geoEntityRendererClasses)
        rewriteExtendedGeoEntityRendererBodies(ctx, extendedRendererClasses)
        rewriteGeoLayerRendererBodies(ctx, geoLayerClasses)
        rewriteGeoModelMethods(ctx, geoModelClasses)
        rewriteAnimationBuildersAndFactories(ctx)
        rewriteBoneAndEntityModelDataAccess(ctx)
        rewriteRenderAndMolangHelpers(ctx)
        rewriteGeckoLibMixinTargets(ctx)
        rewriteDefaultBipedBoneIdents(ctx)
        rewriteTypesAndImports(ctx)
    }

    private fun rewriteArmorRendererRegistrations(ctx: FileRewriteContext) {
        val callerImports = ctx.cu.imports.map { it.nameAsString + if (it.isAsterisk) ".*" else "" }.toSet()
        for (stmt in ctx.cu.findAll(ExpressionStmt::class.java).toList()) {
            val call = stmt.expression as? MethodCallExpr ?: continue
            if (call.nameAsString != "registerArmorRenderer" || call.arguments.size != 2) continue
            val scopeStr = call.scope.map { it.toString() }.orElse("")
            if (scopeStr != "GeoArmorRenderer" && scopeStr != "software.bernie.geckolib3.renderers.geo.GeoArmorRenderer") continue
            val classArg = call.arguments[0] as? ClassExpr ?: continue
            val armorSimple = classArg.type.asString().substringAfterLast('.')
            val armorFqn = resolveTypeName(classArg.type.asString(), ctx)
                ?: ctx.impMap[armorSimple]
                ?: continue
            val supplierExpr = call.arguments[1].toString()
            val referencedImports = callerImports.filter { imp ->
                if (imp.endsWith(".*")) {
                    !imp.startsWith("software.bernie.geckolib3")
                } else {
                    val simple = imp.substringAfterLast('.')
                    !imp.startsWith("software.bernie.geckolib3") && Regex("""\b${Regex.escape(simple)}\b""").containsMatchIn(supplierExpr)
                }
            }.toSet()
            ctx.sdkContext.recordGeoArmorRenderer(
                ctx.project,
                Forge1192SdkContext.GeoArmorRendererReg(armorFqn, supplierExpr, referencedImports),
            )
            val before = stmt.toString().trim()
            val line = ctx.lineOf(stmt)
            stmt.remove()
            ctx.record(
                line,
                "Remove removed GeckoLib 3 GeoArmorRenderer.registerArmorRenderer(...) (migrated to IClientItemExtensions.getHumanoidArmorModel)",
                before,
                "",
                RULE_GECKOLIB4,
            )
        }
    }

    private fun rewriteGeoArmorItemAndAnimatable(ctx: FileRewriteContext, hadArmorItemBase: Set<String>) {
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val fqn = typeFqn(ctx.cu, td)
            val extendsGeoArmor = td.extendedTypes.any { it.nameAsString.substringAfterLast('.') == "GeoArmorItem" }
            if (extendsGeoArmor) {
                for (ext in td.extendedTypes.toList()) {
                    if (ext.nameAsString.substringAfterLast('.') == "GeoArmorItem") {
                        val before = ext.toString()
                        ext.setName("ArmorItem")
                        ext.setScope(null)
                        ctx.addImport("net.minecraft.world.item.ArmorItem")
                        ctx.record(ctx.lineOf(ext), "Migrate removed GeckoLib 3 GeoArmorItem superclass to vanilla ArmorItem", before, ext.toString(), RULE_GECKOLIB4)
                    }
                }
                val hasGeoItem = td.implementedTypes.any { it.nameAsString.substringAfterLast('.') == "GeoItem" }
                if (!hasGeoItem) {
                    td.addImplementedType("GeoItem")
                    ctx.addImport("software.bernie.geckolib.animatable.GeoItem")
                    ctx.record(ctx.lineOf(td), "Implement GeckoLib 4 GeoItem on migrated ArmorItem subclass", td.nameAsString, "${td.nameAsString} implements GeoItem", RULE_GECKOLIB4)
                }
                td.implementedTypes.filter { it.nameAsString.substringAfterLast('.') == "IAnimatable" }.toList().forEach { impl ->
                    impl.remove()
                    ctx.record(ctx.lineOf(td), "Remove redundant IAnimatable in favor of GeoItem", "IAnimatable", "", RULE_GECKOLIB4)
                }
            }

            // Replace implements IAnimatable with appropriate GeckoLib 4 interface
            for (impl in td.implementedTypes.toList()) {
                val simple = impl.nameAsString.substringAfterLast('.')
                if (simple == "IAnimatable") {
                    val target = when {
                        td.isInterface -> "software.bernie.geckolib.core.animatable.GeoAnimatable"
                        fqn in hadArmorItemBase || isSubtypeOf(fqn, "net.minecraft.world.item.Item", ctx) ->
                            "software.bernie.geckolib.animatable.GeoItem"
                        isSubtypeOf(fqn, "net.minecraft.world.entity.Entity", ctx) ->
                            "software.bernie.geckolib.animatable.GeoEntity"
                        isSubtypeOf(fqn, "net.minecraft.world.level.block.entity.BlockEntity", ctx) ->
                            "software.bernie.geckolib.animatable.GeoBlockEntity"
                        else -> "software.bernie.geckolib.core.animatable.GeoAnimatable"
                    }
                    val targetSimple = target.substringAfterLast('.')
                    val before = impl.toString()
                    impl.setName(targetSimple)
                    impl.setScope(null)
                    ctx.addImport(target)
                    ctx.record(ctx.lineOf(impl), "Migrate GeckoLib 3 IAnimatable to GeckoLib 4 $targetSimple", before, targetSimple, RULE_GECKOLIB4)
                } else if (simple == "IAnimationTickable") {
                    impl.remove()
                    ctx.record(ctx.lineOf(td), "Remove deleted GeckoLib 3 IAnimationTickable interface", "IAnimationTickable", "", RULE_GECKOLIB4)
                    for (md in td.methods) {
                        if (md.nameAsString == "tickTimer" && md.parameters.isEmpty()) {
                            md.annotations.filter { it.nameAsString == "Override" }.toList().forEach { it.remove() }
                        }
                    }
                }
            }

            // Rename getFactory() -> getAnimatableInstanceCache() declaration
            for (md in td.methods) {
                if (md.nameAsString == "getFactory" && md.parameters.isEmpty()) {
                    val ret = md.type.asString().substringAfterLast('.')
                    if (ret == "AnimationFactory" || ret == "AnimatableInstanceCache") {
                        md.setName("getAnimatableInstanceCache")
                        md.setType(StaticJavaParser.parseType("AnimatableInstanceCache"))
                        ctx.addImport("software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache")
                        ctx.record(ctx.lineOf(md), "Migrate GeckoLib 3 getFactory() to getAnimatableInstanceCache()", "getFactory()", "getAnimatableInstanceCache()", RULE_GECKOLIB4)
                    }
                } else if (md.nameAsString == "registerControllers" && md.parameters.size == 1) {
                    val p = md.parameters[0]
                    if (p.type.asString().substringAfterLast('.') == "AnimationData") {
                        val before = p.toString()
                        p.setType(StaticJavaParser.parseType("AnimatableManager.ControllerRegistrar"))
                        ctx.addImport("software.bernie.geckolib.core.animation.AnimatableManager")
                        ctx.record(ctx.lineOf(p), "Migrate registerControllers(AnimationData) to AnimatableManager.ControllerRegistrar", before, p.toString(), RULE_GECKOLIB4)
                        for (mc in md.findAll(MethodCallExpr::class.java)) {
                            if (mc.nameAsString == "addAnimationController" && mc.scope.map { it.toString() }.orElse("") == p.nameAsString) {
                                mc.setName("add")
                                ctx.record(ctx.lineOf(mc), "Migrate AnimationData#addAnimationController to ControllerRegistrar#add", "addAnimationController", "add", RULE_GECKOLIB4)
                            }
                        }
                    }
                }
            }

            // Rewrite inline GeoArmorRenderer.getRenderer(...) inside initializeClient
            for (md in td.methods) {
                if (md.nameAsString != "initializeClient") continue
                for (getModelMd in md.findAll(MethodDeclaration::class.java)) {
                    if (getModelMd.nameAsString != "getHumanoidArmorModel" || getModelMd.parameters.size != 4) continue
                    val bodyStr = getModelMd.body.map { it.toString() }.orElse("")
                    if ("GeoArmorRenderer.getRenderer(" !in bodyStr) continue
                    val pEntity = getModelMd.parameters[0].nameAsString
                    val pStack = getModelMd.parameters[1].nameAsString
                    val pSlot = getModelMd.parameters[2].nameAsString
                    val pDefault = getModelMd.parameters[3].nameAsString
                    val anonObj = getModelMd.findAncestor(ObjectCreationExpr::class.java).orElse(null)
                    if (anonObj != null && anonObj.anonymousClassBody.isPresent) {
                        val bodyList = anonObj.anonymousClassBody.get()
                        if (bodyList.none { it.toString().contains("modporterGeoArmorRenderer") }) {
                            bodyList.add(0, StaticJavaParser.parseBodyDeclaration("private GeoArmorRenderer<?> modporterGeoArmorRenderer;"))
                        }
                        val before = bodyStr
                        getModelMd.setBody(
                            StaticJavaParser.parseBlock(
                                "{\n" +
                                    "    if (this.modporterGeoArmorRenderer == null) {\n" +
                                    "        throw new IllegalStateException(\"No GeckoLib 4 GeoArmorRenderer registered for \" + getClass().getName());\n" +
                                    "    }\n" +
                                    "    this.modporterGeoArmorRenderer.prepForRender($pEntity, $pStack, $pSlot, $pDefault);\n" +
                                    "    return this.modporterGeoArmorRenderer;\n" +
                                    "}"
                            )
                        )
                        ctx.addImport("software.bernie.geckolib.renderer.GeoArmorRenderer")
                        ctx.record(ctx.lineOf(getModelMd), "Migrate GeoArmorRenderer.getRenderer(...) to GeckoLib 4 prepForRender(...)", before, getModelMd.body.get().toString(), RULE_GECKOLIB4)
                    }
                }
            }
        }
    }

    private fun rewriteGeoArmorRendererBodies(ctx: FileRewriteContext, armorRendererClasses: Set<ClassOrInterfaceDeclaration>) {
        for (td in armorRendererClasses) {
            // Rewrite 9-arg renderRecursively(GeoBone, PoseStack, VertexConsumer, int, int, float, float, float, float)
            for (md in td.methods.toList()) {
                if (md.nameAsString == "renderRecursively" && md.parameters.size == 9) {
                    val pBone = md.parameters[0].nameAsString
                    val pPose = md.parameters[1].nameAsString
                    val pBuf = md.parameters[2].nameAsString
                    val pLight = md.parameters[3].nameAsString
                    val pOverlay = md.parameters[4].nameAsString
                    val pR = md.parameters[5].nameAsString
                    val pG = md.parameters[6].nameAsString
                    val pB = md.parameters[7].nameAsString
                    val pA = md.parameters[8].nameAsString
                    val elemType = td.typeParameters.firstOrNull()?.nameAsString ?: "T"
                    val beforeSig = md.declarationAsString
                    md.setParameters(
                        NodeList(
                            Parameter(StaticJavaParser.parseType("PoseStack"), pPose),
                            Parameter(StaticJavaParser.parseType(elemType), "animatable"),
                            Parameter(StaticJavaParser.parseType("GeoBone"), pBone),
                            Parameter(StaticJavaParser.parseType("RenderType"), "renderType"),
                            Parameter(StaticJavaParser.parseType("MultiBufferSource"), "bufferSource"),
                            Parameter(StaticJavaParser.parseType("VertexConsumer"), pBuf),
                            Parameter(StaticJavaParser.parseType("boolean"), "isReRender"),
                            Parameter(StaticJavaParser.parseType("float"), "partialTick"),
                            Parameter(StaticJavaParser.parseType("int"), pLight),
                            Parameter(StaticJavaParser.parseType("int"), pOverlay),
                            Parameter(StaticJavaParser.parseType("float"), pR),
                            Parameter(StaticJavaParser.parseType("float"), pG),
                            Parameter(StaticJavaParser.parseType("float"), pB),
                            Parameter(StaticJavaParser.parseType("float"), pA),
                        )
                    )
                    ctx.addImport("net.minecraft.client.renderer.RenderType")
                    ctx.addImport("net.minecraft.client.renderer.MultiBufferSource")
                    ctx.addImport("com.mojang.blaze3d.vertex.PoseStack")
                    ctx.addImport("com.mojang.blaze3d.vertex.VertexConsumer")
                    md.body.ifPresent { body ->
                        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (mc.nameAsString == "renderCubesOfBone" && mc.arguments.size == 9) {
                                val a0 = mc.arguments[0].clone()
                                val a1 = mc.arguments[1].clone()
                                mc.setArgument(0, a1)
                                mc.setArgument(1, a0)
                            } else if (mc.nameAsString == "renderChildBones" && mc.arguments.size == 9) {
                                val newArgs = NodeList(
                                    mc.arguments[1].clone(),
                                    NameExpr("animatable"),
                                    mc.arguments[0].clone(),
                                    NameExpr("renderType"),
                                    NameExpr("bufferSource"),
                                    mc.arguments[2].clone(),
                                    NameExpr("isReRender"),
                                    NameExpr("partialTick"),
                                    mc.arguments[3].clone(),
                                    mc.arguments[4].clone(),
                                    mc.arguments[5].clone(),
                                    mc.arguments[6].clone(),
                                    mc.arguments[7].clone(),
                                    mc.arguments[8].clone(),
                                )
                                mc.setArguments(newArgs)
                            }
                        }
                    }
                    ctx.record(ctx.lineOf(md), "Migrate GeoArmorRenderer#renderRecursively to GeckoLib 4 14-arg signature", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
                } else if (md.nameAsString == "renderCubesOfBone" && md.parameters.size == 9 &&
                    md.parameters[0].type.asString().substringAfterLast('.') == "GeoBone"
                ) {
                    val beforeSig = md.declarationAsString
                    val p0 = md.parameters[0].clone()
                    val p1 = md.parameters[1].clone()
                    md.setParameter(0, p1)
                    md.setParameter(1, p0)
                    ctx.record(ctx.lineOf(md), "Swap GeoBone/PoseStack params on GeoArmorRenderer#renderCubesOfBone for GeckoLib 4", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
                }
            }

            // Rewrite renderCube(cube, poseStack, ...) -> renderCube(poseStack, cube, ...)
            for (mc in td.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "renderCube" && mc.arguments.size == 9) {
                    val arg0Type = resolveExprType(mc.arguments[0], ctx) ?: ""
                    if (arg0Type.substringAfterLast('.') == "GeoCube" || mc.arguments[0].toString().contains("cube")) {
                        val before = mc.toString()
                        val a0 = mc.arguments[0].clone()
                        val a1 = mc.arguments[1].clone()
                        mc.setArgument(0, a1)
                        mc.setArgument(1, a0)
                        ctx.record(ctx.lineOf(mc), "Swap GeoCube/PoseStack args on renderCube(...) for GeckoLib 4", before, mc.toString(), RULE_GECKOLIB4)
                    }
                }
            }

            // Rewrite GeoArmorRenderer#getGeoModelProvider() -> getGeoModel()
            for (mc in td.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "getGeoModelProvider" && mc.arguments.isEmpty()) {
                    val before = mc.toString()
                    mc.setName("getGeoModel")
                    ctx.record(ctx.lineOf(mc), "Migrate GeoArmorRenderer#getGeoModelProvider() to getGeoModel()", before, mc.toString(), RULE_GECKOLIB4)
                }
            }

            // Rewrite getGeoModel().getBone(x) assigned to a bone variable -> .orElse(null)
            for (vd in td.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).toList()) {
                val init = vd.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (init.nameAsString != "getBone" || init.arguments.size != 1) continue
                val sc = init.scope.orElse(null) as? MethodCallExpr ?: continue
                if (sc.nameAsString != "getGeoModel") continue
                val vt = vd.type.asString().substringAfterLast('.')
                if (vt !in setOf("IBone", "CoreGeoBone", "GeoBone")) continue
                val before = init.toString()
                val unwrapped = MethodCallExpr(init.clone(), "orElse", NodeList(com.github.javaparser.ast.expr.NullLiteralExpr()))
                init.replace(unwrapped)
                ctx.record(ctx.lineOf(unwrapped), "Unwrap Optional<GeoBone> from GeoModel#getBone(...)", before, unwrapped.toString(), RULE_GECKOLIB4)
            }

            val armorTypeArg = td.extendedTypes.firstOrNull()?.typeArguments?.orElse(null)?.firstOrNull()?.asString() ?: "GeoAnimatable"
            val bipedPartNames = setOf("head", "body", "rightArm", "leftArm", "rightLeg", "leftLeg")
            for (md in td.methods.toList()) {
                if (md.nameAsString == "preparePositionRotationScale") {
                    md.annotations.filter { it.nameAsString == "Override" }.toList().forEach { it.remove() }
                    ctx.record(ctx.lineOf(md), "Remove @Override from removed GeoArmorRenderer#preparePositionRotationScale", "@Override", "", RULE_GECKOLIB4)
                } else if (md.nameAsString == "fitToBiped" && md.parameters.isEmpty()) {
                    val beforeSig = md.declarationAsString
                    md.setName("applyBaseTransformations")
                    md.setModifiers(com.github.javaparser.ast.Modifier.Keyword.PROTECTED)
                    md.setParameters(NodeList(StaticJavaParser.parseParameter("HumanoidModel<?> baseModel")))
                    ctx.addImport("net.minecraft.client.model.HumanoidModel")
                    md.body.ifPresent { body ->
                        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (mc.nameAsString == "fitToBiped" && mc.scope.orElse(null)?.toString() == "super") {
                                mc.setName("applyBaseTransformations")
                                mc.setArguments(NodeList(NameExpr("baseModel")))
                            }
                        }
                        for (fa in body.findAll(FieldAccessExpr::class.java).toList()) {
                            if (fa.scope is ThisExpr && fa.nameAsString in bipedPartNames) {
                                fa.setScope(NameExpr("baseModel"))
                            }
                        }
                    }
                    ctx.record(ctx.lineOf(md), "Migrate GeoArmorRenderer#fitToBiped() to applyBaseTransformations(HumanoidModel<?>)", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
                } else if (md.nameAsString == "applySlot" && md.parameters.size == 1) {
                    val beforeSig = md.declarationAsString
                    val p0 = md.parameters[0].clone()
                    md.setName("applyBoneVisibilityBySlot")
                    md.setModifiers(com.github.javaparser.ast.Modifier.Keyword.PROTECTED)
                    md.setType(com.github.javaparser.ast.type.VoidType())
                    md.setParameters(NodeList(p0))
                    md.body.ifPresent { body ->
                        for (st in body.statements.toList()) {
                            if (st is com.github.javaparser.ast.stmt.ReturnStmt) {
                                st.remove()
                            } else if (st is ExpressionStmt) {
                                val mc = st.expression as? MethodCallExpr ?: continue
                                if (mc.nameAsString == "getModel" && mc.scope.map { it.toString().contains("getGeoModel()") }.orElse(false)) {
                                    st.remove()
                                }
                            }
                        }
                        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (mc.nameAsString == "applySlot" && mc.scope.orElse(null)?.toString() == "super") {
                                mc.setName("applyBoneVisibilityBySlot")
                            } else if (mc.nameAsString == "getAndHideBone" && mc.arguments.size == 1) {
                                val arg = mc.arguments[0].clone()
                                val repl = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                                    "this.getGeoModel().getBone($arg).map(_mpB -> { _mpB.setHidden(true); return _mpB; }).orElse(null)"
                                )
                                mc.replace(repl)
                            }
                        }
                    }
                    ctx.record(ctx.lineOf(md), "Migrate GeoArmorRenderer#applySlot(EquipmentSlot) to applyBoneVisibilityBySlot(EquipmentSlot)", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
                } else if (md.nameAsString == "render" && md.parameters.size == 4 &&
                    md.parameters[0].type.asString() == "float" &&
                    md.parameters[1].type.asString().substringAfterLast('.') == "PoseStack"
                ) {
                    val beforeSig = md.declarationAsString
                    val pPartial = md.parameters[0].clone()
                    val pStack = md.parameters[1].clone()
                    val pBuf = md.parameters[2].clone()
                    val pLight = md.parameters[3].clone()
                    md.setName("preRender")
                    md.setParameters(
                        NodeList(
                            pStack,
                            StaticJavaParser.parseParameter("$armorTypeArg animatable"),
                            StaticJavaParser.parseParameter("BakedGeoModel _mpModel"),
                            StaticJavaParser.parseParameter("MultiBufferSource _mpBufferSource"),
                            pBuf,
                            StaticJavaParser.parseParameter("boolean _mpIsReRender"),
                            pPartial,
                            pLight,
                            StaticJavaParser.parseParameter("int _mpPackedOverlay"),
                            StaticJavaParser.parseParameter("float _mpRed"),
                            StaticJavaParser.parseParameter("float _mpGreen"),
                            StaticJavaParser.parseParameter("float _mpBlue"),
                            StaticJavaParser.parseParameter("float _mpAlpha"),
                        ),
                    )
                    ctx.addImport("software.bernie.geckolib.cache.object.BakedGeoModel")
                    ctx.addImport("net.minecraft.client.renderer.MultiBufferSource")
                    if (armorTypeArg == "GeoAnimatable") {
                        ctx.addImport("software.bernie.geckolib.core.animatable.GeoAnimatable")
                    }
                    md.body.ifPresent { body ->
                        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (mc.nameAsString == "render" && mc.scope.orElse(null)?.toString() == "super" && mc.arguments.size == 4) {
                                mc.setName("preRender")
                                mc.setArguments(
                                    NodeList(
                                        pStack.nameAsExpression.clone(), NameExpr("animatable"), NameExpr("_mpModel"),
                                        NameExpr("_mpBufferSource"), pBuf.nameAsExpression.clone(), NameExpr("_mpIsReRender"),
                                        pPartial.nameAsExpression.clone(), pLight.nameAsExpression.clone(), NameExpr("_mpPackedOverlay"),
                                        NameExpr("_mpRed"), NameExpr("_mpGreen"), NameExpr("_mpBlue"), NameExpr("_mpAlpha"),
                                    ),
                                )
                            }
                        }
                    }
                    ctx.record(ctx.lineOf(md), "Migrate GeoArmorRenderer#render 4-arg to GeckoLib 4 preRender 13-arg", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
                }
            }

            // Rewrite this.currentArmorItem / currentArmorItem -> this.animatable
            for (fa in td.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString == "currentArmorItem" && fa.scope is ThisExpr) {
                    val before = fa.toString()
                    fa.setName("animatable")
                    ctx.record(ctx.lineOf(fa), "Migrate GeoArmorRenderer#currentArmorItem to animatable", before, fa.toString(), RULE_GECKOLIB4)
                }
            }
            for (ne in td.findAll(NameExpr::class.java).toList()) {
                if (ne.nameAsString == "currentArmorItem" && !isLocalOrParamNamed(ne, "currentArmorItem")) {
                    val before = ne.toString()
                    ne.replace(FieldAccessExpr(ThisExpr(), "animatable"))
                    ctx.record(ctx.lineOf(ne), "Migrate GeoArmorRenderer#currentArmorItem to this.animatable", before, "this.animatable", RULE_GECKOLIB4)
                }
            }

            // Rewrite this.entityLiving / entityLiving -> ((LivingEntity) this.currentEntity)
            for (fa in td.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString == "entityLiving" && fa.scope is ThisExpr) {
                    val before = fa.toString()
                    val repl = EnclosedExpr(CastExpr(StaticJavaParser.parseType("LivingEntity"), FieldAccessExpr(ThisExpr(), "currentEntity")))
                    fa.replace(repl)
                    ctx.addImport("net.minecraft.world.entity.LivingEntity")
                    ctx.record(ctx.lineOf(repl), "Migrate GeoArmorRenderer#entityLiving to ((LivingEntity) this.currentEntity)", before, repl.toString(), RULE_GECKOLIB4)
                }
            }
            for (ne in td.findAll(NameExpr::class.java).toList()) {
                if (ne.nameAsString == "entityLiving" && !isLocalOrParamNamed(ne, "entityLiving")) {
                    val before = ne.toString()
                    val repl = EnclosedExpr(CastExpr(StaticJavaParser.parseType("LivingEntity"), FieldAccessExpr(ThisExpr(), "currentEntity")))
                    ne.replace(repl)
                    ctx.addImport("net.minecraft.world.entity.LivingEntity")
                    ctx.record(ctx.lineOf(repl), "Migrate GeoArmorRenderer#entityLiving to ((LivingEntity) this.currentEntity)", before, repl.toString(), RULE_GECKOLIB4)
                }
            }
        }
    }

    private fun rewriteExtendedGeoEntityRendererBodies(
        ctx: FileRewriteContext,
        rendererClasses: Set<ClassOrInterfaceDeclaration>,
    ) {
        for (td in rendererClasses) {
            val extType = td.extendedTypes.firstOrNull { it.nameAsString.substringAfterLast('.') == "ExtendedGeoEntityRenderer" }
            val entityTypeStr = extType?.typeArguments?.orElse(null)?.firstOrNull()?.asString() ?: "Entity"
            val declaredMethods = td.methods.map { it.nameAsString }.toSet()

            for (md in td.methods.toList()) {
                val mName = md.nameAsString
                if (mName in EXTENDED_RENDERER_REMOVED_HOOKS) {
                    md.annotations.filter { it.nameAsString == "Override" }.toList().forEach { it.remove() }
                    ctx.record(ctx.lineOf(md), "Remove @Override from GeckoLib 3 ExtendedGeoEntityRenderer#$mName hook", "@Override", "", RULE_GECKOLIB4)
                }
                if (mName == "prepareArmorPositionAndScale") {
                    md.body.ifPresent { body ->
                        body.findAll(ExpressionStmt::class.java).toList().forEach { st ->
                            val mc = st.expression as? MethodCallExpr ?: return@forEach
                            if (mc.nameAsString == "prepareArmorPositionAndScale" && mc.scope.orElse(null)?.toString() == "super") {
                                st.remove()
                            }
                        }
                    }
                } else if (mName == "setLimbBoneVisible") {
                    md.body.ifPresent { body ->
                        body.setStatements(NodeList())
                        ctx.record(ctx.lineOf(md), "Clear obsolete GeckoLib 3 setLimbBoneVisible body (managed by ItemArmorGeoLayer)", "getGeoModelProvider", "", RULE_GECKOLIB4)
                    }
                } else if (mName == "renderRecursively" && md.parameters.size == 9) {
                    val beforeSig = md.declarationAsString
                    val pBone = md.parameters[0].clone()
                    val pStack = md.parameters[1].clone()
                    val pVc = md.parameters[2].clone()
                    val pLight = md.parameters[3].clone()
                    val pOverlay = md.parameters[4].clone()
                    val pR = md.parameters[5].clone()
                    val pG = md.parameters[6].clone()
                    val pB = md.parameters[7].clone()
                    val pA = md.parameters[8].clone()
                    md.setParameters(
                        NodeList(
                            pStack,
                            StaticJavaParser.parseParameter("$entityTypeStr _mpAnimatable"),
                            pBone,
                            StaticJavaParser.parseParameter("RenderType _mpRenderType"),
                            StaticJavaParser.parseParameter("MultiBufferSource _mpBufferSource"),
                            pVc,
                            StaticJavaParser.parseParameter("boolean _mpIsReRender"),
                            StaticJavaParser.parseParameter("float _mpPartialTick"),
                            pLight,
                            pOverlay,
                            pR,
                            pG,
                            pB,
                            pA,
                        ),
                    )
                    ctx.addImport("net.minecraft.client.renderer.RenderType")
                    ctx.addImport("net.minecraft.client.renderer.MultiBufferSource")
                    md.body.ifPresent { body ->
                        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (mc.nameAsString == "renderRecursively" && mc.scope.orElse(null)?.toString() == "super" && mc.arguments.size == 9) {
                                val a = mc.arguments
                                mc.setArguments(
                                    NodeList(
                                        a[1].clone(), NameExpr("_mpAnimatable"), a[0].clone(),
                                        NameExpr("_mpRenderType"), NameExpr("_mpBufferSource"), a[2].clone(),
                                        NameExpr("_mpIsReRender"), NameExpr("_mpPartialTick"),
                                        a[3].clone(), a[4].clone(), a[5].clone(), a[6].clone(), a[7].clone(), a[8].clone(),
                                    ),
                                )
                            } else if (mc.nameAsString == "setCubesHidden" && mc.arguments.size == 1) {
                                mc.setName("setHidden")
                            }
                        }
                    }
                    ctx.record(ctx.lineOf(md), "Migrate ExtendedGeoEntityRenderer#renderRecursively 9-arg to DynamicGeoEntityRenderer 14-arg", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
                }
            }

            // Rewrite any stray setCubesHidden(b) -> setHidden(b) inside the renderer
            for (mc in td.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "setCubesHidden" && mc.arguments.size == 1) {
                    val before = mc.toString()
                    mc.setName("setHidden")
                    ctx.record(ctx.lineOf(mc), "Migrate GeoBone#setCubesHidden to setHidden", before, mc.toString(), RULE_GECKOLIB4)
                }
            }

            // Materialize legacy equipment fields referenced by migrated hooks and refresh them in preRender
            val existingFields = td.fields.flatMap { fd -> fd.variables.map { it.nameAsString } }.toSet()
            val referencedEquip = EXTENDED_RENDERER_EQUIP_FIELDS.filter { (fieldName, _) ->
                fieldName !in existingFields && (
                    td.findAll(NameExpr::class.java).any { it.nameAsString == fieldName } ||
                        td.findAll(FieldAccessExpr::class.java).any { it.scope is ThisExpr && it.nameAsString == fieldName }
                    )
            }
            if (referencedEquip.isNotEmpty()) {
                ctx.addImport("net.minecraft.world.item.ItemStack")
                ctx.addImport("net.minecraft.world.entity.EquipmentSlot")
                ctx.addImport("net.minecraft.world.entity.LivingEntity")
                for ((fieldName, _) in referencedEquip) {
                    td.members.add(0, StaticJavaParser.parseBodyDeclaration("protected ItemStack $fieldName = ItemStack.EMPTY;"))
                }
                val hasPreRender = td.methods.any { it.nameAsString == "preRender" && it.parameters.size == 13 }
                if (!hasPreRender) {
                    ctx.addImport("software.bernie.geckolib.cache.object.BakedGeoModel")
                    ctx.addImport("net.minecraft.client.renderer.MultiBufferSource")
                    ctx.addImport("com.mojang.blaze3d.vertex.VertexConsumer")
                    ctx.addImport("com.mojang.blaze3d.vertex.PoseStack")
                    val assigns = referencedEquip.joinToString("\n        ") { (fieldName, slotName) ->
                        "this.$fieldName = _mpLiving.getItemBySlot(EquipmentSlot.$slotName);"
                    }
                    val preRenderDecl = StaticJavaParser.parseMethodDeclaration(
                        """
                        @Override
                        public void preRender(PoseStack poseStack, $entityTypeStr animatable, BakedGeoModel model, MultiBufferSource bufferSource, VertexConsumer buffer, boolean isReRender, float partialTick, int packedLight, int packedOverlay, float red, float green, float blue, float alpha) {
                            if (animatable instanceof LivingEntity) {
                                LivingEntity _mpLiving = (LivingEntity) animatable;
                                $assigns
                            }
                            super.preRender(poseStack, animatable, model, bufferSource, buffer, isReRender, partialTick, packedLight, packedOverlay, red, green, blue, alpha);
                        }
                        """.trimIndent(),
                    )
                    td.addMember(preRenderDecl)
                }
                ctx.record(ctx.lineOf(td), "Preserve ExtendedGeoEntityRenderer equipment cache fields via preRender", "", referencedEquip.joinToString { it.first }, RULE_GECKOLIB4)
            }

            val outerRef = "${td.nameAsString}.this"
            val hasHeldItem = "getHeldItemForBone" in declaredMethods
            val hasHeldBlock = "getHeldBlockForBone" in declaredMethods
            if (hasHeldItem || hasHeldBlock) {
                ctx.addImport("software.bernie.geckolib.renderer.layer.BlockAndItemGeoLayer")
                ctx.addImport("software.bernie.geckolib.cache.object.GeoBone")
                ctx.addImport("net.minecraft.world.item.ItemDisplayContext")
                val stackFn = if (hasHeldItem) "return $outerRef.getHeldItemForBone(bone.getName(), animatable);" else "return null;"
                val blockFn = if (hasHeldBlock) "return $outerRef.getHeldBlockForBone(bone.getName(), animatable);" else "return null;"
                val xformFn = if ("getCameraTransformForItemAtBone" in declaredMethods) {
                    "return $outerRef.getCameraTransformForItemAtBone(stack, bone.getName());"
                } else {
                    "return ItemDisplayContext.NONE;"
                }
                val preItem = if ("preRenderItem" in declaredMethods) {
                    "$outerRef.preRenderItem(poseStack, stack, bone.getName(), animatable, bone);"
                } else {
                    ""
                }
                val postItem = if ("postRenderItem" in declaredMethods) {
                    "$outerRef.postRenderItem(poseStack, stack, bone.getName(), animatable, bone);"
                } else {
                    ""
                }
                val preBlock = if ("preRenderBlock" in declaredMethods) {
                    "$outerRef.preRenderBlock(poseStack, state, bone.getName(), animatable);"
                } else {
                    ""
                }
                val postBlock = if ("postRenderBlock" in declaredMethods) {
                    "$outerRef.postRenderBlock(poseStack, state, bone.getName(), animatable);"
                } else {
                    ""
                }
                val layerStmtText = """
                    this.addRenderLayer(new BlockAndItemGeoLayer<$entityTypeStr>(this) {
                        @Override protected ItemStack getStackForBone(GeoBone bone, $entityTypeStr animatable) { $stackFn }
                        @Override protected BlockState getBlockForBone(GeoBone bone, $entityTypeStr animatable) { $blockFn }
                        @Override protected ItemDisplayContext getTransformTypeForStack(GeoBone bone, ItemStack stack, $entityTypeStr animatable) { $xformFn }
                        @Override protected void renderStackForBone(PoseStack poseStack, GeoBone bone, ItemStack stack, $entityTypeStr animatable, MultiBufferSource bufferSource, float partialTick, int packedLight, int packedOverlay) {
                            $preItem
                            super.renderStackForBone(poseStack, bone, stack, animatable, bufferSource, partialTick, packedLight, packedOverlay);
                            $postItem
                        }
                        @Override protected void renderBlockForBone(PoseStack poseStack, GeoBone bone, BlockState state, $entityTypeStr animatable, MultiBufferSource bufferSource, float partialTick, int packedLight, int packedOverlay) {
                            $preBlock
                            super.renderBlockForBone(poseStack, bone, state, animatable, bufferSource, partialTick, packedLight, packedOverlay);
                            $postBlock
                        }
                    });
                """.trimIndent()
                val layerStmt = StaticJavaParser.parseStatement(layerStmtText)
                for (ctor in td.constructors) {
                    if (ctor.body.statements.firstOrNull()?.toString()?.startsWith("this(") == true) continue
                    ctor.body.addStatement(layerStmt.clone())
                }
                ctx.record(ctx.lineOf(td), "Wire GeckoLib 4 BlockAndItemGeoLayer for migrated ExtendedGeoEntityRenderer held items/blocks", "ExtendedGeoEntityRenderer", "BlockAndItemGeoLayer", RULE_GECKOLIB4)
            }

            // Wire ItemArmorGeoLayer when armor hooks exist
            val hasArmor = "getArmorForBone" in declaredMethods
            if (hasArmor) {
                ctx.addImport("software.bernie.geckolib.renderer.layer.ItemArmorGeoLayer")
                ctx.addImport("software.bernie.geckolib.cache.object.GeoBone")
                ctx.addImport("net.minecraft.world.entity.EquipmentSlot")
                ctx.addImport("net.minecraft.client.model.HumanoidModel")
                ctx.addImport("net.minecraft.client.model.geom.ModelPart")
                val slotFn = when {
                    "getEquipmentSlotForArmorBone" in declaredMethods -> "return $outerRef.getEquipmentSlotForArmorBone(bone.getName(), animatable);"
                    "getEquipmentSlotForBone" in declaredMethods -> "return $outerRef.getEquipmentSlotForBone(bone.getName(), animatable);"
                    else -> "return super.getEquipmentSlotForBone(bone, stack, animatable);"
                }
                val partFn = if ("getArmorPartForBone" in declaredMethods) {
                    "ModelPart _mpPart = $outerRef.getArmorPartForBone(bone.getName(), baseModel); return _mpPart != null ? _mpPart : super.getModelPartForBone(bone, slot, stack, animatable, baseModel);"
                } else {
                    "return super.getModelPartForBone(bone, slot, stack, animatable, baseModel);"
                }
                val armorLayerStmt = StaticJavaParser.parseStatement(
                    """
                    this.addRenderLayer(new ItemArmorGeoLayer<$entityTypeStr>(this) {
                        @Override protected ItemStack getArmorItemForBone(GeoBone bone, $entityTypeStr animatable) { return $outerRef.getArmorForBone(bone.getName(), animatable); }
                        @Override protected EquipmentSlot getEquipmentSlotForBone(GeoBone bone, ItemStack stack, $entityTypeStr animatable) { $slotFn }
                        @Override protected ModelPart getModelPartForBone(GeoBone bone, EquipmentSlot slot, ItemStack stack, $entityTypeStr animatable, HumanoidModel<?> baseModel) { $partFn }
                    });
                    """.trimIndent(),
                )
                for (ctor in td.constructors) {
                    if (ctor.body.statements.firstOrNull()?.toString()?.startsWith("this(") == true) continue
                    ctor.body.addStatement(armorLayerStmt.clone())
                }
                ctx.record(ctx.lineOf(td), "Wire GeckoLib 4 ItemArmorGeoLayer for migrated ExtendedGeoEntityRenderer armor hooks", "ExtendedGeoEntityRenderer", "ItemArmorGeoLayer", RULE_GECKOLIB4)
            }
        }
    }

    private fun rewriteDefaultBipedBoneIdents(ctx: FileRewriteContext) {
        val hasIdentImport = ctx.cu.imports.any { it.nameAsString == "software.bernie.example.client.DefaultBipedBoneIdents" }
        if (!hasIdentImport && "DefaultBipedBoneIdents" !in ctx.cu.toString()) return
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            val sc = fa.scope.toString()
            if (sc != "DefaultBipedBoneIdents" && sc != "software.bernie.example.client.DefaultBipedBoneIdents") continue
            val boneLit = DEFAULT_BIPED_BONE_IDENTS[fa.nameAsString] ?: continue
            val before = fa.toString()
            fa.replace(StringLiteralExpr(boneLit))
            ctx.record(ctx.lineOf(fa), "Inline removed GeckoLib 3 DefaultBipedBoneIdents.${fa.nameAsString}", before, "\"$boneLit\"", RULE_GECKOLIB4)
        }
        ctx.removeImport("software.bernie.example.client.DefaultBipedBoneIdents")
    }

    private fun rewriteGeoEntityRendererBodies(ctx: FileRewriteContext, rendererClasses: Set<ClassOrInterfaceDeclaration>) {
        for (td in rendererClasses) {
            // Parameterize raw GeoEntityRenderer subclass bases (e.g. `extends AbstractVineRenderer` -> `<ConcreteModel>`)
            val rawSuper = td.extendedTypes.firstOrNull {
                val s = it.nameAsString.substringAfterLast('.')
                s !in setOf("GeoEntityRenderer", "GeoProjectilesRenderer", "ExtendedGeoEntityRenderer", "DynamicGeoEntityRenderer") &&
                    !it.typeArguments.isPresent
            }
            if (rawSuper != null) {
                val modelArg = td.constructors.firstNotNullOfOrNull { ctor ->
                    val supStmt = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    if (supStmt != null && !supStmt.isThis && supStmt.arguments.size == 2) {
                        (supStmt.arguments[1] as? ObjectCreationExpr)?.type?.nameAsString?.takeIf { it.endsWith("Model") }
                    } else null
                }
                if (modelArg != null) {
                    val before = rawSuper.toString()
                    rawSuper.setTypeArguments(NodeList(ClassOrInterfaceType(null, modelArg)))
                    ctx.record(ctx.lineOf(rawSuper), "Parameterize raw GeoEntityRenderer base class with <$modelArg>", before, rawSuper.toString(), RULE_GECKOLIB4)
                }
            }
            for (mc in td.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "addLayer" && mc.arguments.size == 1 && (mc.scope.isEmpty || mc.scope.get() is ThisExpr)) {
                    val before = mc.toString()
                    mc.setName("addRenderLayer")
                    ctx.record(ctx.lineOf(mc), "Migrate GeoEntityRenderer#addLayer to addRenderLayer", before, mc.toString(), RULE_GECKOLIB4)
                } else if (mc.nameAsString == "ofTransparent" && mc.arguments.size == 1 &&
                    mc.scope.map { it.toString().substringAfterLast('.') }.orElse("") == "Color"
                ) {
                    val before = mc.toString()
                    val repl = ObjectCreationExpr(null, ClassOrInterfaceType(null, "Color"), NodeList(mc.arguments[0].clone()))
                    mc.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate Color.ofTransparent(int) to new Color(int)", before, repl.toString(), RULE_GECKOLIB4)
                }
            }
            for (md in td.methods.toList()) {
                if (md.nameAsString == "getRenderColor" && md.parameters.size == 6) {
                    val beforeSig = md.declarationAsString
                    val pAnim = md.parameters[0].clone()
                    val pPartial = md.parameters[1].clone()
                    val pLight = md.parameters[5].clone()
                    md.setParameters(NodeList(pAnim, pPartial, pLight))
                    ctx.record(ctx.lineOf(md), "Migrate GeoRenderer#getRenderColor 6-arg to GeckoLib 4 3-arg signature", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
                } else if (md.nameAsString == "getRenderType" && md.parameters.size == 7) {
                    val beforeSig = md.declarationAsString
                    val pAnim = md.parameters[0].clone()
                    val pPartial = md.parameters[1].clone()
                    val pBuf = md.parameters[3].clone()
                    val pTex = md.parameters[6].clone()
                    md.setParameters(NodeList(pAnim, pTex, pBuf, pPartial))
                    ctx.record(ctx.lineOf(md), "Migrate GeoRenderer#getRenderType 7-arg to GeckoLib 4 4-arg signature", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
                } else if (md.nameAsString == "renderEarly" && md.parameters.size == 11) {
                    val beforeSig = md.declarationAsString
                    val pAnim = md.parameters[0].clone()
                    val pStack = md.parameters[1].clone()
                    val pPartial = md.parameters[2].clone()
                    val pBuf = md.parameters[3].clone()
                    val pVc = md.parameters[4].clone()
                    val pLight = md.parameters[5].clone()
                    val pOverlay = md.parameters[6].clone()
                    val pR = md.parameters[7].clone()
                    val pG = md.parameters[8].clone()
                    val pB = md.parameters[9].clone()
                    val pA = md.parameters[10].clone()
                    md.setName("preRender")
                    md.setParameters(
                        NodeList(
                            pStack,
                            pAnim,
                            StaticJavaParser.parseParameter("BakedGeoModel _mpModel"),
                            pBuf,
                            pVc,
                            StaticJavaParser.parseParameter("boolean _mpIsReRender"),
                            pPartial,
                            pLight,
                            pOverlay,
                            pR,
                            pG,
                            pB,
                            pA,
                        )
                    )
                    ctx.addImport("software.bernie.geckolib.cache.object.BakedGeoModel")
                    for (mc in md.findAll(MethodCallExpr::class.java)) {
                        if (mc.nameAsString == "renderEarly" && mc.scope.orElse(null)?.toString() == "super" && mc.arguments.size == 11) {
                            val a = mc.arguments
                            mc.setName("preRender")
                            mc.setArguments(
                                NodeList(
                                    a[1].clone(), a[0].clone(), NameExpr("_mpModel"), a[3].clone(), a[4].clone(),
                                    NameExpr("_mpIsReRender"), a[2].clone(), a[5].clone(), a[6].clone(),
                                    a[7].clone(), a[8].clone(), a[9].clone(), a[10].clone(),
                                )
                            )
                        }
                    }
                    ctx.record(ctx.lineOf(md), "Migrate GeoEntityRenderer#renderEarly 11-arg to GeckoLib 4 preRender 13-arg", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
                }
            }
        }
    }

    private fun rewriteGeoLayerRendererBodies(ctx: FileRewriteContext, layerClasses: Set<ClassOrInterfaceDeclaration>) {
        for (td in layerClasses) {
            for (md in td.methods.toList()) {
                if (md.nameAsString == "getRenderType" && md.parameters.size == 1) {
                    md.annotations.filter { it.nameAsString == "Override" }.toList().forEach { it.remove() }
                    ctx.record(ctx.lineOf(md), "Remove @Override from GeoRenderLayer#getRenderType(ResourceLocation) removed in GeckoLib 4", "@Override", "", RULE_GECKOLIB4)
                } else if (md.nameAsString == "render" && md.parameters.size == 10) {
                    val beforeSig = md.declarationAsString
                    val pStack = md.parameters[0].clone()
                    val pBuf = md.parameters[1].clone()
                    val pLight = md.parameters[2].clone()
                    val pAnim = md.parameters[3].clone()
                    val pPartial = md.parameters[6].clone()
                    val pAge = md.parameters[7].nameAsString
                    md.setParameters(
                        NodeList(
                            pStack,
                            pAnim,
                            StaticJavaParser.parseParameter("BakedGeoModel _mpBakedModel"),
                            StaticJavaParser.parseParameter("RenderType _mpRenderType"),
                            pBuf,
                            StaticJavaParser.parseParameter("VertexConsumer _mpBuffer"),
                            pPartial,
                            pLight,
                            StaticJavaParser.parseParameter("int _mpPackedOverlay"),
                        )
                    )
                    ctx.addImport("software.bernie.geckolib.cache.object.BakedGeoModel")
                    ctx.addImport("net.minecraft.client.renderer.RenderType")
                    ctx.addImport("com.mojang.blaze3d.vertex.VertexConsumer")
                    val body = md.body.orElse(null)
                    if (body != null) {
                        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (mc.nameAsString == "getEntityModel" && mc.arguments.isEmpty()) {
                                val b = mc.toString()
                                mc.setName("getGeoModel")
                                ctx.record(ctx.lineOf(mc), "Migrate GeoLayerRenderer#getEntityModel() to GeoRenderLayer#getGeoModel()", b, mc.toString(), RULE_GECKOLIB4)
                            } else if (mc.nameAsString == "renderModel" && mc.arguments.size == 10) {
                                val stmt = mc.findAncestor(ExpressionStmt::class.java).orElse(null) ?: continue
                                val b = stmt.toString().trim()
                                val a = mc.arguments
                                val texArg = a[1].clone()
                                val stackArg = a[2].clone()
                                val bufArg = a[3].clone()
                                val lightArg = a[4].clone()
                                val animArg = a[5].clone()
                                val partialArg = a[6].clone()
                                val rArg = a[7].clone()
                                val gArg = a[8].clone()
                                val bArg = a[9].clone()
                                ctx.addImport("net.minecraft.client.renderer.texture.OverlayTexture")
                                val rtStmt = StaticJavaParser.parseStatement("RenderType _mpLayerType = this.getRenderType($texArg);")
                                val reRenderStmt = StaticJavaParser.parseStatement(
                                    "this.getRenderer().reRender(_mpBakedModel, $stackArg, $bufArg, $animArg, _mpLayerType, $bufArg.getBuffer(_mpLayerType), $partialArg, $lightArg, OverlayTexture.NO_OVERLAY, $rArg, $gArg, $bArg, 1.0F);"
                                )
                                val block = stmt.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt
                                if (block != null) {
                                    val idx = block.statements.indexOf(stmt)
                                    block.statements.set(idx, rtStmt)
                                    block.statements.add(idx + 1, reRenderStmt)
                                    ctx.record(ctx.lineOf(rtStmt), "Migrate GeoLayerRenderer#renderModel to GeoRenderer#reRender", b, "$rtStmt $reRenderStmt", RULE_GECKOLIB4)
                                }
                            }
                        }
                        if (body.findAll(NameExpr::class.java).any { it.nameAsString == pAge }) {
                            val ageInit = StaticJavaParser.parseStatement("float $pAge = ((net.minecraft.world.entity.Entity) ${pAnim.nameAsString}).tickCount + ${pPartial.nameAsString};")
                            body.statements.add(0, ageInit)
                        }
                    }
                    ctx.record(ctx.lineOf(md), "Migrate GeoLayerRenderer#render 10-arg to GeckoLib 4 GeoRenderLayer#render 9-arg", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
                }
            }
        }
        // Also migrate anonymous subclasses of GeoRenderLayer / custom glow/eye layers overriding 10-arg render(...)
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val bodyDecls = oce.anonymousClassBody.orElse(null) ?: continue
            val methods = bodyDecls.filterIsInstance<MethodDeclaration>()
            for (md in methods) {
                if (md.nameAsString != "render" || md.parameters.size != 10) continue
                val p0 = md.parameters[0].type.asString().substringAfterLast('.')
                val p1 = md.parameters[1].type.asString().substringAfterLast('.')
                if (p0 != "PoseStack" || p1 != "MultiBufferSource") continue
                val beforeSig = md.declarationAsString
                val pStack = md.parameters[0].clone()
                val pBuf = md.parameters[1].clone()
                val pLight = md.parameters[2].clone()
                val pAnim = md.parameters[3].clone()
                val pPartial = md.parameters[6].clone()
                md.setParameters(
                    NodeList(
                        pStack,
                        pAnim,
                        StaticJavaParser.parseParameter("BakedGeoModel _mpBakedModel"),
                        StaticJavaParser.parseParameter("RenderType _mpRenderType"),
                        pBuf,
                        StaticJavaParser.parseParameter("VertexConsumer _mpBuffer"),
                        pPartial,
                        pLight,
                        StaticJavaParser.parseParameter("int _mpPackedOverlay"),
                    ),
                )
                ctx.addImport("software.bernie.geckolib.cache.object.BakedGeoModel")
                ctx.addImport("net.minecraft.client.renderer.RenderType")
                ctx.addImport("com.mojang.blaze3d.vertex.VertexConsumer")
                md.body.ifPresent { body ->
                    for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                        if (mc.nameAsString == "render" && mc.scope.orElse(null)?.toString() == "super" && mc.arguments.size == 10) {
                            mc.setArguments(
                                NodeList(
                                    mc.arguments[0].clone(),
                                    mc.arguments[3].clone(),
                                    NameExpr("_mpBakedModel"),
                                    NameExpr("_mpRenderType"),
                                    mc.arguments[1].clone(),
                                    NameExpr("_mpBuffer"),
                                    mc.arguments[6].clone(),
                                    mc.arguments[2].clone(),
                                    NameExpr("_mpPackedOverlay"),
                                ),
                            )
                        }
                    }
                }
                ctx.record(ctx.lineOf(md), "Migrate anonymous GeoRenderLayer#render 10-arg to GeckoLib 4 9-arg", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
            }
        }
    }

    private fun rewriteGeoModelMethods(ctx: FileRewriteContext, geoModelClasses: Set<ClassOrInterfaceDeclaration>) {
        for (td in geoModelClasses) {
            val rawExt = td.extendedTypes.firstOrNull {
                val s = it.nameAsString.substringAfterLast('.')
                (s == "AnimatedGeoModel" || s == "GeoModelProvider") && !it.typeArguments.isPresent
            }
            if (rawExt != null) {
                val beforeExt = rawExt.toString()
                val typeArgName = if (td.typeParameters.isEmpty()) {
                    td.addTypeParameter(
                        com.github.javaparser.ast.type.TypeParameter(
                            "T",
                            NodeList(ClassOrInterfaceType(null, "GeoAnimatable")),
                        ),
                    )
                    "T"
                } else {
                    "GeoAnimatable"
                }
                rawExt.setTypeArguments(NodeList(ClassOrInterfaceType(null, typeArgName)))
                ctx.addImport("software.bernie.geckolib.core.animatable.GeoAnimatable")
                ctx.record(ctx.lineOf(rawExt), "Parameterize raw GeckoLib GeoModel base class with <$typeArgName>", beforeExt, rawExt.toString(), RULE_GECKOLIB4)
                for (md in td.methods) {
                    if (md.nameAsString in setOf("getAnimationResource", "getModelResource", "getTextureResource") && md.parameters.size == 1) {
                        val p0 = md.parameters[0]
                        val p0s = p0.type.asString().substringAfterLast('.')
                        if (p0s == "Object" || p0s == "IAnimatable" || p0s == "GeoAnimatable") {
                            p0.setType(ClassOrInterfaceType(null, typeArgName))
                            ctx.record(ctx.lineOf(md), "Migrate raw GeoModel#${md.nameAsString}($p0s) param to $typeArgName", p0s, typeArgName, RULE_GECKOLIB4)
                        }
                    } else if (md.nameAsString in setOf("setLivingAnimations", "setCustomAnimations") && md.parameters.size == 3) {
                        val p0 = md.parameters[0]
                        val p0s = p0.type.asString().substringAfterLast('.')
                        if (p0s == "Object" || p0s == "IAnimatable" || p0s == "GeoAnimatable") {
                            p0.setType(ClassOrInterfaceType(null, typeArgName))
                            val p2 = md.parameters[2].type
                            if (p2 is ClassOrInterfaceType && p2.typeArguments.isPresent) {
                                p2.setTypeArguments(NodeList(ClassOrInterfaceType(null, typeArgName)))
                            }
                            ctx.record(ctx.lineOf(md), "Migrate raw GeoModel#${md.nameAsString}($p0s, ...) param to $typeArgName", p0s, typeArgName, RULE_GECKOLIB4)
                        }
                    } else if (md.nameAsString in setOf("setMolangQueries", "applyMolangQueries") && md.parameters.size == 2) {
                        val p0 = md.parameters[0]
                        val p0s = p0.type.asString().substringAfterLast('.')
                        if (p0s == "Object" || p0s == "IAnimatable" || p0s == "GeoAnimatable") {
                            p0.setType(ClassOrInterfaceType(null, typeArgName))
                            ctx.record(ctx.lineOf(md), "Migrate raw GeoModel#${md.nameAsString}($p0s, double) param to $typeArgName", p0s, typeArgName, RULE_GECKOLIB4)
                        }
                    }
                }
            }
            val modelTypeArg = td.extendedTypes.firstOrNull {
                it.nameAsString.substringAfterLast('.') in setOf("AnimatedGeoModel", "GeoModelProvider", "GeoModel")
            }?.typeArguments?.orElse(null)?.firstOrNull()?.asString()
                ?: td.extendedTypes.firstOrNull()?.typeArguments?.orElse(null)?.firstOrNull()?.asString()
            if (modelTypeArg != null) {
                for (md in td.methods) {
                    if (md.nameAsString in setOf("getAnimationResource", "getModelResource", "getTextureResource") && md.parameters.size == 1) {
                        val p0 = md.parameters[0]
                        val p0s = p0.type.asString().substringAfterLast('.')
                        if (p0s == "Object" || p0s == "IAnimatable" || (p0s == "GeoAnimatable" && modelTypeArg != "GeoAnimatable")) {
                            p0.setType(ClassOrInterfaceType(null, modelTypeArg))
                            ctx.record(ctx.lineOf(md), "Harmonize GeoModel#${md.nameAsString}($p0s) param to $modelTypeArg", p0s, modelTypeArg, RULE_GECKOLIB4)
                        }
                    } else if (md.nameAsString in setOf("setLivingAnimations", "setCustomAnimations") && md.parameters.size == 3) {
                        val p0 = md.parameters[0]
                        val p0s = p0.type.asString().substringAfterLast('.')
                        if (p0s == "Object" || p0s == "IAnimatable" || (p0s == "GeoAnimatable" && modelTypeArg != "GeoAnimatable")) {
                            p0.setType(ClassOrInterfaceType(null, modelTypeArg))
                            val p2 = md.parameters[2].type
                            if (p2 is ClassOrInterfaceType && p2.typeArguments.isPresent) {
                                p2.setTypeArguments(NodeList(ClassOrInterfaceType(null, modelTypeArg)))
                            }
                            ctx.record(ctx.lineOf(md), "Harmonize GeoModel#${md.nameAsString}($p0s, ...) param to $modelTypeArg", p0s, modelTypeArg, RULE_GECKOLIB4)
                        }
                    } else if (md.nameAsString in setOf("setMolangQueries", "applyMolangQueries") && md.parameters.size == 2) {
                        val p0 = md.parameters[0]
                        val p0s = p0.type.asString().substringAfterLast('.')
                        if (p0s == "Object" || p0s == "IAnimatable" || (p0s == "GeoAnimatable" && modelTypeArg != "GeoAnimatable")) {
                            p0.setType(ClassOrInterfaceType(null, modelTypeArg))
                            ctx.record(ctx.lineOf(md), "Harmonize GeoModel#${md.nameAsString}($p0s, double) param to $modelTypeArg", p0s, modelTypeArg, RULE_GECKOLIB4)
                        }
                    }
                }
            }
            for (md in td.methods) {
                if (md.nameAsString == "setMolangQueries" && md.parameters.size == 2) {
                    val beforeSig = md.declarationAsString
                    md.setName("applyMolangQueries")
                    for (mc in md.findAll(MethodCallExpr::class.java)) {
                        if (mc.nameAsString == "setMolangQueries") {
                            mc.setName("applyMolangQueries")
                        }
                    }
                    ctx.record(ctx.lineOf(md), "Migrate GeoModel#setMolangQueries to applyMolangQueries", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
                } else if (md.nameAsString == "setLivingAnimations" && md.parameters.size == 3) {
                    val beforeSig = md.declarationAsString
                    val p0Type = md.parameters[0].type.asString()
                    md.setName("setCustomAnimations")
                    md.parameters[1].setType(StaticJavaParser.parseType("long"))
                    md.parameters[2].setType(StaticJavaParser.parseType("AnimationState<$p0Type>"))
                    ctx.addImport("software.bernie.geckolib.core.animation.AnimationState")
                    for (mc in md.findAll(MethodCallExpr::class.java)) {
                        if (mc.nameAsString == "setLivingAnimations") {
                            mc.setName("setCustomAnimations")
                        }
                    }
                    ctx.record(ctx.lineOf(md), "Migrate AnimatedGeoModel#setLivingAnimations to GeoModel#setCustomAnimations(T, long, AnimationState<T>)", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
                } else if (md.nameAsString == "setCustomAnimations" && md.parameters.size == 3) {
                    val p1 = md.parameters[1].type.asString()
                    if (p1 == "int" || p1 == "Integer") {
                        val beforeSig = md.declarationAsString
                        val p0Type = md.parameters[0].type.asString()
                        md.parameters[1].setType(StaticJavaParser.parseType("long"))
                        md.parameters[2].setType(StaticJavaParser.parseType("AnimationState<$p0Type>"))
                        ctx.addImport("software.bernie.geckolib.core.animation.AnimationState")
                        ctx.record(ctx.lineOf(md), "Migrate GeckoLib 3 setCustomAnimations(T, int/Integer, AnimationEvent) to long + AnimationState<T>", beforeSig, md.declarationAsString, RULE_GECKOLIB4)
                    }
                }
            }
        }
    }

    private fun rewriteAnimationBuildersAndFactories(ctx: FileRewriteContext) {
        // new AnimationFactory(x) -> GeckoLibUtil.createInstanceCache(x)
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val simple = oce.type.nameAsString.substringAfterLast('.')
            if (simple == "AnimationFactory" && oce.arguments.isNotEmpty()) {
                val before = oce.toString()
                val call = MethodCallExpr(NameExpr("GeckoLibUtil"), "createInstanceCache", NodeList(oce.arguments.map { it.clone() }))
                oce.replace(call)
                ctx.addImport("software.bernie.geckolib.util.GeckoLibUtil")
                ctx.record(ctx.lineOf(call), "Migrate new AnimationFactory(...) to GeckoLibUtil.createInstanceCache(...)", before, call.toString(), RULE_GECKOLIB4)
            }
        }

        // GeckoLibUtil.createFactory(...) -> createInstanceCache(...)
        // x.getFactory() -> x.getAnimatableInstanceCache()
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "createFactory" && mc.scope.map { it.toString().substringAfterLast('.') }.orElse("") == "GeckoLibUtil") {
                val before = mc.toString()
                mc.setName("createInstanceCache")
                ctx.record(ctx.lineOf(mc), "Migrate GeckoLibUtil.createFactory to createInstanceCache", before, mc.toString(), RULE_GECKOLIB4)
            } else if (mc.nameAsString == "getFactory" && mc.arguments.isEmpty()) {
                val scopeType = mc.scope.map { resolveExprType(it, ctx) }.orElse(null)
                val inAnimatable = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).map { td ->
                    td.implementedTypes.any {
                        it.nameAsString.substringAfterLast('.') in setOf("IAnimatable", "GeoAnimatable", "GeoEntity", "GeoItem", "GeoBlockEntity")
                    }
                }.orElse(false)
                if (inAnimatable || (scopeType != null && (isSubtypeOf(scopeType, "software.bernie.geckolib3.core.IAnimatable", ctx) || isSubtypeOf(scopeType, "software.bernie.geckolib.core.animatable.GeoAnimatable", ctx)))) {
                    val before = mc.toString()
                    mc.setName("getAnimatableInstanceCache")
                    ctx.record(ctx.lineOf(mc), "Migrate getFactory() to getAnimatableInstanceCache()", before, mc.toString(), RULE_GECKOLIB4)
                }
            }
        }

        // new AnimationBuilder().addAnimation(name, loopTypeOrBool) -> RawAnimation.begin().then...(...)
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "addAnimation" && mc.nameAsString != "addRepeatingAnimation" && mc.nameAsString != "playAndHold") continue
            val root = findAnimationBuilderRoot(mc) ?: continue
            val before = mc.toString()
            val newName = when (mc.nameAsString) {
                "addRepeatingAnimation" -> "thenPlayXTimes"
                "playAndHold" -> "thenPlayAndHold"
                else -> "then"
            }
            if (mc.nameAsString == "addAnimation" && mc.arguments.size == 2) {
                val loopArg = mc.arguments[1]
                when (loopArg.toString()) {
                    "true" -> {
                        mc.setName("thenLoop")
                        mc.setArguments(NodeList(mc.arguments[0].clone()))
                    }
                    "false" -> {
                        mc.setName("thenPlay")
                        mc.setArguments(NodeList(mc.arguments[0].clone()))
                    }
                    else -> mc.setName("then")
                }
            } else {
                mc.setName(newName)
            }
            if (root.parentNode.isPresent) {
                val beginCall = MethodCallExpr(NameExpr("RawAnimation"), "begin")
                if (root !== mc) {
                    root.replace(beginCall)
                }
                ctx.addImport("software.bernie.geckolib.core.animation.RawAnimation")
                ctx.record(ctx.lineOf(mc), "Migrate AnimationBuilder chain to GeckoLib 4 RawAnimation", before, mc.toString(), RULE_GECKOLIB4)
            }
        }
        // Any standalone `new AnimationBuilder()`
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.type.nameAsString.substringAfterLast('.') == "AnimationBuilder" && oce.arguments.isEmpty()) {
                val before = oce.toString()
                val beginCall = MethodCallExpr(NameExpr("RawAnimation"), "begin")
                oce.replace(beginCall)
                ctx.addImport("software.bernie.geckolib.core.animation.RawAnimation")
                ctx.record(ctx.lineOf(beginCall), "Migrate new AnimationBuilder() to RawAnimation.begin()", before, beginCall.toString(), RULE_GECKOLIB4)
            }
        }
    }

    private fun findAnimationBuilderRoot(mc: MethodCallExpr): ObjectCreationExpr? {
        var cur: com.github.javaparser.ast.expr.Expression? = mc.scope.orElse(null)
        while (cur is MethodCallExpr) {
            cur = cur.scope.orElse(null)
        }
        return (cur as? ObjectCreationExpr)?.takeIf {
            it.type.nameAsString.substringAfterLast('.') == "AnimationBuilder" && it.arguments.isEmpty()
        }
    }

    private fun rewriteBoneAndEntityModelDataAccess(ctx: FileRewriteContext) {
        // event.getExtraDataOfType(EntityModelData.class).get(0) -> event.getData(DataTickets.ENTITY_MODEL_DATA)
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "get" && mc.arguments.size == 1 && mc.arguments[0].toString() == "0") {
                val inner = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                if (inner.nameAsString == "getExtraDataOfType" && inner.arguments.size == 1 &&
                    inner.arguments[0].toString().contains("EntityModelData")
                ) {
                    val before = mc.toString()
                    val repl = MethodCallExpr(inner.scope.map { it.clone() }.orElse(null), "getData", NodeList(FieldAccessExpr(NameExpr("DataTickets"), "ENTITY_MODEL_DATA")))
                    mc.replace(repl)
                    ctx.addImport("software.bernie.geckolib.constant.DataTickets")
                    ctx.record(ctx.lineOf(repl), "Migrate getExtraDataOfType(EntityModelData.class).get(0) to getData(DataTickets.ENTITY_MODEL_DATA)", before, repl.toString(), RULE_GECKOLIB4)
                    continue
                }
            }
            if (mc.nameAsString == "cubesAreHidden" && mc.arguments.isEmpty()) {
                val before = mc.toString()
                mc.setName("isHidingChildren")
                ctx.record(ctx.lineOf(mc), "Migrate GeoBone#cubesAreHidden() to isHidingChildren()", before, mc.toString(), RULE_GECKOLIB4)
            } else if (mc.nameAsString in setOf(
                    "getRotationX", "getRotationY", "getRotationZ", "setRotationX", "setRotationY", "setRotationZ",
                    "getPositionX", "getPositionY", "getPositionZ", "setPositionX", "setPositionY", "setPositionZ",
                )
            ) {
                val st = mc.scope.map { resolveExprType(it, ctx) }.orElse(null)
                val isBone = st != null && st.substringAfterLast('.') in setOf("IBone", "CoreGeoBone", "GeoBone")
                if (isBone) {
                    val before = mc.toString()
                    val newName = mc.nameAsString.replace("Rotation", "Rot").replace("Position", "Pos")
                    mc.setName(newName)
                    ctx.record(ctx.lineOf(mc), "Migrate GeckoLib bone ${before.substringBefore('(')} to $newName", before, mc.toString(), RULE_GECKOLIB4)
                }
            }
        }

        // bone.childCubes -> bone.getCubes(), bone.childBones -> bone.getChildBones(), EntityModelData fields -> accessors
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            val name = fa.nameAsString
            when (name) {
                "childCubes" -> {
                    val before = fa.toString()
                    val call = MethodCallExpr(fa.scope.clone(), "getCubes")
                    fa.replace(call)
                    ctx.record(ctx.lineOf(call), "Migrate GeoBone#childCubes field to getCubes()", before, call.toString(), RULE_GECKOLIB4)
                }
                "childBones" -> {
                    val before = fa.toString()
                    val call = MethodCallExpr(fa.scope.clone(), "getChildBones")
                    fa.replace(call)
                    ctx.record(ctx.lineOf(call), "Migrate GeoBone#childBones field to getChildBones()", before, call.toString(), RULE_GECKOLIB4)
                }
                "netHeadYaw", "headPitch", "isSitting", "isChild" -> {
                    val st = resolveExprType(fa.scope, ctx)
                    if (st != null && st.substringAfterLast('.') == "EntityModelData") {
                        val before = fa.toString()
                        val call = MethodCallExpr(fa.scope.clone(), name)
                        fa.replace(call)
                        ctx.record(ctx.lineOf(call), "Migrate EntityModelData.$name field to record accessor $name()", before, call.toString(), RULE_GECKOLIB4)
                    }
                }
                "parser" -> {
                    val sc = fa.scope
                    if (sc is MethodCallExpr && sc.nameAsString == "getInstance" &&
                        sc.scope.map { it.toString().substringAfterLast('.') }.orElse("") == "GeckoLibCache"
                    ) {
                        val before = fa.toString()
                        val repl = FieldAccessExpr(NameExpr("MolangParser"), "INSTANCE")
                        fa.replace(repl)
                        ctx.addImport("software.bernie.geckolib.core.molang.MolangParser")
                        ctx.record(ctx.lineOf(repl), "Migrate GeckoLibCache.getInstance().parser to MolangParser.INSTANCE", before, repl.toString(), RULE_GECKOLIB4)
                    }
                }
            }
        }
    }

    private fun rewriteRenderAndMolangHelpers(ctx: FileRewriteContext) {
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            val scopeStr = mc.scope.map { it.toString().substringAfterLast('.') }.orElse("")
            if (scopeStr == "RenderUtils" && mc.arguments.size == 2) {
                val mapped = LEGACY_RENDER_UTILS_SWAPS[mc.nameAsString]
                if (mapped != null) {
                    val before = mc.toString()
                    val a0 = mc.arguments[0].clone()
                    val a1 = mc.arguments[1].clone()
                    mc.setName(mapped)
                    mc.setArgument(0, a1)
                    mc.setArgument(1, a0)
                    ctx.record(ctx.lineOf(mc), "Migrate GeckoLib 3 RenderUtils.${before.substringAfter('.').substringBefore('(')} to $mapped(stack, bone)", before, mc.toString(), RULE_GECKOLIB4)
                }
            } else if (scopeStr == "GeoUtils" && mc.nameAsString == "copyRotations" && mc.arguments.size == 2) {
                val before = mc.toString()
                mc.setScope(NameExpr("RenderUtils"))
                mc.setName("matchModelPartRot")
                ctx.addImport("software.bernie.geckolib.util.RenderUtils")
                ctx.record(ctx.lineOf(mc), "Migrate GeoUtils.copyRotations to RenderUtils.matchModelPartRot", before, mc.toString(), RULE_GECKOLIB4)
            }
        }
    }

    private fun rewriteGeckoLibMixinTargets(ctx: FileRewriteContext) {
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.annotations.none { it.nameAsString == "Mixin" || it.nameAsString.endsWith(".Mixin") }) continue
            for (strLit in td.findAll(StringLiteralExpr::class.java).toList()) {
                val before = strLit.value
                if (!before.contains("software/bernie/geckolib3/") &&
                    !before.startsWith("Lsoftware/bernie/geckolib/renderer/GeoEntityRenderer;getTextureLocation(Lnet/minecraft/world/entity/LivingEntity;)")
                ) continue
                var after = before
                for ((oldFqn, newFqn) in TYPE_RENAMES) {
                    val oldInt = oldFqn.replace('.', '/')
                    val newInt = newFqn.replace('.', '/').replace("/Animation/LoopType", "/Animation\$LoopType")
                        .replace("/AnimatableManager/ControllerRegistrar", "/AnimatableManager\$ControllerRegistrar")
                    after = after.replace("L$oldInt;", "L$newInt;")
                }
                if (after.startsWith("Lsoftware/bernie/geckolib/renderer/GeoEntityRenderer;getTextureLocation(Lnet/minecraft/world/entity/LivingEntity;)")) {
                    after = "getTextureLocation(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/resources/ResourceLocation;"
                    val normalAnn = strLit.findAncestor(com.github.javaparser.ast.expr.NormalAnnotationExpr::class.java).orElse(null)
                    if (normalAnn != null && normalAnn.nameAsString.substringAfterLast('.') == "Inject") {
                        normalAnn.pairs.filter { it.nameAsString == "remap" }.toList().forEach { it.remove() }
                    }
                    // Also relax callback parameter type if Mixin generic bound requires LivingEntity while target takes Entity
                    val md = strLit.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (md != null && md.parameters.isNotEmpty()) {
                        val firstParam = md.parameters[0]
                        val tp = td.typeParameters.firstOrNull { it.nameAsString == firstParam.type.asString() }
                        if (tp != null && tp.typeBound.any { it.nameAsString.substringAfterLast('.') == "LivingEntity" }) {
                            val newBounds = tp.typeBound.map { b ->
                                if (b.nameAsString.substringAfterLast('.') == "LivingEntity") {
                                    ClassOrInterfaceType(null, "Entity")
                                } else {
                                    b
                                }
                            }
                            tp.setTypeBound(NodeList(newBounds))
                            ctx.addImport("net.minecraft.world.entity.Entity")
                            // Guard any LivingEntity-only helper calls on the parameter with instanceof if needed
                        }
                    }
                }
                if (after != before) {
                    strLit.setString(after)
                    ctx.record(ctx.lineOf(strLit), "Migrate GeckoLib 3 Mixin target descriptor to GeckoLib 4", before, after, RULE_MIXIN_DESCRIPTORS)
                }
            }
        }
    }

    private fun rewriteTypesAndImports(ctx: FileRewriteContext) {
        // Rename IAnimatable references inside type parameters / method params / fields to GeoAnimatable
        for (cit in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            val raw = cit.nameWithScope
            val simple = raw.substringAfterLast('.')
            when {
                simple == "IAnimatable" -> {
                    cit.setScope(null)
                    cit.setName("GeoAnimatable")
                    ctx.addImport("software.bernie.geckolib.core.animatable.GeoAnimatable")
                    ctx.record(ctx.lineOf(cit), "Migrate IAnimatable type reference to GeoAnimatable", raw, "GeoAnimatable", RULE_GECKOLIB4)
                }
                simple == "EDefaultLoopTypes" -> {
                    cit.setScope(StaticJavaParser.parseClassOrInterfaceType("Animation"))
                    cit.setName("LoopType")
                    ctx.addImport("software.bernie.geckolib.core.animation.Animation")
                    ctx.record(ctx.lineOf(cit), "Migrate ILoopType.EDefaultLoopTypes to Animation.LoopType", raw, "Animation.LoopType", RULE_GECKOLIB4)
                }
                raw == "ILoopType.EDefaultLoopTypes" -> {
                    cit.setScope(StaticJavaParser.parseClassOrInterfaceType("Animation"))
                    cit.setName("LoopType")
                    ctx.addImport("software.bernie.geckolib.core.animation.Animation")
                    ctx.record(ctx.lineOf(cit), "Migrate ILoopType.EDefaultLoopTypes to Animation.LoopType", raw, "Animation.LoopType", RULE_GECKOLIB4)
                }
                simple == "ILoopType" -> {
                    cit.setScope(StaticJavaParser.parseClassOrInterfaceType("Animation"))
                    cit.setName("LoopType")
                    ctx.addImport("software.bernie.geckolib.core.animation.Animation")
                    ctx.record(ctx.lineOf(cit), "Migrate ILoopType to Animation.LoopType", raw, "Animation.LoopType", RULE_GECKOLIB4)
                }
                simple == "AnimationFactory" -> {
                    cit.setScope(null)
                    cit.setName("AnimatableInstanceCache")
                    ctx.addImport("software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache")
                    ctx.record(ctx.lineOf(cit), "Migrate AnimationFactory to AnimatableInstanceCache", raw, "AnimatableInstanceCache", RULE_GECKOLIB4)
                }
                simple == "AnimationBuilder" -> {
                    cit.setScope(null)
                    cit.setName("RawAnimation")
                    ctx.addImport("software.bernie.geckolib.core.animation.RawAnimation")
                    ctx.record(ctx.lineOf(cit), "Migrate AnimationBuilder to RawAnimation", raw, "RawAnimation", RULE_GECKOLIB4)
                }
                simple == "AnimationEvent" && ctx.impMap["AnimationEvent"]?.startsWith("software.bernie.geckolib3") == true -> {
                    cit.setScope(null)
                    cit.setName("AnimationState")
                    ctx.addImport("software.bernie.geckolib.core.animation.AnimationState")
                    ctx.record(ctx.lineOf(cit), "Migrate AnimationEvent to AnimationState", raw, "AnimationState", RULE_GECKOLIB4)
                }
                simple == "AnimationData" -> {
                    cit.setScope(StaticJavaParser.parseClassOrInterfaceType("AnimatableManager"))
                    cit.setName("ControllerRegistrar")
                    ctx.addImport("software.bernie.geckolib.core.animation.AnimatableManager")
                    ctx.record(ctx.lineOf(cit), "Migrate AnimationData to AnimatableManager.ControllerRegistrar", raw, "AnimatableManager.ControllerRegistrar", RULE_GECKOLIB4)
                }
                simple == "AnimatedGeoModel" || simple == "GeoModelProvider" -> {
                    cit.setScope(null)
                    cit.setName("GeoModel")
                    ctx.addImport("software.bernie.geckolib.model.GeoModel")
                    ctx.record(ctx.lineOf(cit), "Migrate $simple to GeoModel", raw, "GeoModel", RULE_GECKOLIB4)
                }
                simple == "IBone" -> {
                    cit.setScope(null)
                    cit.setName("CoreGeoBone")
                    ctx.addImport("software.bernie.geckolib.core.animatable.model.CoreGeoBone")
                    ctx.record(ctx.lineOf(cit), "Migrate IBone to CoreGeoBone", raw, "CoreGeoBone", RULE_GECKOLIB4)
                }
                simple == "GeoProjectilesRenderer" -> {
                    cit.setScope(null)
                    cit.setName("GeoEntityRenderer")
                    ctx.addImport("software.bernie.geckolib.renderer.GeoEntityRenderer")
                    ctx.record(ctx.lineOf(cit), "Migrate GeoProjectilesRenderer to GeoEntityRenderer", raw, "GeoEntityRenderer", RULE_GECKOLIB4)
                }
                simple == "GeoLayerRenderer" -> {
                    cit.setScope(null)
                    cit.setName("GeoRenderLayer")
                    ctx.addImport("software.bernie.geckolib.renderer.layer.GeoRenderLayer")
                    ctx.record(ctx.lineOf(cit), "Migrate GeoLayerRenderer to GeoRenderLayer", raw, "GeoRenderLayer", RULE_GECKOLIB4)
                }
                simple == "IGeoRenderer" -> {
                    cit.setScope(null)
                    cit.setName("GeoRenderer")
                    ctx.addImport("software.bernie.geckolib.renderer.GeoRenderer")
                    ctx.record(ctx.lineOf(cit), "Migrate IGeoRenderer to GeoRenderer", raw, "GeoRenderer", RULE_GECKOLIB4)
                }
                simple == "ExtendedGeoEntityRenderer" -> {
                    cit.setScope(null)
                    cit.setName("DynamicGeoEntityRenderer")
                    ctx.addImport("software.bernie.geckolib.renderer.DynamicGeoEntityRenderer")
                    ctx.record(ctx.lineOf(cit), "Migrate ExtendedGeoEntityRenderer to DynamicGeoEntityRenderer", raw, "DynamicGeoEntityRenderer", RULE_GECKOLIB4)
                }
                simple == "GeoArmorItem" -> {
                    cit.setScope(null)
                    cit.setName("ArmorItem")
                    ctx.addImport("net.minecraft.world.item.ArmorItem")
                    ctx.record(ctx.lineOf(cit), "Migrate GeoArmorItem type reference to ArmorItem", raw, "ArmorItem", RULE_GECKOLIB4)
                }
            }
        }

        // Rename EDefaultLoopTypes / ILoopType.EDefaultLoopTypes expressions
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            val s = fa.scope.toString()
            if (s == "EDefaultLoopTypes" || s == "ILoopType.EDefaultLoopTypes") {
                fa.setScope(FieldAccessExpr(NameExpr("Animation"), "LoopType"))
                ctx.addImport("software.bernie.geckolib.core.animation.Animation")
                ctx.record(ctx.lineOf(fa), "Migrate EDefaultLoopTypes expression to Animation.LoopType", s, "Animation.LoopType", RULE_GECKOLIB4)
            }
        }

        // Swap all software.bernie.geckolib3.* imports to their verified GeckoLib 4 equivalents
        for (imp in ctx.cu.imports.toList()) {
            val name = imp.nameAsString
            if (!name.startsWith("software.bernie.geckolib3")) continue
            ctx.removeImport(name)
            if (imp.isStatic) {
                val owner = if (imp.isAsterisk) name else name.substringBeforeLast('.')
                val member = if (imp.isAsterisk) "*" else name.substringAfterLast('.')
                val mappedOwner = TYPE_RENAMES[owner]
                imp.remove()
                if (mappedOwner != null) {
                    val staticStr = if (imp.isAsterisk) mappedOwner else "$mappedOwner.$member"
                    ctx.cu.addImport(staticStr, true, imp.isAsterisk)
                }
                continue
            }
            val mapped = TYPE_RENAMES[name]
            if (mapped != null) {
                val topImport = mapped.replace(".Animation.LoopType", ".Animation")
                    .replace(".AnimatableManager.ControllerRegistrar", ".AnimatableManager")
                ctx.addImport(topImport)
            }
        }
        // Also strip obsolete GeoUtils import if present
        ctx.removeImport("software.bernie.geckolib3.util.GeoUtils")
        ctx.removeImport("software.bernie.geckolib3.item.GeoArmorItem")
        ctx.removeImport("software.bernie.geckolib3.core.IAnimationTickable")
        ctx.removeImport("software.bernie.geckolib3.core.IAnimatable")
    }
}

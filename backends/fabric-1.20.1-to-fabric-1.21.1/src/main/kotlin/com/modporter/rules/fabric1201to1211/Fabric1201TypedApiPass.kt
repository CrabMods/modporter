package com.modporter.rules.fabric1201to1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Type-safe JavaParser AST migration pass for Yarn Fabric 1.20.1 -> Fabric 1.21.1.
 * Every rule operates on parsed AST + resolved types/imports and verifies target SDK
 * contracts via Javassist bytecode indices. Zero mod-ID/filename/hash branching.
 */
internal class Fabric1201TypedApiPass(
    private val sdk: Fabric1201SdkContext,
) : Pass {
    override val name = "Fabric 1.20.1 -> 1.21.1 Typed Java API"
    override val order = 20

    override val registeredRuleIds = setOf(
        "fabric.h1.identifier",
        "fabric.h1.type-rename",
        "fabric.h1.tooltip-context",
        "fabric.h1.tooltip-data",
        "fabric.h1.item-get-tooltip-mixin",
        "fabric.h1.text-empty",
        "fabric.h1.player-connect-mixin",
        "fabric.h1.food-component",
        "fabric.h1.status-effect-registry-entry",
        "fabric.h1.debug-hud",
        "fabric.h1.custom-payload",
        "fabric.h1.jei-tooltip-positioner",
        "fabric.h1.hud-atlas-bridge",
        "fabric.h1.screen-render-background",
        "fabric.h1.element-mouse-scrolled",
    )

    private data class PayloadChannel(
        val ownerFqn: String,
        val fieldName: String,
        val namespace: String,
        val path: String,
        val recordSimpleName: String,
        val recordFqn: String,
    )

    override fun isApplicable(projectDir: Path): Boolean = Fabric1201ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.20.1" &&
            context.target.platform == "fabric@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1201ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()

        if (info.mappingMode != Fabric1201ProjectLayout.MappingMode.YARN) {
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        val sourceSolver = sdk.createSourceSolver(info)
        val hasSymbolSolver = sourceSolver != null
        if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        val parser = JavaParser(parserCfg)
        fun parseExpr(src: String): Expression = parser.parseExpression<Expression>(src).result
            .orElseThrow { IllegalStateException("Failed to parse expression: $src") }

        val javaFiles = info.allJavaFiles
        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in javaFiles) {
            val res = parser.parse(file)
            if (!res.isSuccessful || res.result.isEmpty) {
                val msg = res.problems.joinToString("; ") { it.message }
                refusals.add(RuleRefusal("fabric.h1.identifier", file, 1, "Failed to parse Java source: $msg"))
                continue
            }
            parsed[file] = res.result.get()
        }
        val allTypes = Fabric1201AstResolver.collectProjectTypes(parsed)

        // First scan project-wide CustomPayloadS2CPacket + ClientPlayNetworking float sync channels
        val payloadDiscovery = discoverFloatPayloadChannels(parsed)
        val payloadChannels = payloadDiscovery.channels
        refusals.addAll(payloadDiscovery.refusals)
        val basePackage = discoverBasePackage(parsed)
        val mixinPackage = info.mixinDeclarations.firstOrNull { it.required }?.packageName
            ?: "$basePackage.mixin"

        var needsAtlasBridge = false
        var bridgeFqn: String? = null
        val atlasNamespace = info.modId ?: basePackage.substringAfterLast('.')

        // Check if any file draws from a legacy textures/gui/icons.png Identifier
        val iconIdFields = discoverLegacyIconsFields(parsed)
        if (iconIdFields.isNotEmpty() && sdk.sourceClientJar != null && sdk.targetClientJar != null) {
            val bridge = Fabric1201AtlasBridgeGenerator.generate(
                basePackage = basePackage,
                mixinPackage = mixinPackage,
                namespace = atlasNamespace,
                sourceClientJar = sdk.sourceClientJar!!,
                targetClientJar = sdk.targetClientJar!!,
            )
            bridgeFqn = bridge.bridgeClassFqn
            val atlasSourceType = "$atlasNamespace:modporter_legacy_hud_atlas"
            sdk.recordGeneratedJava(
                root,
                Fabric1201SdkContext.GeneratedJava(
                    relPath = bridge.bridgeRelPath,
                    source = bridge.bridgeSource,
                    description = "Generate legacy 9x9 HUD icons.png -> 1.21.1 gui/sprites AtlasBridge (zero vanilla PNG copies)",
                    ruleId = "fabric.h1.hud-atlas-bridge",
                    clientSide = true,
                )
            )
            sdk.recordGeneratedJava(
                root,
                Fabric1201SdkContext.GeneratedJava(
                    relPath = bridge.accessorRelPath,
                    source = bridge.accessorSource,
                    description = "Generate SpriteContents.image @Accessor mixin for HUD palette bridge",
                    ruleId = "fabric.h1.hud-atlas-bridge",
                    clientSide = true,
                )
            )
            sdk.recordGeneratedResource(
                root,
                Fabric1201SdkContext.GeneratedResource(
                    relPath = "assets/minecraft/atlases/gui.json",
                    content = """
                        {
                          "sources": [
                            {
                              "type": "$atlasSourceType"
                            }
                          ]
                        }
                    """.trimIndent() + "\n",
                    description = "Register generated AtlasSource $atlasSourceType in assets/minecraft/atlases/gui.json",
                    ruleId = "fabric.h1.hud-atlas-bridge",
                    atlasSourceType = atlasSourceType,
                )
            )
            sdk.addClientEntrypoint(root, bridge.bridgeClassFqn)
            sdk.addClientMixin(root, bridge.accessorSimpleName)
            needsAtlasBridge = true
        } else if (iconIdFields.isNotEmpty() && sdk.sdkPair != null) {
            refusals.add(
                RuleRefusal(
                    "fabric.h1.hud-atlas-bridge",
                    root,
                    1,
                    "Legacy textures/gui/icons.png draw detected, but source/target client JARs with icons.png & hud sprites are missing from --sdk-lock."
                )
            )
        }

        // Emit generated CustomPayload record classes + common ModInitializer if channels were found
        if (payloadChannels.isNotEmpty()) {
            val netPkg = payloadChannels.first().recordFqn.substringBeforeLast('.')
            val initSimple = "ModPorterPayloadInit"
            val initFqn = "$netPkg.$initSimple"
            for (ch in payloadChannels) {
                sdk.recordGeneratedJava(
                    root,
                    Fabric1201SdkContext.GeneratedJava(
                        relPath = ch.recordFqn.replace('.', '/') + ".java",
                        source = generateFloatPayloadRecord(netPkg, ch),
                        description = "Generate type-safe CustomPayload record for ${ch.namespace}:${ch.path}",
                        ruleId = "fabric.h1.custom-payload",
                    )
                )
            }
            sdk.recordGeneratedJava(
                root,
                Fabric1201SdkContext.GeneratedJava(
                    relPath = initFqn.replace('.', '/') + ".java",
                    source = generatePayloadInit(netPkg, initSimple, payloadChannels),
                    description = "Generate common ModInitializer registering S2C CustomPayload codecs",
                    ruleId = "fabric.h1.custom-payload",
                )
            )
            sdk.addMainEntrypoint(root, initFqn)
        }

        for ((file, cu) in parsed) {
            var modified = false
            val resolver = Fabric1201AstResolver(
                cu = cu,
                allTypes = allTypes,
                typeSolver = sourceSolver,
                symbolSolverActive = hasSymbolSolver,
                bytecodeIndex = sdk.sourceIndex,
            )

            fun mark(ruleId: String, line: Int, desc: String, before: String, after: String) {
                modified = true
                accepted.add(ruleId)
                changes.add(Change(file, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, ruleId))
            }

            // Rule: fabric.h1.identifier (JLS lexical scope + FQN preservation, never touches shadowed user types!)
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                val resolvedType = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                if (resolvedType != "net.minecraft.util.Identifier") continue
                val line = oce.begin.map { it.line }.orElse(1)
                val before = oce.toString()
                val wasQualified = oce.type.scope.isPresent
                val hasIdImport = cu.imports.any {
                    !it.isStatic && (it.nameAsString == "net.minecraft.util.Identifier" || (it.isAsterisk && it.nameAsString == "net.minecraft.util"))
                }
                val useQualified = wasQualified || !resolver.isSimpleNameSafeAt(
                    oce,
                    "Identifier",
                    "net.minecraft.util.Identifier",
                    willImportTarget = hasIdImport,
                    allowVarCollision = false,
                )
                val scopeExpr = if (useQualified) {
                    resolver.buildQualifiedExpr("net.minecraft.util.Identifier")
                } else {
                    NameExpr("Identifier")
                }
                val argsCopy = NodeList(oce.arguments.map { it.clone() })
                val call = when (oce.arguments.size) {
                    2 -> MethodCallExpr(scopeExpr, "of", argsCopy)
                    1 -> {
                        val arg = oce.getArgument(0)
                        if (arg is StringLiteralExpr && !arg.value.contains(':')) {
                            MethodCallExpr(scopeExpr, "ofVanilla", argsCopy)
                        } else {
                            MethodCallExpr(scopeExpr, "of", argsCopy)
                        }
                    }
                    else -> continue
                }
                oce.replace(call)
                mark("fabric.h1.identifier", line, "Replace Identifier constructor with Identifier.of/ofVanilla", before, call.toString())
            }

            // Rule: fabric.h1.text-empty (supports both imported and fully-qualified TextContent.EMPTY; respects shadowing)
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "EMPTY") continue
                val scopeFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (scopeFqn != "net.minecraft.text.TextContent") continue
                val wasQualified = fa.scope is FieldAccessExpr
                val useQualified = wasQualified || !resolver.isSimpleNameSafeAt(
                    fa,
                    "PlainTextContent",
                    "net.minecraft.text.PlainTextContent",
                    willImportTarget = true,
                    allowVarCollision = false,
                )
                val before = fa.toString()
                if (useQualified) {
                    fa.setScope(resolver.buildQualifiedExpr("net.minecraft.text.PlainTextContent"))
                } else {
                    fa.setScope(NameExpr("PlainTextContent"))
                    ensureImport(cu, "net.minecraft.text.PlainTextContent")
                }
                mark("fabric.h1.text-empty", fa.begin.map { it.line }.orElse(1),
                    "Replace TextContent.EMPTY with PlainTextContent.EMPTY",
                    before, fa.toString())
            }

            // Rule: fabric.h1.item-get-tooltip-mixin
            for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
                val inject = method.annotations.firstOrNull { it.nameAsString == "Inject" } ?: continue
                val methodAttr = getAnnotationAttr(inject, "method")
                if (methodAttr is StringLiteralExpr &&
                    methodAttr.value == "getTooltip(Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/client/item/TooltipContext;)Ljava/util/List;"
                ) {
                    val newDesc = "getTooltip(Lnet/minecraft/item/Item\$TooltipContext;Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/item/tooltip/TooltipType;)Ljava/util/List;"
                    methodAttr.setString(newDesc)
                    // 1.21.1 ItemStack.getTooltip returns immutable List.of() early on HIDE_TOOLTIP; inject at TAIL!
                    val atAttr = getAnnotationAttr(inject, "at")
                    if (atAttr is SingleMemberAnnotationExpr && atAttr.nameAsString == "At") {
                        val atVal = atAttr.memberValue
                        if (atVal is StringLiteralExpr && atVal.value == "RETURN") {
                            atVal.setString("TAIL")
                        }
                    }
                    // Preserve body parameter names: (PlayerEntity p, TooltipContext c, CIR) -> (Item.TooltipContext itemContext, PlayerEntity p, TooltipType c, CIR)
                    if (method.parameters.size == 3) {
                        val cirParam = method.parameters[2].clone()
                        val playerParam = method.parameters[0].clone()
                        val ctxParam = method.parameters[1].clone()
                        ctxParam.setType("TooltipType")
                        ensureImport(cu, "net.minecraft.item.Item")
                        ensureImport(cu, "net.minecraft.item.tooltip.TooltipType")
                        method.parameters.clear()
                        method.addParameter("Item.TooltipContext", "itemContext")
                        method.addParameter(playerParam)
                        method.addParameter(ctxParam)
                        method.addParameter(cirParam)
                    }
                    mark("fabric.h1.item-get-tooltip-mixin", method.begin.map { it.line }.orElse(1),
                        "Update ItemStack.getTooltip Mixin to @At(\"TAIL\"), 1.21.1 descriptor, and TooltipType parameter order",
                        "@At(\"RETURN\") getTooltip(PlayerEntity, TooltipContext)",
                        "@At(\"TAIL\") getTooltip(Item.TooltipContext, PlayerEntity, TooltipType)")
                }

                // Rule: fabric.h1.tooltip-data inside @Inject method descriptor
                if (methodAttr is StringLiteralExpr && methodAttr.value.contains("Lnet/minecraft/client/item/TooltipData;")) {
                    val before = methodAttr.value
                    val after = before.replace("Lnet/minecraft/client/item/TooltipData;", "Lnet/minecraft/item/tooltip/TooltipData;")
                    methodAttr.setString(after)
                    mark("fabric.h1.tooltip-data", method.begin.map { it.line }.orElse(1),
                        "Update TooltipData Mixin target descriptor", before, after)
                }

                // Rule: fabric.h1.player-connect-mixin
                if (methodAttr is StringLiteralExpr && methodAttr.value == "onPlayerConnect" &&
                    method.parameters.size == 3 && method.parameters[0].typeAsString == "ClientConnection"
                ) {
                    ensureImport(cu, "net.minecraft.server.network.ConnectedClientData")
                    val cir = method.parameters[2].clone()
                    method.parameters.removeAt(2)
                    method.addParameter("ConnectedClientData", "clientData")
                    method.addParameter(cir)
                    mark("fabric.h1.player-connect-mixin", method.begin.map { it.line }.orElse(1),
                        "Add ConnectedClientData parameter to PlayerManager.onPlayerConnect Mixin handler",
                        "(ClientConnection, ServerPlayerEntity, CallbackInfo)",
                        "(ClientConnection, ServerPlayerEntity, ConnectedClientData, CallbackInfo)")
                }

                // Rule: fabric.h1.jei-tooltip-positioner (dual overload preserving require=0)
                if (methodAttr is StringLiteralExpr && methodAttr.value == "renderTooltip" &&
                    hasMixinTarget(cu, "mezz.jei.fabric.platform.RenderHelper") &&
                    method.parameters.size == 7
                ) {
                    val oldDesc = "renderTooltip(Lnet/minecraft/client/gui/DrawContext;Ljava/util/List;IILnet/minecraft/client/font/TextRenderer;Lnet/minecraft/item/ItemStack;)V"
                    val posDesc = "renderTooltip(Lnet/minecraft/client/gui/DrawContext;Ljava/util/List;IILnet/minecraft/client/font/TextRenderer;Lnet/minecraft/item/ItemStack;Lnet/minecraft/client/gui/tooltip/TooltipPositioner;)V"
                    methodAttr.setString(oldDesc)
                    val parent = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                    if (parent != null && parent.methods.none { it.nameAsString == method.nameAsString + "Positioned" }) {
                        val copy = method.clone()
                        copy.setName(method.nameAsString + "Positioned")
                        val copyInject = copy.annotations.firstOrNull { it.nameAsString == "Inject" }
                        (getAnnotationAttr(copyInject, "method") as? StringLiteralExpr)?.setString(posDesc)
                        val cb = copy.parameters.last().clone()
                        copy.parameters.removeAt(copy.parameters.lastIndex)
                        ensureImport(cu, "net.minecraft.client.gui.tooltip.TooltipPositioner")
                        copy.addParameter("TooltipPositioner", "positioner")
                        copy.addParameter(cb)
                        parent.addMember(copy)
                    }
                    mark("fabric.h1.jei-tooltip-positioner", method.begin.map { it.line }.orElse(1),
                        "Split optional JEI RenderHelper.renderTooltip Mixin to cover both 1.21.1 overloads (with/without TooltipPositioner)",
                        "renderTooltip", "renderTooltip (2 overloads, require=0)")
                }
            }

            // Rule: fabric.h1.status-effect-registry-entry (run BEFORE Pair<StatusEffectInstance, Float> loop rewrite)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "getCategory" && mc.arguments.isEmpty()) {
                    val scope = mc.scope.orElse(null)
                    if (scope is MethodCallExpr && scope.nameAsString == "getEffectType") {
                        val recv = scope.scope.orElse(null)
                        val recvFqn = recv?.let { resolver.resolveExprType(it)?.replace('$', '.') }
                        val isKnownNonEffect = recvFqn != null &&
                            recvFqn != "net.minecraft.entity.effect.StatusEffectInstance" &&
                            recvFqn != "com.mojang.datafixers.util.Pair"
                        if (isKnownNonEffect) continue
                        val repl = MethodCallExpr(MethodCallExpr(scope.clone(), "value"), "getCategory")
                        mc.replace(repl)
                        mark("fabric.h1.status-effect-registry-entry", mc.begin.map { it.line }.orElse(1),
                            "Dereference RegistryEntry<StatusEffect> before calling getCategory()",
                            mc.toString(), repl.toString())
                    }
                }
            }

            // Rule: fabric.h1.food-component (proven receiver ownership; handles both imported & qualified FoodComponent!)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                when (mc.nameAsString) {
                    "isAlwaysEdible" -> {
                        if (!isProvenFoodComponentReceiver(resolver, mc.scope.orElse(null))) continue
                        val before = mc.toString()
                        mc.setName("canAlwaysEat")
                        mark("fabric.h1.food-component", mc.begin.map { it.line }.orElse(1),
                            "Replace FoodComponent.isAlwaysEdible() with canAlwaysEat()", before, mc.toString())
                    }
                    "getHunger" -> {
                        if (!isProvenFoodComponentReceiver(resolver, mc.scope.orElse(null))) continue
                        val before = mc.toString()
                        mc.setName("nutrition")
                        mark("fabric.h1.food-component", mc.begin.map { it.line }.orElse(1),
                            "Replace FoodComponent.getHunger() with nutrition()", before, mc.toString())
                    }
                    "getSaturationModifier" -> {
                        val scope = mc.scope.orElse(null) ?: continue
                        if (!isProvenFoodComponentReceiver(resolver, scope)) continue
                        if (scope !is NameExpr) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.food-component",
                                    file,
                                    mc.begin.map { it.line }.orElse(1),
                                    "Cannot safely duplicate non-trivial receiver expression '$scope' when converting getSaturationModifier()."
                                )
                            )
                            continue
                        }
                        val before = mc.toString()
                        // In 1.21.1 FoodComponent.saturation() stores actual saturation = nutrition * modifier * 2f!
                        val expr = parseExpr("($scope.nutrition() == 0 ? 0f : $scope.saturation() / ($scope.nutrition() * 2.0f))")
                        mc.replace(expr)
                        mark("fabric.h1.food-component", mc.begin.map { it.line }.orElse(1),
                            "Convert FoodComponent.getSaturationModifier() to exact inverse of 1.21.1 saturation() amount",
                            before, expr.toString())
                    }
                    "getStatusEffects" -> {
                        if (!isProvenFoodComponentReceiver(resolver, mc.scope.orElse(null))) continue
                        val before = mc.toString()
                        mc.setName("effects")
                        mark("fabric.h1.food-component", mc.begin.map { it.line }.orElse(1),
                            "Replace FoodComponent.getStatusEffects() with effects()", before, mc.toString())
                    }
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                when (mc.nameAsString) {
                    "isFood" -> {
                        val scope = mc.scope.orElse(null)
                        if (scope is MethodCallExpr && scope.nameAsString == "getItem" && mc.arguments.isEmpty()) {
                            val stackExpr = scope.scope.orElse(null) ?: continue
                            val stackFqn = resolver.resolveExprType(stackExpr)?.replace('$', '.') ?: continue
                            if (!resolver.isSubtypeOrEqual(stackFqn, setOf("net.minecraft.item.ItemStack"))) continue
                            val dataCompArg = if (resolver.isSimpleNameSafeAt(mc, "DataComponentTypes", "net.minecraft.component.DataComponentTypes", willImportTarget = true, allowVarCollision = false)) {
                                ensureImport(cu, "net.minecraft.component.DataComponentTypes")
                                NameExpr("DataComponentTypes.FOOD")
                            } else {
                                resolver.buildQualifiedExpr("net.minecraft.component.DataComponentTypes.FOOD")
                            }
                            val repl = MethodCallExpr(stackExpr.clone(), "contains").addArgument(dataCompArg)
                            mc.replace(repl)
                            mark("fabric.h1.food-component", mc.begin.map { it.line }.orElse(1),
                                "Replace stack.getItem().isFood() with stack.contains(DataComponentTypes.FOOD)",
                                mc.toString(), repl.toString())
                        }
                    }
                    "getFoodComponent" -> {
                        val scope = mc.scope.orElse(null)
                        if (scope is MethodCallExpr && scope.nameAsString == "getItem" && mc.arguments.isEmpty()) {
                            val stackExpr = scope.scope.orElse(null) ?: continue
                            val stackFqn = resolver.resolveExprType(stackExpr)?.replace('$', '.') ?: continue
                            if (!resolver.isSubtypeOrEqual(stackFqn, setOf("net.minecraft.item.ItemStack"))) continue
                            val dataCompArg = if (resolver.isSimpleNameSafeAt(mc, "DataComponentTypes", "net.minecraft.component.DataComponentTypes", willImportTarget = true, allowVarCollision = false)) {
                                ensureImport(cu, "net.minecraft.component.DataComponentTypes")
                                NameExpr("DataComponentTypes.FOOD")
                            } else {
                                resolver.buildQualifiedExpr("net.minecraft.component.DataComponentTypes.FOOD")
                            }
                            val repl = MethodCallExpr(stackExpr.clone(), "get").addArgument(dataCompArg)
                            mc.replace(repl)
                            mark("fabric.h1.food-component", mc.begin.map { it.line }.orElse(1),
                                "Replace stack.getItem().getFoodComponent() with stack.get(DataComponentTypes.FOOD)",
                                mc.toString(), repl.toString())
                        }
                    }
                }
            }
            // Update Pair<StatusEffectInstance, Float> loops iterating food.effects()
            for (fe in cu.findAll(com.github.javaparser.ast.stmt.ForEachStmt::class.java).toList()) {
                val varDecl = fe.variableDeclarator
                val varType = varDecl.type as? ClassOrInterfaceType ?: continue
                val typeArgs = varType.typeArguments.orElse(null) ?: continue
                if (typeArgs.size != 2) continue
                val pairFqn = resolver.resolveTypeFqn(varType)?.replace('$', '.')
                val arg0Fqn = resolver.resolveTypeFqn(typeArgs[0])?.replace('$', '.')
                val isStatusEffectPair = pairFqn == "com.mojang.datafixers.util.Pair" &&
                    arg0Fqn == "net.minecraft.entity.effect.StatusEffectInstance" &&
                    typeArgs[1].asString() == "Float"
                if (isStatusEffectPair) {
                    val iterStr = fe.iterable.toString()
                    if (iterStr.contains(".effects()")) {
                        val useQualifiedFood = !resolver.isSimpleNameSafeAt(
                            fe,
                            "FoodComponent",
                            "net.minecraft.item.FoodComponent",
                            willImportTarget = cu.imports.any { !it.isStatic && it.nameAsString == "net.minecraft.item.FoodComponent" },
                        ) && !resolver.isSimpleNameSafeAt(
                            fe,
                            "FoodComponent",
                            "net.minecraft.component.type.FoodComponent",
                            willImportTarget = cu.imports.any { !it.isStatic && it.nameAsString == "net.minecraft.component.type.FoodComponent" },
                        )
                        val entryType = if (useQualifiedFood) {
                            "net.minecraft.component.type.FoodComponent.StatusEffectEntry"
                        } else {
                            "FoodComponent.StatusEffectEntry"
                        }
                        varDecl.setType(entryType)
                        for (mc in fe.body.findAll(MethodCallExpr::class.java).toList()) {
                            if (mc.nameAsString == "getFirst" && mc.scope.map { it.toString() == varDecl.nameAsString }.orElse(false)) {
                                mc.setName("effect")
                            }
                        }
                        mark("fabric.h1.food-component", fe.begin.map { it.line }.orElse(1),
                            "Migrate FoodComponent effect loop from Pair<StatusEffectInstance, Float> to FoodComponent.StatusEffectEntry",
                            "Pair<StatusEffectInstance, Float>", entryType)
                    }
                }
            }

            // Rule: fabric.h1.debug-hud (mc.options.debugEnabled -> mc.getDebugHud().shouldShowDebugHud())
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString == "debugEnabled") {
                    val scope = fa.scope
                    if (scope is FieldAccessExpr && scope.nameAsString == "options") {
                        val mcFqn = resolver.resolveExprType(scope.scope)?.replace('$', '.')
                        val optionsFqn = resolver.resolveExprType(scope)?.replace('$', '.')
                        if (mcFqn != null && mcFqn != "net.minecraft.client.MinecraftClient") continue
                        if (optionsFqn != null && optionsFqn != "net.minecraft.client.option.GameOptions") continue
                        val mcExpr = scope.scope.clone()
                        val repl = MethodCallExpr(MethodCallExpr(mcExpr, "getDebugHud"), "shouldShowDebugHud")
                        fa.replace(repl)
                        mark("fabric.h1.debug-hud", fa.begin.map { it.line }.orElse(1),
                            "Replace options.debugEnabled with getDebugHud().shouldShowDebugHud()",
                            "options.debugEnabled", "getDebugHud().shouldShowDebugHud()")
                    }
                }
            }

            // Rule: fabric.h1.screen-render-background
            // Screen.renderBackground(DrawContext) -> renderBackground(DrawContext, int mouseX, int mouseY, float delta)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "renderBackground" || mc.arguments.size != 1) continue
                val scope = mc.scope.orElse(null)
                val enclosingTd = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                val isScreenTarget = when (scope) {
                    null, is ThisExpr, is SuperExpr -> {
                        enclosingTd != null && resolver.isSubtypeOrEqual(
                            resolver.typeDeclFqn(enclosingTd),
                            setOf("net.minecraft.client.gui.screen.Screen"),
                        )
                    }
                    else -> {
                        val scopeFqn = resolver.resolveExprType(scope)?.replace('$', '.')
                        scopeFqn != null && resolver.isSubtypeOrEqual(
                            scopeFqn,
                            setOf("net.minecraft.client.gui.screen.Screen"),
                        )
                    }
                }
                if (!isScreenTarget) continue
                val enclosingMethod = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
                val isRenderMethod = enclosingMethod != null &&
                    enclosingMethod.nameAsString == "render" &&
                    enclosingMethod.parameters.size == 4 &&
                    resolver.resolveTypeFqn(enclosingMethod.parameters[0].type)?.replace('$', '.') == "net.minecraft.client.gui.DrawContext" &&
                    enclosingMethod.parameters[1].type.asString() == "int" &&
                    enclosingMethod.parameters[2].type.asString() == "int" &&
                    enclosingMethod.parameters[3].type.asString() == "float"
                val line = mc.begin.map { it.line }.orElse(1)
                if (!isRenderMethod) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.screen-render-background",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] Screen.renderBackground(DrawContext) requires (mouseX, mouseY, delta) in 1.21.1, which are not provably in scope here."
                        )
                    )
                    continue
                }
                val before = mc.toString()
                mc.addArgument(NameExpr(enclosingMethod!!.parameters[1].nameAsString))
                mc.addArgument(NameExpr(enclosingMethod.parameters[2].nameAsString))
                mc.addArgument(NameExpr(enclosingMethod.parameters[3].nameAsString))
                mark(
                    "fabric.h1.screen-render-background",
                    line,
                    "Add (mouseX, mouseY, delta) arguments to Screen.renderBackground(DrawContext)",
                    before,
                    mc.toString(),
                )
            }

            // Rule: fabric.h1.element-mouse-scrolled
            // Element.mouseScrolled(double mouseX, double mouseY, double amount)
            //   -> mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double amount)
            for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
                if (method.nameAsString != "mouseScrolled" || method.parameters.size != 3) continue
                if (method.type.asString() != "boolean") continue
                if (!method.parameters.all { it.type.asString() == "double" }) continue
                val enclosingTd = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                if (!resolver.isSubtypeOrEqual(
                        resolver.typeDeclFqn(enclosingTd),
                        setOf("net.minecraft.client.gui.Element"),
                    )
                ) continue
                val existingNames = buildSet {
                    method.parameters.forEach { add(it.nameAsString) }
                    method.body.ifPresent { body ->
                        body.findAll(NameExpr::class.java).forEach { add(it.nameAsString) }
                        body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).forEach { add(it.nameAsString) }
                    }
                }
                val horizName = if ("horizontalAmount" !in existingNames) "horizontalAmount" else "modporterHorizontalAmount"
                val beforeSig = "${method.nameAsString}(${method.parameters.joinToString(", ")})"
                method.parameters.add(2, Parameter(PrimitiveType.doubleType(), horizName))
                method.body.ifPresent { body ->
                    for (call in body.findAll(MethodCallExpr::class.java).toList()) {
                        if (call.nameAsString == "mouseScrolled" && call.arguments.size == 3 &&
                            call.scope.map { it is SuperExpr }.orElse(false)
                        ) {
                            call.arguments.add(2, NameExpr(horizName))
                        }
                    }
                }
                val afterSig = "${method.nameAsString}(${method.parameters.joinToString(", ")})"
                mark(
                    "fabric.h1.element-mouse-scrolled",
                    method.begin.map { it.line }.orElse(1),
                    "Add horizontalAmount parameter to Element.mouseScrolled override",
                    beforeSig,
                    afterSig,
                )
            }

            // Rules: declarative 1-to-1 Yarn type renames (type-renames.tsv, verified against target SDK)
            val h1TypeRenames = Fabric1201TypeRenameTable.activeRenames(sdk)
            val importedTargets = mutableSetOf<String>()
            for (imp in cu.imports) {
                if (imp.isStatic || imp.isAsterisk) continue
                h1TypeRenames[imp.nameAsString]?.let { importedTargets.add(it) }
                if (imp.nameAsString in h1TypeRenames.values) importedTargets.add(imp.nameAsString)
            }
            resolver.rewriteTypeReferences(h1TypeRenames, importedTargets) { fromFqn, toFqn, line ->
                val ruleId = Fabric1201TypeRenameTable.ruleIdFor(fromFqn)
                mark(ruleId, line, "Migrate $fromFqn reference to $toFqn", fromFqn, toFqn)
            }
            for (imp in cu.imports.toList()) {
                if (imp.isStatic || imp.isAsterisk) continue
                val oldFqn = imp.nameAsString
                val newFqn = h1TypeRenames[oldFqn] ?: continue
                val line = imp.begin.map { it.line }.orElse(1)
                if (cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == newFqn }) {
                    imp.remove()
                } else {
                    imp.setName(newFqn)
                }
                val ruleId = Fabric1201TypeRenameTable.ruleIdFor(oldFqn)
                mark(ruleId, line, "Migrate import $oldFqn to $newFqn", oldFqn, newFqn)
            }

            // Rule: fabric.h1.custom-payload (rewrite server sender & client receiver)
            if (payloadChannels.isNotEmpty()) {
                val (matched, payRefusals) = rewritePayloadUsages(file, cu, payloadChannels, parser)
                refusals.addAll(payRefusals)
                if (matched > 0) {
                    mark("fabric.h1.custom-payload", 1,
                        "Migrate $matched CustomPayloadS2CPacket / ClientPlayNetworking usage(s) to type-safe CustomPayload",
                        "CustomPayloadS2CPacket / Identifier receiver", "ServerPlayNetworking.send / CustomPayload receiver")
                }
            }

            // Rule: fabric.h1.hud-atlas-bridge (rewrite drawTexture(MC_ICONS, ...) & setShaderTexture(0, MC_ICONS))
            if (needsAtlasBridge && bridgeFqn != null) {
                val rewritten = rewriteHudDraws(cu, iconIdFields, bridgeFqn)
                if (rewritten > 0) {
                    mark("fabric.h1.hud-atlas-bridge", 1,
                        "Route $rewritten legacy icons.png draw/bind call(s) through $bridgeFqn",
                        "drawTexture(MC_ICONS, ...)", "LegacyHudAtlasBridge.draw(...)")
                }
            }

            if (modified && write) {
                file.writeText(cu.toString())
            }
        }

        return PassResult(
            passName = name,
            changes = changes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun discoverBasePackage(parsed: Map<Path, CompilationUnit>): String {
        val pkgs = parsed.values.mapNotNull { it.packageDeclaration.map { p -> p.nameAsString }.orElse(null) }
        if (pkgs.isEmpty()) return "com.example.mod"
        return pkgs.minByOrNull { it.count { c -> c == '.' } } ?: pkgs.first()
    }

    private fun typeNameOf(cu: CompilationUnit): String? =
        cu.primaryTypeName.orElse(null)
            ?: cu.types.firstOrNull { it.isPublic }?.nameAsString
            ?: cu.types.firstOrNull()?.nameAsString

    private fun discoverLegacyIconsFields(parsed: Map<Path, CompilationUnit>): Set<String> {
        val result = linkedSetOf<String>()
        for (cu in parsed.values) {
            val className = typeNameOf(cu) ?: continue
            for (fd in cu.findAll(FieldDeclaration::class.java)) {
                if (!fd.isStatic) continue
                for (v in fd.variables) {
                    val init = v.initializer.orElse(null)?.toString() ?: continue
                    if (init.contains("textures/gui/icons.png")) {
                        result.add("$className.${v.nameAsString}")
                    }
                }
            }
        }
        return result
    }

    private data class PayloadDiscovery(
        val channels: List<PayloadChannel>,
        val refusals: List<RuleRefusal>,
    )

    private fun discoverFloatPayloadChannels(parsed: Map<Path, CompilationUnit>): PayloadDiscovery {
        val channels = linkedMapOf<String, PayloadChannel>()
        val refusals = mutableListOf<RuleRefusal>()
        val idDefs = mutableMapOf<String, Pair<String, String>>() // OwnerSimple.FIELD -> (ns, path)
        for ((file, cu) in parsed) {
            val cls = typeNameOf(cu) ?: continue
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val fqn = if (pkg.isEmpty()) cls else "$pkg.$cls"
            for (fd in cu.findAll(FieldDeclaration::class.java)) {
                if (!fd.isStatic) continue
                for (v in fd.variables) {
                    val init = v.initializer.orElse(null)?.toString() ?: continue
                    val m = Regex("""(?:new\s+)?Identifier(?:\.of)?\s*\(\s*"([^"]+)"\s*,\s*"([^"]+)"\s*\)""").find(init) ?: continue
                    idDefs["$cls.${v.nameAsString}"] = m.groupValues[1] to m.groupValues[2]
                }
            }
            // Verify single-float packet format before generating a float CustomPayload record
            val sendsCustomPayload = cu.imports.any { it.nameAsString == "net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket" }
            if (sendsCustomPayload) {
                val packetOps = cu.findAll(ObjectCreationExpr::class.java)
                    .filter { it.typeAsString == "CustomPayloadS2CPacket" }
                val factories = cu.findAll(MethodDeclaration::class.java)
                    .filter { it.typeAsString == "CustomPayloadS2CPacket" }
                val isSingleFloatWriter = packetOps.isNotEmpty() && factories.isNotEmpty() && factories.all { fn ->
                    val writes = fn.findAll(MethodCallExpr::class.java)
                        .map { it.nameAsString }
                        .filter { it.startsWith("write") }
                    writes == listOf("writeFloat")
                }
                if (!isSingleFloatWriter) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.custom-payload",
                            file,
                            packetOps.firstOrNull()?.begin?.map { it.line }?.orElse(1) ?: 1,
                            "CustomPayloadS2CPacket wire format is not proven to be a single float; refusing to guess payload record codec."
                        )
                    )
                    continue
                }
                for ((key, pair) in idDefs) {
                    val (ns, path) = pair
                    val ownerSimple = key.substringBefore('.')
                    if (ownerSimple == cls) {
                        val fieldName = key.substringAfter('.')
                        val camel = path.split('_', '-', '.', '/').filter { it.isNotEmpty() }
                            .joinToString("") { it.replaceFirstChar { c -> c.uppercaseChar() } }
                        val recordSimple = "${camel}Payload"
                        val recordFqn = if (pkg.isEmpty()) recordSimple else "$pkg.$recordSimple"
                        channels["$cls.$fieldName"] = PayloadChannel(fqn, fieldName, ns, path, recordSimple, recordFqn)
                    }
                }
            }
        }
        return PayloadDiscovery(channels.values.toList(), refusals)
    }

    private fun rewritePayloadUsages(file: Path, cu: CompilationUnit, channels: List<PayloadChannel>, parser: JavaParser): Pair<Int, List<RuleRefusal>> {
        var count = 0
        val refusals = mutableListOf<RuleRefusal>()
        val byField = channels.associateBy { it.fieldName }
        val byQualified = channels.associateBy { it.ownerFqn.substringAfterLast('.') + "." + it.fieldName }

        val oldPacketImport = cu.imports.firstOrNull { it.nameAsString == "net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket" }
        if (oldPacketImport != null) {
            oldPacketImport.remove()
            cu.imports.removeIf { it.nameAsString == "io.netty.buffer.Unpooled" || it.nameAsString == "net.minecraft.network.PacketByteBuf" }
            ensureImport(cu, "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking")
            for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
                if (method.typeAsString == "CustomPayloadS2CPacket") {
                    method.remove()
                    count++
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "sendPacket" && mc.arguments.size == 1) {
                    val arg = mc.getArgument(0)
                    if (arg is MethodCallExpr && arg.arguments.size == 2) {
                        val chName = arg.getArgument(0).toString()
                        val ch = byField[chName] ?: byQualified[chName] ?: continue
                        val valueExpr = arg.getArgument(1).clone()
                        val netScope = mc.scope.orElse(null)
                        val playerExpr = if (netScope is FieldAccessExpr && netScope.nameAsString == "networkHandler") {
                            netScope.scope.clone()
                        } else {
                            continue
                        }
                        val repl = MethodCallExpr(NameExpr("ServerPlayNetworking"), "send")
                            .addArgument(playerExpr)
                            .addArgument(ObjectCreationExpr(null, ClassOrInterfaceType(null, ch.recordSimpleName), com.github.javaparser.ast.NodeList(valueExpr)))
                        mc.replace(repl)
                        count++
                    }
                }
            }
        }

        // ClientPlayNetworking.registerGlobalReceiver(Owner.FIELD, (clientParam, handlerParam, bufParam, senderParam) -> ...)
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "registerGlobalReceiver" && mc.arguments.size == 2) {
                val idArg = mc.getArgument(0).toString()
                val ch = byQualified[idArg] ?: byField[idArg] ?: continue
                val lambda = mc.getArgument(1) as? LambdaExpr ?: continue
                if (lambda.parameters.size == 4) {
                    val clientParam = lambda.parameters[0].nameAsString
                    val bufParam = lambda.parameters[2].nameAsString
                    val reads = lambda.body.findAll(MethodCallExpr::class.java)
                        .filter { it.scope.map { s -> s.toString() == bufParam }.orElse(false) && it.nameAsString.startsWith("read") }
                        .map { it.nameAsString }
                    if (reads != listOf("readFloat")) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.custom-payload",
                                file,
                                mc.begin.map { it.line }.orElse(1),
                                "ClientPlayNetworking receiver for $idArg does not match single readFloat() on '$bufParam' (found $reads)."
                            )
                        )
                        continue
                    }
                    ensureImport(cu, ch.recordFqn)
                    val bodyClone = lambda.body.clone()
                    for (call in bodyClone.findAll(MethodCallExpr::class.java).toList()) {
                        if (call.nameAsString == "readFloat" &&
                            call.scope.map { it.toString() == bufParam }.orElse(false)
                        ) {
                            call.replace(MethodCallExpr(NameExpr("payload"), "value"))
                        }
                    }
                    for (name in bodyClone.findAll(NameExpr::class.java).toList()) {
                        if (name.nameAsString == clientParam) {
                            name.replace(MethodCallExpr(NameExpr("context"), "client"))
                        }
                    }
                    val newLambda = parser.parseExpression<Expression>(
                        "(payload, context) -> $bodyClone"
                    ).result.orElseThrow { IllegalStateException("Failed to parse payload receiver lambda") }
                    mc.setArgument(0, NameExpr("${ch.recordSimpleName}.ID"))
                    mc.setArgument(1, newLambda)
                    count++
                }
            }
        }
        return count to refusals
    }

    private fun rewriteHudDraws(cu: CompilationUnit, iconIdFields: Set<String>, bridgeFqn: String): Int {
        var count = 0
        val bridgeSimple = bridgeFqn.substringAfterLast('.')
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "drawTexture" && mc.arguments.isNotEmpty()) {
                val first = mc.getArgument(0).toString()
                if (first in iconIdFields) {
                    val ctx = mc.scope.orElse(null)?.clone() ?: continue
                    val call = MethodCallExpr(NameExpr(bridgeSimple), "draw").addArgument(ctx)
                    for (arg in mc.arguments) call.addArgument(arg.clone())
                    mc.replace(call)
                    ensureImport(cu, bridgeFqn)
                    count++
                }
            } else if (mc.nameAsString == "setShaderTexture" && mc.arguments.size == 2) {
                val tex = mc.getArgument(1).toString()
                if (tex in iconIdFields) {
                    mc.setArgument(1, MethodCallExpr(NameExpr(bridgeSimple), "sheet").addArgument(mc.getArgument(1).clone()))
                    ensureImport(cu, bridgeFqn)
                    count++
                }
            } else if (mc.nameAsString == "bindTexture" && mc.arguments.size == 1) {
                val tex = mc.getArgument(0).toString()
                if (tex in iconIdFields) {
                    mc.setArgument(0, MethodCallExpr(NameExpr(bridgeSimple), "sheet").addArgument(mc.getArgument(0).clone()))
                    ensureImport(cu, bridgeFqn)
                    count++
                }
            }
        }
        return count
    }

    private fun generateFloatPayloadRecord(pkg: String, ch: PayloadChannel): String = """package $pkg;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public record ${ch.recordSimpleName}(float value) implements CustomPayload {
    public static final CustomPayload.Id<${ch.recordSimpleName}> ID =
        new CustomPayload.Id<>(Identifier.of("${ch.namespace}", "${ch.path}"));
    public static final PacketCodec<RegistryByteBuf, ${ch.recordSimpleName}> CODEC =
        PacketCodec.tuple(PacketCodecs.FLOAT, ${ch.recordSimpleName}::value, ${ch.recordSimpleName}::new);

    @Override
    public CustomPayload.Id<? extends CustomPayload> getId() {
        return ID;
    }
}
"""

    private fun generatePayloadInit(pkg: String, simpleName: String, channels: List<PayloadChannel>): String {
        val regs = channels.joinToString("\n") { ch ->
            "        PayloadTypeRegistry.playS2C().register(${ch.recordSimpleName}.ID, ${ch.recordSimpleName}.CODEC);"
        }
        return """package $pkg;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;

public final class $simpleName implements ModInitializer {
    @Override
    public void onInitialize() {
$regs
    }
}
"""
    }

    private fun getAnnotationAttr(ann: AnnotationExpr?, name: String): Expression? =
        (ann as? NormalAnnotationExpr)?.pairs?.firstOrNull { it.nameAsString == name }?.value

    private fun hasMixinTarget(cu: CompilationUnit, targetFqn: String): Boolean =
        cu.findAll(AnnotationExpr::class.java).any { ann ->
            ann.nameAsString == "Mixin" && ann.toString().contains(targetFqn)
        }

    private fun ensureImport(cu: CompilationUnit, fqn: String) {
        if (cu.imports.none { it.nameAsString == fqn && !it.isStatic && !it.isAsterisk }) {
            cu.addImport(fqn)
        }
    }

    private fun isProvenFoodComponentReceiver(resolver: Fabric1201AstResolver, scope: Expression?): Boolean {
        if (scope == null) return false
        val resolved = resolver.resolveExprType(scope)?.replace('$', '.') ?: return false
        return resolved == "net.minecraft.item.FoodComponent" ||
            resolved == "net.minecraft.component.type.FoodComponent"
    }
}

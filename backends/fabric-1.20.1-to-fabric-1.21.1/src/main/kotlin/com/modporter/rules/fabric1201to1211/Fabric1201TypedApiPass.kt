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
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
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
        "fabric.h1.entity-teleport",
        "fabric.h1.lootable-container-be",
        "fabric.h1.block-on-use",
        "fabric.h1.fabric-item-settings",
        "fabric.h1.block-codec",
        "fabric.h1.block-entity-nbt",
        "fabric.h1.model-render-color",
        "fabric.h1.sheep-rgb-color",
        "fabric.h1.item-stack-components",
        "fabric.h1.entity-data-tracker",
        "fabric.h1.item-tooltip",
        "fabric.h1.living-entity-renderer-setup-transforms",
        "fabric.h1.block-pick-stack",
        "fabric.h1.entity-type-create",
        "fabric.h1.item-stack-nbt",
        "fabric.h1.living-entity-drop",
        "fabric.h1.mob-initialize-mixin",
        "fabric.h1.potion-contents",
        "fabric.h1.map-decoration",
        "fabric.h1.item-stack-custom-data",
        "fabric.h1.clickable-widget-render",
    )

    private enum class PayloadKind { SINGLE_FLOAT, RAW_BUF }

    private data class PayloadChannel(
        val ownerFqn: String,
        val fieldName: String,
        val namespace: String,
        val path: String,
        val recordSimpleName: String,
        val recordFqn: String,
        val kind: PayloadKind = PayloadKind.SINGLE_FLOAT,
        val s2c: Boolean = true,
        val c2s: Boolean = false,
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

        val basePackage = discoverBasePackage(parsed)
        val mixinPackage = info.mixinDeclarations.firstOrNull { it.required }?.packageName
            ?: "$basePackage.mixin"

        // First scan project-wide S2C/C2S CustomPayload channels (single-float & proven PacketByteBuf)
        val payloadDiscovery = discoverPayloadChannels(parsed, allTypes, basePackage)
        val payloadChannels = payloadDiscovery.channels
        refusals.addAll(payloadDiscovery.refusals)

        // Pre-scan Mixin hierarchies injecting into 1.20.1 5-arg MobEntity.initialize(..., NbtCompound)
        data class MobInitTarget(
            val baseMixinFqn: String,
            val handlerName: String,
            val unsafe: Boolean,
        )
        val mobInitTargets = mutableListOf<MobInitTarget>()
        run {
            val mobInitParamFqns = listOf(
                "net.minecraft.world.ServerWorldAccess",
                "net.minecraft.world.LocalDifficulty",
                "net.minecraft.entity.SpawnReason",
                "net.minecraft.entity.EntityData",
                "net.minecraft.nbt.NbtCompound",
                "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable",
            )
            fun hasMobInitSignature(m: MethodDeclaration, r: Fabric1201AstResolver): Boolean {
                if (m.parameters.size != 6) return false
                return m.parameters.map { r.resolveTypeFqn(it.type)?.replace('$', '.') } == mobInitParamFqns
            }
            fun isMobInitInject(m: MethodDeclaration): Boolean {
                for (ann in m.annotations) {
                    if (ann.nameAsString != "Inject" && ann.nameAsString != "org.spongepowered.asm.mixin.injection.Inject") continue
                    val methodVal = when (ann) {
                        is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "method" }?.value
                        else -> null
                    } ?: continue
                    val strings = methodVal.findAll(StringLiteralExpr::class.java).map { it.value }
                    if (strings.any { s ->
                            s == "initialize" ||
                                s.contains("initialize(Lnet/minecraft/world/ServerWorldAccess;Lnet/minecraft/world/LocalDifficulty;Lnet/minecraft/entity/SpawnReason;Lnet/minecraft/entity/EntityData;Lnet/minecraft/nbt/NbtCompound;)Lnet/minecraft/entity/EntityData;")
                        }
                    ) {
                        return true
                    }
                }
                return false
            }
            fun usesRemovedNbtParam(m: MethodDeclaration, handlerName: String): Boolean {
                val nbtParamName = m.parameters[4].nameAsString
                val body = m.body.orElse(null) ?: return false
                val superCalls = body.findAll(MethodCallExpr::class.java)
                    .filter { it.nameAsString == handlerName && it.arguments.size == 6 && it.scope.map { s -> s is SuperExpr }.orElse(false) }
                val superNbtArgs = superCalls.map { it.getArgument(4) }
                return body.findAll(NameExpr::class.java).any { ne -> ne.nameAsString == nbtParamName && superNbtArgs.none { it === ne } }
            }
            val resolversByFile = parsed.mapValues { (_, cu) ->
                Fabric1201AstResolver(
                    cu = cu,
                    allTypes = allTypes,
                    typeSolver = sourceSolver,
                    symbolSolverActive = hasSymbolSolver,
                    bytecodeIndex = sdk.sourceIndex,
                )
            }
            val candidates = mutableListOf<Triple<Path, String, MethodDeclaration>>()
            for ((f, cu) in parsed) {
                val r = resolversByFile[f]!!
                for (td in cu.findAll(TypeDeclaration::class.java)) {
                    val targets = r.resolveMixinTargets(td)
                    if (targets.none { r.isSubtypeOrEqual(it, setOf("net.minecraft.entity.mob.MobEntity")) }) continue
                    for (m in td.methods) {
                        if (isMobInitInject(m) && hasMobInitSignature(m, r)) {
                            candidates.add(Triple(f, r.typeDeclFqn(td), m))
                        }
                    }
                }
            }
            for ((baseFile, baseFqn, baseMethod) in candidates) {
                val handlerName = baseMethod.nameAsString
                var unsafe = false
                if (usesRemovedNbtParam(baseMethod, handlerName)) {
                    unsafe = true
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.mob-initialize-mixin",
                            baseFile,
                            baseMethod.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Mixin @Inject on MobEntity.initialize reads removed 1.20.1 NbtCompound parameter '${baseMethod.parameters[4].nameAsString}'."
                        )
                    )
                }
                for ((subFile, subCu) in parsed) {
                    val sr = resolversByFile[subFile]!!
                    for (subTd in subCu.findAll(TypeDeclaration::class.java)) {
                        val subFqn = sr.typeDeclFqn(subTd)
                        if (subFqn == baseFqn) continue
                        if (!sr.isSubtypeOrEqual(subFqn, setOf(baseFqn))) continue
                        for (subM in subTd.methods) {
                            if (subM.nameAsString == handlerName && hasMobInitSignature(subM, sr) && usesRemovedNbtParam(subM, handlerName)) {
                                unsafe = true
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.mob-initialize-mixin",
                                        subFile,
                                        subM.begin.map { it.line }.orElse(1),
                                        "[NON_LOSSLESS_FEATURE] Mixin override of MobEntity.initialize handler '$handlerName' reads removed 1.20.1 NbtCompound parameter '${subM.parameters[4].nameAsString}'."
                                    )
                                )
                            }
                        }
                    }
                }
                mobInitTargets.add(MobInitTarget(baseFqn, handlerName, unsafe))
            }
        }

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
            val allSingleFloat = payloadChannels.all { it.kind == PayloadKind.SINGLE_FLOAT }
            val netPkg = if (allSingleFloat) {
                payloadChannels.first().recordFqn.substringBeforeLast('.')
            } else {
                "$basePackage.modporter_compat.net"
            }
            val initSimple = "ModPorterPayloadInit"
            val initFqn = "$netPkg.$initSimple"
            for (ch in payloadChannels) {
                val chPkg = ch.recordFqn.substringBeforeLast('.')
                val src = when (ch.kind) {
                    PayloadKind.SINGLE_FLOAT -> generateFloatPayloadRecord(chPkg, ch)
                    PayloadKind.RAW_BUF -> generateRawBufPayloadRecord(chPkg, ch)
                }
                sdk.recordGeneratedJava(
                    root,
                    Fabric1201SdkContext.GeneratedJava(
                        relPath = ch.recordFqn.replace('.', '/') + ".java",
                        source = src,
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
                    description = "Generate common ModInitializer registering CustomPayload codecs",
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

            // Rule: fabric.h1.entity-teleport
            // Entity.teleport(double x, double y, double z) -> Entity.requestTeleport(double x, double y, double z)
            val entityTargetOk = sdk.targetIndex?.hasMethod("net.minecraft.entity.Entity", "requestTeleport", "(DDD)V") ?: true
            if (entityTargetOk) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "teleport" || mc.arguments.size != 3) continue
                    val scope = mc.scope.orElse(null)
                    val isEntityReceiver = when (scope) {
                        null, is ThisExpr, is SuperExpr -> {
                            val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                            if (td == null) false
                            else {
                                val candidates = buildSet {
                                    add(resolver.typeDeclFqn(td))
                                    addAll(resolver.resolveMixinTargets(td))
                                }
                                candidates.any { resolver.isSubtypeOrEqual(it, setOf("net.minecraft.entity.Entity")) }
                            }
                        }
                        else -> {
                            val fqn = resolver.resolveExprType(scope)?.replace('$', '.')
                            fqn != null && resolver.isSubtypeOrEqual(fqn, setOf("net.minecraft.entity.Entity"))
                        }
                    }
                    if (!isEntityReceiver) continue
                    val before = mc.toString()
                    mc.setName("requestTeleport")
                    mark(
                        "fabric.h1.entity-teleport",
                        mc.begin.map { it.line }.orElse(1),
                        "Replace removed Entity.teleport(double, double, double) with Entity.requestTeleport(double, double, double)",
                        before,
                        mc.toString(),
                    )
                }
                // Also rename @Shadow Entity.teleport(double, double, double) declarations in Entity mixins
                for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
                    if (method.nameAsString != "teleport" || method.parameters.size != 3) continue
                    if (!method.parameters.all { it.type.asString() == "double" }) continue
                    val hasShadow = method.annotations.any {
                        it.nameAsString == "Shadow" || it.nameAsString == "org.spongepowered.asm.mixin.Shadow"
                    }
                    if (!hasShadow) continue
                    val td = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                    val targets = resolver.resolveMixinTargets(td)
                    if (!targets.any { resolver.isSubtypeOrEqual(it, setOf("net.minecraft.entity.Entity")) }) continue
                    val before = method.declarationAsString
                    method.setName("requestTeleport")
                    mark(
                        "fabric.h1.entity-teleport",
                        method.begin.map { it.line }.orElse(1),
                        "Rename @Shadow Entity.teleport(double, double, double) to requestTeleport",
                        before,
                        method.declarationAsString,
                    )
                }
            }

            // Rule: fabric.h1.lootable-container-be
            // LootableContainerBlockEntity / LootableInventory:
            //   checkLootInteraction(PlayerEntity) -> generateLoot(PlayerEntity)
            //   getInvStackList() -> getHeldStacks()
            //   setInvStackList(DefaultedList<ItemStack>) -> setHeldStacks(DefaultedList<ItemStack>)
            val lootableOwners = setOf(
                "net.minecraft.block.entity.LootableContainerBlockEntity",
                "net.minecraft.block.entity.LockableContainerBlockEntity",
                "net.minecraft.inventory.LootableInventory",
            )
            val heldStackOwners = setOf(
                "net.minecraft.block.entity.LootableContainerBlockEntity",
                "net.minecraft.block.entity.LockableContainerBlockEntity",
            )
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val targetName = when {
                    mc.nameAsString == "checkLootInteraction" && mc.arguments.size == 1 -> "generateLoot"
                    mc.nameAsString == "deserializeLootTable" && mc.arguments.size == 1 -> "readLootTable"
                    mc.nameAsString == "serializeLootTable" && mc.arguments.size == 1 -> "writeLootTable"
                    mc.nameAsString == "getInvStackList" && mc.arguments.isEmpty() -> "getHeldStacks"
                    mc.nameAsString == "setInvStackList" && mc.arguments.size == 1 -> "setHeldStacks"
                    else -> continue
                }
                val owners = if (targetName in setOf("generateLoot", "readLootTable", "writeLootTable")) lootableOwners else heldStackOwners
                val scope = mc.scope.orElse(null)
                val isMatch = when (scope) {
                    null, is ThisExpr, is SuperExpr -> {
                        val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                        if (td == null) false
                        else {
                            val candidates = buildSet {
                                add(resolver.typeDeclFqn(td))
                                addAll(resolver.resolveMixinTargets(td))
                            }
                            candidates.any { resolver.isSubtypeOrEqual(it, owners) }
                        }
                    }
                    else -> {
                        val fqn = resolver.resolveExprType(scope)?.replace('$', '.')
                        fqn != null && resolver.isSubtypeOrEqual(fqn, owners)
                    }
                }
                if (!isMatch) continue
                val before = mc.toString()
                mc.setName(targetName)
                mark(
                    "fabric.h1.lootable-container-be",
                    mc.begin.map { it.line }.orElse(1),
                    "Migrate LootableContainerBlockEntity method to 1.21.1 $targetName",
                    before,
                    mc.toString(),
                )
            }
            for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
                val targetName = when {
                    method.nameAsString == "getInvStackList" && method.parameters.isEmpty() -> "getHeldStacks"
                    method.nameAsString == "setInvStackList" && method.parameters.size == 1 -> "setHeldStacks"
                    else -> continue
                }
                val td = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), heldStackOwners)) continue
                val before = method.nameAsString
                method.setName(targetName)
                mark(
                    "fabric.h1.lootable-container-be",
                    method.begin.map { it.line }.orElse(1),
                    "Rename LootableContainerBlockEntity override $before to $targetName",
                    before,
                    targetName,
                )
            }

            // Rule: fabric.h1.block-on-use
            // AbstractBlock.onUse(BlockState, World, BlockPos, PlayerEntity, Hand, BlockHitResult)
            //   -> onUse(BlockState, World, BlockPos, PlayerEntity, BlockHitResult) when Hand param is unused (or only passed to super.onUse)
            //   -> onUseWithItem(ItemStack, BlockState, World, BlockPos, PlayerEntity, Hand, BlockHitResult) returning ItemActionResult when Hand IS used
            for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
                if (method.nameAsString != "onUse" || method.parameters.size != 6) continue
                if (resolver.resolveTypeFqn(method.type)?.replace('$', '.') != "net.minecraft.util.ActionResult") continue
                val pTypes = method.parameters.map { resolver.resolveTypeFqn(it.type)?.replace('$', '.') }
                if (pTypes != listOf(
                        "net.minecraft.block.BlockState",
                        "net.minecraft.world.World",
                        "net.minecraft.util.math.BlockPos",
                        "net.minecraft.entity.player.PlayerEntity",
                        "net.minecraft.util.Hand",
                        "net.minecraft.util.hit.BlockHitResult",
                    )
                ) continue
                val td = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.block.AbstractBlock"))) continue
                val handName = method.parameters[4].nameAsString
                val body = method.body.orElse(null)
                val superOnUseCalls = body?.findAll(MethodCallExpr::class.java)
                    ?.filter { it.nameAsString == "onUse" && it.arguments.size == 6 && it.scope.map { s -> s is SuperExpr }.orElse(false) }
                    .orEmpty()
                val superHandArgs = superOnUseCalls.map { it.getArgument(4) }
                val hasNonSuperHandUsage = body?.findAll(NameExpr::class.java)
                    ?.any { ne -> ne.nameAsString == handName && superHandArgs.none { it === ne } } == true
                val beforeSig = "onUse(BlockState, World, BlockPos, PlayerEntity, Hand, BlockHitResult)"
                if (!hasNonSuperHandUsage) {
                    method.parameters.removeAt(4)
                    for (sc in superOnUseCalls) {
                        sc.arguments.removeAt(4)
                    }
                    mark(
                        "fabric.h1.block-on-use",
                        method.begin.map { it.line }.orElse(1),
                        "Remove unused Hand parameter from AbstractBlock.onUse override for 1.21.1",
                        beforeSig,
                        "onUse(BlockState, World, BlockPos, PlayerEntity, BlockHitResult)",
                    )
                } else if (body != null) {
                    // Collect ReturnStmts that belong directly to this method (not nested lambdas or anonymous/local types)
                    val directReturns = body.findAll(ReturnStmt::class.java).filter { ret ->
                        var cur = ret.parentNode.orElse(null)
                        var own = true
                        while (cur != null && cur !== method) {
                            if (cur is LambdaExpr || cur is MethodDeclaration || cur is TypeDeclaration<*>) {
                                own = false
                                break
                            }
                            cur = cur.parentNode.orElse(null)
                        }
                        own
                    }
                    if (directReturns.any { it.expression.isEmpty }) continue
                    val existingNames = buildSet {
                        method.parameters.forEach { add(it.nameAsString) }
                        body.findAll(NameExpr::class.java).forEach { add(it.nameAsString) }
                        body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).forEach { add(it.nameAsString) }
                    }
                    val stackParamName = if ("modporterStack" !in existingNames) "modporterStack" else "modporterUseStack"
                    method.setName("onUseWithItem")
                    method.setType(com.github.javaparser.StaticJavaParser.parseType("net.minecraft.util.ItemActionResult"))
                    method.parameters.add(0, Parameter(com.github.javaparser.StaticJavaParser.parseType("net.minecraft.item.ItemStack"), stackParamName))
                    for (ret in directReturns) {
                        val expr = ret.expression.orElse(null) ?: continue
                        val unwrapped = unwrapExpr(expr)
                        if (unwrapped is MethodCallExpr && unwrapped.nameAsString == "onUse" &&
                            unwrapped.arguments.size == 6 && unwrapped.scope.map { it is SuperExpr }.orElse(false)
                        ) {
                            unwrapped.setName("onUseWithItem")
                            unwrapped.arguments.add(0, NameExpr(stackParamName))
                        } else {
                            val converted = parseExpr(
                                "((java.util.function.Function<net.minecraft.util.ActionResult, net.minecraft.util.ItemActionResult>) modporterRes -> {" +
                                    " if (modporterRes == net.minecraft.util.ActionResult.SUCCESS) return net.minecraft.util.ItemActionResult.SUCCESS;" +
                                    " if (modporterRes == net.minecraft.util.ActionResult.CONSUME) return net.minecraft.util.ItemActionResult.CONSUME;" +
                                    " if (modporterRes == net.minecraft.util.ActionResult.CONSUME_PARTIAL) return net.minecraft.util.ItemActionResult.CONSUME_PARTIAL;" +
                                    " if (modporterRes == net.minecraft.util.ActionResult.FAIL) return net.minecraft.util.ItemActionResult.FAIL;" +
                                    " return net.minecraft.util.ItemActionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;" +
                                    " }).apply($expr)"
                            )
                            ret.setExpression(converted)
                        }
                    }
                    mark(
                        "fabric.h1.block-on-use",
                        method.begin.map { it.line }.orElse(1),
                        "Migrate hand-using AbstractBlock.onUse override to 1.21.1 onUseWithItem returning ItemActionResult",
                        beforeSig,
                        "onUseWithItem(ItemStack, BlockState, World, BlockPos, PlayerEntity, Hand, BlockHitResult)",
                    )
                }
            }

            // Rule: fabric.h1.fabric-item-settings
            // net.fabricmc.fabric.api.item.v1.FabricItemSettings -> net.minecraft.item.Item.Settings
            // Fails closed when removed Fabric-only methods (equipmentSlot, customDamage) are invoked on FabricItemSettings.
            run {
                val hasFabricItemSettings = cu.imports.any {
                    !it.isStatic && !it.isAsterisk && it.nameAsString == "net.fabricmc.fabric.api.item.v1.FabricItemSettings"
                } || cu.findAll(ClassOrInterfaceType::class.java).any {
                    resolver.resolveTypeFqn(it)?.replace('$', '.') == "net.fabricmc.fabric.api.item.v1.FabricItemSettings"
                }
                if (hasFabricItemSettings) {
                    val unsupportedCalls = cu.findAll(MethodCallExpr::class.java).filter { mc ->
                        if (mc.nameAsString != "equipmentSlot" && mc.nameAsString != "customDamage") return@filter false
                        val sc = mc.scope.orElse(null) ?: return@filter false
                        val fqn = resolver.resolveExprType(sc)?.replace('$', '.')
                        fqn == "net.fabricmc.fabric.api.item.v1.FabricItemSettings" ||
                            sc.toString().contains("FabricItemSettings")
                    }
                    if (unsupportedCalls.isNotEmpty()) {
                        for (bad in unsupportedCalls) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.fabric-item-settings",
                                    file,
                                    bad.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] FabricItemSettings.${bad.nameAsString}(...) has no direct 1.21.1 Item.Settings equivalent."
                                )
                            )
                        }
                    } else {
                        resolver.rewriteTypeReferences(
                            mapOf("net.fabricmc.fabric.api.item.v1.FabricItemSettings" to "net.minecraft.item.Item.Settings"),
                            emptySet(),
                        ) { fromFqn, toFqn, line ->
                            mark(
                                "fabric.h1.fabric-item-settings",
                                line,
                                "Replace removed FabricItemSettings with net.minecraft.item.Item.Settings",
                                fromFqn,
                                toFqn,
                            )
                        }
                        for (imp in cu.imports.toList()) {
                            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.item.v1.FabricItemSettings") {
                                val line = imp.begin.map { it.line }.orElse(1)
                                imp.remove()
                                mark(
                                    "fabric.h1.fabric-item-settings",
                                    line,
                                    "Remove obsolete FabricItemSettings import",
                                    "net.fabricmc.fabric.api.item.v1.FabricItemSettings",
                                    "(removed)",
                                )
                            }
                        }
                    }
                }
            }

            // Rule: fabric.h1.block-codec
            // Concrete subclasses of FallingBlock / HorizontalFacingBlock / BlockWithEntity / FacingBlock
            // with a 1-arg (Settings) constructor receive the required 1.21.1 getCodec() override.
            run {
                val codecBases = setOf(
                    "net.minecraft.block.FallingBlock",
                    "net.minecraft.block.HorizontalFacingBlock",
                    "net.minecraft.block.BlockWithEntity",
                    "net.minecraft.block.FacingBlock",
                )
                fun needsBlockCodec(td: ClassOrInterfaceDeclaration, visited: MutableSet<String> = mutableSetOf()): Boolean {
                    val tdCu = td.findCompilationUnit().orElse(cu)
                    val tdResolver = if (tdCu === cu) resolver else Fabric1201AstResolver(
                        cu = tdCu,
                        allTypes = allTypes,
                        typeSolver = sourceSolver,
                        symbolSolverActive = hasSymbolSolver,
                        bytecodeIndex = sdk.sourceIndex,
                    )
                    val fqn = tdResolver.typeDeclFqn(td)
                    if (!visited.add(fqn)) return false
                    if (td.methods.any { it.nameAsString == "getCodec" && it.parameters.isEmpty() }) return false
                    val ext = td.extendedTypes.firstOrNull() ?: return false
                    val parentFqn = tdResolver.resolveTypeFqn(ext)?.replace('$', '.') ?: return false
                    if (parentFqn in codecBases) return true
                    val parentTd = allTypes[parentFqn] as? ClassOrInterfaceDeclaration ?: return false
                    return parentTd.isAbstract && needsBlockCodec(parentTd, visited)
                }
                for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                    if (td.isInterface || td.isAbstract) continue
                    if (td.findAncestor(com.github.javaparser.ast.stmt.LocalClassDeclarationStmt::class.java).isPresent) continue
                    if (td.isNestedType && !td.isStatic) continue
                    if (!needsBlockCodec(td)) continue
                    val hasSingleSettingsCtor = td.constructors.any { ctor ->
                        if (ctor.parameters.size != 1) return@any false
                        val pt = ctor.parameters[0].type
                        val pFqn = resolver.resolveTypeFqn(pt)?.replace('$', '.')
                        pFqn == "net.minecraft.block.AbstractBlock.Settings" ||
                            pt.asString() == "Settings" ||
                            pt.asString() == "AbstractBlock.Settings"
                    }
                    if (!hasSingleSettingsCtor) continue
                    val simpleName = td.nameAsString
                    val codecField = com.github.javaparser.StaticJavaParser.parseBodyDeclaration(
                        "public static final com.mojang.serialization.MapCodec<$simpleName> MODPORTER_CODEC = createCodec($simpleName::new);"
                    )
                    val codecMethod = com.github.javaparser.StaticJavaParser.parseBodyDeclaration(
                        "@Override protected com.mojang.serialization.MapCodec<$simpleName> getCodec() { return MODPORTER_CODEC; }"
                    )
                    td.addMember(codecField)
                    td.addMember(codecMethod)
                    mark(
                        "fabric.h1.block-codec",
                        td.begin.map { it.line }.orElse(1),
                        "Generate required 1.21.1 getCodec() override for $simpleName",
                        "class $simpleName (no getCodec)",
                        "MODPORTER_CODEC + getCodec()",
                    )
                }
            }

            // Rule: fabric.h1.block-entity-nbt
            // BlockEntity.readNbt(NbtCompound) -> readNbt(NbtCompound, RegistryWrapper.WrapperLookup)
            // BlockEntity.writeNbt(NbtCompound) -> writeNbt(NbtCompound, RegistryWrapper.WrapperLookup)
            // BlockEntity.toInitialChunkDataNbt() -> toInitialChunkDataNbt(RegistryWrapper.WrapperLookup)
            // Also propagates RegistryWrapper.WrapperLookup into super calls, createNbt(), and Inventories.readNbt / writeNbt.
            for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
                val isReadWrite = (method.nameAsString == "readNbt" || method.nameAsString == "writeNbt") &&
                    method.parameters.size == 1 &&
                    resolver.resolveTypeFqn(method.parameters[0].type)?.replace('$', '.') == "net.minecraft.nbt.NbtCompound"
                val isInitialChunk = method.nameAsString == "toInitialChunkDataNbt" &&
                    method.parameters.isEmpty() &&
                    resolver.resolveTypeFqn(method.type)?.replace('$', '.') == "net.minecraft.nbt.NbtCompound"
                if (!isReadWrite && !isInitialChunk) continue
                val td = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.block.entity.BlockEntity"))) continue
                val existingNames = buildSet {
                    method.parameters.forEach { add(it.nameAsString) }
                    method.body.ifPresent { body ->
                        body.findAll(NameExpr::class.java).forEach { add(it.nameAsString) }
                        body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).forEach { add(it.nameAsString) }
                    }
                }
                val lookupName = if ("registryLookup" !in existingNames) "registryLookup" else "modporterRegistryLookup"
                val lookupType = if (resolver.isSimpleNameSafeAt(method, "RegistryWrapper", "net.minecraft.registry.RegistryWrapper", willImportTarget = true)) {
                    ensureImport(cu, "net.minecraft.registry.RegistryWrapper")
                    "RegistryWrapper.WrapperLookup"
                } else {
                    "net.minecraft.registry.RegistryWrapper.WrapperLookup"
                }
                val beforeSig = "${method.nameAsString}(${method.parameters.joinToString(", ")})"
                method.addParameter(lookupType, lookupName)
                method.body.ifPresent { body ->
                    for (call in body.findAll(MethodCallExpr::class.java).toList()) {
                        val sc = call.scope.orElse(null)
                        when {
                            sc is SuperExpr && (call.nameAsString == "readNbt" || call.nameAsString == "writeNbt") && call.arguments.size == 1 -> {
                                call.addArgument(NameExpr(lookupName))
                            }
                            sc is SuperExpr && call.nameAsString == "toInitialChunkDataNbt" && call.arguments.isEmpty() -> {
                                call.addArgument(NameExpr(lookupName))
                            }
                            (sc == null || sc is ThisExpr || sc is SuperExpr) && call.nameAsString == "createNbt" && call.arguments.isEmpty() -> {
                                call.addArgument(NameExpr(lookupName))
                            }
                            sc != null && resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == "net.minecraft.inventory.Inventories" &&
                                ((call.nameAsString == "readNbt" && call.arguments.size == 2) ||
                                    (call.nameAsString == "writeNbt" && (call.arguments.size == 2 || call.arguments.size == 3))) -> {
                                call.addArgument(NameExpr(lookupName))
                            }
                        }
                    }
                }
                val afterSig = "${method.nameAsString}(${method.parameters.joinToString(", ")})"
                mark(
                    "fabric.h1.block-entity-nbt",
                    method.begin.map { it.line }.orElse(1),
                    "Add RegistryWrapper.WrapperLookup parameter to BlockEntity.${method.nameAsString} and propagate to super/createNbt/Inventories calls",
                    beforeSig,
                    afterSig,
                )
            }

            // Rule: fabric.h1.model-render-color
            // Model.render / ModelPart.render(MatrixStack, VertexConsumer, int, int, float r, float g, float b, float a)
            //   -> render(MatrixStack, VertexConsumer, int, int, ColorHelper.Argb.fromFloats(a, r, g, b))
            run {
                val modelOwners = setOf("net.minecraft.client.model.Model", "net.minecraft.client.model.ModelPart")
                val targetHasFromFloats = sdk.targetIndex?.hasMethod("net.minecraft.util.math.ColorHelper\$Argb", "fromFloats", "(FFFF)I") != false
                if (targetHasFromFloats) {
                    for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                        if (mc.nameAsString != "render" || mc.arguments.size != 8) continue
                        val scope = mc.scope.orElse(null)
                        val ownerFqn = if (scope != null) {
                            resolver.resolveExprType(scope)
                        } else {
                            val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                            resolver.resolveMixinTargets(td).firstOrNull() ?: resolver.typeDeclFqn(td)
                        } ?: continue
                        if (!resolver.isSubtypeOrEqual(ownerFqn, modelOwners)) continue
                        val rExpr = mc.getArgument(4)
                        val gExpr = mc.getArgument(5)
                        val bExpr = mc.getArgument(6)
                        val aExpr = mc.getArgument(7)
                        val before = mc.toString()
                        val packed = parseExpr("net.minecraft.util.math.ColorHelper.Argb.fromFloats($aExpr, $rExpr, $gExpr, $bExpr)")
                        mc.arguments.removeAt(7)
                        mc.arguments.removeAt(6)
                        mc.arguments.removeAt(5)
                        mc.arguments[4] = packed
                        mark(
                            "fabric.h1.model-render-color",
                            mc.begin.map { it.line }.orElse(1),
                            "Pack 4-float RGBA args in Model/ModelPart.render to ARGB int via ColorHelper.Argb.fromFloats",
                            before,
                            mc.toString(),
                        )
                    }
                }
            }

            // Rule: fabric.h1.sheep-rgb-color
            // 1.20.1 SheepEntity.getRgbColor(DyeColor) returned float[3]; 1.21.1 returns packed ARGB int.
            // Unpack single-eval packed int back into float[3] {r, g, b} in [0..1].
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "getRgbColor" || mc.arguments.size != 1) continue
                val sc = mc.scope.orElse(null) ?: continue
                if (resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') != "net.minecraft.entity.passive.SheepEntity") continue
                val before = mc.toString()
                val arg0 = mc.getArgument(0)
                val replacement = parseExpr(
                    "((java.util.function.IntFunction<float[]>) modporterRgb -> new float[]{" +
                        "net.minecraft.util.math.ColorHelper.Argb.getRed(modporterRgb) / 255.0F, " +
                        "net.minecraft.util.math.ColorHelper.Argb.getGreen(modporterRgb) / 255.0F, " +
                        "net.minecraft.util.math.ColorHelper.Argb.getBlue(modporterRgb) / 255.0F" +
                        "}).apply(net.minecraft.entity.passive.SheepEntity.getRgbColor($arg0))"
                )
                mc.replace(replacement)
                mark(
                    "fabric.h1.sheep-rgb-color",
                    mc.begin.map { it.line }.orElse(1),
                    "Unpack 1.21.1 SheepEntity.getRgbColor(DyeColor) ARGB int into float[3] RGB",
                    before,
                    replacement.toString(),
                )
            }

            // Rule: fabric.h1.item-stack-components
            // ItemStack.hasCustomName() -> stack.contains(DataComponentTypes.CUSTOM_NAME)
            // ItemStack.canCombine(a, b) -> ItemStack.areItemsAndComponentsEqual(a, b)
            // LockableContainerBlockEntity.setCustomName(text) -> lossless ComponentChanges readComponents update
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val sc = mc.scope.orElse(null)
                when {
                    mc.nameAsString == "hasCustomName" && mc.arguments.isEmpty() && sc != null -> {
                        val recvFqn = resolver.resolveExprType(sc)?.replace('$', '.')
                        if (recvFqn != "net.minecraft.item.ItemStack") continue
                        val before = mc.toString()
                        mc.setName("contains")
                        mc.addArgument(parseExpr("net.minecraft.component.DataComponentTypes.CUSTOM_NAME"))
                        mark(
                            "fabric.h1.item-stack-components",
                            mc.begin.map { it.line }.orElse(1),
                            "Migrate ItemStack.hasCustomName() to contains(DataComponentTypes.CUSTOM_NAME)",
                            before,
                            mc.toString(),
                        )
                    }
                    mc.nameAsString == "canCombine" && mc.arguments.size == 2 && sc != null -> {
                        if (resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') != "net.minecraft.item.ItemStack") continue
                        val before = mc.toString()
                        mc.setName("areItemsAndComponentsEqual")
                        mark(
                            "fabric.h1.item-stack-components",
                            mc.begin.map { it.line }.orElse(1),
                            "Migrate ItemStack.canCombine(a, b) to ItemStack.areItemsAndComponentsEqual(a, b)",
                            before,
                            mc.toString(),
                        )
                    }
                    mc.nameAsString == "setCustomName" && mc.arguments.size == 1 -> {
                        val recvFqn = if (sc != null) {
                            resolver.resolveExprType(sc)?.replace('$', '.')
                        } else {
                            val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                            resolver.typeDeclFqn(td)
                        } ?: continue
                        if (!resolver.isSubtypeOrEqual(recvFqn, setOf("net.minecraft.block.entity.LockableContainerBlockEntity"))) continue
                        val beExpr = sc?.toString() ?: "this"
                        val textExpr = mc.getArgument(0).toString()
                        val before = mc.toString()
                        val replacement = parseExpr(
                            "((java.util.function.BiConsumer<net.minecraft.block.entity.LockableContainerBlockEntity, net.minecraft.text.Text>) (modporterBe, modporterName) -> {" +
                                " net.minecraft.component.ComponentChanges.Builder modporterChanges = net.minecraft.component.ComponentChanges.builder();" +
                                " for (net.minecraft.component.Component<?> modporterComp : modporterBe.getComponents()) { modporterChanges.add(modporterComp); }" +
                                " if (modporterName != null) { modporterChanges.add(net.minecraft.component.DataComponentTypes.CUSTOM_NAME, modporterName); }" +
                                " else { modporterChanges.remove(net.minecraft.component.DataComponentTypes.CUSTOM_NAME); }" +
                                " modporterBe.readComponents(modporterBe.createComponentMap(), modporterChanges.build());" +
                                " }).accept($beExpr, $textExpr)"
                        )
                        mc.replace(replacement)
                        mark(
                            "fabric.h1.item-stack-components",
                            mc.begin.map { it.line }.orElse(1),
                            "Migrate LockableContainerBlockEntity.setCustomName(Text) to lossless DataComponentTypes.CUSTOM_NAME readComponents update",
                            before,
                            "readComponents(createComponentMap(), CUSTOM_NAME)",
                        )
                    }
                }
            }

            // Rule: fabric.h1.entity-data-tracker
            // Entity.initDataTracker() -> initDataTracker(DataTracker.Builder builder)
            // super.initDataTracker() -> super.initDataTracker(builder)
            // (this.)?dataTracker.startTracking(k, v) -> builder.add(k, v)
            for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
                if (method.nameAsString != "initDataTracker" || method.parameters.isNotEmpty()) continue
                val td = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.entity.Entity"))) continue
                val existingNames = buildSet {
                    method.body.ifPresent { body ->
                        body.findAll(NameExpr::class.java).forEach { add(it.nameAsString) }
                        body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).forEach { add(it.nameAsString) }
                    }
                }
                val builderName = if ("builder" !in existingNames) "builder" else "modporterBuilder"
                method.addParameter(
                    com.github.javaparser.StaticJavaParser.parseType("net.minecraft.entity.data.DataTracker.Builder"),
                    builderName,
                )
                method.body.ifPresent { body ->
                    for (call in body.findAll(MethodCallExpr::class.java).toList()) {
                        val sc = call.scope.orElse(null)
                        when {
                            sc is SuperExpr && call.nameAsString == "initDataTracker" && call.arguments.isEmpty() -> {
                                call.addArgument(NameExpr(builderName))
                            }
                            call.nameAsString == "startTracking" && call.arguments.size == 2 && sc != null -> {
                                val isDataTracker = (sc is NameExpr && sc.nameAsString == "dataTracker") ||
                                    (sc is FieldAccessExpr && sc.scope is ThisExpr && sc.nameAsString == "dataTracker") ||
                                    resolver.resolveExprType(sc)?.replace('$', '.') == "net.minecraft.entity.data.DataTracker"
                                if (isDataTracker) {
                                    call.setScope(NameExpr(builderName))
                                    call.setName("add")
                                }
                            }
                        }
                    }
                }
                mark(
                    "fabric.h1.entity-data-tracker",
                    method.begin.map { it.line }.orElse(1),
                    "Migrate Entity.initDataTracker() to 1.21.1 initDataTracker(DataTracker.Builder)",
                    "initDataTracker()",
                    "initDataTracker(DataTracker.Builder $builderName)",
                )
            }

            // Rule: fabric.h1.item-tooltip
            // Item.appendTooltip(ItemStack, World, List<Text>, TooltipContext|TooltipType)
            //   -> Item.appendTooltip(ItemStack, Item.TooltipContext, List<Text>, TooltipType) when World is unused (or only passed to super.appendTooltip);
            //      explicit [NON_LOSSLESS_FEATURE] refusal if World IS used inside the body.
            // Block.appendTooltip(ItemStack, BlockView, List<Text>, TooltipContext|TooltipType) -> same check for BlockView.
            // ItemTooltipCallback.getTooltip(ItemStack, TooltipContext|TooltipType, List<Text>) -> insert Item.TooltipContext at param 1.
            for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
                val td = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                val tdFqn = resolver.typeDeclFqn(td)
                if (method.nameAsString == "appendTooltip" && method.parameters.size == 4) {
                    val p0 = resolver.resolveTypeFqn(method.parameters[0].type)?.replace('$', '.')
                    val p1 = resolver.resolveTypeFqn(method.parameters[1].type)?.replace('$', '.')
                    val p3 = resolver.resolveTypeFqn(method.parameters[3].type)?.replace('$', '.')
                    val isItem = p0 == "net.minecraft.item.ItemStack" &&
                        p1 == "net.minecraft.world.World" &&
                        p3 in setOf("net.minecraft.client.item.TooltipContext", "net.minecraft.item.tooltip.TooltipType") &&
                        resolver.isSubtypeOrEqual(tdFqn, setOf("net.minecraft.item.Item"))
                    val isBlock = p0 == "net.minecraft.item.ItemStack" &&
                        p1 == "net.minecraft.world.BlockView" &&
                        p3 in setOf("net.minecraft.client.item.TooltipContext", "net.minecraft.item.tooltip.TooltipType") &&
                        resolver.isSubtypeOrEqual(tdFqn, setOf("net.minecraft.block.AbstractBlock"))
                    if (!isItem && !isBlock) continue
                    val worldParamName = method.parameters[1].nameAsString
                    val body = method.body.orElse(null)
                    val superCalls = body?.findAll(MethodCallExpr::class.java)
                        ?.filter { it.nameAsString == "appendTooltip" && it.arguments.size == 4 && it.scope.map { s -> s is SuperExpr }.orElse(false) }
                        .orEmpty()
                    val superWorldArgs = superCalls.map { it.getArgument(1) }
                    val hasNonSuperUsage = body?.findAll(NameExpr::class.java)
                        ?.any { ne -> ne.nameAsString == worldParamName && superWorldArgs.none { it === ne } } == true
                    if (hasNonSuperUsage) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.item-tooltip",
                                file,
                                method.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] appendTooltip uses 1.20.1 World/BlockView parameter '$worldParamName' beyond super.appendTooltip; 1.21.1 Item.TooltipContext does not expose World."
                            )
                        )
                        continue
                    }
                    method.parameters[1].setType(com.github.javaparser.StaticJavaParser.parseType("net.minecraft.item.Item.TooltipContext"))
                    mark(
                        "fabric.h1.item-tooltip",
                        method.begin.map { it.line }.orElse(1),
                        "Migrate appendTooltip param 1 from World/BlockView to 1.21.1 Item.TooltipContext",
                        "appendTooltip(ItemStack, ${if (isItem) "World" else "BlockView"}, List, TooltipContext)",
                        "appendTooltip(ItemStack, Item.TooltipContext, List, TooltipType)",
                    )
                } else if (method.nameAsString == "getTooltip" && method.parameters.size == 3) {
                    val p0 = resolver.resolveTypeFqn(method.parameters[0].type)?.replace('$', '.')
                    val p1 = resolver.resolveTypeFqn(method.parameters[1].type)?.replace('$', '.')
                    if (p0 != "net.minecraft.item.ItemStack") continue
                    if (p1 !in setOf("net.minecraft.client.item.TooltipContext", "net.minecraft.item.tooltip.TooltipType")) continue
                    if (!resolver.isSubtypeOrEqual(tdFqn, setOf("net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback"))) continue
                    method.parameters.add(
                        1,
                        Parameter(
                            com.github.javaparser.StaticJavaParser.parseType("net.minecraft.item.Item.TooltipContext"),
                            "modporterTooltipContext",
                        ),
                    )
                    mark(
                        "fabric.h1.item-tooltip",
                        method.begin.map { it.line }.orElse(1),
                        "Insert Item.TooltipContext parameter into ItemTooltipCallback.getTooltip for 1.21.1",
                        "getTooltip(ItemStack, TooltipContext, List)",
                        "getTooltip(ItemStack, Item.TooltipContext, TooltipType, List)",
                    )
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "register" || mc.arguments.size != 1) continue
                val sc = mc.scope.orElse(null) as? FieldAccessExpr ?: continue
                if (sc.nameAsString != "EVENT") continue
                if (resolver.resolveStaticTypeExpr(sc.scope)?.replace('$', '.') != "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback") continue
                val lambda = unwrapExpr(mc.getArgument(0)) as? LambdaExpr ?: continue
                if (lambda.parameters.size != 3) continue
                val newParam = if (lambda.parameters.any { !it.type.isUnknownType }) {
                    Parameter(com.github.javaparser.StaticJavaParser.parseType("net.minecraft.item.Item.TooltipContext"), "modporterTooltipContext")
                } else {
                    Parameter(com.github.javaparser.ast.type.UnknownType(), "modporterTooltipContext")
                }
                lambda.parameters.add(1, newParam)
                mark(
                    "fabric.h1.item-tooltip",
                    mc.begin.map { it.line }.orElse(1),
                    "Insert Item.TooltipContext parameter into 3-arg ItemTooltipCallback.EVENT.register lambda",
                    "(stack, type, lines) -> ...",
                    "(stack, modporterTooltipContext, type, lines) -> ...",
                )
            }

            // Rule: fabric.h1.living-entity-renderer-setup-transforms
            // LivingEntityRenderer.setupTransforms(T, MatrixStack, float, float, float) -> add 6th param float scale
            for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
                if (method.nameAsString != "setupTransforms" || method.parameters.size != 5) continue
                val p1 = resolver.resolveTypeFqn(method.parameters[1].type)?.replace('$', '.')
                if (p1 != "net.minecraft.client.util.math.MatrixStack") continue
                if (method.parameters[2].type.asString() != "float" ||
                    method.parameters[3].type.asString() != "float" ||
                    method.parameters[4].type.asString() != "float"
                ) continue
                val td = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.client.render.entity.LivingEntityRenderer"))) continue
                method.addParameter("float", "modporterScale")
                method.body.ifPresent { body ->
                    for (call in body.findAll(MethodCallExpr::class.java).toList()) {
                        if (call.nameAsString == "setupTransforms" && call.arguments.size == 5 &&
                            call.scope.map { it is SuperExpr }.orElse(false)
                        ) {
                            call.addArgument(NameExpr("modporterScale"))
                        }
                    }
                }
                mark(
                    "fabric.h1.living-entity-renderer-setup-transforms",
                    method.begin.map { it.line }.orElse(1),
                    "Add 1.21.1 float scale parameter to LivingEntityRenderer.setupTransforms override",
                    "setupTransforms(T, MatrixStack, float, float, float)",
                    "setupTransforms(T, MatrixStack, float, float, float, float)",
                )
            }

            // Rule: fabric.h1.block-pick-stack
            // Block.getPickStack(BlockView, BlockPos, BlockState) -> getPickStack(WorldView, BlockPos, BlockState)
            for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
                if (method.nameAsString != "getPickStack" || method.parameters.size != 3) continue
                val p0 = resolver.resolveTypeFqn(method.parameters[0].type)?.replace('$', '.')
                val p1 = resolver.resolveTypeFqn(method.parameters[1].type)?.replace('$', '.')
                val p2 = resolver.resolveTypeFqn(method.parameters[2].type)?.replace('$', '.')
                if (p0 != "net.minecraft.world.BlockView" ||
                    p1 != "net.minecraft.util.math.BlockPos" ||
                    p2 != "net.minecraft.block.BlockState"
                ) continue
                val td = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.block.AbstractBlock"))) continue
                val wvType = if (resolver.isSimpleNameSafeAt(method, "WorldView", "net.minecraft.world.WorldView", willImportTarget = true)) {
                    ensureImport(cu, "net.minecraft.world.WorldView")
                    "WorldView"
                } else {
                    "net.minecraft.world.WorldView"
                }
                method.parameters[0].setType(com.github.javaparser.StaticJavaParser.parseType(wvType))
                mark(
                    "fabric.h1.block-pick-stack",
                    method.begin.map { it.line }.orElse(1),
                    "Widen Block.getPickStack param 0 from BlockView to WorldView for 1.21.1",
                    "getPickStack(BlockView, BlockPos, BlockState)",
                    "getPickStack(WorldView, BlockPos, BlockState)",
                )
            }

            // Rule: fabric.h1.entity-type-create
            // 7-arg EntityType.create(ServerWorld, null, Consumer, BlockPos, SpawnReason, boolean, boolean) -> 6-arg removing null NbtCompound;
            // refuses non-null NbtCompound explicitly.
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "create" || mc.arguments.size != 7) continue
                val sc = mc.scope.orElse(null) ?: continue
                val ownerFqn = resolver.resolveExprType(sc)?.replace('$', '.') ?: continue
                if (ownerFqn != "net.minecraft.entity.EntityType") continue
                val arg1 = unwrapExpr(mc.getArgument(1))
                if (arg1 !is NullLiteralExpr) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.entity-type-create",
                            file,
                            mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] 7-arg EntityType.create with non-null NbtCompound argument '$arg1' cannot be migrated losslessly to 1.21.1."
                        )
                    )
                    continue
                }
                val before = mc.toString()
                mc.arguments.removeAt(1)
                mark(
                    "fabric.h1.entity-type-create",
                    mc.begin.map { it.line }.orElse(1),
                    "Remove null NbtCompound argument from 7-arg EntityType.create for 1.21.1",
                    before,
                    mc.toString(),
                )
            }

            // Rule: fabric.h1.item-stack-nbt
            // Inside Entity subclasses (this.getRegistryManager()) or methods with a RegistryWrapper.WrapperLookup param:
            //   stack.writeNbt(nbt) -> single-eval BiFunction encoding via stack.encode(lookup, nbt) + nbt.copyFrom(...)
            //   ItemStack.fromNbt(nbt) -> ItemStack.fromNbtOrEmpty(lookup, nbt)
            run {
                fun resolveLookupInScope(anchor: com.github.javaparser.ast.Node): String? {
                    val md = anchor.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (md != null) {
                        for (p in md.parameters) {
                            if (resolver.resolveTypeFqn(p.type)?.replace('$', '.') == "net.minecraft.registry.RegistryWrapper.WrapperLookup") {
                                return p.nameAsString
                            }
                        }
                        if (md.isStatic) return null
                    }
                    val td = anchor.findAncestor(TypeDeclaration::class.java).orElse(null) ?: return null
                    if (resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.entity.Entity"))) {
                        return "this.getRegistryManager()"
                    }
                    return null
                }
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) ?: continue
                    when {
                        mc.nameAsString == "writeNbt" && mc.arguments.size == 1 -> {
                            if (resolver.resolveExprType(sc)?.replace('$', '.') != "net.minecraft.item.ItemStack") continue
                            val lookupExpr = resolveLookupInScope(mc) ?: continue
                            val before = mc.toString()
                            val nbtArg = mc.getArgument(0)
                            val replacement = parseExpr(
                                "((java.util.function.BiFunction<net.minecraft.item.ItemStack, net.minecraft.nbt.NbtCompound, net.minecraft.nbt.NbtCompound>) (modporterStack, modporterOut) -> {" +
                                    " if (!modporterStack.isEmpty()) {" +
                                    " net.minecraft.nbt.NbtElement modporterEncoded = modporterStack.encode($lookupExpr, modporterOut);" +
                                    " if (modporterEncoded instanceof net.minecraft.nbt.NbtCompound modporterComp) { modporterOut.copyFrom(modporterComp); }" +
                                    " }" +
                                    " return modporterOut;" +
                                    " }).apply($sc, $nbtArg)"
                            )
                            mc.replace(replacement)
                            mark(
                                "fabric.h1.item-stack-nbt",
                                mc.begin.map { it.line }.orElse(1),
                                "Migrate ItemStack.writeNbt(NbtCompound) to 1.21.1 ItemStack.encode($lookupExpr, nbt) with in-place copyFrom",
                                before,
                                "ItemStack.encode($lookupExpr, nbt)",
                            )
                        }
                        mc.nameAsString == "fromNbt" && mc.arguments.size == 1 -> {
                            if (resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') != "net.minecraft.item.ItemStack") continue
                            val lookupExpr = resolveLookupInScope(mc) ?: continue
                            val before = mc.toString()
                            val nbtArg = mc.getArgument(0)
                            val replacement = parseExpr("net.minecraft.item.ItemStack.fromNbtOrEmpty($lookupExpr, $nbtArg)")
                            mc.replace(replacement)
                            mark(
                                "fabric.h1.item-stack-nbt",
                                mc.begin.map { it.line }.orElse(1),
                                "Migrate ItemStack.fromNbt(NbtCompound) to 1.21.1 ItemStack.fromNbtOrEmpty($lookupExpr, nbt)",
                                before,
                                replacement.toString(),
                            )
                        }
                    }
                }
            }

            // Rule: fabric.h1.living-entity-drop
            // Inside LivingEntity subclasses, 1-arg drop(DamageSource) statement -> guarded drop(ServerWorld, DamageSource)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "drop" || mc.arguments.size != 1) continue
                val stmt = mc.parentNode.orElse(null) as? ExpressionStmt ?: continue
                val sc = mc.scope.orElse(null)
                if (sc != null && sc !is ThisExpr && sc !is SuperExpr) continue
                val md = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
                if (md != null && md.isStatic) continue
                val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.entity.LivingEntity"))) continue
                val arg0Type = resolver.resolveExprType(mc.getArgument(0))?.replace('$', '.')
                if (arg0Type != "net.minecraft.entity.damage.DamageSource") continue
                val prefix = if (sc is SuperExpr) "super" else "this"
                val before = stmt.toString().trim()
                val guarded = parser.parseStatement(
                    "if (this.getWorld() instanceof net.minecraft.server.world.ServerWorld modporterSw) { $prefix.drop(modporterSw, ${mc.getArgument(0)}); }"
                ).result.orElseThrow { IllegalStateException("Failed to parse guarded drop statement") }
                stmt.replace(guarded)
                mark(
                    "fabric.h1.living-entity-drop",
                    mc.begin.map { it.line }.orElse(1),
                    "Migrate LivingEntity.drop(DamageSource) to guarded ServerWorld 1.21.1 drop(ServerWorld, DamageSource)",
                    before,
                    guarded.toString().trim(),
                )
            }

            // Rule: fabric.h1.mob-initialize-mixin
            // Update MobEntity.initialize @Inject descriptors and handler/override signatures removing unused 5th NbtCompound param.
            if (mobInitTargets.isNotEmpty()) {
                val safeTargets = mobInitTargets.filter { !it.unsafe }
                val oldDesc = "initialize(Lnet/minecraft/world/ServerWorldAccess;Lnet/minecraft/world/LocalDifficulty;Lnet/minecraft/entity/SpawnReason;Lnet/minecraft/entity/EntityData;Lnet/minecraft/nbt/NbtCompound;)Lnet/minecraft/entity/EntityData;"
                val newDesc = "initialize(Lnet/minecraft/world/ServerWorldAccess;Lnet/minecraft/world/LocalDifficulty;Lnet/minecraft/entity/SpawnReason;Lnet/minecraft/entity/EntityData;)Lnet/minecraft/entity/EntityData;"
                val mobInitParamFqns = listOf(
                    "net.minecraft.world.ServerWorldAccess",
                    "net.minecraft.world.LocalDifficulty",
                    "net.minecraft.entity.SpawnReason",
                    "net.minecraft.entity.EntityData",
                    "net.minecraft.nbt.NbtCompound",
                    "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable",
                )
                for (td in cu.findAll(TypeDeclaration::class.java).toList()) {
                    val tdFqn = resolver.typeDeclFqn(td)
                    for (tgt in safeTargets) {
                        if (tdFqn != tgt.baseMixinFqn && !resolver.isSubtypeOrEqual(tdFqn, setOf(tgt.baseMixinFqn))) continue
                        for (method in td.methods) {
                            if (method.nameAsString != tgt.handlerName || method.parameters.size != 6) continue
                            if (method.parameters.map { resolver.resolveTypeFqn(it.type)?.replace('$', '.') } != mobInitParamFqns) continue
                            for (ann in method.annotations) {
                                if (ann.nameAsString != "Inject" && ann.nameAsString != "org.spongepowered.asm.mixin.injection.Inject") continue
                                for (sl in ann.findAll(StringLiteralExpr::class.java)) {
                                    if (sl.value.contains(oldDesc)) {
                                        sl.setValue(sl.value.replace(oldDesc, newDesc))
                                    }
                                }
                            }
                            method.parameters.removeAt(4)
                            method.body.ifPresent { body ->
                                for (sc in body.findAll(MethodCallExpr::class.java)) {
                                    if (sc.nameAsString == tgt.handlerName && sc.arguments.size == 6 &&
                                        sc.scope.map { it is SuperExpr }.orElse(false)
                                    ) {
                                        sc.arguments.removeAt(4)
                                    }
                                }
                            }
                            mark(
                                "fabric.h1.mob-initialize-mixin",
                                method.begin.map { it.line }.orElse(1),
                                "Remove 1.20.1 NbtCompound parameter from MobEntity.initialize @Inject handler/override",
                                "${tgt.handlerName}(..., NbtCompound, CallbackInfoReturnable)",
                                "${tgt.handlerName}(..., CallbackInfoReturnable)",
                            )
                        }
                    }
                }
            }

            // Rule: fabric.h1.potion-contents
            // Migrates deleted 1.20.1 PotionUtil calls to 1.21.1 PotionContentsComponent + DataComponentTypes.POTION_CONTENTS.
            // Explicitly refuses @Mixin(PotionUtil.class), unprovable argument types, or unsupported PotionUtil methods.
            run {
                val hasPotionUtil = cu.imports.any {
                    !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.potion.PotionUtil"
                } || cu.findAll(NameExpr::class.java).any {
                    resolver.resolveStaticTypeExpr(it)?.replace('$', '.') == "net.minecraft.potion.PotionUtil"
                } || cu.findAll(ClassOrInterfaceType::class.java).any {
                    resolver.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.potion.PotionUtil"
                }
                if (hasPotionUtil) {
                    var potionRefused = false
                    for (td in cu.findAll(TypeDeclaration::class.java)) {
                        if ("net.minecraft.potion.PotionUtil" in resolver.resolveMixinTargets(td)) {
                            potionRefused = true
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.potion-contents",
                                    file,
                                    td.begin.map { it.line }.orElse(1),
                                    "[MISSING_TARGET_SDK] @Mixin(PotionUtil.class) targets removed 1.20.1 class net.minecraft.potion.PotionUtil; replaced by PotionContentsComponent in 1.21.1."
                                )
                            )
                        }
                    }
                    fun isPotionsConst(expr: Expression): Boolean {
                        val u = unwrapExpr(expr)
                        return u is FieldAccessExpr &&
                            resolver.resolveStaticTypeExpr(u.scope)?.replace('$', '.') == "net.minecraft.potion.Potions"
                    }
                    fun isPotionUtilCall(expr: Expression, methodName: String, argCount: Int): MethodCallExpr? {
                        val u = unwrapExpr(expr) as? MethodCallExpr ?: return null
                        if (u.nameAsString != methodName || u.arguments.size != argCount) return null
                        val sc = u.scope.orElse(null) ?: return null
                        if (resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') != "net.minecraft.potion.PotionUtil") return null
                        return u
                    }
                    // 1. Direct equality/inequality: PotionUtil.getPotion(stack) == Potions.WATER -> matches(Potions.WATER)
                    for (bin in cu.findAll(BinaryExpr::class.java).toList()) {
                        if (bin.operator != BinaryExpr.Operator.EQUALS && bin.operator != BinaryExpr.Operator.NOT_EQUALS) continue
                        val leftGet = isPotionUtilCall(bin.left, "getPotion", 1)
                        val rightGet = isPotionUtilCall(bin.right, "getPotion", 1)
                        val pair = when {
                            leftGet != null && isPotionsConst(bin.right) -> leftGet to bin.right
                            rightGet != null && isPotionsConst(bin.left) -> rightGet to bin.left
                            else -> null
                        } ?: continue
                        val (getCall, potionConst) = pair
                        val stackArg = getCall.getArgument(0)
                        val stackType = resolver.resolveExprType(stackArg)?.replace('$', '.')
                        if (stackType != null && stackType != "net.minecraft.item.ItemStack") continue
                        val before = bin.toString()
                        val matchesExpr = "($stackArg).getOrDefault(net.minecraft.component.DataComponentTypes.POTION_CONTENTS, net.minecraft.component.type.PotionContentsComponent.DEFAULT).matches($potionConst)"
                        val repl = parseExpr(if (bin.operator == BinaryExpr.Operator.NOT_EQUALS) "!($matchesExpr)" else matchesExpr)
                        bin.replace(repl)
                        mark(
                            "fabric.h1.potion-contents",
                            bin.begin.map { it.line }.orElse(1),
                            "Migrate PotionUtil.getPotion(stack) comparison against Potions constant to PotionContentsComponent.matches",
                            before,
                            repl.toString(),
                        )
                    }
                    // 2. Remaining PotionUtil.* calls bottom-up (innermost first so nested getPotion(setPotion(...)) resolves cleanly)
                    val rewrittenItemStackExprs = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Expression, Boolean>())
                    val potionCalls = cu.findAll(MethodCallExpr::class.java).filter { mc ->
                        val sc = mc.scope.orElse(null) ?: return@filter false
                        resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == "net.minecraft.potion.PotionUtil"
                    }.sortedByDescending { node ->
                        var depth = 0
                        var p = node.parentNode.orElse(null)
                        while (p != null) { depth++; p = p.parentNode.orElse(null) }
                        depth
                    }
                    for (mc in potionCalls) {
                        val before = mc.toString()
                        val line = mc.begin.map { it.line }.orElse(1)
                        when {
                            mc.nameAsString == "setPotion" && mc.arguments.size == 2 -> {
                                val stackArg = mc.getArgument(0)
                                val potionArg = mc.getArgument(1)
                                val potionArgType = resolver.resolveExprType(potionArg)?.replace('$', '.')
                                val repl = when {
                                    isPotionsConst(potionArg) || potionArgType?.contains("RegistryEntry") == true -> {
                                        parseExpr(
                                            "((java.util.function.BiFunction<net.minecraft.item.ItemStack, net.minecraft.registry.entry.RegistryEntry<net.minecraft.potion.Potion>, net.minecraft.item.ItemStack>) (modporterStack, modporterPotion) -> {" +
                                                " modporterStack.set(net.minecraft.component.DataComponentTypes.POTION_CONTENTS, new net.minecraft.component.type.PotionContentsComponent(modporterPotion));" +
                                                " return modporterStack;" +
                                                " }).apply($stackArg, $potionArg)"
                                        )
                                    }
                                    potionArgType == "net.minecraft.potion.Potion" -> {
                                        parseExpr(
                                            "((java.util.function.BiFunction<net.minecraft.item.ItemStack, net.minecraft.potion.Potion, net.minecraft.item.ItemStack>) (modporterStack, modporterPotion) -> {" +
                                                " modporterStack.set(net.minecraft.component.DataComponentTypes.POTION_CONTENTS, new net.minecraft.component.type.PotionContentsComponent(net.minecraft.registry.Registries.POTION.getEntry(modporterPotion)));" +
                                                " return modporterStack;" +
                                                " }).apply($stackArg, $potionArg)"
                                        )
                                    }
                                    else -> {
                                        potionRefused = true
                                        refusals.add(
                                            RuleRefusal(
                                                "fabric.h1.potion-contents",
                                                file,
                                                line,
                                                "[AMBIGUOUS_TARGET] PotionUtil.setPotion argument '$potionArg' has unprovable type (${potionArgType ?: "unknown"}); cannot safely distinguish Potion vs RegistryEntry<Potion>."
                                            )
                                        )
                                        null
                                    }
                                }
                                if (repl != null) {
                                    mc.replace(repl)
                                    rewrittenItemStackExprs.add(repl)
                                    mark(
                                        "fabric.h1.potion-contents",
                                        line,
                                        "Migrate PotionUtil.setPotion to DataComponentTypes.POTION_CONTENTS",
                                        before,
                                        "PotionContentsComponent.set",
                                    )
                                }
                            }
                            mc.nameAsString == "getPotion" && mc.arguments.size == 1 -> {
                                val arg0 = mc.getArgument(0)
                                val arg0Type = if (arg0 in rewrittenItemStackExprs) "net.minecraft.item.ItemStack" else resolver.resolveExprType(arg0)?.replace('$', '.')
                                if (arg0Type == "net.minecraft.item.ItemStack") {
                                    val repl = parseExpr(
                                        "($arg0).getOrDefault(net.minecraft.component.DataComponentTypes.POTION_CONTENTS, net.minecraft.component.type.PotionContentsComponent.DEFAULT).potion().map(net.minecraft.registry.entry.RegistryEntry::value).orElse(null)"
                                    )
                                    mc.replace(repl)
                                    mark(
                                        "fabric.h1.potion-contents",
                                        line,
                                        "Migrate PotionUtil.getPotion(ItemStack) to PotionContentsComponent.potion()",
                                        before,
                                        repl.toString(),
                                    )
                                } else {
                                    potionRefused = true
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.h1.potion-contents",
                                            file,
                                            line,
                                            "[NON_LOSSLESS_FEATURE] PotionUtil.getPotion with non-ItemStack argument (${arg0Type ?: "unknown"}) has no direct 1.21.1 PotionContentsComponent equivalent."
                                        )
                                    )
                                }
                            }
                            mc.nameAsString == "getColor" && mc.arguments.size == 1 -> {
                                val arg0 = mc.getArgument(0)
                                val arg0Type = if (arg0 in rewrittenItemStackExprs) "net.minecraft.item.ItemStack" else resolver.resolveExprType(arg0)?.replace('$', '.')
                                if (arg0Type == "net.minecraft.item.ItemStack") {
                                    val repl = parseExpr(
                                        "($arg0).getOrDefault(net.minecraft.component.DataComponentTypes.POTION_CONTENTS, net.minecraft.component.type.PotionContentsComponent.DEFAULT).getColor()"
                                    )
                                    mc.replace(repl)
                                    mark(
                                        "fabric.h1.potion-contents",
                                        line,
                                        "Migrate PotionUtil.getColor(ItemStack) to PotionContentsComponent.getColor()",
                                        before,
                                        repl.toString(),
                                    )
                                } else {
                                    potionRefused = true
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.h1.potion-contents",
                                            file,
                                            line,
                                            "[NON_LOSSLESS_FEATURE] PotionUtil.getColor(${arg0Type ?: "unknown"}) is not a proven ItemStack overload."
                                        )
                                    )
                                }
                            }
                            mc.nameAsString == "getPotionEffects" && mc.arguments.size == 1 -> {
                                val arg0 = mc.getArgument(0)
                                val arg0Type = if (arg0 in rewrittenItemStackExprs) "net.minecraft.item.ItemStack" else resolver.resolveExprType(arg0)?.replace('$', '.')
                                if (arg0Type == "net.minecraft.item.ItemStack") {
                                    val repl = parseExpr(
                                        "((java.util.function.Function<net.minecraft.item.ItemStack, java.util.List<net.minecraft.entity.effect.StatusEffectInstance>>) modporterStack -> {" +
                                            " java.util.List<net.minecraft.entity.effect.StatusEffectInstance> modporterEffects = new java.util.ArrayList<>();" +
                                            " modporterStack.getOrDefault(net.minecraft.component.DataComponentTypes.POTION_CONTENTS, net.minecraft.component.type.PotionContentsComponent.DEFAULT).getEffects().forEach(modporterEffects::add);" +
                                            " return modporterEffects;" +
                                            " }).apply($arg0)"
                                    )
                                    mc.replace(repl)
                                    mark(
                                        "fabric.h1.potion-contents",
                                        line,
                                        "Migrate PotionUtil.getPotionEffects(ItemStack) to PotionContentsComponent.getEffects()",
                                        before,
                                        "PotionContentsComponent.getEffects()",
                                    )
                                } else {
                                    potionRefused = true
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.h1.potion-contents",
                                            file,
                                            line,
                                            "[NON_LOSSLESS_FEATURE] PotionUtil.getPotionEffects(${arg0Type ?: "unknown"}) is not a proven ItemStack overload."
                                        )
                                    )
                                }
                            }
                            else -> {
                                potionRefused = true
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.potion-contents",
                                        file,
                                        line,
                                        "[NON_LOSSLESS_FEATURE] Unsupported 1.20.1 PotionUtil.${mc.nameAsString}(...) call has no proven lossless 1.21.1 mapping."
                                    )
                                )
                            }
                        }
                    }
                    if (!potionRefused) {
                        val remainingRefs = cu.findAll(NameExpr::class.java).any {
                            resolver.resolveStaticTypeExpr(it)?.replace('$', '.') == "net.minecraft.potion.PotionUtil"
                        } || cu.findAll(ClassOrInterfaceType::class.java).any {
                            resolver.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.potion.PotionUtil"
                        }
                        if (!remainingRefs) {
                            for (imp in cu.imports.toList()) {
                                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.potion.PotionUtil") {
                                    val line = imp.begin.map { it.line }.orElse(1)
                                    imp.remove()
                                    mark(
                                        "fabric.h1.potion-contents",
                                        line,
                                        "Remove migrated PotionUtil import",
                                        "net.minecraft.potion.PotionUtil",
                                        "(removed)",
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Rule: fabric.h1.map-decoration
            // MapIcon.Type.<CONST> -> net.minecraft.item.map.MapDecorationTypes.<CONST> (verified against target SDK)
            run {
                val knownMapDecorationConsts = setOf(
                    "PLAYER", "FRAME", "RED_MARKER", "BLUE_MARKER", "TARGET_X", "TARGET_POINT",
                    "PLAYER_OFF_MAP", "PLAYER_OFF_LIMITS", "MANSION", "MONUMENT", "RED_X",
                    "BANNER_WHITE", "BANNER_ORANGE", "BANNER_MAGENTA", "BANNER_LIGHT_BLUE",
                    "BANNER_YELLOW", "BANNER_LIME", "BANNER_PINK", "BANNER_GRAY",
                    "BANNER_LIGHT_GRAY", "BANNER_CYAN", "BANNER_PURPLE", "BANNER_BLUE",
                    "BANNER_BROWN", "BANNER_GREEN", "BANNER_RED", "BANNER_BLACK",
                )
                val hasMapIcon = cu.imports.any {
                    !it.isStatic && !it.isAsterisk && (it.nameAsString == "net.minecraft.item.map.MapIcon" || it.nameAsString == "net.minecraft.item.map.MapIcon.Type")
                } || cu.findAll(FieldAccessExpr::class.java).any {
                    resolver.resolveStaticTypeExpr(it.scope)?.replace('$', '.') == "net.minecraft.item.map.MapIcon.Type"
                }
                if (hasMapIcon) {
                    var mapRefused = false
                    for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                        if (resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') != "net.minecraft.item.map.MapIcon.Type") continue
                        val constName = fa.nameAsString
                        val line = fa.begin.map { it.line }.orElse(1)
                        val existsInTarget = constName in knownMapDecorationConsts &&
                            (sdk.targetIndex?.hasField("net.minecraft.item.map.MapDecorationTypes", constName) != false)
                        if (!existsInTarget) {
                            mapRefused = true
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.map-decoration",
                                    file,
                                    line,
                                    "[MISSING_TARGET_SDK] MapIcon.Type.$constName has no verified 1.21.1 MapDecorationTypes constant."
                                )
                            )
                            continue
                        }
                        val before = fa.toString()
                        val repl = parseExpr("net.minecraft.item.map.MapDecorationTypes.$constName")
                        fa.replace(repl)
                        mark(
                            "fabric.h1.map-decoration",
                            line,
                            "Migrate MapIcon.Type.$constName to MapDecorationTypes.$constName",
                            before,
                            repl.toString(),
                        )
                    }
                    val remainingMapIcon = cu.findAll(ClassOrInterfaceType::class.java).any {
                        val fqn = resolver.resolveTypeFqn(it)?.replace('$', '.')
                        fqn == "net.minecraft.item.map.MapIcon" || fqn == "net.minecraft.item.map.MapIcon.Type"
                    } || cu.findAll(NameExpr::class.java).any {
                        val fqn = resolver.resolveStaticTypeExpr(it)?.replace('$', '.')
                        fqn == "net.minecraft.item.map.MapIcon" || fqn == "net.minecraft.item.map.MapIcon.Type"
                    }
                    if (remainingMapIcon) {
                        mapRefused = true
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.map-decoration",
                                file,
                                1,
                                "[NON_LOSSLESS_FEATURE] Remaining MapIcon/MapIcon.Type usage beyond static constants cannot be migrated automatically to MapDecoration."
                            )
                        )
                    }
                    if (!mapRefused) {
                        for (imp in cu.imports.toList()) {
                            if (!imp.isStatic && !imp.isAsterisk &&
                                (imp.nameAsString == "net.minecraft.item.map.MapIcon" || imp.nameAsString == "net.minecraft.item.map.MapIcon.Type")
                            ) {
                                val line = imp.begin.map { it.line }.orElse(1)
                                imp.remove()
                                mark(
                                    "fabric.h1.map-decoration",
                                    line,
                                    "Remove migrated MapIcon import",
                                    imp.nameAsString,
                                    "(removed)",
                                )
                            }
                        }
                    }
                }
            }

            // Rule: fabric.h1.item-stack-custom-data
            // Sound, strictly proven custom-data ItemStack.hasNbt() / read-only getNbt() / setNbt(nbt) -> DataComponentTypes.CUSTOM_DATA & NbtComponent.
            // Fails closed with explicit [NON_LOSSLESS_FEATURE] refusal on reserved vanilla NBT keys, in-place getNbt() mutations, or getOrCreateNbt()/SubNbt APIs.
            run {
                val reservedVanillaNbtKeys = setOf(
                    "Enchantments", "StoredEnchantments", "display", "Potion", "CustomPotionEffects",
                    "CustomPotionColor", "Damage", "Unbreakable", "SkullOwner", "BlockEntityTag",
                    "EntityTag", "AttributeModifiers", "Trim", "CanDestroy", "CanPlaceOn",
                    "RepairCost", "ChargedProjectiles", "Charged", "Fireworks", "Explosion",
                    "BucketVariantTag", "LodestonePos", "LodestoneDimension", "LodestoneTracked",
                    "pages", "title", "author", "resolved", "generation", "Items", "map",
                    "Decorations", "CustomModelData", "HideFlags", "Recipes", "Instrument",
                )
                val readOnlyNbtMethods = setOf(
                    "contains", "getString", "getInt", "getLong", "getFloat", "getDouble",
                    "getBoolean", "getByte", "getShort", "getUuid", "getIntArray", "getByteArray",
                    "getLongArray", "getCompound", "getList", "getKeys", "isEmpty", "getSize",
                    "getType", "get", "asString", "toString", "equals", "hashCode", "copy",
                )
                fun hasReservedVanillaKeys(scopeNode: com.github.javaparser.ast.Node): Boolean =
                    scopeNode.findAll(StringLiteralExpr::class.java).any { it.value in reservedVanillaNbtKeys }

                fun isReadOnlyGetNbtUsage(mc: MethodCallExpr): Boolean {
                    val parent = mc.parentNode.orElse(null) ?: return false
                    // Case 1: directly chained to a proven read-only NbtCompound accessor (e.g. stack.getNbt().getString("myKey"))
                    if (parent is MethodCallExpr && parent.scope.orElse(null) === mc) {
                        return parent.nameAsString in readOnlyNbtMethods
                    }
                    // Case 2: null-check comparison (stack.getNbt() != null)
                    if (parent is BinaryExpr && (parent.operator == BinaryExpr.Operator.EQUALS || parent.operator == BinaryExpr.Operator.NOT_EQUALS)) {
                        val other = if (parent.left === mc) parent.right else parent.left
                        if (unwrapExpr(other) is NullLiteralExpr) return true
                    }
                    // Case 3: initializer of a local VariableDeclarator whose ONLY uses in enclosing method are null checks / read-only NbtCompound accessors
                    if (parent is com.github.javaparser.ast.body.VariableDeclarator && parent.initializer.orElse(null) === mc) {
                        val varName = parent.nameAsString
                        val methodBody = mc.findAncestor(MethodDeclaration::class.java).flatMap { it.body }.orElse(null) ?: return false
                        val refs = methodBody.findAll(NameExpr::class.java).filter { it.nameAsString == varName }
                        if (refs.isEmpty()) return true
                        return refs.all { ref ->
                            val rp = ref.parentNode.orElse(null)
                            when {
                                rp is MethodCallExpr && rp.scope.orElse(null) === ref -> rp.nameAsString in readOnlyNbtMethods
                                rp is BinaryExpr && (rp.operator == BinaryExpr.Operator.EQUALS || rp.operator == BinaryExpr.Operator.NOT_EQUALS) -> {
                                    val other = if (rp.left === ref) rp.right else rp.left
                                    unwrapExpr(other) is NullLiteralExpr
                                }
                                else -> false
                            }
                        }
                    }
                    return false
                }

                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) ?: continue
                    val mName = mc.nameAsString
                    if (mName !in setOf("hasNbt", "getNbt", "setNbt", "getOrCreateNbt", "getSubNbt", "getOrCreateSubNbt", "removeSubNbt")) continue
                    if (resolver.resolveExprType(sc)?.replace('$', '.') != "net.minecraft.item.ItemStack") continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    val encMethod = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val touchesVanilla = encMethod?.let(::hasReservedVanillaKeys) ?: true
                    when {
                        mName in setOf("getOrCreateNbt", "getSubNbt", "getOrCreateSubNbt", "removeSubNbt") -> {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.item-stack-custom-data",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] ItemStack.$mName(...) mutates or slices 1.20.1 ItemStack NBT in place and cannot be migrated losslessly to 1.21.1 DataComponents."
                                )
                            )
                        }
                        mName == "hasNbt" && mc.arguments.isEmpty() -> {
                            if (touchesVanilla) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.item-stack-custom-data",
                                        file,
                                        line,
                                        "[NON_LOSSLESS_FEATURE] ItemStack.hasNbt() appears alongside reserved vanilla NBT keys; in 1.21.1 vanilla data moved out of CUSTOM_DATA into dedicated DataComponentTypes."
                                    )
                                )
                            } else {
                                val before = mc.toString()
                                mc.setName("contains")
                                mc.addArgument(parseExpr("net.minecraft.component.DataComponentTypes.CUSTOM_DATA"))
                                mark(
                                    "fabric.h1.item-stack-custom-data",
                                    line,
                                    "Migrate custom-data ItemStack.hasNbt() to contains(DataComponentTypes.CUSTOM_DATA)",
                                    before,
                                    mc.toString(),
                                )
                            }
                        }
                        mName == "getNbt" && mc.arguments.isEmpty() -> {
                            if (touchesVanilla || !isReadOnlyGetNbtUsage(mc)) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.item-stack-custom-data",
                                        file,
                                        line,
                                        "[NON_LOSSLESS_FEATURE] ItemStack.getNbt() accesses reserved vanilla NBT keys or is not strictly proven read-only; cannot safely route to NbtComponent.copyNbt()."
                                    )
                                )
                            } else {
                                val before = mc.toString()
                                val repl = parseExpr(
                                    "((java.util.function.Function<net.minecraft.item.ItemStack, net.minecraft.nbt.NbtCompound>) modporterStack -> {" +
                                        " net.minecraft.component.type.NbtComponent modporterNbt = modporterStack.get(net.minecraft.component.DataComponentTypes.CUSTOM_DATA);" +
                                        " return modporterNbt != null ? modporterNbt.copyNbt() : null;" +
                                        " }).apply($sc)"
                                )
                                mc.replace(repl)
                                mark(
                                    "fabric.h1.item-stack-custom-data",
                                    line,
                                    "Migrate proven read-only custom-data ItemStack.getNbt() to DataComponentTypes.CUSTOM_DATA copyNbt()",
                                    before,
                                    "DataComponentTypes.CUSTOM_DATA.copyNbt()",
                                )
                            }
                        }
                        mName == "setNbt" && mc.arguments.size == 1 -> {
                            if (touchesVanilla) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.item-stack-custom-data",
                                        file,
                                        line,
                                        "[NON_LOSSLESS_FEATURE] ItemStack.setNbt(...) appears alongside reserved vanilla NBT keys; cannot route vanilla keys into DataComponentTypes.CUSTOM_DATA."
                                    )
                                )
                            } else {
                                val before = mc.toString()
                                val nbtArg = mc.getArgument(0)
                                val repl = parseExpr(
                                    "((java.util.function.BiConsumer<net.minecraft.item.ItemStack, net.minecraft.nbt.NbtCompound>) (modporterStack, modporterNbt) -> {" +
                                        " if (modporterNbt != null) { net.minecraft.component.type.NbtComponent.set(net.minecraft.component.DataComponentTypes.CUSTOM_DATA, modporterStack, modporterNbt); }" +
                                        " else { modporterStack.remove(net.minecraft.component.DataComponentTypes.CUSTOM_DATA); }" +
                                        " }).accept($sc, $nbtArg)"
                                )
                                mc.replace(repl)
                                mark(
                                    "fabric.h1.item-stack-custom-data",
                                    line,
                                    "Migrate custom-data ItemStack.setNbt(NbtCompound) to NbtComponent.set(CUSTOM_DATA, ...)",
                                    before,
                                    "NbtComponent.set(CUSTOM_DATA, ...)",
                                )
                            }
                        }
                    }
                }
            }

            // Rule: fabric.h1.clickable-widget-render
            // ClickableWidget.render(DrawContext, int, int, float) became final in 1.21.1 -> override renderWidget(...).
            // Explicitly refuses removed 1.20.1 UV-coordinate TexturedButtonWidget constructors (>= 7 args).
            for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
                if (method.nameAsString != "render" || method.parameters.size != 4) continue
                if (!method.type.isVoidType) continue
                val p0 = resolver.resolveTypeFqn(method.parameters[0].type)?.replace('$', '.')
                if (p0 != "net.minecraft.client.gui.DrawContext") continue
                if (method.parameters[1].type.asString() != "int" ||
                    method.parameters[2].type.asString() != "int" ||
                    method.parameters[3].type.asString() != "float"
                ) continue
                val td = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.client.gui.widget.ClickableWidget"))) continue
                method.setName("renderWidget")
                method.body.ifPresent { body ->
                    for (call in body.findAll(MethodCallExpr::class.java)) {
                        if (call.nameAsString == "render" && call.arguments.size == 4 &&
                            call.scope.map { it is SuperExpr }.orElse(false)
                        ) {
                            call.setName("renderWidget")
                        }
                    }
                }
                mark(
                    "fabric.h1.clickable-widget-render",
                    method.begin.map { it.line }.orElse(1),
                    "Rename ClickableWidget.render override to 1.21.1 renderWidget",
                    "render(DrawContext, int, int, float)",
                    "renderWidget(DrawContext, int, int, float)",
                )
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                if (oce.arguments.size < 7) continue
                if (resolver.resolveTypeFqn(oce.type)?.replace('$', '.') != "net.minecraft.client.gui.widget.TexturedButtonWidget") continue
                refusals.add(
                    RuleRefusal(
                        "fabric.h1.clickable-widget-render",
                        file,
                        oce.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Legacy UV-coordinate TexturedButtonWidget(${oce.arguments.size} args) constructor was removed in 1.21.1 in favor of ButtonTextures atlas sprites."
                    )
                )
            }
            for (ecis in cu.findAll(ExplicitConstructorInvocationStmt::class.java)) {
                if (ecis.isThis || ecis.arguments.size < 7) continue
                val td = ecis.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.client.gui.widget.TexturedButtonWidget"))) continue
                refusals.add(
                    RuleRefusal(
                        "fabric.h1.clickable-widget-render",
                        file,
                        ecis.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Legacy UV-coordinate super(${ecis.arguments.size} args) call to TexturedButtonWidget was removed in 1.21.1 in favor of ButtonTextures atlas sprites."
                    )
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

            // Rule: fabric.h1.custom-payload (rewrite S2C/C2S senders & receivers)
            if (payloadChannels.isNotEmpty()) {
                val (matched, payRefusals) = rewritePayloadUsages(file, cu, resolver, payloadChannels, parser)
                refusals.addAll(payRefusals)
                if (matched > 0) {
                    mark("fabric.h1.custom-payload", 1,
                        "Migrate $matched CustomPayload / PlayNetworking usage(s) to 1.21.1 type-safe CustomPayload",
                        "1.20.1 CustomPayload / Identifier PlayNetworking", "1.21.1 CustomPayload record / PlayNetworking")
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

    private data class ConstIdDef(
        val ownerFqn: String,
        val ownerSimple: String,
        val fieldName: String,
        val namespace: String,
        val path: String,
    )

    private data class PayloadDiscovery(
        val channels: List<PayloadChannel>,
        val refusals: List<RuleRefusal>,
    )

    private fun collectConstantIdentifiers(parsed: Map<Path, CompilationUnit>): Map<String, ConstIdDef> {
        val stringConsts = mutableMapOf<String, String>() // Cls.FIELD -> value, also per-file FIELD -> value
        val stringConstsByFile = mutableMapOf<Path, MutableMap<String, String>>()
        for ((file, cu) in parsed) {
            val cls = typeNameOf(cu) ?: continue
            val localMap = stringConstsByFile.computeIfAbsent(file) { mutableMapOf() }
            for (fd in cu.findAll(FieldDeclaration::class.java)) {
                if (!fd.isStatic) continue
                for (v in fd.variables) {
                    val lit = v.initializer.orElse(null) as? StringLiteralExpr ?: continue
                    stringConsts["$cls.${v.nameAsString}"] = lit.asString()
                    localMap[v.nameAsString] = lit.asString()
                }
            }
        }
        fun evalStringExpr(expr: Expression, file: Path): String? = when (expr) {
            is StringLiteralExpr -> expr.asString()
            is NameExpr -> stringConstsByFile[file]?.get(expr.nameAsString)
            is FieldAccessExpr -> stringConsts["${expr.scope}.${expr.nameAsString}"]
            else -> null
        }

        // Collect single-return static Identifier factory helpers:
        // e.g. `public static Identifier id(String path) { return new Identifier(MOD_ID, path); }`
        val idFactories = mutableMapOf<String, String>() // "Cls.method" -> constantNamespace
        val idFactoriesByFile = mutableMapOf<Path, MutableMap<String, String>>()
        for ((file, cu) in parsed) {
            val cls = typeNameOf(cu) ?: continue
            val localFactories = idFactoriesByFile.computeIfAbsent(file) { mutableMapOf() }
            for (md in cu.findAll(MethodDeclaration::class.java)) {
                if (!md.isStatic || md.parameters.size != 1) continue
                val retType = md.type.asString().substringAfterLast('.')
                if (retType != "Identifier") continue
                val paramName = md.parameters[0].nameAsString
                val body = md.body.orElse(null) ?: continue
                if (body.statements.size != 1) continue
                val retExpr = (body.statements[0] as? ReturnStmt)?.expression?.orElse(null) ?: continue
                val ns: String? = when (retExpr) {
                    is ObjectCreationExpr -> {
                        if (retExpr.type.nameAsString == "Identifier" && retExpr.arguments.size == 2 &&
                            (retExpr.getArgument(1) as? NameExpr)?.nameAsString == paramName
                        ) {
                            evalStringExpr(retExpr.getArgument(0), file)
                        } else null
                    }
                    is MethodCallExpr -> {
                        val sc = retExpr.scope.orElse(null)?.toString()
                        if ((sc == "Identifier" || sc == "net.minecraft.util.Identifier") &&
                            retExpr.nameAsString == "of" && retExpr.arguments.size == 2 &&
                            (retExpr.getArgument(1) as? NameExpr)?.nameAsString == paramName
                        ) {
                            evalStringExpr(retExpr.getArgument(0), file)
                        } else null
                    }
                    else -> null
                }
                if (ns != null) {
                    idFactories["$cls.${md.nameAsString}"] = ns
                    localFactories[md.nameAsString] = ns
                }
            }
        }

        val defs = linkedMapOf<String, ConstIdDef>() // "OwnerSimple.FIELD" -> ConstIdDef
        for ((file, cu) in parsed) {
            val cls = typeNameOf(cu) ?: continue
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val fqn = if (pkg.isEmpty()) cls else "$pkg.$cls"
            for (fd in cu.findAll(FieldDeclaration::class.java)) {
                if (!fd.isStatic) continue
                for (v in fd.variables) {
                    val init = v.initializer.orElse(null) ?: continue
                    val pair: Pair<String, String>? = when (init) {
                        is ObjectCreationExpr -> {
                            val t = init.type.nameAsString
                            if (t != "Identifier") null
                            else when (init.arguments.size) {
                                2 -> {
                                    val ns = evalStringExpr(init.getArgument(0), file)
                                    val p = evalStringExpr(init.getArgument(1), file)
                                    if (ns != null && p != null) ns to p else null
                                }
                                1 -> {
                                    val s = evalStringExpr(init.getArgument(0), file)
                                    if (s == null) null
                                    else if (':' in s) s.substringBefore(':') to s.substringAfter(':')
                                    else "minecraft" to s
                                }
                                else -> null
                            }
                        }
                        is MethodCallExpr -> {
                            val sc = init.scope.orElse(null)?.toString()
                            if (sc == "Identifier" || sc == "net.minecraft.util.Identifier") {
                                when {
                                    init.nameAsString == "of" && init.arguments.size == 2 -> {
                                        val ns = evalStringExpr(init.getArgument(0), file)
                                        val p = evalStringExpr(init.getArgument(1), file)
                                        if (ns != null && p != null) ns to p else null
                                    }
                                    init.nameAsString == "of" && init.arguments.size == 1 -> {
                                        val s = evalStringExpr(init.getArgument(0), file)
                                        if (s == null) null
                                        else if (':' in s) s.substringBefore(':') to s.substringAfter(':')
                                        else "minecraft" to s
                                    }
                                    init.nameAsString == "ofVanilla" && init.arguments.size == 1 -> {
                                        evalStringExpr(init.getArgument(0), file)?.let { "minecraft" to it }
                                    }
                                    else -> null
                                }
                            } else if (init.arguments.size == 1) {
                                val factoryNs = if (sc != null) {
                                    idFactories["${sc.substringAfterLast('.')}.${init.nameAsString}"]
                                } else {
                                    idFactoriesByFile[file]?.get(init.nameAsString)
                                }
                                val p = evalStringExpr(init.getArgument(0), file)
                                if (factoryNs != null && p != null) factoryNs to p else null
                            } else null
                        }
                        else -> null
                    }
                    if (pair != null) {
                        defs["$cls.${v.nameAsString}"] = ConstIdDef(fqn, cls, v.nameAsString, pair.first, pair.second)
                    }
                }
            }
        }
        return defs
    }

    private fun resolveChannelConst(
        expr: Expression,
        cu: CompilationUnit,
        idDefs: Map<String, ConstIdDef>,
    ): ConstIdDef? {
        val currentCls = typeNameOf(cu)
        when (expr) {
            is NameExpr -> {
                val name = expr.nameAsString
                if (currentCls != null) {
                    idDefs["$currentCls.$name"]?.let { return it }
                }
                for (imp in cu.imports) {
                    if (!imp.isStatic) continue
                    val raw = imp.nameAsString
                    if (!imp.isAsterisk && raw.endsWith(".$name")) {
                        val ownerSimple = raw.substringBeforeLast('.').substringAfterLast('.')
                        idDefs["$ownerSimple.$name"]?.let { return it }
                    } else if (imp.isAsterisk) {
                        val ownerSimple = raw.substringAfterLast('.')
                        idDefs["$ownerSimple.$name"]?.let { return it }
                    }
                }
                return null
            }
            is FieldAccessExpr -> {
                val field = expr.nameAsString
                val ownerSimple = expr.scope.toString().substringAfterLast('.')
                return idDefs["$ownerSimple.$field"]
            }
            else -> return null
        }
    }

    private fun discoverPayloadChannels(
        parsed: Map<Path, CompilationUnit>,
        allTypes: Map<String, TypeDeclaration<*>>,
        basePackage: String,
    ): PayloadDiscovery {
        val channels = linkedMapOf<String, PayloadChannel>()
        val refusals = mutableListOf<RuleRefusal>()
        val idDefs = collectConstantIdentifiers(parsed)
        val usedRecordNames = mutableSetOf<String>()

        fun allocateRecordName(ns: String, path: String, singleFloat: Boolean): String {
            val baseCamel = path.split('_', '-', '.', '/').filter { it.isNotEmpty() }
                .joinToString("") { it.replaceFirstChar { c -> c.uppercaseChar() } }
            val primary = "${baseCamel}Payload"
            if (singleFloat || primary !in usedRecordNames) {
                usedRecordNames.add(primary)
                return primary
            }
            val nsCamel = ns.split('_', '-', '.', '/').filter { it.isNotEmpty() }
                .joinToString("") { it.replaceFirstChar { c -> c.uppercaseChar() } }
            var cand = "${nsCamel}${baseCamel}Payload"
            var idx = 2
            while (cand in usedRecordNames) {
                cand = "${nsCamel}${baseCamel}Payload$idx"
                idx++
            }
            usedRecordNames.add(cand)
            return cand
        }

        // Phase 1: Detect proven single-float CustomPayloadS2CPacket factories (preserves exact AppleSkin Codec!)
        val singleFloatFiles = mutableSetOf<Path>()
        for ((file, cu) in parsed) {
            val cls = typeNameOf(cu) ?: continue
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val fqn = if (pkg.isEmpty()) cls else "$pkg.$cls"
            val sendsCustomPayload = cu.imports.any { it.nameAsString == "net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket" }
            if (!sendsCustomPayload) continue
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
            if (isSingleFloatWriter) {
                singleFloatFiles.add(file)
                for ((key, def) in idDefs) {
                    if (def.ownerSimple == cls) {
                        val recSimple = allocateRecordName(def.namespace, def.path, singleFloat = true)
                        val recFqn = if (pkg.isEmpty()) recSimple else "$pkg.$recSimple"
                        channels[key] = PayloadChannel(
                            ownerFqn = fqn,
                            fieldName = def.fieldName,
                            namespace = def.namespace,
                            path = def.path,
                            recordSimpleName = recSimple,
                            recordFqn = recFqn,
                            kind = PayloadKind.SINGLE_FLOAT,
                            s2c = true,
                            c2s = false,
                        )
                    }
                }
            }
        }

        // Phase 2: Detect general proven constant-channel PacketByteBuf S2C/C2S usages
        val rawPkg = "$basePackage.modporter_compat.net"
        fun registerRawChannel(def: ConstIdDef, s2c: Boolean, c2s: Boolean) {
            val key = "${def.ownerSimple}.${def.fieldName}"
            val existing = channels[key]
            if (existing != null) {
                if (existing.kind == PayloadKind.RAW_BUF) {
                    channels[key] = existing.copy(s2c = existing.s2c || s2c, c2s = existing.c2s || c2s)
                }
                return
            }
            val recSimple = allocateRecordName(def.namespace, def.path, singleFloat = false)
            channels[key] = PayloadChannel(
                ownerFqn = def.ownerFqn,
                fieldName = def.fieldName,
                namespace = def.namespace,
                path = def.path,
                recordSimpleName = recSimple,
                recordFqn = "$rawPkg.$recSimple",
                kind = PayloadKind.RAW_BUF,
                s2c = s2c,
                c2s = c2s,
            )
        }

        for ((file, cu) in parsed) {
            if (file in singleFloatFiles) continue
            val resolver = Fabric1201AstResolver(cu, allTypes)

            // 2a. CustomPayloadS2CPacket(id, buf) and CustomPayloadC2SPacket(id, buf)
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                val fqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                val isS2C = fqn == "net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket"
                val isC2S = fqn == "net.minecraft.network.packet.c2s.play.CustomPayloadC2SPacket"
                if (!isS2C && !isC2S) continue
                val line = oce.begin.map { it.line }.orElse(1)
                if (oce.arguments.size != 2) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.custom-payload",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] Unexpected CustomPayload packet constructor arity (${oce.arguments.size}); refusing to guess."
                        )
                    )
                    continue
                }
                val def = resolveChannelConst(oce.getArgument(0), cu, idDefs)
                if (def == null) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.custom-payload",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] CustomPayload packet channel '${oce.getArgument(0)}' is not a statically proven constant Identifier; refusing to guess payload record codec."
                        )
                    )
                    continue
                }
                val enclosingMethod = oce.findAncestor(MethodDeclaration::class.java).orElse(null)
                val usesWriteItemStack = (enclosingMethod ?: oce).findAll(MethodCallExpr::class.java)
                    .any { it.nameAsString == "writeItemStack" }
                if (usesWriteItemStack) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.custom-payload",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] PacketByteBuf.writeItemStack in channel ${def.namespace}:${def.path} requires RegistryByteBuf ItemStack.PACKET_CODEC migration."
                        )
                    )
                    continue
                }
                registerRawChannel(def, s2c = isS2C, c2s = isC2S)
            }

            // 2b. ServerPlayNetworking.send(player, id, buf) / ClientPlayNetworking.send(id, buf)
            //     and registerGlobalReceiver(id, lambda)
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                val scopeFqn = mc.scope.orElse(null)?.let { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }
                val line = mc.begin.map { it.line }.orElse(1)
                when {
                    scopeFqn == "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking" &&
                        mc.nameAsString == "send" && mc.arguments.size == 3 -> {
                        val def = resolveChannelConst(mc.getArgument(1), cu, idDefs)
                        if (def == null) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.custom-payload",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] ServerPlayNetworking.send channel '${mc.getArgument(1)}' is not a statically proven constant Identifier."
                                )
                            )
                            continue
                        }
                        registerRawChannel(def, s2c = true, c2s = false)
                    }
                    scopeFqn == "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking" &&
                        mc.nameAsString == "send" && mc.arguments.size == 2 -> {
                        val def = resolveChannelConst(mc.getArgument(0), cu, idDefs)
                        if (def == null) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.custom-payload",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] ClientPlayNetworking.send channel '${mc.getArgument(0)}' is not a statically proven constant Identifier."
                                )
                            )
                            continue
                        }
                        registerRawChannel(def, s2c = false, c2s = true)
                    }
                    scopeFqn == "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking" &&
                        mc.nameAsString == "registerGlobalReceiver" && mc.arguments.size == 2 -> {
                        val handlerArg = unwrapExpr(mc.getArgument(1))
                        val lambda = handlerArg as? LambdaExpr
                        val mref = handlerArg as? MethodReferenceExpr
                        if (lambda != null && lambda.parameters.size == 2) continue // Already 1.21.1 shape
                        val def = resolveChannelConst(mc.getArgument(0), cu, idDefs)
                        if (def == null) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.custom-payload",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] ClientPlayNetworking.registerGlobalReceiver channel '${mc.getArgument(0)}' is not a statically proven constant Identifier."
                                )
                            )
                            continue
                        }
                        val key = "${def.ownerSimple}.${def.fieldName}"
                        if (channels[key]?.kind == PayloadKind.SINGLE_FLOAT) continue
                        if (mref != null) {
                            val targetMethod = resolveProjectMethodRef(mref, cu, allTypes)
                            if (targetMethod != null && targetMethod.parameters.size == 2) continue // Already 1.21.1 handler
                            if (targetMethod != null && targetMethod.parameters.size != 4) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.custom-payload",
                                        file,
                                        line,
                                        "[NON_LOSSLESS_FEATURE] ClientPlayNetworking.registerGlobalReceiver method reference '$mref' does not have 4 parameters."
                                    )
                                )
                                continue
                            }
                            if (targetMethod != null && targetMethod.body.map { b ->
                                    b.findAll(MethodCallExpr::class.java).any { it.nameAsString == "readItemStack" }
                                }.orElse(false)
                            ) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.custom-payload",
                                        file,
                                        line,
                                        "[NON_LOSSLESS_FEATURE] ClientPlayNetworking receiver '$mref' for ${def.namespace}:${def.path} calls removed readItemStack()."
                                    )
                                )
                                continue
                            }
                            registerRawChannel(def, s2c = true, c2s = false)
                            continue
                        }
                        if (lambda == null || lambda.parameters.size != 4) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.custom-payload",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] ClientPlayNetworking.registerGlobalReceiver handler for ${def.namespace}:${def.path} is not a 4-parameter lambda or method reference."
                                )
                            )
                            continue
                        }
                        val bufParam = lambda.parameters[2].nameAsString
                        if (lambda.body.findAll(MethodCallExpr::class.java).any {
                                it.nameAsString == "readItemStack" && it.scope.map { s -> s.toString() == bufParam }.orElse(false)
                            }
                        ) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.custom-payload",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] ClientPlayNetworking receiver for ${def.namespace}:${def.path} calls removed readItemStack()."
                                )
                            )
                            continue
                        }
                        registerRawChannel(def, s2c = true, c2s = false)
                    }
                    scopeFqn == "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking" &&
                        mc.nameAsString == "registerGlobalReceiver" && mc.arguments.size == 2 -> {
                        val handlerArg = unwrapExpr(mc.getArgument(1))
                        val lambda = handlerArg as? LambdaExpr
                        val mref = handlerArg as? MethodReferenceExpr
                        if (lambda != null && lambda.parameters.size == 2) continue // Already 1.21.1 shape
                        val def = resolveChannelConst(mc.getArgument(0), cu, idDefs)
                        if (def == null) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.custom-payload",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] ServerPlayNetworking.registerGlobalReceiver channel '${mc.getArgument(0)}' is not a statically proven constant Identifier."
                                )
                            )
                            continue
                        }
                        if (mref != null) {
                            val targetMethod = resolveProjectMethodRef(mref, cu, allTypes)
                            if (targetMethod != null && targetMethod.parameters.size == 2) continue // Already 1.21.1 handler
                            if (targetMethod != null && targetMethod.parameters.size != 5) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.custom-payload",
                                        file,
                                        line,
                                        "[NON_LOSSLESS_FEATURE] ServerPlayNetworking.registerGlobalReceiver method reference '$mref' does not have 5 parameters."
                                    )
                                )
                                continue
                            }
                            if (targetMethod != null && targetMethod.body.map { b ->
                                    b.findAll(MethodCallExpr::class.java).any { it.nameAsString == "readItemStack" }
                                }.orElse(false)
                            ) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.custom-payload",
                                        file,
                                        line,
                                        "[NON_LOSSLESS_FEATURE] ServerPlayNetworking receiver '$mref' for ${def.namespace}:${def.path} calls removed readItemStack()."
                                    )
                                )
                                continue
                            }
                            registerRawChannel(def, s2c = false, c2s = true)
                            continue
                        }
                        if (lambda == null || lambda.parameters.size != 5) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.custom-payload",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] ServerPlayNetworking.registerGlobalReceiver handler for ${def.namespace}:${def.path} is not a 5-parameter lambda or method reference."
                                )
                            )
                            continue
                        }
                        val bufParam = lambda.parameters[3].nameAsString
                        if (lambda.body.findAll(MethodCallExpr::class.java).any {
                                it.nameAsString == "readItemStack" && it.scope.map { s -> s.toString() == bufParam }.orElse(false)
                            }
                        ) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.custom-payload",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] ServerPlayNetworking receiver for ${def.namespace}:${def.path} calls removed readItemStack()."
                                )
                            )
                            continue
                        }
                        registerRawChannel(def, s2c = false, c2s = true)
                    }
                }
            }
        }
        return PayloadDiscovery(channels.values.toList(), refusals)
    }

    private fun rewritePayloadUsages(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric1201AstResolver,
        channels: List<PayloadChannel>,
        parser: JavaParser,
    ): Pair<Int, List<RuleRefusal>> {
        var count = 0
        val refusals = mutableListOf<RuleRefusal>()
        val currentCls = typeNameOf(cu)
        val byQualified = channels.associateBy { it.ownerFqn.substringAfterLast('.') + "." + it.fieldName }
        val byField = channels.groupBy { it.fieldName }

        fun lookupChannel(expr: Expression): PayloadChannel? {
            return when (expr) {
                is FieldAccessExpr -> {
                    val ownerSimple = expr.scope.toString().substringAfterLast('.')
                    byQualified["$ownerSimple.${expr.nameAsString}"]
                }
                is NameExpr -> {
                    val name = expr.nameAsString
                    if (currentCls != null) {
                        byQualified["$currentCls.$name"]?.let { return it }
                    }
                    for (imp in cu.imports) {
                        if (!imp.isStatic) continue
                        val raw = imp.nameAsString
                        if (!imp.isAsterisk && raw.endsWith(".$name")) {
                            val ownerSimple = raw.substringBeforeLast('.').substringAfterLast('.')
                            byQualified["$ownerSimple.$name"]?.let { return it }
                        } else if (imp.isAsterisk) {
                            val ownerSimple = raw.substringAfterLast('.')
                            byQualified["$ownerSimple.$name"]?.let { return it }
                        }
                    }
                    byField[name]?.singleOrNull()
                }
                else -> null
            }
        }

        // 1. Single-float factory pattern (AppleSkin)
        val hasSingleFloatFactory = cu.imports.any { it.nameAsString == "net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket" } &&
            cu.findAll(MethodDeclaration::class.java).any { it.typeAsString == "CustomPayloadS2CPacket" } &&
            channels.any { it.kind == PayloadKind.SINGLE_FLOAT && it.ownerFqn.substringAfterLast('.') == currentCls }
        if (hasSingleFloatFactory) {
            cu.imports.removeIf {
                it.nameAsString == "net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket" ||
                    it.nameAsString == "io.netty.buffer.Unpooled" ||
                    it.nameAsString == "net.minecraft.network.PacketByteBuf"
            }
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
                        val ch = lookupChannel(arg.getArgument(0)) ?: continue
                        if (ch.kind != PayloadKind.SINGLE_FLOAT) continue
                        val valueExpr = arg.getArgument(1).clone()
                        val netScope = mc.scope.orElse(null)
                        val playerExpr = if (netScope is FieldAccessExpr && netScope.nameAsString == "networkHandler") {
                            netScope.scope.clone()
                        } else {
                            continue
                        }
                        val repl = MethodCallExpr(NameExpr("ServerPlayNetworking"), "send")
                            .addArgument(playerExpr)
                            .addArgument(ObjectCreationExpr(null, ClassOrInterfaceType(null, ch.recordSimpleName), NodeList(valueExpr)))
                        mc.replace(repl)
                        count++
                    }
                }
            }
        } else {
            // 2. General direct CustomPayloadS2CPacket(CONST_ID, buf) and CustomPayloadC2SPacket(CONST_ID, buf)
            var rewroteS2C = false
            var rewroteC2S = false
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.arguments.size != 2) continue
                val fqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                val isS2C = fqn == "net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket"
                val isC2S = fqn == "net.minecraft.network.packet.c2s.play.CustomPayloadC2SPacket"
                if (!isS2C && !isC2S) continue
                val ch = lookupChannel(oce.getArgument(0)) ?: continue
                if (ch.kind != PayloadKind.RAW_BUF) continue
                ensureImport(cu, ch.recordFqn)
                val fromBufCall = MethodCallExpr(NameExpr(ch.recordSimpleName), "fromBuf")
                    .addArgument(oce.getArgument(1).clone())
                oce.setArguments(NodeList(fromBufCall))
                if (isS2C) rewroteS2C = true
                if (isC2S) rewroteC2S = true
                count++
            }
            if (rewroteS2C) {
                for (imp in cu.imports.toList()) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket") {
                        imp.setName("net.minecraft.network.packet.s2c.common.CustomPayloadS2CPacket")
                    }
                }
            }
            if (rewroteC2S) {
                for (imp in cu.imports.toList()) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.network.packet.c2s.play.CustomPayloadC2SPacket") {
                        imp.setName("net.minecraft.network.packet.c2s.common.CustomPayloadC2SPacket")
                    }
                }
            }
            // Remove unused legacy CustomPayloadC2SPacket / CustomPayloadS2CPacket imports if nothing uses them
            for (oldImp in listOf(
                "net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket",
                "net.minecraft.network.packet.c2s.play.CustomPayloadC2SPacket",
            )) {
                val simple = oldImp.substringAfterLast('.')
                val hasImp = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == oldImp }
                if (hasImp) {
                    val stillReferenced = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple } ||
                        cu.findAll(NameExpr::class.java).any { it.nameAsString == simple }
                    if (!stillReferenced) {
                        cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == oldImp }
                        count++
                    }
                }
            }
        }

        // 3. ServerPlayNetworking.send(player, CONST_ID, buf) & ClientPlayNetworking.send(CONST_ID, buf)
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scopeFqn = mc.scope.orElse(null)?.let { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }
            when {
                scopeFqn == "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking" &&
                    mc.nameAsString == "send" && mc.arguments.size == 3 -> {
                    val ch = lookupChannel(mc.getArgument(1)) ?: continue
                    if (ch.kind != PayloadKind.RAW_BUF) continue
                    ensureImport(cu, ch.recordFqn)
                    val fromBufCall = MethodCallExpr(NameExpr(ch.recordSimpleName), "fromBuf")
                        .addArgument(mc.getArgument(2).clone())
                    mc.setArguments(NodeList(mc.getArgument(0).clone(), fromBufCall))
                    count++
                }
                scopeFqn == "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking" &&
                    mc.nameAsString == "send" && mc.arguments.size == 2 -> {
                    val ch = lookupChannel(mc.getArgument(0)) ?: continue
                    if (ch.kind != PayloadKind.RAW_BUF) continue
                    ensureImport(cu, ch.recordFqn)
                    val fromBufCall = MethodCallExpr(NameExpr(ch.recordSimpleName), "fromBuf")
                        .addArgument(mc.getArgument(1).clone())
                    mc.setArguments(NodeList(fromBufCall))
                    count++
                }
            }
        }

        // 4. ClientPlayNetworking.registerGlobalReceiver & ServerPlayNetworking.registerGlobalReceiver
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "registerGlobalReceiver" || mc.arguments.size != 2) continue
            val ch = lookupChannel(mc.getArgument(0)) ?: continue
            val handlerArg = unwrapExpr(mc.getArgument(1))
            val mref = handlerArg as? MethodReferenceExpr
            if (mref != null && ch.kind == PayloadKind.RAW_BUF) {
                val scopeFqn = mc.scope.orElse(null)?.let { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }
                val receiverPrefix = mref.scope.toString()
                val methodName = mref.identifier
                val newLambdaExpr = when (scopeFqn) {
                    "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking" -> {
                        ensureImport(cu, ch.recordFqn)
                        parser.parseExpression<Expression>(
                            "(modporterPayload, modporterContext) -> $receiverPrefix.$methodName(modporterContext.client(), modporterContext.client().getNetworkHandler(), modporterPayload.toBuf(), modporterContext.responseSender())"
                        ).result.orElseThrow { IllegalStateException("Failed to parse S2C method-ref adapter lambda") }
                    }
                    "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking" -> {
                        ensureImport(cu, ch.recordFqn)
                        parser.parseExpression<Expression>(
                            "(modporterPayload, modporterContext) -> $receiverPrefix.$methodName(modporterContext.server(), modporterContext.player(), modporterContext.player().networkHandler, modporterPayload.toBuf(), modporterContext.responseSender())"
                        ).result.orElseThrow { IllegalStateException("Failed to parse C2S method-ref adapter lambda") }
                    }
                    else -> null
                }
                if (newLambdaExpr != null) {
                    mc.setArgument(0, NameExpr("${ch.recordSimpleName}.ID"))
                    mc.setArgument(1, newLambdaExpr)
                    count++
                }
                continue
            }
            val lambda = handlerArg as? LambdaExpr ?: continue
            if (lambda.parameters.size == 4) {
                val clientParam = lambda.parameters[0].nameAsString
                val handlerParam = lambda.parameters[1].nameAsString
                val bufParam = lambda.parameters[2].nameAsString
                val senderParam = lambda.parameters[3].nameAsString
                if (ch.kind == PayloadKind.SINGLE_FLOAT) {
                    val reads = lambda.body.findAll(MethodCallExpr::class.java)
                        .filter { it.scope.map { s -> s.toString() == bufParam }.orElse(false) && it.nameAsString.startsWith("read") }
                        .map { it.nameAsString }
                    if (reads != listOf("readFloat")) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.custom-payload",
                                file,
                                mc.begin.map { it.line }.orElse(1),
                                "ClientPlayNetworking receiver for ${mc.getArgument(0)} does not match single readFloat() on '$bufParam' (found $reads)."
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
                } else {
                    ensureImport(cu, ch.recordFqn)
                    val usedNames = lambda.body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                    val bindings = buildString {
                        if (clientParam in usedNames) {
                            append("net.minecraft.client.MinecraftClient $clientParam = modporterContext.client();\n")
                        }
                        if (handlerParam in usedNames) {
                            append("net.minecraft.client.network.ClientPlayNetworkHandler $handlerParam = modporterContext.client().getNetworkHandler();\n")
                        }
                        if (bufParam in usedNames) {
                            append("net.minecraft.network.PacketByteBuf $bufParam = modporterPayload.toBuf();\n")
                        }
                        if (senderParam in usedNames) {
                            append("net.fabricmc.fabric.api.networking.v1.PacketSender $senderParam = modporterContext.responseSender();\n")
                        }
                    }
                    val innerBody = if (lambda.body is BlockStmt) {
                        (lambda.body as BlockStmt).statements.joinToString("\n") { it.toString() }
                    } else {
                        lambda.body.toString()
                    }
                    val newLambda = parser.parseExpression<Expression>(
                        "(modporterPayload, modporterContext) -> {\n$bindings$innerBody\n}"
                    ).result.orElseThrow { IllegalStateException("Failed to parse raw S2C payload receiver lambda") }
                    mc.setArgument(0, NameExpr("${ch.recordSimpleName}.ID"))
                    mc.setArgument(1, newLambda)
                    count++
                }
            } else if (lambda.parameters.size == 5 && ch.kind == PayloadKind.RAW_BUF) {
                val serverParam = lambda.parameters[0].nameAsString
                val playerParam = lambda.parameters[1].nameAsString
                val handlerParam = lambda.parameters[2].nameAsString
                val bufParam = lambda.parameters[3].nameAsString
                val senderParam = lambda.parameters[4].nameAsString
                ensureImport(cu, ch.recordFqn)
                val usedNames = lambda.body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                val bindings = buildString {
                    if (serverParam in usedNames) {
                        append("net.minecraft.server.MinecraftServer $serverParam = modporterContext.server();\n")
                    }
                    if (playerParam in usedNames) {
                        append("net.minecraft.server.network.ServerPlayerEntity $playerParam = modporterContext.player();\n")
                    }
                    if (handlerParam in usedNames) {
                        append("net.minecraft.server.network.ServerPlayNetworkHandler $handlerParam = modporterContext.player().networkHandler;\n")
                    }
                    if (bufParam in usedNames) {
                        append("net.minecraft.network.PacketByteBuf $bufParam = modporterPayload.toBuf();\n")
                    }
                    if (senderParam in usedNames) {
                        append("net.fabricmc.fabric.api.networking.v1.PacketSender $senderParam = modporterContext.responseSender();\n")
                    }
                }
                val innerBody = if (lambda.body is BlockStmt) {
                    (lambda.body as BlockStmt).statements.joinToString("\n") { it.toString() }
                } else {
                    lambda.body.toString()
                }
                val newLambda = parser.parseExpression<Expression>(
                    "(modporterPayload, modporterContext) -> {\n$bindings$innerBody\n}"
                ).result.orElseThrow { IllegalStateException("Failed to parse raw C2S payload receiver lambda") }
                mc.setArgument(0, NameExpr("${ch.recordSimpleName}.ID"))
                mc.setArgument(1, newLambda)
                count++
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

    private fun generateRawBufPayloadRecord(pkg: String, ch: PayloadChannel): String = """package $pkg;

import io.netty.buffer.Unpooled;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public record ${ch.recordSimpleName}(byte[] data) implements CustomPayload {
    public static final CustomPayload.Id<${ch.recordSimpleName}> ID =
        new CustomPayload.Id<>(Identifier.of("${ch.namespace}", "${ch.path}"));
    public static final PacketCodec<RegistryByteBuf, ${ch.recordSimpleName}> CODEC =
        PacketCodec.of(
            (payload, buf) -> buf.writeByteArray(payload.data()),
            buf -> new ${ch.recordSimpleName}(buf.readByteArray())
        );

    @Override
    public CustomPayload.Id<? extends CustomPayload> getId() {
        return ID;
    }

    public static ${ch.recordSimpleName} fromBuf(PacketByteBuf buf) {
        byte[] bytes = new byte[buf.readableBytes()];
        buf.getBytes(buf.readerIndex(), bytes);
        return new ${ch.recordSimpleName}(bytes);
    }

    public PacketByteBuf toBuf() {
        return new PacketByteBuf(Unpooled.wrappedBuffer(this.data));
    }
}
"""

    private fun generatePayloadInit(pkg: String, simpleName: String, channels: List<PayloadChannel>): String {
        val extraImports = channels
            .filter { it.recordFqn.substringBeforeLast('.') != pkg }
            .map { "import ${it.recordFqn};" }
            .distinct()
            .joinToString("\n")
        val importBlock = if (extraImports.isEmpty()) "" else "\n$extraImports"
        val regs = buildList {
            for (ch in channels) {
                if (ch.s2c) {
                    add("        PayloadTypeRegistry.playS2C().register(${ch.recordSimpleName}.ID, ${ch.recordSimpleName}.CODEC);")
                }
                if (ch.c2s) {
                    add("        PayloadTypeRegistry.playC2S().register(${ch.recordSimpleName}.ID, ${ch.recordSimpleName}.CODEC);")
                }
            }
        }.joinToString("\n")
        return """package $pkg;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;$importBlock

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

    private fun unwrapExpr(expr: Expression): Expression {
        var cur = expr
        while (cur is EnclosedExpr) {
            cur = cur.inner
        }
        return cur
    }

    private fun resolveProjectMethodRef(
        mref: MethodReferenceExpr,
        cu: CompilationUnit,
        allTypes: Map<String, TypeDeclaration<*>>,
    ): MethodDeclaration? {
        val ownerSimple = mref.scope.toString().substringAfterLast('.')
        val methodName = mref.identifier
        val resolver = Fabric1201AstResolver(cu, allTypes)
        val ownerFqn = resolver.resolveTypeName(mref.scope.toString(), mref)
            ?: allTypes.keys.firstOrNull { it.substringAfterLast('.') == ownerSimple }
            ?: return null
        val td = allTypes[ownerFqn] ?: return null
        return td.members.filterIsInstance<MethodDeclaration>().firstOrNull { it.nameAsString == methodName }
    }

    private fun isProvenFoodComponentReceiver(resolver: Fabric1201AstResolver, scope: Expression?): Boolean {
        if (scope == null) return false
        val resolved = resolver.resolveExprType(scope)?.replace('$', '.') ?: return false
        return resolved == "net.minecraft.item.FoodComponent" ||
            resolved == "net.minecraft.component.type.FoodComponent"
    }
}

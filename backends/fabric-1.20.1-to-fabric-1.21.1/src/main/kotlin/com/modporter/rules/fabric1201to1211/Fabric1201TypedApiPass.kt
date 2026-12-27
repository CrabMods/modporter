package com.modporter.rules.fabric1201to1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.LiteralExpr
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
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.ThrowStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Type-safe JavaParser AST migration pass for Yarn Fabric 1.20.1 -> Fabric 1.21.1.
 * Every rule operates on parsed AST + resolved types/imports and verifies target SDK
 * contracts via Javassist bytecode indices. Zero mod-ID/filename/hash branching.
 */
internal class Fabric1201TypedApiPass(
    sdk: Fabric1201SdkContext,
) : Fabric1201ProjectPass(sdk) {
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
        "fabric.h1.painting-variant-datapack",
        "fabric.h1.fabric-datagen",
        "fabric.h1.tool-item-ctor",
        "fabric.h1.cauldron-behavior",
        "fabric.h1.recipe-codec-api",
        "fabric.h1.block-with-entity-ticker",
        "fabric.h1.shulker-bounding-box",
        "fabric.h1.item-stack-damage",
        "fabric.h1.flowable-fluid",
        "fabric.h1.hud-render-callback",
        "fabric.h1.concrete-powder-shadow",
        "fabric.h1.block-on-break-mixin",
        "fabric.h1.textured-render-layers-atlas",
        "fabric.h1.tameable-wolf-api",
        "fabric.h1.nbt-io-size-tracker",
        "fabric.h1.structure-processor-codec",
        "fabric.h1.block-pathfinding-api",
        "fabric.h1.confirm-link-screen",
        "fabric.h1.tool-material-api",
        "fabric.h1.item-settings-max-damage",
        "fabric.h1.vertex-consumer-next",
        "fabric.h1.item-is-suitable-for",
        "fabric.h1.equipment-slot-api",
        "fabric.h1.trade-offer-list-nbt",
        "fabric.h1.trade-offer-ctor",
        "fabric.h1.block-on-break-override",
        "fabric.h1.baked-quad-factory",
        "fabric.h1.persistent-state-api",
        "fabric.h1.attribute-modifier-record",
        "fabric.h1.living-entity-apply-food-effects",
        "fabric.h1.experience-dropping-block",
        "fabric.h1.item-max-use-time",
        "fabric.h1.area-effect-cloud-color",
        "fabric.h1.authlib-session-textures",
        "fabric.h1.sand-block-colored-falling",
        "fabric.h1.fluid-drainable",
        "fabric.h1.mixin-yarn-selector",
        "fabric.h1.feature-render-args",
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

    private data class MobInitTarget(
        val baseMixinFqn: String,
        val handlerName: String,
        val unsafe: Boolean,
    )

    private class FilePassCtx(
        val root: Path,
        val info: Fabric1201ProjectLayout.ProjectInfo,
        val file: Path,
        val cu: CompilationUnit,
        val resolver: Fabric1201AstResolver,
        val parsed: Map<Path, CompilationUnit>,
        val allTypes: Map<String, TypeDeclaration<*>>,
        val sourceSolver: com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver?,
        val hasSymbolSolver: Boolean,
        val parser: JavaParser,
        val constIdCtx: ConstIdContext,
        val payloadChannels: List<PayloadChannel>,
        val paintingPlan: PaintingDatapackPlan,
        val mobInitTargets: List<MobInitTarget>,
        val migratedShapedSerializerFqns: MutableSet<String>,
        val iconIdFields: Set<String>,
        val needsAtlasBridge: Boolean,
        val bridgeFqn: String?,
        val changes: MutableList<Change>,
        val refusals: MutableList<RuleRefusal>,
        val accepted: MutableList<String>,
    ) {
        var modified: Boolean = false

        fun parseExpr(src: String): Expression = parser.parseExpression<Expression>(src).result
            .orElseThrow { IllegalStateException("Failed to parse expression: $src") }

        fun mark(ruleId: String, line: Int, desc: String, before: String, after: String) {
            modified = true
            accepted.add(ruleId)
            changes.add(Change(file, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, ruleId))
        }
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1201ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.20.1" &&
            context.target.platform == "fabric@1.21.1" &&
            isApplicable(projectDir)

    override fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1201ProjectLayout.inspect(root)
        val staging = sdk.staging(root)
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

        // First scan project-wide constant Identifiers and S2C/C2S CustomPayload channels
        val constIdCtx = collectConstantIdentifiers(parsed)
        val payloadDiscovery = discoverPayloadChannels(parsed, allTypes, basePackage, constIdCtx)
        val payloadChannels = payloadDiscovery.channels
        refusals.addAll(payloadDiscovery.refusals)

        // Pre-scan code-registered PaintingVariant -> 1.21.1 data-driven painting_variant JSON
        val paintingPlan = planPaintingVariantDatapack(parsed, allTypes, constIdCtx)
        refusals.addAll(paintingPlan.refusals)
        for (pv in paintingPlan.variants) {
            sdk.recordGeneratedResource(
                root,
                Fabric1201SdkContext.GeneratedResource(
                    relPath = "data/${pv.namespace}/painting_variant/${pv.path}.json",
                    content = "{\n  \"asset_id\": \"${pv.namespace}:${pv.path}\",\n  \"height\": ${pv.heightBlocks},\n  \"width\": ${pv.widthBlocks}\n}\n",
                    description = "Migrate code-registered PaintingVariant ${pv.namespace}:${pv.path} to 1.21.1 data-driven painting_variant JSON",
                    ruleId = "fabric.h1.painting-variant-datapack",
                )
            )
        }

        // Pre-scan Mixin hierarchies injecting into 1.20.1 5-arg MobEntity.initialize(..., NbtCompound)
        val migratedShapedSerializerFqns = linkedSetOf<String>()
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
            val resolver = Fabric1201AstResolver(
                cu = cu,
                allTypes = allTypes,
                typeSolver = sourceSolver,
                symbolSolverActive = hasSymbolSolver,
                bytecodeIndex = sdk.sourceIndex,
            )
            val ctx = FilePassCtx(
                root = root,
                info = info,
                file = file,
                cu = cu,
                resolver = resolver,
                parsed = parsed,
                allTypes = allTypes,
                sourceSolver = sourceSolver,
                hasSymbolSolver = hasSymbolSolver,
                parser = parser,
                constIdCtx = constIdCtx,
                payloadChannels = payloadChannels,
                paintingPlan = paintingPlan,
                mobInitTargets = mobInitTargets,
                migratedShapedSerializerFqns = migratedShapedSerializerFqns,
                iconIdFields = iconIdFields,
                needsAtlasBridge = needsAtlasBridge,
                bridgeFqn = bridgeFqn,
                changes = changes,
                refusals = refusals,
                accepted = accepted,
            )
            ctx.applyCoreAndEntityRules()
            ctx.applyComponentAndRegistryRules()
            ctx.applyRecipeAndBlockMixinRules()
            ctx.applyWave10SdkRules()
            ctx.applyWave11SdkRules()
            ctx.applyMixinSelectorRenames()
            ctx.applyFeatureRenderArgs()
            ctx.applyClientAndPayloadRules()
            if (ctx.modified && write) {
                staging.stageWrite(file, cu.toString())
            }
        }

        if (migratedShapedSerializerFqns.isNotEmpty()) {
            for (recipeTypeId in collectMigratedShapedRecipeTypeIds(parsed, allTypes, constIdCtx, migratedShapedSerializerFqns)) {
                sdk.recordMigratedShapedRecipeType(root, recipeTypeId)
            }
        }

        if (write) {
            sdk.recordPassRefusals(root, refusals.size)
            if (!sdk.deferWritesToFinalPass) {
                if (refusals.isEmpty()) staging.flush() else staging.clear()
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

    private fun FilePassCtx.applyCoreAndEntityRules() {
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
                    "isSnack" -> {
                        val scope = mc.scope.orElse(null) ?: continue
                        if (mc.arguments.isNotEmpty() || !isProvenFoodComponentReceiver(resolver, scope)) continue
                        if (sdk.targetIndex?.hasMethod("net.minecraft.component.type.FoodComponent", "eatSeconds") == false) continue
                        val before = mc.toString()
                        val repl = parseExpr("(${scope}.eatSeconds() <= 0.8F)")
                        mc.replace(repl)
                        mark("fabric.h1.food-component", mc.begin.map { it.line }.orElse(1),
                            "Replace FoodComponent.isSnack() with exact 1.21.1 eatSeconds() <= 0.8F check",
                            before, repl.toString())
                    }
                    "hunger" -> {
                        if (mc.arguments.size != 1 || !isProvenFoodBuilderReceiver(resolver, mc.scope.orElse(null))) continue
                        if (sdk.targetIndex?.hasMethod("net.minecraft.component.type.FoodComponent\$Builder", "nutrition") == false) continue
                        val before = mc.toString()
                        mc.setName("nutrition")
                        mark("fabric.h1.food-component", mc.begin.map { it.line }.orElse(1),
                            "Replace FoodComponent.Builder.hunger(int) with nutrition(int)", before, mc.toString())
                    }
                    "meat" -> {
                        if (mc.arguments.isNotEmpty() || !isProvenFoodBuilderReceiver(resolver, mc.scope.orElse(null))) continue
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.food-component",
                                file,
                                mc.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] FoodComponent.Builder.meat() was removed in 1.21.1 and replaced by ItemTags.MEAT data tag."
                            )
                        )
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
                        } else if (scope != null && mc.arguments.isEmpty() &&
                            sdk.targetIndex?.hasMethod("net.minecraft.item.Item", "getComponents") != false
                        ) {
                            val itemFqn = resolver.resolveExprType(scope)?.replace('$', '.') ?: continue
                            if (!resolver.isSubtypeOrEqual(itemFqn, setOf("net.minecraft.item.Item"))) continue
                            val dataCompArg = if (resolver.isSimpleNameSafeAt(mc, "DataComponentTypes", "net.minecraft.component.DataComponentTypes", willImportTarget = true, allowVarCollision = false)) {
                                ensureImport(cu, "net.minecraft.component.DataComponentTypes")
                                NameExpr("DataComponentTypes.FOOD")
                            } else {
                                resolver.buildQualifiedExpr("net.minecraft.component.DataComponentTypes.FOOD")
                            }
                            val before = mc.toString()
                            val repl = MethodCallExpr(MethodCallExpr(scope.clone(), "getComponents"), "contains").addArgument(dataCompArg)
                            mc.replace(repl)
                            mark("fabric.h1.food-component", mc.begin.map { it.line }.orElse(1),
                                "Replace Item.isFood() with item.getComponents().contains(DataComponentTypes.FOOD)",
                                before, repl.toString())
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
                        } else if (scope != null && mc.arguments.isEmpty() &&
                            sdk.targetIndex?.hasMethod("net.minecraft.item.Item", "getComponents") != false
                        ) {
                            val itemFqn = resolver.resolveExprType(scope)?.replace('$', '.') ?: continue
                            if (!resolver.isSubtypeOrEqual(itemFqn, setOf("net.minecraft.item.Item"))) continue
                            val dataCompArg = if (resolver.isSimpleNameSafeAt(mc, "DataComponentTypes", "net.minecraft.component.DataComponentTypes", willImportTarget = true, allowVarCollision = false)) {
                                ensureImport(cu, "net.minecraft.component.DataComponentTypes")
                                NameExpr("DataComponentTypes.FOOD")
                            } else {
                                resolver.buildQualifiedExpr("net.minecraft.component.DataComponentTypes.FOOD")
                            }
                            val before = mc.toString()
                            val repl = MethodCallExpr(MethodCallExpr(scope.clone(), "getComponents"), "get").addArgument(dataCompArg)
                            mc.replace(repl)
                            mark("fabric.h1.food-component", mc.begin.map { it.line }.orElse(1),
                                "Replace Item.getFoodComponent() with item.getComponents().get(DataComponentTypes.FOOD)",
                                before, repl.toString())
                        }
                    }
                }
            }
            // Rewrite Item::isFood method references to 1.21.1 DataComponentTypes.FOOD lambda
            if (sdk.targetIndex?.hasMethod("net.minecraft.item.Item", "getComponents") != false) {
                for (mref in cu.findAll(MethodReferenceExpr::class.java).toList()) {
                    if (mref.identifier != "isFood") continue
                    val scopeFqn = resolver.resolveStaticTypeExpr(mref.scope)?.replace('$', '.') ?: continue
                    if (scopeFqn != "net.minecraft.item.Item") continue
                    val dataCompExpr = if (resolver.isSimpleNameSafeAt(mref, "DataComponentTypes", "net.minecraft.component.DataComponentTypes", willImportTarget = true, allowVarCollision = false)) {
                        ensureImport(cu, "net.minecraft.component.DataComponentTypes")
                        "DataComponentTypes.FOOD"
                    } else {
                        "net.minecraft.component.DataComponentTypes.FOOD"
                    }
                    val before = mref.toString()
                    val repl = parseExpr("(_mpItem -> _mpItem.getComponents().contains($dataCompExpr))")
                    mref.replace(repl)
                    mark("fabric.h1.food-component", mref.begin.map { it.line }.orElse(1),
                        "Replace Item::isFood method reference with DataComponentTypes.FOOD check",
                        before, repl.toString())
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
            // Static 4-arg LootableContainerBlockEntity.setLootTable(world, random, pos, lootTable)
            //   -> LootableInventory.setLootTable(world, random, pos, lootTable) (wrapping Identifier args to RegistryKey<LootTable>)
            if (sdk.targetIndex?.hasMethod("net.minecraft.inventory.LootableInventory", "setLootTable") != false) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "setLootTable" || mc.arguments.size != 4) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    val staticOwner = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                    if (staticOwner != "net.minecraft.block.entity.LootableContainerBlockEntity") continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    val lootArg = mc.getArgument(3)
                    val isVanillaLootTableConst = lootArg is FieldAccessExpr &&
                        resolver.resolveStaticTypeExpr(lootArg.scope)?.replace('$', '.') == "net.minecraft.loot.LootTables"
                    val lootArgFqn = resolver.resolveExprType(lootArg)?.replace('$', '.')
                    val needsKeyWrap = when {
                        isVanillaLootTableConst -> false
                        lootArgFqn == "net.minecraft.registry.RegistryKey" -> false
                        lootArgFqn == "net.minecraft.util.Identifier" -> true
                        else -> {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.lootable-container-be",
                                    file,
                                    line,
                                    "[AMBIGUOUS_TARGET] Cannot prove whether 4th argument '$lootArg' to LootableContainerBlockEntity.setLootTable is a LootTables RegistryKey or Identifier."
                                )
                            )
                            continue
                        }
                    }
                    val before = mc.toString()
                    val targetRecv: Expression = if (resolver.isSimpleNameSafeAt(
                            mc,
                            "LootableInventory",
                            "net.minecraft.inventory.LootableInventory",
                            willImportTarget = true,
                            allowVarCollision = false,
                        )
                    ) {
                        ensureImport(cu, "net.minecraft.inventory.LootableInventory")
                        NameExpr("LootableInventory")
                    } else {
                        resolver.buildQualifiedExpr("net.minecraft.inventory.LootableInventory")
                    }
                    mc.setScope(targetRecv)
                    if (needsKeyWrap) {
                        mc.setArgument(
                            3,
                            parseExpr("net.minecraft.registry.RegistryKey.of(net.minecraft.registry.RegistryKeys.LOOT_TABLE, $lootArg)")
                        )
                    }
                    mark(
                        "fabric.h1.lootable-container-be",
                        line,
                        "Migrate static LootableContainerBlockEntity.setLootTable to 1.21.1 LootableInventory.setLootTable",
                        before,
                        mc.toString(),
                    )
                }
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
                    "net.minecraft.block.HorizontalConnectingBlock",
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
                    val isMixin = td.annotations.any { it.nameAsString == "Mixin" || it.nameAsString == "org.spongepowered.asm.mixin.Mixin" }
                    if (td.findAncestor(com.github.javaparser.ast.stmt.LocalClassDeclarationStmt::class.java).isPresent) continue
                    if (td.isNestedType && !td.isStatic) continue
                    if (!needsBlockCodec(td)) continue
                    if (isMixin) {
                        // A @Mixin class extending a 1.21.1 abstract-getCodec Block base must be abstract
                        // rather than synthesizing getCodec() (which would overwrite the target block's getCodec()).
                        td.addModifier(com.github.javaparser.ast.Modifier.Keyword.ABSTRACT)
                        mark(
                            "fabric.h1.block-codec",
                            td.begin.map { it.line }.orElse(1),
                            "Mark @Mixin class ${td.nameAsString} abstract to satisfy 1.21.1 abstract Block.getCodec() without overwriting target getCodec()",
                            "class ${td.nameAsString}",
                            "abstract class ${td.nameAsString}",
                        )
                        continue
                    }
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
            // TintableAnimalModel.setColorMultiplier(float r, float g, float b)
            //   -> setColorMultiplier(ColorHelper.Argb.fromFloats(1.0F, r, g, b))
            run {
                val modelOwners = setOf("net.minecraft.client.model.Model", "net.minecraft.client.model.ModelPart")
                val tintableOwners = setOf("net.minecraft.client.render.entity.model.TintableAnimalModel")
                val targetHasFromFloats = sdk.targetIndex?.hasMethod("net.minecraft.util.math.ColorHelper\$Argb", "fromFloats", "(FFFF)I") != false
                if (targetHasFromFloats) {
                    for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                        if (mc.nameAsString == "render" && mc.arguments.size == 8) {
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
                        } else if (mc.nameAsString == "setColorMultiplier" && mc.arguments.size == 3) {
                            val scope = mc.scope.orElse(null)
                            val ownerFqn = if (scope != null) {
                                resolver.resolveExprType(scope)
                            } else {
                                val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                                resolver.resolveMixinTargets(td).firstOrNull() ?: resolver.typeDeclFqn(td)
                            } ?: continue
                            if (!resolver.isSubtypeOrEqual(ownerFqn, tintableOwners)) continue
                            val rExpr = mc.getArgument(0)
                            val gExpr = mc.getArgument(1)
                            val bExpr = mc.getArgument(2)
                            val before = mc.toString()
                            val packed = parseExpr("net.minecraft.util.math.ColorHelper.Argb.fromFloats(1.0F, $rExpr, $gExpr, $bExpr)")
                            mc.setArguments(NodeList(packed))
                            mark(
                                "fabric.h1.model-render-color",
                                mc.begin.map { it.line }.orElse(1),
                                "Pack 3-float RGB args in TintableAnimalModel.setColorMultiplier to ARGB int via ColorHelper.Argb.fromFloats",
                                before,
                                mc.toString(),
                            )
                        }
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
            // Lossless full-stack override transfer:
            //   if (src.hasNbt()) { dst.setNbt(src.getNbt().copy()); } -> dst.applyChanges(src.getComponentChanges());
            if (sdk.targetIndex?.hasMethod("net.minecraft.item.ItemStack", "applyChanges") != false &&
                sdk.targetIndex?.hasMethod("net.minecraft.item.ItemStack", "getComponentChanges") != false
            ) {
                fun isSideEffectFreeItemStack(expr: Expression): Boolean {
                    val clean = unwrapExpr(expr)
                    val isSimpleRef = clean is NameExpr ||
                        (clean is FieldAccessExpr && (clean.scope is NameExpr || clean.scope is ThisExpr))
                    if (!isSimpleRef) return false
                    return resolver.resolveExprType(clean)?.replace('$', '.') == "net.minecraft.item.ItemStack"
                }
                fun matchNbtCopyStmt(stmt: com.github.javaparser.ast.stmt.Statement): Pair<Expression, Expression>? {
                    val exprStmt = stmt as? ExpressionStmt ?: return null
                    val call = exprStmt.expression as? MethodCallExpr ?: return null
                    if (call.nameAsString != "setNbt" || call.arguments.size != 1) return null
                    val dst = call.scope.orElse(null) ?: return null
                    if (resolver.resolveExprType(dst)?.replace('$', '.') != "net.minecraft.item.ItemStack") return null
                    val arg0 = unwrapExpr(call.getArgument(0)) as? MethodCallExpr ?: return null
                    if (arg0.nameAsString != "copy" || arg0.arguments.isNotEmpty()) return null
                    val getNbtCall = unwrapExpr(arg0.scope.orElse(null) ?: return null) as? MethodCallExpr ?: return null
                    if (getNbtCall.nameAsString != "getNbt" || getNbtCall.arguments.isNotEmpty()) return null
                    val src = getNbtCall.scope.orElse(null) ?: return null
                    if (!isSideEffectFreeItemStack(src)) return null
                    return dst to src
                }
                for (ifStmt in cu.findAll(IfStmt::class.java).toList()) {
                    if (ifStmt.elseStmt.isPresent) continue
                    val cond = unwrapExpr(ifStmt.condition)
                    val condSrc: Expression = when {
                        cond is MethodCallExpr && cond.nameAsString == "hasNbt" && cond.arguments.isEmpty() ->
                            cond.scope.orElse(null) ?: continue
                        cond is BinaryExpr && cond.operator == BinaryExpr.Operator.NOT_EQUALS -> {
                            val nonNull = when {
                                unwrapExpr(cond.right) is NullLiteralExpr -> unwrapExpr(cond.left)
                                unwrapExpr(cond.left) is NullLiteralExpr -> unwrapExpr(cond.right)
                                else -> null
                            } as? MethodCallExpr ?: continue
                            if (nonNull.nameAsString != "getNbt" || nonNull.arguments.isNotEmpty()) continue
                            nonNull.scope.orElse(null) ?: continue
                        }
                        else -> continue
                    }
                    val pair = matchNbtCopyStmt(ifStmt.thenStmt)
                        ?: (ifStmt.thenStmt as? BlockStmt)?.takeIf { it.statements.size == 1 }?.let { matchNbtCopyStmt(it.statements[0]) }
                        ?: continue
                    val (dst, src) = pair
                    if (unwrapExpr(condSrc).toString() != unwrapExpr(src).toString()) continue
                    val before = ifStmt.toString()
                    val repl = ExpressionStmt(parseExpr("$dst.applyChanges($src.getComponentChanges())"))
                    ifStmt.replace(repl)
                    mark(
                        "fabric.h1.item-stack-components",
                        ifStmt.begin.map { it.line }.orElse(1),
                        "Migrate full ItemStack NBT copy to lossless applyChanges(getComponentChanges())",
                        before,
                        repl.toString(),
                    )
                }
                for (exprStmt in cu.findAll(ExpressionStmt::class.java).toList()) {
                    val (dst, src) = matchNbtCopyStmt(exprStmt) ?: continue
                    val before = exprStmt.toString()
                    val repl = ExpressionStmt(parseExpr("$dst.applyChanges($src.getComponentChanges())"))
                    exprStmt.replace(repl)
                    mark(
                        "fabric.h1.item-stack-components",
                        exprStmt.begin.map { it.line }.orElse(1),
                        "Migrate full ItemStack NBT copy to lossless applyChanges(getComponentChanges())",
                        before,
                        repl.toString(),
                    )
                }
                // 2-statement local-var full-stack NBT copy:
                //   NbtCompound nbt = src.getNbt();
                //   if (nbt != null) { dst.setNbt(nbt.copy()); }
                // -> dst.applyChanges(src.getComponentChanges());
                for (block in cu.findAll(BlockStmt::class.java).toList()) {
                    val stmts = block.statements
                    var idx = 0
                    while (idx + 1 < stmts.size) {
                        val s0 = stmts[idx] as? ExpressionStmt
                        val vde = s0?.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr
                        val vd = vde?.variables?.singleOrNull()
                        val s1 = stmts[idx + 1] as? IfStmt
                        if (vd == null || s1 == null || s1.elseStmt.isPresent) {
                            idx++
                            continue
                        }
                        if (resolver.resolveTypeFqn(vd.type)?.replace('$', '.') != "net.minecraft.nbt.NbtCompound") {
                            idx++
                            continue
                        }
                        val initCall = vd.initializer.orElse(null)?.let(::unwrapExpr) as? MethodCallExpr
                        if (initCall == null || initCall.nameAsString != "getNbt" || initCall.arguments.isNotEmpty()) {
                            idx++
                            continue
                        }
                        val src = initCall.scope.orElse(null)
                        if (src == null || resolver.resolveExprType(src)?.replace('$', '.') != "net.minecraft.item.ItemStack") {
                            idx++
                            continue
                        }
                        val nbtVar = vd.nameAsString
                        val cond = unwrapExpr(s1.condition) as? BinaryExpr
                        val condChecksNotNull = cond != null && cond.operator == BinaryExpr.Operator.NOT_EQUALS && (
                            (unwrapExpr(cond.left) as? NameExpr)?.nameAsString == nbtVar && unwrapExpr(cond.right) is NullLiteralExpr ||
                                (unwrapExpr(cond.right) as? NameExpr)?.nameAsString == nbtVar && unwrapExpr(cond.left) is NullLiteralExpr
                            )
                        if (!condChecksNotNull) {
                            idx++
                            continue
                        }
                        val bodyStmt = (s1.thenStmt as? ExpressionStmt)
                            ?: (s1.thenStmt as? BlockStmt)?.takeIf { it.statements.size == 1 }?.statements?.get(0) as? ExpressionStmt
                        val setCall = bodyStmt?.expression as? MethodCallExpr
                        if (setCall == null || setCall.nameAsString != "setNbt" || setCall.arguments.size != 1) {
                            idx++
                            continue
                        }
                        val dst = setCall.scope.orElse(null)
                        if (dst == null || resolver.resolveExprType(dst)?.replace('$', '.') != "net.minecraft.item.ItemStack") {
                            idx++
                            continue
                        }
                        val copyArg = unwrapExpr(setCall.getArgument(0)) as? MethodCallExpr
                        val copiesNbtVar = copyArg != null && copyArg.nameAsString == "copy" && copyArg.arguments.isEmpty() &&
                            (copyArg.scope.orElse(null)?.let(::unwrapExpr) as? NameExpr)?.nameAsString == nbtVar
                        if (!copiesNbtVar) {
                            idx++
                            continue
                        }
                        val encBody = block.findAncestor(MethodDeclaration::class.java).flatMap { it.body }.orElse(block)
                        val externalUses = encBody.findAll(NameExpr::class.java).count { ne ->
                            ne.nameAsString == nbtVar && !ne.isDescendantOf(s1) && !ne.isDescendantOf(s0)
                        }
                        if (externalUses > 0) {
                            idx++
                            continue
                        }
                        val before = "$s0 $s1"
                        val repl = ExpressionStmt(parseExpr("$dst.applyChanges($src.getComponentChanges())"))
                        val line = s0.begin.map { it.line }.orElse(1)
                        s0.remove()
                        s1.replace(repl)
                        mark(
                            "fabric.h1.item-stack-components",
                            line,
                            "Migrate local-var full ItemStack NBT copy to lossless applyChanges(getComponentChanges())",
                            before,
                            repl.toString(),
                        )
                        continue
                    }
                }
            }
    }

    private fun FilePassCtx.applyComponentAndRegistryRules() {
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
            // @Mixin(<Entity subclass>) @Inject(method = "initDataTracker") (CallbackInfo)
            //   -> (DataTracker.Builder builder, CallbackInfo) + startTracking -> builder.add
            for (td in cu.findAll(TypeDeclaration::class.java).toList()) {
                val targets = resolver.resolveMixinTargets(td)
                if (targets.none { resolver.isSubtypeOrEqual(it, setOf("net.minecraft.entity.Entity")) }) continue
                for (method in td.methods) {
                    val injectAnn = method.annotations.firstOrNull {
                        it.nameAsString == "Inject" || it.nameAsString == "org.spongepowered.asm.mixin.injection.Inject"
                    } as? NormalAnnotationExpr ?: continue
                    val methodPair = injectAnn.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                    val targetLits = methodPair.value.findAll(StringLiteralExpr::class.java).filter { lit ->
                        val v = lit.value
                        v == "initDataTracker" || v == "initDataTracker()V" || v.endsWith(";initDataTracker()V")
                    }
                    if (targetLits.isEmpty()) continue
                    val pFqns = method.parameters.map { resolver.resolveTypeFqn(it.type)?.replace('$', '.') }
                    if (pFqns.any { it == "net.minecraft.entity.data.DataTracker.Builder" }) continue
                    if (pFqns != listOf("org.spongepowered.asm.mixin.injection.callback.CallbackInfo")) continue
                    val existingNames = buildSet {
                        method.parameters.forEach { add(it.nameAsString) }
                        method.body.ifPresent { body ->
                            body.findAll(NameExpr::class.java).forEach { add(it.nameAsString) }
                            body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).forEach { add(it.nameAsString) }
                        }
                    }
                    val builderName = if ("builder" !in existingNames) "builder" else "modporterBuilder"
                    for (lit in targetLits) {
                        if (lit.value.endsWith("initDataTracker()V")) {
                            lit.setString(lit.value.removeSuffix("()V") + "(Lnet/minecraft/entity/data/DataTracker\$Builder;)V")
                        }
                    }
                    method.parameters.add(
                        0,
                        Parameter(
                            com.github.javaparser.StaticJavaParser.parseType("net.minecraft.entity.data.DataTracker.Builder"),
                            builderName,
                        ),
                    )
                    method.body.ifPresent { body ->
                        for (call in body.findAll(MethodCallExpr::class.java).toList()) {
                            val sc = call.scope.orElse(null)
                            if (call.nameAsString == "startTracking" && call.arguments.size == 2 && sc != null) {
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
                    mark(
                        "fabric.h1.entity-data-tracker",
                        method.begin.map { it.line }.orElse(1),
                        "Migrate @Mixin(Entity) @Inject(initDataTracker) to 1.21.1 DataTracker.Builder",
                        "@Inject(initDataTracker)(CallbackInfo)",
                        "@Inject(initDataTracker)(DataTracker.Builder $builderName, CallbackInfo)",
                    )
                }
            }
            // Explicit fail-closed refusal: DataTracker.startTracking(...) outside Entity.initDataTracker(...)
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "startTracking" || call.arguments.size != 2) continue
                val sc = call.scope.orElse(null) ?: continue
                val td = call.findAncestor(TypeDeclaration::class.java).orElse(null)
                val inEntityOrMixin = td != null && (
                    resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.entity.Entity")) ||
                        resolver.resolveMixinTargets(td).any { resolver.isSubtypeOrEqual(it, setOf("net.minecraft.entity.Entity")) }
                    )
                val isDataTracker = resolver.resolveExprType(sc)?.replace('$', '.') == "net.minecraft.entity.data.DataTracker" ||
                    (inEntityOrMixin && ((sc is NameExpr && sc.nameAsString == "dataTracker") ||
                        (sc is FieldAccessExpr && sc.scope is ThisExpr && sc.nameAsString == "dataTracker")))
                if (!isDataTracker) continue
                refusals.add(
                    RuleRefusal(
                        "fabric.h1.entity-data-tracker",
                        file,
                        call.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] DataTracker.startTracking(...) was removed in 1.21.1 and cannot be called outside Entity.initDataTracker(DataTracker.Builder)."
                    )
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
    }

    private fun FilePassCtx.applyRecipeAndBlockMixinRules() {
            // Rule: fabric.h1.cauldron-behavior
            // CauldronBehavior.interact(...) return type changed from ActionResult -> ItemActionResult in 1.21.1,
            // and CauldronBehavior.*_CAULDRON_BEHAVIOR changed from Map<Item, CauldronBehavior> to CauldronBehaviorMap (.map()).
            if (sdk.targetIndex?.hasClass("net.minecraft.util.ItemActionResult") != false) {
                fun convertCauldronReturn(expr: Expression): Expression? {
                    val u = unwrapExpr(expr)
                    if (u is FieldAccessExpr) {
                        val sc = resolver.resolveStaticTypeExpr(u.scope)?.replace('$', '.')
                        if (sc == "net.minecraft.util.ActionResult") {
                            val mapped = when (u.nameAsString) {
                                "PASS" -> "net.minecraft.util.ItemActionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION"
                                "SUCCESS" -> "net.minecraft.util.ItemActionResult.SUCCESS"
                                "CONSUME" -> "net.minecraft.util.ItemActionResult.CONSUME"
                                "CONSUME_PARTIAL" -> "net.minecraft.util.ItemActionResult.CONSUME_PARTIAL"
                                "FAIL" -> "net.minecraft.util.ItemActionResult.FAIL"
                                else -> null
                            }
                            if (mapped != null) return parseExpr(mapped)
                        }
                    }
                    if (u is MethodCallExpr && u.nameAsString == "success" && u.arguments.size == 1) {
                        val sc = u.scope.orElse(null)?.let { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }
                        if (sc == "net.minecraft.util.ActionResult") {
                            return parseExpr("net.minecraft.util.ItemActionResult.success(${u.getArgument(0)})")
                        }
                    }
                    val exprFqn = resolver.resolveExprType(u)?.replace('$', '.')
                    if (exprFqn == "net.minecraft.util.ActionResult") {
                        return parseExpr(
                            "((java.util.function.Function<net.minecraft.util.ActionResult, net.minecraft.util.ItemActionResult>) modporterRes -> {" +
                                " if (modporterRes == net.minecraft.util.ActionResult.SUCCESS) return net.minecraft.util.ItemActionResult.SUCCESS;" +
                                " if (modporterRes == net.minecraft.util.ActionResult.CONSUME) return net.minecraft.util.ItemActionResult.CONSUME;" +
                                " if (modporterRes == net.minecraft.util.ActionResult.CONSUME_PARTIAL) return net.minecraft.util.ItemActionResult.CONSUME_PARTIAL;" +
                                " if (modporterRes == net.minecraft.util.ActionResult.FAIL) return net.minecraft.util.ItemActionResult.FAIL;" +
                                " return net.minecraft.util.ItemActionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;" +
                                " }).apply($expr)"
                        )
                    }
                    return null
                }
                fun isAlreadyItemActionResult(expr: Expression): Boolean {
                    val u = unwrapExpr(expr)
                    if (u is FieldAccessExpr && resolver.resolveStaticTypeExpr(u.scope)?.replace('$', '.') == "net.minecraft.util.ItemActionResult") return true
                    if (u is MethodCallExpr) {
                        val sc = u.scope.orElse(null)
                        val staticOwner = sc?.let { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }
                        if (staticOwner == "net.minecraft.util.ItemActionResult") return true
                        if (staticOwner == "net.minecraft.block.cauldron.CauldronBehavior" &&
                            u.nameAsString in setOf("emptyCauldron", "fillCauldron")
                        ) return true
                        if (u.nameAsString == "interact" && u.arguments.size == 6 && sc != null) {
                            val scType = resolver.resolveExprType(sc)?.replace('$', '.')
                            if (scType != null && resolver.isSubtypeOrEqual(scType, setOf("net.minecraft.block.cauldron.CauldronBehavior"))) {
                                return true
                            }
                        }
                    }
                    return resolver.resolveExprType(u)?.replace('$', '.') == "net.minecraft.util.ItemActionResult"
                }
                for (lambda in cu.findAll(LambdaExpr::class.java).toList()) {
                    if (lambda.parameters.size != 6) continue
                    if (resolver.resolveLambdaFunctionalInterface(lambda) != "net.minecraft.block.cauldron.CauldronBehavior") continue
                    val exprBody = lambda.expressionBody.orElse(null)
                    if (exprBody != null) {
                        if (isAlreadyItemActionResult(exprBody)) continue
                        val conv = convertCauldronReturn(exprBody)
                        if (conv != null) {
                            val before = exprBody.toString()
                            exprBody.replace(conv)
                            mark(
                                "fabric.h1.cauldron-behavior",
                                lambda.begin.map { it.line }.orElse(1),
                                "Migrate CauldronBehavior lambda return from ActionResult to 1.21.1 ItemActionResult",
                                before,
                                conv.toString(),
                            )
                        } else {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.cauldron-behavior",
                                    file,
                                    lambda.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] CauldronBehavior lambda returns unprovable expression '$exprBody'; cannot safely migrate ActionResult to ItemActionResult."
                                )
                            )
                        }
                        continue
                    }
                    val directReturns = lambda.body.findAll(ReturnStmt::class.java).filter { ret ->
                        var cur = ret.parentNode.orElse(null)
                        var own = true
                        while (cur != null && cur !== lambda) {
                            if (cur is LambdaExpr || cur is MethodDeclaration || cur is TypeDeclaration<*>) {
                                own = false
                                break
                            }
                            cur = cur.parentNode.orElse(null)
                        }
                        own
                    }
                    if (directReturns.isEmpty()) continue
                    if (directReturns.all { it.expression.map(::isAlreadyItemActionResult).orElse(false) }) continue
                    val planned = directReturns.map { ret ->
                        val e = ret.expression.orElse(null)
                        when {
                            e == null -> ret to null
                            isAlreadyItemActionResult(e) -> ret to e
                            else -> ret to convertCauldronReturn(e)
                        }
                    }
                    if (planned.any { it.second == null }) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.cauldron-behavior",
                                file,
                                lambda.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] CauldronBehavior lambda has unprovable return expression; cannot safely migrate ActionResult to ItemActionResult."
                            )
                        )
                        continue
                    }
                    var changedReturns = 0
                    for ((ret, conv) in planned) {
                        if (conv != null && ret.expression.orElse(null) !== conv) {
                            ret.setExpression(conv)
                            changedReturns++
                        }
                    }
                    if (changedReturns > 0) {
                        mark(
                            "fabric.h1.cauldron-behavior",
                            lambda.begin.map { it.line }.orElse(1),
                            "Migrate CauldronBehavior lambda return(s) from ActionResult to 1.21.1 ItemActionResult",
                            "ActionResult",
                            "ItemActionResult",
                        )
                    }
                }
                for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
                    if (method.nameAsString != "interact" || method.parameters.size != 6) continue
                    if (resolver.resolveTypeFqn(method.type)?.replace('$', '.') != "net.minecraft.util.ActionResult") continue
                    val td = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                    if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.block.cauldron.CauldronBehavior"))) continue
                    val body = method.body.orElse(null) ?: continue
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
                    val planned = directReturns.map { ret ->
                        val e = ret.expression.orElse(null)
                        when {
                            e == null -> ret to null
                            isAlreadyItemActionResult(e) -> ret to e
                            else -> ret to convertCauldronReturn(e)
                        }
                    }
                    if (planned.any { it.second == null }) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.cauldron-behavior",
                                file,
                                method.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] CauldronBehavior.interact override has unprovable return expression; cannot safely migrate to ItemActionResult."
                            )
                        )
                        continue
                    }
                    method.setType(com.github.javaparser.StaticJavaParser.parseType("net.minecraft.util.ItemActionResult"))
                    for ((ret, conv) in planned) {
                        if (conv != null && ret.expression.orElse(null) !== conv) ret.setExpression(conv)
                    }
                    mark(
                        "fabric.h1.cauldron-behavior",
                        method.begin.map { it.line }.orElse(1),
                        "Migrate CauldronBehavior.interact override return type from ActionResult to ItemActionResult",
                        "ActionResult interact(...)",
                        "ItemActionResult interact(...)",
                    )
                }
                val cauldronMapFields = setOf(
                    "EMPTY_CAULDRON_BEHAVIOR",
                    "WATER_CAULDRON_BEHAVIOR",
                    "LAVA_CAULDRON_BEHAVIOR",
                    "POWDER_SNOW_CAULDRON_BEHAVIOR",
                )
                val mapOps = setOf("put", "get", "containsKey", "remove", "putAll", "entrySet", "keySet", "values", "clear")
                val staticImportedCauldronFields = buildSet {
                    for (imp in cu.imports) {
                        if (!imp.isStatic) continue
                        val raw = imp.nameAsString
                        if (imp.isAsterisk && raw == "net.minecraft.block.cauldron.CauldronBehavior") {
                            addAll(cauldronMapFields)
                        } else if (!imp.isAsterisk && raw.startsWith("net.minecraft.block.cauldron.CauldronBehavior.")) {
                            val fn = raw.substringAfterLast('.')
                            if (fn in cauldronMapFields) add(fn)
                        }
                    }
                }
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString !in mapOps) continue
                    val sc = mc.scope.orElse(null) ?: continue
                    val fieldName: String? = when (sc) {
                        is FieldAccessExpr -> if (sc.nameAsString in cauldronMapFields &&
                            resolver.resolveStaticTypeExpr(sc.scope)?.replace('$', '.') == "net.minecraft.block.cauldron.CauldronBehavior"
                        ) sc.nameAsString else null
                        is NameExpr -> if (sc.nameAsString in staticImportedCauldronFields) sc.nameAsString else null
                        else -> null
                    }
                    if (fieldName == null) continue
                    val before = mc.toString()
                    mc.setScope(MethodCallExpr(sc.clone(), "map"))
                    mark(
                        "fabric.h1.cauldron-behavior",
                        mc.begin.map { it.line }.orElse(1),
                        "Access 1.21.1 CauldronBehavior.$fieldName.map() before Map.${mc.nameAsString}",
                        before,
                        mc.toString(),
                    )
                }
                // @Mixin(AbstractCauldronBlock.class) @Inject(method = "onUse") -> onUseWithItem(ItemStack, ..., CIR<ItemActionResult>)
                for (td in cu.findAll(TypeDeclaration::class.java).toList()) {
                    val targets = resolver.resolveMixinTargets(td)
                    if ("net.minecraft.block.AbstractCauldronBlock" !in targets) continue
                    for (m in td.methods) {
                        if (m.parameters.size != 7) continue
                        val pFqns = m.parameters.map { resolver.resolveTypeFqn(it.type)?.replace('$', '.') }
                        if (pFqns != listOf(
                                "net.minecraft.block.BlockState",
                                "net.minecraft.world.World",
                                "net.minecraft.util.math.BlockPos",
                                "net.minecraft.entity.player.PlayerEntity",
                                "net.minecraft.util.Hand",
                                "net.minecraft.util.hit.BlockHitResult",
                                "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable",
                            )
                        ) continue
                        val cirType = m.parameters[6].type as? ClassOrInterfaceType ?: continue
                        val cirArgs = cirType.typeArguments.orElse(null) ?: continue
                        if (cirArgs.size != 1 || resolver.resolveTypeFqn(cirArgs[0])?.replace('$', '.') != "net.minecraft.util.ActionResult") continue
                        val injectAnn = m.annotations.firstOrNull {
                            it.nameAsString == "Inject" || it.nameAsString == "org.spongepowered.asm.mixin.injection.Inject"
                        } as? NormalAnnotationExpr ?: continue
                        val methodPair = injectAnn.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                        val methodLits = methodPair.value.findAll(StringLiteralExpr::class.java)
                        val onUseLits = methodLits.filter { it.value == "onUse" }
                        if (onUseLits.isEmpty()) continue
                        for (lit in onUseLits) lit.setString("onUseWithItem")
                        val existingNames = m.parameters.map { it.nameAsString }.toSet()
                        val stackParam = if ("modporterStack" !in existingNames) "modporterStack" else "modporterUseStack"
                        m.parameters.add(0, Parameter(com.github.javaparser.StaticJavaParser.parseType("net.minecraft.item.ItemStack"), stackParam))
                        cirType.setTypeArguments(NodeList(com.github.javaparser.StaticJavaParser.parseType("net.minecraft.util.ItemActionResult")))
                        val cirName = m.parameters[7].nameAsString
                        m.body.ifPresent { body ->
                            for (call in body.findAll(MethodCallExpr::class.java).toList()) {
                                if (call.nameAsString == "setReturnValue" && call.arguments.size == 1 &&
                                    call.scope.map { it.toString() == cirName }.orElse(false)
                                ) {
                                    val arg = call.getArgument(0)
                                    if (!isAlreadyItemActionResult(arg)) {
                                        val conv = convertCauldronReturn(arg)
                                        if (conv != null) call.setArgument(0, conv)
                                    }
                                }
                            }
                        }
                        mark(
                            "fabric.h1.cauldron-behavior",
                            m.begin.map { it.line }.orElse(1),
                            "Migrate @Mixin(AbstractCauldronBlock) @Inject(onUse) to 1.21.1 onUseWithItem returning ItemActionResult",
                            "@Inject(onUse) CIR<ActionResult>",
                            "@Inject(onUseWithItem) CIR<ItemActionResult>",
                        )
                    }
                }
            }

            // Rule: fabric.h1.block-with-entity-ticker
            // BlockWithEntity.checkType(givenType, expectedType, ticker) -> validateTicker(...)
            if (sdk.targetIndex?.hasMethod("net.minecraft.block.BlockWithEntity", "validateTicker") != false) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "checkType" || mc.arguments.size != 3) continue
                    val sc = mc.scope.orElse(null)
                    val isBwe = when (sc) {
                        null, is ThisExpr, is SuperExpr -> {
                            val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                            td != null && resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.block.BlockWithEntity"))
                        }
                        else -> resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == "net.minecraft.block.BlockWithEntity"
                    }
                    if (!isBwe) continue
                    val before = mc.toString()
                    mc.setName("validateTicker")
                    mark(
                        "fabric.h1.block-with-entity-ticker",
                        mc.begin.map { it.line }.orElse(1),
                        "Rename BlockWithEntity.checkType to 1.21.1 validateTicker",
                        before,
                        mc.toString(),
                    )
                }
            }

            // Rule: fabric.h1.shulker-bounding-box
            // ShulkerEntity.calculateBoundingBox(Direction, float[, float]) -> calculateBoundingBox(1.0F, Direction, float[, float])
            if (sdk.targetIndex?.hasMethod(
                    "net.minecraft.entity.mob.ShulkerEntity",
                    "calculateBoundingBox",
                    "(FLnet/minecraft/util/math/Direction;FF)Lnet/minecraft/util/math/Box;",
                ) != false
            ) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "calculateBoundingBox" || mc.arguments.size !in 2..3) continue
                    val sc = mc.scope.orElse(null) ?: continue
                    if (resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') != "net.minecraft.entity.mob.ShulkerEntity") continue
                    val arg0Fqn = resolver.resolveExprType(mc.getArgument(0))?.replace('$', '.')
                    if (arg0Fqn != "net.minecraft.util.math.Direction") continue
                    val before = mc.toString()
                    mc.arguments.add(0, parseExpr("1.0F"))
                    mark(
                        "fabric.h1.shulker-bounding-box",
                        mc.begin.map { it.line }.orElse(1),
                        "Prepend default 1.0F scale argument to ShulkerEntity.calculateBoundingBox for 1.21.1",
                        before,
                        mc.toString(),
                    )
                }
            }

            // Rule: fabric.h1.item-stack-damage
            // ItemStack.damage(amount, entity, p -> p.sendToolBreakStatus(hand)) -> ItemStack.damage(amount, entity, LivingEntity.getSlotForHand(hand))
            // ItemStack.damage(amount, entity, p -> p.sendEquipmentBreakStatus(slot)) -> ItemStack.damage(amount, entity, slot)
            if (sdk.targetIndex?.hasMethod(
                    "net.minecraft.item.ItemStack",
                    "damage",
                    "(ILnet/minecraft/entity/LivingEntity;Lnet/minecraft/entity/EquipmentSlot;)V",
                ) != false
            ) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "damage" || mc.arguments.size != 3) continue
                    val sc = mc.scope.orElse(null) ?: continue
                    if (resolver.resolveExprType(sc)?.replace('$', '.') != "net.minecraft.item.ItemStack") continue
                    val cb = unwrapExpr(mc.getArgument(2)) as? LambdaExpr ?: continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    if (cb.parameters.size != 1) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.item-stack-damage",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] ItemStack.damage 1.20.1 break callback lambda has unexpected arity (${cb.parameters.size}); cannot map to 1.21.1 EquipmentSlot."
                            )
                        )
                        continue
                    }
                    val pName = cb.parameters[0].nameAsString
                    val singleCall: MethodCallExpr? = when {
                        cb.expressionBody.isPresent -> unwrapExpr(cb.expressionBody.get()) as? MethodCallExpr
                        cb.body is BlockStmt && (cb.body as BlockStmt).statements.size == 1 ->
                            ((cb.body as BlockStmt).statements[0] as? ExpressionStmt)?.expression?.let(::unwrapExpr) as? MethodCallExpr
                        else -> null
                    }
                    val matchesParamScope = singleCall != null &&
                        (singleCall.scope.orElse(null)?.let(::unwrapExpr) as? NameExpr)?.nameAsString == pName
                    if (matchesParamScope && singleCall!!.nameAsString == "sendToolBreakStatus" && singleCall.arguments.size == 1) {
                        val handExpr = singleCall.getArgument(0)
                        val before = mc.toString()
                        mc.setArgument(2, parseExpr("net.minecraft.entity.LivingEntity.getSlotForHand($handExpr)"))
                        mark(
                            "fabric.h1.item-stack-damage",
                            line,
                            "Migrate ItemStack.damage break callback sendToolBreakStatus(hand) to 1.21.1 LivingEntity.getSlotForHand(hand)",
                            before,
                            mc.toString(),
                        )
                    } else if (matchesParamScope && singleCall!!.nameAsString == "sendEquipmentBreakStatus" && singleCall.arguments.size == 1) {
                        val slotExpr = singleCall.getArgument(0)
                        val before = mc.toString()
                        mc.setArgument(2, slotExpr.clone())
                        mark(
                            "fabric.h1.item-stack-damage",
                            line,
                            "Migrate ItemStack.damage break callback sendEquipmentBreakStatus(slot) to 1.21.1 EquipmentSlot argument",
                            before,
                            mc.toString(),
                        )
                    } else {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.item-stack-damage",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] ItemStack.damage 1.20.1 callback '$cb' performs custom side effects beyond sendToolBreakStatus/sendEquipmentBreakStatus and cannot map losslessly to EquipmentSlot."
                            )
                        )
                    }
                }
            }

            // Rule: fabric.h1.flowable-fluid
            // FlowableFluid.getFlowSpeed(WorldView) -> getMaxFlowDistance(WorldView)
            if (sdk.targetIndex?.hasMethod("net.minecraft.fluid.FlowableFluid", "getMaxFlowDistance") != false) {
                for (m in cu.findAll(MethodDeclaration::class.java).toList()) {
                    if (m.nameAsString != "getFlowSpeed" || m.parameters.size != 1) continue
                    if (m.type.asString() != "int") continue
                    if (resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.') != "net.minecraft.world.WorldView") continue
                    val td = m.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                    if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.fluid.FlowableFluid"))) continue
                    m.setName("getMaxFlowDistance")
                    mark(
                        "fabric.h1.flowable-fluid",
                        m.begin.map { it.line }.orElse(1),
                        "Rename FlowableFluid.getFlowSpeed(WorldView) override to 1.21.1 getMaxFlowDistance(WorldView)",
                        "getFlowSpeed(WorldView)",
                        "getMaxFlowDistance(WorldView)",
                    )
                }
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "getFlowSpeed" || mc.arguments.size != 1) continue
                    val sc = mc.scope.orElse(null)
                    val isFluid = when (sc) {
                        null, is ThisExpr, is SuperExpr -> {
                            val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                            td != null && resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.fluid.FlowableFluid"))
                        }
                        else -> resolver.resolveExprType(sc)?.replace('$', '.')
                            ?.let { resolver.isSubtypeOrEqual(it, setOf("net.minecraft.fluid.FlowableFluid")) } == true
                    }
                    if (!isFluid) continue
                    val before = mc.toString()
                    mc.setName("getMaxFlowDistance")
                    mark(
                        "fabric.h1.flowable-fluid",
                        mc.begin.map { it.line }.orElse(1),
                        "Rename FlowableFluid.getFlowSpeed call to 1.21.1 getMaxFlowDistance",
                        before,
                        mc.toString(),
                    )
                }
            }

            // Rule: fabric.h1.recipe-codec-api
            // 1.20.1 -> 1.21.1 CraftingRecipe / SpecialCraftingRecipe / ShapedRecipe / RecipeSerializer:
            //   - SpecialCraftingRecipe(Identifier, CraftingRecipeCategory) -> (CraftingRecipeCategory)
            //   - matches(RecipeInputInventory, World) -> matches(CraftingRecipeInput, World)
            //   - craft(RecipeInputInventory, DynamicRegistryManager) -> craft(CraftingRecipeInput, RegistryWrapper.WrapperLookup)
            //   - Zero-field ShapedRecipe subclass constructors + RecipeSerializer<Sub> -> ShapedRecipe.Serializer.CODEC/PACKET_CODEC.xmap(...)
            //   - @Mixin(CraftingRecipe subclass) @Inject("matches"/"craft") RecipeInputInventory -> CraftingRecipeInput
            //   - Explicit fail-closed refusal on unsupported RecipeSerializer<T> or mutated RecipeInputInventory
            if (sdk.targetIndex?.hasClass("net.minecraft.recipe.input.CraftingRecipeInput") != false &&
                sdk.targetIndex?.hasClass("net.minecraft.recipe.RawShapedRecipe") != false &&
                sdk.targetIndex?.hasMethod("net.minecraft.recipe.RecipeSerializer", "codec") != false &&
                sdk.targetIndex?.hasMethod("net.minecraft.recipe.RecipeSerializer", "packetCodec") != false
            ) {
                val allowedCraftingInputMethods = setOf(
                    "size", "getStack", "isEmpty", "getWidth", "getHeight",
                    "getStacks", "getStackCount", "getRecipeMatcher", "equals", "hashCode", "toString",
                )
                val standardShapedJsonKeys = setOf("group", "category", "key", "pattern", "result", "show_notification")

                fun migrateCraftingInputMethod(m: MethodDeclaration, invIdx: Int, regIdx: Int?): Boolean {
                    val invParam = m.parameters[invIdx]
                    if (resolver.resolveTypeFqn(invParam.type)?.replace('$', '.') != "net.minecraft.inventory.RecipeInputInventory") return false
                    if (regIdx != null && resolver.resolveTypeFqn(m.parameters[regIdx].type)?.replace('$', '.') != "net.minecraft.registry.DynamicRegistryManager") {
                        return false
                    }
                    val invName = invParam.nameAsString
                    val body = m.body.orElse(null) ?: return false
                    val line = m.begin.map { it.line }.orElse(1)
                    val invCalls = body.findAll(MethodCallExpr::class.java).filter { call ->
                        (call.scope.orElse(null)?.let(::unwrapExpr) as? NameExpr)?.nameAsString == invName
                    }
                    val badInvCalls = invCalls.filter { it.nameAsString !in allowedCraftingInputMethods }
                    if (badInvCalls.isNotEmpty()) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.recipe-codec-api",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] Recipe method '${m.nameAsString}' invokes unsupported RecipeInputInventory method '${badInvCalls.first().nameAsString}' not present on 1.21.1 CraftingRecipeInput."
                            )
                        )
                        return false
                    }
                    // Refuse if invName escapes (passed as argument, assigned to Inventory var, returned, cast, etc.)
                    // because 1.21.1 CraftingRecipeInput does not implement net.minecraft.inventory.Inventory.
                    val escapedInvRef = body.findAll(NameExpr::class.java).firstOrNull { ne ->
                        if (ne.nameAsString != invName) return@firstOrNull false
                        // Check allowed direct scope of an allowedCraftingInputMethods call
                        var cur: com.github.javaparser.ast.Node = ne
                        while (cur.parentNode.orElse(null) is EnclosedExpr) cur = cur.parentNode.get()
                        val parent = cur.parentNode.orElse(null)
                        val isAllowedScope = parent is MethodCallExpr && parent.scope.orElse(null) === cur && parent.nameAsString in allowedCraftingInputMethods
                        val isNullCheck = parent is BinaryExpr &&
                            (parent.operator == BinaryExpr.Operator.EQUALS || parent.operator == BinaryExpr.Operator.NOT_EQUALS) &&
                            (parent.left is NullLiteralExpr || parent.right is NullLiteralExpr)
                        !isAllowedScope && !isNullCheck
                    }
                    if (escapedInvRef != null) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.recipe-codec-api",
                                file,
                                escapedInvRef.begin.map { it.line }.orElse(line),
                                "[NON_LOSSLESS_FEATURE] Recipe method '${m.nameAsString}' passes or assigns RecipeInputInventory '$invName' outside direct read-only methods; 1.21.1 CraftingRecipeInput does not implement Inventory."
                            )
                        )
                        return false
                    }
                    if (regIdx != null) {
                        val regName = m.parameters[regIdx].nameAsString
                        val directRegCalls = body.findAll(MethodCallExpr::class.java).filter { call ->
                            (call.scope.orElse(null)?.let(::unwrapExpr) as? NameExpr)?.nameAsString == regName
                        }
                        if (directRegCalls.isNotEmpty()) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.recipe-codec-api",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] Recipe method '${m.nameAsString}' invokes DynamicRegistryManager method '${directRegCalls.first().nameAsString}' directly; cannot prove lossless RegistryWrapper.WrapperLookup migration."
                                )
                            )
                            return false
                        }
                    }
                    val before = m.declarationAsString
                    val inputType = if (resolver.isSimpleNameSafeAt(
                            m,
                            "CraftingRecipeInput",
                            "net.minecraft.recipe.input.CraftingRecipeInput",
                            willImportTarget = true,
                            allowVarCollision = false,
                        )
                    ) {
                        ensureImport(cu, "net.minecraft.recipe.input.CraftingRecipeInput")
                        com.github.javaparser.StaticJavaParser.parseType("CraftingRecipeInput")
                    } else {
                        com.github.javaparser.StaticJavaParser.parseType("net.minecraft.recipe.input.CraftingRecipeInput")
                    }
                    invParam.setType(inputType)
                    for (call in invCalls) {
                        when {
                            call.nameAsString == "size" && call.arguments.isEmpty() -> call.setName("getSize")
                            call.nameAsString == "getStack" && call.arguments.size == 1 -> call.setName("getStackInSlot")
                        }
                    }
                    if (regIdx != null) {
                        m.parameters[regIdx].setType(com.github.javaparser.StaticJavaParser.parseType("net.minecraft.registry.RegistryWrapper.WrapperLookup"))
                        for (call in body.findAll(MethodCallExpr::class.java)) {
                            if (call.nameAsString == "getOutput" && call.arguments.size == 1 &&
                                (call.scope.isEmpty || call.scope.get() is ThisExpr || call.scope.get() is SuperExpr)
                            ) {
                                call.setName("getResult")
                            }
                        }
                    }
                    mark(
                        "fabric.h1.recipe-codec-api",
                        line,
                        "Migrate crafting recipe method '${m.nameAsString}' to 1.21.1 CraftingRecipeInput / WrapperLookup",
                        before,
                        m.declarationAsString,
                    )
                    return true
                }

                val migratedZeroFieldShaped = mutableMapOf<String, ClassOrInterfaceDeclaration>()

                // 1. SpecialCraftingRecipe & ShapedRecipe subclasses
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                    if (cls.isInterface) continue
                    val clsFqn = resolver.typeDeclFqn(cls)
                    val isSpecial = resolver.isSubtypeOrEqual(clsFqn, setOf("net.minecraft.recipe.SpecialCraftingRecipe"))
                    val isShaped = resolver.isSubtypeOrEqual(clsFqn, setOf("net.minecraft.recipe.ShapedRecipe"))
                    if (!isSpecial && !isShaped) continue

                    // Migrate matches & craft overrides
                    for (m in cls.methods) {
                        when {
                            m.nameAsString == "matches" && m.parameters.size == 2 &&
                                resolver.resolveTypeFqn(m.parameters[1].type)?.replace('$', '.') == "net.minecraft.world.World" ->
                                migrateCraftingInputMethod(m, invIdx = 0, regIdx = null)
                            m.nameAsString == "craft" && m.parameters.size == 2 ->
                                migrateCraftingInputMethod(m, invIdx = 0, regIdx = 1)
                        }
                    }

                    if (isSpecial) {
                        for (ctor in cls.constructors) {
                            if (ctor.parameters.size != 2) continue
                            val p0 = resolver.resolveTypeFqn(ctor.parameters[0].type)?.replace('$', '.')
                            val p1 = resolver.resolveTypeFqn(ctor.parameters[1].type)?.replace('$', '.')
                            if (p0 != "net.minecraft.util.Identifier" || p1 != "net.minecraft.recipe.book.CraftingRecipeCategory") continue
                            val superInv = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                            if (superInv.isThis || superInv.arguments.size != 2) continue
                            val idName = ctor.parameters[0].nameAsString
                            val idArg = superInv.getArgument(0)
                            val usesIdElsewhere = ctor.body.findAll(NameExpr::class.java).any { ne ->
                                ne.nameAsString == idName && ne !== idArg
                            }
                            if (usesIdElsewhere) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.recipe-codec-api",
                                        file,
                                        ctor.begin.map { it.line }.orElse(1),
                                        "[NON_LOSSLESS_FEATURE] SpecialCraftingRecipe constructor reads removed 1.20.1 Identifier parameter '$idName'."
                                    )
                                )
                                continue
                            }
                            val before = ctor.declarationAsString
                            ctor.parameters.removeAt(0)
                            superInv.arguments.removeAt(0)
                            mark(
                                "fabric.h1.recipe-codec-api",
                                ctor.begin.map { it.line }.orElse(1),
                                "Remove removed 1.20.1 Identifier parameter from SpecialCraftingRecipe subclass constructor",
                                before,
                                ctor.declarationAsString,
                            )
                        }
                    }

                    if (isShaped) {
                        val hasInstanceFields = cls.fields.any { !it.isStatic }
                        var migratedPrimary5Arg = false
                        for (ctor in cls.constructors) {
                            val pFqns = ctor.parameters.map { resolver.resolveTypeFqn(it.type)?.replace('$', '.') }
                            val is8Arg = ctor.parameters.size == 8 &&
                                pFqns[0] == "net.minecraft.util.Identifier" &&
                                (pFqns[1] == "java.lang.String" || pFqns[1] == "String") &&
                                pFqns[2] == "net.minecraft.recipe.book.CraftingRecipeCategory" &&
                                ctor.parameters[3].type.asString() == "int" &&
                                ctor.parameters[4].type.asString() == "int" &&
                                pFqns[6] == "net.minecraft.item.ItemStack" &&
                                ctor.parameters[7].type.asString() == "boolean"
                            val is7Arg = ctor.parameters.size == 7 &&
                                pFqns[0] == "net.minecraft.util.Identifier" &&
                                (pFqns[1] == "java.lang.String" || pFqns[1] == "String") &&
                                pFqns[2] == "net.minecraft.recipe.book.CraftingRecipeCategory" &&
                                ctor.parameters[3].type.asString() == "int" &&
                                ctor.parameters[4].type.asString() == "int" &&
                                pFqns[6] == "net.minecraft.item.ItemStack"
                            if (!is8Arg && !is7Arg) continue
                            val inv = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                            val idName = ctor.parameters[0].nameAsString
                            val wName = ctor.parameters[3].nameAsString
                            val hName = ctor.parameters[4].nameAsString
                            val inName = ctor.parameters[5].nameAsString
                            val extraUses = ctor.body.findAll(NameExpr::class.java).any { ne ->
                                ne.nameAsString in setOf(idName, wName, hName, inName) && !ne.isDescendantOf(inv)
                            }
                            if (extraUses) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.recipe-codec-api",
                                        file,
                                        ctor.begin.map { it.line }.orElse(1),
                                        "[NON_LOSSLESS_FEATURE] ShapedRecipe subclass constructor references legacy id/width/height/input parameters outside super/this call."
                                    )
                                )
                                continue
                            }
                            if (is8Arg && !inv.isThis && inv.arguments.size == 8) {
                                val before = ctor.declarationAsString
                                val groupP = ctor.parameters[1].clone()
                                val catP = ctor.parameters[2].clone()
                                val outP = ctor.parameters[6].clone()
                                val notifP = ctor.parameters[7].clone()
                                val rawP = Parameter(com.github.javaparser.StaticJavaParser.parseType("net.minecraft.recipe.RawShapedRecipe"), "modporterRaw")
                                ctor.setParameters(NodeList(groupP, catP, rawP, outP, notifP))
                                inv.setArguments(NodeList(inv.getArgument(1).clone(), inv.getArgument(2).clone(), NameExpr("modporterRaw"), inv.getArgument(6).clone(), inv.getArgument(7).clone()))
                                migratedPrimary5Arg = true
                                mark(
                                    "fabric.h1.recipe-codec-api",
                                    ctor.begin.map { it.line }.orElse(1),
                                    "Migrate 8-arg ShapedRecipe subclass constructor to 1.21.1 5-arg RawShapedRecipe constructor",
                                    before,
                                    ctor.declarationAsString,
                                )
                            } else if (is7Arg && inv.isThis && inv.arguments.size == 8) {
                                val before = ctor.declarationAsString
                                val groupP = ctor.parameters[1].clone()
                                val catP = ctor.parameters[2].clone()
                                val outP = ctor.parameters[6].clone()
                                val rawP = Parameter(com.github.javaparser.StaticJavaParser.parseType("net.minecraft.recipe.RawShapedRecipe"), "modporterRaw")
                                ctor.setParameters(NodeList(groupP, catP, rawP, outP))
                                inv.setArguments(NodeList(inv.getArgument(1).clone(), inv.getArgument(2).clone(), NameExpr("modporterRaw"), inv.getArgument(6).clone(), inv.getArgument(7).clone()))
                                mark(
                                    "fabric.h1.recipe-codec-api",
                                    ctor.begin.map { it.line }.orElse(1),
                                    "Migrate 7-arg ShapedRecipe subclass constructor to 1.21.1 4-arg RawShapedRecipe constructor",
                                    before,
                                    ctor.declarationAsString,
                                )
                            }
                        }
                        if (!hasInstanceFields && migratedPrimary5Arg) {
                            migratedZeroFieldShaped[clsFqn] = cls
                        }
                    }
                }

                // 2. RecipeSerializer<T> implementations
                for (serCls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                    if (serCls.isInterface) continue
                    val serIface = serCls.implementedTypes.firstOrNull {
                        resolver.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.recipe.RecipeSerializer"
                    } ?: continue
                    val hasCodec = serCls.methods.any { it.nameAsString == "codec" && it.parameters.isEmpty() }
                    val hasPacketCodec = serCls.methods.any { it.nameAsString == "packetCodec" && it.parameters.isEmpty() }
                    if (hasCodec && hasPacketCodec) continue
                    val legacyReads = serCls.methods.filter { m ->
                        (m.nameAsString == "read" && m.parameters.size == 2) ||
                            (m.nameAsString == "write" && m.parameters.size == 2)
                    }
                    if (legacyReads.isEmpty()) continue
                    val line = serCls.begin.map { it.line }.orElse(1)
                    val tArg = serIface.typeArguments.orElse(null)?.singleOrNull()
                    val targetRecipeFqn = tArg?.let { resolver.resolveTypeFqn(it)?.replace('$', '.') }
                    val subCls = targetRecipeFqn?.let { migratedZeroFieldShaped[it] }
                    if (subCls == null || serCls.fields.any { !it.isStatic }) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.recipe-codec-api",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] RecipeSerializer<${targetRecipeFqn ?: "?"}> cannot be automatically migrated to 1.21.1 MapCodec + PacketCodec; only stateless zero-field ShapedRecipe subclass serializers are proven lossless."
                            )
                        )
                        continue
                    }
                    val jsonReadMethod = legacyReads.firstOrNull { m ->
                        m.nameAsString == "read" && resolver.resolveTypeFqn(m.parameters[1].type)?.replace('$', '.') == "com.google.gson.JsonObject"
                    }
                    val bufReadMethod = legacyReads.firstOrNull { m ->
                        m.nameAsString == "read" && resolver.resolveTypeFqn(m.parameters[1].type)?.replace('$', '.') == "net.minecraft.network.PacketByteBuf"
                    }
                    val bufWriteMethod = legacyReads.firstOrNull { m ->
                        m.nameAsString == "write" && resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.') == "net.minecraft.network.PacketByteBuf"
                    }
                    var serializerRefusalReason: String? = null
                    // 2a. Check JsonObject read for custom JSON keys via JsonHelper (get*/has*) or direct Gson (get/has/getAs*/entrySet/keySet/asMap) or non-literal keys
                    if (jsonReadMethod != null) {
                        val jsonParam = jsonReadMethod.parameters[1].nameAsString
                        val jBody = jsonReadMethod.body.orElse(null)
                        if (jBody != null) {
                            for (call in jBody.findAll(MethodCallExpr::class.java)) {
                                val scStr = call.scope.orElse(null)?.toString()?.substringAfterLast('.')
                                val isJsonHelperCall = scStr == "JsonHelper" &&
                                    (call.nameAsString.startsWith("get") || call.nameAsString.startsWith("has")) &&
                                    call.arguments.size >= 2
                                if (isJsonHelperCall) {
                                    val keyLit = unwrapExpr(call.getArgument(1)) as? StringLiteralExpr
                                    if (keyLit == null) {
                                        serializerRefusalReason = "reads non-literal JSON key '${call.getArgument(1)}' via JsonHelper.${call.nameAsString}"
                                        break
                                    }
                                    if (keyLit.value !in standardShapedJsonKeys) {
                                        serializerRefusalReason = "reads custom JSON key '${keyLit.value}' via JsonHelper.${call.nameAsString}"
                                        break
                                    }
                                }
                                val isDirectGsonCall = (call.scope.orElse(null)?.let(::unwrapExpr) as? NameExpr)?.nameAsString == jsonParam
                                if (isDirectGsonCall) {
                                    when {
                                        call.nameAsString in setOf("get", "has", "getAsJsonPrimitive", "getAsJsonObject", "getAsJsonArray", "remove") && call.arguments.size == 1 -> {
                                            val keyLit = unwrapExpr(call.getArgument(0)) as? StringLiteralExpr
                                            if (keyLit == null) {
                                                serializerRefusalReason = "reads non-literal JSON key '${call.getArgument(0)}' via $jsonParam.${call.nameAsString}"
                                                break
                                            }
                                            if (keyLit.value !in standardShapedJsonKeys) {
                                                serializerRefusalReason = "reads custom JSON key '${keyLit.value}' via $jsonParam.${call.nameAsString}"
                                                break
                                            }
                                        }
                                        call.nameAsString in setOf("entrySet", "keySet", "asMap", "size", "isEmpty") -> {
                                            serializerRefusalReason = "inspects arbitrary JsonObject structure via $jsonParam.${call.nameAsString}()"
                                            break
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // 2b. Check PacketByteBuf read/write for extra non-standard packet fields
                    val allowedBufReads = setOf("readVarInt", "readString", "readEnumConstant", "readItemStack", "readBoolean")
                    val allowedBufWrites = setOf("writeVarInt", "writeString", "writeEnumConstant", "writeItemStack", "writeBoolean")
                    if (serializerRefusalReason == null && bufReadMethod != null) {
                        val bufParam = bufReadMethod.parameters[1].nameAsString
                        val bBody = bufReadMethod.body.orElse(null)
                        if (bBody != null) {
                            val delegatesToShaped = bBody.findAll(MethodCallExpr::class.java).any {
                                it.nameAsString == "read" && it.scope.map { s -> s.toString().contains("SHAPED") }.orElse(false)
                            }
                            val bufCalls = bBody.findAll(MethodCallExpr::class.java).filter {
                                (it.scope.orElse(null)?.let(::unwrapExpr) as? NameExpr)?.nameAsString == bufParam &&
                                    it.nameAsString.startsWith("read")
                            }
                            if (delegatesToShaped && bufCalls.isNotEmpty()) {
                                serializerRefusalReason = "reads extra PacketByteBuf field(s) (${bufCalls.first().nameAsString}) beyond delegated ShapedRecipe.Serializer"
                            } else if (bufCalls.any { it.nameAsString !in allowedBufReads } || bufCalls.size > 6) {
                                serializerRefusalReason = "reads non-standard PacketByteBuf field(s) (${bufCalls.map { it.nameAsString }}); cannot delegate to ShapedRecipe.Serializer.PACKET_CODEC"
                            }
                        }
                    }
                    if (serializerRefusalReason == null && bufWriteMethod != null) {
                        val bufParam = bufWriteMethod.parameters[0].nameAsString
                        val wBody = bufWriteMethod.body.orElse(null)
                        if (wBody != null) {
                            val delegatesToShaped = wBody.findAll(MethodCallExpr::class.java).any {
                                it.nameAsString == "write" && it.scope.map { s -> s.toString().contains("SHAPED") }.orElse(false)
                            }
                            val bufCalls = wBody.findAll(MethodCallExpr::class.java).filter {
                                (it.scope.orElse(null)?.let(::unwrapExpr) as? NameExpr)?.nameAsString == bufParam &&
                                    it.nameAsString.startsWith("write")
                            }
                            if (delegatesToShaped && bufCalls.isNotEmpty()) {
                                serializerRefusalReason = "writes extra PacketByteBuf field(s) (${bufCalls.first().nameAsString}) beyond delegated ShapedRecipe.Serializer"
                            } else if (bufCalls.any { it.nameAsString !in allowedBufWrites } || bufCalls.size > 6) {
                                serializerRefusalReason = "writes non-standard PacketByteBuf field(s) (${bufCalls.map { it.nameAsString }}); cannot delegate to ShapedRecipe.Serializer.PACKET_CODEC"
                            }
                        }
                    }
                    if (serializerRefusalReason != null) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.recipe-codec-api",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] RecipeSerializer<${subCls.nameAsString}> $serializerRefusalReason; cannot delegate to ShapedRecipe.Serializer."
                            )
                        )
                        continue
                    }
                    val subTypeRef = targetRecipeFqn
                    for (m in legacyReads) m.remove()
                    serCls.addMember(
                        com.github.javaparser.StaticJavaParser.parseBodyDeclaration(
                            "public static final com.mojang.serialization.MapCodec<$subTypeRef> CODEC = " +
                                "net.minecraft.recipe.ShapedRecipe.Serializer.CODEC.xmap(" +
                                "modporterR -> new $subTypeRef(modporterR.getGroup(), modporterR.getCategory(), " +
                                "new net.minecraft.recipe.RawShapedRecipe(modporterR.getWidth(), modporterR.getHeight(), modporterR.getIngredients(), java.util.Optional.empty()), " +
                                "modporterR.getResult(null), modporterR.showNotification()), modporterR -> modporterR);"
                        )
                    )
                    serCls.addMember(
                        com.github.javaparser.StaticJavaParser.parseBodyDeclaration(
                            "public static final net.minecraft.network.codec.PacketCodec<net.minecraft.network.RegistryByteBuf, $subTypeRef> PACKET_CODEC = " +
                                "net.minecraft.recipe.ShapedRecipe.Serializer.PACKET_CODEC.xmap(" +
                                "modporterR -> new $subTypeRef(modporterR.getGroup(), modporterR.getCategory(), " +
                                "new net.minecraft.recipe.RawShapedRecipe(modporterR.getWidth(), modporterR.getHeight(), modporterR.getIngredients(), java.util.Optional.empty()), " +
                                "modporterR.getResult(null), modporterR.showNotification()), modporterR -> modporterR);"
                        )
                    )
                    serCls.addMember(
                        com.github.javaparser.StaticJavaParser.parseBodyDeclaration(
                            "@Override public com.mojang.serialization.MapCodec<$subTypeRef> codec() { return CODEC; }"
                        )
                    )
                    serCls.addMember(
                        com.github.javaparser.StaticJavaParser.parseBodyDeclaration(
                            "@Override public net.minecraft.network.codec.PacketCodec<net.minecraft.network.RegistryByteBuf, $subTypeRef> packetCodec() { return PACKET_CODEC; }"
                        )
                    )
                    migratedShapedSerializerFqns.add(resolver.typeDeclFqn(serCls).replace('$', '.'))
                    mark(
                        "fabric.h1.recipe-codec-api",
                        line,
                        "Migrate stateless ShapedRecipe subclass RecipeSerializer<$subTypeRef> to 1.21.1 MapCodec + PacketCodec delegating via ShapedRecipe.Serializer",
                        "RecipeSerializer.read/write",
                        "ShapedRecipe.Serializer.CODEC/PACKET_CODEC.xmap",
                    )

                    // Clean up dead non-public static JSON/packet parsing helpers on subCls referencing deleted 1.20.1 APIs
                    val deadApiNames = setOf("fromJson", "fromPacket", "outputFromJson")
                    for (helper in subCls.methods.toList()) {
                        if (!helper.isStatic || helper.isPublic || helper.isProtected) continue
                        val callsDeadApi = helper.body.map { b ->
                            b.findAll(MethodCallExpr::class.java).any { it.nameAsString in deadApiNames }
                        }.orElse(false)
                        if (!callsDeadApi) continue
                        val hName = helper.nameAsString
                        val hasAnyCaller = parsed.values.any { otherCu ->
                            otherCu.findAll(MethodCallExpr::class.java).any { call ->
                                call.nameAsString == hName && !call.isDescendantOf(helper)
                            }
                        }
                        if (!hasAnyCaller) {
                            helper.remove()
                            mark(
                                "fabric.h1.recipe-codec-api",
                                helper.begin.map { it.line }.orElse(1),
                                "Remove dead 1.20.1 static JSON parser helper '$hName' superseded by ShapedRecipe.Serializer.CODEC",
                                hName,
                                "(removed)",
                            )
                        }
                    }
                }

                // 3. @Mixin(CraftingRecipe subclass) @Inject("matches"/"craft") RecipeInputInventory -> CraftingRecipeInput
                for (td in cu.findAll(TypeDeclaration::class.java).toList()) {
                    val targets = resolver.resolveMixinTargets(td)
                    if (targets.none { resolver.isSubtypeOrEqual(it, setOf("net.minecraft.recipe.CraftingRecipe")) }) continue
                    for (m in td.methods) {
                        val injectAnn = m.annotations.firstOrNull {
                            it.nameAsString == "Inject" || it.nameAsString == "org.spongepowered.asm.mixin.injection.Inject"
                        } as? NormalAnnotationExpr ?: continue
                        val methodLits = injectAnn.pairs.firstOrNull { it.nameAsString == "method" }
                            ?.value?.findAll(StringLiteralExpr::class.java)?.map { it.value }.orEmpty()
                        if (methodLits.any { it == "matches" } && m.parameters.size == 3 &&
                            resolver.resolveTypeFqn(m.parameters[1].type)?.replace('$', '.') == "net.minecraft.world.World"
                        ) {
                            migrateCraftingInputMethod(m, invIdx = 0, regIdx = null)
                        } else if (methodLits.any { it == "craft" } && m.parameters.size == 3) {
                            migrateCraftingInputMethod(m, invIdx = 0, regIdx = 1)
                        }
                    }
                }
            }

            // Rule: fabric.h1.fabric-datagen
            // Fabric API 1.20.1 -> 1.21.1 DataGen:
            //   FabricLanguageProvider(FabricDataOutput[, String]) -> (..., CompletableFuture<RegistryWrapper.WrapperLookup>)
            //   FabricLanguageProvider.generateTranslations(TranslationBuilder) -> (RegistryWrapper.WrapperLookup, TranslationBuilder)
            //   FabricRecipeProvider(FabricDataOutput) -> (FabricDataOutput, CompletableFuture<RegistryWrapper.WrapperLookup>)
            //   FabricRecipeProvider.generate(Consumer<RecipeJsonProvider>) -> generate(RecipeExporter)
            //   FabricBlockLootTableProvider(FabricDataOutput) -> (FabricDataOutput, CompletableFuture<RegistryWrapper.WrapperLookup>)
            if (sdk.targetIndex?.hasClass("net.minecraft.data.server.recipe.RecipeExporter") != false) {
                var removedRecipeJsonProviderUse = false
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                    val clsFqn = resolver.typeDeclFqn(cls)
                    val isLangProv = resolver.isSubtypeOrEqual(clsFqn, setOf("net.fabricmc.fabric.api.datagen.v1.provider.FabricLanguageProvider"))
                    val isRecipeProv = resolver.isSubtypeOrEqual(clsFqn, setOf("net.fabricmc.fabric.api.datagen.v1.provider.FabricRecipeProvider"))
                    val isBlockLootProv = resolver.isSubtypeOrEqual(clsFqn, setOf("net.fabricmc.fabric.api.datagen.v1.provider.FabricBlockLootTableProvider"))
                    if (!isLangProv && !isRecipeProv && !isBlockLootProv) continue

                    for (ctor in cls.constructors) {
                        val pFqns = ctor.parameters.map { resolver.resolveTypeFqn(it.type)?.replace('$', '.') }
                        val alreadyHasFuture = pFqns.any { it == "java.util.concurrent.CompletableFuture" }
                        if (alreadyHasFuture) continue
                        val valid1201Ctor = (isLangProv && (pFqns == listOf("net.fabricmc.fabric.api.datagen.v1.FabricDataOutput") ||
                            (pFqns.size == 2 && pFqns[0] == "net.fabricmc.fabric.api.datagen.v1.FabricDataOutput" &&
                                (pFqns[1] == "java.lang.String" || pFqns[1] == "String")))) ||
                            ((isRecipeProv || isBlockLootProv) && pFqns == listOf("net.fabricmc.fabric.api.datagen.v1.FabricDataOutput"))
                        if (!valid1201Ctor) continue
                        val superInv = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                        if (superInv != null && superInv.isThis) continue
                        val lookupParamName = if (ctor.parameters.none { it.nameAsString == "registryLookup" }) "registryLookup" else "modporterRegistryLookup"
                        val before = ctor.declarationAsString
                        ctor.addParameter(
                            com.github.javaparser.StaticJavaParser.parseType("java.util.concurrent.CompletableFuture<net.minecraft.registry.RegistryWrapper.WrapperLookup>"),
                            lookupParamName,
                        )
                        if (superInv != null) {
                            superInv.addArgument(NameExpr(lookupParamName))
                        }
                        mark(
                            "fabric.h1.fabric-datagen",
                            ctor.begin.map { it.line }.orElse(1),
                            "Add 1.21.1 CompletableFuture<RegistryWrapper.WrapperLookup> parameter to DataGen provider constructor",
                            before,
                            ctor.declarationAsString,
                        )
                    }

                    if (isLangProv) {
                        for (m in cls.methods) {
                            if (m.nameAsString != "generateTranslations" || m.parameters.size != 1) continue
                            val p0 = resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.') ?: m.parameters[0].type.asString()
                            if (!p0.endsWith("TranslationBuilder")) continue
                            val lookupParamName = if (m.parameters[0].nameAsString != "registryLookup") "registryLookup" else "modporterRegistryLookup"
                            val before = m.declarationAsString
                            m.parameters.add(
                                0,
                                Parameter(
                                    com.github.javaparser.StaticJavaParser.parseType("net.minecraft.registry.RegistryWrapper.WrapperLookup"),
                                    lookupParamName,
                                )
                            )
                            mark(
                                "fabric.h1.fabric-datagen",
                                m.begin.map { it.line }.orElse(1),
                                "Add 1.21.1 RegistryWrapper.WrapperLookup parameter to FabricLanguageProvider.generateTranslations",
                                before,
                                m.declarationAsString,
                            )
                        }
                    }

                    if (isRecipeProv) {
                        for (m in cls.methods) {
                            if (m.nameAsString != "generate" || m.parameters.size != 1) continue
                            val pType = m.parameters[0].type as? ClassOrInterfaceType ?: continue
                            val outerFqn = resolver.resolveTypeFqn(pType)?.replace('$', '.')
                            if (outerFqn != "java.util.function.Consumer") continue
                            val tArgs = pType.typeArguments.orElse(null) ?: continue
                            if (tArgs.size != 1) continue
                            val innerFqn = resolver.resolveTypeFqn(tArgs[0])?.replace('$', '.')
                            if (innerFqn != "net.minecraft.data.server.recipe.RecipeJsonProvider") continue
                            val expName = m.parameters[0].nameAsString
                            val line = m.begin.map { it.line }.orElse(1)
                            val body = m.body.orElse(null)
                            val usesConsumerOnly = body?.findAll(MethodCallExpr::class.java)?.any { mc ->
                                mc.scope.map { it.toString() == expName }.orElse(false) &&
                                    mc.nameAsString in setOf("andThen", "accept")
                            } == true
                            val mentionsRecipeJsonProviderInBody = body?.findAll(ClassOrInterfaceType::class.java)?.any {
                                resolver.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.data.server.recipe.RecipeJsonProvider"
                            } == true
                            if (usesConsumerOnly || mentionsRecipeJsonProviderInBody) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.fabric-datagen",
                                        file,
                                        line,
                                        "[NON_LOSSLESS_FEATURE] FabricRecipeProvider.generate uses Consumer-specific operations or RecipeJsonProvider directly; cannot migrate losslessly to RecipeExporter."
                                    )
                                )
                                continue
                            }
                            val before = m.declarationAsString
                            val exporterType = if (resolver.isSimpleNameSafeAt(
                                    m,
                                    "RecipeExporter",
                                    "net.minecraft.data.server.recipe.RecipeExporter",
                                    willImportTarget = true,
                                    allowVarCollision = false,
                                )
                            ) {
                                ensureImport(cu, "net.minecraft.data.server.recipe.RecipeExporter")
                                com.github.javaparser.StaticJavaParser.parseType("RecipeExporter")
                            } else {
                                com.github.javaparser.StaticJavaParser.parseType("net.minecraft.data.server.recipe.RecipeExporter")
                            }
                            m.parameters[0].setType(exporterType)
                            removedRecipeJsonProviderUse = true
                            mark(
                                "fabric.h1.fabric-datagen",
                                line,
                                "Migrate FabricRecipeProvider.generate(Consumer<RecipeJsonProvider>) to 1.21.1 generate(RecipeExporter)",
                                before,
                                m.declarationAsString,
                            )
                        }
                    }
                }
                if (removedRecipeJsonProviderUse) {
                    val stillUsesRjp = cu.findAll(ClassOrInterfaceType::class.java).any {
                        resolver.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.data.server.recipe.RecipeJsonProvider"
                    } || cu.findAll(NameExpr::class.java).any { it.nameAsString == "RecipeJsonProvider" }
                    if (!stillUsesRjp) {
                        cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.data.server.recipe.RecipeJsonProvider" }
                    }
                }
            }

            // Rule: fabric.h1.hud-render-callback
            // Fabric API 1.20.1 HudRenderCallback.onHudRender(DrawContext, float tickDelta)
            //   -> 1.21.1 HudRenderCallback.onHudRender(DrawContext, RenderTickCounter tickCounter)
            if (sdk.targetIndex?.hasClass("net.minecraft.client.render.RenderTickCounter") != false) {
                fun isNameShadowedUpTo(ne: NameExpr, boundary: com.github.javaparser.ast.Node, targetName: String): Boolean {
                    var cur: com.github.javaparser.ast.Node? = ne.parentNode.orElse(null)
                    while (cur != null && cur !== boundary) {
                        when (val node = cur) {
                            is LambdaExpr -> if (node.parameters.any { it.nameAsString == targetName }) return true
                            is com.github.javaparser.ast.stmt.CatchClause -> if (node.parameter.nameAsString == targetName) return true
                            is com.github.javaparser.ast.stmt.ForEachStmt -> if (node.variable.variables.any { it.nameAsString == targetName }) return true
                            is com.github.javaparser.ast.stmt.ForStmt -> if (node.initialization.filterIsInstance<com.github.javaparser.ast.expr.VariableDeclarationExpr>().any { v -> v.variables.any { it.nameAsString == targetName } }) return true
                            is BlockStmt -> {
                                val enclosingStmt = node.statements.firstOrNull { st -> st === ne || st.findAll(NameExpr::class.java).any { it === ne } }
                                for (st in node.statements) {
                                    if (st === enclosingStmt) break
                                    if (st is com.github.javaparser.ast.stmt.ExpressionStmt) {
                                        val vde = st.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr
                                        if (vde != null && vde.variables.any { it.nameAsString == targetName }) return true
                                    }
                                }
                            }
                            is TypeDeclaration<*> -> if (node.fields.any { f -> f.variables.any { it.nameAsString == targetName } }) return true
                        }
                        cur = cur?.parentNode?.orElse(null)
                    }
                    return false
                }
                fun isMutatedName(ne: NameExpr): Boolean {
                    val p = ne.parentNode.orElse(null)
                    if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === ne) return true
                    if (p is com.github.javaparser.ast.expr.UnaryExpr &&
                        p.operator in setOf(
                            com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_INCREMENT,
                            com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_DECREMENT,
                            com.github.javaparser.ast.expr.UnaryExpr.Operator.POSTFIX_INCREMENT,
                            com.github.javaparser.ast.expr.UnaryExpr.Operator.POSTFIX_DECREMENT,
                        )
                    ) return true
                    return false
                }
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                    val clsFqn = resolver.typeDeclFqn(cls)
                    if (!resolver.isSubtypeOrEqual(clsFqn, setOf("net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback"))) continue
                    for (m in cls.methods) {
                        if (m.nameAsString != "onHudRender" || m.parameters.size != 2) continue
                        val p0 = resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.')
                        if (p0 != "net.minecraft.client.gui.DrawContext") continue
                        if (m.parameters[1].type.asString() != "float") continue
                        val deltaName = m.parameters[1].nameAsString
                        val body = m.body.orElse(null)
                        val refs = body?.findAll(NameExpr::class.java)?.filter {
                            it.nameAsString == deltaName && !isNameShadowedUpTo(it, m, deltaName)
                        } ?: emptyList()
                        if (refs.any(::isMutatedName)) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.hud-render-callback",
                                    file,
                                    m.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] HudRenderCallback.onHudRender mutates float parameter '$deltaName'; cannot migrate losslessly to RenderTickCounter."
                                )
                            )
                            continue
                        }
                        val rtcType = if (resolver.isSimpleNameSafeAt(
                                m,
                                "RenderTickCounter",
                                "net.minecraft.client.render.RenderTickCounter",
                                willImportTarget = true,
                                allowVarCollision = false,
                            )
                        ) {
                            ensureImport(cu, "net.minecraft.client.render.RenderTickCounter")
                            com.github.javaparser.StaticJavaParser.parseType("RenderTickCounter")
                        } else {
                            com.github.javaparser.StaticJavaParser.parseType("net.minecraft.client.render.RenderTickCounter")
                        }
                        val before = m.declarationAsString
                        m.parameters[1].setType(rtcType)
                        for (r in refs) {
                            r.replace(MethodCallExpr(NameExpr(deltaName), "getTickDelta", NodeList(com.github.javaparser.ast.expr.BooleanLiteralExpr(true))))
                        }
                        mark(
                            "fabric.h1.hud-render-callback",
                            m.begin.map { it.line }.orElse(1),
                            "Migrate HudRenderCallback.onHudRender(DrawContext, float) to 1.21.1 RenderTickCounter",
                            before,
                            m.declarationAsString,
                        )
                    }
                }
                for (lambda in cu.findAll(LambdaExpr::class.java).toList()) {
                    if (lambda.parameters.size != 2) continue
                    if (resolver.resolveLambdaFunctionalInterface(lambda) != "net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback") continue
                    val p1 = lambda.parameters[1]
                    val isExplicitFloat = p1.type.asString() == "float"
                    val isUnknown = p1.type is com.github.javaparser.ast.type.UnknownType
                    if (!isExplicitFloat && !isUnknown) continue
                    val deltaName = p1.nameAsString
                    val refs = lambda.body.findAll(NameExpr::class.java).filter {
                        it.nameAsString == deltaName && !isNameShadowedUpTo(it, lambda, deltaName)
                    }
                    if (!isExplicitFloat && refs.isEmpty()) continue
                    if (!isExplicitFloat && refs.all { ref ->
                            val parentCall = ref.parentNode.orElse(null) as? MethodCallExpr
                            parentCall != null && parentCall.scope.orElse(null) === ref &&
                                parentCall.nameAsString in setOf("getTickDelta", "getLastFrameDuration", "getLastDuration")
                        }
                    ) continue
                    if (refs.any(::isMutatedName)) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.hud-render-callback",
                                file,
                                lambda.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] HudRenderCallback lambda mutates float parameter '$deltaName'; cannot migrate losslessly to RenderTickCounter."
                            )
                        )
                        continue
                    }
                    if (isExplicitFloat) {
                        val rtcType = if (resolver.isSimpleNameSafeAt(
                                lambda,
                                "RenderTickCounter",
                                "net.minecraft.client.render.RenderTickCounter",
                                willImportTarget = true,
                                allowVarCollision = false,
                            )
                        ) {
                            ensureImport(cu, "net.minecraft.client.render.RenderTickCounter")
                            com.github.javaparser.StaticJavaParser.parseType("RenderTickCounter")
                        } else {
                            com.github.javaparser.StaticJavaParser.parseType("net.minecraft.client.render.RenderTickCounter")
                        }
                        p1.setType(rtcType)
                    }
                    for (r in refs) {
                        r.replace(MethodCallExpr(NameExpr(deltaName), "getTickDelta", NodeList(com.github.javaparser.ast.expr.BooleanLiteralExpr(true))))
                    }
                    mark(
                        "fabric.h1.hud-render-callback",
                        lambda.begin.map { it.line }.orElse(1),
                        "Migrate HudRenderCallback lambda float tickDelta parameter to 1.21.1 RenderTickCounter",
                        "HudRenderCallback(DrawContext, float)",
                        "HudRenderCallback(DrawContext, RenderTickCounter)",
                    )
                }
                // @Mixin(InGameHud.class) @Inject(method = "render", at = @At(INVOKE PlayerInventory;getArmorStack))
                //   -> method = "renderMiscOverlays", (DrawContext, RenderTickCounter, CallbackInfo)
                for (td in cu.findAll(TypeDeclaration::class.java).toList()) {
                    val targets = resolver.resolveMixinTargets(td)
                    if ("net.minecraft.client.gui.hud.InGameHud" !in targets) continue
                    for (m in td.methods) {
                        if (m.parameters.size != 3) continue
                        val p0 = resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.')
                        val p2 = resolver.resolveTypeFqn(m.parameters[2].type)?.replace('$', '.')
                        if (p0 != "net.minecraft.client.gui.DrawContext" || m.parameters[1].type.asString() != "float" ||
                            p2 != "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"
                        ) continue
                        val injectAnn = m.annotations.firstOrNull {
                            it.nameAsString == "Inject" || it.nameAsString == "org.spongepowered.asm.mixin.injection.Inject"
                        } as? NormalAnnotationExpr ?: continue
                        val methodPair = injectAnn.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                        val renderLits = methodPair.value.findAll(StringLiteralExpr::class.java).filter { it.value == "render" }
                        if (renderLits.isEmpty()) continue
                        val atTargets = injectAnn.findAll(StringLiteralExpr::class.java).map { it.value }
                        if ("Lnet/minecraft/entity/player/PlayerInventory;getArmorStack(I)Lnet/minecraft/item/ItemStack;" !in atTargets) continue
                        val deltaName = m.parameters[1].nameAsString
                        val body = m.body.orElse(null)
                        val refs = body?.findAll(NameExpr::class.java)?.filter {
                            it.nameAsString == deltaName && !isNameShadowedUpTo(it, m, deltaName)
                        } ?: emptyList()
                        if (refs.any(::isMutatedName)) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.hud-render-callback",
                                    file,
                                    m.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] @Mixin(InGameHud) @Inject(render) mutates float tickDelta; cannot migrate to RenderTickCounter."
                                )
                            )
                            continue
                        }
                        for (lit in renderLits) lit.setString("renderMiscOverlays")
                        val rtcType = if (resolver.isSimpleNameSafeAt(
                                m,
                                "RenderTickCounter",
                                "net.minecraft.client.render.RenderTickCounter",
                                willImportTarget = true,
                                allowVarCollision = false,
                            )
                        ) {
                            ensureImport(cu, "net.minecraft.client.render.RenderTickCounter")
                            com.github.javaparser.StaticJavaParser.parseType("RenderTickCounter")
                        } else {
                            com.github.javaparser.StaticJavaParser.parseType("net.minecraft.client.render.RenderTickCounter")
                        }
                        m.parameters[1].setType(rtcType)
                        for (r in refs) {
                            r.replace(MethodCallExpr(NameExpr(deltaName), "getTickDelta", NodeList(com.github.javaparser.ast.expr.BooleanLiteralExpr(true))))
                        }
                        mark(
                            "fabric.h1.hud-render-callback",
                            m.begin.map { it.line }.orElse(1),
                            "Migrate @Mixin(InGameHud) armor-overlay @Inject(render) to 1.21.1 renderMiscOverlays(DrawContext, RenderTickCounter)",
                            "@Inject(render)(DrawContext, float, CallbackInfo)",
                            "@Inject(renderMiscOverlays)(DrawContext, RenderTickCounter, CallbackInfo)",
                        )
                    }
                }
            }

            // Rule: fabric.h1.block-on-break-mixin
            // Paired-SDK verified:
            //   1.20.1 Block.onBreak(World, BlockPos, BlockState, PlayerEntity) : void
            //   1.21.1 Block.onBreak(World, BlockPos, BlockState, PlayerEntity) : BlockState
            //   1.20.1 INVOKE BlockEntity;setStackNbt(ItemStack)V -> 1.21.1 INVOKE ItemStack;applyComponentsFrom(ComponentMap)V
            if (sdk.targetIndex?.hasMethod("net.minecraft.item.ItemStack", "applyComponentsFrom") != false) {
                val oldSetStackNbt = "Lnet/minecraft/block/entity/BlockEntity;setStackNbt(Lnet/minecraft/item/ItemStack;)V"
                val newApplyComps = "Lnet/minecraft/item/ItemStack;applyComponentsFrom(Lnet/minecraft/component/ComponentMap;)V"
                for (td in cu.findAll(TypeDeclaration::class.java).toList()) {
                    val targets = resolver.resolveMixinTargets(td)
                    if (targets.isEmpty()) continue
                    val targetsBlock = targets.any { resolver.isSubtypeOrEqual(it, setOf("net.minecraft.block.Block")) }
                    for (m in td.methods) {
                        for (ann in m.annotations) {
                            if (ann !is NormalAnnotationExpr) continue
                            val annName = ann.nameAsString
                            val isInject = annName == "Inject" || annName == "org.spongepowered.asm.mixin.injection.Inject"
                            val isRedirect = annName == "Redirect" || annName == "org.spongepowered.asm.mixin.injection.Redirect"
                            if (isRedirect && ann.findAll(StringLiteralExpr::class.java).any { it.value == oldSetStackNbt }) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.block-on-break-mixin",
                                        file,
                                        m.begin.map { it.line }.orElse(1),
                                        "[NON_LOSSLESS_FEATURE] @Redirect targeting BlockEntity.setStackNbt(ItemStack) cannot be migrated losslessly to ItemStack.applyComponentsFrom(ComponentMap)."
                                    )
                                )
                                continue
                            }
                            if (!isInject) continue
                            val setStackLits = ann.findAll(StringLiteralExpr::class.java).filter { it.value == oldSetStackNbt }
                            val methodPair = ann.pairs.firstOrNull { it.nameAsString == "method" }
                            val onBreakLits = if (targetsBlock && methodPair != null) {
                                methodPair.value.findAll(StringLiteralExpr::class.java).filter { lit ->
                                    val v = lit.value
                                    v == "onBreak" ||
                                        v == "onBreak(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/BlockState;Lnet/minecraft/entity/player/PlayerEntity;)V" ||
                                        v.endsWith(";onBreak(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/BlockState;Lnet/minecraft/entity/player/PlayerEntity;)V")
                                }
                            } else emptyList()
                            val isOnBreakHandler = onBreakLits.isNotEmpty() && m.parameters.size >= 5 &&
                                m.parameters.take(5).map { resolver.resolveTypeFqn(it.type)?.replace('$', '.') } == listOf(
                                    "net.minecraft.world.World",
                                    "net.minecraft.util.math.BlockPos",
                                    "net.minecraft.block.BlockState",
                                    "net.minecraft.entity.player.PlayerEntity",
                                    "org.spongepowered.asm.mixin.injection.callback.CallbackInfo",
                                )
                            if (isOnBreakHandler) {
                                val ciName = m.parameters[4].nameAsString
                                val cancels = m.body.map { body ->
                                    body.findAll(MethodCallExpr::class.java).any { mc ->
                                        mc.nameAsString == "cancel" && mc.scope.map { it.toString() == ciName }.orElse(false)
                                    }
                                }.orElse(false)
                                if (cancels) {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.h1.block-on-break-mixin",
                                            file,
                                            m.begin.map { it.line }.orElse(1),
                                            "[NON_LOSSLESS_FEATURE] @Mixin(Block) @Inject(onBreak) calls $ciName.cancel(); 1.21.1 Block.onBreak returns BlockState and requires an explicit return value."
                                        )
                                    )
                                    continue
                                }
                                for (lit in onBreakLits) {
                                    if (lit.value.endsWith(")V")) {
                                        lit.setString(lit.value.removeSuffix("V") + "Lnet/minecraft/block/BlockState;")
                                    }
                                }
                                val cirType = if (resolver.isSimpleNameSafeAt(
                                        m,
                                        "CallbackInfoReturnable",
                                        "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable",
                                        willImportTarget = true,
                                        allowVarCollision = false,
                                    ) && resolver.isSimpleNameSafeAt(
                                        m,
                                        "BlockState",
                                        "net.minecraft.block.BlockState",
                                        willImportTarget = true,
                                        allowVarCollision = false,
                                    )
                                ) {
                                    ensureImport(cu, "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable")
                                    ensureImport(cu, "net.minecraft.block.BlockState")
                                    com.github.javaparser.StaticJavaParser.parseType("CallbackInfoReturnable<BlockState>")
                                } else {
                                    com.github.javaparser.StaticJavaParser.parseType("org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.block.BlockState>")
                                }
                                m.parameters[4].setType(cirType)
                                mark(
                                    "fabric.h1.block-on-break-mixin",
                                    m.begin.map { it.line }.orElse(1),
                                    "Migrate @Mixin(Block) @Inject(onBreak) CallbackInfo to 1.21.1 CallbackInfoReturnable<BlockState>",
                                    "CallbackInfo $ciName",
                                    "CallbackInfoReturnable<BlockState> $ciName",
                                )
                            }
                            for (lit in setStackLits) {
                                lit.setString(newApplyComps)
                                mark(
                                    "fabric.h1.block-on-break-mixin",
                                    lit.begin.map { it.line }.orElse(1),
                                    "Rewrite @Inject INVOKE target from 1.20.1 BlockEntity.setStackNbt to 1.21.1 ItemStack.applyComponentsFrom",
                                    oldSetStackNbt,
                                    newApplyComps,
                                )
                            }
                        }
                    }
                }
            }
    }

    private fun FilePassCtx.applyWave10SdkRules() {
        fun isPureExpr(e: Expression): Boolean = when (val u = unwrapExpr(e)) {
            is LiteralExpr, is ThisExpr, is NameExpr, is LambdaExpr, is com.github.javaparser.ast.expr.TypeExpr -> true
            is FieldAccessExpr -> isPureExpr(u.scope)
            is MethodReferenceExpr -> isPureExpr(u.scope)
            else -> false
        }

        // Rule: fabric.h1.tool-material-api
        // Paired-SDK verified: 1.20.1 ToolMaterial.getMiningLevel() -> 1.21.1 ToolMaterial.getInverseTag().
        // Only synthesizes getInverseTag() when every mining level is provably a constant vanilla level (0..4).
        if (sdk.targetIndex?.hasMethod("net.minecraft.item.ToolMaterial", "getInverseTag") != false &&
            sdk.targetIndex?.hasMethod("net.minecraft.item.ToolMaterial", "getMiningLevel") != true
        ) {
            fun inverseTagForLevel(lvl: Int): String? = when (lvl) {
                0 -> "net.minecraft.registry.tag.BlockTags.INCORRECT_FOR_WOODEN_TOOL"
                1 -> "net.minecraft.registry.tag.BlockTags.INCORRECT_FOR_STONE_TOOL"
                2 -> "net.minecraft.registry.tag.BlockTags.INCORRECT_FOR_IRON_TOOL"
                3 -> "net.minecraft.registry.tag.BlockTags.INCORRECT_FOR_DIAMOND_TOOL"
                4 -> "net.minecraft.registry.tag.BlockTags.INCORRECT_FOR_NETHERITE_TOOL"
                else -> null
            }
            for (td in cu.findAll(TypeDeclaration::class.java).toList()) {
                val isToolMaterial = when (td) {
                    is ClassOrInterfaceDeclaration -> !td.isInterface && !td.isAbstract &&
                        resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.item.ToolMaterial"))
                    is EnumDeclaration -> td.implementedTypes.any { impl ->
                        val fqn = resolver.resolveTypeFqn(impl)?.replace('$', '.')
                        fqn != null && resolver.isSubtypeOrEqual(fqn, setOf("net.minecraft.item.ToolMaterial"))
                    }
                    else -> false
                }
                if (!isToolMaterial) continue
                if (td.methods.any { it.nameAsString == "getInverseTag" && it.parameters.isEmpty() }) continue
                val miningMethod = td.methods.firstOrNull {
                    it.nameAsString == "getMiningLevel" && it.parameters.isEmpty() && it.type.asString() == "int"
                } ?: continue
                val line = miningMethod.begin.map { it.line }.orElse(1)
                val bodyStmts = miningMethod.body.map { it.statements }.orElse(null)
                val singleRet = (bodyStmts?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)?.let { unwrapExpr(it) }
                val directLvl = (singleRet as? IntegerLiteralExpr)?.asNumber()?.toInt()
                val directTag = directLvl?.let { inverseTagForLevel(it) }
                if (directTag != null) {
                    miningMethod.annotations.filter { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                        .forEach { it.remove() }
                    val newMethod = parser.parseBodyDeclaration<MethodDeclaration>(
                        "@Override\npublic net.minecraft.registry.tag.TagKey<net.minecraft.block.Block> getInverseTag() {\n    return $directTag;\n}"
                    ).result.orElseThrow()
                    td.addMember(newMethod)
                    mark(
                        "fabric.h1.tool-material-api",
                        line,
                        "Synthesize 1.21.1 ToolMaterial.getInverseTag() for constant mining level $directLvl on ${td.nameAsString}",
                        "getMiningLevel() -> $directLvl",
                        "getInverseTag() -> $directTag",
                    )
                    continue
                }
                val fieldName = when (singleRet) {
                    is NameExpr -> singleRet.nameAsString
                    is FieldAccessExpr -> if (singleRet.scope is ThisExpr) singleRet.nameAsString else null
                    else -> null
                }
                var enumLevelsProven = false
                if (td is EnumDeclaration && fieldName != null && td.entries.isNotEmpty()) {
                    val fieldDecl = td.fields.firstOrNull { fd ->
                        fd.isFinal && !fd.isStatic && fd.variables.any {
                            it.nameAsString == fieldName && it.type.asString() == "int" && it.initializer.isEmpty
                        }
                    }
                    if (fieldDecl != null) {
                        val allEntriesValid = td.entries.all { entry ->
                            if (entry.classBody.isNotEmpty()) return@all false
                            val ctor = selectMiningConstructor(td, entry.arguments) ?: return@all false
                            val assigns = ctor.body.findAll(AssignExpr::class.java).filter { ae ->
                                val tgt = unwrapExpr(ae.target)
                                (tgt is NameExpr && tgt.nameAsString == fieldName) ||
                                    (tgt is FieldAccessExpr && tgt.scope is ThisExpr && tgt.nameAsString == fieldName)
                            }
                            val assignment = assigns.singleOrNull() ?: return@all false
                            if (assignment.operator != AssignExpr.Operator.ASSIGN ||
                                ctor.body.statements.none { it is ExpressionStmt && it.expression === assignment }
                            ) return@all false
                            val target = unwrapExpr(assignment.target)
                            if (target is FieldAccessExpr && (target.scope as ThisExpr).typeName.isPresent) return@all false
                            if (target is NameExpr && (ctor.parameters.any { it.nameAsString == fieldName } ||
                                    ctor.body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                                        .any { it.nameAsString == fieldName })) return@all false
                            val rhs = unwrapExpr(assignment.value) as? NameExpr ?: return@all false
                            val pIdx = ctor.parameters.indexOfFirst { it.nameAsString == rhs.nameAsString }
                            if (pIdx < 0 || ctor.parameters[pIdx].type.asString() != "int") return@all false
                            fun writesParameter(e: Expression) = (unwrapExpr(e) as? NameExpr)?.nameAsString == rhs.nameAsString
                            if (ctor.body.findAll(AssignExpr::class.java).any { writesParameter(it.target) } ||
                                ctor.body.findAll(UnaryExpr::class.java).any {
                                    it.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT,
                                        UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT) &&
                                        writesParameter(it.expression)
                                }) return@all false
                            val argExpr = unwrapExpr(entry.arguments[pIdx]) as? IntegerLiteralExpr ?: return@all false
                            inverseTagForLevel(argExpr.asNumber().toInt()) != null
                        }
                        enumLevelsProven = allEntriesValid
                    }
                }
                if (enumLevelsProven) {
                    miningMethod.annotations.filter { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                        .forEach { it.remove() }
                    val newMethod = parser.parseBodyDeclaration<MethodDeclaration>(
                        """@Override
public net.minecraft.registry.tag.TagKey<net.minecraft.block.Block> getInverseTag() {
    return switch (this.getMiningLevel()) {
        case 0 -> net.minecraft.registry.tag.BlockTags.INCORRECT_FOR_WOODEN_TOOL;
        case 1 -> net.minecraft.registry.tag.BlockTags.INCORRECT_FOR_STONE_TOOL;
        case 2 -> net.minecraft.registry.tag.BlockTags.INCORRECT_FOR_IRON_TOOL;
        case 3 -> net.minecraft.registry.tag.BlockTags.INCORRECT_FOR_DIAMOND_TOOL;
        case 4 -> net.minecraft.registry.tag.BlockTags.INCORRECT_FOR_NETHERITE_TOOL;
        default -> throw new IllegalStateException("Unsupported mining level: " + this.getMiningLevel());
    };
}"""
                    ).result.orElseThrow()
                    td.addMember(newMethod)
                    mark(
                        "fabric.h1.tool-material-api",
                        line,
                        "Synthesize 1.21.1 ToolMaterial.getInverseTag() from proven vanilla mining levels (0..4) on enum ${td.nameAsString}",
                        "@Override int getMiningLevel()",
                        "getInverseTag() switch on getMiningLevel()",
                    )
                } else {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.tool-material-api",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] ToolMaterial.getMiningLevel() on ${td.nameAsString} does not resolve to proven constant vanilla mining levels (0..4); cannot losslessly synthesize 1.21.1 getInverseTag()."
                        )
                    )
                }
            }
        }

        // Rule: fabric.h1.item-settings-max-damage
        // Paired-SDK verified: 1.20.1 Item.Settings.maxDamageIfAbsent(int) was removed in 1.21.1.
        // Losslessly equivalent to maxDamage(int) strictly on a fresh Item.Settings chain with no prior maxDamage(...).
        if (sdk.targetIndex?.hasMethod("net.minecraft.item.Item\$Settings", "maxDamage", "(I)Lnet/minecraft/item/Item\$Settings;") != false &&
            sdk.targetIndex?.hasMethod("net.minecraft.item.Item\$Settings", "maxDamageIfAbsent") != true
        ) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "maxDamageIfAbsent" || mc.arguments.size != 1) continue
                val sc = mc.scope.orElse(null) ?: continue
                val scFqn = resolver.resolveExprType(sc)?.replace('$', '.') ?: continue
                if (!resolver.isSubtypeOrEqual(scFqn, setOf("net.minecraft.item.Item.Settings"))) continue
                val line = mc.begin.map { it.line }.orElse(1)
                var cur: Expression? = unwrapExpr(sc)
                var sawPriorDamage = false
                while (cur is MethodCallExpr) {
                    if (cur.nameAsString == "maxDamage" || cur.nameAsString == "maxDamageIfAbsent") {
                        sawPriorDamage = true
                        break
                    }
                    cur = cur.scope.orElse(null)?.let { unwrapExpr(it) }
                }
                val freshSettingsRoot = cur is ObjectCreationExpr &&
                    resolver.resolveTypeFqn(cur.type)?.replace('$', '.')?.let {
                        resolver.isSubtypeOrEqual(it, setOf("net.minecraft.item.Item.Settings"))
                    } == true
                if (sawPriorDamage || !freshSettingsRoot) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.item-settings-max-damage",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] Item.Settings.maxDamageIfAbsent(...) on a pre-existing or already-damaged Settings instance is not provably equivalent to 1.21.1 maxDamage(...)."
                        )
                    )
                    continue
                }
                val before = mc.toString()
                mc.setName("maxDamage")
                mark(
                    "fabric.h1.item-settings-max-damage",
                    line,
                    "Replace Item.Settings.maxDamageIfAbsent(int) on fresh Item.Settings chain with maxDamage(int)",
                    before,
                    mc.toString(),
                )
            }
        }

        // Rule: fabric.h1.vertex-consumer-next
        // Paired-SDK verified: 1.20.1 VertexConsumer.next() was removed in 1.21.1 (vertices auto-advance).
        if (sdk.targetIndex?.hasMethod("net.minecraft.client.render.VertexConsumer", "next") != true) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "next" || mc.arguments.isNotEmpty()) continue
                val sc = mc.scope.orElse(null) ?: continue
                val scFqn = resolver.resolveExprType(sc)?.replace('$', '.') ?: continue
                if (!resolver.isSubtypeOrEqual(scFqn, setOf("net.minecraft.client.render.VertexConsumer"))) continue
                val line = mc.begin.map { it.line }.orElse(1)
                val parent = mc.parentNode.orElse(null)
                if (parent is ExpressionStmt) {
                    val before = mc.toString()
                    if (sc is MethodCallExpr) {
                        mc.replace(sc.clone())
                        mark(
                            "fabric.h1.vertex-consumer-next",
                            line,
                            "Remove deleted 1.20.1 VertexConsumer.next() terminator from vertex chain",
                            before,
                            sc.toString(),
                        )
                    } else if (isPureExpr(sc)) {
                        parent.remove()
                        mark(
                            "fabric.h1.vertex-consumer-next",
                            line,
                            "Remove standalone deleted 1.20.1 VertexConsumer.next() statement",
                            before,
                            "(removed)",
                        )
                    } else {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.vertex-consumer-next",
                                file,
                                line,
                                "[EVALUATION_ORDER_UNSAFE] Cannot safely drop VertexConsumer.next() on non-statement receiver expression '$sc'."
                            )
                        )
                    }
                } else {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.vertex-consumer-next",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] Cannot remove VertexConsumer.next() outside an expression statement."
                        )
                    )
                }
            }
        }

        // Rule: fabric.h1.item-is-suitable-for
        // Paired-SDK verified: 1.20.1 FabricItem.isSuitableFor(ItemStack, BlockState) -> 1.21.1 ItemStack.isSuitableFor(BlockState).
        if (sdk.targetIndex?.hasMethod("net.minecraft.item.ItemStack", "isSuitableFor", "(Lnet/minecraft/block/BlockState;)Z") != false) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "isSuitableFor" || mc.arguments.size != 2) continue
                val sc = mc.scope.orElse(null) ?: continue
                if (sc is SuperExpr) continue
                val scFqn = resolver.resolveExprType(sc)?.replace('$', '.') ?: continue
                if (!resolver.isSubtypeOrEqual(scFqn, setOf("net.minecraft.item.Item"))) continue
                val arg0 = mc.getArgument(0)
                val arg1 = mc.getArgument(1)
                val arg0Fqn = resolver.resolveExprType(arg0)?.replace('$', '.') ?: continue
                val arg1Fqn = resolver.resolveExprType(arg1)?.replace('$', '.') ?: continue
                if (arg0Fqn != "net.minecraft.item.ItemStack" || arg1Fqn != "net.minecraft.block.BlockState") continue
                val line = mc.begin.map { it.line }.orElse(1)
                val hasCustomOverride = (allTypes[scFqn] as? ClassOrInterfaceDeclaration)?.methods?.any { m ->
                    m.nameAsString == "isSuitableFor" && m.parameters.size == 2
                } == true
                if (hasCustomOverride) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.item-is-suitable-for",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] Type '$scFqn' defines a custom 2-arg isSuitableFor(ItemStack, BlockState) override; cannot redirect to ItemStack.isSuitableFor(BlockState)."
                        )
                    )
                    continue
                }
                if (!isPureExpr(sc)) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.item-is-suitable-for",
                            file,
                            line,
                            "[EVALUATION_ORDER_UNSAFE] Cannot drop side-effectful Item receiver '$sc' when migrating isSuitableFor(ItemStack, BlockState)."
                        )
                    )
                    continue
                }
                val before = mc.toString()
                val repl = MethodCallExpr(arg0.clone(), "isSuitableFor", NodeList(arg1.clone()))
                mc.replace(repl)
                mark(
                    "fabric.h1.item-is-suitable-for",
                    line,
                    "Migrate FabricItem.isSuitableFor(ItemStack, BlockState) to 1.21.1 ItemStack.isSuitableFor(BlockState)",
                    before,
                    repl.toString(),
                )
            }
        }

        // Rule: fabric.h1.equipment-slot-api
        // Paired-SDK verified: static 1.20.1 MobEntity.getPreferredEquipmentSlot(ItemStack) moved to instance
        // LivingEntity.getPreferredEquipmentSlot; static equipment-slot lookup uses Equipment.fromStack(stack) (single eval).
        if (sdk.targetIndex?.hasMethod("net.minecraft.item.Equipment", "fromStack", "(Lnet/minecraft/item/ItemStack;)Lnet/minecraft/item/Equipment;") != false) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "getPreferredEquipmentSlot" || mc.arguments.size != 1) continue
                val sc = mc.scope.orElse(null) ?: continue
                if (resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') != "net.minecraft.entity.mob.MobEntity") continue
                val line = mc.begin.map { it.line }.orElse(1)
                val stackArg = mc.getArgument(0)
                val before = mc.toString()
                val repl = parseExpr(
                    "java.util.Optional.ofNullable(net.minecraft.item.Equipment.fromStack($stackArg))" +
                        ".map(net.minecraft.item.Equipment::getSlotType)" +
                        ".orElse(net.minecraft.entity.EquipmentSlot.MAINHAND)"
                )
                mc.replace(repl)
                mark(
                    "fabric.h1.equipment-slot-api",
                    line,
                    "Replace static MobEntity.getPreferredEquipmentSlot(stack) with single-eval Equipment.fromStack(stack)",
                    before,
                    repl.toString(),
                )
            }
        }

        // Rule: fabric.h1.trade-offer-list-nbt
        // Paired-SDK verified: 1.20.1 new TradeOfferList(NbtCompound) & TradeOfferList.toNbt() were replaced in 1.21.1
        // by TradeOfferList.CODEC using RegistryOps<NbtElement> (entity.getRegistryManager().getOps(NbtOps.INSTANCE)).
        if (sdk.targetIndex?.hasField("net.minecraft.village.TradeOfferList", "CODEC") != false &&
            sdk.targetIndex?.hasMethod("net.minecraft.village.TradeOfferList", "toNbt") != true
        ) {
            fun resolveEntityRegMgrExpr(anchor: com.github.javaparser.ast.Node): String? {
                val enclosingCallable = anchor.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                    ?: return null
                if (enclosingCallable.isStatic) return null
                val td = anchor.findAncestor(TypeDeclaration::class.java).orElse(null) ?: return null
                val mixinTargets = resolver.resolveMixinTargets(td)
                if (mixinTargets.isNotEmpty()) {
                    return if (mixinTargets.all { resolver.isSubtypeOrEqual(it, setOf("net.minecraft.entity.Entity")) }) {
                        "((net.minecraft.entity.Entity) (Object) this).getRegistryManager()"
                    } else {
                        null
                    }
                }
                return if (resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.entity.Entity"))) {
                    "this.getRegistryManager()"
                } else {
                    null
                }
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.arguments.size != 1) continue
                if (resolver.resolveTypeFqn(oce.type)?.replace('$', '.') != "net.minecraft.village.TradeOfferList") continue
                val arg0 = oce.getArgument(0)
                val arg0Fqn = resolver.resolveExprType(arg0)?.replace('$', '.')
                if (arg0Fqn != "net.minecraft.nbt.NbtCompound") continue
                val line = oce.begin.map { it.line }.orElse(1)
                val regMgr = resolveEntityRegMgrExpr(oce)
                if (regMgr == null) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.trade-offer-list-nbt",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] new TradeOfferList(NbtCompound) requires a RegistryWrapper.WrapperLookup in 1.21.1, which is not in scope outside an Entity instance method."
                        )
                    )
                    continue
                }
                val before = oce.toString()
                val repl = parseExpr(
                    "net.minecraft.village.TradeOfferList.CODEC.parse($regMgr.getOps(net.minecraft.nbt.NbtOps.INSTANCE), $arg0)" +
                        ".result().orElseGet(net.minecraft.village.TradeOfferList::new)"
                )
                oce.replace(repl)
                mark(
                    "fabric.h1.trade-offer-list-nbt",
                    line,
                    "Migrate new TradeOfferList(NbtCompound) to 1.21.1 TradeOfferList.CODEC.parse(...)",
                    before,
                    repl.toString(),
                )
            }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "toNbt" || mc.arguments.isNotEmpty()) continue
                val sc = mc.scope.orElse(null) ?: continue
                if (resolver.resolveExprType(sc)?.replace('$', '.') != "net.minecraft.village.TradeOfferList") continue
                val line = mc.begin.map { it.line }.orElse(1)
                val regMgr = resolveEntityRegMgrExpr(mc)
                if (regMgr == null) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.trade-offer-list-nbt",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] TradeOfferList.toNbt() requires a RegistryWrapper.WrapperLookup in 1.21.1, which is not in scope outside an Entity instance method."
                        )
                    )
                    continue
                }
                val before = mc.toString()
                val repl = parseExpr(
                    "((net.minecraft.nbt.NbtCompound) net.minecraft.village.TradeOfferList.CODEC" +
                        ".encodeStart($regMgr.getOps(net.minecraft.nbt.NbtOps.INSTANCE), $sc).getOrThrow())"
                )
                mc.replace(repl)
                mark(
                    "fabric.h1.trade-offer-list-nbt",
                    line,
                    "Migrate TradeOfferList.toNbt() to 1.21.1 TradeOfferList.CODEC.encodeStart(...)",
                    before,
                    repl.toString(),
                )
            }
        }

        // Rule: fabric.h1.trade-offer-ctor
        // Paired-SDK verified: 1.20.1 TradeOffer(ItemStack buy1, [ItemStack buy2,] ItemStack sell, ...)
        // -> 1.21.1 TradeOffer(TradedItem buy1, [Optional<TradedItem> buy2,] ItemStack sell, ...).
        // Fails closed unless every buy ItemStack is provably bare (no custom 1.20.1 NBT/components).
        if (sdk.targetIndex?.hasClass("net.minecraft.village.TradedItem") != false) {
            fun isBareItemStackCtor(e: Expression): ObjectCreationExpr? {
                val u = unwrapExpr(e) as? ObjectCreationExpr ?: return null
                if (resolver.resolveTypeFqn(u.type)?.replace('$', '.') != "net.minecraft.item.ItemStack") return null
                if (u.arguments.size !in 1..2) return null
                val a0Fqn = resolver.resolveExprType(u.getArgument(0))?.replace('$', '.')
                if (a0Fqn != null && a0Fqn.contains("RegistryEntry")) return null
                return u
            }
            fun isItemStackEmptyExpr(e: Expression): Boolean {
                val u = unwrapExpr(e) as? FieldAccessExpr ?: return false
                return u.nameAsString == "EMPTY" &&
                    resolver.resolveStaticTypeExpr(u.scope)?.replace('$', '.') == "net.minecraft.item.ItemStack"
            }
            fun isProvenBarePrivateField(e: Expression, anchor: com.github.javaparser.ast.Node): Boolean {
                val u = unwrapExpr(e)
                val fieldName = when (u) {
                    is NameExpr -> u.nameAsString
                    is FieldAccessExpr -> if (u.scope is ThisExpr) u.nameAsString else return false
                    else -> return false
                }
                val td = anchor.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
                if (!td.isPrivate) return false
                val fd = td.fields.firstOrNull { f ->
                    f.isPrivate && f.isFinal && f.variables.any { it.nameAsString == fieldName }
                } ?: return false
                if (resolver.resolveTypeFqn(fd.elementType)?.replace('$', '.') != "net.minecraft.item.ItemStack") return false
                val tdFqn = resolver.typeDeclFqn(td)
                val ctorParamIndices = linkedMapOf<Int, Int>()
                for (ctor in td.constructors) {
                    val assigns = ctor.body.findAll(AssignExpr::class.java).filter { ae ->
                        val tgt = unwrapExpr(ae.target)
                        (tgt is NameExpr && tgt.nameAsString == fieldName) ||
                            (tgt is FieldAccessExpr && tgt.scope is ThisExpr && tgt.nameAsString == fieldName)
                    }
                    if (assigns.size != 1) return false
                    val rhs = unwrapExpr(assigns[0].value) as? NameExpr ?: return false
                    val pIdx = ctor.parameters.indexOfFirst { it.nameAsString == rhs.nameAsString }
                    if (pIdx < 0) return false
                    ctorParamIndices[ctor.parameters.size] = pIdx
                }
                if (ctorParamIndices.isEmpty()) return false
                val instantiations = cu.findAll(ObjectCreationExpr::class.java).filter { call ->
                    resolver.resolveTypeFqn(call.type)?.replace('$', '.') == tdFqn
                }
                if (instantiations.isEmpty()) return false
                return instantiations.all { call ->
                    val pIdx = ctorParamIndices[call.arguments.size] ?: return@all false
                    isBareItemStackCtor(call.getArgument(pIdx)) != null
                }
            }
            fun convertBuyStack(e: Expression, anchor: com.github.javaparser.ast.Node): Expression? {
                val bareCtor = isBareItemStackCtor(e)
                if (bareCtor != null) {
                    val argsStr = bareCtor.arguments.joinToString(", ") { it.toString() }
                    return parseExpr("new net.minecraft.village.TradedItem($argsStr)")
                }
                if (isProvenBarePrivateField(e, anchor)) {
                    return parseExpr("new net.minecraft.village.TradedItem($e.getItem(), $e.getCount())")
                }
                return null
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.arguments.size !in 5..8) continue
                if (resolver.resolveTypeFqn(oce.type)?.replace('$', '.') != "net.minecraft.village.TradeOffer") continue
                val buy1 = oce.getArgument(0)
                val buy1Fqn = resolver.resolveExprType(buy1)?.replace('$', '.')
                if (buy1Fqn != "net.minecraft.item.ItemStack") continue
                val line = oce.begin.map { it.line }.orElse(1)
                val convertedBuy1 = convertBuyStack(buy1, oce)
                if (convertedBuy1 == null) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.trade-offer-ctor",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] TradeOffer buy ItemStack '$buy1' is not provably free of custom 1.20.1 NBT/components; cannot losslessly convert to 1.21.1 TradedItem."
                        )
                    )
                    continue
                }
                if (oce.arguments.size == 5) {
                    val before = oce.toString()
                    oce.setArgument(0, convertedBuy1)
                    mark(
                        "fabric.h1.trade-offer-ctor",
                        line,
                        "Migrate 5-arg TradeOffer(ItemStack, ...) to 1.21.1 TradeOffer(TradedItem, ...)",
                        before,
                        oce.toString(),
                    )
                } else {
                    val buy2 = oce.getArgument(1)
                    val buy2Fqn = resolver.resolveExprType(buy2)?.replace('$', '.')
                    if (buy2Fqn != "net.minecraft.item.ItemStack" && !isItemStackEmptyExpr(buy2)) continue
                    val convertedBuy2 = if (isItemStackEmptyExpr(buy2)) {
                        parseExpr("java.util.Optional.empty()")
                    } else {
                        val inner = convertBuyStack(buy2, oce)
                        if (inner == null) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.trade-offer-ctor",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] TradeOffer second buy ItemStack '$buy2' is not provably free of custom 1.20.1 NBT/components; cannot losslessly convert to 1.21.1 Optional<TradedItem>."
                                )
                            )
                            continue
                        }
                        parseExpr("java.util.Optional.of($inner)")
                    }
                    val before = oce.toString()
                    oce.setArgument(0, convertedBuy1)
                    oce.setArgument(1, convertedBuy2)
                    mark(
                        "fabric.h1.trade-offer-ctor",
                        line,
                        "Migrate ${oce.arguments.size}-arg TradeOffer(ItemStack, ItemStack, ...) to 1.21.1 TradeOffer(TradedItem, Optional<TradedItem>, ...)",
                        before,
                        oce.toString(),
                    )
                }
            }
        }

        // Rule: fabric.h1.block-on-break-override
        // Paired-SDK verified: 1.20.1 void Block.onBreak(World, BlockPos, BlockState, PlayerEntity)
        // -> 1.21.1 BlockState Block.onBreak(World, BlockPos, BlockState, PlayerEntity).
        if (sdk.targetIndex?.hasMethod(
                "net.minecraft.block.Block",
                "onBreak",
                "(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/BlockState;Lnet/minecraft/entity/player/PlayerEntity;)Lnet/minecraft/block/BlockState;",
            ) != false
        ) {
            fun collectOwnedReturns(node: com.github.javaparser.ast.Node, out: MutableList<ReturnStmt>) {
                for (child in node.childNodes) {
                    when (child) {
                        is LambdaExpr, is TypeDeclaration<*> -> continue
                        is ObjectCreationExpr -> if (child.anonymousClassBody.isPresent) continue
                        is ReturnStmt -> out.add(child)
                        else -> collectOwnedReturns(child, out)
                    }
                }
            }
            fun isSuperOnBreakStmt(stmt: com.github.javaparser.ast.stmt.Statement): MethodCallExpr? {
                val expr = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
                if (expr.nameAsString != "onBreak" || expr.arguments.size != 4) return null
                return if (expr.scope.orElse(null) is SuperExpr) expr else null
            }
            for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                if (td.isInterface) continue
                if (td.annotations.any { it.nameAsString == "Mixin" || it.nameAsString == "org.spongepowered.asm.mixin.Mixin" }) continue
                if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.block.Block"))) continue
                for (m in td.methods) {
                    if (m.nameAsString != "onBreak" || !m.type.isVoidType || m.parameters.size != 4) continue
                    val p0 = resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.')
                    val p1 = resolver.resolveTypeFqn(m.parameters[1].type)?.replace('$', '.')
                    val p2 = resolver.resolveTypeFqn(m.parameters[2].type)?.replace('$', '.')
                    val p3 = resolver.resolveTypeFqn(m.parameters[3].type)?.replace('$', '.')
                    if (p0 != "net.minecraft.world.World" ||
                        p1 != "net.minecraft.util.math.BlockPos" ||
                        p2 != "net.minecraft.block.BlockState" ||
                        p3 != "net.minecraft.entity.player.PlayerEntity"
                    ) continue
                    val body = m.body.orElse(null) ?: continue
                    val line = m.begin.map { it.line }.orElse(1)
                    val stateParam = m.parameters[2].nameAsString
                    val blockStateTypeName = if (resolver.isSimpleNameSafeAt(m, "BlockState", "net.minecraft.block.BlockState", willImportTarget = true)) {
                        ensureImport(cu, "net.minecraft.block.BlockState")
                        "BlockState"
                    } else {
                        "net.minecraft.block.BlockState"
                    }
                    m.setType(com.github.javaparser.StaticJavaParser.parseType(blockStateTypeName))
                    val ownedReturns = mutableListOf<ReturnStmt>()
                    collectOwnedReturns(body, ownedReturns)
                    val stmts = body.statements
                    val firstSuper = stmts.firstOrNull()?.let { isSuperOnBreakStmt(it) }
                    val lastSuper = stmts.lastOrNull()?.let { isSuperOnBreakStmt(it) }
                    val superCount = stmts.count { isSuperOnBreakStmt(it) != null }
                    if (lastSuper != null && superCount == 1) {
                        for (ret in ownedReturns) {
                            if (ret.expression.isEmpty) ret.setExpression(NameExpr(stateParam))
                        }
                        stmts[stmts.size - 1] = ReturnStmt(lastSuper.clone())
                    } else if (firstSuper != null) {
                        val declStmt = parser.parseStatement("$blockStateTypeName _mpBreakState = $firstSuper;").result.orElseThrow()
                        stmts[0] = declStmt
                        for (ret in ownedReturns) {
                            if (ret.expression.isEmpty) ret.setExpression(NameExpr("_mpBreakState"))
                        }
                        val tail = stmts.lastOrNull()
                        if (tail !is ReturnStmt && tail !is ThrowStmt) {
                            body.addStatement(ReturnStmt(NameExpr("_mpBreakState")))
                        }
                    } else {
                        for (ret in ownedReturns) {
                            if (ret.expression.isEmpty) ret.setExpression(NameExpr(stateParam))
                        }
                        val tail = stmts.lastOrNull()
                        if (tail !is ReturnStmt && tail !is ThrowStmt) {
                            body.addStatement(ReturnStmt(NameExpr(stateParam)))
                        }
                    }
                    mark(
                        "fabric.h1.block-on-break-override",
                        line,
                        "Migrate Block.onBreak override return type from void to 1.21.1 BlockState",
                        "void onBreak(World, BlockPos, BlockState, PlayerEntity)",
                        "$blockStateTypeName onBreak(World, BlockPos, BlockState, PlayerEntity)",
                    )
                }
            }
        }

        // Rule: fabric.h1.baked-quad-factory
        // Paired-SDK verified: 1.21.1 BakedQuadFactory.bake (8 args) & uvLock (3 args) dropped trailing Identifier modelId.
        if (sdk.targetIndex?.hasMethod(
                "net.minecraft.client.render.model.BakedQuadFactory",
                "bake",
                "(Lorg/joml/Vector3f;Lorg/joml/Vector3f;Lnet/minecraft/client/render/model/json/ModelElementFace;Lnet/minecraft/client/texture/Sprite;Lnet/minecraft/util/math/Direction;Lnet/minecraft/client/render/model/ModelBakeSettings;Lnet/minecraft/client/render/model/json/ModelRotation;Z)Lnet/minecraft/client/render/model/BakedQuad;",
            ) != false
        ) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val isBake9 = mc.nameAsString == "bake" && mc.arguments.size == 9
                val isUvLock4 = mc.nameAsString == "uvLock" && mc.arguments.size == 4
                if (!isBake9 && !isUvLock4) continue
                val sc = mc.scope.orElse(null) ?: continue
                val scFqn = if (isUvLock4) {
                    (resolver.resolveStaticTypeExpr(sc) ?: resolver.resolveExprType(sc))?.replace('$', '.')
                } else {
                    resolver.resolveExprType(sc)?.replace('$', '.')
                }
                if (scFqn != "net.minecraft.client.render.model.BakedQuadFactory") continue
                val line = mc.begin.map { it.line }.orElse(1)
                val dropped = mc.arguments.last()
                if (!isPureExpr(dropped)) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.baked-quad-factory",
                            file,
                            line,
                            "[EVALUATION_ORDER_UNSAFE] Cannot drop side-effectful trailing Identifier argument '$dropped' in BakedQuadFactory.${mc.nameAsString}."
                        )
                    )
                    continue
                }
                val before = mc.toString()
                mc.arguments.removeAt(mc.arguments.size - 1)
                mark(
                    "fabric.h1.baked-quad-factory",
                    line,
                    "Drop removed trailing Identifier modelId argument from BakedQuadFactory.${mc.nameAsString}",
                    before,
                    mc.toString(),
                )
            }
            // @Mixin(BakedQuadFactory) handlers targeting bake/uvLock with removed 1.20.1 Identifier modelId param
            for (td in cu.findAll(TypeDeclaration::class.java).toList()) {
                if ("net.minecraft.client.render.model.BakedQuadFactory" !in resolver.resolveMixinTargets(td)) continue
                for (m in td.methods) {
                    val hookAnns = m.annotations.filterIsInstance<NormalAnnotationExpr>().filter { ann ->
                        ann.nameAsString in setOf(
                            "Inject", "org.spongepowered.asm.mixin.injection.Inject",
                            "Redirect", "org.spongepowered.asm.mixin.injection.Redirect",
                            "ModifyArg", "org.spongepowered.asm.mixin.injection.ModifyArg",
                            "ModifyVariable", "org.spongepowered.asm.mixin.injection.ModifyVariable",
                            "ModifyArgs", "org.spongepowered.asm.mixin.injection.ModifyArgs",
                        )
                    }
                    if (hookAnns.isEmpty()) continue
                    var targetsBake = false
                    var targetsUvLock = false
                    var isInjectOnly = true
                    val methodLits = mutableListOf<StringLiteralExpr>()
                    for (ann in hookAnns) {
                        if (ann.nameAsString != "Inject" && ann.nameAsString != "org.spongepowered.asm.mixin.injection.Inject") {
                            isInjectOnly = false
                        }
                        val methVal = getAnnotationAttr(ann, "method") ?: continue
                        for (lit in methVal.findAll(StringLiteralExpr::class.java)) {
                            val v = lit.value
                            if (v == "bake" || v.startsWith("bake(")) {
                                targetsBake = true
                                methodLits.add(lit)
                            } else if (v == "uvLock" || v.startsWith("uvLock(")) {
                                targetsUvLock = true
                                methodLits.add(lit)
                            }
                        }
                    }
                    if (!targetsBake && !targetsUvLock) continue
                    val idParamIdx = when {
                        targetsBake && m.parameters.size >= 9 &&
                            resolver.resolveTypeFqn(m.parameters[8].type)?.replace('$', '.') == "net.minecraft.util.Identifier" -> 8
                        targetsUvLock && m.parameters.size >= 4 &&
                            resolver.resolveTypeFqn(m.parameters[3].type)?.replace('$', '.') == "net.minecraft.util.Identifier" -> 3
                        else -> -1
                    }
                    val hasLegacyDesc = methodLits.any { it.value.contains("Lnet/minecraft/util/Identifier;") }
                    if (idParamIdx < 0 && !hasLegacyDesc) continue
                    val line = m.begin.map { it.line }.orElse(1)
                    val idParamName = if (idParamIdx >= 0) m.parameters[idParamIdx].nameAsString else null
                    val readsModelId = idParamName != null && m.body.map { body ->
                        body.findAll(NameExpr::class.java).any { it.nameAsString == idParamName }
                    }.orElse(false)
                    if (!isInjectOnly || readsModelId) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.baked-quad-factory",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] @Mixin(BakedQuadFactory) handler '${m.nameAsString}' depends on removed 1.20.1 Identifier modelId parameter; no lossless 1.21.1 equivalent exists."
                            )
                        )
                        continue
                    }
                    if (idParamIdx >= 0) m.parameters.removeAt(idParamIdx)
                    for (lit in methodLits) {
                        if (lit.value.contains("Lnet/minecraft/util/Identifier;")) {
                            lit.setString(lit.value.replace("Lnet/minecraft/util/Identifier;", ""))
                        }
                    }
                    mark(
                        "fabric.h1.baked-quad-factory",
                        line,
                        "Drop unused removed 1.20.1 Identifier modelId parameter from @Mixin(BakedQuadFactory) @Inject '${m.nameAsString}'",
                        "Identifier ${idParamName ?: "modelId"}",
                        "(removed)",
                    )
                }
            }
        }

        // Rule: fabric.h1.persistent-state-api
        // Paired-SDK verified: 1.21.1 PersistentState.writeNbt adds RegistryWrapper.WrapperLookup param and
        // PersistentStateManager.getOrCreate takes PersistentState.Type<>(supplier, (nbt, lookup) -> ..., null).
        if (sdk.targetIndex?.hasClass("net.minecraft.world.PersistentState\$Type") != false &&
            sdk.targetIndex?.hasMethod(
                "net.minecraft.world.PersistentState",
                "writeNbt",
                "(Lnet/minecraft/nbt/NbtCompound;Lnet/minecraft/registry/RegistryWrapper\$WrapperLookup;)Lnet/minecraft/nbt/NbtCompound;",
            ) != false
        ) {
            for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                if (td.isInterface) continue
                if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.world.PersistentState"))) continue
                for (m in td.methods) {
                    if (m.nameAsString != "writeNbt" || m.parameters.size != 1) continue
                    if (resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.') != "net.minecraft.nbt.NbtCompound") continue
                    val line = m.begin.map { it.line }.orElse(1)
                    val lookupType = com.github.javaparser.StaticJavaParser.parseType("net.minecraft.registry.RegistryWrapper.WrapperLookup")
                    m.addParameter(Parameter(lookupType, "_mpRegistryLookup"))
                    m.body.ifPresent { body ->
                        for (sc in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (sc.nameAsString == "writeNbt" && sc.arguments.size == 1 && sc.scope.orElse(null) is SuperExpr) {
                                sc.addArgument(NameExpr("_mpRegistryLookup"))
                            }
                        }
                    }
                    mark(
                        "fabric.h1.persistent-state-api",
                        line,
                        "Add 1.21.1 RegistryWrapper.WrapperLookup parameter to PersistentState.writeNbt override",
                        "writeNbt(NbtCompound)",
                        "writeNbt(NbtCompound, RegistryWrapper.WrapperLookup)",
                    )
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val sc = mc.scope.orElse(null) ?: continue
                if (resolver.resolveExprType(sc)?.replace('$', '.') != "net.minecraft.world.PersistentStateManager") continue
                val line = mc.begin.map { it.line }.orElse(1)
                if (mc.nameAsString == "getOrCreate" && mc.arguments.size == 3) {
                    val readFn = mc.getArgument(0)
                    val supplier = mc.getArgument(1)
                    val stateId = mc.getArgument(2)
                    if (!isPureExpr(readFn) && !isPureExpr(supplier)) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.persistent-state-api",
                                file,
                                line,
                                "[EVALUATION_ORDER_UNSAFE] Cannot safely reorder side-effectful readFn and supplier arguments in PersistentStateManager.getOrCreate."
                            )
                        )
                        continue
                    }
                    val uRead = unwrapExpr(readFn)
                    val deserExpr: Expression? = when (uRead) {
                        is MethodReferenceExpr -> {
                            if (!isPureExpr(uRead.scope)) null
                            else if (uRead.identifier == "new") parseExpr("(_mpNbt, _mpLookup) -> new ${uRead.scope}(_mpNbt)")
                            else parseExpr("(_mpNbt, _mpLookup) -> ${uRead.scope}.${uRead.identifier}(_mpNbt)")
                        }
                        is LambdaExpr -> {
                            if (uRead.parameters.size != 1) null
                            else {
                                val cloned = uRead.clone()
                                cloned.setEnclosingParameters(true)
                                val p0 = cloned.parameters[0]
                                if (p0.type.isUnknownType) {
                                    cloned.addParameter(Parameter(com.github.javaparser.ast.type.UnknownType(), "_mpLookup"))
                                } else {
                                    cloned.addParameter(
                                        Parameter(
                                            com.github.javaparser.StaticJavaParser.parseType("net.minecraft.registry.RegistryWrapper.WrapperLookup"),
                                            "_mpLookup",
                                        )
                                    )
                                }
                                cloned
                            }
                        }
                        is NameExpr, is FieldAccessExpr -> {
                            if (isPureExpr(uRead)) parseExpr("(_mpNbt, _mpLookup) -> $uRead.apply(_mpNbt)") else null
                        }
                        else -> null
                    }
                    if (deserExpr == null) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.persistent-state-api",
                                file,
                                line,
                                "[EVALUATION_ORDER_UNSAFE] Cannot safely adapt PersistentStateManager.getOrCreate deserializer '$readFn' to 1.21.1 PersistentState.Type."
                            )
                        )
                        continue
                    }
                    val before = mc.toString()
                    val typeObj = parseExpr("new net.minecraft.world.PersistentState.Type<>($supplier, $deserExpr, null)")
                    mc.setArguments(NodeList(typeObj, stateId.clone()))
                    mark(
                        "fabric.h1.persistent-state-api",
                        line,
                        "Migrate PersistentStateManager.getOrCreate(readFn, supplier, id) to 1.21.1 PersistentState.Type",
                        before,
                        mc.toString(),
                    )
                } else if (mc.nameAsString == "get" && mc.arguments.size == 2) {
                    val a0Fqn = resolver.resolveExprType(mc.getArgument(0))?.replace('$', '.')
                    if (a0Fqn != "net.minecraft.world.PersistentState.Type") {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.persistent-state-api",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] PersistentStateManager.get(Function, String) requires a 1.21.1 PersistentState.Type with a Supplier constructor not supplied by this call."
                            )
                        )
                    }
                }
            }
        }

        // Rule: fabric.h1.attribute-modifier-record
        // Paired-SDK verified: 1.21.1 EntityAttributeModifier became a record (value(), operation(), id(): Identifier)
        // and EntityAttributeModifier.Operation constants renamed to ADD_VALUE / ADD_MULTIPLIED_BASE / ADD_MULTIPLIED_TOTAL.
        if (sdk.targetIndex?.hasMethod("net.minecraft.entity.attribute.EntityAttributeModifier", "operation") != false &&
            sdk.targetIndex?.hasMethod("net.minecraft.entity.attribute.EntityAttributeModifier", "getOperation") != true
        ) {
            val opRenames = mapOf(
                "ADDITION" to "ADD_VALUE",
                "MULTIPLY_BASE" to "ADD_MULTIPLIED_BASE",
                "MULTIPLY_TOTAL" to "ADD_MULTIPLIED_TOTAL",
            )
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.arguments.isNotEmpty()) continue
                val sc = mc.scope.orElse(null) ?: continue
                if (resolver.resolveExprType(sc)?.replace('$', '.') != "net.minecraft.entity.attribute.EntityAttributeModifier") continue
                val line = mc.begin.map { it.line }.orElse(1)
                when (mc.nameAsString) {
                    "getOperation" -> {
                        val before = mc.toString()
                        mc.setName("operation")
                        mark(
                            "fabric.h1.attribute-modifier-record",
                            line,
                            "Replace EntityAttributeModifier.getOperation() with 1.21.1 record accessor operation()",
                            before,
                            mc.toString(),
                        )
                    }
                    "getValue" -> {
                        val before = mc.toString()
                        mc.setName("value")
                        mark(
                            "fabric.h1.attribute-modifier-record",
                            line,
                            "Replace EntityAttributeModifier.getValue() with 1.21.1 record accessor value()",
                            before,
                            mc.toString(),
                        )
                    }
                    "getId", "getName" -> {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.attribute-modifier-record",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] EntityAttributeModifier.${mc.nameAsString}() was removed/replaced by Identifier id() in 1.21.1 (UUID/String identity has no lossless mapping)."
                            )
                        )
                    }
                }
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (resolver.resolveTypeFqn(oce.type)?.replace('$', '.') != "net.minecraft.entity.attribute.EntityAttributeModifier") continue
                val line = oce.begin.map { it.line }.orElse(1)
                val a0Fqn = oce.arguments.firstOrNull()?.let { resolver.resolveExprType(it)?.replace('$', '.') }
                val isLegacyCtor = oce.arguments.size == 4 ||
                    (oce.arguments.size == 3 && (a0Fqn == "java.lang.String" || oce.getArgument(0) is StringLiteralExpr))
                if (isLegacyCtor) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.attribute-modifier-record",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] Legacy UUID/String EntityAttributeModifier constructor was replaced by (Identifier, double, Operation) in 1.21.1."
                        )
                    )
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val newConst = opRenames[fa.nameAsString] ?: continue
                if (resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') !=
                    "net.minecraft.entity.attribute.EntityAttributeModifier.Operation"
                ) continue
                val line = fa.begin.map { it.line }.orElse(1)
                val before = fa.toString()
                fa.setName(newConst)
                mark(
                    "fabric.h1.attribute-modifier-record",
                    line,
                    "Migrate EntityAttributeModifier.Operation.${before.substringAfterLast('.')} to 1.21.1 $newConst",
                    before,
                    fa.toString(),
                )
            }
            val staticOpPrefix = "net.minecraft.entity.attribute.EntityAttributeModifier.Operation."
            for (imp in cu.imports.toList()) {
                if (!imp.isStatic || imp.isAsterisk) continue
                val full = imp.nameAsString
                if (!full.startsWith(staticOpPrefix)) continue
                val oldConst = full.removePrefix(staticOpPrefix)
                val newConst = opRenames[oldConst] ?: continue
                val line = imp.begin.map { it.line }.orElse(1)
                imp.setName("$staticOpPrefix$newConst")
                for (ne in cu.findAll(NameExpr::class.java).toList()) {
                    if (ne.nameAsString == oldConst && resolver.resolveExprType(ne) == null) {
                        ne.setName(newConst)
                    }
                }
                mark(
                    "fabric.h1.attribute-modifier-record",
                    line,
                    "Migrate static import EntityAttributeModifier.Operation.$oldConst to 1.21.1 $newConst",
                    full,
                    "$staticOpPrefix$newConst",
                )
            }
        }

        // Rule: fabric.h1.living-entity-apply-food-effects
        // Paired-SDK bytecode proof: 1.20.1 private LivingEntity.applyFoodEffects(ItemStack, World, LivingEntity)
        // had a single vanilla caller inside LivingEntity.eatFood(World, ItemStack) passing (stack, world, this).
        // In 1.21.1 applyFoodEffects takes only (FoodComponent) and is still invoked at the exact same point in
        // eatFood(World, ItemStack, FoodComponent). Non-cancellable HEAD/TAIL @Inject handlers migrate losslessly
        // to @Inject(method="eatFood(...)", at=@At(value="INVOKE", target="...applyFoodEffects(FoodComponent)V")).
        if (sdk.targetIndex?.hasMethod(
                "net.minecraft.entity.LivingEntity",
                "applyFoodEffects",
                "(Lnet/minecraft/component/type/FoodComponent;)V",
            ) != false &&
            sdk.targetIndex?.hasMethod(
                "net.minecraft.entity.LivingEntity",
                "applyFoodEffects",
                "(Lnet/minecraft/item/ItemStack;Lnet/minecraft/world/World;Lnet/minecraft/entity/LivingEntity;)V",
            ) != true &&
            sdk.targetIndex?.hasMethod(
                "net.minecraft.entity.LivingEntity",
                "eatFood",
                "(Lnet/minecraft/world/World;Lnet/minecraft/item/ItemStack;Lnet/minecraft/component/type/FoodComponent;)Lnet/minecraft/item/ItemStack;",
            ) != false
        ) {
            val hookNames = setOf(
                "Inject", "org.spongepowered.asm.mixin.injection.Inject",
                "Redirect", "org.spongepowered.asm.mixin.injection.Redirect",
                "ModifyArg", "org.spongepowered.asm.mixin.injection.ModifyArg",
                "ModifyVariable", "org.spongepowered.asm.mixin.injection.ModifyVariable",
                "ModifyArgs", "org.spongepowered.asm.mixin.injection.ModifyArgs",
            )
            for (td in cu.findAll(TypeDeclaration::class.java).toList()) {
                if ("net.minecraft.entity.LivingEntity" !in resolver.resolveMixinTargets(td)) continue
                for (m in td.methods) {
                    val hookAnns = m.annotations.filterIsInstance<NormalAnnotationExpr>().filter { it.nameAsString in hookNames }
                    if (hookAnns.isEmpty()) continue
                    val matchingAnns = hookAnns.filter { ann ->
                        val mv = getAnnotationAttr(ann, "method") ?: return@filter false
                        mv.findAll(StringLiteralExpr::class.java).any { lit ->
                            lit.value == "applyFoodEffects" || lit.value.startsWith("applyFoodEffects(")
                        }
                    }
                    if (matchingAnns.isEmpty()) continue
                    val line = m.begin.map { it.line }.orElse(1)
                    if (matchingAnns.size != 1) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.living-entity-apply-food-effects",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] Multiple Mixin hooks on LivingEntity.applyFoodEffects cannot be migrated losslessly."
                            )
                        )
                        continue
                    }
                    val ann = matchingAnns[0]
                    val isInject = ann.nameAsString == "Inject" || ann.nameAsString == "org.spongepowered.asm.mixin.injection.Inject"
                    val isCancellable = getAnnotationAttr(ann, "cancellable")?.toString() == "true"
                    val has4LegacyParams = m.parameters.size == 4 &&
                        resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.') == "net.minecraft.item.ItemStack" &&
                        resolver.resolveTypeFqn(m.parameters[1].type)?.replace('$', '.') == "net.minecraft.world.World" &&
                        resolver.resolveTypeFqn(m.parameters[2].type)?.replace('$', '.') == "net.minecraft.entity.LivingEntity" &&
                        (resolver.resolveTypeFqn(m.parameters[3].type)?.replace('$', '.') == "org.spongepowered.asm.mixin.injection.callback.CallbackInfo" ||
                            m.parameters[3].type.asString() == "CallbackInfo")
                    val isAlready121 = m.parameters.size == 2 &&
                        resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.') == "net.minecraft.component.type.FoodComponent"
                    if (isAlready121) continue
                    val ciName = if (has4LegacyParams) m.parameters[3].nameAsString else null
                    val cancelsInBody = ciName != null && m.body.map { body ->
                        body.findAll(MethodCallExpr::class.java).any { mc ->
                            mc.nameAsString == "cancel" && mc.scope.map { it.toString() == ciName }.orElse(false)
                        }
                    }.orElse(false)
                    val atExpr = getAnnotationAttr(ann, "at")
                    val atPoint: String? = when (atExpr) {
                        is SingleMemberAnnotationExpr -> (atExpr.memberValue as? StringLiteralExpr)?.value
                        is NormalAnnotationExpr -> {
                            val pairs = atExpr.pairs
                            if (pairs.size == 1 && pairs[0].nameAsString == "value") {
                                (pairs[0].value as? StringLiteralExpr)?.value
                            } else null
                        }
                        else -> null
                    }
                    if (!isInject || isCancellable || cancelsInBody || !has4LegacyParams || (atPoint != "HEAD" && atPoint != "TAIL")) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.living-entity-apply-food-effects",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] @Mixin(LivingEntity) hook on removed 3-arg applyFoodEffects(ItemStack, World, LivingEntity) is cancellable, non-HEAD/TAIL, or non-standard and cannot map losslessly to 1.21.1 eatFood."
                            )
                        )
                        continue
                    }
                    val body = m.body.orElse(null) ?: continue
                    val stackParam = m.parameters[0].clone()
                    val worldParam = m.parameters[1].clone()
                    val targetParamName = m.parameters[2].nameAsString
                    val ciParamName = m.parameters[3].nameAsString
                    val newMethodStr = "eatFood(Lnet/minecraft/world/World;Lnet/minecraft/item/ItemStack;Lnet/minecraft/component/type/FoodComponent;)Lnet/minecraft/item/ItemStack;"
                    val shiftClause = if (atPoint == "TAIL") ", shift = org.spongepowered.asm.mixin.injection.At.Shift.AFTER" else ""
                    val newAtAnn = parser.parseAnnotation(
                        "@At(value = \"INVOKE\", target = \"Lnet/minecraft/entity/LivingEntity;applyFoodEffects(Lnet/minecraft/component/type/FoodComponent;)V\"$shiftClause)"
                    ).result.orElseThrow()
                    for (pair in ann.pairs) {
                        when (pair.nameAsString) {
                            "method" -> pair.setValue(StringLiteralExpr(newMethodStr))
                            "at" -> pair.setValue(newAtAnn)
                        }
                    }
                    val foodCompParam = Parameter(
                        com.github.javaparser.StaticJavaParser.parseType("net.minecraft.component.type.FoodComponent"),
                        "_mpFoodComponent",
                    )
                    val cirParam = Parameter(
                        com.github.javaparser.StaticJavaParser.parseType(
                            "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.item.ItemStack>"
                        ),
                        ciParamName,
                    )
                    m.setParameters(NodeList(worldParam, stackParam, foodCompParam, cirParam))
                    val usesTarget = body.findAll(NameExpr::class.java).any { it.nameAsString == targetParamName }
                    if (usesTarget) {
                        val bindStmt = parser.parseStatement(
                            "net.minecraft.entity.LivingEntity $targetParamName = (net.minecraft.entity.LivingEntity) (Object) this;"
                        ).result.orElseThrow()
                        body.statements.add(0, bindStmt)
                    }
                    mark(
                        "fabric.h1.living-entity-apply-food-effects",
                        line,
                        "Retarget @Mixin(LivingEntity) @Inject(applyFoodEffects, $atPoint) to 1.21.1 eatFood INVOKE applyFoodEffects(FoodComponent)",
                        "@Inject(method = \"applyFoodEffects\", at = @At(\"$atPoint\"))",
                        "@Inject(method = \"$newMethodStr\", at = @At(value = \"INVOKE\", target = \"...applyFoodEffects(FoodComponent)V\"$shiftClause))",
                    )
                }
            }
        }
    }

    // Reviewed Yarn 1.20.1+build.10 -> 1.21.1+build.3 selector aliases.
    // class_3222.method_26285 / method_26287 both return true *within* reach in
    // both SDKs. trySleep branches to TOO_FAR_AWAY on false. Do not invert the callback.
    private val selectorAliases = mapOf(
        ("net.minecraft.server.network.ServerPlayerEntity" to "isBedTooFarAway") to
            ("isBedWithinRange" to setOf(
                "(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/util/math/Direction;)Z",
                "(Lnet/minecraft/util/math/BlockPos;)Z",
            )),
    )

    private fun FilePassCtx.applyMixinSelectorRenames() {
        fun remap(ann: AnnotationExpr): String =
            (ann as? NormalAnnotationExpr)?.pairs?.firstOrNull { it.nameAsString == "remap" }?.value?.toString() ?: "true"
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val mixin = td.annotations.singleOrNull {
                resolver.resolveTypeName(it.nameAsString, it) == "org.spongepowered.asm.mixin.Mixin"
            } ?: continue
            if (remap(mixin) == "false") continue
            val targets = resolver.resolveExactMixinTargets(td) ?: continue
            for (method in td.methods) for (ann in method.annotations.filterIsInstance<NormalAnnotationExpr>()) {
                if (resolver.resolveTypeName(ann.nameAsString, ann) !in Fabric1201AstResolver.MIXIN_INJECTORS ||
                    remap(ann) == "false") continue
                val value = ann.pairs.singleOrNull { it.nameAsString == "method" }?.value ?: continue
                val selectors = if (value.isArrayInitializerExpr) value.asArrayInitializerExpr().values.toList() else listOf(value)
                for (literal in selectors.filterIsInstance<StringLiteralExpr>()) {
                    val raw = literal.asString()
                    val owner = targets.singleOrNull { candidate ->
                        val name = raw.removePrefix("L${candidate.replace('.', '/')};").substringBefore('(')
                        (candidate to name) in selectorAliases
                    } ?: continue
                    val prefix = "L${owner.replace('.', '/')};"
                    val spec = raw.removePrefix(prefix)
                    val old = spec.substringBefore('(')
                    val descriptor = spec.removePrefix(old)
                    val (replacement, reviewed) = selectorAliases.getValue(owner to old)
                    val before = sdk.sourceIndex?.findMethods(owner, old).orEmpty().toSet()
                    val after = sdk.targetIndex?.findMethods(owner, replacement).orEmpty().toSet()
                    val proven = if (descriptor.isEmpty()) before == reviewed && after == reviewed
                        else descriptor in reviewed && descriptor in before && descriptor in after
                    val line = literal.begin.map { it.line }.orElse(1)
                    if (!proven || targets.size != 1 || selectors.any { !it.isStringLiteralExpr } ||
                        remap(mixin) != "true" || remap(ann) != "true" ||
                        sdk.targetIndex?.hasMethod(owner, old) != false || sdk.sourceIndex?.hasMethod(owner, replacement) != false
                    ) {
                        refusals.add(RuleRefusal("fabric.h1.mixin-yarn-selector", file, line,
                            "[NON_LOSSLESS_FEATURE] Cannot prove a unique paired SDK selector rename for '$raw' on $owner."))
                        continue
                    }
                    val renamed = (if (raw.startsWith(prefix)) prefix else "") + replacement + descriptor
                    literal.setString(renamed)
                    mark("fabric.h1.mixin-yarn-selector", line,
                        "Preserve the Yarn injector target on $owner with the same JVM descriptor", raw, renamed)
                }
            }
        }
    }

    // FeatureRenderer.render packs the three trailing RGB floats into one int.
    // Only modify a selector when the handler observes exclusively the unchanged prefix.
    private fun FilePassCtx.applyFeatureRenderArgs() {
        val base = "net.minecraft.client.render.entity.feature.FeatureRenderer"
        val model = "Lnet/minecraft/client/render/entity/model/EntityModel;"
        val matrices = "Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I"
        val argsPrefix = "($model$model" + "Lnet/minecraft/util/Identifier;" + matrices + "Lnet/minecraft/entity/LivingEntity;FFFFFF"
        val oldDesc = argsPrefix + "FFF)V"
        val newDesc = argsPrefix + "I)V"
        fun prefixOnly(handler: MethodDeclaration): Boolean {
            val param = handler.parameters.singleOrNull() ?: return false
            if (!handler.type.isVoidType || handler.body.isEmpty ||
                resolver.resolveTypeFqn(param.type) != "org.spongepowered.asm.mixin.injection.invoke.arg.Args") return false
            val uses = handler.body.get().findAll(NameExpr::class.java).filter { it.nameAsString == param.nameAsString }
            return uses.isNotEmpty() && uses.all { ref ->
                val call = ref.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
                if (call.scope.orElse(null) !== ref) return@all false
                val arity = when (call.nameAsString) {
                    "get" -> 1
                    "set" -> 2
                    else -> return@all false
                }
                val slot = call.arguments.firstOrNull() as? IntegerLiteralExpr ?: return@all false
                call.arguments.size == arity && slot.value.toIntOrNull()?.let { it in 0..12 && slot.value == it.toString() } == true
            }
        }
        fun proven(index: Fabric1201SdkContext.BytecodeIndex?, owner: String, caller: String,
                   descriptor: String, target: String, excluded: String): Boolean {
            if (index == null || !index.hasMethod(base, "render", descriptor) ||
                !index.directParents(owner).contains(base)) return false
            val sites = index.staticCalls(owner, "render", caller) ?: return false
            return sites.count { it == target } == 1 && excluded !in sites
        }
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val mixin = td.annotations.singleOrNull {
                resolver.resolveTypeName(it.nameAsString, it) == "org.spongepowered.asm.mixin.Mixin"
            } ?: continue
            if (getAnnotationAttr(mixin, "remap")?.toString() == "false") continue
            for (handler in td.methods) for (ann in handler.annotations.filterIsInstance<NormalAnnotationExpr>()) {
                if (resolver.resolveTypeName(ann.nameAsString, ann) != "org.spongepowered.asm.mixin.injection.ModifyArgs") continue
                val at = getAnnotationAttr(ann, "at") as? NormalAnnotationExpr ?: continue
                if (resolver.resolveTypeName(at.nameAsString, at) != "org.spongepowered.asm.mixin.injection.At") continue
                if (listOf(ann, at).any { getAnnotationAttr(it, "remap")?.toString() == "false" }) continue
                val literal = getAnnotationAttr(at, "target") as? StringLiteralExpr ?: continue
                val old = literal.asString()
                if (!old.startsWith("Lnet/minecraft/client/render/entity/feature/") || !old.endsWith(";render$oldDesc")) continue
                val owner = old.substringBefore(';').drop(1).replace('/', '.')
                val replacement = old.removeSuffix(oldDesc) + newDesc
                val method = (getAnnotationAttr(ann, "method") as? StringLiteralExpr)?.asString()
                val caller = method?.takeIf { it.startsWith("render(") }?.removePrefix("render")
                val line = literal.begin.map { it.line }.orElse(1)
                if (resolver.resolveExactMixinTargets(td) != setOf(owner) || caller == null ||
                    (getAnnotationAttr(at, "value") as? StringLiteralExpr)?.asString() != "INVOKE" ||
                    listOf(mixin, ann, at).any { getAnnotationAttr(it, "remap")?.toString()?.let { v -> v != "true" } == true } ||
                    !prefixOnly(handler) || !proven(sdk.sourceIndex, owner, caller, oldDesc, old, replacement) ||
                    !proven(sdk.targetIndex, owner, caller, newDesc, replacement, old)
                ) {
                    refusals.add(RuleRefusal("fabric.h1.feature-render-args", file, line,
                        "[NON_LOSSLESS_FEATURE] Cannot prove a unique FeatureRenderer.render call and unchanged @ModifyArgs slots: $old"))
                    continue
                }
                literal.setString(replacement)
                mark("fabric.h1.feature-render-args", line, "Retarget the verified render invocation with packed color", old, replacement)
            }
        }
    }

    private fun FilePassCtx.applyWave11SdkRules() {
        fun isPureExpr(e: Expression): Boolean = when (val u = unwrapExpr(e)) {
            is LiteralExpr, is ThisExpr, is NameExpr, is LambdaExpr, is com.github.javaparser.ast.expr.TypeExpr -> true
            is FieldAccessExpr -> isPureExpr(u.scope)
            is MethodReferenceExpr -> isPureExpr(u.scope)
            else -> false
        }
        fun isSafeSettingsOrIntProviderExpr(e: Expression): Boolean {
            val u = unwrapExpr(e)
            if (isPureExpr(u)) return true
            if (u is MethodCallExpr) {
                val sc = u.scope.orElse(null) ?: return false
                val scType = (resolver.resolveStaticTypeExpr(sc) ?: resolver.resolveExprType(sc))?.replace('$', '.')
                val allowedOwner = when (scType) {
                    "net.minecraft.block.Block.Settings", "net.minecraft.block.AbstractBlock.Settings" ->
                        u.nameAsString in setOf("copy", "of", "create", "strength", "requiresTool", "sounds",
                            "luminance", "nonOpaque", "noCollision", "hardness", "resistance", "dropsNothing",
                            "ticksRandomly", "mapColor", "instrument", "pistonBehavior", "solid", "notSolid")
                    "net.minecraft.util.math.intprovider.UniformIntProvider",
                    "net.minecraft.util.math.intprovider.ConstantIntProvider",
                    "net.minecraft.util.math.intprovider.BiasedToBottomIntProvider",
                    "net.minecraft.util.math.intprovider.ClampedIntProvider",
                    "net.minecraft.util.math.intprovider.ClampedNormalIntProvider" -> u.nameAsString == "create"
                    else -> false
                }
                return allowedOwner && isSafeSettingsOrIntProviderExpr(sc) && u.arguments.all { isPureExpr(it) }
            }
            return false
        }

        // Both new expressions and direct super calls bind the same source constructors.
        val ore = "net.minecraft.block.ExperienceDroppingBlock"
        fun migrateOre(args: NodeList<Expression>, line: Int, node: com.github.javaparser.ast.Node) {
            val id = "fabric.h1.experience-dropping-block"
            fun settings(e: Expression) = resolver.resolveExprType(e)?.let {
                resolver.isSubtypeOrEqual(it, setOf("net.minecraft.block.AbstractBlock.Settings"))
            } == true
            fun provider(e: Expression) = resolver.resolveExprType(e)?.let {
                resolver.isSubtypeOrEqual(it, setOf("net.minecraft.util.math.intprovider.IntProvider"))
            } == true
            if (args.size == 2 && provider(args[0]) && settings(args[1])) return
            val settingsDesc = "Lnet/minecraft/block/AbstractBlock\$Settings;"
            val xpDesc = "Lnet/minecraft/util/math/intprovider/IntProvider;"
            val oldDesc = if (args.size == 1) "($settingsDesc)V" else "($settingsDesc$xpDesc)V"
            val verified = sdk.sdkPair == null || (
                sdk.sourceIndex?.getClass(ore)?.declaredConstructors?.any { it.signature == oldDesc } == true &&
                    sdk.targetIndex?.getClass(ore)?.declaredConstructors?.any { it.signature == "($xpDesc$settingsDesc)V" } == true &&
                    (args.size != 1 || sdk.targetIndex?.hasField("net.minecraft.util.math.intprovider.ConstantIntProvider", "ZERO") == true)
                )
            if (!verified || args.size !in 1..2 || !settings(args[0]) || (args.size == 2 && !provider(args[1]))) {
                refusals.add(RuleRefusal(id, file, line,
                    "[NON_LOSSLESS_FEATURE] Cannot prove the ExperienceDroppingBlock constructor and argument types: $node"))
                return
            }
            if (args.size == 2 && !args.all { isSafeSettingsOrIntProviderExpr(it) }) {
                refusals.add(RuleRefusal(id, file, line,
                    "[EVALUATION_ORDER_UNSAFE] Cannot safely swap ExperienceDroppingBlock arguments in $node."))
                return
            }
            val before = node.toString()
            val xp = if (args.size == 1) parseExpr("net.minecraft.util.math.intprovider.ConstantIntProvider.ZERO")
                else args.removeAt(1)
            args.add(0, xp)
            mark(id, line, "Migrate ExperienceDroppingBlock to (IntProvider, Settings)", before, node.toString())
        }
        for (call in cu.findAll(ObjectCreationExpr::class.java)) {
            if (resolver.resolveTypeFqn(call.type) == ore) migrateOre(call.arguments, call.begin.map { it.line }.orElse(1), call)
        }
        for (call in cu.findAll(ExplicitConstructorInvocationStmt::class.java)) {
            if (call.isThis) continue
            val td = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            if (td.extendedTypes.any { resolver.resolveTypeFqn(it) == ore }) {
                migrateOre(call.arguments, call.begin.map { it.line }.orElse(1), call)
            }
        }

        // Rule: fabric.h1.item-max-use-time
        // Paired-SDK verified: 1.20.1 Item.getMaxUseTime(ItemStack) -> 1.21.1 Item.getMaxUseTime(ItemStack, LivingEntity).
        if (sdk.targetIndex?.hasMethod(
                "net.minecraft.item.Item",
                "getMaxUseTime",
                "(Lnet/minecraft/item/ItemStack;Lnet/minecraft/entity/LivingEntity;)I",
            ) != false &&
            sdk.targetIndex?.hasMethod(
                "net.minecraft.item.Item",
                "getMaxUseTime",
                "(Lnet/minecraft/item/ItemStack;)I",
            ) != true
        ) {
            for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                if (td.isInterface) continue
                if (td.annotations.any { it.nameAsString == "Mixin" || it.nameAsString == "org.spongepowered.asm.mixin.Mixin" }) continue
                if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.item.Item"))) continue
                for (m in td.methods) {
                    if (m.nameAsString != "getMaxUseTime" || m.parameters.size != 1 || m.type.asString() != "int") continue
                    if (resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.') != "net.minecraft.item.ItemStack") continue
                    val line = m.begin.map { it.line }.orElse(1)
                    if (m.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).any { it.identifier == "_mpUser" }) {
                        refusals.add(RuleRefusal("fabric.h1.item-max-use-time", file, line,
                            "[AMBIGUOUS_TARGET] Generated parameter _mpUser conflicts with an existing name."))
                        continue
                    }
                    val livingType = if (resolver.isSimpleNameSafeAt(m, "LivingEntity", "net.minecraft.entity.LivingEntity", willImportTarget = true)) {
                        ensureImport(cu, "net.minecraft.entity.LivingEntity")
                        com.github.javaparser.StaticJavaParser.parseType("LivingEntity")
                    } else {
                        com.github.javaparser.StaticJavaParser.parseType("net.minecraft.entity.LivingEntity")
                    }
                    m.addParameter(Parameter(livingType, "_mpUser"))
                    m.body.ifPresent { body ->
                        for (sc in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (sc.nameAsString == "getMaxUseTime" && sc.arguments.size == 1 && sc.scope.orElse(null) is SuperExpr) {
                                sc.addArgument(NameExpr("_mpUser"))
                            }
                        }
                    }
                    mark(
                        "fabric.h1.item-max-use-time",
                        line,
                        "Add 1.21.1 LivingEntity parameter to Item.getMaxUseTime override",
                        "getMaxUseTime(ItemStack)",
                        "getMaxUseTime(ItemStack, LivingEntity)",
                    )
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "getMaxUseTime" || mc.arguments.size != 1) continue
                val sc = mc.scope.orElse(null) ?: continue
                val scFqn = resolver.resolveExprType(sc)?.replace('$', '.') ?: continue
                if (!resolver.isSubtypeOrEqual(scFqn, setOf("net.minecraft.item.Item"))) continue
                if (resolver.resolveExprType(mc.getArgument(0))?.replace('$', '.') != "net.minecraft.item.ItemStack") continue
                refusals.add(
                    RuleRefusal(
                        "fabric.h1.item-max-use-time",
                        file,
                        mc.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] 1-arg Item.getMaxUseTime(ItemStack) call requires a LivingEntity user argument in 1.21.1."
                    )
                )
            }
        }

        // Rule: fabric.h1.area-effect-cloud-color
        // Paired-SDK verified: 1.20.1 AreaEffectCloudEntity.setColor(int rgb) was removed in 1.21.1;
        // EntityEffectParticleEffect.create(ParticleTypes.ENTITY_EFFECT, ColorHelper.Argb.fullAlpha(rgb))
        // sets the exact ARGB ENTITY_EFFECT cloud particle color via setParticleType(...).
        if (sdk.targetIndex?.hasMethod("net.minecraft.entity.AreaEffectCloudEntity", "setColor") != true &&
            sdk.targetIndex?.hasMethod(
                "net.minecraft.particle.EntityEffectParticleEffect",
                "create",
                "(Lnet/minecraft/particle/ParticleType;I)Lnet/minecraft/particle/EntityEffectParticleEffect;",
            ) != false
        ) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val sc = mc.scope.orElse(null) ?: continue
                val scFqn = resolver.resolveExprType(sc)?.replace('$', '.') ?: continue
                if (!resolver.isSubtypeOrEqual(scFqn, setOf("net.minecraft.entity.AreaEffectCloudEntity"))) continue
                val line = mc.begin.map { it.line }.orElse(1)
                if (mc.nameAsString == "setColor" && mc.arguments.size == 1) {
                    val rgbArg = mc.getArgument(0)
                    val before = mc.toString()
                    mc.setName("setParticleType")
                    mc.setArguments(
                        NodeList(
                            parseExpr(
                                "net.minecraft.particle.EntityEffectParticleEffect.create(" +
                                    "net.minecraft.particle.ParticleTypes.ENTITY_EFFECT, " +
                                    "net.minecraft.util.math.ColorHelper.Argb.fullAlpha($rgbArg))"
                            )
                        )
                    )
                    mark(
                        "fabric.h1.area-effect-cloud-color",
                        line,
                        "Migrate removed AreaEffectCloudEntity.setColor(rgb) to 1.21.1 setParticleType(EntityEffectParticleEffect.create(...))",
                        before,
                        mc.toString(),
                    )
                } else if (mc.nameAsString == "getColor" && mc.arguments.isEmpty()) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.area-effect-cloud-color",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] AreaEffectCloudEntity.getColor() was removed in 1.21.1."
                        )
                    )
                }
            }
        }

        // Rule: fabric.h1.authlib-session-textures
        // Paired-SDK verified (Authlib 4 -> Authlib 6 in MC 1.21.1):
        // MinecraftSessionService.getTextures(profile, false).get(MinecraftProfileTexture.Type.{SKIN,CAPE,ELYTRA})
        // -> MinecraftSessionService.getTextures(profile).{skin(),cape(),elytra()}.
        // Fails closed when requireSecure != false or when raw Map<Type, MinecraftProfileTexture> is used directly.
        val sessionService = "com.mojang.authlib.minecraft.MinecraftSessionService"
        val textureRecord = "com.mojang.authlib.minecraft.MinecraftProfileTextures"
        val profileDesc = "Lcom/mojang/authlib/GameProfile;"
        val oldTextures = "(${profileDesc}Z)Ljava/util/Map;"
        val newTextures = "($profileDesc)Lcom/mojang/authlib/minecraft/MinecraftProfileTextures;"
        val authlibVerified = sdk.sourceIndex?.hasMethod(sessionService, "getTextures", oldTextures) == true &&
            sdk.targetIndex?.hasMethod(sessionService, "getTextures", newTextures) == true
        if (authlibVerified) {
            val texAccessors = mapOf(
                "SKIN" to "skin",
                "CAPE" to "cape",
                "ELYTRA" to "elytra",
            )
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "get" || mc.arguments.size != 1) continue
                val inner = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                if (inner.nameAsString != "getTextures" || inner.arguments.size != 2) continue
                val svcExpr = inner.scope.orElse(null) ?: continue
                if (resolver.resolveExprType(svcExpr)?.replace('$', '.') != "com.mojang.authlib.minecraft.MinecraftSessionService") continue
                val reqSecure = unwrapExpr(inner.getArgument(1))
                val isFalseLit = reqSecure is com.github.javaparser.ast.expr.BooleanLiteralExpr && !reqSecure.value
                val typeArg = unwrapExpr(mc.getArgument(0)) as? FieldAccessExpr
                val accessor = if (typeArg != null &&
                    resolver.resolveStaticTypeExpr(typeArg.scope)?.replace('$', '.') == "com.mojang.authlib.minecraft.MinecraftProfileTexture.Type"
                ) {
                    texAccessors[typeArg.nameAsString]
                } else null
                if (!isFalseLit || accessor == null ||
                    sdk.targetIndex?.hasMethod(textureRecord, accessor, "()Lcom/mojang/authlib/minecraft/MinecraftProfileTexture;") != true
                ) continue
                val line = mc.begin.map { it.line }.orElse(1)
                val before = mc.toString()
                val newInner = MethodCallExpr(svcExpr.clone(), "getTextures", NodeList(inner.getArgument(0).clone()))
                val repl = MethodCallExpr(newInner, accessor)
                mc.replace(repl)
                mark(
                    "fabric.h1.authlib-session-textures",
                    line,
                    "Migrate Authlib 4 getTextures(profile, false).get(Type.${typeArg!!.nameAsString}) to Authlib 6 getTextures(profile).$accessor()",
                    before,
                    repl.toString(),
                )
            }
        }
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            if (mc.nameAsString != "getTextures" || mc.arguments.size != 2) continue
            val svcExpr = mc.scope.orElse(null) ?: continue
            if (resolver.resolveExprType(svcExpr)?.replace('$', '.') != sessionService) continue
            refusals.add(RuleRefusal("fabric.h1.authlib-session-textures", file, mc.begin.map { it.line }.orElse(1),
                "[NON_LOSSLESS_FEATURE] Cannot prove a paired Authlib getTextures(profile, false) lookup with an exact texture accessor."))
        }

        // Rule: fabric.h1.sand-block-colored-falling
        // Paired-SDK verified: 1.20.1 SandBlock(int color, Settings) -> 1.21.1 ColoredFallingBlock(ColorCode, Settings).
        // Type rename SandBlock -> ColoredFallingBlock is handled declaratively by type-renames.tsv;
        // this rule wraps the leading int color argument in `new ColorCode(...)`.
        if (sdk.targetIndex?.hasClass("net.minecraft.block.ColoredFallingBlock") != false &&
            sdk.targetIndex?.hasClass("net.minecraft.util.ColorCode") != false
        ) {
            fun isIntLikeColorArg(e: Expression): Boolean {
                val u = unwrapExpr(e)
                if (u is com.github.javaparser.ast.expr.IntegerLiteralExpr) return true
                val fqn = resolver.resolveExprType(u)?.replace('$', '.')
                if (fqn != null) {
                    return fqn in setOf("int", "short", "byte", "char", "java.lang.Integer", "java.lang.Short", "java.lang.Byte")
                }
                return false
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (resolver.resolveTypeFqn(oce.type)?.replace('$', '.') != "net.minecraft.block.SandBlock") continue
                val line = oce.begin.map { it.line }.orElse(1)
                if (oce.arguments.size != 2) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.sand-block-colored-falling",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] Unexpected SandBlock constructor arity (${oce.arguments.size}); expected 1.20.1 (int color, AbstractBlock.Settings)."
                        )
                    )
                    continue
                }
                val a0 = oce.getArgument(0)
                val a1 = oce.getArgument(1)
                val a1Fqn = resolver.resolveExprType(a1)?.replace('$', '.')
                if (a1Fqn == null || !resolver.isSubtypeOrEqual(a1Fqn, setOf("net.minecraft.block.AbstractBlock.Settings"))) {
                    refusals.add(RuleRefusal("fabric.h1.sand-block-colored-falling", file, line,
                        "[NON_LOSSLESS_FEATURE] Cannot prove SandBlock settings argument '$a1'."))
                    continue
                }
                if (!isIntLikeColorArg(a0)) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.sand-block-colored-falling",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] SandBlock color argument '$a0' is not a provable int for ColorCode(int) wrapping."
                        )
                    )
                    continue
                }
                val before = oce.toString()
                oce.setArgument(0, parseExpr("new net.minecraft.util.ColorCode($a0)"))
                mark(
                    "fabric.h1.sand-block-colored-falling",
                    line,
                    "Wrap 1.20.1 SandBlock int color in 1.21.1 ColorCode(int) for ColoredFallingBlock",
                    before,
                    oce.toString(),
                )
            }
            for (ecis in cu.findAll(ExplicitConstructorInvocationStmt::class.java).toList()) {
                if (ecis.isThis) continue
                val td = ecis.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                val extendsSand = td.extendedTypes.any {
                    resolver.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.block.SandBlock"
                }
                if (!extendsSand) continue
                val line = ecis.begin.map { it.line }.orElse(1)
                if (ecis.arguments.size != 2) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.sand-block-colored-falling",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] Unexpected super(...) arity (${ecis.arguments.size}) in SandBlock subclass."
                        )
                    )
                    continue
                }
                val a0 = ecis.getArgument(0)
                val a1 = ecis.getArgument(1)
                val a1Fqn = resolver.resolveExprType(a1)?.replace('$', '.')
                if (a1Fqn == null || !resolver.isSubtypeOrEqual(a1Fqn, setOf("net.minecraft.block.AbstractBlock.Settings"))) {
                    refusals.add(RuleRefusal("fabric.h1.sand-block-colored-falling", file, line,
                        "[NON_LOSSLESS_FEATURE] Cannot prove SandBlock settings argument '$a1'."))
                    continue
                }
                if (!isIntLikeColorArg(a0)) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.sand-block-colored-falling",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] SandBlock super color argument '$a0' is not a provable int for ColorCode(int) wrapping."
                        )
                    )
                    continue
                }
                val before = ecis.toString()
                ecis.setArgument(0, parseExpr("new net.minecraft.util.ColorCode($a0)"))
                mark(
                    "fabric.h1.sand-block-colored-falling",
                    line,
                    "Wrap 1.20.1 SandBlock super(int, Settings) color in 1.21.1 ColorCode(int)",
                    before,
                    ecis.toString(),
                )
            }
        }

        // Rule: fabric.h1.fluid-drainable
        // Paired-SDK verified: 1.20.1 FluidDrainable.tryDrainFluid(WorldAccess, BlockPos, BlockState)
        // -> 1.21.1 FluidDrainable.tryDrainFluid(@Nullable PlayerEntity, WorldAccess, BlockPos, BlockState).
        if (sdk.targetIndex?.hasMethod(
                "net.minecraft.block.FluidDrainable",
                "tryDrainFluid",
                "(Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/world/WorldAccess;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/BlockState;)Lnet/minecraft/item/ItemStack;",
            ) != false &&
            sdk.targetIndex?.hasMethod(
                "net.minecraft.block.FluidDrainable",
                "tryDrainFluid",
                "(Lnet/minecraft/world/WorldAccess;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/BlockState;)Lnet/minecraft/item/ItemStack;",
            ) != true
        ) {
            for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                if (td.isInterface) continue
                if (td.annotations.any { it.nameAsString == "Mixin" || it.nameAsString == "org.spongepowered.asm.mixin.Mixin" }) continue
                if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.block.FluidDrainable"))) continue
                for (m in td.methods) {
                    if (m.nameAsString != "tryDrainFluid" || m.parameters.size != 3) continue
                    if (resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.') != "net.minecraft.world.WorldAccess") continue
                    if (resolver.resolveTypeFqn(m.parameters[1].type)?.replace('$', '.') != "net.minecraft.util.math.BlockPos") continue
                    if (resolver.resolveTypeFqn(m.parameters[2].type)?.replace('$', '.') != "net.minecraft.block.BlockState") continue
                    if (resolver.resolveTypeFqn(m.type)?.replace('$', '.') != "net.minecraft.item.ItemStack") continue
                    val line = m.begin.map { it.line }.orElse(1)
                    if (m.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).any { it.identifier == "_mpPlayer" }) {
                        refusals.add(RuleRefusal("fabric.h1.fluid-drainable", file, line,
                            "[AMBIGUOUS_TARGET] Generated parameter _mpPlayer conflicts with an existing name."))
                        continue
                    }
                    val playerType = if (resolver.isSimpleNameSafeAt(m, "PlayerEntity", "net.minecraft.entity.player.PlayerEntity", willImportTarget = true)) {
                        ensureImport(cu, "net.minecraft.entity.player.PlayerEntity")
                        com.github.javaparser.StaticJavaParser.parseType("PlayerEntity")
                    } else {
                        com.github.javaparser.StaticJavaParser.parseType("net.minecraft.entity.player.PlayerEntity")
                    }
                    val newParams = NodeList<Parameter>()
                    newParams.add(Parameter(playerType, "_mpPlayer"))
                    for (p in m.parameters) newParams.add(p.clone())
                    m.setParameters(newParams)
                    m.body.ifPresent { body ->
                        for (sc in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (sc.nameAsString == "tryDrainFluid" && sc.arguments.size == 3 && sc.scope.orElse(null) is SuperExpr) {
                                val newArgs = NodeList<Expression>(NameExpr("_mpPlayer"))
                                for (a in sc.arguments) newArgs.add(a.clone())
                                sc.setArguments(newArgs)
                            }
                        }
                    }
                    mark(
                        "fabric.h1.fluid-drainable",
                        line,
                        "Add leading 1.21.1 PlayerEntity parameter to FluidDrainable.tryDrainFluid override",
                        "tryDrainFluid(WorldAccess, BlockPos, BlockState)",
                        "tryDrainFluid(PlayerEntity, WorldAccess, BlockPos, BlockState)",
                    )
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "tryDrainFluid" || mc.arguments.size != 3) continue
                val sc = mc.scope.orElse(null) ?: continue
                val scFqn = resolver.resolveExprType(sc)?.replace('$', '.') ?: continue
                if (!resolver.isSubtypeOrEqual(scFqn, setOf("net.minecraft.block.FluidDrainable"))) continue
                refusals.add(
                    RuleRefusal(
                        "fabric.h1.fluid-drainable",
                        file,
                        mc.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] 1.20.1 3-arg FluidDrainable.tryDrainFluid(world, pos, state) gained a leading @Nullable PlayerEntity parameter in 1.21.1."
                    )
                )
            }
        }
    }

    // Enum constants have no MethodCallExpr to resolve. Accept only a unique fixed-arity
    // constructor or an exact literal signature. Never choose by declaration order.
    private fun FilePassCtx.selectMiningConstructor(td: EnumDeclaration, args: List<Expression>): ConstructorDeclaration? {
        if (td.constructors.any { c -> c.parameters.any { it.isVarArgs } || c.typeParameters.isNotEmpty() }) return null
        val candidates = td.constructors.filter { it.parameters.size == args.size }
        if (candidates.size == 1) return candidates.single()
        val types = args.map {
            when (unwrapExpr(it)) {
                is IntegerLiteralExpr -> "int"
                is StringLiteralExpr -> "java.lang.String"
                is com.github.javaparser.ast.expr.BooleanLiteralExpr -> "boolean"
                is com.github.javaparser.ast.expr.LongLiteralExpr -> "long"
                else -> return null
            }
        }
        return candidates.singleOrNull { ctor ->
            ctor.parameters.map { resolver.resolveTypeFqn(it.type) } == types
        }
    }

    /** Only the exact argument nodes consumed by the removed slots can disappear. */
    private fun FilePassCtx.forwardingSuperCalls(
        method: MethodDeclaration, owner: String, removed: Set<Int>,
    ): List<MethodCallExpr>? {
        val body = method.body.orElse(null) ?: return null
        val calls = body.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == method.nameAsString && it.arguments.size == method.parameters.size &&
                it.scope.orElse(null) is SuperExpr
        }
        val allowed = mutableListOf<NameExpr>()
        for (call in calls) {
            val scope = call.scope.get() as SuperExpr
            val parent = resolver.resolveExprType(scope) ?: return null
            if (scope.typeName.isPresent || call.typeArguments.isPresent ||
                call.findAncestor(MethodDeclaration::class.java).orElse(null) !== method ||
                !resolver.isSubtypeOrEqual(parent, setOf(owner))) return null
            for (i in removed) {
                val arg = unwrapExpr(call.getArgument(i)) as? NameExpr ?: return null
                if (arg.nameAsString != method.parameters[i].nameAsString) return null
                allowed.add(arg)
            }
            if (hasSymbolSolver) {
                val matches = runCatching {
                    val selected = call.resolve()
                    val declaring = selected.declaringType().qualifiedName
                    !selected.isStatic && declaring !in allTypes && sdk.sourceIndex?.hasClass(declaring) == true &&
                        resolver.isSubtypeOrEqual(declaring, setOf(owner)) &&
                        selected.numberOfParams == method.parameters.size && method.parameters.indices.all { i ->
                            selected.getParam(i).type.describe() == resolver.resolveTypeFqn(method.parameters[i].type)
                        } && selected.returnType.describe() == resolver.resolveTypeFqn(method.type)
                }.getOrNull()
                if (matches != true) return null
            } else {
                // Source-only analysis can bind the known vanilla signature only on
                // a direct vanilla superclass, with every formal forwarded unchanged.
                if (parent in allTypes || !parent.startsWith("net.minecraft.") ||
                    method.parameters.indices.any { i ->
                        (unwrapExpr(call.getArgument(i)) as? NameExpr)?.nameAsString != method.parameters[i].nameAsString
                    }) return null
            }
        }
        val names = removed.map { method.parameters[it].nameAsString }
        if (body.findAll(NameExpr::class.java).any { ref ->
                ref.nameAsString in names && allowed.none { it === ref }
            }) return null
        return calls
    }

    private fun FilePassCtx.applyClientAndPayloadRules() {
            // Rule: fabric.h1.textured-render-layers-atlas
            // Paired-SDK verified: Minecraft 1.21.1 deleted TexturedRenderLayers.addDefaultTextures(Consumer<SpriteIdentifier>)
            // (superseded by assets/*/atlases/*.json). Retire @Inject("addDefaultTextures") ONLY when target 1.21.1 bytecode
            // confirms deletion AND every sprite emitted by the handler is proven covered by assets/*/atlases/*.json;
            // fail closed with [NON_LOSSLESS_FEATURE] otherwise.
            if (sdk.targetIndex?.hasMethod("net.minecraft.client.render.TexturedRenderLayers", "addDefaultTextures") != true) {
                for (td in cu.findAll(TypeDeclaration::class.java).toList()) {
                    val targets = resolver.resolveMixinTargets(td)
                    if ("net.minecraft.client.render.TexturedRenderLayers" !in targets) continue
                    var retiredAnyMethod = false
                    for (m in td.methods.toList()) {
                        val mixinAnns = m.annotations.filterIsInstance<NormalAnnotationExpr>()
                        val selectors = setOf(
                            "addDefaultTextures",
                            "addDefaultTextures(Ljava/util/function/Consumer;)V",
                            "Lnet/minecraft/client/render/TexturedRenderLayers;addDefaultTextures(Ljava/util/function/Consumer;)V",
                        )
                        val methodValues = mixinAnns.flatMap { ann ->
                            ann.pairs.filter { it.nameAsString == "method" }.map { it.value }
                        }
                        val targetsAddDefault = methodValues.any { expr ->
                            expr.findAll(StringLiteralExpr::class.java).any {
                                it.value in selectors || it.value.endsWith(";addDefaultTextures(Ljava/util/function/Consumer;)V")
                            }
                        }
                        val isOverwrite = m.nameAsString == "addDefaultTextures" && m.annotations.any {
                            it.nameAsString == "Overwrite" || it.nameAsString == "org.spongepowered.asm.mixin.Overwrite"
                        }
                        if (!targetsAddDefault && !isOverwrite) continue
                        val line = m.begin.map { it.line }.orElse(1)
                        val hook = m.annotations.singleOrNull() as? NormalAnnotationExpr
                        val raw = methodValues.singleOrNull()
                        val selector = if (raw is com.github.javaparser.ast.expr.ArrayInitializerExpr) raw.values.singleOrNull() else raw
                        val proofError = if (isOverwrite ||
                            hook?.nameAsString !in setOf("Inject", "org.spongepowered.asm.mixin.injection.Inject") ||
                            (selector as? StringLiteralExpr)?.value !in selectors ||
                            resolver.resolveExactMixinTargets(td) != setOf("net.minecraft.client.render.TexturedRenderLayers")
                        ) {
                            "expected one @Inject selector for TexturedRenderLayers.addDefaultTextures"
                        } else {
                            proveAddDefaultTexturesAtlasCoverage(m, file, resolver, parsed, allTypes, constIdCtx, info.resourceRoots)
                        }
                        if (proofError != null) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.textured-render-layers-atlas",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] @Mixin(TexturedRenderLayers) targets removed 1.20.1 addDefaultTextures and cannot be retired safely: $proofError."
                                )
                            )
                            continue
                        }
                        m.remove()
                        retiredAnyMethod = true
                        mark(
                            "fabric.h1.textured-render-layers-atlas",
                            line,
                            "Retire dead @Mixin(TexturedRenderLayers) @Inject(addDefaultTextures) proven covered by assets/*/atlases/*.json",
                            "@Inject(addDefaultTextures)",
                            "(retired; covered by atlas JSON)",
                        )
                    }
                    if (retiredAnyMethod && td.members.isEmpty()) {
                        sdk.recordRetiredMixinClass(root, resolver.typeDeclFqn(td).replace('$', '.'))
                    }
                }
            }

            // Rule: fabric.h1.tameable-wolf-api (+ 5-arg MobEntity.initialize override migration)
            // Paired-SDK verified:
            //   - 1.20.1 TameableEntity.setTamed(boolean) always called updateAttributesForTamed(); 1.21.1 -> setTamed(boolean, true)
            //   - 1.20.1 @Mixin(TameableEntity subclass) @Inject("setTamed")(boolean, CallbackInfo) -> (boolean, boolean, CallbackInfo)
            //   - 1.21.1 WolfEntity.setCollarColor(DyeColor) became private -> explicit [NON_LOSSLESS_FEATURE] refusal on external calls
            //   - 1.20.1 5-arg MobEntity.initialize(..., NbtCompound) override -> 4-arg when entityNbt unused/forwarded, refuse if read
            run {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString == "setTamed" && mc.arguments.size == 1 &&
                        sdk.targetIndex?.hasMethod("net.minecraft.entity.passive.TameableEntity", "setTamed", "(ZZ)V") != false
                    ) {
                        val sc = mc.scope.orElse(null)
                        val ownerFqn = if (sc != null) {
                            resolver.resolveExprType(sc)?.replace('$', '.')
                        } else {
                            val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                            if (td != null) resolver.resolveMixinTargets(td).firstOrNull() ?: resolver.typeDeclFqn(td) else null
                        }
                        if (ownerFqn != null && resolver.isSubtypeOrEqual(ownerFqn, setOf("net.minecraft.entity.passive.TameableEntity"))) {
                            val before = mc.toString()
                            mc.addArgument(com.github.javaparser.ast.expr.BooleanLiteralExpr(true))
                            mark(
                                "fabric.h1.tameable-wolf-api",
                                mc.begin.map { it.line }.orElse(1),
                                "Migrate 1-arg TameableEntity.setTamed(boolean) to 1.21.1 setTamed(boolean, true)",
                                before,
                                mc.toString(),
                            )
                        }
                    } else if (mc.nameAsString == "setCollarColor" && mc.arguments.size == 1) {
                        val sc = mc.scope.orElse(null)
                        val isExternalWolfCall = sc != null && sc !is ThisExpr && sc !is SuperExpr &&
                            resolver.resolveExprType(sc)?.replace('$', '.') == "net.minecraft.entity.passive.WolfEntity"
                        if (isExternalWolfCall) {
                            val isPrivateInTarget = sdk.targetIndex?.getClass("net.minecraft.entity.passive.WolfEntity")
                                ?.declaredMethods
                                ?.firstOrNull { it.name == "setCollarColor" }
                                ?.let { javassist.Modifier.isPrivate(it.modifiers) }
                                ?: true
                            if (isPrivateInTarget) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.tameable-wolf-api",
                                        file,
                                        mc.begin.map { it.line }.orElse(1),
                                        "[NON_LOSSLESS_FEATURE] WolfEntity.setCollarColor(DyeColor) became private in 1.21.1 and cannot be invoked directly on an external WolfEntity instance."
                                    )
                                )
                            }
                        }
                    }
                }
                for (td in cu.findAll(TypeDeclaration::class.java).toList()) {
                    val tdFqn = resolver.typeDeclFqn(td).replace('$', '.')
                    val targets = resolver.resolveMixinTargets(td)
                    val isTameableMixin = targets.any { resolver.isSubtypeOrEqual(it, setOf("net.minecraft.entity.passive.TameableEntity")) }
                    if (isTameableMixin) {
                        for (m in td.methods) {
                            val injectAnn = m.annotations.firstOrNull {
                                it.nameAsString == "Inject" || it.nameAsString == "org.spongepowered.asm.mixin.injection.Inject"
                            } as? NormalAnnotationExpr ?: continue
                            val methodPair = injectAnn.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                            val setTamedLits = methodPair.value.findAll(StringLiteralExpr::class.java).filter {
                                it.value == "setTamed" || it.value == "setTamed(Z)V" || it.value.endsWith(";setTamed(Z)V")
                            }
                            if (setTamedLits.isEmpty()) continue
                            if (m.parameters.size != 2) continue
                            if (m.parameters[0].type.asString() != "boolean" ||
                                resolver.resolveTypeFqn(m.parameters[1].type)?.replace('$', '.') != "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"
                            ) continue
                            val existingNames = m.parameters.map { it.nameAsString }.toSet()
                            val updName = if ("updateAttributes" !in existingNames) "updateAttributes" else "modporterUpdateAttrs"
                            for (lit in setTamedLits) {
                                if (lit.value.endsWith("(Z)V")) lit.setString(lit.value.removeSuffix("(Z)V") + "(ZZ)V")
                            }
                            m.parameters.add(1, Parameter(PrimitiveType.booleanType(), updName))
                            mark(
                                "fabric.h1.tameable-wolf-api",
                                m.begin.map { it.line }.orElse(1),
                                "Add 1.21.1 boolean updateAttributes parameter to @Mixin(TameableEntity) @Inject(setTamed)",
                                "@Inject(setTamed)(boolean, CallbackInfo)",
                                "@Inject(setTamed)(boolean, boolean $updName, CallbackInfo)",
                            )
                        }
                    }
                    // 5-arg MobEntity subclass initialize(ServerWorldAccess, LocalDifficulty, SpawnReason, EntityData, NbtCompound) override
                    val isMobSub = resolver.isSubtypeOrEqual(tdFqn, setOf("net.minecraft.entity.mob.MobEntity"))
                    if (isMobSub) {
                        for (m in td.methods) {
                            if (m.nameAsString != "initialize" || m.parameters.size != 5) continue
                            val pFqns = m.parameters.map { resolver.resolveTypeFqn(it.type)?.replace('$', '.') }
                            if (pFqns != listOf(
                                    "net.minecraft.world.ServerWorldAccess",
                                    "net.minecraft.world.LocalDifficulty",
                                    "net.minecraft.entity.SpawnReason",
                                    "net.minecraft.entity.EntityData",
                                    "net.minecraft.nbt.NbtCompound",
                                )
                            ) continue
                            val nbtName = m.parameters[4].nameAsString
                            val superCalls = forwardingSuperCalls(m, "net.minecraft.entity.mob.MobEntity", setOf(4))
                            if (superCalls == null) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.mob-initialize-mixin",
                                        file,
                                        m.begin.map { it.line }.orElse(1),
                                        "[NON_LOSSLESS_FEATURE] Cannot prove unused or direct super forwarding of MobEntity.initialize NbtCompound parameter '$nbtName'."
                                    )
                                )
                                continue
                            }
                            val before = m.declarationAsString
                            m.parameters.removeAt(4)
                            for (sc in superCalls) sc.arguments.removeAt(4)
                            mark(
                                "fabric.h1.mob-initialize-mixin",
                                m.begin.map { it.line }.orElse(1),
                                "Remove 5th NbtCompound parameter from MobEntity.initialize override and super.initialize call for 1.21.1",
                                before,
                                m.declarationAsString,
                            )
                        }
                    }
                }
            }

            // Rule: fabric.h1.concrete-powder-shadow
            // Paired-SDK verified: net.minecraft.block.ConcretePowderBlock.hardenedState changed
            // from BlockState (1.20.1) to Block (1.21.1).
            if (sdk.targetIndex?.hasClass("net.minecraft.block.ConcretePowderBlock") != false) {
                fun isShadowedInBody(ne: NameExpr, boundary: com.github.javaparser.ast.Node, targetName: String): Boolean {
                    var cur: com.github.javaparser.ast.Node? = ne.parentNode.orElse(null)
                    while (cur != null && cur !== boundary) {
                        when (val node = cur) {
                            is MethodDeclaration -> if (node.parameters.any { it.nameAsString == targetName }) return true
                            is com.github.javaparser.ast.body.ConstructorDeclaration -> if (node.parameters.any { it.nameAsString == targetName }) return true
                            is LambdaExpr -> if (node.parameters.any { it.nameAsString == targetName }) return true
                            is com.github.javaparser.ast.stmt.CatchClause -> if (node.parameter.nameAsString == targetName) return true
                            is com.github.javaparser.ast.stmt.ForEachStmt -> if (node.variable.variables.any { it.nameAsString == targetName }) return true
                            is BlockStmt -> {
                                val enclosingStmt = node.statements.firstOrNull { st -> st === ne || st.findAll(NameExpr::class.java).any { it === ne } }
                                for (st in node.statements) {
                                    if (st === enclosingStmt) break
                                    if (st is com.github.javaparser.ast.stmt.ExpressionStmt) {
                                        val vde = st.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr
                                        if (vde != null && vde.variables.any { it.nameAsString == targetName }) return true
                                    }
                                }
                            }
                        }
                        cur = cur.parentNode.orElse(null)
                    }
                    return false
                }
                for (td in cu.findAll(TypeDeclaration::class.java).toList()) {
                    val targets = resolver.resolveMixinTargets(td)
                    if ("net.minecraft.block.ConcretePowderBlock" !in targets) continue
                    for (m in td.methods) {
                        val accAnn = m.annotations.firstOrNull {
                            it.nameAsString == "Accessor" || it.nameAsString == "org.spongepowered.asm.mixin.gen.Accessor"
                        } ?: continue
                        val targetField = when (accAnn) {
                            is SingleMemberAnnotationExpr -> (accAnn.memberValue as? StringLiteralExpr)?.value
                            is NormalAnnotationExpr -> accAnn.pairs.firstOrNull { it.nameAsString == "value" }
                                ?.let { (it.value as? StringLiteralExpr)?.value }
                            else -> null
                        } ?: if (m.nameAsString == "getHardenedState") "hardenedState" else null
                        if (targetField == "hardenedState" &&
                            resolver.resolveTypeFqn(m.type)?.replace('$', '.') == "net.minecraft.block.BlockState"
                        ) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.concrete-powder-shadow",
                                    file,
                                    m.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] @Accessor ConcretePowderBlock.hardenedState changed type from BlockState to Block in 1.21.1; cannot preserve BlockState accessor return type."
                                )
                            )
                        }
                    }
                    for (field in td.fields) {
                        val hasShadow = field.annotations.any {
                            it.nameAsString == "Shadow" || it.nameAsString == "org.spongepowered.asm.mixin.Shadow"
                        }
                        if (!hasShadow) continue
                        val hardenedVar = field.variables.firstOrNull { it.nameAsString == "hardenedState" } ?: continue
                        if (resolver.resolveTypeFqn(hardenedVar.type)?.replace('$', '.') != "net.minecraft.block.BlockState") continue
                        val hasMutable = field.annotations.any {
                            it.nameAsString == "Mutable" || it.nameAsString == "org.spongepowered.asm.mixin.Mutable"
                        }
                        val hasWrite = td.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { assign ->
                            val t = assign.target
                            (t is NameExpr && t.nameAsString == "hardenedState" && !isShadowedInBody(t, td, "hardenedState")) ||
                                (t is FieldAccessExpr && t.scope is ThisExpr && t.nameAsString == "hardenedState")
                        }
                        if (hasMutable || hasWrite || field.variables.size != 1) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.concrete-powder-shadow",
                                    file,
                                    field.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] Mutable or multi-declarator @Shadow ConcretePowderBlock.hardenedState changed type from BlockState to Block in 1.21.1."
                                )
                            )
                            continue
                        }
                        val blockType = if (resolver.isSimpleNameSafeAt(
                                field,
                                "Block",
                                "net.minecraft.block.Block",
                                willImportTarget = true,
                                allowVarCollision = false,
                            )
                        ) {
                            ensureImport(cu, "net.minecraft.block.Block")
                            com.github.javaparser.StaticJavaParser.parseType("Block")
                        } else {
                            com.github.javaparser.StaticJavaParser.parseType("net.minecraft.block.Block")
                        }
                        val before = field.toString().trim()
                        hardenedVar.setType(blockType)
                        // Rewrite reads of hardenedState / this.hardenedState inside methods of td -> .getDefaultState()
                        for (m in td.methods) {
                            val body = m.body.orElse(null) ?: continue
                            val thisAccesses = body.findAll(FieldAccessExpr::class.java).filter { fa ->
                                fa.scope is ThisExpr && fa.nameAsString == "hardenedState"
                            }
                            for (fa in thisAccesses) {
                                val parentCall = fa.parentNode.orElse(null) as? MethodCallExpr
                                if (parentCall != null && parentCall.scope.orElse(null) === fa && parentCall.nameAsString == "getDefaultState") continue
                                fa.replace(MethodCallExpr(fa.clone(), "getDefaultState"))
                            }
                            val nameRefs = body.findAll(NameExpr::class.java).filter { ne ->
                                ne.nameAsString == "hardenedState" && !isShadowedInBody(ne, td, "hardenedState")
                            }
                            for (ne in nameRefs) {
                                val parentCall = ne.parentNode.orElse(null) as? MethodCallExpr
                                if (parentCall != null && parentCall.scope.orElse(null) === ne && parentCall.nameAsString == "getDefaultState") continue
                                ne.replace(MethodCallExpr(ne.clone(), "getDefaultState"))
                            }
                        }
                        mark(
                            "fabric.h1.concrete-powder-shadow",
                            field.begin.map { it.line }.orElse(1),
                            "Migrate @Shadow ConcretePowderBlock.hardenedState from BlockState to 1.21.1 Block and preserve BlockState reads via getDefaultState()",
                            before,
                            field.toString().trim(),
                        )
                    }
                }
            }

            // Rule: fabric.h1.tool-item-ctor
            // 1.20.1 4-arg SwordItem/PickaxeItem/AxeItem/ShovelItem/HoeItem(mat, dmg, spd, settings)
            //   -> 1.21.1 (mat, settings.attributeModifiers(<Tool>.createAttributeModifiers(mat, dmg, spd)))
            // 1.20.1 5-arg MiningToolItem(dmg, spd, mat, tag, settings)
            //   -> 1.21.1 (mat, tag, settings.attributeModifiers(MiningToolItem.createAttributeModifiers(mat, dmg, spd)))
            run {
                val fourArgTools = setOf(
                    "net.minecraft.item.SwordItem",
                    "net.minecraft.item.PickaxeItem",
                    "net.minecraft.item.AxeItem",
                    "net.minecraft.item.ShovelItem",
                    "net.minecraft.item.HoeItem",
                )
                fun isSideEffectFreeMat(e: Expression): Boolean {
                    val u = unwrapExpr(e)
                    return u is NameExpr || (u is FieldAccessExpr && (u.scope is NameExpr || u.scope is ThisExpr || u.scope is FieldAccessExpr))
                }
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    val fqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    val line = oce.begin.map { it.line }.orElse(1)
                    if (fqn in fourArgTools && oce.arguments.size == 4) {
                        val mat = oce.getArgument(0)
                        val dmg = oce.getArgument(1)
                        val spd = oce.getArgument(2)
                        val settings = oce.getArgument(3)
                        if (!isSideEffectFreeMat(mat)) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.tool-item-ctor",
                                    file,
                                    line,
                                    "[EVALUATION_ORDER_UNSAFE] Cannot safely duplicate non-trivial ToolMaterial expression '$mat' when migrating $fqn constructor to 1.21.1 createAttributeModifiers."
                                )
                            )
                            continue
                        }
                        val before = oce.toString()
                        val modOwner = if (fqn == "net.minecraft.item.SwordItem") "net.minecraft.item.SwordItem" else "net.minecraft.item.MiningToolItem"
                        val wrappedSettings = parseExpr("($settings).attributeModifiers($modOwner.createAttributeModifiers($mat, $dmg, $spd))")
                        oce.setArguments(NodeList(mat.clone(), wrappedSettings))
                        mark(
                            "fabric.h1.tool-item-ctor",
                            line,
                            "Migrate 4-arg $fqn constructor to 1.21.1 settings.attributeModifiers(createAttributeModifiers(...))",
                            before,
                            oce.toString(),
                        )
                    } else if (fqn == "net.minecraft.item.MiningToolItem" && oce.arguments.size == 5) {
                        val dmg = oce.getArgument(0)
                        val spd = oce.getArgument(1)
                        val mat = oce.getArgument(2)
                        val tag = oce.getArgument(3)
                        val settings = oce.getArgument(4)
                        if (!isSideEffectFreeMat(mat)) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.tool-item-ctor",
                                    file,
                                    line,
                                    "[EVALUATION_ORDER_UNSAFE] Cannot safely duplicate non-trivial ToolMaterial expression '$mat' when migrating MiningToolItem constructor."
                                )
                            )
                            continue
                        }
                        val before = oce.toString()
                        val wrappedSettings = parseExpr("($settings).attributeModifiers(net.minecraft.item.MiningToolItem.createAttributeModifiers($mat, $dmg, $spd))")
                        oce.setArguments(NodeList(mat.clone(), tag.clone(), wrappedSettings))
                        mark(
                            "fabric.h1.tool-item-ctor",
                            line,
                            "Migrate 5-arg MiningToolItem constructor to 1.21.1 3-arg constructor with createAttributeModifiers",
                            before,
                            oce.toString(),
                        )
                    }
                }
                for (ecis in cu.findAll(ExplicitConstructorInvocationStmt::class.java).toList()) {
                    if (ecis.isThis) continue
                    val td = ecis.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                    val parentFqns = td.extendedTypes.mapNotNull { resolver.resolveTypeFqn(it)?.replace('$', '.') }
                    val line = ecis.begin.map { it.line }.orElse(1)
                    val fourArgParent = parentFqns.firstOrNull { it in fourArgTools }
                    if (fourArgParent != null && ecis.arguments.size == 4) {
                        val mat = ecis.getArgument(0)
                        val dmg = ecis.getArgument(1)
                        val spd = ecis.getArgument(2)
                        val settings = ecis.getArgument(3)
                        if (!isSideEffectFreeMat(mat)) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.tool-item-ctor",
                                    file,
                                    line,
                                    "[EVALUATION_ORDER_UNSAFE] Cannot safely duplicate non-trivial ToolMaterial expression '$mat' in super(...) call to $fourArgParent."
                                )
                            )
                            continue
                        }
                        val before = ecis.toString()
                        val modOwner = if (fourArgParent == "net.minecraft.item.SwordItem") "net.minecraft.item.SwordItem" else "net.minecraft.item.MiningToolItem"
                        val wrappedSettings = parseExpr("($settings).attributeModifiers($modOwner.createAttributeModifiers($mat, $dmg, $spd))")
                        ecis.setArguments(NodeList(mat.clone(), wrappedSettings))
                        mark(
                            "fabric.h1.tool-item-ctor",
                            line,
                            "Migrate 4-arg super(...) to $fourArgParent to 1.21.1 createAttributeModifiers",
                            before,
                            ecis.toString(),
                        )
                    } else if ("net.minecraft.item.MiningToolItem" in parentFqns && ecis.arguments.size == 5) {
                        val dmg = ecis.getArgument(0)
                        val spd = ecis.getArgument(1)
                        val mat = ecis.getArgument(2)
                        val tag = ecis.getArgument(3)
                        val settings = ecis.getArgument(4)
                        if (!isSideEffectFreeMat(mat)) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.tool-item-ctor",
                                    file,
                                    line,
                                    "[EVALUATION_ORDER_UNSAFE] Cannot safely duplicate non-trivial ToolMaterial expression '$mat' in super(...) call to MiningToolItem."
                                )
                            )
                            continue
                        }
                        val before = ecis.toString()
                        val wrappedSettings = parseExpr("($settings).attributeModifiers(net.minecraft.item.MiningToolItem.createAttributeModifiers($mat, $dmg, $spd))")
                        ecis.setArguments(NodeList(mat.clone(), tag.clone(), wrappedSettings))
                        mark(
                            "fabric.h1.tool-item-ctor",
                            line,
                            "Migrate 5-arg super(...) to MiningToolItem to 1.21.1 createAttributeModifiers",
                            before,
                            ecis.toString(),
                        )
                    }
                }
            }

            // Rule: fabric.h1.painting-variant-datapack (remove migrated dead Registries.PAINTING_VARIANT fields/helpers)
            val filePaintingEdits = paintingPlan.editsByFile[file]
            if (filePaintingEdits != null) {
                for (fd in filePaintingEdits.fieldsToRemove) {
                    val line = fd.begin.map { it.line }.orElse(1)
                    fd.remove()
                    mark(
                        "fabric.h1.painting-variant-datapack",
                        line,
                        "Remove code-registered PaintingVariant field migrated to data-driven 1.21.1 painting_variant JSON",
                        "PaintingVariant Registry.register",
                        "data/<ns>/painting_variant/<path>.json",
                    )
                }
                for (md in filePaintingEdits.helpersToRemove) {
                    val line = md.begin.map { it.line }.orElse(1)
                    md.remove()
                    mark(
                        "fabric.h1.painting-variant-datapack",
                        line,
                        "Remove dead Registries.PAINTING_VARIANT helper method migrated to 1.21.1 datapack JSON",
                        md.nameAsString,
                        "(removed)",
                    )
                }
                for (stmt in filePaintingEdits.stmtsToRemove) {
                    val line = stmt.begin.map { it.line }.orElse(1)
                    stmt.remove()
                    mark(
                        "fabric.h1.painting-variant-datapack",
                        line,
                        "Remove code-registered PaintingVariant statement migrated to 1.21.1 datapack JSON",
                        "Registry.register(Registries.PAINTING_VARIANT, ...)",
                        "(datapack JSON)",
                    )
                }
                for (unusedFqn in listOf(
                    "net.minecraft.entity.decoration.painting.PaintingVariant",
                    "net.minecraft.registry.Registries",
                    "net.minecraft.registry.Registry",
                    "net.minecraft.util.Identifier",
                )) {
                    val simple = unusedFqn.substringAfterLast('.')
                    val stillUsed = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple } ||
                        cu.findAll(NameExpr::class.java).any { it.nameAsString == simple }
                    if (!stillUsed) {
                        cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == unusedFqn }
                    }
                }
            }

            // Rule: fabric.h1.nbt-io-size-tracker
            // Paired-SDK verified: NbtIo.readCompressed(InputStream|File) -> readCompressed(InputStream|Path, NbtSizeTracker.ofUnlimitedBytes())
            if (sdk.targetIndex?.hasMethod("net.minecraft.nbt.NbtIo", "readCompressed", "(Ljava/io/InputStream;Lnet/minecraft/nbt/NbtSizeTracker;)Lnet/minecraft/nbt/NbtCompound;") != false &&
                sdk.targetIndex?.hasMethod("net.minecraft.nbt.NbtSizeTracker", "ofUnlimitedBytes", "()Lnet/minecraft/nbt/NbtSizeTracker;") != false
            ) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "readCompressed" || mc.arguments.size != 1) continue
                    val sc = mc.scope.orElse(null) ?: continue
                    if (resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') != "net.minecraft.nbt.NbtIo") continue
                    val arg = mc.getArgument(0)
                    val argFqn = resolver.resolveExprType(arg)?.replace('$', '.')
                    val line = mc.begin.map { it.line }.orElse(1)
                    val before = mc.toString()
                    when {
                        argFqn != null && (resolver.isSubtypeOrEqual(argFqn, setOf("java.io.InputStream")) || argFqn == "java.nio.file.Path") -> {
                            mc.addArgument(parseExpr("net.minecraft.nbt.NbtSizeTracker.ofUnlimitedBytes()"))
                            mark(
                                "fabric.h1.nbt-io-size-tracker",
                                line,
                                "Add NbtSizeTracker.ofUnlimitedBytes() argument to 1-arg NbtIo.readCompressed",
                                before,
                                mc.toString(),
                            )
                        }
                        argFqn == "java.io.File" -> {
                            val pathArg = if (arg is NameExpr || arg is FieldAccessExpr) parseExpr("$arg.toPath()") else parseExpr("($arg).toPath()")
                            mc.setArgument(0, pathArg)
                            mc.addArgument(parseExpr("net.minecraft.nbt.NbtSizeTracker.ofUnlimitedBytes()"))
                            mark(
                                "fabric.h1.nbt-io-size-tracker",
                                line,
                                "Migrate NbtIo.readCompressed(File) to 1.21.1 NbtIo.readCompressed(file.toPath(), NbtSizeTracker.ofUnlimitedBytes())",
                                before,
                                mc.toString(),
                            )
                        }
                        else -> {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.nbt-io-size-tracker",
                                    file,
                                    line,
                                    "[AMBIGUOUS_TARGET] NbtIo.readCompressed($arg) has unproven argument type '$argFqn'; cannot prove InputStream/Path/File mapping."
                                )
                            )
                        }
                    }
                }
            }

            // Rule: fabric.h1.structure-processor-codec
            // Paired-SDK verified: StructureProcessorType.codec() changed return type from Codec<P> to MapCodec<P> in 1.21.1.
            if (sdk.targetIndex?.hasMethod("net.minecraft.structure.processor.StructureProcessorType", "codec", "()Lcom/mojang/serialization/MapCodec;") != false) {
                fun tryMigrateCodecInitToMapCodec(initExpr: Expression): Expression? {
                    val u = unwrapExpr(initExpr) as? MethodCallExpr ?: return null
                    val sc = u.scope.orElse(null) ?: return null
                    val scFqn = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.')
                    return when {
                        scFqn == "com.mojang.serialization.Codec" && u.nameAsString == "unit" && u.arguments.size == 1 -> {
                            parseExpr("com.mojang.serialization.MapCodec.unit(${u.getArgument(0)})")
                        }
                        scFqn == "com.mojang.serialization.codecs.RecordCodecBuilder" && u.nameAsString == "create" && u.arguments.size == 1 -> {
                            parseExpr("com.mojang.serialization.codecs.RecordCodecBuilder.mapCodec(${u.getArgument(0)})")
                        }
                        else -> null
                    }
                }
                fun handleStructureProcessorCodecExpr(codecExpr: Expression, anchorLine: Int) {
                    val u = unwrapExpr(codecExpr)
                    val directMigrated = tryMigrateCodecInitToMapCodec(u)
                    if (directMigrated != null) {
                        val before = u.toString()
                        u.replace(directMigrated)
                        mark(
                            "fabric.h1.structure-processor-codec",
                            anchorLine,
                            "Migrate StructureProcessorType inline Codec to MapCodec for 1.21.1",
                            before,
                            directMigrated.toString(),
                        )
                        return
                    }
                    // Check reference to a static/instance Codec<P> field on the enclosing class
                    val enclosingTd = u.findAncestor(TypeDeclaration::class.java).orElse(null)
                    val fieldName = when (u) {
                        is NameExpr -> u.nameAsString
                        is FieldAccessExpr -> if (enclosingTd != null &&
                            resolver.resolveStaticTypeExpr(u.scope)?.replace('$', '.') == resolver.typeDeclFqn(enclosingTd).replace('$', '.')
                        ) u.nameAsString else null
                        else -> null
                    }
                    if (enclosingTd != null && fieldName != null) {
                        val fdVar = enclosingTd.fields.firstNotNullOfOrNull { fd ->
                            fd.variables.firstOrNull { it.nameAsString == fieldName }?.let { fd to it }
                        }
                        if (fdVar != null) {
                            val (fd, vd) = fdVar
                            val typeFqn = resolver.resolveTypeFqn(fd.elementType)?.replace('$', '.')
                            if (typeFqn == "com.mojang.serialization.MapCodec") return
                            if (typeFqn == "com.mojang.serialization.Codec") {
                                val ownerFqn = resolver.typeDeclFqn(enclosingTd).replace('$', '.')
                                // Ensure field is not referenced elsewhere as a Codec
                                var usedElsewhere = false
                                for ((of, ocu) in parsed) {
                                    val or = if (of == file) resolver else Fabric1201AstResolver(ocu, allTypes)
                                    for (ne in ocu.findAll(NameExpr::class.java)) {
                                        if (ne === u || ne.nameAsString != fieldName) continue
                                        val parent = ne.parentNode.orElse(null)
                                        if (parent is FieldAccessExpr && parent.nameAsString == fieldName) continue
                                        val ntd = ne.findAncestor(TypeDeclaration::class.java).orElse(null)
                                        if (ntd != null && or.typeDeclFqn(ntd).replace('$', '.') == ownerFqn) {
                                            usedElsewhere = true
                                        }
                                    }
                                    for (fa in ocu.findAll(FieldAccessExpr::class.java)) {
                                        if (fa === u || fa.nameAsString != fieldName) continue
                                        if (or.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') == ownerFqn) {
                                            usedElsewhere = true
                                        }
                                    }
                                }
                                val init = vd.initializer.orElse(null)
                                val migratedInit = init?.let(::tryMigrateCodecInitToMapCodec)
                                if (!usedElsewhere && migratedInit != null) {
                                    val before = "${fd.elementType} ${vd.nameAsString} = $init"
                                    val typeArgs = (fd.elementType as? ClassOrInterfaceType)?.typeArguments?.orElse(null)
                                    val mapCodecTypeStr = if (typeArgs != null && typeArgs.isNonEmpty) {
                                        "com.mojang.serialization.MapCodec<${typeArgs.joinToString(", ")}>"
                                    } else {
                                        "com.mojang.serialization.MapCodec"
                                    }
                                    fd.setAllTypes(com.github.javaparser.StaticJavaParser.parseType(mapCodecTypeStr))
                                    vd.setInitializer(migratedInit)
                                    mark(
                                        "fabric.h1.structure-processor-codec",
                                        fd.begin.map { it.line }.orElse(anchorLine),
                                        "Migrate StructureProcessorType field '${vd.nameAsString}' from Codec to MapCodec for 1.21.1",
                                        before,
                                        "$mapCodecTypeStr ${vd.nameAsString} = $migratedInit",
                                    )
                                } else {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.h1.structure-processor-codec",
                                            file,
                                            anchorLine,
                                            "[NON_LOSSLESS_FEATURE] StructureProcessorType codec field '$fieldName' cannot be losslessly converted to MapCodec (usedElsewhere=$usedElsewhere, initializer='$init')."
                                        )
                                    )
                                }
                                return
                            }
                        }
                    }
                    val exprType = resolver.resolveExprType(u)?.replace('$', '.')
                    if (exprType == "com.mojang.serialization.Codec") {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.structure-processor-codec",
                                file,
                                anchorLine,
                                "[NON_LOSSLESS_FEATURE] StructureProcessorType requires MapCodec in 1.21.1, but expression '$u' is a non-convertible Codec."
                            )
                        )
                    }
                }
                for (cast in cu.findAll(CastExpr::class.java).toList()) {
                    val castFqn = resolver.resolveTypeFqn(cast.type)?.replace('$', '.') ?: continue
                    if (castFqn != "net.minecraft.structure.processor.StructureProcessorType") continue
                    val lam = unwrapExpr(cast.expression) as? LambdaExpr ?: continue
                    if (lam.parameters.isNotEmpty()) continue
                    val bodyExpr = when (val b = lam.body) {
                        is ExpressionStmt -> b.expression
                        is BlockStmt -> (b.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                        else -> null
                    } ?: continue
                    handleStructureProcessorCodecExpr(bodyExpr, cast.begin.map { it.line }.orElse(1))
                }
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) ?: continue
                    val scFqn = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.')
                    if (scFqn == "net.minecraft.structure.processor.StructureProcessorType" && mc.nameAsString == "register" && mc.arguments.size == 2) {
                        handleStructureProcessorCodecExpr(mc.getArgument(1), mc.begin.map { it.line }.orElse(1))
                    } else if (scFqn == "net.minecraft.registry.Registry" && mc.nameAsString == "register" && mc.arguments.size == 3) {
                        val regArg = unwrapExpr(mc.getArgument(0))
                        val isProcReg = (regArg is FieldAccessExpr && regArg.nameAsString == "STRUCTURE_PROCESSOR" &&
                            resolver.resolveStaticTypeExpr(regArg.scope)?.replace('$', '.') == "net.minecraft.registry.Registries")
                        if (isProcReg) {
                            val lam = unwrapExpr(mc.getArgument(2)) as? LambdaExpr ?: continue
                            if (lam.parameters.isNotEmpty()) continue
                            val bodyExpr = when (val b = lam.body) {
                                is ExpressionStmt -> b.expression
                                is BlockStmt -> (b.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                                else -> null
                            } ?: continue
                            handleStructureProcessorCodecExpr(bodyExpr, mc.begin.map { it.line }.orElse(1))
                        }
                    }
                }
            }

            // Rule: fabric.h1.block-pathfinding-api
            // Paired-SDK verified: AbstractBlock.canPathfindThrough(BlockState, BlockView, BlockPos, NavigationType)
            //   -> canPathfindThrough(BlockState, NavigationType) in 1.21.1.
            if (sdk.targetIndex?.hasMethod("net.minecraft.block.AbstractBlock", "canPathfindThrough", "(Lnet/minecraft/block/BlockState;Lnet/minecraft/entity/ai/pathing/NavigationType;)Z") != false &&
                sdk.targetIndex?.hasMethod("net.minecraft.block.AbstractBlock", "canPathfindThrough", "(Lnet/minecraft/block/BlockState;Lnet/minecraft/world/BlockView;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/entity/ai/pathing/NavigationType;)Z") != true
            ) {
                for (m in cu.findAll(MethodDeclaration::class.java).toList()) {
                    if (m.nameAsString != "canPathfindThrough" || m.parameters.size != 4) continue
                    val td = m.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                    if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.block.AbstractBlock"))) continue
                    val pTypes = m.parameters.map { resolver.resolveTypeFqn(it.type)?.replace('$', '.') }
                    if (pTypes != listOf(
                            "net.minecraft.block.BlockState",
                            "net.minecraft.world.BlockView",
                            "net.minecraft.util.math.BlockPos",
                            "net.minecraft.entity.ai.pathing.NavigationType",
                        )
                    ) continue
                    val worldParam = m.parameters[1].nameAsString
                    val posParam = m.parameters[2].nameAsString
                    val superCalls = forwardingSuperCalls(m, "net.minecraft.block.AbstractBlock", setOf(1, 2))
                    val line = m.begin.map { it.line }.orElse(1)
                    if (superCalls == null) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.block-pathfinding-api",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] Cannot prove unused or direct super forwarding of BlockView/BlockPos parameters ('$worldParam'/'$posParam')."
                            )
                        )
                        continue
                    }
                    val beforeSig = "${m.nameAsString}(${m.parameters.joinToString(", ")})"
                    for (sc in superCalls) {
                        sc.arguments.removeAt(2)
                        sc.arguments.removeAt(1)
                    }
                    m.parameters.removeAt(2)
                    m.parameters.removeAt(1)
                    mark(
                        "fabric.h1.block-pathfinding-api",
                        line,
                        "Migrate 4-arg AbstractBlock.canPathfindThrough override to 1.21.1 2-arg signature",
                        beforeSig,
                        "${m.nameAsString}(${m.parameters.joinToString(", ")})",
                    )
                }
            }

            // Rule: fabric.h1.confirm-link-screen
            // Paired-SDK verified: ConfirmLinkScreen.opening(String url, Screen parent, boolean trusted)
            //   -> ConfirmLinkScreen.opening(Screen parent, String url, boolean trusted) in 1.21.1.
            if (sdk.targetIndex?.hasMethod("net.minecraft.client.gui.screen.ConfirmLinkScreen", "opening", "(Lnet/minecraft/client/gui/screen/Screen;Ljava/lang/String;Z)Lnet/minecraft/client/gui/widget/ButtonWidget\$PressAction;") != false &&
                sdk.targetIndex?.hasMethod("net.minecraft.client.gui.screen.ConfirmLinkScreen", "opening", "(Ljava/lang/String;Lnet/minecraft/client/gui/screen/Screen;Z)Lnet/minecraft/client/gui/widget/ButtonWidget\$PressAction;") != true
            ) {
                // A field read (including an unqualified one) may change across the
                // other argument. Only a literal or this commutes with arbitrary code.
                fun invariant(e: Expression) = unwrapExpr(e) is LiteralExpr || unwrapExpr(e) is ThisExpr
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "opening" || mc.arguments.size != 3) continue
                    val sc = mc.scope.orElse(null) ?: continue
                    if (resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') != "net.minecraft.client.gui.screen.ConfirmLinkScreen") continue
                    val a0 = mc.getArgument(0)
                    val a1 = mc.getArgument(1)
                    val a0Fqn = if (a0 is StringLiteralExpr) "java.lang.String" else resolver.resolveExprType(a0)?.replace('$', '.')
                    val a1Fqn = resolver.resolveExprType(a1)?.replace('$', '.')
                    if (a0Fqn != "java.lang.String") continue
                    if (a1Fqn == null || !resolver.isSubtypeOrEqual(a1Fqn, setOf("net.minecraft.client.gui.screen.Screen"))) continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    if (!invariant(a0) && !invariant(a1)) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.confirm-link-screen",
                                file,
                                line,
                                "[EVALUATION_ORDER_UNSAFE] Cannot safely swap side-effectful arguments ($a0, $a1) in ConfirmLinkScreen.opening."
                            )
                        )
                        continue
                    }
                    val before = mc.toString()
                    val a0Clone = a0.clone()
                    val a1Clone = a1.clone()
                    mc.setArgument(0, a1Clone)
                    mc.setArgument(1, a0Clone)
                    mark(
                        "fabric.h1.confirm-link-screen",
                        line,
                        "Swap ConfirmLinkScreen.opening(url, parent, trusted) to 1.21.1 (parent, url, trusted)",
                        before,
                        mc.toString(),
                    )
                }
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
                val (matched, payRefusals) = rewritePayloadUsages(file, cu, resolver, payloadChannels, parser, constIdCtx)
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

    private fun collectMigratedShapedRecipeTypeIds(
        parsed: Map<Path, CompilationUnit>,
        allTypes: Map<String, TypeDeclaration<*>>,
        constIdCtx: ConstIdContext,
        migratedSerializerFqns: Set<String>,
    ): Set<String> {
        val out = linkedSetOf<String>()
        val resolvers = parsed.mapValues { (_, cu) -> Fabric1201AstResolver(cu, allTypes) }

        fun isMigratedSerializerExpr(expr: Expression, r: Fabric1201AstResolver): Boolean {
            val u = unwrapExpr(expr)
            if (u is ObjectCreationExpr) {
                val fqn = r.resolveTypeFqn(u.type)?.replace('$', '.')
                if (fqn != null && fqn in migratedSerializerFqns) return true
            }
            val exprFqn = r.resolveExprType(u)?.replace('$', '.')
            return exprFqn != null && exprFqn in migratedSerializerFqns
        }

        fun isRecipeSerializerRegistryArg(expr: Expression, r: Fabric1201AstResolver, cu: CompilationUnit): Boolean {
            val u = unwrapExpr(expr)
            if (u is FieldAccessExpr && u.nameAsString == "RECIPE_SERIALIZER") {
                return r.resolveStaticTypeExpr(u.scope)?.replace('$', '.') == "net.minecraft.registry.Registries"
            }
            if (u is NameExpr && u.nameAsString == "RECIPE_SERIALIZER") {
                return cu.imports.any {
                    it.isStatic && (it.nameAsString == "net.minecraft.registry.Registries.RECIPE_SERIALIZER" ||
                        (it.isAsterisk && it.nameAsString == "net.minecraft.registry.Registries"))
                }
            }
            return false
        }

        fun resolveLocalExpr(expr: Expression, locals: Map<String, Expression>): Expression {
            val u = unwrapExpr(expr)
            return if (u is NameExpr && u.nameAsString in locals) unwrapExpr(locals[u.nameAsString]!!) else u
        }

        fun evalIdToString(expr: Expression, file: Path, locals: Map<String, Expression>): String? {
            val u = resolveLocalExpr(expr, locals)
            constIdCtx.evalIdentifierExpr(u, file)?.let { (ns, p) -> return "$ns:$p" }
            constIdCtx.evalStringExpr(u, file)?.let { s -> return if (':' in s) s else "minecraft:$s" }
            return null
        }

        data class RegHelper(
            val file: Path,
            val ownerFqn: String,
            val ownerSimple: String,
            val methodName: String,
            val paramCount: Int,
            val idIdx: Int,
            val serIdx: Int,
            val constNamespace: String?,
        )
        val helpers = mutableListOf<RegHelper>()

        for ((file, cu) in parsed) {
            val r = resolvers[file]!!
            // 1. Direct Registry.register(Registries.RECIPE_SERIALIZER, id, ser) and RecipeSerializer.register(id, ser)
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                val sc = mc.scope.orElse(null)
                val scFqn = sc?.let { r.resolveStaticTypeExpr(it)?.replace('$', '.') }
                if (mc.nameAsString == "register" && mc.arguments.size == 3 && scFqn == "net.minecraft.registry.Registry") {
                    if (isRecipeSerializerRegistryArg(mc.getArgument(0), r, cu) &&
                        isMigratedSerializerExpr(mc.getArgument(2), r)
                    ) {
                        val locals = mutableMapOf<String, Expression>()
                        mc.findAncestor(BlockStmt::class.java).ifPresent { blk ->
                            for (v in blk.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
                                v.initializer.ifPresent { locals[v.nameAsString] = it }
                            }
                        }
                        evalIdToString(mc.getArgument(1), file, locals)?.let { out.add(it) }
                    }
                } else if (mc.nameAsString == "register" && mc.arguments.size == 2 &&
                    scFqn == "net.minecraft.recipe.RecipeSerializer" &&
                    isMigratedSerializerExpr(mc.getArgument(1), r)
                ) {
                    constIdCtx.evalStringExpr(mc.getArgument(0), file)?.let { s ->
                        out.add(if (':' in s) s else "minecraft:$s")
                    }
                }
            }

            // 2. Helper methods wrapping Registry.register(Registries.RECIPE_SERIALIZER, idArg, serParam)
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val ownerFqn = r.typeDeclFqn(td).replace('$', '.')
                val ownerSimple = td.nameAsString
                for (md in td.methods) {
                    val body = md.body.orElse(null) ?: continue
                    val paramNames = md.parameters.map { it.nameAsString }
                    val locals = mutableMapOf<String, Expression>()
                    for (v in body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
                        v.initializer.ifPresent { locals[v.nameAsString] = it }
                    }
                    for (mc in body.findAll(MethodCallExpr::class.java)) {
                        if (mc.nameAsString != "register" || mc.arguments.size != 3) continue
                        val scFqn = mc.scope.orElse(null)?.let { r.resolveStaticTypeExpr(it)?.replace('$', '.') }
                        if (scFqn != "net.minecraft.registry.Registry") continue
                        if (!isRecipeSerializerRegistryArg(mc.getArgument(0), r, cu)) continue
                        val serArg = unwrapExpr(mc.getArgument(2)) as? NameExpr ?: continue
                        val serIdx = paramNames.indexOf(serArg.nameAsString)
                        if (serIdx < 0) continue
                        val idExpr = resolveLocalExpr(mc.getArgument(1), locals)
                        when {
                            idExpr is NameExpr && idExpr.nameAsString in paramNames -> {
                                helpers.add(RegHelper(file, ownerFqn, ownerSimple, md.nameAsString, md.parameters.size, paramNames.indexOf(idExpr.nameAsString), serIdx, null))
                            }
                            idExpr is ObjectCreationExpr && idExpr.arguments.size == 2 &&
                                r.resolveTypeFqn(idExpr.type)?.replace('$', '.') == "net.minecraft.util.Identifier" -> {
                                val pathArg = unwrapExpr(idExpr.getArgument(1)) as? NameExpr ?: continue
                                val idIdx = paramNames.indexOf(pathArg.nameAsString)
                                val ns = constIdCtx.evalStringExpr(idExpr.getArgument(0), file)
                                if (idIdx >= 0 && ns != null) {
                                    helpers.add(RegHelper(file, ownerFqn, ownerSimple, md.nameAsString, md.parameters.size, idIdx, serIdx, ns))
                                }
                            }
                            idExpr is MethodCallExpr && idExpr.nameAsString == "of" && idExpr.arguments.size == 2 &&
                                idExpr.scope.orElse(null)?.let { r.resolveStaticTypeExpr(it)?.replace('$', '.') } == "net.minecraft.util.Identifier" -> {
                                val pathArg = unwrapExpr(idExpr.getArgument(1)) as? NameExpr ?: continue
                                val idIdx = paramNames.indexOf(pathArg.nameAsString)
                                val ns = constIdCtx.evalStringExpr(idExpr.getArgument(0), file)
                                if (idIdx >= 0 && ns != null) {
                                    helpers.add(RegHelper(file, ownerFqn, ownerSimple, md.nameAsString, md.parameters.size, idIdx, serIdx, ns))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (helpers.isNotEmpty()) {
            for ((cFile, cCu) in parsed) {
                val cr = resolvers[cFile]!!
                for (call in cCu.findAll(MethodCallExpr::class.java)) {
                    for (h in helpers) {
                        if (call.nameAsString != h.methodName || call.arguments.size != h.paramCount) continue
                        val sc = call.scope.orElse(null)
                        val ownerMatches = if (sc == null) {
                            cFile == h.file
                        } else {
                            val scFqn = cr.resolveStaticTypeExpr(sc)?.replace('$', '.')
                            scFqn == h.ownerFqn || sc.toString() == h.ownerSimple
                        }
                        if (!ownerMatches) continue
                        if (!isMigratedSerializerExpr(call.getArgument(h.serIdx), cr)) continue
                        if (h.constNamespace != null) {
                            constIdCtx.evalStringExpr(call.getArgument(h.idIdx), cFile)?.let { p ->
                                out.add("${h.constNamespace}:$p")
                            }
                        } else {
                            evalIdToString(call.getArgument(h.idIdx), cFile, emptyMap())?.let { out.add(it) }
                        }
                    }
                }
            }
        }
        return out
    }

    /**
     * Proves that every SpriteIdentifier emitted by `@Inject(method = "addDefaultTextures")` on
     * `TexturedRenderLayers` is already covered by `assets/<ns>/atlases/<atlas>.json` in `resourceRoots`.
     * Returns `null` when proven lossless, or a concise refusal reason string otherwise.
     */
    private fun proveAddDefaultTexturesAtlasCoverage(
        method: MethodDeclaration,
        mixinFile: Path,
        mixinResolver: Fabric1201AstResolver,
        parsed: Map<Path, CompilationUnit>,
        allTypes: Map<String, TypeDeclaration<*>>,
        constIdCtx: ConstIdContext,
        resourceRoots: List<Path>,
    ): String? {
        if (method.parameters.size != 2) return "expected (Consumer<SpriteIdentifier>, CallbackInfo) parameters"
        val p0 = mixinResolver.resolveTypeFqn(method.parameters[0].type)?.replace('$', '.')
        val p1 = mixinResolver.resolveTypeFqn(method.parameters[1].type)?.replace('$', '.')
        if (p0 != "java.util.function.Consumer" || p1 != "org.spongepowered.asm.mixin.injection.callback.CallbackInfo") {
            return "unexpected parameter types ($p0, $p1)"
        }
        val body = method.body.orElse(null) ?: return "missing method body"
        val adderName = method.parameters[0].nameAsString
        val emittedExprs = mutableListOf<Expression>()
        val resolvers = parsed.mapValues { (_, cu) -> Fabric1201AstResolver(cu, allTypes) }

        // Recognize only operations on a concrete JDK map. An arbitrary Iterable,
        // get(), or callback can run unrelated code even if it yields a covered sprite.
        fun spriteMap(expr: Expression): FieldAccessExpr? {
            val field = unwrapExpr(expr) as? FieldAccessExpr ?: return null
            val owner = mixinResolver.resolveStaticTypeExpr(field.scope) ?: return null
            val td = allTypes[owner] ?: return null
            val variable = td.fields.filter { it.isStatic && it.isFinal }.flatMap { it.variables }
                .singleOrNull { it.nameAsString == field.nameAsString } ?: return null
            val init = variable.initializer.orElse(null) as? ObjectCreationExpr ?: return null
            // Resolve imports in the declaring unit.
            val declaring = parsed.entries.singleOrNull { it.value === td.findCompilationUnit().orElse(null) } ?: return null
            val ownerResolver = resolvers.getValue(declaring.key)
            if (init.anonymousClassBody.isPresent || init.arguments.isNotEmpty() ||
                ownerResolver.resolveTypeFqn(init.type) !in setOf("java.util.LinkedHashMap", "java.util.HashMap")) return null
            val types = (variable.type as? ClassOrInterfaceType)?.typeArguments?.orElse(null) ?: return null
            if (types.size != 2 || ownerResolver.resolveTypeFqn(types[0]) != "java.lang.String" ||
                ownerResolver.resolveTypeFqn(types[1]) != "net.minecraft.client.util.SpriteIdentifier") return null
            return field
        }

        fun mapView(expr: Expression, name: String): FieldAccessExpr? {
            val call = unwrapExpr(expr) as? MethodCallExpr ?: return null
            if (call.nameAsString != name || call.arguments.isNotEmpty()) return null
            return call.scope.orElse(null)?.let(::spriteMap)
        }

        fun directSprite(expr: Expression): Boolean {
            val sprite = unwrapExpr(expr) as? ObjectCreationExpr ?: return false
            if (sprite.anonymousClassBody.isPresent || sprite.scope.isPresent || sprite.arguments.size != 2 ||
                mixinResolver.resolveTypeFqn(sprite.type) != "net.minecraft.client.util.SpriteIdentifier") return false
            val atlas = unwrapExpr(sprite.getArgument(0)) as? FieldAccessExpr ?: return false
            if (mixinResolver.resolveStaticTypeExpr(atlas.scope) != "net.minecraft.client.render.TexturedRenderLayers") return false
            val args = when (val tex = unwrapExpr(sprite.getArgument(1))) {
                is ObjectCreationExpr -> if (tex.anonymousClassBody.isEmpty && tex.scope.isEmpty &&
                    mixinResolver.resolveTypeFqn(tex.type) == "net.minecraft.util.Identifier") tex.arguments else return false
                is MethodCallExpr -> if (tex.nameAsString == "of" &&
                    tex.scope.orElse(null)?.let(mixinResolver::resolveStaticTypeExpr) == "net.minecraft.util.Identifier"
                ) tex.arguments else return false
                else -> return false
            }
            return args.size in 1..2 && args.all { unwrapExpr(it) is StringLiteralExpr }
        }

        // A closed grammar makes all evaluated subexpressions explicit. In particular,
        // arbitrary declarations, conditions, loop initializers/updates and returns fail.
        fun validateStmt(stmt: com.github.javaparser.ast.stmt.Statement, map: FieldAccessExpr? = null, key: String? = null): Boolean {
            return when (stmt) {
                is BlockStmt -> stmt.statements.isNotEmpty() && stmt.statements.all { validateStmt(it, map, key) }
                is com.github.javaparser.ast.stmt.ForEachStmt -> {
                    val field = mapView(stmt.iterable, "keySet") ?: return false
                    val variable = stmt.variable.variables.singleOrNull() ?: return false
                    map == null && variable.initializer.isEmpty && mixinResolver.resolveTypeFqn(variable.type) == "java.lang.String" &&
                        validateStmt(stmt.body, field, variable.nameAsString)
                }
                is ExpressionStmt -> {
                    val call = unwrapExpr(stmt.expression) as? MethodCallExpr ?: return false
                    val receiver = call.scope.orElse(null) ?: return false
                    val arg = call.arguments.singleOrNull()?.let(::unwrapExpr) ?: return false
                    when {
                        call.nameAsString == "accept" && (receiver as? NameExpr)?.nameAsString == adderName -> {
                            if (map == null) {
                                if (!directSprite(arg)) return false
                                emittedExprs.add(arg)
                            } else {
                                val get = arg as? MethodCallExpr ?: return false
                                if (get.nameAsString != "get" || get.scope.orElse(null) != map ||
                                    (get.arguments.singleOrNull() as? NameExpr)?.nameAsString != key) return false
                                emittedExprs.add(map)
                            }
                        }
                        map == null && call.nameAsString == "forEach" -> {
                            val field = mapView(receiver, "values") ?: return false
                            if (!((arg is NameExpr && arg.nameAsString == adderName) ||
                                    (arg is MethodReferenceExpr && arg.identifier == "accept" && arg.scope.toString() == adderName))) return false
                            emittedExprs.add(field)
                        }
                        else -> return false
                    }
                    true
                }
                else -> false
            }
        }
        if (!validateStmt(body) || emittedExprs.isEmpty()) return "unproven expression in sprite handler"

        data class SpriteCtorSite(
            val file: Path,
            val resolver: Fabric1201AstResolver,
            val oce: ObjectCreationExpr,
            val locals: Map<String, Expression>,
        )

        fun collectLocalsIn(node: com.github.javaparser.ast.Node): Map<String, Expression> {
            val map = linkedMapOf<String, Expression>()
            for (v in node.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
                v.initializer.ifPresent { map[v.nameAsString] = it }
            }
            return map
        }

        fun collectSpriteCtorsFromExpr(
            expr: Expression,
            file: Path,
            r: Fabric1201AstResolver,
            locals: Map<String, Expression>,
            depth: Int,
            out: MutableList<SpriteCtorSite>,
        ) {
            if (depth > 4) return
            val u = unwrapExpr(expr)
            if (u is ObjectCreationExpr &&
                r.resolveTypeFqn(u.type)?.replace('$', '.') == "net.minecraft.client.util.SpriteIdentifier" &&
                u.arguments.size == 2
            ) {
                out.add(SpriteCtorSite(file, r, u, locals))
                return
            }
            if (u is NameExpr && u.nameAsString in locals) {
                collectSpriteCtorsFromExpr(locals[u.nameAsString]!!, file, r, locals, depth + 1, out)
                return
            }
            // Collect any nested SpriteIdentifier constructions inside lambdas/streams (e.g. Stream.of(...).map(... -> new SpriteIdentifier(...)))
            val nestedOces = u.findAll(ObjectCreationExpr::class.java).filter { oce ->
                r.resolveTypeFqn(oce.type)?.replace('$', '.') == "net.minecraft.client.util.SpriteIdentifier" &&
                    oce.arguments.size == 2
            }
            if (nestedOces.isNotEmpty()) {
                for (oce in nestedOces) out.add(SpriteCtorSite(file, r, oce, locals))
                return
            }
            // Trace calls to project helper methods (e.g. getReinforcedChestTextureId(...))
            if (u is MethodCallExpr) {
                val sc = u.scope.orElse(null)
                val targetOwnerFqn: String? = if (sc == null || sc is ThisExpr) {
                    u.findAncestor(TypeDeclaration::class.java).map { r.typeDeclFqn(it).replace('$', '.') }.orElse(null)
                } else {
                    r.resolveStaticTypeExpr(sc)?.replace('$', '.') ?: r.resolveExprType(sc)?.replace('$', '.')
                }
                val targetTd = targetOwnerFqn?.let { allTypes[it] }
                if (targetTd != null) {
                    val targetFile = parsed.entries.firstOrNull { (_, cu) -> cu.findAll(TypeDeclaration::class.java).any { it === targetTd } }?.key
                    val targetR = targetFile?.let { resolvers[it] }
                    if (targetFile != null && targetR != null) {
                        for (helperMd in targetTd.methods) {
                            if (helperMd.nameAsString != u.nameAsString || helperMd.parameters.size != u.arguments.size) continue
                            val helperBody = helperMd.body.orElse(null) ?: continue
                            val helperLocals = collectLocalsIn(helperBody)
                            for (ret in helperBody.findAll(ReturnStmt::class.java)) {
                                ret.expression.ifPresent { retExpr ->
                                    collectSpriteCtorsFromExpr(retExpr, targetFile, targetR, helperLocals, depth + 1, out)
                                }
                            }
                        }
                    }
                }
            }
        }

        fun resolveFieldSpriteSites(ownerFqn: String, fieldName: String): List<SpriteCtorSite> {
            val sites = mutableListOf<SpriteCtorSite>()
            for ((f, cu) in parsed) {
                val r = resolvers[f]!!
                // Field initializer
                val ownerTd = allTypes[ownerFqn]
                if (ownerTd != null && cu.findAll(TypeDeclaration::class.java).any { it === ownerTd }) {
                    for (fd in ownerTd.fields) {
                        for (v in fd.variables) {
                            if (v.nameAsString == fieldName) {
                                v.initializer.ifPresent { initExpr ->
                                    collectSpriteCtorsFromExpr(initExpr, f, r, emptyMap(), 0, sites)
                                }
                            }
                        }
                    }
                }
                // Mutating calls (put/add/addAll/computeIfAbsent) and assignments targeting (ownerFqn, fieldName)
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    val sc = mc.scope.orElse(null) ?: continue
                    val targetPair = when (sc) {
                        is FieldAccessExpr -> r.resolveStaticTypeExpr(sc.scope)?.replace('$', '.')?.let { it to sc.nameAsString }
                        is NameExpr -> {
                            val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                            if (td != null && r.typeDeclFqn(td).replace('$', '.') == ownerFqn) ownerFqn to sc.nameAsString else null
                        }
                        else -> null
                    }
                    if (targetPair != (ownerFqn to fieldName)) continue
                    val valExpr = when {
                        mc.nameAsString == "put" && mc.arguments.size == 2 -> mc.getArgument(1)
                        mc.nameAsString == "computeIfAbsent" && mc.arguments.size == 2 -> mc.getArgument(1)
                        (mc.nameAsString == "add" || mc.nameAsString == "addAll") && mc.arguments.size == 1 -> mc.getArgument(0)
                        else -> null
                    } ?: continue
                    val enclosingBody = mc.findAncestor(MethodDeclaration::class.java).flatMap { it.body }.orElse(null)
                        ?: mc.findAncestor(BlockStmt::class.java).orElse(null)
                    val locals = if (enclosingBody != null) collectLocalsIn(enclosingBody) else emptyMap()
                    collectSpriteCtorsFromExpr(valExpr, f, r, locals, 0, sites)
                }
                for (assign in cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java)) {
                    val t = assign.target
                    val targetPair = when (t) {
                        is FieldAccessExpr -> r.resolveStaticTypeExpr(t.scope)?.replace('$', '.')?.let { it to t.nameAsString }
                        is NameExpr -> {
                            val td = assign.findAncestor(TypeDeclaration::class.java).orElse(null)
                            if (td != null && r.typeDeclFqn(td).replace('$', '.') == ownerFqn) ownerFqn to t.nameAsString else null
                        }
                        else -> null
                    }
                    if (targetPair != (ownerFqn to fieldName)) continue
                    val enclosingBody = assign.findAncestor(BlockStmt::class.java).orElse(null)
                    val locals = if (enclosingBody != null) collectLocalsIn(enclosingBody) else emptyMap()
                    collectSpriteCtorsFromExpr(assign.value, f, r, locals, 0, sites)
                }
            }
            return sites
        }

        val atlasConstToJsonName = mapOf(
            "SHULKER_BOXES_ATLAS_TEXTURE" to "shulker_boxes",
            "CHEST_ATLAS_TEXTURE" to "chests",
            "BEDS_ATLAS_TEXTURE" to "beds",
            "BANNER_PATTERNS_ATLAS_TEXTURE" to "banner_patterns",
            "SHIELD_PATTERNS_ATLAS_TEXTURE" to "shield_patterns",
            "SIGNS_ATLAS_TEXTURE" to "signs",
            "DECORATED_POT_ATLAS_TEXTURE" to "decorated_pot",
            "ARMOR_TRIMS_ATLAS_TEXTURE" to "armor_trims",
        )

        data class AtlasSources(val singleResources: Set<String>, val directorySources: Set<String>)
        val atlasCache = mutableMapOf<String, AtlasSources>()
        fun loadAtlasSources(atlasName: String): AtlasSources = atlasCache.computeIfAbsent(atlasName) {
            val singles = linkedSetOf<String>()
            val dirs = linkedSetOf<String>()
            for (resRoot in resourceRoots) {
                val assetsDir = resRoot.resolve("assets")
                if (!assetsDir.isDirectory()) continue
                val nsDirs = Files.list(assetsDir).use { s -> s.filter { Files.isDirectory(it) }.toList() }
                for (nsDir in nsDirs) {
                    val atlasFile = nsDir.resolve("atlases/$atlasName.json")
                    if (!atlasFile.isRegularFile()) continue
                    val obj = runCatching { Json.parseToJsonElement(atlasFile.readText().removePrefix("\uFEFF")).jsonObject }.getOrNull() ?: continue
                    val sources = obj["sources"] as? JsonArray ?: continue
                    for (srcEl in sources) {
                        val srcObj = srcEl as? JsonObject ?: continue
                        val type = (srcObj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.removePrefix("minecraft:") ?: continue
                        when (type) {
                            "single" -> {
                                val res = (srcObj["resource"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                                if (res != null) {
                                    singles.add(res)
                                    if (':' !in res) singles.add("minecraft:$res")
                                }
                            }
                            "directory" -> {
                                val dir = (srcObj["source"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim('/')
                                if (!dir.isNullOrEmpty()) dirs.add(dir)
                            }
                        }
                    }
                }
            }
            AtlasSources(singles, dirs)
        }

        fun extractLeadingStringPrefix(expr: Expression, file: Path): String? {
            val u = unwrapExpr(expr)
            constIdCtx.evalStringExpr(u, file)?.let { return it }
            if (u is BinaryExpr && u.operator == BinaryExpr.Operator.PLUS) {
                return extractLeadingStringPrefix(u.left, file)
            }
            return null
        }

        fun isSpriteCovered(ns: String, spritePath: String, atlas: AtlasSources): Boolean {
            if ("$ns:$spritePath" in atlas.singleResources) return true
            if (ns == "minecraft" && spritePath in atlas.singleResources) return true
            return atlas.directorySources.any { dir -> spritePath.startsWith("$dir/") }
        }

        for (emitted in emittedExprs) {
            val sites = mutableListOf<SpriteCtorSite>()
            if (emitted is FieldAccessExpr) {
                val owner = mixinResolver.resolveStaticTypeExpr(emitted.scope) ?: return "unresolved sprite map"
                sites.addAll(resolveFieldSpriteSites(owner, emitted.nameAsString))
            } else {
                collectSpriteCtorsFromExpr(emitted, mixinFile, mixinResolver, emptyMap(), 0, sites)
            }
            if (sites.isEmpty()) {
                return "no SpriteIdentifier construction found for emitted expression '$emitted'"
            }
            for (site in sites) {
                val atlasRaw = unwrapExpr(site.oce.getArgument(0)).let { a ->
                    if (a is NameExpr && a.nameAsString in site.locals) unwrapExpr(site.locals[a.nameAsString]!!) else a
                }
                val atlasName: String? = when (atlasRaw) {
                    is FieldAccessExpr -> if (site.resolver.resolveStaticTypeExpr(atlasRaw.scope)?.replace('$', '.') == "net.minecraft.client.render.TexturedRenderLayers") {
                        atlasConstToJsonName[atlasRaw.nameAsString]
                    } else null
                    is NameExpr -> atlasConstToJsonName[atlasRaw.nameAsString]
                    else -> constIdCtx.evalIdentifierExpr(atlasRaw, site.file)?.let { (ns, p) ->
                        if (ns == "minecraft" && p.startsWith("textures/atlas/") && p.endsWith(".png")) {
                            p.removePrefix("textures/atlas/").removeSuffix(".png")
                        } else null
                    }
                }
                if (atlasName == null) return "unresolved SpriteIdentifier atlas '$atlasRaw'"
                val atlasSources = loadAtlasSources(atlasName)
                if (atlasSources.singleResources.isEmpty() && atlasSources.directorySources.isEmpty()) {
                    return "no assets/*/atlases/$atlasName.json source entries found"
                }

                val texRaw = unwrapExpr(site.oce.getArgument(1)).let { t ->
                    if (t is NameExpr && t.nameAsString in site.locals) unwrapExpr(site.locals[t.nameAsString]!!) else t
                }
                val constId = constIdCtx.evalIdentifierExpr(texRaw, site.file)
                if (constId != null) {
                    val (ns, path) = constId
                    if (!isSpriteCovered(ns, path, atlasSources)) {
                        return "sprite '$ns:$path' is not covered by assets/*/atlases/$atlasName.json"
                    }
                    continue
                }
                // Dynamic Identifier(nsExpr, pathExpr) / Identifier.of(nsExpr, pathExpr)
                val (nsExpr, pathExpr) = when {
                    texRaw is ObjectCreationExpr && texRaw.arguments.size == 2 &&
                        site.resolver.resolveTypeFqn(texRaw.type)?.replace('$', '.') == "net.minecraft.util.Identifier" ->
                        texRaw.getArgument(0) to texRaw.getArgument(1)
                    texRaw is MethodCallExpr && texRaw.nameAsString == "of" && texRaw.arguments.size == 2 &&
                        texRaw.scope.orElse(null)?.let { site.resolver.resolveStaticTypeExpr(it)?.replace('$', '.') } == "net.minecraft.util.Identifier" ->
                        texRaw.getArgument(0) to texRaw.getArgument(1)
                    else -> return "cannot prove dynamic SpriteIdentifier texture expression '$texRaw'"
                }
                val prefixRaw = extractLeadingStringPrefix(pathExpr, site.file) ?: return "dynamic sprite path '$pathExpr' lacks static directory prefix"
                val baseDir = prefixRaw.trim('/')
                if (baseDir.isEmpty()) return "dynamic sprite path '$pathExpr' has empty directory prefix"
                val constNs = constIdCtx.evalStringExpr(nsExpr, site.file)
                var matchedPngCount = 0
                for (resRoot in resourceRoots) {
                    val assetsDir = resRoot.resolve("assets")
                    if (!assetsDir.isDirectory()) continue
                    val nsDirs = if (constNs != null) {
                        listOfNotNull(assetsDir.resolve(constNs).takeIf { Files.isDirectory(it) })
                    } else {
                        Files.list(assetsDir).use { s -> s.filter { Files.isDirectory(it) }.toList() }
                    }
                    for (nsDir in nsDirs) {
                        val nsName = nsDir.fileName.toString()
                        val texRoot = nsDir.resolve("textures")
                        val targetDir = texRoot.resolve(baseDir)
                        if (!targetDir.isDirectory()) continue
                        val pngs = Files.walk(targetDir).use { s ->
                            s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".png") }.sorted().toList()
                        }
                        for (png in pngs) {
                            matchedPngCount++
                            val relPath = texRoot.relativize(png).toString().replace('\\', '/').removeSuffix(".png")
                            if (!isSpriteCovered(nsName, relPath, atlasSources)) {
                                return "texture '$nsName:$relPath' under '$baseDir' is not covered by assets/*/atlases/$atlasName.json"
                            }
                        }
                    }
                }
                if (matchedPngCount == 0) {
                    return "no texture PNGs found under '$baseDir' to prove atlas coverage in $atlasName.json"
                }
            }
        }
        return null
    }

    private data class ConstIdDef(
        val ownerFqn: String,
        val ownerSimple: String,
        val fieldName: String,
        val namespace: String,
        val path: String,
    )

    private data class ConstIdContext(
        val idDefs: Map<String, ConstIdDef>,
        val stringConsts: Map<String, String>,
        val stringConstsByFile: Map<Path, Map<String, String>>,
        val idFactories: Map<String, String>,
        val idFactoriesByFile: Map<Path, Map<String, String>>,
    ) {
        fun evalStringExpr(expr: Expression, file: Path): String? = when (expr) {
            is StringLiteralExpr -> expr.asString()
            is NameExpr -> stringConstsByFile[file]?.get(expr.nameAsString)
            is FieldAccessExpr -> stringConsts["${expr.scope}.${expr.nameAsString}"]
            else -> null
        }

        fun evalIdentifierExpr(expr: Expression, file: Path): Pair<String, String>? {
            var cur = expr
            while (cur is EnclosedExpr) cur = cur.inner
            return when (cur) {
                is ObjectCreationExpr -> {
                    if (cur.type.nameAsString != "Identifier") null
                    else when (cur.arguments.size) {
                        2 -> {
                            val ns = evalStringExpr(cur.getArgument(0), file)
                            val p = evalStringExpr(cur.getArgument(1), file)
                            if (ns != null && p != null) ns to p else null
                        }
                        1 -> {
                            val s = evalStringExpr(cur.getArgument(0), file)
                            if (s == null) null
                            else if (':' in s) s.substringBefore(':') to s.substringAfter(':')
                            else "minecraft" to s
                        }
                        else -> null
                    }
                }
                is MethodCallExpr -> {
                    val sc = cur.scope.orElse(null)?.toString()
                    if (sc == "Identifier" || sc == "net.minecraft.util.Identifier") {
                        when {
                            cur.nameAsString == "of" && cur.arguments.size == 2 -> {
                                val ns = evalStringExpr(cur.getArgument(0), file)
                                val p = evalStringExpr(cur.getArgument(1), file)
                                if (ns != null && p != null) ns to p else null
                            }
                            cur.nameAsString == "of" && cur.arguments.size == 1 -> {
                                val s = evalStringExpr(cur.getArgument(0), file)
                                if (s == null) null
                                else if (':' in s) s.substringBefore(':') to s.substringAfter(':')
                                else "minecraft" to s
                            }
                            cur.nameAsString == "ofVanilla" && cur.arguments.size == 1 -> {
                                evalStringExpr(cur.getArgument(0), file)?.let { "minecraft" to it }
                            }
                            else -> null
                        }
                    } else if (cur.arguments.size == 1) {
                        val factoryNs = if (sc != null) {
                            idFactories["${sc.substringAfterLast('.')}.${cur.nameAsString}"]
                        } else {
                            idFactoriesByFile[file]?.get(cur.nameAsString)
                        }
                        val p = evalStringExpr(cur.getArgument(0), file)
                        if (factoryNs != null && p != null) factoryNs to p else null
                    } else null
                }
                else -> null
            }
        }
    }

    private data class PayloadDiscovery(
        val channels: List<PayloadChannel>,
        val refusals: List<RuleRefusal>,
    )

    private data class PaintingVariantSpec(
        val namespace: String,
        val path: String,
        val widthBlocks: Int,
        val heightBlocks: Int,
    )

    private data class FilePaintingEdits(
        val fieldsToRemove: MutableList<FieldDeclaration> = mutableListOf(),
        val helpersToRemove: MutableList<MethodDeclaration> = mutableListOf(),
        val stmtsToRemove: MutableList<ExpressionStmt> = mutableListOf(),
    )

    private data class PaintingDatapackPlan(
        val variants: List<PaintingVariantSpec>,
        val editsByFile: Map<Path, FilePaintingEdits>,
        val refusals: List<RuleRefusal>,
    )

    private fun collectConstantIdentifiers(parsed: Map<Path, CompilationUnit>): ConstIdContext {
        val stringConsts = mutableMapOf<String, String>() // Cls.FIELD -> value, also per-file FIELD -> value
        val stringConstsByFile = mutableMapOf<Path, MutableMap<String, String>>()
        for ((file, cu) in parsed) {
            val cls = typeNameOf(cu) ?: continue
            val localMap = stringConstsByFile.computeIfAbsent(file) { mutableMapOf() }
            for (fd in cu.findAll(FieldDeclaration::class.java)) {
                val isIfaceField = fd.findAncestor(ClassOrInterfaceDeclaration::class.java).map { it.isInterface }.orElse(false)
                if (!fd.isStatic && !isIfaceField) continue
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

        val partialCtx = ConstIdContext(emptyMap(), stringConsts, stringConstsByFile, idFactories, idFactoriesByFile)
        val defs = linkedMapOf<String, ConstIdDef>() // "OwnerSimple.FIELD" -> ConstIdDef
        for ((file, cu) in parsed) {
            val cls = typeNameOf(cu) ?: continue
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val fqn = if (pkg.isEmpty()) cls else "$pkg.$cls"
            for (fd in cu.findAll(FieldDeclaration::class.java)) {
                val isIfaceField = fd.findAncestor(ClassOrInterfaceDeclaration::class.java).map { it.isInterface }.orElse(false)
                if (!fd.isStatic && !isIfaceField) continue
                for (v in fd.variables) {
                    val init = v.initializer.orElse(null) ?: continue
                    val pair = partialCtx.evalIdentifierExpr(init, file)
                    if (pair != null) {
                        defs["$cls.${v.nameAsString}"] = ConstIdDef(fqn, cls, v.nameAsString, pair.first, pair.second)
                    }
                }
            }
        }
        return ConstIdContext(defs, stringConsts, stringConstsByFile, idFactories, idFactoriesByFile)
    }

    private fun resolveChannelConst(
        expr: Expression,
        file: Path,
        cu: CompilationUnit,
        constIdCtx: ConstIdContext,
    ): ConstIdDef? {
        val idDefs = constIdCtx.idDefs
        val currentCls = typeNameOf(cu)
        when (val clean = unwrapExpr(expr)) {
            is NameExpr -> {
                val name = clean.nameAsString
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
                val field = clean.nameAsString
                val ownerSimple = clean.scope.toString().substringAfterLast('.')
                return idDefs["$ownerSimple.$field"]
            }
            is ObjectCreationExpr, is MethodCallExpr -> {
                val pair = constIdCtx.evalIdentifierExpr(clean, file) ?: return null
                return ConstIdDef("__inline__", "__inline__", "${pair.first}:${pair.second}", pair.first, pair.second)
            }
            else -> return null
        }
    }

    private fun planPaintingVariantDatapack(
        parsed: Map<Path, CompilationUnit>,
        allTypes: Map<String, TypeDeclaration<*>>,
        constIdCtx: ConstIdContext,
    ): PaintingDatapackPlan {
        val refusals = mutableListOf<RuleRefusal>()
        val validNs = Regex("^[a-z0-9_.-]+$")
        val validPath = Regex("^[a-z0-9_./-]+$")

        // Quick scan: does the project reference Registries.PAINTING_VARIANT or 2-arg new PaintingVariant(w, h)?
        val allRegRefs = mutableListOf<Pair<Path, FieldAccessExpr>>()
        val allPvCtors = mutableListOf<Pair<Path, ObjectCreationExpr>>()
        val resolvers = parsed.mapValues { (_, cu) -> Fabric1201AstResolver(cu, allTypes) }

        for ((file, cu) in parsed) {
            val r = resolvers[file]!!
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (fa.nameAsString == "PAINTING_VARIANT" &&
                    r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') == "net.minecraft.registry.Registries"
                ) {
                    allRegRefs.add(file to fa)
                }
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                if (oce.arguments.size == 2 &&
                    r.resolveTypeFqn(oce.type)?.replace('$', '.') == "net.minecraft.entity.decoration.painting.PaintingVariant"
                ) {
                    allPvCtors.add(file to oce)
                }
            }
        }
        if (allRegRefs.isEmpty() && allPvCtors.isEmpty()) {
            return PaintingDatapackPlan(emptyList(), emptyMap(), emptyList())
        }
        if (sdk.targetIndex?.hasField("net.minecraft.registry.Registries", "PAINTING_VARIANT") == true) {
            return PaintingDatapackPlan(emptyList(), emptyMap(), emptyList())
        }

        // Helper descriptor: static PaintingVariant helper(String name, PaintingVariant pv) returning Registry.register(Registries.PAINTING_VARIANT, id(ns, name), pv)
        data class PaintingHelper(
            val file: Path,
            val cls: String,
            val method: MethodDeclaration,
            val namespace: String,
            val nameArgIdx: Int,
            val pvArgIdx: Int,
            val regRef: FieldAccessExpr,
        )

        val helpers = mutableListOf<PaintingHelper>()
        val matchedRegRefs = mutableListOf<FieldAccessExpr>()
        val matchedPvCtors = mutableListOf<ObjectCreationExpr>()

        fun extractPaintingDimensions(expr: Expression): Pair<Int, Int>? {
            val oce = unwrapExpr(expr) as? ObjectCreationExpr ?: return null
            if (oce.arguments.size != 2) return null
            val wLit = unwrapExpr(oce.getArgument(0)) as? IntegerLiteralExpr ?: return null
            val hLit = unwrapExpr(oce.getArgument(1)) as? IntegerLiteralExpr ?: return null
            val wPx = wLit.asNumber().toInt()
            val hPx = hLit.asNumber().toInt()
            if (wPx <= 0 || hPx <= 0 || wPx % 16 != 0 || hPx % 16 != 0) return null
            val wBlk = wPx / 16
            val hBlk = hPx / 16
            if (wBlk !in 1..16 || hBlk !in 1..16) return null
            return wBlk to hBlk
        }

        for ((file, cu) in parsed) {
            val cls = typeNameOf(cu) ?: continue
            val r = resolvers[file]!!
            for (md in cu.findAll(MethodDeclaration::class.java)) {
                if (!md.isStatic || md.parameters.size != 2) continue
                val p0Fqn = r.resolveTypeFqn(md.parameters[0].type)?.replace('$', '.')
                val p1Fqn = r.resolveTypeFqn(md.parameters[1].type)?.replace('$', '.')
                val (nameIdx, pvIdx) = when {
                    p0Fqn == "java.lang.String" && p1Fqn == "net.minecraft.entity.decoration.painting.PaintingVariant" -> 0 to 1
                    p1Fqn == "java.lang.String" && p0Fqn == "net.minecraft.entity.decoration.painting.PaintingVariant" -> 1 to 0
                    else -> continue
                }
                val body = md.body.orElse(null) ?: continue
                if (body.statements.size != 1) continue
                val retCall = when (val st = body.statements[0]) {
                    is ReturnStmt -> unwrapExpr(st.expression.orElse(null) ?: continue) as? MethodCallExpr
                    is ExpressionStmt -> unwrapExpr(st.expression) as? MethodCallExpr
                    else -> null
                } ?: continue
                if (retCall.nameAsString != "register" || retCall.arguments.size != 3) continue
                val regSc = retCall.scope.orElse(null)?.let { r.resolveStaticTypeExpr(it)?.replace('$', '.') }
                if (regSc != "net.minecraft.registry.Registry") continue
                val arg0 = unwrapExpr(retCall.getArgument(0)) as? FieldAccessExpr ?: continue
                if (arg0.nameAsString != "PAINTING_VARIANT" ||
                    r.resolveStaticTypeExpr(arg0.scope)?.replace('$', '.') != "net.minecraft.registry.Registries"
                ) continue
                val pvParamName = md.parameters[pvIdx].nameAsString
                val nameParamName = md.parameters[nameIdx].nameAsString
                if ((unwrapExpr(retCall.getArgument(2)) as? NameExpr)?.nameAsString != pvParamName) continue
                val idArg = unwrapExpr(retCall.getArgument(1))
                val ns: String? = when (idArg) {
                    is ObjectCreationExpr -> if (idArg.type.nameAsString == "Identifier" && idArg.arguments.size == 2 &&
                        (unwrapExpr(idArg.getArgument(1)) as? NameExpr)?.nameAsString == nameParamName
                    ) constIdCtx.evalStringExpr(idArg.getArgument(0), file) else null
                    is MethodCallExpr -> {
                        val sc = idArg.scope.orElse(null)?.toString()
                        if ((sc == "Identifier" || sc == "net.minecraft.util.Identifier") &&
                            idArg.nameAsString == "of" && idArg.arguments.size == 2 &&
                            (unwrapExpr(idArg.getArgument(1)) as? NameExpr)?.nameAsString == nameParamName
                        ) constIdCtx.evalStringExpr(idArg.getArgument(0), file)
                        else if (idArg.arguments.size == 1 &&
                            (unwrapExpr(idArg.getArgument(0)) as? NameExpr)?.nameAsString == nameParamName
                        ) {
                            if (sc != null) constIdCtx.idFactories["${sc.substringAfterLast('.')}.${idArg.nameAsString}"]
                            else constIdCtx.idFactoriesByFile[file]?.get(idArg.nameAsString)
                        } else null
                    }
                    else -> null
                }
                if (ns != null && validNs.matches(ns)) {
                    helpers.add(PaintingHelper(file, cls, md, ns, nameIdx, pvIdx, arg0))
                }
            }
        }

        val variants = mutableListOf<PaintingVariantSpec>()
        val editsByFile = linkedMapOf<Path, FilePaintingEdits>()
        val removedFieldOwners = mutableListOf<Triple<Path, String, String>>() // file, cls, fieldName
        val removedFieldDecls = mutableListOf<FieldDeclaration>()
        val usedHelpers = mutableListOf<PaintingHelper>()

        fun matchRegistrationCall(call: MethodCallExpr, file: Path, r: Fabric1201AstResolver): PaintingVariantSpec? {
            // Case 1: direct Registry.register(Registries.PAINTING_VARIANT, constId, new PaintingVariant(w, h))
            if (call.nameAsString == "register" && call.arguments.size == 3 &&
                call.scope.orElse(null)?.let { r.resolveStaticTypeExpr(it)?.replace('$', '.') } == "net.minecraft.registry.Registry"
            ) {
                val arg0 = unwrapExpr(call.getArgument(0)) as? FieldAccessExpr ?: return null
                if (arg0.nameAsString == "PAINTING_VARIANT" &&
                    r.resolveStaticTypeExpr(arg0.scope)?.replace('$', '.') == "net.minecraft.registry.Registries"
                ) {
                    val idPair = constIdCtx.evalIdentifierExpr(call.getArgument(1), file) ?: return null
                    val dims = extractPaintingDimensions(call.getArgument(2)) ?: return null
                    if (!validNs.matches(idPair.first) || !validPath.matches(idPair.second)) return null
                    val pvOce = unwrapExpr(call.getArgument(2)) as ObjectCreationExpr
                    matchedRegRefs.add(arg0)
                    matchedPvCtors.add(pvOce)
                    return PaintingVariantSpec(idPair.first, idPair.second, dims.first, dims.second)
                }
            }
            // Case 2: call to a matched single-return PaintingHelper
            val callCls = call.scope.orElse(null)?.toString()?.substringAfterLast('.') ?: typeNameOf(parsed[file]!!)
            val helper = helpers.firstOrNull { h ->
                h.method.nameAsString == call.nameAsString && call.arguments.size == 2 &&
                    (call.scope.isEmpty && h.file == file || h.cls == callCls)
            } ?: return null
            val pathStr = constIdCtx.evalStringExpr(call.getArgument(helper.nameArgIdx), file) ?: return null
            if (!validPath.matches(pathStr)) return null
            val dims = extractPaintingDimensions(call.getArgument(helper.pvArgIdx)) ?: return null
            val pvOce = unwrapExpr(call.getArgument(helper.pvArgIdx)) as ObjectCreationExpr
            matchedRegRefs.add(helper.regRef)
            matchedPvCtors.add(pvOce)
            usedHelpers.add(helper)
            return PaintingVariantSpec(helper.namespace, pathStr, dims.first, dims.second)
        }

        for ((file, cu) in parsed) {
            val cls = typeNameOf(cu) ?: continue
            val r = resolvers[file]!!
            for (fd in cu.findAll(FieldDeclaration::class.java)) {
                if (!fd.isStatic || fd.variables.size != 1) continue
                val v = fd.variables[0]
                if (r.resolveTypeFqn(v.type)?.replace('$', '.') != "net.minecraft.entity.decoration.painting.PaintingVariant") continue
                val init = unwrapExpr(v.initializer.orElse(null) ?: continue) as? MethodCallExpr ?: continue
                val spec = matchRegistrationCall(init, file, r) ?: continue
                variants.add(spec)
                editsByFile.computeIfAbsent(file) { FilePaintingEdits() }.fieldsToRemove.add(fd)
                removedFieldDecls.add(fd)
                removedFieldOwners.add(Triple(file, cls, v.nameAsString))
            }
            for (stmt in cu.findAll(ExpressionStmt::class.java)) {
                val call = unwrapExpr(stmt.expression) as? MethodCallExpr ?: continue
                // Skip statements inside a helper itself
                if (helpers.any { it.method.body.map { b -> stmt.isDescendantOf(b) }.orElse(false) }) continue
                val spec = matchRegistrationCall(call, file, r) ?: continue
                variants.add(spec)
                editsByFile.computeIfAbsent(file) { FilePaintingEdits() }.stmtsToRemove.add(stmt)
            }
        }

        for (h in usedHelpers.distinctBy { System.identityHashCode(it.method) }) {
            editsByFile.computeIfAbsent(h.file) { FilePaintingEdits() }.helpersToRemove.add(h.method)
        }

        // Strict fail-closed check 1: any unmatched Registries.PAINTING_VARIANT or 2-arg new PaintingVariant(w, h)?
        for ((file, fa) in allRegRefs) {
            if (matchedRegRefs.none { it === fa }) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h1.painting-variant-datapack",
                        file,
                        fa.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Registries.PAINTING_VARIANT was removed in 1.21.1 (paintings are data-driven); registration could not be proven constant/16px-aligned."
                    )
                )
            }
        }
        for ((file, oce) in allPvCtors) {
            if (matchedPvCtors.none { it === oce }) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h1.painting-variant-datapack",
                        file,
                        oce.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] 2-arg new PaintingVariant(width, height) was removed in 1.21.1; dimensions must be constant multiples of 16 in 1..16 blocks for data-driven migration."
                    )
                )
            }
        }

        // Strict fail-closed check 2: verify none of the removed PaintingVariant static fields are referenced anywhere!
        for ((declFile, declCls, fieldName) in removedFieldOwners) {
            for ((f, cu) in parsed) {
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    if (fa.nameAsString == fieldName && fa.scope.toString().substringAfterLast('.') == declCls) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.painting-variant-datapack",
                                f,
                                fa.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Code references PaintingVariant field '$declCls.$fieldName'; in 1.21.1 paintings are data-driven dynamic RegistryKeys without static PaintingVariant instances."
                            )
                        )
                    }
                }
                if (f == declFile) {
                    for (ne in cu.findAll(NameExpr::class.java)) {
                        if (ne.nameAsString == fieldName && removedFieldDecls.none { fd -> ne.isDescendantOf(fd) }) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.painting-variant-datapack",
                                    f,
                                    ne.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] Code references PaintingVariant field '$fieldName'; in 1.21.1 paintings are data-driven dynamic RegistryKeys."
                                )
                            )
                        }
                    }
                }
            }
        }

        // Strict fail-closed check 3: duplicate painting IDs with conflicting sizes
        val seenIds = mutableMapOf<String, Pair<Int, Int>>()
        for (v in variants) {
            val key = "${v.namespace}:${v.path}"
            val prev = seenIds.putIfAbsent(key, v.widthBlocks to v.heightBlocks)
            if (prev != null && prev != (v.widthBlocks to v.heightBlocks)) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h1.painting-variant-datapack",
                        parsed.keys.first(),
                        1,
                        "[AMBIGUOUS_TARGET] Conflicting PaintingVariant dimensions for '$key'."
                    )
                )
            }
        }

        if (refusals.isNotEmpty()) {
            return PaintingDatapackPlan(emptyList(), emptyMap(), refusals)
        }
        return PaintingDatapackPlan(variants.distinctBy { "${it.namespace}:${it.path}" }, editsByFile, emptyList())
    }

    private fun discoverPayloadChannels(
        parsed: Map<Path, CompilationUnit>,
        allTypes: Map<String, TypeDeclaration<*>>,
        basePackage: String,
        constIdCtx: ConstIdContext,
    ): PayloadDiscovery {
        val channels = linkedMapOf<String, PayloadChannel>() // keyed by "ns:path"
        val refusals = mutableListOf<RuleRefusal>()
        val idDefs = constIdCtx.idDefs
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
                for ((_, def) in idDefs) {
                    if (def.ownerSimple == cls) {
                        val recSimple = allocateRecordName(def.namespace, def.path, singleFloat = true)
                        val recFqn = if (pkg.isEmpty()) recSimple else "$pkg.$recSimple"
                        channels["${def.namespace}:${def.path}"] = PayloadChannel(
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
            val key = "${def.namespace}:${def.path}"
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
                val def = resolveChannelConst(oce.getArgument(0), file, cu, constIdCtx)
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
            //     and registerGlobalReceiver / registerReceiver
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                val scopeFqn = mc.scope.orElse(null)?.let { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }
                val line = mc.begin.map { it.line }.orElse(1)
                when {
                    scopeFqn == "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking" &&
                        mc.nameAsString == "send" && mc.arguments.size == 3 -> {
                        val def = resolveChannelConst(mc.getArgument(1), file, cu, constIdCtx)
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
                        val def = resolveChannelConst(mc.getArgument(0), file, cu, constIdCtx)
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
                        (mc.nameAsString == "registerGlobalReceiver" || mc.nameAsString == "registerReceiver") && mc.arguments.size == 2 -> {
                        val handlerArg = unwrapExpr(mc.getArgument(1))
                        val lambda = handlerArg as? LambdaExpr
                        val mref = handlerArg as? MethodReferenceExpr
                        if (lambda != null && lambda.parameters.size == 2) continue // Already 1.21.1 shape
                        val def = resolveChannelConst(mc.getArgument(0), file, cu, constIdCtx)
                        if (def == null) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.custom-payload",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] ClientPlayNetworking.${mc.nameAsString} channel '${mc.getArgument(0)}' is not a statically proven constant Identifier."
                                )
                            )
                            continue
                        }
                        val key = "${def.namespace}:${def.path}"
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
                                        "[NON_LOSSLESS_FEATURE] ClientPlayNetworking.${mc.nameAsString} method reference '$mref' does not have 4 parameters."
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
                                    "[NON_LOSSLESS_FEATURE] ClientPlayNetworking.${mc.nameAsString} handler for ${def.namespace}:${def.path} is not a 4-parameter lambda or method reference."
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
                        ((mc.nameAsString == "registerGlobalReceiver" && mc.arguments.size == 2) ||
                            (mc.nameAsString == "registerReceiver" && mc.arguments.size == 3)) -> {
                        val chIdx = if (mc.nameAsString == "registerReceiver") 1 else 0
                        val hIdx = chIdx + 1
                        val handlerArg = unwrapExpr(mc.getArgument(hIdx))
                        val lambda = handlerArg as? LambdaExpr
                        val mref = handlerArg as? MethodReferenceExpr
                        if (lambda != null && lambda.parameters.size == 2) continue // Already 1.21.1 shape
                        val def = resolveChannelConst(mc.getArgument(chIdx), file, cu, constIdCtx)
                        if (def == null) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.custom-payload",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] ServerPlayNetworking.${mc.nameAsString} channel '${mc.getArgument(chIdx)}' is not a statically proven constant Identifier."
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
                                        "[NON_LOSSLESS_FEATURE] ServerPlayNetworking.${mc.nameAsString} method reference '$mref' does not have 5 parameters."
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
                                    "[NON_LOSSLESS_FEATURE] ServerPlayNetworking.${mc.nameAsString} handler for ${def.namespace}:${def.path} is not a 5-parameter lambda or method reference."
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
        constIdCtx: ConstIdContext,
    ): Pair<Int, List<RuleRefusal>> {
        var count = 0
        val refusals = mutableListOf<RuleRefusal>()
        val currentCls = typeNameOf(cu)
        val byNsPath = channels.associateBy { "${it.namespace}:${it.path}" }
        val byQualified = channels.associateBy { it.ownerFqn.substringAfterLast('.') + "." + it.fieldName }
        val byField = channels.groupBy { it.fieldName }

        fun lookupChannel(expr: Expression): PayloadChannel? {
            return when (val clean = unwrapExpr(expr)) {
                is FieldAccessExpr -> {
                    val ownerSimple = clean.scope.toString().substringAfterLast('.')
                    byQualified["$ownerSimple.${clean.nameAsString}"]
                        ?: constIdCtx.idDefs["$ownerSimple.${clean.nameAsString}"]?.let { byNsPath["${it.namespace}:${it.path}"] }
                }
                is NameExpr -> {
                    val name = clean.nameAsString
                    if (currentCls != null) {
                        byQualified["$currentCls.$name"]?.let { return it }
                        constIdCtx.idDefs["$currentCls.$name"]?.let { byNsPath["${it.namespace}:${it.path}"] }?.let { return it }
                    }
                    for (imp in cu.imports) {
                        if (!imp.isStatic) continue
                        val raw = imp.nameAsString
                        if (!imp.isAsterisk && raw.endsWith(".$name")) {
                            val ownerSimple = raw.substringBeforeLast('.').substringAfterLast('.')
                            byQualified["$ownerSimple.$name"]?.let { return it }
                            constIdCtx.idDefs["$ownerSimple.$name"]?.let { byNsPath["${it.namespace}:${it.path}"] }?.let { return it }
                        } else if (imp.isAsterisk) {
                            val ownerSimple = raw.substringAfterLast('.')
                            byQualified["$ownerSimple.$name"]?.let { return it }
                            constIdCtx.idDefs["$ownerSimple.$name"]?.let { byNsPath["${it.namespace}:${it.path}"] }?.let { return it }
                        }
                    }
                    byField[name]?.singleOrNull()
                }
                is ObjectCreationExpr, is MethodCallExpr -> {
                    val pair = constIdCtx.evalIdentifierExpr(clean, file) ?: return null
                    byNsPath["${pair.first}:${pair.second}"]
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

        // 4. ClientPlayNetworking/ServerPlayNetworking registerGlobalReceiver & registerReceiver
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scopeFqn = mc.scope.orElse(null)?.let { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }
            val (chIdx, hIdx) = when {
                mc.nameAsString == "registerGlobalReceiver" && mc.arguments.size == 2 -> 0 to 1
                mc.nameAsString == "registerReceiver" && mc.arguments.size == 2 &&
                    scopeFqn == "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking" -> 0 to 1
                mc.nameAsString == "registerReceiver" && mc.arguments.size == 3 &&
                    scopeFqn == "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking" -> 1 to 2
                else -> continue
            }
            val ch = lookupChannel(mc.getArgument(chIdx)) ?: continue
            val handlerArg = unwrapExpr(mc.getArgument(hIdx))
            val mref = handlerArg as? MethodReferenceExpr
            if (mref != null && ch.kind == PayloadKind.RAW_BUF) {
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
                    mc.setArgument(chIdx, NameExpr("${ch.recordSimpleName}.ID"))
                    mc.setArgument(hIdx, newLambdaExpr)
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
                                "ClientPlayNetworking receiver for ${mc.getArgument(chIdx)} does not match single readFloat() on '$bufParam' (found $reads)."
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
                    mc.setArgument(chIdx, NameExpr("${ch.recordSimpleName}.ID"))
                    mc.setArgument(hIdx, newLambda)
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
                    mc.setArgument(chIdx, NameExpr("${ch.recordSimpleName}.ID"))
                    mc.setArgument(hIdx, newLambda)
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
                mc.setArgument(chIdx, NameExpr("${ch.recordSimpleName}.ID"))
                mc.setArgument(hIdx, newLambda)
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

    private fun isProvenFoodBuilderReceiver(resolver: Fabric1201AstResolver, scope: Expression?): Boolean {
        if (scope == null) return false
        val resolved = resolver.resolveExprType(scope)?.replace('$', '.') ?: return false
        return resolved == "net.minecraft.item.FoodComponent.Builder" ||
            resolved == "net.minecraft.component.type.FoodComponent.Builder"
    }
}

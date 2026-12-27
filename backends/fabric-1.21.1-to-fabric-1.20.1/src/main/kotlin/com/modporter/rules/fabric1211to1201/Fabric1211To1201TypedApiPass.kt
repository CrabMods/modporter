package com.modporter.rules.fabric1211to1201

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.PatternExpr
import com.github.javaparser.ast.expr.RecordPatternExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

/**
 * Pure JavaParser AST + symbol-ownership pass backporting Yarn Fabric 1.21.1 -> Yarn Fabric 1.20.1:
 *   1. Explicit refusals (`[NON_LOSSLESS_FEATURE]`, `[AMBIGUOUS_TARGET]`) for 1.21.1/Java 21-only
 *      APIs and language syntax with no provable lossless 1.20.1/Java 17 equivalent.
 *   2. Exact reversible API inverses (Identifier.of/ofVanilla -> new Identifier, PlainTextContent.EMPTY,
 *      TooltipType/TooltipData, FoodComponent accessors, DebugHud, StatusEffect RegistryEntry,
 *      unused ConnectedClientData / Item.TooltipContext mixin params).
 *   3. Full SDK-backed Yarn 1.21.1 -> Intermediary -> Yarn 1.20.1 class, field, method, override,
 *      and Mixin descriptor normalization.
 */
internal class Fabric1211To1201TypedApiPass(
    private val sdk: Fabric1211To1201SdkContext,
) : ProjectScopedPass {
    override val name = "Fabric 1.21.1 -> 1.20.1 Typed Java API"
    override val order = 20

    override fun finishProject(projectDir: Path) = Unit

    override val registeredRuleIds = setOf(
        "fabric.b1211.identifier",
        "fabric.b1211.text-empty",
        "fabric.b1211.mutable-text-with-color",
        "fabric.b1211.tooltip-type",
        "fabric.b1211.tooltip-data",
        "fabric.b1211.food-component",
        "fabric.b1211.status-effect-registry-entry",
        "fabric.b1211.debug-hud",
        "fabric.b1211.player-connect-mixin",
        "fabric.b1211.item-get-tooltip-mixin",
        "fabric.b1211.yarn-1211-to-1201-class",
        "fabric.b1211.yarn-1211-to-1201-member",
        "fabric.b1211.refuse-unsupported-1211-feature",
    )

    private val curatedTypeRenames = mapOf(
        "net.minecraft.item.tooltip.TooltipType" to "net.minecraft.client.item.TooltipContext",
        "net.minecraft.item.tooltip.TooltipData" to "net.minecraft.client.item.TooltipData",
        "net.minecraft.component.type.FoodComponent" to "net.minecraft.item.FoodComponent",
    )

    private val alwaysUnsupported1211Types = setOf(
        "net.minecraft.component.ComponentType",
        "net.minecraft.component.ComponentMap",
        "net.minecraft.component.ComponentChanges",
        "net.minecraft.component.ComponentHolder",
        "net.minecraft.network.packet.CustomPayload",
        "net.minecraft.network.codec.PacketCodec",
        "net.minecraft.network.codec.PacketCodecs",
        "net.minecraft.network.RegistryByteBuf",
        "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry",
        "net.minecraft.block.CrafterBlock",
        "net.minecraft.block.TrialSpawnerBlock",
        "net.minecraft.block.VaultBlock",
        "net.minecraft.item.MaceItem",
        "net.minecraft.item.WindChargeItem",
        "net.minecraft.entity.mob.BreezeEntity",
        "net.minecraft.entity.mob.BoggedEntity",
        "java.util.SequencedCollection",
        "java.util.SequencedSet",
        "java.util.SequencedMap",
        "java.lang.ScopedValue",
    )

    private val mixinAnnotationNames = setOf(
        "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable",
        "ModifyConstant", "ModifyExpressionValue", "WrapOperation", "WrapWithCondition",
        "At", "Slice", "Accessor", "Invoker",
    )

    override fun isApplicable(projectDir: Path): Boolean = Fabric1211To1201ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.21.1" &&
            context.target.platform == "fabric@1.20.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult =
        sdk.runStage(this, projectDir, write, last = false) { root ->
            val info = Fabric1211To1201ProjectLayout.inspect(root, sdk::readText)
            val changes = mutableListOf<Change>()
            val execution = RuleExecution()
            val refusedFiles = mutableSetOf<Path>()
            val pending = linkedMapOf<Path, String>()

            if (info.mappingMode != Fabric1211To1201ProjectLayout.MappingMode.YARN) {
                return@runStage execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            }

            // Parse with JAVA_21 so Java 21-only syntax (record patterns, switch type patterns/guards) can be detected and refused cleanly
            val parserCfg = ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            val sourceSolver = sdk.createSourceSolver(info)
            if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
            val parser = JavaParser(parserCfg)

            val parsed = linkedMapOf<Path, CompilationUnit>()
            for (file in info.allJavaFiles) {
                val res = parser.parse(sdk.readText(file))
            if (!res.isSuccessful || res.result.isEmpty) {
                val msg = res.problems.joinToString("; ") { it.message }
                refusedFiles.add(file)
                execution.match("fabric.b1211.refuse-unsupported-1211-feature", file, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Failed to parse Java source: $msg"
                )
                continue
            }
            parsed[file] = res.result.get()
        }

        val table = sdk.mappingTable
        val allTypes = Fabric1211To1201AstResolver.collectProjectTypes(parsed)
        val mergedHierarchy = buildMap<String, Set<String>> {
            putAll(table.sourceHierarchy)
            for ((k, v) in Fabric1211To1201AstResolver.YARN_1211_HIERARCHY) {
                put(k, this[k].orEmpty() + v)
            }
        }
        val mergedMethodRets = table.sourceMethodReturnTypes + Fabric1211To1201AstResolver.YARN_1211_METHOD_RETURNS
        val mergedFieldTypes = table.sourceFieldTypes + Fabric1211To1201AstResolver.YARN_1211_FIELD_TYPES

        val fullTypeRenames = buildMap<String, String> {
            putAll(table.yarn1211To1201Class)
            putAll(curatedTypeRenames)
        }
        val knownTypes = buildSet {
            addAll(fullTypeRenames.keys)
            addAll(fullTypeRenames.values)
            addAll(alwaysUnsupported1211Types)
            addAll(table.sourceMinecraftClasses)
            add("net.minecraft.component.DataComponentTypes")
            add("net.minecraft.item.Item.TooltipContext")
            add("net.minecraft.component.type.FoodComponent.StatusEffectEntry")
            add("net.minecraft.server.network.ConnectedClientData")
            add("net.minecraft.util.Identifier")
            add("net.minecraft.text.PlainTextContent")
            add("net.minecraft.text.TextContent")
            addAll(mergedHierarchy.keys)
        }

        for ((file, cu) in parsed) {
            val r = Fabric1211To1201AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownMethodReturnTypes = mergedMethodRets,
                knownFieldTypes = mergedFieldTypes,
                hierarchyParents = mergedHierarchy,
                symbolSolverActive = sourceSolver != null,
                knownTypeFqns = knownTypes,
                typeSolver = sourceSolver,
            )
            val hitRules = linkedSetOf<String>()

            fun refuse(ruleId: String, line: Int, reason: String) {
                refusedFiles.add(file)
                execution.match(ruleId, file, line).refuse(reason)
            }

            // === PHASE A: Explicit refusals for Java 21-only syntax & 1.21.1-only APIs ===
            for (rp in cu.findAll(RecordPatternExpr::class.java)) {
                refuse(
                    "fabric.b1211.refuse-unsupported-1211-feature",
                    rp.begin.map { it.line }.orElse(1),
                    "[NON_LOSSLESS_FEATURE] Java 21 record pattern '$rp' is not supported on Java 17 (Fabric 1.20.1).",
                )
            }
            for (se in cu.findAll(SwitchEntry::class.java)) {
                if (se.guard.isPresent || se.labels.any { it is PatternExpr || it is TypePatternExpr || it is RecordPatternExpr }) {
                    refuse(
                        "fabric.b1211.refuse-unsupported-1211-feature",
                        se.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Java 21 pattern matching for switch ('${se.labels}') is not supported on Java 17 (Fabric 1.20.1).",
                    )
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                val scopeName = mc.scope.map { it.toString() }.orElse("")
                if ((mc.nameAsString == "ofVirtual" && (scopeName == "Thread" || scopeName == "java.lang.Thread")) ||
                    (mc.nameAsString == "newVirtualThreadPerTaskExecutor" && (scopeName == "Executors" || scopeName == "java.util.concurrent.Executors"))
                ) {
                    refuse(
                        "fabric.b1211.refuse-unsupported-1211-feature",
                        mc.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Java 21 virtual threads API '$mc' is not available on Java 17 (Fabric 1.20.1).",
                    )
                }
            }

            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                val line = imp.begin.map { it.line }.orElse(1)
                if (fqn in alwaysUnsupported1211Types) {
                    refuse(
                        "fabric.b1211.refuse-unsupported-1211-feature",
                        line,
                        "[NON_LOSSLESS_FEATURE] 1.21.1/Java 21 API '$fqn' has no provable lossless equivalent on Fabric 1.20.1 (Java 17).",
                    )
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                val fqn = r.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (fqn in alwaysUnsupported1211Types) {
                    refuse(
                        "fabric.b1211.refuse-unsupported-1211-feature",
                        t.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] 1.21.1/Java 21 type '$fqn' has no provable lossless equivalent on Fabric 1.20.1 (Java 17).",
                    )
                }
            }

            // === PHASE B: Reversible Mixin parameter backports (ConnectedClientData & Item.TooltipContext) ===
            var removedConnectedClientData = false
            for (md in cu.findAll(MethodDeclaration::class.java).toList()) {
                val sponge = "org.spongepowered.asm.mixin"
                fun owner(ann: AnnotationExpr): String? = if ('.' in ann.nameAsString) ann.nameAsString
                    else r.resolveTypeName(ann.nameAsString, ann)
                val inject = md.annotations.firstOrNull { it.name.identifier == "Inject" } ?: continue
                val annotation = owner(inject)
                if (annotation != null && annotation != "$sponge.injection.Inject") continue
                val attr = getAnnotationAttr(inject, "method") ?: continue
                val tooltip = "getTooltip(Lnet/minecraft/item/Item\$TooltipContext;Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/item/tooltip/TooltipType;)Ljava/util/List;"
                val selector = (attr as? StringLiteralExpr)?.value
                val connect = selector == "onPlayerConnect"
                if (selector != tooltip && !connect && !(selector == "getTooltip" && md.parameters.size == 4) && !attr.toString().contains("Item\$TooltipContext") &&
                    !attr.toString().contains("onPlayerConnect")) continue
                val target = if (connect) "net.minecraft.server.PlayerManager" else "net.minecraft.item.ItemStack"
                val expected = if (connect) listOf(
                    "net.minecraft.network.ClientConnection", "net.minecraft.server.network.ServerPlayerEntity",
                    "net.minecraft.server.network.ConnectedClientData", "$sponge.injection.callback.CallbackInfo",
                ) else listOf(
                    "net.minecraft.item.Item.TooltipContext", "net.minecraft.entity.player.PlayerEntity",
                    "net.minecraft.item.tooltip.TooltipType", "$sponge.injection.callback.CallbackInfoReturnable",
                )
                val type = md.parentNode.orElse(null) as? TypeDeclaration<*>
                val mixin = type?.annotations?.singleOrNull { owner(it) == "$sponge.Mixin" }
                val literal = mixin?.let { getAnnotationAttr(it, "value") } as? com.github.javaparser.ast.expr.ClassExpr
                val at = getAnnotationAttr(inject, "at") as? AnnotationExpr
                val point = at?.let { getAnnotationAttr(it, "value") } as? StringLiteralExpr
                val line = md.begin.map { it.line }.orElse(1)
                if (annotation == null || selector != tooltip && !connect || literal == null ||
                    r.resolveTypeFqn(literal.type) != target || mixin !is SingleMemberAnnotationExpr ||
                    at !is SingleMemberAnnotationExpr || owner(at) != "$sponge.injection.At" ||
                    point?.value !in setOf("HEAD", "TAIL", "RETURN") ||
                    md.parameters.map { r.resolveTypeFqn(it.type)?.replace('$', '.') } != expected ||
                    md.parameters.any { it.isVarArgs } || !md.type.isVoidType || md.isStatic || !md.body.isPresent ||
                    inject !is NormalAnnotationExpr || inject.pairs.map { it.nameAsString }.sorted() != listOf("at", "method")
                ) {
                    refuse("fabric.b1211.refuse-unsupported-1211-feature", line,
                        "[AMBIGUOUS_TARGET] Unproven Mixin target, injection point, or callback signature.")
                    continue
                }
                val index = if (connect) 2 else 0
                val unused = md.parameters[index].nameAsString
                if (md.body.get().findAll(NameExpr::class.java).any { it.nameAsString == unused }) {
                    refuse("fabric.b1211.refuse-unsupported-1211-feature", line,
                        "[NON_LOSSLESS_FEATURE] Mixin uses ${expected[index]} parameter '$unused'.")
                    continue
                }
                md.parameters.removeAt(index)
                if (connect) {
                    removedConnectedClientData = true
                    hitRules.add("fabric.b1211.player-connect-mixin")
                } else {
                    (attr as StringLiteralExpr).setString("getTooltip(Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/client/item/TooltipContext;)Ljava/util/List;")
                    hitRules.add("fabric.b1211.item-get-tooltip-mixin")
                }
            }
            // Refuse any remaining ConnectedClientData reference that was not removed above
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (r.resolveTypeFqn(t)?.replace('$', '.') == "net.minecraft.server.network.ConnectedClientData") {
                    refuse(
                        "fabric.b1211.refuse-unsupported-1211-feature",
                        t.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] 1.21.1 type 'net.minecraft.server.network.ConnectedClientData' has no 1.20.1 equivalent.",
                    )
                }
            }
            if (!removedConnectedClientData && cu.imports.any { !it.isStatic && it.nameAsString == "net.minecraft.server.network.ConnectedClientData" }) {
                refuse(
                    "fabric.b1211.refuse-unsupported-1211-feature",
                    1,
                    "[NON_LOSSLESS_FEATURE] 1.21.1 import 'net.minecraft.server.network.ConnectedClientData' has no 1.20.1 equivalent.",
                )
            }

            // Component state belongs to each stack. Absence of a local setter proves nothing about the caller.
            val components = "net.minecraft.component.DataComponentTypes"
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (r.resolveStaticTypeExpr(fa.scope) == components || fa.scope.toString() == components) {
                    refuse("fabric.b1211.refuse-unsupported-1211-feature", fa.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] DataComponentTypes.${fa.nameAsString} cannot be inferred from item defaults.")
                }
            }
            if (cu.imports.any { it.nameAsString == components || it.nameAsString.startsWith("$components.") }) {
                refuse("fabric.b1211.refuse-unsupported-1211-feature", 1,
                    "[NON_LOSSLESS_FEATURE] DataComponentTypes has no stack-preserving 1.20.1 equivalent.")
            }

            // === PHASE D: Reversible 1.21.1 -> 1.20.1 API rewrites ===
            // 1. Identifier.of(a, b) / Identifier.of(s) / Identifier.ofVanilla(p) -> new Identifier(...)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "of" && mc.nameAsString != "ofVanilla") continue
                val scope = mc.scope.orElse(null) ?: continue
                if (r.resolveStaticTypeExpr(scope)?.replace('$', '.') != "net.minecraft.util.Identifier") continue
                val wasQualified = scope is FieldAccessExpr
                val idType = if (wasQualified || !r.isSimpleNameSafeAt(mc, "Identifier", "net.minecraft.util.Identifier", willImportTarget = true, allowVarCollision = true)) {
                    r.buildQualifiedType("net.minecraft.util.Identifier")
                } else {
                    ClassOrInterfaceType(null, "Identifier")
                }
                val newArgs = when {
                    mc.nameAsString == "of" && (mc.arguments.size == 1 || mc.arguments.size == 2) ->
                        NodeList(mc.arguments.map { it.clone() })
                    mc.nameAsString == "ofVanilla" && mc.arguments.size == 1 ->
                        NodeList<Expression>(StringLiteralExpr("minecraft"), mc.getArgument(0).clone())
                    else -> continue
                }
                mc.replace(ObjectCreationExpr(null, idType, newArgs))
                hitRules.add("fabric.b1211.identifier")
            }

            // 2. PlainTextContent.EMPTY -> TextContent.EMPTY
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "EMPTY") continue
                if (r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') != "net.minecraft.text.PlainTextContent") continue
                val wasQualified = fa.scope is FieldAccessExpr
                if (wasQualified || !r.isSimpleNameSafeAt(fa, "TextContent", "net.minecraft.text.TextContent", willImportTarget = true, allowVarCollision = false)) {
                    fa.setScope(r.buildQualifiedExpr("net.minecraft.text.TextContent"))
                } else {
                    fa.setScope(NameExpr("TextContent"))
                    ensureImport(cu, "net.minecraft.text.TextContent")
                }
                hitRules.add("fabric.b1211.text-empty")
            }

            // 3. mc.getDebugHud().shouldShowDebugHud() -> mc.options.debugEnabled
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "shouldShowDebugHud" || mc.arguments.isNotEmpty()) continue
                val inner = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                if (inner.nameAsString != "getDebugHud" || inner.arguments.isNotEmpty()) continue
                val clientExpr = inner.scope.orElse(null) ?: continue
                val clientFqn = r.resolveExprType(clientExpr)?.replace('$', '.') ?: continue
                if (clientFqn != "net.minecraft.client.MinecraftClient") continue
                mc.replace(FieldAccessExpr(FieldAccessExpr(clientExpr.clone(), "options"), "debugEnabled"))
                hitRules.add("fabric.b1211.debug-hud")
            }

            // 4. effectInstance.getEffectType().value() -> effectInstance.getEffectType()
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "value" || mc.arguments.isNotEmpty()) continue
                val inner = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                if (inner.nameAsString != "getEffectType" || inner.arguments.isNotEmpty()) continue
                val recv = inner.scope.orElse(null) ?: continue
                val recvFqn = r.resolveExprType(recv)?.replace('$', '.')
                val expected = "net.minecraft.entity.effect.StatusEffectInstance"
                if (recvFqn != expected) continue
                val holder = "net.minecraft.registry.entry.RegistryEntry"
                val bound = if (sourceSolver == null) {
                    r.resolveExprType(inner) == holder && expected !in allTypes
                } else runCatching {
                    val get = inner.resolve()
                    val value = mc.resolve()
                    get.declaringType().qualifiedName == expected && get.numberOfParams == 0 &&
                        get.returnType.asReferenceType().qualifiedName == holder &&
                        value.declaringType().qualifiedName == holder && value.numberOfParams == 0
                }.getOrDefault(false)
                if (!bound) {
                    refuse("fabric.b1211.status-effect-registry-entry", mc.begin.map { it.line }.orElse(1),
                        "[AMBIGUOUS_TARGET] Cannot bind StatusEffectInstance.getEffectType and RegistryEntry.value.")
                    continue
                }
                mc.replace(inner.clone())
                hitRules.add("fabric.b1211.status-effect-registry-entry")
            }

            // 4b. MutableText.withColor(int rgb) -> styled(style -> style.withColor(rgb)) (exact 1.21.1 vanilla implementation)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "withColor" || mc.arguments.size != 1) continue
                val recv = mc.scope.orElse(null) ?: continue
                val recvFqn = r.resolveExprType(recv)?.replace('$', '.') ?: continue
                if (!r.isSubtypeOrEqual(recvFqn, setOf("net.minecraft.text.MutableText"))) continue
                val colorArg = mc.getArgument(0).clone()
                if (!colorArg.isIntegerLiteralExpr || recvFqn != "net.minecraft.text.MutableText") {
                    refuse("fabric.b1211.mutable-text-with-color", mc.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] withColor requires an eager, capture-free integer literal.")
                    continue
                }
                val names = cu.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).map { it.identifier }.toSet()
                val parameter = generateSequence("style") { it + "_" }.first { it !in names }
                val lambda = com.github.javaparser.ast.expr.LambdaExpr(
                    com.github.javaparser.ast.body.Parameter(com.github.javaparser.ast.type.UnknownType(), parameter),
                    MethodCallExpr(NameExpr(parameter), "withColor", NodeList(colorArg)),
                )
                mc.setName("styled")
                mc.setArguments(NodeList<Expression>(lambda))
                hitRules.add("fabric.b1211.mutable-text-with-color")
            }

            // 5. FoodComponent method renames & StatusEffectEntry loop -> Pair<StatusEffectInstance, Float>
            val foodOwners = setOf("net.minecraft.component.type.FoodComponent", "net.minecraft.item.FoodComponent")
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scope = mc.scope.orElse(null) ?: continue
                val scopeFqn = r.resolveExprType(scope)?.replace('$', '.') ?: continue
                if (scopeFqn !in foodOwners) continue
                when (mc.nameAsString) {
                    "canAlwaysEat" -> if (mc.arguments.isEmpty()) {
                        mc.setName("isAlwaysEdible")
                        hitRules.add("fabric.b1211.food-component")
                    }
                    "nutrition" -> if (mc.arguments.isEmpty()) {
                        mc.setName("getHunger")
                        hitRules.add("fabric.b1211.food-component")
                    }
                    "effects" -> if (mc.arguments.isEmpty()) {
                        mc.setName("getStatusEffects")
                        hitRules.add("fabric.b1211.food-component")
                    }
                }
            }
            for (fe in cu.findAll(ForEachStmt::class.java).toList()) {
                val varDecl = fe.variableDeclarator
                val varTypeFqn = r.resolveTypeFqn(varDecl.type)?.replace('$', '.')
                if (varTypeFqn == "net.minecraft.component.type.FoodComponent.StatusEffectEntry" ||
                    varDecl.typeAsString in setOf("FoodComponent.StatusEffectEntry", "StatusEffectEntry")
                ) {
                    ensureImport(cu, "com.mojang.datafixers.util.Pair")
                    ensureImport(cu, "net.minecraft.entity.effect.StatusEffectInstance")
                    varDecl.setType(StaticJavaParser.parseType("Pair<StatusEffectInstance, Float>"))
                    val vName = varDecl.nameAsString
                    for (call in fe.body.findAll(MethodCallExpr::class.java).toList()) {
                        if (call.scope.map { it is NameExpr && it.nameAsString == vName }.orElse(false)) {
                            if (call.nameAsString == "effect" && call.arguments.isEmpty()) call.setName("getFirst")
                            else if (call.nameAsString == "probability" && call.arguments.isEmpty()) call.setName("getSecond")
                        }
                    }
                    hitRules.add("fabric.b1211.food-component")
                }
            }

            // === PHASE E: Full SDK-backed Yarn 1.21.1 -> Yarn 1.20.1 member/field/override/mixin rewrites ===
            if (table.yarn1211To1201Method.isNotEmpty()) {
                for (md in cu.findAll(MethodDeclaration::class.java).toList()) {
                    if (md.annotations.none { it.nameAsString.substringAfterLast('.') == "Override" }) continue
                    val td = md.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                    val supers = buildList {
                        td.extendedTypes.forEach { r.resolveTypeFqn(it)?.let(::add) }
                        td.implementedTypes.forEach { r.resolveTypeFqn(it)?.let(::add) }
                    }
                    if (supers.isEmpty()) continue
                    when (val res = table.lookupOverride(supers, md.nameAsString, md.parameters.size, Fabric1211To1201AstResolver.YARN_1211_HIERARCHY)) {
                        is Fabric1211To1201MappingTable.MemberLookup.Renamed -> {
                            md.setName(res.targetName)
                            hitRules.add("fabric.b1211.yarn-1211-to-1201-member")
                        }
                        is Fabric1211To1201MappingTable.MemberLookup.Ambiguous -> {
                            refuse(
                                "fabric.b1211.yarn-1211-to-1201-member",
                                md.begin.map { it.line }.orElse(1),
                                "[AMBIGUOUS_TARGET] Ambiguous Yarn 1.21.1->1.20.1 @Override for '${res.owner}.${res.member}' (arity ${md.parameters.size}).",
                            )
                        }
                        else -> Unit
                    }
                }
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val ownerFqn = if (mc.scope.isPresent) {
                        r.resolveExprType(mc.scope.get())
                    } else {
                        val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                        if (td != null) r.resolveMixinTargets(td).firstOrNull() ?: r.resolveTypeName(td.nameAsString) else null
                    } ?: continue
                    when (val res = table.lookupMethod(ownerFqn, mc.nameAsString, mc.arguments.size, Fabric1211To1201AstResolver.YARN_1211_HIERARCHY)) {
                        is Fabric1211To1201MappingTable.MemberLookup.Renamed -> {
                            mc.setName(res.targetName)
                            hitRules.add("fabric.b1211.yarn-1211-to-1201-member")
                        }
                        is Fabric1211To1201MappingTable.MemberLookup.Ambiguous -> {
                            refuse(
                                "fabric.b1211.yarn-1211-to-1201-member",
                                mc.begin.map { it.line }.orElse(1),
                                "[AMBIGUOUS_TARGET] Ambiguous Yarn 1.21.1->1.20.1 overload for '${res.owner}.${res.member}' (arity ${mc.arguments.size}).",
                            )
                        }
                        else -> Unit
                    }
                }
            }
            if (table.yarn1211To1201Field.isNotEmpty()) {
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    val ownerFqn = r.resolveExprType(fa.scope) ?: continue
                    when (val res = table.lookupField(ownerFqn, fa.nameAsString, Fabric1211To1201AstResolver.YARN_1211_HIERARCHY)) {
                        is Fabric1211To1201MappingTable.MemberLookup.Renamed -> {
                            fa.setName(res.targetName)
                            hitRules.add("fabric.b1211.yarn-1211-to-1201-member")
                        }
                        is Fabric1211To1201MappingTable.MemberLookup.Ambiguous -> {
                            refuse(
                                "fabric.b1211.yarn-1211-to-1201-member",
                                fa.begin.map { it.line }.orElse(1),
                                "[AMBIGUOUS_TARGET] Ambiguous Yarn 1.21.1->1.20.1 field mapping for '${res.owner}.${res.member}'.",
                            )
                        }
                        else -> Unit
                    }
                }
            }

            // Mixin descriptor remapping inside proven @Mixin types
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                if (r.resolveMixinTargets(td).isEmpty()) continue
                for (ann in td.findAll(AnnotationExpr::class.java)) {
                    if (ann.name.identifier !in mixinAnnotationNames) continue
                    val owner = if ('.' in ann.nameAsString) ann.nameAsString else r.resolveTypeName(ann.nameAsString, ann)
                    if (owner == null || !owner.startsWith("org.spongepowered.asm.mixin.") &&
                        !owner.startsWith("com.llamalad7.mixinextras.")) continue
                    for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                        val remapped = table.remapDescriptorString(lit.value, curatedTypeRenames)
                        if (remapped != lit.value) {
                            lit.setString(remapped)
                            hitRules.add("fabric.b1211.yarn-1211-to-1201-member")
                        }
                    }
                }
            }

            // === PHASE F: Atomic type & import rewrite (1.21.1 Yarn -> 1.20.1 Yarn) ===
            val importedTargets = linkedSetOf<String>()
            for (imp in cu.imports) {
                if (imp.isStatic || imp.isAsterisk) continue
                val fqn = imp.nameAsString
                importedTargets.add(fullTypeRenames[fqn] ?: fqn)
            }
            if (r.rewriteTypeReferences(fullTypeRenames, importedTargets) > 0) {
                hitRules.add("fabric.b1211.yarn-1211-to-1201-class")
            }

            for (imp in cu.imports.toList()) {
                if (imp.isStatic || imp.isAsterisk) continue
                val fqn = imp.nameAsString
                if (fqn == "net.minecraft.server.network.ConnectedClientData" && removedConnectedClientData &&
                    cu.findAll(ClassOrInterfaceType::class.java).none { r.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.server.network.ConnectedClientData" }
                ) {
                    imp.remove()
                    continue
                }
                if (fqn == "net.minecraft.text.PlainTextContent" &&
                    cu.findAll(NameExpr::class.java).none { it.nameAsString == "PlainTextContent" } &&
                    cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "PlainTextContent" }
                ) {
                    imp.remove()
                    continue
                }
                val mapped = fullTypeRenames[fqn]
                if (mapped != null && mapped != fqn) {
                    if (cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == mapped }) {
                        imp.remove()
                    } else {
                        imp.setName(mapped)
                    }
                    when (fqn) {
                        "net.minecraft.item.tooltip.TooltipType" -> hitRules.add("fabric.b1211.tooltip-type")
                        "net.minecraft.item.tooltip.TooltipData" -> hitRules.add("fabric.b1211.tooltip-data")
                        "net.minecraft.component.type.FoodComponent" -> hitRules.add("fabric.b1211.food-component")
                        else -> hitRules.add("fabric.b1211.yarn-1211-to-1201-class")
                    }
                }
            }

            if (hitRules.isNotEmpty()) {
                for (ruleId in hitRules) {
                    changes.add(Change(file, 1, "Backport Yarn 1.21.1 -> 1.20.1 rule $ruleId", file.fileName.toString(), ruleId, Confidence.HIGH, ruleId))
                    execution.match(ruleId, file, 1).accept()
                }
                if (file !in refusedFiles) pending[file] = cu.toString()
            }
        }
        val result = execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        if (result.errorCount != 0) return@runStage result.copy(changes = emptyList(), acceptedMatches = emptyList())
        for ((path, text) in pending) sdk.stageWrite(path, text)
        result
    }

    private fun getAnnotationAttr(ann: AnnotationExpr, key: String): Expression? = when (ann) {
        is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == key }?.value
        is SingleMemberAnnotationExpr -> if (key == "value") ann.memberValue else null
        else -> null
    }

    private fun ensureImport(cu: CompilationUnit, fqn: String) {
        if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }) {
            cu.addImport(fqn)
        }
    }
}

package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.Resolvable
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * A dimension type's 1.21.1 `effects` id carried into an override of the client level's effects (round 13 task 2, option A).
 *
 * 1.21.1 `DimensionType#effectsLocation()` (DimensionType.java:41, :67) named the client effects NeoForge 21.1
 * `DimensionSpecialEffectsManager#getForType` returned, and a project mixin could return such effects from `ClientLevel#effects()`
 * (HEAD `@Inject`, cancellable) to give one level the look of another. 26.1.2 removed the id, the effects classes, the manager and
 * `ClientLevel#effects()`; a dimension type describes its look itself (DimensionType.java:30-46).
 *
 * The transport passes the source level's dimension type key instead (`LegacyServerApis.effectsKey(level)`: 26.1.2
 * Level#dimensionTypeRegistration, Level.java:1026), proven to change nothing else: from each `<level>.dimensionType().effectsLocation()`
 * the value is followed through locals, `toString()`, String constructor and method parameters, fields, a payload's paired
 * `FriendlyByteBuf#writeUtf`/`readUtf` (same position in the encoder and decoder its `StreamCodec.of` names), `ResourceLocation#parse`,
 * project map values and `computeIfAbsent` keys, return values and null checks, and may end only in `getForType` (whose effects value
 * becomes a generated `LegacyDimensionSpecialEffects` naming the type) or in a log argument (reported: the text shows the type id).
 * Every definition of every carrier must be such a value, `null`, or a vanilla effects id literal whose same-named vanilla type has
 * that look (minecraft:overworld, minecraft:the_nether, minecraft:the_end). The effects value may only be carried, null-checked and
 * returned by a `ClientLevel#effects()` handler of the shape `T v = P((ClientLevel) (Object) this); if (v != null) cir.setReturnValue(v);`.
 * That handler is removed (its target is gone) and generated client mixins reproduce what 1.21.1 read from `effects()` for the level
 * while `P(level)` names a type ([LegacyDimensionSpecialEffects]): dimension-layer fog, sky, cloud and fog-distance values, the
 * time-of-day tracks NetherEffects and EndEffects ignored, skybox and cardinal light.
 */
internal class Neo2612MirrorEffects(private val units: List<CompilationUnit>) {
    private enum class Kind { ID, STRING, HANDLE }

    /** A value carrier compared by node identity (JavaParser nodes compare structurally): a local or parameter, a field, a map's values, a method's return. */
    private class Carrier(val kind: String, val node: Node, val name: String = "") {
        override fun equals(other: Any?) = other is Carrier && other.kind == kind && other.node === node && other.name == name
        override fun hashCode() = System.identityHashCode(node) * 31 + kind.hashCode() * 7 + name.hashCode()
        override fun toString() = "$kind ${if (node is MethodDeclaration) node.nameAsString else name.ifEmpty { node.toString() }}"
    }

    private class Analysis(val entries: List<MethodCallExpr>, val lookups: List<MethodCallExpr>, val handleTypes: List<Node>,
                           val handlers: List<MethodDeclaration>, val provider: String?, val logged: List<MethodCallExpr>, val error: String?)

    private var types: TypeSolver? = null
    private val analysis by lazy { analyze() }
    private val notes = mutableMapOf<Path, MutableSet<ReportNote>>()
    private val used = mutableSetOf<Path>()

    /**
     * Whether [call] is a 1.21.1 `effectsLocation()` read this transport carries; throws with the reason when it has the
     * `<level>.dimensionType().effectsLocation()` shape but its value's flow is not proven.
     */
    fun entry(call: MethodCallExpr, types: TypeSolver): Boolean {
        if (this.types == null) this.types = types
        if (level(call) == null) return false
        analysis.error?.let { throw IllegalArgumentException(it) }
        return analysis.entries.any { it === call }
    }

    /** Whether [unit] belongs to a proven mirrored-effects carrier/handler flow owned by this contract. */
    fun ownsUnit(unit: CompilationUnit, types: TypeSolver): Boolean {
        if (this.types == null) this.types = types
        val result = analysis
        if (result.error != null || result.entries.isEmpty()) return false
        return result.entries.any { it.findCompilationUnit().orElse(null) === unit } ||
            result.lookups.any { it.findCompilationUnit().orElse(null) === unit } ||
            result.handleTypes.any { it.findCompilationUnit().orElse(null) === unit } ||
            result.handlers.any { it.findCompilationUnit().orElse(null) === unit }
    }

    /** Plans [unit]'s edits: the server reads, the lookups, the carried types and the removed handler. */
    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>, helper: () -> String, use: () -> Unit,
             template: (String) -> String, mixin: (Neo2612GeneratedMixins.Mixin) -> Unit) {
        if (this.types == null) this.types = types
        val inUnit = { node: Node -> node.findCompilationUnit().orElse(null) === unit }
        val result = analysis
        if (result.error != null || result.entries.isEmpty()) return
        val effectsClass = className(project)
        if (used.add(key(project))) for ((mixinName, target) in MIXINS) mixin(Neo2612GeneratedMixins.Mixin(mixinName,
            template(mixinName).replace("@EFFECTS_CLASS@", effectsClass), target.first, target.second, target.third, Neo2612GeneratedMixins.Side.CLIENT, FAMILY))
        for (call in result.entries.filter(inUnit)) {
            val level = level(call)!!
            use()
            note(project, unit, call, "1.21.1 DimensionType#effectsLocation() becomes the source level's dimension type key " +
                "(LegacyServerApis.effectsKey; round 13 task 2): its value reaches only String carriers, a paired payload codec, " +
                "ResourceLocation#parse, project maps and DimensionSpecialEffectsManager#getForType, whose effects value now names that " +
                "type (generated $effectsClass); a source type of another mod, whose 1.21.1 effects this port cannot know, shows its own 26.1.2 " +
                "look and keeps the level's time-of-day fog and sunrise tracks only where that type's own timelines vary them (its owner's 26.1.2 " +
                "definition, round 14 lead decision 2); nether and end sources draw no clouds as 1.21.1's NaN cloud level did: their types set no " +
                "cloud colour, whose default alpha 0 skips the clouds pass (LevelRenderer.java:531, :610; the weather and timeline colour modifiers " +
                "keep alpha 0, ARGB.java:106-131, :155-160)")
            actions += call to { call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper()), "effectsKey", NodeList<Expression>(level.clone()))) }
        }
        for (call in result.lookups.filter(inUnit)) actions += call to {
            call.setScope(StaticJavaParser.parseExpression(effectsClass))
            call.setName("forType")
        }
        // The type renames replace generic types before these actions run, so each declaration's current type is read when applied.
        for (declaration in result.handleTypes.filter(inUnit)) actions += declaration to {
            val type = when (declaration) {
                is VariableDeclarator -> declaration.type
                is Parameter -> declaration.type
                is MethodDeclaration -> declaration.type
                else -> error("unexpected effects value declaration $declaration")
            }
            (listOf(type) + type.findAll(ClassOrInterfaceType::class.java)).filterIsInstance<ClassOrInterfaceType>()
                .filter { it.nameAsString == "DimensionSpecialEffects" && it.scope.isEmpty }
                .forEach { it.replace(StaticJavaParser.parseClassOrInterfaceType(effectsClass)) }
        }
        for (handler in result.handlers.filter(inUnit)) {
            note(project, unit, handler, "the project's `@Inject` into 1.21.1 ClientLevel#effects() (removed in 26.1.2) is removed; what 1.21.1 read " +
                "from the effects it returned is reproduced by the generated client mixins LegacyEffectsLayersMixin, LegacyEffectsTimelineMixin, " +
                "LegacyEffectsSkyboxMixin, LegacyEffectsShadeMixin and LegacyEffectsLightingMixin through ${result.provider}")
            actions += handler to { handler.remove() }
        }
        for (call in result.logged.filter(inUnit)) note(project, unit, call, "this log line shows the source dimension type id where 1.21.1 showed " +
            "its effects id; both are the same for the vanilla types (minecraft:overworld, minecraft:the_nether, minecraft:the_end)")
        if (result.handleTypes.any(inUnit) || result.handlers.any(inUnit)) for (import in unit.imports.filter { it.nameAsString == SPECIAL_EFFECTS && !it.isStatic && !it.isAsterisk })
            actions += import to { import.remove() }
    }

    fun notes(project: Path): List<ReportNote> = notes[key(project)].orEmpty().toList()

    /** The generated class of a project whose effects reads this transport carries (its client mixins are registered by [plan]). */
    fun generated(project: Path, template: (String) -> String): Map<Path, String> {
        if (key(project) !in used) return emptyMap()
        val name = className(project)
        val pkg = name.substringBeforeLast('.')
        val effects = (VANILLA_TYPE_EFFECTS + declaredEffects(project)).toSortedMap()
        val source = template(CLASS).replace("@PACKAGE@", pkg).replace("@PROVIDER@", requireNotNull(analysis.provider) {
            "$EVIDENCE; no ClientLevel#effects() override carries the effects value, so nothing reads the transported key" })
            .replace("@EFFECTS@", effects.entries.joinToString(",\n        ", "\n        ") { "Map.entry(\"${it.key}\", \"${it.value}\")" })
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/$CLASS.java") to source)
    }

    fun className(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.$CLASS"

    private fun note(project: Path, unit: CompilationUnit, node: Node, text: String) {
        val file = unit.storage.map { project.relativize(it.path).toString().replace('\\', '/') }.orElseGet {
            unit.types.firstOrNull { it.isAncestorOf(node) }?.fullyQualifiedName?.orElse(null) ?: "?"
        }
        val line = node.begin.map { it.line }.orElse(0)
        val shown = if (node is MethodDeclaration) node.declarationAsString else node.toString().replace(Regex("\\s+"), " ")
        notes.getOrPut(key(project)) { linkedSetOf() } += ReportNote(SECTION, "`$file:$line` `$shown`: $text")
    }

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    /** The level of `<level>.dimensionType().effectsLocation()` on a 1.21.1 DimensionType, or null for any other shape. */
    private fun level(call: MethodCallExpr): Expression? {
        if (call.nameAsString != "effectsLocation" || call.arguments.isNonEmpty) return null
        val type = (call.scope.orElse(null) as? MethodCallExpr)?.takeIf { it.nameAsString == "dimensionType" && it.arguments.isEmpty() } ?: return null
        val level = type.scope.orElse(null)?.takeUnless { it is SuperExpr } ?: return null
        val owner = runCatching { method(call)?.declaringType()?.qualifiedName }.getOrNull()
        val holder = runCatching { method(type)?.declaringType() }.getOrNull()
        return level.takeIf { owner == DIMENSION_TYPE && holder != null && isA(holder, LEVEL) }
    }

    private fun method(call: MethodCallExpr) = runCatching { Neo2612Resolution.method(call, requireNotNull(types)) }.getOrNull()

    // ---- the proof ----

    private val origins = IdentityHashMap<Expression, Kind>()
    private val carriers = linkedMapOf<Carrier, Kind>()
    private val queue = ArrayDeque<Expression>()
    private val lookups = mutableListOf<MethodCallExpr>()
    private val handlers = mutableListOf<MethodDeclaration>()
    private val logged = mutableListOf<MethodCallExpr>()
    private var provider: String? = null

    private class Refusal(message: String) : RuntimeException(message)

    private fun refuse(node: Node, why: String): Nothing {
        val where = node.findCompilationUnit().flatMap { it.storage }.map { it.fileName }.orElse("?") + ":" + node.begin.map { it.line }.orElse(0)
        throw Refusal("$why: `${node.toString().replace(Regex("\\s+"), " ")}` ($where)")
    }

    private fun analyze(): Analysis {
        val entries = units.flatMap { it.findAll(MethodCallExpr::class.java) }.filter { level(it) != null }
        if (entries.isEmpty()) return Analysis(emptyList(), emptyList(), emptyList(), emptyList(), null, emptyList(), null)
        return try {
            entries.forEach { push(it, Kind.ID) }
            while (queue.isNotEmpty()) examine(queue.removeFirst())
            closure()
            // The generated look reads the override; an effects value that never reaches one has no proven 26.1.2 reader.
            if (handlers.isEmpty()) refuse(entries.first(), "the effects value reaches no ClientLevel#effects() override")
            val handleTypes = handleTypes()
            Analysis(entries, lookups.toList(), handleTypes, handlers.toList(), provider, logged.toList(), null)
        } catch (refusal: Refusal) {
            Analysis(emptyList(), emptyList(), emptyList(), emptyList(), null, emptyList(), "$EVIDENCE; the transported dimension type key " +
                "(round 13 task 2) is exact only while the id reaches nothing but its carriers and the effects lookup: ${refusal.message}")
        }
    }

    private fun push(expression: Expression, kind: Kind) {
        val previous = origins[expression]
        if (previous != null) {
            if (previous != kind) refuse(expression, "the value is used both as $previous and as $kind")
            return
        }
        origins[expression] = kind
        queue.addLast(expression)
    }

    private fun taint(carrier: Carrier, kind: Kind) {
        val previous = carriers[carrier]
        if (previous != null) {
            if (previous != kind) refuse(carrier.node, "a carrier holds both $previous and $kind values")
            return
        }
        carriers[carrier] = kind
        reads(carrier).forEach { push(it, kind) }
    }

    private fun examine(expression: Expression) {
        val kind = origins.getValue(expression)
        when (val parent = expression.parentNode.orElse(null)) {
            is EnclosedExpr -> push(parent, kind)
            is VariableDeclarator -> if (parent.initializer.orElse(null) === expression && parent.parentNode.orElse(null) !is FieldDeclaration)
                taint(Carrier("local", parent), kind)
                else if (parent.initializer.orElse(null) === expression) taint(field(parent), kind)
                else refuse(expression, "unexpected declaration use")
            is AssignExpr -> {
                if (parent.value !== expression || parent.operator != AssignExpr.Operator.ASSIGN) refuse(parent, "the value is combined")
                taint(carrierOf(parent.target) ?: refuse(parent, "the assignment target is no local, parameter or project field"), kind)
                if (parent.parentNode.orElse(null) !is ExpressionStmt) push(parent, kind)
            }
            is MethodCallExpr -> if (parent.scope.orElse(null) === expression) scopeUse(parent, kind)
                else argument(parent, parent.arguments.indexOfFirst { it === expression }, kind)
            is ObjectCreationExpr -> {
                if (parent.scope.orElse(null) === expression || parent.anonymousClassBody.isPresent) refuse(parent, "the value creates an object")
                val constructor = canonical(runCatching { parent.resolve().toAst().orElse(null) }.getOrNull() as? ConstructorDeclaration)
                    ?: refuse(parent, "the value is passed to a constructor outside the project")
                parameter(constructor, parent.arguments.indexOfFirst { it === expression }, kind, parent)
            }
            is ExplicitConstructorInvocationStmt -> {
                val constructor = canonical(runCatching { parent.resolve().toAst().orElse(null) }.getOrNull() as? ConstructorDeclaration)
                    ?: refuse(expression, "the value is passed to a constructor outside the project")
                parameter(constructor, parent.arguments.indexOfFirst { it === expression }, kind, expression)
            }
            is ReturnStmt -> when (val owner = callable(parent)) {
                is MethodDeclaration -> taint(Carrier("return", owner), kind)
                is LambdaExpr -> lambdaResult(owner, expression, kind)
                else -> refuse(parent, "the value is returned from a constructor")
            }
            is BinaryExpr -> if ((parent.operator != BinaryExpr.Operator.EQUALS && parent.operator != BinaryExpr.Operator.NOT_EQUALS) ||
                (if (parent.left === expression) parent.right else parent.left) !is NullLiteralExpr) refuse(parent, "the value is compared or combined")
            // An expression lambda's body is an ExpressionStmt.
            is ExpressionStmt -> (parent.parentNode.orElse(null) as? LambdaExpr)?.let { lambdaResult(it, expression, kind) }
            else -> refuse(expression, "the value reaches an unproven use")
        }
    }

    private fun scopeUse(call: MethodCallExpr, kind: Kind) {
        if (kind == Kind.ID && call.nameAsString == "toString" && call.arguments.isEmpty()) push(call, Kind.STRING)
        else refuse(call, "the value's own member is read")
    }

    private fun argument(call: MethodCallExpr, index: Int, kind: Kind) {
        val resolved = method(call) ?: refuse(call, "the call does not resolve")
        val declaration = canonical(runCatching { resolved.toAst().orElse(null) }.getOrNull())
        if (declaration is MethodDeclaration) return parameter(declaration, index, kind, call)
        val owner = resolved.declaringType()
        val name = resolved.name
        when {
            kind == Kind.STRING && owner.qualifiedName == FRIENDLY_BYTE_BUF && name == "writeUtf" && call.arguments.size == 1 -> pairCodec(call)
            kind == Kind.STRING && owner.qualifiedName == RESOURCE_LOCATION && name == "parse" && resolved.isStatic -> push(call, Kind.ID)
            isA(owner, "java.util.Map") -> mapArgument(call, index, kind)
            isA(owner, "org.slf4j.Logger") -> logged += call
            kind == Kind.ID && owner.qualifiedName == EFFECTS_MANAGER && name == "getForType" -> { lookups += call; push(call, Kind.HANDLE) }
            kind == Kind.HANDLE && owner.qualifiedName == CALLBACK_INFO_RETURNABLE && name == "setReturnValue" -> effectsHandler(call)
            else -> refuse(call, "the value is passed to ${owner.qualifiedName}#$name")
        }
    }

    private fun parameter(callable: CallableDeclaration<*>, index: Int, kind: Kind, site: Node) {
        if (index < 0 || index >= callable.parameters.size || callable.parameters[index].isVarArgs) refuse(site, "the argument has no single parameter")
        taint(Carrier("local", callable.parameters[index]), kind)
    }

    private fun mapArgument(call: MethodCallExpr, index: Int, kind: Kind) {
        val map = call.scope.orElse(null)?.let { carrierOf(it) }?.takeIf { it.kind == "field" } ?: refuse(call, "the map is no project field")
        when {
            call.nameAsString == "put" && index == 1 -> taint(Carrier("values", map.node, map.name), kind)
            call.nameAsString in setOf("put", "get", "remove", "containsKey") && index == 0 -> Unit
            call.nameAsString == "computeIfAbsent" && index == 0 -> {
                val lambda = call.arguments.getOrNull(1) as? LambdaExpr ?: refuse(call, "computeIfAbsent takes no lambda")
                if (lambda.parameters.size != 1) refuse(call, "computeIfAbsent takes no one-parameter lambda")
                taint(Carrier("local", lambda.parameters[0]), kind)
            }
            else -> refuse(call, "the value reaches Map#${call.nameAsString}")
        }
    }

    private fun lambdaResult(lambda: LambdaExpr, expression: Expression, kind: Kind) {
        val call = lambda.parentNode.orElse(null) as? MethodCallExpr
        if (call == null || call.nameAsString != "computeIfAbsent" || call.arguments.getOrNull(1) !== lambda || result(lambda) !== expression)
            refuse(lambda, "the value is a lambda result")
        val map = call.scope.orElse(null)?.let { carrierOf(it) }?.takeIf { it.kind == "field" } ?: refuse(call, "the map is no project field")
        taint(Carrier("values", map.node, map.name), kind)
        push(call, kind)
    }

    /** The one value a lambda yields: its expression body, or the expression of a block body's only (return) statement. */
    private fun result(lambda: LambdaExpr): Expression? = lambda.expressionBody.orElse(null)
        ?: ((lambda.body as? BlockStmt)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)

    /** `cir.setReturnValue(v)` in a cancellable HEAD `@Inject` into ClientLevel#effects of the shape the class comment names. */
    private fun effectsHandler(call: MethodCallExpr) {
        val handler = callable(call) as? MethodDeclaration ?: refuse(call, "setReturnValue outside a mixin handler")
        val owner = handler.parentNode.orElse(null) as? TypeDeclaration<*> ?: refuse(handler, "the handler has no owner")
        val mixin = owner.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: refuse(handler, "the owner is no mixin")
        val targets = members(mixin, "value").mapNotNull { (it as? ClassExpr)?.type?.let { type -> runCatching { type.resolve().describe() }.getOrNull() } }
        val inject = handler.annotations.singleOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: refuse(handler, "the handler is no @Inject")
        val methods = members(inject, "method").mapNotNull { (it as? StringLiteralExpr)?.asString() }
        val at = members(inject, "at").singleOrNull() as? AnnotationExpr
        val point = at?.let { members(it, "value").singleOrNull() as? StringLiteralExpr }?.asString()
        val cancellable = (members(inject, "cancellable").singleOrNull() as? BooleanLiteralExpr)?.value == true
        if (targets != listOf(CLIENT_LEVEL) || methods != listOf("effects") || point != "HEAD" || !cancellable)
            refuse(handler, "the effects value is returned by a handler that is not a cancellable HEAD @Inject into ClientLevel#effects")
        // T v = P(self); if (v != null) cir.setReturnValue(v);  with  ClientLevel self = (ClientLevel) (Object) this;
        val statements = handler.body.orElse(null)?.statements ?: refuse(handler, "the handler has no body")
        val value = (call.getArgument(0) as? NameExpr)?.nameAsString ?: refuse(call, "the returned value is no local")
        val declaration = statements.mapNotNull { ((it as? ExpressionStmt)?.expression as? VariableDeclarationExpr)?.variables?.singleOrNull() }
            .singleOrNull { it.nameAsString == value } ?: refuse(handler, "the returned local is not declared once")
        val providerCall = declaration.initializer.orElse(null) as? MethodCallExpr ?: refuse(declaration, "the returned local is not a provider call")
        val resolved = method(providerCall) ?: refuse(providerCall, "the provider does not resolve")
        val providerDeclaration = canonical(runCatching { resolved.toAst().orElse(null) }.getOrNull() as? MethodDeclaration)
        if (providerDeclaration == null || !resolved.isStatic || providerCall.arguments.size != 1 || resolved.numberOfParams != 1 ||
            runCatching { resolved.getParam(0).type.describe() }.getOrNull() != CLIENT_LEVEL) refuse(providerCall, "the provider is no project static method of the client level")
        val self = (providerCall.getArgument(0) as? NameExpr)?.nameAsString
        val selfDeclaration = statements.mapNotNull { ((it as? ExpressionStmt)?.expression as? VariableDeclarationExpr)?.variables?.singleOrNull() }
            .singleOrNull { it.nameAsString == self }
        if (selfDeclaration == null || !castOfThis(selfDeclaration.initializer.orElse(null))) refuse(providerCall, "the provider is not called with the level itself")
        val guard = statements.lastOrNull() as? IfStmt
        val condition = guard?.condition as? BinaryExpr
        val then = (guard?.thenStmt as? BlockStmt)?.statements?.singleOrNull() ?: guard?.thenStmt
        if (statements.size != 3 || guard == null || guard.elseStmt.isPresent || condition?.operator != BinaryExpr.Operator.NOT_EQUALS ||
            (condition.left as? NameExpr)?.nameAsString != value || condition.right !is NullLiteralExpr || (then as? ExpressionStmt)?.expression !== call)
            refuse(handler, "the handler does more than return the provider's non-null value")
        val qualified = "${resolved.declaringType().qualifiedName}.${resolved.name}"
        if (provider != null && provider != qualified) refuse(handler, "two providers override the client level's effects")
        provider = qualified
        if (handlers.none { it === handler }) handlers += handler
    }

    private fun castOfThis(expression: Expression?): Boolean {
        val outer = expression as? CastExpr ?: return false
        val inner = (outer.expression as? EnclosedExpr)?.inner ?: outer.expression
        val objectCast = inner as? CastExpr
        val target = objectCast?.expression ?: inner
        return runCatching { outer.type.resolve().describe() }.getOrNull() == CLIENT_LEVEL && target is ThisExpr
    }

    /**
     * `buf.writeUtf(packet.f)` in a payload's encoder, paired with the `readUtf` at the same position of the decoder that its
     * `StreamCodec.of(encoder lambda, decoder reference)` names, whose local goes to the constructor parameter assigned to `f`.
     */
    private fun pairCodec(call: MethodCallExpr) {
        val field = call.getArgument(0) as? FieldAccessExpr ?: refuse(call, "the encoded value is no payload field")
        val encoder = callable(call) as? MethodDeclaration ?: refuse(call, "the encoder is no method")
        val owner = encoder.parentNode.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration ?: refuse(encoder, "the encoder has no class")
        val codec = owner.fields.flatMap { it.variables }.mapNotNull { it.initializer.orElse(null) as? MethodCallExpr }
            .singleOrNull { it.nameAsString == "of" && it.scope.map { s -> s.toString().substringAfterLast('.') == "StreamCodec" }.orElse(false) && it.arguments.size == 2 }
            ?: refuse(owner, "the payload has no single StreamCodec.of")
        val encode = (codec.getArgument(0) as? LambdaExpr)?.expressionBody?.orElse(null) as? MethodCallExpr
        val decodeName = (codec.getArgument(1) as? MethodReferenceExpr)?.identifier
        if (encode == null || encode.nameAsString != encoder.nameAsString || decodeName == null) refuse(codec, "the StreamCodec does not name the encoder and a decoder")
        val decoder = owner.methods.singleOrNull { it.nameAsString == decodeName && it.isStatic && it.parameters.size == 1 } ?: refuse(codec, "the decoder is not one static method")
        val bufferName = encoder.parameters.singleOrNull { runCatching { it.type.resolve().describe() }.getOrNull() == FRIENDLY_BYTE_BUF }?.nameAsString
            ?: refuse(encoder, "the encoder has no single buffer parameter")
        val writes = encoder.findAll(MethodCallExpr::class.java).filter { it.nameAsString.startsWith("write") && (it.scope.orElse(null) as? NameExpr)?.nameAsString == bufferName }
        val readsBuffer = decoder.parameters[0].nameAsString
        val reads = decoder.findAll(MethodCallExpr::class.java).filter { it.nameAsString.startsWith("read") && (it.scope.orElse(null) as? NameExpr)?.nameAsString == readsBuffer }
        if (writes.size != reads.size || writes.zip(reads).any { (w, r) -> w.nameAsString.removePrefix("write") != r.nameAsString.removePrefix("read") })
            refuse(decoder, "the decoder does not read what the encoder writes, in order")
        val position = writes.indexOfFirst { it === call }
        val read = reads[position]
        val local = read.parentNode.orElse(null) as? VariableDeclarator ?: refuse(read, "the decoded value is not held in a local")
        val creation = decoder.findAll(ReturnStmt::class.java).singleOrNull()?.expression?.orElse(null) as? ObjectCreationExpr ?: refuse(decoder, "the decoder does not return one new payload")
        val argument = creation.arguments.indexOfFirst { (it as? NameExpr)?.nameAsString == local.nameAsString }
        val constructor = canonical(runCatching { creation.resolve().toAst().orElse(null) }.getOrNull() as? ConstructorDeclaration) ?: refuse(creation, "the payload constructor does not resolve")
        val parameter = constructor.parameters.getOrNull(argument)?.nameAsString ?: refuse(creation, "the decoded value is not passed to the constructor")
        val assigned = constructor.findAll(AssignExpr::class.java).any { assign ->
            (assign.target as? FieldAccessExpr)?.let { it.scope is ThisExpr && it.nameAsString == field.nameAsString } == true &&
                (assign.value as? NameExpr)?.nameAsString == parameter
        }
        if (!assigned) refuse(constructor, "the decoded value is not the encoded field")
        push(read, Kind.STRING)
    }

    // ---- carriers ----

    private fun carrierOf(expression: Expression): Carrier? {
        val resolved = runCatching { (expression as? Resolvable<*>)?.resolve() as? ResolvedValueDeclaration }.getOrNull()
        if (resolved != null && resolved.isField) {
            val declaration = canonical(runCatching { resolved.asField().toAst().orElse(null) }.getOrNull() as? FieldDeclaration) ?: return null
            return Carrier("field", declaration, resolved.name)
        }
        // Locals and parameters by Java's lexical scoping (the symbol solver gives no declarator node for a local variable).
        if (expression is NameExpr) localDeclaration(expression)?.let { return Carrier("local", it) }
        return when (val node = canonical(runCatching { resolved?.toAst()?.orElse(null) }.getOrNull())) {
            is Parameter, is VariableDeclarator -> Carrier("local", node)
            else -> null
        }
    }

    /** The local variable or parameter a simple name denotes: the nearest enclosing declaration before it, up to its type. */
    private fun localDeclaration(name: NameExpr): Node? {
        var child: Node = name
        var current: Node? = name.parentNode.orElse(null)
        while (current != null && current !is TypeDeclaration<*> && !(current is ObjectCreationExpr && current.anonymousClassBody.isPresent)) {
            when (current) {
                is BlockStmt -> for (statement in current.statements) {
                    if (statement === child) break
                    ((statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr)?.variables
                        ?.firstOrNull { it.nameAsString == name.nameAsString }?.let { return it }
                }
                is LambdaExpr -> current.parameters.firstOrNull { it.nameAsString == name.nameAsString }?.let { return it }
                is CallableDeclaration<*> -> return current.parameters.firstOrNull { it.nameAsString == name.nameAsString }
            }
            child = current
            current = current.parentNode.orElse(null)
        }
        return null
    }

    private fun field(declarator: VariableDeclarator) = Carrier("field", declarator.parentNode.get(), declarator.nameAsString)

    private fun callable(node: Node): Node? {
        var current = node.parentNode.orElse(null)
        while (current != null) {
            if (current is CallableDeclaration<*> || current is LambdaExpr) return current
            current = current.parentNode.orElse(null)
        }
        return null
    }

    /** Whether [node] is declared in one of the project's own units (not a platform class, even one parsed from source). */
    private fun own(node: Node): Boolean = node.findCompilationUnit().orElse(null).let { unit -> unit != null && units.any { it === unit } }

    /**
     * [node] as a node of the project's own units: the symbol solver resolves a declaration in another file to its own parsed copy
     * of that file, so the copy's node is matched by its enclosing type's qualified name, node class and source range (the units are
     * parsed from the same unedited text). Null for a declaration outside the project.
     */
    private fun <T : Node> canonical(node: T?): T? {
        if (node == null) return null
        if (own(node)) return node
        val type = generateSequence(node as Node) { it.parentNode.orElse(null) }.filterIsInstance<TypeDeclaration<*>>().firstOrNull()
            ?.fullyQualifiedName?.orElse(null) ?: return null
        val range = node.range.orElse(null) ?: return null
        val owner = units.flatMap { unit -> unit.findAll(TypeDeclaration::class.java) }.firstOrNull { it.fullyQualifiedName.orElse(null) == type } ?: return null
        @Suppress("UNCHECKED_CAST")
        return owner.findAll(node.javaClass).firstOrNull { it.range.orElse(null) == range } as T?
    }

    private fun isTarget(expression: Expression) = (expression.parentNode.orElse(null) as? AssignExpr)?.target === expression

    private fun reads(carrier: Carrier): List<Expression> = when (carrier.kind) {
        "local" -> {
            val scope = when (val node = carrier.node) {
                is Parameter -> node.parentNode.orElse(null)
                else -> callable(node) ?: node.findCompilationUnit().orElse(null)
            } ?: refuse(carrier.node, "the carrier has no scope")
            scope.findAll(NameExpr::class.java).filter { it.nameAsString == (carrier.node as? Parameter)?.nameAsString ?: (carrier.node as VariableDeclarator).nameAsString }
                .filter { !isTarget(it) && carrierOf(it) == carrier }
        }
        "field" -> fieldReads(carrier).filter { !isTarget(it) }
        "values" -> fieldReads(Carrier("field", carrier.node, carrier.name)).mapNotNull { read ->
            val call = read.parentNode.orElse(null) as? MethodCallExpr
            if (call == null || call.scope.orElse(null) !== read) refuse(read, "the map escapes")
            when (call.nameAsString) {
                "get" -> call
                "put", "computeIfAbsent", "clear", "containsKey" -> null
                "remove" -> if (call.parentNode.orElse(null) is ExpressionStmt) null else refuse(call, "a removed map value is read")
                else -> refuse(call, "the map's values are read through ${call.nameAsString}")
            }
        }
        "return" -> {
            val declaration = carrier.node as MethodDeclaration
            if (units.any { unit -> unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == declaration.nameAsString } })
                refuse(declaration, "a method reference may hide its callers")
            calls(declaration)
        }
        else -> error(carrier.kind)
    }

    private fun fieldReads(carrier: Carrier): List<Expression> = units.flatMap { unit ->
        unit.findAll(NameExpr::class.java).filter { it.nameAsString == carrier.name } + unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == carrier.name }
    }.filter { carrierOf(it) == carrier }

    private fun calls(declaration: MethodDeclaration): List<MethodCallExpr> = units.flatMap { it.findAll(MethodCallExpr::class.java) }
        .filter { it.nameAsString == declaration.nameAsString && it.arguments.size == declaration.parameters.size }
        .filter { call -> canonical(runCatching { method(call)?.toAst()?.orElse(null) }.getOrNull()) === declaration }

    /** Every definition of every carrier is a carried value, null, or a vanilla effects id literal. */
    private fun closure() {
        for ((carrier, kind) in carriers.entries.toList()) for (definition in definitions(carrier)) {
            if (origins[definition] == kind || definition is NullLiteralExpr || (kind == Kind.ID && vanillaLiteral(definition))) continue
            refuse(definition, "$carrier also holds a value that is not the carried id")
        }
    }

    private fun definitions(carrier: Carrier): List<Expression> = when (carrier.kind) {
        "local" -> when (val node = carrier.node) {
            is VariableDeclarator -> listOfNotNull(node.initializer.orElse(null)) + assignments(callable(node) ?: node.findCompilationUnit().get(), carrier)
            is Parameter -> when (val owner = node.parentNode.orElse(null)) {
                is LambdaExpr -> {
                    val call = owner.parentNode.orElse(null) as? MethodCallExpr
                    if (call?.nameAsString != "computeIfAbsent") refuse(owner, "the lambda's parameter has no proven argument")
                    listOf(call.getArgument(0))
                }
                is MethodDeclaration -> {
                    if (units.any { unit -> unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == owner.nameAsString } })
                        refuse(owner, "a method reference may hide its callers")
                    val index = owner.parameters.indexOfFirst { it === node }
                    calls(owner).map { it.getArgument(index) } + assignments(owner, carrier)
                }
                is ConstructorDeclaration -> {
                    val index = owner.parameters.indexOfFirst { it === node }
                    val creations = units.flatMap { it.findAll(ObjectCreationExpr::class.java) }.filter { it.arguments.size == owner.parameters.size }
                        .filter { canonical(runCatching { it.resolve().toAst().orElse(null) }.getOrNull()) === owner }
                    val delegations = units.flatMap { it.findAll(ExplicitConstructorInvocationStmt::class.java) }.filter { it.arguments.size == owner.parameters.size }
                        .filter { canonical(runCatching { it.resolve().toAst().orElse(null) }.getOrNull()) === owner }
                    creations.map { it.getArgument(index) } + delegations.map { it.getArgument(index) } + assignments(owner, carrier)
                }
                else -> refuse(node, "the parameter has no proven callers")
            }
            else -> refuse(node, "unknown carrier")
        }
        "field" -> (carrier.node as FieldDeclaration).variables.filter { it.nameAsString == carrier.name }.mapNotNull { it.initializer.orElse(null) } +
            units.flatMap { assignments(it, carrier) }
        "values" -> fieldReads(Carrier("field", carrier.node, carrier.name)).flatMap { read ->
            val call = read.parentNode.orElse(null) as? MethodCallExpr ?: return@flatMap emptyList<Expression>()
            when (call.nameAsString) {
                "put" -> listOf(call.getArgument(1))
                "computeIfAbsent" -> listOf((call.getArgument(1) as? LambdaExpr)?.let { result(it) } ?: refuse(call, "computeIfAbsent's value is not one expression"))
                "putAll", "putIfAbsent", "merge", "compute", "computeIfPresent", "replace", "replaceAll" -> refuse(call, "the map's values are written through ${call.nameAsString}")
                else -> emptyList()
            }
        }
        "return" -> (carrier.node as MethodDeclaration).findAll(ReturnStmt::class.java).filter { callable(it) === carrier.node }.map {
            it.expression.orElse(null) ?: refuse(it, "an empty return")
        }
        else -> error(carrier.kind)
    }

    private fun assignments(scope: Node, carrier: Carrier): List<Expression> = scope.findAll(AssignExpr::class.java).filter { carrierOf(it.target) == carrier }.map {
        if (it.operator != AssignExpr.Operator.ASSIGN) refuse(it, "the carrier is updated")
        it.value
    }

    private fun vanillaLiteral(expression: Expression): Boolean {
        val call = expression as? MethodCallExpr ?: return false
        val owner = runCatching { method(call)?.declaringType()?.qualifiedName }.getOrNull()
        if (owner != RESOURCE_LOCATION) return false
        val strings = call.arguments.map { (it as? StringLiteralExpr)?.asString() ?: return false }
        val id = when {
            call.nameAsString == "fromNamespaceAndPath" && strings.size == 2 -> "${strings[0]}:${strings[1]}"
            call.nameAsString == "withDefaultNamespace" && strings.size == 1 -> "minecraft:${strings[0]}"
            call.nameAsString == "parse" && strings.size == 1 -> if (':' in strings[0]) strings[0] else "minecraft:${strings[0]}"
            else -> return false
        }
        return id in VANILLA_EFFECTS
    }

    /**
     * The declarations (local, parameter, method, map field variable) whose types carry the effects values; any other use of
     * DimensionSpecialEffects in their files fails closed. Declarations inside a removed handler are left out.
     */
    private fun handleTypes(): List<Node> {
        val declarations = mutableListOf<Node>()
        for ((carrier, kind) in carriers) {
            if (kind != Kind.HANDLE) continue
            declarations += when (carrier.kind) {
                "local" -> carrier.node.takeIf { it is VariableDeclarator || it is Parameter } ?: refuse(carrier.node, "unknown carrier")
                "return" -> carrier.node
                "values" -> (carrier.node as FieldDeclaration).variables.first { it.nameAsString == carrier.name }
                else -> refuse(carrier.node, "an effects value is held by a field")
            }
        }
        fun typeOf(node: Node) = when (node) {
            is VariableDeclarator -> node.type
            is Parameter -> node.type
            else -> (node as MethodDeclaration).type
        }
        val proven = declarations.flatMap { node -> typeOf(node).let { type -> (listOf(type) + type.findAll(ClassOrInterfaceType::class.java)).filterIsInstance<ClassOrInterfaceType>() } }
            .filter { it.nameAsString == "DimensionSpecialEffects" && it.scope.isEmpty }
        val removed = handlers.flatMap { it.findAll(ClassOrInterfaceType::class.java) }
        val files = (proven + removed).mapNotNull { it.findCompilationUnit().orElse(null) }.distinctBy { System.identityHashCode(it) }
        for (unit in files) for (type in unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "DimensionSpecialEffects" }) {
            if (proven.none { it === type } && removed.none { it === type }) refuse(type, "DimensionSpecialEffects is used beyond the carried effects values")
        }
        return declarations.filter { node -> handlers.none { it.isAncestorOf(node) } }.distinctBy { System.identityHashCode(it) }
    }

    private fun members(annotation: AnnotationExpr, name: String): List<Expression> {
        val value = when (annotation) {
            is SingleMemberAnnotationExpr -> if (name == "value") annotation.memberValue else null
            is NormalAnnotationExpr -> annotation.pairs.firstOrNull { it.nameAsString == name }?.value
            else -> null
        } ?: return emptyList()
        return if (value is ArrayInitializerExpr) value.values.toList() else listOf(value)
    }

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    /** The 1.21.1 effects of the project's own dimension types; a type naming a mod's own effects fails closed. */
    private fun declaredEffects(project: Path): Map<String, String> {
        val result = sortedMapOf<String, String>()
        val errors = mutableListOf<String>()
        for ((kind, id, file) in Neo2612LevelInternals.declaredDimensionFiles(project)) {
            if (kind != "dimension_type") continue
            val json = runCatching { Json.parseToJsonElement(Files.readString(file)) as JsonObject }.getOrNull()
            val effects = when (val value = json?.get("effects")) {
                null -> if (json == null) null else "minecraft:overworld"
                is JsonPrimitive -> value.takeIf { it.isString }?.content?.let { if (':' in it) it else "minecraft:$it" }
                else -> null
            }
            if (effects in VANILLA_EFFECTS) result[id] = effects!! else errors += "$id ($file) names the dimension effects ${effects ?: json?.get("effects")}, " +
                "whose 1.21.1 time-of-day independence is not proven"
        }
        require(errors.isEmpty()) { "$EVIDENCE; an effects override may name the project's dimension types: ${errors.joinToString("; ")}" }
        return result
    }

    companion object {
        const val SECTION = "26.1.2 dimension effects overrides"
        const val CLASS = "LegacyDimensionSpecialEffects"
        private const val FAMILY = "dimension effects override"
        private const val DIMENSION_TYPE = "net.minecraft.world.level.dimension.DimensionType"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val CLIENT_LEVEL = "net.minecraft.client.multiplayer.ClientLevel"
        private const val RESOURCE_LOCATION = "net.minecraft.resources.ResourceLocation"
        private const val FRIENDLY_BYTE_BUF = "net.minecraft.network.FriendlyByteBuf"
        private const val EFFECTS_MANAGER = "net.neoforged.neoforge.client.DimensionSpecialEffectsManager"
        private const val SPECIAL_EFFECTS = "net.minecraft.client.renderer.DimensionSpecialEffects"
        private const val CALLBACK_INFO_RETURNABLE = "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable"
        private const val EVIDENCE = "1.21.1 DimensionType#effectsLocation() (DimensionType.java:41, :67) named the client effects " +
            "DimensionSpecialEffectsManager#getForType returned; 26.1.2 removed the id and the effects (DimensionType.java:30-46)"
        private val VANILLA_EFFECTS = setOf("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end")
        /** 1.21.1 vanilla dimension types and their effects (BuiltinDimensionTypes, DimensionTypes). */
        private val VANILLA_TYPE_EFFECTS = mapOf("minecraft:overworld" to "minecraft:overworld", "minecraft:overworld_caves" to "minecraft:overworld",
            "minecraft:the_nether" to "minecraft:the_nether", "minecraft:the_end" to "minecraft:the_end")
        /** Generated client mixins: name to (target, 26.1.2 source, sha256 of minecraft-patched-26.1.2.126-sources). */
        private val MIXINS = linkedMapOf(
            "LegacyEffectsLayersMixin" to Triple("net.minecraft.world.attribute.EnvironmentAttributeSystem",
                "net/minecraft/world/attribute/EnvironmentAttributeSystem.java", "ed11deab905f472aba7b17d01c8ee4272886499cf9a3c589b26983cc6b075ee9"),
            "LegacyEffectsTimelineMixin" to Triple("net.minecraft.world.attribute.EnvironmentAttributeSystem.Builder",
                "net/minecraft/world/attribute/EnvironmentAttributeSystem.java", "ed11deab905f472aba7b17d01c8ee4272886499cf9a3c589b26983cc6b075ee9"),
            "LegacyEffectsSkyboxMixin" to Triple("net.minecraft.client.renderer.SkyRenderer",
                "net/minecraft/client/renderer/SkyRenderer.java", "0dbcdd4cfeb197819b2c5ed5db0b7457d60413985c919f774c2feb3b2696fe63"),
            "LegacyEffectsShadeMixin" to Triple("net.minecraft.client.multiplayer.ClientLevel",
                "net/minecraft/client/multiplayer/ClientLevel.java", "be5442cc5cd9f12a34ee4a82ac5d4521b6db9660827ddabbadde154f7cd35912"),
            "LegacyEffectsLightingMixin" to Triple("net.minecraft.client.renderer.GameRenderer",
                "net/minecraft/client/renderer/GameRenderer.java", "6cb17cf3b06d934ca82943dbcf4d5bddbdb9310de01a5689721b50549c898610"))
    }
}

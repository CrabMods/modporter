package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * NeoForge 1.21.1 ViewportEvent listeners on 26.1.2 (evidence: neoforge-21.1.230 / 26.1.2.126 sources).
 *
 * - ComputeFogColor: 1.21.1 ClientHooks#getFogColor posted it once per frame (FogRenderer#setupColor, LevelRenderer
 *   948) with the fluid-modified colour and used the result as clear and shader fog colour; 26.1.2 posts it once per
 *   frame (FogRenderer#computeFogColor from GameRenderer#extractCamera) over the colour destination of FogData, which
 *   becomes the clear and shader fog colour. The members are the same; the colour handed in is 26.1.2's own
 *   (environment attributes, sRGB blending) for every listener, vanilla included.
 * - ComputeCameraAngles: 1.21.1 Camera#setup posted it after storing level, entity and detached flag and before
 *   setting the position (Camera 51-53); 26.1.2 Camera#alignWithEntity posts it at the same point (Camera 266) but
 *   stores the detached flag after it (Camera 277): a listener's Camera#isDetached reads 1.21.1's value
 *   (LegacyViewportEvents#detached, GameRenderer 1240). 26.1.2 skips the event while the camera entity rides a minecart
 *   with lerped NewMinecartBehavior (Camera 257, experimental minecart feature, every mod).
 * - RenderFog: 1.21.1 ClientHooks#onFogRender posted it for every sky fog setup and the terrain pass (LevelRenderer
 *   953/956/959) with that pass's distances; only a cancelled event applied its distances (and shape) to the pass, and
 *   cancelling skipped later listeners. 26.1.2 ClientHooks#onSetupFog posts it once per frame (FogRenderer 182) with one
 *   FogData; it cannot be cancelled and its setters write the environmental distances at once. A listener transports
 *   exactly when it reads neither the pass (getMode), the shape, the cancellation nor the incoming distances, writes
 *   distances only in statement blocks that also cancel, and writes no project state (it runs once per frame instead of
 *   once per pass): its writes go through LegacyViewportEvents. Anything else fails closed.
 * - An absolute radians-to-degrees ComputeFov override runs on both world and HUD posts.
 *   Listeners reading the incoming field of view or observing abstract events need separate proofs.
 */
class Neo2612ViewportEvents(private val units: Collection<CompilationUnit>,
    /** The resolved 1.21.1 build modules: the 1.21.1 counterparts that memoization evidence names must be the ones this build resolves. */
    private val sourceModules: () -> List<com.modporter.platforms.neoforge.ResolvedSourceModule> = { emptyList() },
    /** The 1.21.1 source type solver: library window conditions resolve the vanilla owners they name. */
    private val types: () -> com.github.javaparser.resolution.TypeSolver? = { null },
    /** Whether this mod links ported libraries' client contract tables (their rule then retypes its ItemColor references). */
    private val linkedClientContracts: () -> Boolean = { false },
    /** Whether item-color wrapper transport requires generating LegacyItemColors even without other ItemColor refs. */
    private val forceItemColors: () -> Boolean = { false }) {
    companion object {
        const val VIEWPORT = "net.neoforged.neoforge.client.event.ViewportEvent"
        const val RENDER_FOG = "$VIEWPORT.RenderFog"
        const val FOG_COLOR = "$VIEWPORT.ComputeFogColor"
        const val CAMERA_ANGLES = "$VIEWPORT.ComputeCameraAngles"
        const val FOV = "$VIEWPORT.ComputeFov"
        val EVENTS = setOf(VIEWPORT, RENDER_FOG, FOG_COLOR, CAMERA_ANGLES, FOV)
        const val FOG_MODE = "net.minecraft.client.renderer.FogRenderer.FogMode"
        const val FOG_SHAPE = "com.mojang.blaze3d.shaders.FogShape"
        const val LEGACY_FOG_RENDERER = "net.minecraft.client.renderer.FogRenderer"
        /** The 1.21.1 ViewportEvent.RenderFog members (neoforge-21.1.230 ViewportEvent 36-172), all on the generated LegacyRenderFog. */
        val LEGACY_MEMBERS = setOf("getMode", "getType", "getCamera", "getPartialTick", "getRenderer", "getFarPlaneDistance", "getNearPlaneDistance",
            "getFogShape", "setFarPlaneDistance", "setNearPlaneDistance", "setFogShape", "scaleFarPlaneDistance", "scaleNearPlaneDistance", "setCanceled", "isCanceled")
        /** Library members proven from the 1.21.1 sources to write no field, in themselves and in every 1.21.1 override (decision 3). */
        val QUERY_MEMBERS: Set<String> by lazy {
            val json = kotlinx.serialization.json.Json.parseToJsonElement(requireNotNull(Neo2612ViewportEvents::class.java
                .getResourceAsStream("/rules/neoforge1211to2612/vanilla-query-members.json")).bufferedReader().use { it.readText() }) as kotlinx.serialization.json.JsonObject
            require((json["from"] as kotlinx.serialization.json.JsonPrimitive).content == "neoforge@1.21.1")
            (json["members"] as kotlinx.serialization.json.JsonObject).keys
        }
        /** A jar the memoization evidence was read from: its coordinate and whether the 1.21.1 build (source) or the 26.1.2 port (target) loads it. */
        class EvidenceJar(val coordinate: String, val source: Boolean)
        /**
         * A memoizing member whose writes are non-interfering only while no code of the 1.21.1 window runs its library (lead
         * decision 1, round 16): the library's packages, the vanilla members its mixins inject into ("owner#name", every
         * evidence jar) and the events its listeners subscribe to; [vanilla] lists the members the 1.21.1 window code itself calls.
         */
        class LibraryWindow(val packages: List<String>, val hooks: Set<String>, val events: Set<String>, val vanilla: Set<String>)
        /** library-memoizing-members.json: members with their evidence jars, and member prefixes the bytecode refutes with the reason. */
        class Memoizing(val jars: Map<String, EvidenceJar>, val members: Map<String, List<String>>, val refused: Map<String, String>,
                        val windows: Map<String, LibraryWindow> = emptyMap())
        /**
         * Library members whose every field write the bytecode of the loaded jars proves idempotent memoization (lead decision 1,
         * round 15): they count as non-interfering for the window proof of a listener that replays every 1.21.1 pass, never as queries.
         */
        val MEMOIZING: Memoizing by lazy {
            fun obj(element: kotlinx.serialization.json.JsonElement?) = element as kotlinx.serialization.json.JsonObject
            fun text(element: kotlinx.serialization.json.JsonElement?) = (element as kotlinx.serialization.json.JsonPrimitive).content
            val json = obj(kotlinx.serialization.json.Json.parseToJsonElement(requireNotNull(Neo2612ViewportEvents::class.java
                .getResourceAsStream("/rules/neoforge1211to2612/library-memoizing-members.json")).bufferedReader().use { it.readText() }))
            val jars = obj(json["jars"]).mapValues { (_, jar) -> EvidenceJar(text(obj(jar)["coordinate"]), obj(jar)["side"]?.let { text(it) } == "source") }
            val members = obj(json["members"]).mapValues { (key, member) ->
                (obj(member)["jars"] as kotlinx.serialization.json.JsonArray).map { text(it) }.also { ids ->
                    require(ids.isNotEmpty() && ids.all { it in jars }) { "library-memoizing-members.json: $key names unknown evidence jars $ids" }
                    require(listOf("writes", "resets").all { obj(member)[it] != null }) { "library-memoizing-members.json: $key lacks its writes or resets evidence" }
                }
            }
            fun texts(element: kotlinx.serialization.json.JsonElement?) = (element as kotlinx.serialization.json.JsonArray).map { text(it) }
            val vanilla = obj(json["window1211"]).let { window ->
                require(text(window["evidence"]).isNotBlank()) { "library-memoizing-members.json: window1211 lacks its evidence" }
                texts(window["members"]).toSet()
            }
            val windows = obj(json["members"]).mapNotNull { (key, member) ->
                val window = obj(member)["window"] as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                require(listOf("library", "hooks", "events", "evidence").all { window[it] != null }) { "library-memoizing-members.json: $key has an incomplete window condition" }
                key to LibraryWindow(texts(window["library"]), texts(window["hooks"]).toSet(), texts(window["events"]).toSet(), vanilla)
            }.toMap()
            Memoizing(jars, members, obj(json["refused"]).mapValues { text(it.value) }, windows)
        }
        /** Method names whose overrides 1.21.1 ran between its first sky and its terrain fog setup (LevelRenderer 953-959). */
        val WINDOW_OVERRIDES = setOf("renderSky", "getSunriseColor", "modifyFogRender")
        /** Mixin annotations whose `method` names the target members their handler runs in. */
        val INJECTORS = setOf("Inject", "Redirect", "ModifyVariable", "ModifyArg", "ModifyArgs", "ModifyConstant", "WrapOperation", "WrapWithCondition",
            "WrapMethod", "ModifyExpressionValue", "ModifyReturnValue", "ModifyReceiver")
        /** The 26.1.2 version this port loads of a library module ("group:module"): the target NeoForge or the dependency pin. */
        private val TARGET_VERSIONS: Map<String, Set<String>> by lazy {
            fun read(name: String) = kotlinx.serialization.json.Json.parseToJsonElement(requireNotNull(Neo2612ViewportEvents::class.java
                .getResourceAsStream("/rules/neoforge1211to2612/$name")).bufferedReader().use { it.readText() }) as kotlinx.serialization.json.JsonObject
            val result = mutableMapOf<String, MutableSet<String>>()
            result["net.neoforged:neoforge"] = mutableSetOf((read("api-types.json")["targetLoaderVersion"] as kotlinx.serialization.json.JsonPrimitive).content)
            for (pin in (read("dependencies.json")["pins"] as kotlinx.serialization.json.JsonArray)) {
                val coordinate = ((pin as kotlinx.serialization.json.JsonObject)["coordinate"] as kotlinx.serialization.json.JsonPrimitive).content.split(':')
                if (coordinate.size == 3) result.getOrPut("${coordinate[0]}:${coordinate[1]}") { mutableSetOf() } += coordinate[2]
            }
            result
        }
        val INCREMENTS = setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
            UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)
        /**
         * The dimension family's 1.21.1 renderSky contract on its generated LegacyDimensionEffects (lead decision 1, round 14):
         * skyFogRuns(ClientLevel, Camera, float, boolean), the skyFogSetup runs of a ported renderSky override this frame or -1;
         * skyType(ClientLevel), the 1.21.1 DimensionSpecialEffects#skyType name; timeOfDay(ClientLevel, float), the 1.21.1
         * Level#getTimeOfDay. A listener that writes state needs all three to post every 1.21.1 sky pass.
         */
        val SKY_RUN_CONTRACT = listOf("skyFogRuns(", "skyType(", "timeOfDay(")
        /** The dimension family's LegacyDimensionEffects template text (tests replace it). */
        internal var dimensionEffectsTemplate: () -> String? = {
            Neo2612ViewportEvents::class.java.getResourceAsStream("/rules/neoforge1211to2612/LegacyDimensionEffects.java.template")?.bufferedReader()?.use { it.readText() }
        }
        val CAMERA_REFUSED = mapOf(
            "isInitialized" to "1.21.1 Camera#setup marked the camera initialized before the event, 26.1.2 Camera#update after its first alignment",
            "getPartialTickTime" to "1.21.1 Camera#setup stored the partial tick before the event; 26.1.2 has no such camera state")
    }

    private val notes = mutableListOf<ReportNote>()
    private var helper = false
    /** Every 1.21.1 RenderFog listener parameter of the project: 1.21.1 cancellation ordered them, 26.1.2 has none. */
    private val fogListeners = units.flatMap { it.findAll(Parameter::class.java) }.filter { eventType(it.type) == RENDER_FOG }
    /** Proven `NeoForge.EVENT_BUS.register(arg)` calls registering an instance RenderFog listener owner, keyed by unit. */
    private val fogInstanceRegistrations: Map<CompilationUnit, List<MethodCallExpr>> by lazy {
        val param = fogListeners.singleOrNull() ?: return@lazy emptyMap()
        val method = param.parentNode.orElse(null) as? MethodDeclaration ?: return@lazy emptyMap()
        val owner = method.parentNode.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration ?: return@lazy emptyMap()
        if (method.isStatic || !method.isPublic ||
            method.annotations.none { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" } ||
            owner.annotations.any { it.nameAsString.substringAfterLast('.') == "EventBusSubscriber" } ||
            (!owner.isTopLevelType && !owner.isStatic)) return@lazy emptyMap()
        val ownerFqn = owner.fullyQualifiedName.orElse(null) ?: return@lazy emptyMap()
        val hasSubclass = units.any { u ->
            u.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { decl ->
                decl !== owner && decl.extendedTypes.any { ext ->
                    runCatching { ext.resolve().asReferenceType().qualifiedName }.getOrNull() == ownerFqn
                }
            }
        }
        if (hasSubclass) return@lazy emptyMap()
        val found = linkedMapOf<CompilationUnit, MutableList<MethodCallExpr>>()
        var valid = true
        for (u in units) {
            for (call in u.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString !in setOf("register", "unregister") || call.arguments.size != 1) continue
                val resolved = runCatching { call.resolve() }.getOrNull()
                if (resolved?.declaringType()?.qualifiedName != "net.neoforged.bus.api.IEventBus") continue
                val argType = runCatching { call.getArgument(0).calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
                if (argType != ownerFqn) continue
                if (call.nameAsString == "unregister") { valid = false; break }
                val scopeField = call.scope.orElse(null) as? FieldAccessExpr
                val isGameBus = scopeField != null && scopeField.nameAsString == "EVENT_BUS" &&
                    runCatching { scopeField.resolve().asField().declaringType().qualifiedName }.getOrNull() == "net.neoforged.neoforge.common.NeoForge"
                if (!isGameBus) { valid = false; break }
                found.getOrPut(u) { mutableListOf() } += call
            }
            if (!valid) break
        }
        if (valid && found.isNotEmpty()) found else emptyMap()
    }

    private fun pkg(project: Path) = "com.modporter.generated.${requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
        "ViewportEvent contracts need a mod id or rootProject.name"
    }}.v2612.client.render"

    private fun eventType(type: com.github.javaparser.ast.type.Type): String? {
        val classType = type as? ClassOrInterfaceType ?: return null
        if (classType.nameAsString !in setOf("ViewportEvent", "RenderFog", "ComputeFogColor", "ComputeCameraAngles", "ComputeFov")) return null
        return runCatching { classType.resolve().let { if (it.isReferenceType) it.asReferenceType().qualifiedName else null } }.getOrNull()?.takeIf { it in EVENTS }
    }

    private fun location(project: Path, node: Node): String = node.findCompilationUnit().flatMap { it.storage }
        .map { runCatching { project.toAbsolutePath().normalize().relativize(it.path.toAbsolutePath().normalize()) }.getOrDefault(it.path).toString().replace('\\', '/') }
        .orElse("<source>") + node.range.map { ":${it.begin.line}" }.orElse("")

    /** Uses of [parameter] in [body]: names resolving to it (a name the solver cannot resolve counts too). */
    private fun uses(body: Node, name: String, declaration: Node): List<NameExpr> = body.findAll(NameExpr::class.java).filter { use ->
        use.nameAsString == name && runCatching { use.resolve().toAst().orElse(null) }.getOrNull().let {
            it == null || it === declaration || it is VariableDeclarationExpr && it.variables.any { variable -> variable === declaration }
        }
    }

    private fun isField(expression: Expression): Boolean = when (expression) {
        // An unresolvable target counts as a field: the proof needs every write named.
        is NameExpr -> runCatching { expression.resolve().isField }.getOrDefault(true)
        is FieldAccessExpr -> runCatching { expression.resolve().isField }.getOrDefault(true)
        is ArrayAccessExpr -> isField(expression.name)
        is EnclosedExpr -> isField(expression.inner)
        else -> false
    }

    /** A local or private final field with one binding can retain the narrower receiver type of its initializer. */
    private fun stableReceiverType(scope: Expression?): String? {
        val name = when (scope) {
            is NameExpr -> scope
            is FieldAccessExpr -> if (scope.scope is ThisExpr) null else null
            else -> null
        }
        val resolved = when (scope) {
            is NameExpr -> runCatching { scope.resolve().toAst().orElse(null) }.getOrNull()
            is FieldAccessExpr -> runCatching { scope.resolve().toAst().orElse(null) }.getOrNull()
            else -> null
        }
        val declarator = when (resolved) {
            is VariableDeclarator -> resolved
            is com.github.javaparser.ast.body.FieldDeclaration -> resolved.variables.singleOrNull {
                val n = when (scope) { is NameExpr -> scope.nameAsString; is FieldAccessExpr -> scope.nameAsString; else -> null }
                it.nameAsString == n
            }
            is VariableDeclarationExpr -> name?.let { n -> resolved.variables.singleOrNull { it.nameAsString == n.nameAsString } }
            else -> null
        } ?: return null
        val parent = declarator.parentNode.orElse(null)
        if (parent is com.github.javaparser.ast.body.FieldDeclaration) {
            if (!parent.isPrivate || !parent.isFinal) return null
            val init = declarator.initializer.orElse(null) as? ObjectCreationExpr ?: return null
            if (init.anonymousClassBody.isPresent) return null
            val qname = runCatching { init.calculateResolvedType() }.getOrNull()
                ?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
            return if (qname == "java.util.HashMap") qname else null
        }
        val declaration = parent as? VariableDeclarationExpr ?: return null
        val statement = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return null
        fun mentionsBinding(node: Node) = node.findAll(NameExpr::class.java).any { it.nameAsString == declarator.nameAsString }
        if (block.findAll(AssignExpr::class.java).any { mentionsBinding(it.target) } ||
            block.findAll(UnaryExpr::class.java).any { it.operator in INCREMENTS && mentionsBinding(it.expression) }) return null
        val initializer = declarator.initializer.orElse(null) ?: return null
        return runCatching { initializer.calculateResolvedType() }.getOrNull()
            ?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
    }

    /**
     * A field write in [node] or in a project method it calls (transitively), or a call that is not a proven query, or
     * null. A library member counts as a query only when vanilla-query-members.json lists it with its 1.21.1 source
     * evidence (no field write in it or in any 1.21.1 override); calls on the listener's own event are its members.
     */
    private fun stateWrite(node: Node, seen: MutableSet<Node>, event: Parameter? = null, writes: Boolean = true,
                           memoized: MutableSet<String>? = null): String? {
        if (writes) {
            node.findAll(AssignExpr::class.java).firstOrNull { isField(it.target) }?.let { return it.toString() }
            node.findAll(UnaryExpr::class.java).firstOrNull { it.operator in INCREMENTS && isField(it.expression) }?.let { return it.toString() }
        }
        node.findAll(MethodReferenceExpr::class.java).firstOrNull()?.let { return "$it (method reference)" }
        for (creation in node.findAll(ObjectCreationExpr::class.java)) {
            val declaration = runCatching { creation.resolve() }.getOrNull() ?: return "$creation (unresolvable constructor)"
            val ast = declaration.toAst().orElse(null)
            if (ast != null) { if (seen.add(ast)) stateWrite(ast, seen, writes = writes, memoized = memoized)?.let { return "$it (through new ${creation.type})" } }
            else if (memberKey(declaration.declaringType().qualifiedName, "<init>", declaration) !in QUERY_MEMBERS) return "$creation (constructor without query evidence)"
        }
        for (call in node.findAll(MethodCallExpr::class.java)) {
            val scope = call.scope.orElse(null)
            if (event != null && scope is NameExpr && scope.nameAsString == event.nameAsString && uses(call, event.nameAsString, event).any { it === scope }) continue
            val resolved = runCatching { call.resolve() }.getOrNull() ?: return "$call (unresolvable call)"
            val declaration = resolved.toAst().orElse(null)
            if (declaration is MethodDeclaration) {
                if (!seen.add(declaration)) continue
                stateWrite(declaration, seen, writes = writes, memoized = memoized)?.let { return "$it (through ${call.nameAsString})" }
            } else if (declaration == null) {
                val key = memberKey(resolved.declaringType().qualifiedName, resolved.name, resolved)
                // Evidence may be scoped to the call's static receiver type (and its 1.21.1 subclasses).
                val receiver = scope?.let { runCatching { it.calculateResolvedType().takeIf { type -> type.isReferenceType }?.asReferenceType()?.qualifiedName }.getOrNull() }
                val receiverKey = receiver?.let { memberKey(it, resolved.name, resolved) }
                if (key !in QUERY_MEMBERS && receiverKey !in QUERY_MEMBERS) {
                    val stableReceiver = stableReceiverType(scope)
                    if (stableReceiver != null && memberKey(stableReceiver, resolved.name, resolved) in QUERY_MEMBERS) continue
                    val on = if (receiverKey != null && receiverKey != key) " on $receiver" else ""
                    // A proven idempotent memoization writes library state (so the listener replays every pass) without interfering with the window.
                    if (memoized == null) return "$call ($key$on ${if (key in MEMOIZING.members) "memoizes library state" else "has no 1.21.1 query evidence"})"
                    val refusal = memoizationRefusal(key) ?: run { memoized += key; null }
                    if (refusal != null) return "$call ($key$on $refusal)"
                }
            } else return "$call (unproven member)"
        }
        return null
    }

    /**
     * Null when library-memoizing-members.json proves [key] idempotent memoization from the bytecode of the jars this port
     * loads (the 26.1.2 NeoForge target and dependency pins, and the 1.21.1 counterpart the build resolves), else why not.
     */
    private fun memoizationRefusal(key: String): String? {
        // An exactly listed member carries its own evidence; a refused prefix covers every other overload.
        if (key !in MEMOIZING.members) MEMOIZING.refused.entries.firstOrNull { key.startsWith(it.key) }?.let {
            return "writes library state the loaded bytecode does not prove idempotent memoization: ${it.value}"
        }
        val jars = MEMOIZING.members[key] ?: return "has no 1.21.1 query evidence and no idempotent memoization evidence"
        for (id in jars) {
            val jar = MEMOIZING.jars.getValue(id)
            val (group, module, version) = jar.coordinate.split(':', limit = 3)
            val loaded = if (jar.source) sourceModules().filter { it.key == "$group:$module" }.map { it.version }.toSet()
                else TARGET_VERSIONS["$group:$module"].orEmpty()
            if (loaded != setOf(version)) {
                return "memoizes library state with evidence from ${jar.coordinate}, and the ${if (jar.source) "1.21.1 build resolves" else "26.1.2 port loads"} " +
                    (if (loaded.isEmpty()) "no $group:$module" else loaded.joinToString { "$group:$module:$it" })
            }
        }
        return null
    }

    private fun memberKey(owner: String, name: String, member: com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration): String =
        "$owner#$name(" + (0 until member.numberOfParams).joinToString(", ") { runCatching { member.getParam(it).type.describe() }.getOrDefault("?") } + ")"

    private fun absoluteFov(parameter: Parameter, body: Node, actions: MutableList<() -> Unit>): Boolean {
        val block = body as? BlockStmt ?: return false
        val guarded = block.statements.singleOrNull() as? com.github.javaparser.ast.stmt.IfStmt ?: return false
        if (guarded.elseStmt.isPresent || guarded.condition !is MethodCallExpr) return false
        val statement = if (guarded.thenStmt.isBlockStmt) guarded.thenStmt.asBlockStmt().statements.singleOrNull()
            else guarded.thenStmt
        val set = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return false
        val degrees = set.arguments.singleOrNull() as? MethodCallExpr ?: return false
        if (set.nameAsString != "setFOV" || set.scope.orElse(null)?.toString() != parameter.nameAsString ||
            degrees.nameAsString != "toDegrees" || degrees.scope.orElse(null)?.toString() !in setOf("Math", "java.lang.Math") ||
            runCatching { degrees.resolve().declaringType().qualifiedName }.getOrNull() != "java.lang.Math") return false
        val radians = degrees.arguments.singleOrNull() as? MethodCallExpr ?: return false
        val partial = radians.arguments.singleOrNull() as? CastExpr ?: return false
        val tick = partial.expression as? MethodCallExpr ?: return false
        if (partial.typeAsString != "float" || tick.nameAsString != "getPartialTick" || tick.arguments.isNotEmpty() ||
            tick.scope.orElse(null)?.toString() != parameter.nameAsString) return false
        val references = body.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString }
        if (references.size != 2 || references.any { it.parentNode.orElse(null) !== set && it.parentNode.orElse(null) !== tick }) return false
        // Both versions post once for the world and once for the hand/HUD. This form
        // overwrites the supplied angle, preserving double precision until the new setter.
        actions += {
            set.setArgument(0, StaticJavaParser.parseExpression<Expression>("(float) $degrees"))
        }
        return true
    }

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val accepted = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())
        for (parameter in unit.findAll(Parameter::class.java)) {
            val type = eventType(parameter.type) ?: continue
            val owner = parameter.parentNode.orElse(null)
            val where = "`${location(project, parameter)}` ${(owner as? MethodDeclaration)?.declarationAsString ?: "listener lambda"}"
            val body: Node = when (owner) {
                is MethodDeclaration -> owner.body.orElse(null)
                is LambdaExpr -> owner.body
                else -> null
            } ?: throw IllegalArgumentException("$where: a 1.21.1 $type parameter outside a listener method or lambda")
            when (type) {
                RENDER_FOG -> renderFog(project, parameter, body, where, actions)
                CAMERA_ANGLES -> cameraAngles(project, parameter, body, where, actions)
                FOV -> {
                    require(absoluteFov(parameter, body, actions)) { "$where: 1.21.1 ComputeFov listener has no proven 26.1.2 transport" }
                    notes += ReportNote("Viewport events", "$where: keep the guarded absolute FOV for world and HUD, narrowing only at ComputeFov.setFOV(float)")
                }
                FOG_COLOR -> notes += ReportNote("Viewport events", "$where: ViewportEvent.ComputeFogColor keeps its members and its once-per-frame " +
                    "post (1.21.1 FogRenderer#setupColor, 26.1.2 FogRenderer#computeFogColor); platform: the colour handed in is the one 26.1.2 " +
                    "computes from environment attributes with sRGB blending, for vanilla and every listener alike")
                else -> throw IllegalArgumentException("$where: 1.21.1 ${type.substringAfterLast('.')} listener has no proven 26.1.2 transport " +
                    "(26.1.2 posts ComputeFov from Camera#modifyFovBasedOnDeathOrFluid for the world and the HUD field of view; the abstract ViewportEvent receives all of them)")
            }
            accepted += parameter.type
        }
        // A RenderFog or ComputeCameraAngles held anywhere else (a field, a local, a helper parameter, a class-literal
        // registration whose listener parameter is inferred) escapes the listener's proof.
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (type.parentNode.orElse(null).let { it is ClassOrInterfaceType && it.scope.orElse(null) === type }) continue
            if (accepted.any { it === type }) continue
            val event = eventType(type) ?: continue
            if (event == FOG_COLOR || event == VIEWPORT && type.parentNode.orElse(null) !is ClassExpr) continue
            throw IllegalArgumentException("`${location(project, type)}`: a 1.21.1 ${event.substringAfterLast('.')} outside an explicitly typed listener " +
                "parameter (`${type.parentNode.orElse(type)}`): its uses cannot be proven against the 26.1.2 event")
        }
        legacyEnums(project, unit, unit, FOG_MODE, "FogMode", actions)
        // Wrap NeoForge.EVENT_BUS.register(instance) for a proven bus-registered RenderFog listener instance.
        fogInstanceRegistrations[unit]?.let { calls ->
            val pkg = pkg(project)
            for (call in calls) {
                actions += {
                    val arg = call.getArgument(0).clone()
                    call.setArgument(0, MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyRenderFog"), "registerListener").addArgument(arg))
                }
            }
        }
        // The client family's other per-unit render state contract (lead decision 2, round 15).
        actions += toggles.plan(project, unit, units)
        // Vanilla texture path literals with a proven 26.1.2 rename (task 3, round 15); lateActions refuses the rest.
        actions += literals.plan(project, unit)
        // A mod's own 1.21.1 ItemColor implementations and registrations (lead request, round 15).
        actions += itemColors.plan(project, unit)
        return actions
    }

    private val toggles = Neo2612RenderStateToggles()
    private val literals = Neo2612VanillaLiterals { units }
    private val itemColors = Neo2612ProjectItemColors(linkedClientContracts, forceItemColors)

    /** Retire `@Mixin(ItemColors.class)` map-accessor interfaces replaced by `LegacyItemColors#entries()`. */
    fun retiresItemColorsAccessor(project: Path, unit: CompilationUnit, mixins: Neo2612GeneratedMixins): Boolean =
        itemColors.retires(project, unit, mixins)

    /** The client family's checks of each unit after every other edit: vanilla texture path literals (task 3, round 15). */
    fun lateActions(project: Path, unit: CompilationUnit): List<() -> Unit> = literals.lateActions(project, unit)

    private fun resolvedType(type: ClassOrInterfaceType): String? =
        runCatching { type.resolve().let { if (it.isReferenceType) it.asReferenceType().qualifiedName else null } }.getOrNull()

    // Use the source SDK's actual enum declarations as a negative filter. If the solver
    // cannot enumerate one, retain normal resolution for every reference in that scope.
    private val enumNames by lazy {
        listOf(FOG_MODE, FOG_SHAPE).associateWith { name ->
            runCatching { types()?.tryToSolveType(name)?.correspondingDeclaration?.asEnum()
                ?.enumConstants?.map { it.name }?.toSet()?.takeIf { it.isNotEmpty() } }.getOrNull()
        }
    }

    private fun enumConstantType(expression: Expression): String? = runCatching {
        val declaration = when (expression) {
            is FieldAccessExpr -> expression.resolve()
            is NameExpr -> expression.resolve()
            else -> null
        }
        if (declaration != null && declaration.isEnumConstant) declaration.asEnumConstant().type.describe() else null
    }.getOrNull()

    /**
     * The 1.21.1 enum [qualified] (26.1.2 has none with these constants) names LegacyRenderFog.[nested] inside [scope]:
     * scoped type names and constant accesses are replaced, a single-type import of the enum is renamed.
     */
    private fun legacyEnums(project: Path, unit: CompilationUnit, scope: Node, qualified: String, nested: String, actions: MutableList<() -> Unit>) {
        // A fluid type's 1.21.1 modifyFogRender(Camera, FogMode, ...) is the client fluid family's (Neo2612ClientFluids).
        fun fluidHook(node: Node) = node.findAncestor(MethodDeclaration::class.java).map { it.nameAsString == "modifyFogRender" && it.parameters.size == 7 }.orElse(false)
        val types = scope.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == nested && resolvedType(it) == qualified && !fluidHook(it) }
        val candidates = enumNames[qualified]
        val constants = scope.findAll(FieldAccessExpr::class.java).filter {
            (candidates == null || it.nameAsString in candidates) && enumConstantType(it) == qualified && !fluidHook(it)
        }
        val bare = scope.findAll(NameExpr::class.java).filter { it.parentNode.orElse(null) !is FieldAccessExpr && (candidates == null || it.nameAsString in candidates) && enumConstantType(it) == qualified && !fluidHook(it) }
        val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == qualified }
        if (types.isEmpty() && constants.isEmpty() && bare.isEmpty()) return
        require(bare.isEmpty()) { "`${location(project, bare.first())}`: a statically imported 1.21.1 $nested constant `${bare.first()}` has no proven transport" }
        require(fogListeners.size == 1) {
            "`${location(project, (types + constants).first())}`: the 1.21.1 $qualified exists only for RenderFog listeners, and this project has " +
                "${fogListeners.size} transported RenderFog listeners"
        }
        val target = "${pkg(project)}.LegacyRenderFog.$nested"
        actions += {
            for (constant in constants) constant.replace(StaticJavaParser.parseExpression("$target.${constant.nameAsString}"))
            for (type in types) {
                if (!type.scope.isPresent && imported != null) continue
                type.replace(StaticJavaParser.parseClassOrInterfaceType(target))
            }
            imported?.setName(target)
            // 26.1.2 has neither net.minecraft.client.renderer.FogRenderer nor the 1.21.1 FogShape: an import nothing names any more goes.
            for (import in unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in setOf(FOG_SHAPE, LEGACY_FOG_RENDERER) }.toList()) {
                val simple = import.nameAsString.substringAfterLast('.')
                val named = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple && !it.scope.isPresent } ||
                    unit.findAll(NameExpr::class.java).any { it.nameAsString == simple } ||
                    unit.findAll(FieldAccessExpr::class.java).any { (it.scope as? NameExpr)?.nameAsString == simple }
                if (!named) import.remove()
            }
        }
    }

    /**
     * A RenderFog listener is posted by the generated LegacyRenderFog exactly as 1.21.1 posted it: the same passes with
     * the same 1.21.1 inputs, each result written into the FogData fields that draw that pass's geometry in 26.1.2.
     * The listener must be a static @SubscribeEvent method of an @EventBusSubscriber class (the adapter calls it in
     * place of the event bus); its dimension inputs must be provable: the 1.21.1 isFoggyAt of every dimension
     * (vanilla effects and project dimension types naming them) and, for a listener that writes state, the number of
     * sky passes each dimension's 1.21.1 renderSky ran per frame.
     */
    private fun renderFog(project: Path, parameter: Parameter, body: Node, where: String, actions: MutableList<() -> Unit>) {
        require(fogListeners.size == 1) {
            "$where: the project has ${fogListeners.size} 1.21.1 RenderFog listeners (${fogListeners.joinToString { location(project, it) }}); 1.21.1 posted " +
                "them in priority and registration order with cancellation skipping later ones; their combined order is unproven"
        }
        val method = parameter.parentNode.orElse(null) as? MethodDeclaration
        val owner = method?.parentNode?.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
        val staticSubscriber = method != null && method.isStatic && method.annotations.any { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" } &&
            owner != null && owner.annotations.any { it.nameAsString.substringAfterLast('.') == "EventBusSubscriber" } &&
            (owner.isTopLevelType || owner.isStatic)
        val instanceRegistered = !staticSubscriber && method != null && owner != null && fogInstanceRegistrations.isNotEmpty()
        require(staticSubscriber || instanceRegistered) {
            "$where: a 1.21.1 RenderFog listener other than a static @SubscribeEvent method of an @EventBusSubscriber class or an instance " +
                "@SubscribeEvent method registered via NeoForge.EVENT_BUS.register(...): the generated LegacyRenderFog calls it in place of the " +
                "event bus, which needs its registration to be statically provable"
        }
        val listenerMethod = requireNotNull(method) { "$where: RenderFog listener is not a method" }
        val name = parameter.nameAsString
        for (use in uses(body, name, parameter)) {
            val call = use.parentNode.orElse(null) as? MethodCallExpr
            require(call != null && call.scope.orElse(null) === use) {
                "$where: the 1.21.1 RenderFog event escapes the listener (`${use.parentNode.orElse(use)}`): its uses cannot be proven against the 1.21.1 event"
            }
            require(call.nameAsString in LEGACY_MEMBERS) { "$where reads 1.21.1 RenderFog#${call.nameAsString} (`$call`): no 1.21.1 RenderFog member of that name" }
        }
        // A listener that writes no state and calls only proven queries computed the same result in every 1.21.1 sky pass of a
        // frame; any other listener sees every pass, in 1.21.1 count and order (lead decision 1, round 14).
        val state = stateWrite(body, mutableSetOf(), parameter)
        val memoized = sortedSetOf<String>()
        if (state != null) {
            stateWrite(body, mutableSetOf(), parameter, writes = false, memoized = memoized)?.let { call ->
                throw IllegalArgumentException("$where makes an unproven call (`$call`): 1.21.1 posted RenderFog once for LevelRenderer 953, once per " +
                    "skyFogSetup run of the dimension's renderSky (956) and once for the terrain (959), interleaved with the frame's sky drawing; the " +
                    "generated adapter posts a frame's passes together at the 26.1.2 RenderFog post, which is exact only for project state, proven " +
                    "queries and library state the loaded bytecode proves idempotent memoization")
            }
            interleavedWrite(project, listenerMethod)?.let { write ->
                throw IllegalArgumentException("$where writes state that `$write` also writes, and that code runs between 1.21.1's first sky and its terrain " +
                    "fog setup (LevelRenderer 953-959: DimensionSpecialEffects#renderSky and getSunriseColor overrides, IClientFluidTypeExtensions#modifyFogRender " +
                    "overrides, RenderLevelStageEvent AFTER_SKY listeners, LevelRenderer mixins); the adapter posts a frame's passes together at the 26.1.2 " +
                    "RenderFog post, so that interleaving is not reproduced")
            }
            // A memoizing member whose library state the window must not touch (lead decision 1, round 16).
            for (key in memoized) {
                val window = MEMOIZING.windows[key] ?: continue
                libraryInWindow(project, window)?.let { use ->
                    throw IllegalArgumentException("$where calls $key, whose library writes are non-interfering only while no code 1.21.1 ran between its " +
                        "first sky and its terrain fog setup runs that library (${window.packages.joinToString()}); the adapter replays the listener's calls " +
                        "together at the 26.1.2 RenderFog post, and window code runs it: $use")
                }
            }
            val template = dimensionEffectsTemplate().orEmpty()
            val missing = SKY_RUN_CONTRACT.filter { it !in template }
            require(missing.isEmpty()) {
                "$where writes state (`$state`): it sees every 1.21.1 sky pass of a frame (LevelRenderer 953, each skyFogSetup run of the level's renderSky " +
                    "956, terrain 959), and their count needs the dimension family's 1.21.1 renderSky contract on LegacyDimensionEffects " +
                    "(${missing.joinToString { it.removeSuffix("(") }} missing in this build)"
            }
        }
        val pkg = pkg(project)
        val ownerFqn = owner!!.fullyQualifiedName.orElseThrow()
        fogAdapter = "$ownerFqn.${method!!.nameAsString}"
        if (instanceRegistered) {
            fogInstanceClass = ownerFqn
            fogInstanceMethod = method.nameAsString
        }
        allPasses = state != null
        closerWaterFog = closerWaterFog(project)
        notes += ReportNote("Viewport events", "$where: ViewportEvent.RenderFog posted by the generated LegacyRenderFog as 1.21.1 posted it: " +
            (if (state == null) "per frame one sky pass (the listener writes no state and calls only proven queries, so every 1.21.1 sky pass computed " +
                "the same result) and one terrain pass"
            else "per frame every 1.21.1 pass in count and order (the listener writes state, `$state`): LevelRenderer#renderLevel's sky pass (953), " +
                "one per skyFogSetup run of the level's renderSky (956: the dimension family's ported override, else 1.21.1 LevelRenderer#renderSky's " +
                "own one run plus one after the stars when the sky is not foggy, the camera is in neither powder snow nor lava, no blindness or darkness, " +
                "sky type NORMAL and 1.21.1 star brightness times one minus rain positive), then the terrain pass (959); the passes of a frame run " +
                "together at the 26.1.2 RenderFog post (the listener calls only proven queries" +
                (if (memoized.isEmpty()) "" else " and library members whose every write the loaded jars' bytecode proves idempotent memoization with " +
                    "reset paths outside the window (library-memoizing-members.json: ${memoized.joinToString()}), which replay in 1.21.1 count and order" +
                    memoized.mapNotNull { key -> MEMOIZING.windows[key]?.let { "$key only while no window code runs ${it.packages.joinToString()}" } }
                        .let { if (it.isEmpty()) "" else "; ${it.joinToString("; ")}: the window code (its overrides, stage listeners and LevelRenderer " +
                            "mixins, transitively) calls, constructs and names nothing of it, none of the vanilla members its mixins inject into, no event " +
                            "it listens to, and no project mixin handler that runs it injects into a member the window code or 1.21.1's own window code calls" }) +
                ", and no code 1.21.1 ran between 953 and 959 writes its state); 1.21.1 fogged the vanilla dark disc with the second renderSky run and 26.1.2 with the frame's skyEnd, so a frame whose two " +
                "runs leave different sky fog ends while the dark disc draws throws an IllegalStateException") +
            ", each with the 1.21.1 FogRenderer#setupFog inputs (the level's 1.21.1 isFoggyAt at the camera's floor(x)/floor(y) through the " +
            "dimension family's LegacyDimensionEffects, boss-bar fog, fluid, blindness/darkness, 1.21.1 has_closer_water_fog); the cancelled sky pass " +
            "that fogged 1.21.1's sky disc (renderSky's first run) writes FogData.skyEnd, a ported renderSky binds each draw to its own 1.21.1 " +
            "setupFog call through LegacyRenderFog#skyFog, a cancelled terrain pass writes the render-distance fields when cylindrical and the " +
            "environmental fields when spherical, and cloudEnd (1.21.1 clouds drew under the terrain pass, LevelRenderer 959 then 1212); uncancelled " +
            "passes keep 26.1.2's values. Platform: 26.1.2 fogs the sky from 0 to skyEnd and clouds from 0 to cloudEnd for every sky and cloud (1.21.1 " +
            "used the pass's start and shape), max-combines environmental and render-distance fog for all terrain, and posts its own RenderFog to " +
            "other mods' listeners (cancellation by other mods' 1.21.1 listeners is not reproduced across mods)")
        legacyEnums(project, body.findCompilationUnit().orElseThrow(), body, FOG_SHAPE, "FogShape", actions)
        actions += {
            parameter.setType(StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyRenderFog"))
            method.annotations.filter { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" }.toList().forEach { it.remove() }
        }
    }

    private var fogAdapter: String? = null
    private var fogInstanceClass: String? = null
    private var fogInstanceMethod: String? = null
    private var allPasses = false
    private var closerWaterFog: Set<String> = emptySet()

    /** The project callables [node] reaches through resolvable calls and constructions, transitively. */
    private fun reach(node: Node, seen: MutableSet<Node>) {
        for (creation in node.findAll(ObjectCreationExpr::class.java)) {
            val ast = runCatching { creation.resolve().toAst().orElse(null) }.getOrNull() ?: continue
            if (seen.add(ast)) reach(ast, seen)
        }
        for (call in node.findAll(MethodCallExpr::class.java)) {
            val ast = runCatching { call.resolve().toAst().orElse(null) }.getOrNull() ?: continue
            if (ast is MethodDeclaration && seen.add(ast)) reach(ast, seen)
        }
    }

    /** The project field a written or read expression names ("owner#name"), or null. */
    private fun projectField(expression: Expression): String? {
        val target = when (expression) {
            is ArrayAccessExpr -> return projectField(expression.name)
            is EnclosedExpr -> return projectField(expression.inner)
            is NameExpr, is FieldAccessExpr -> expression
            else -> return null
        }
        val resolved = runCatching { if (target is NameExpr) target.resolve() else (target as FieldAccessExpr).resolve() }.getOrNull() ?: return null
        if (!resolved.isField) return null
        val field = resolved.asField()
        if (runCatching { field.toAst().isPresent }.getOrDefault(false).not()) return null
        return "${field.declaringType().qualifiedName}#${field.name}"
    }

    /**
     * A project write, outside the listener's own code, to a project field the listener's code reads or writes, made by code
     * 1.21.1 ran between its first sky and its terrain fog setup (LevelRenderer 953-959): DimensionSpecialEffects#renderSky
     * and #getSunriseColor overrides (LevelRenderer 1588, 1612), RenderLevelStageEvent listeners (AFTER_SKY, 957), mixins
     * into LevelRenderer, and everything they reach. 1.21.1 interleaved such writes with the listener's passes.
     */
    private fun interleavedWrite(project: Path, listener: MethodDeclaration): String? {
        val code = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>()).also { it += listener; reach(listener, it) }
        val fields = code.flatMap { node -> (node.findAll(NameExpr::class.java) + node.findAll(FieldAccessExpr::class.java)).mapNotNull { projectField(it) } }.toSet()
        if (fields.isEmpty()) return null
        val window = windowCode()
        for (unit in units) {
            val targets = unit.findAll(AssignExpr::class.java).map { it.target to it } +
                unit.findAll(UnaryExpr::class.java).filter { it.operator in INCREMENTS }.map { it.expression to it }
            for ((target, write) in targets) {
                val simple = when (target) { is NameExpr -> target.nameAsString; is FieldAccessExpr -> target.nameAsString; else -> null }
                if (simple != null && fields.none { it.endsWith("#$simple") }) continue
                val field = projectField(target) ?: continue
                if (field !in fields) continue
                val callable = write.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) ?: continue
                if (callable in code) continue
                if (callable in window) return "${location(project, write)} $write"
            }
        }
        return null
    }

    /**
     * The project code 1.21.1 ran between its first sky and its terrain fog setup (LevelRenderer 953-959), transitively:
     * DimensionSpecialEffects#renderSky and #getSunriseColor overrides (LevelRenderer 1588, 1612), client fluid
     * extensions' modifyFogRender (FogRenderer#setupFog), RenderLevelStageEvent listeners (AFTER_SKY, 957; every stage
     * listener counts) and mixins into LevelRenderer.
     */
    private fun windowCode(): MutableSet<Node> {
        val window = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())
        for (unit in units) {
            for (declaration in unit.findAll(MethodDeclaration::class.java)) {
                val stage = declaration.annotations.any { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" } &&
                    declaration.parameters.any { it.type.asString().contains("RenderLevelStageEvent") }
                val mixin = declaration.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).map { type ->
                    type.annotations.any { it.nameAsString.substringAfterLast('.') == "Mixin" && it.toString().contains("LevelRenderer") }
                }.orElse(false)
                if (stage || mixin || declaration.nameAsString in WINDOW_OVERRIDES) {
                    if (window.add(declaration)) reach(declaration, window)
                }
            }
        }
        return window
    }

    private val ownerDeclarations = mutableMapOf<String, com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration?>()

    /** Whether a call of a member declared on [declaring] may run the same-named member of [owner] (same type, or either inherits the other). */
    private fun related(declaring: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration, owner: String): Boolean {
        if (declaring.qualifiedName == owner) return true
        if (runCatching { declaring.getAllAncestors().any { it.qualifiedName == owner } }.getOrDefault(true)) return true
        // Unresolvable owners count as related: the proof needs every pair decided.
        val resolved = ownerDeclarations.getOrPut(owner) { runCatching { types()?.solveType(owner) }.getOrNull() } ?: return true
        return runCatching { resolved.getAllAncestors().any { it.qualifiedName == declaring.qualifiedName } }.getOrDefault(true)
    }

    /**
     * The first use of [library] by code the 1.21.1 window ran, or null (lead decision 1, round 16): window code (see
     * [windowCode]) that calls, constructs, references or names a library type, calls a member the library's mixins inject
     * into or constructs an event the library listens to, or makes a call the solver cannot resolve; or a project mixin
     * handler that runs library code (or a call it cannot resolve) injecting into a member the window code or 1.21.1's own
     * window code (FogRenderer#setupFog, LevelRenderer#renderSky, ClientHooks#dispatchRenderStage and #onFogRender) calls.
     */
    private fun libraryInWindow(project: Path, library: LibraryWindow): String? {
        fun inLibrary(type: String) = library.packages.any { type.startsWith(it) }
        fun hook(declaring: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration, name: String) =
            library.hooks.any { it.substringAfter('#') == name && related(declaring, it.substringBefore('#')) }
        /** The first library use in [nodes]: a description, or null. */
        fun use(nodes: Collection<Node>): String? {
            for (node in nodes) {
                fun at(expression: Node, what: String) = "`${location(project, expression)}` `$expression` ($what)"
                for (call in node.findAll(MethodCallExpr::class.java)) {
                    val resolved = runCatching { call.resolve() }.getOrNull() ?: return at(call, "a call the solver cannot resolve")
                    val declaring = resolved.declaringType()
                    if (inLibrary(declaring.qualifiedName)) return at(call, "calls ${declaring.qualifiedName}#${resolved.name}")
                    if (hook(declaring, resolved.name)) return at(call, "calls a member the library's mixins inject into")
                }
                for (reference in node.findAll(MethodReferenceExpr::class.java)) {
                    val resolved = runCatching { reference.resolve() }.getOrNull() ?: return at(reference, "a method reference the solver cannot resolve")
                    val declaring = resolved.declaringType()
                    if (inLibrary(declaring.qualifiedName)) return at(reference, "references ${declaring.qualifiedName}#${resolved.name}")
                    if (hook(declaring, resolved.name)) return at(reference, "references a member the library's mixins inject into")
                }
                for (creation in node.findAll(ObjectCreationExpr::class.java)) {
                    val type = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                        ?: return at(creation, "a construction the solver cannot resolve")
                    if (inLibrary(type)) return at(creation, "constructs $type")
                    if (type in library.events) return at(creation, "constructs $type, an event the library listens to")
                }
                for (access in node.findAll(FieldAccessExpr::class.java)) {
                    val field = runCatching { access.resolve() }.getOrNull()?.takeIf { it.isField }?.asField() ?: continue
                    if (inLibrary(field.declaringType().qualifiedName)) return at(access, "reads ${field.declaringType().qualifiedName}#${field.name}")
                }
                for (type in node.findAll(ClassOrInterfaceType::class.java)) {
                    val name = resolvedType(type) ?: continue
                    if (inLibrary(name)) return at(type, "names $name")
                }
            }
            return null
        }
        val window = windowCode()
        use(window)?.let { return "window code $it" }
        // Project mixins whose handlers run library code: none may inject into a member the window calls.
        val windowCalls = window.flatMap { it.findAll(MethodCallExpr::class.java) }.mapNotNull { call -> runCatching { call.resolve() }.getOrNull() }
        for (unit in units) {
            for (mixin in unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                val annotation = mixin.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
                val targets = annotation.findAll(ClassExpr::class.java).map { runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: it.type.asString() } +
                    annotation.findAll(MemberValuePair::class.java).filter { it.nameAsString == "targets" }
                        .flatMap { it.findAll(StringLiteralExpr::class.java) }.map { it.asString().replace('/', '.').replace('$', '.') }
                for (handler in mixin.methods) {
                    val names = handler.annotations.filter { it.nameAsString.substringAfterLast('.') in INJECTORS }
                        .flatMap { injector -> injector.findAll(MemberValuePair::class.java).filter { it.nameAsString == "method" } }
                        .flatMap { it.findAll(StringLiteralExpr::class.java) }
                        .map { it.asString().substringBefore('(').substringAfterLast(';').substringAfterLast('.') }
                        .ifEmpty {
                            // An overwrite or a plain method of the mixin takes the place of the same-named target member.
                            val ignored = setOf("Shadow", "Accessor", "Invoker", "Unique")
                            if (handler.annotations.any { it.nameAsString.substringAfterLast('.') in ignored } || handler.isStatic) emptyList() else listOf(handler.nameAsString)
                        }
                    if (names.isEmpty()) continue
                    val code = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>()).also { it += handler; reach(handler, it) }
                    val runs = use(code) ?: continue
                    for (target in targets) for (name in names) {
                        val declaration = ownerDeclarations.getOrPut(target) { runCatching { types()?.solveType(target) }.getOrNull() }
                        // An unresolvable target matches every same-named member.
                        library.vanilla.firstOrNull { it.substringAfter('#') == name && (declaration == null || related(declaration, it.substringBefore('#'))) }?.let { member ->
                            return "the mixin handler `${location(project, handler)}` ${handler.nameAsString} injects into $target#$name and runs the library " +
                                "($runs); 1.21.1's own window code calls $member"
                        }
                        windowCalls.firstOrNull { it.name == name && related(it.declaringType(), target) }?.let { called ->
                            return "the mixin handler `${location(project, handler)}` ${handler.nameAsString} injects into $target#$name and runs the library " +
                                "($runs); window code calls ${called.declaringType().qualifiedName}#${called.name}"
                        }
                    }
                }
            }
        }
        return null
    }

    private fun resourceRoots(project: Path) = listOf("src/main/resources", "src/generated/resources").map { project.resolve(it) }.filter { it.toFile().isDirectory }

    /** 1.21.1 #minecraft:has_closer_water_fog: the 1.21.1 client jar's values plus this project's own tag files (a replacing file replaces them). */
    private fun closerWaterFog(project: Path): Set<String> {
        val result = linkedSetOf("minecraft:swamp", "minecraft:mangrove_swamp")
        for (root in resourceRoots(project)) {
            val file = root.resolve("data/minecraft/tags/worldgen/biome/has_closer_water_fog.json")
            if (!file.toFile().isFile) continue
            val json = kotlinx.serialization.json.Json.parseToJsonElement(file.toFile().readText()) as kotlinx.serialization.json.JsonObject
            if ((json["replace"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true") result.clear()
            for (value in (json["values"] as? kotlinx.serialization.json.JsonArray).orEmpty()) {
                val id = (value as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: ((value as? kotlinx.serialization.json.JsonObject)?.get("id") as? kotlinx.serialization.json.JsonPrimitive)?.content
                require(id != null && !id.startsWith("#")) { "1.21.1 has_closer_water_fog entry `$value` of $file is not a biome id this port can list" }
                result += if (':' in id) id else "minecraft:$id"
            }
        }
        return result
    }

    private fun cameraAngles(project: Path, parameter: Parameter, body: Node, where: String, actions: MutableList<() -> Unit>) {
        val name = parameter.nameAsString
        val detached = mutableListOf<MethodCallExpr>()
        fun cameraUse(expression: Expression) {
            val call = expression.parentNode.orElse(null) as? MethodCallExpr
            require(call != null && call.scope.orElse(null) === expression) {
                "$where: the 1.21.1 ComputeCameraAngles camera escapes the listener (`${expression.parentNode.orElse(expression)}`): its detached flag cannot be proven"
            }
            CAMERA_REFUSED[call.nameAsString]?.let { throw IllegalArgumentException("$where reads 1.21.1 Camera#${call.nameAsString} during ComputeCameraAngles (`$call`): $it") }
            if (call.nameAsString == "isDetached" && call.arguments.isEmpty()) detached += call
        }
        for (use in uses(body, name, parameter)) {
            val call = use.parentNode.orElse(null) as? MethodCallExpr ?: continue
            if (call.scope.orElse(null) !== use || call.nameAsString != "getCamera") continue
            val holder = call.parentNode.orElse(null)
            if (holder is VariableDeclarator && holder.initializer.orElse(null) === call) {
                for (read in uses(body, holder.nameAsString, holder)) {
                    require((read.parentNode.orElse(null) as? AssignExpr)?.target !== read) { "$where reassigns the ComputeCameraAngles camera `${holder.nameAsString}`" }
                    cameraUse(read)
                }
            } else cameraUse(call)
        }
        notes += ReportNote("Viewport events", "$where: ViewportEvent.ComputeCameraAngles keeps its members and its point in the camera update " +
            "(1.21.1 Camera#setup, 26.1.2 Camera#alignWithEntity, both before the position is set)" +
            (if (detached.isEmpty()) "" else "; Camera#isDetached reads the value 1.21.1 had stored before the event (LegacyViewportEvents#detached), as 26.1.2 stores it after") +
            "; platform: 26.1.2 skips the event while the camera entity rides a minecart with lerped NewMinecartBehavior (experimental minecart feature)")
        if (detached.isEmpty()) return
        helper = true
        val pkg = pkg(project)
        actions += { for (call in detached) call.replace(StaticJavaParser.parseExpression("$pkg.LegacyViewportEvents.detached()")) }
    }

    fun notes(): List<ReportNote> = notes.toList() + toggles.notes() + literals.notes() + itemColors.notes()

    fun generated(project: Path): Map<Path, String> {
        val result = linkedMapOf<Path, String>()
        result += itemColors.generated(project)
        if (!helper && fogAdapter == null) return result
        val pkg = pkg(project)
        fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")).bufferedReader().use { it.readText() }
        if (helper) result[project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyViewportEvents.java")] = template("LegacyViewportEvents").replace("@PACKAGE@", pkg)
        fogAdapter?.let { listener ->
            val modId = requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) { "The RenderFog adapter subscribes for a literal owning mod_id" }
            // The 1.21.1 renderSky run count (dimension family contract) is generated only for a listener that sees every pass.
            val passes = Regex("""/\*@ALL_PASSES\{\*/(.*?)/\*}@\*/""", RegexOption.DOT_MATCHES_ALL)
            val instanceBlock = Regex("""/\*@INSTANCE_REG\{\*/(.*?)/\*}@\*/""", RegexOption.DOT_MATCHES_ALL)
            val instanceClass = fogInstanceClass
            val dispatch = if (instanceClass != null) {
                "for ($instanceClass modporterFogListener : INSTANCES) { modporterFogListener.${fogInstanceMethod!!}(event); }"
            } else {
                "$listener(event);"
            }
            result[project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyRenderFog.java")] = template("LegacyRenderFog")
                .replace(passes) { if (allPasses) it.groupValues[1] else "" }
                .replace(instanceBlock) { if (instanceClass != null) it.groupValues[1].replace("@INSTANCE_TYPE@", instanceClass) else "" }
                .replace("@PACKAGE@", pkg).replace("@MODID@", modId).replace("@LISTENER_DISPATCH@", dispatch)
                .replace("@LISTENER@", listener).replace("@ALL_PASSES@", allPasses.toString())
                // The dimension family's 1.21.1 isFoggyAt contract (vanilla, project and linked-library dimension types).
                .replace("@DIMENSION_EFFECTS@", "com.modporter.generated.$modId.v2612.client.LegacyDimensionEffects")
                .replace("@CLOSER_WATER_FOG@", closerWaterFog.joinToString(", ") { "\"$it\"" })
        }
        return result
    }
}

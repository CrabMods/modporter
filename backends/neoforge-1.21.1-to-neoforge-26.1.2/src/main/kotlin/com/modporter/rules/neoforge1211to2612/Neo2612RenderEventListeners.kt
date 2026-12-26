package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.ReportNote
import java.util.IdentityHashMap

/**
 * 1.21.1 RenderLivingEvent, RenderPlayerEvent, RenderArmEvent and RenderHandEvent listeners of the project on the 26.1.2 events.
 *
 * 1.21.1 RenderLivingEvent<T, M> (LivingEntityRenderer.java:53/:139) and RenderPlayerEvent (PlayerRenderer.java:71/:73) carried the
 * rendered entity, renderer, partial tick, pose stack, buffer source and packed light. 26.1.2 RenderLivingEvent<T, S, M>
 * (LivingEntityRenderer.java:75/:113) and RenderPlayerEvent<T extends Avatar & ClientAvatarEntity> (AvatarRenderer.java:161-162) are
 * posted at the same points with the render state, renderer, partial tick, pose stack and a submit collector. A listener method
 * whose one parameter is such an event keeps its body: the parameter takes the 26.1.2 type arguments (three wildcards for the living
 * events, dropping method type parameters used only as the 1.21.1 event's arguments; the player events stay raw as in 1.21.1), the
 * body runs only for entities 1.21.1 posted the event for (LegacyRenderEvents#legacy: players for RenderPlayerEvent, never the
 * 26.1.2-only vanilla types), and getEntity() is the entity the state was extracted from. isCanceled, setCanceled, getPoseStack and
 * getPartialTick keep their meaning (26.1.2 posts the state's partial tick of the same frame), and `event instanceof` its own type
 * stays true; getPackedLight is the state's extracted light; getMultiBufferSource is legacy buffers of the event's collector (with
 * the state's outline color) and a legacy submission of the entity with the camera state of the posting submit, opened for the
 * body and submitted when it ends, as 1.21.1 drew into the render's buffer source during the listener. Inside such a body, 1.21.1
 * dispatcher renders and `render` calls of legacy renderers run into that submission (Neo2612EntityRendering). The renderer of the
 * 1.21.1 event, buffers that may escape the body (read in a lambda or class body, held anywhere but a local used directly), any
 * other use of the event and a listener lambda have no transport and fail closed.
 *
 * 26.1.2 RenderArmEvent and RenderHandEvent keep every 1.21.1 member but the buffers (ClientHooks#renderSpecificFirstPersonArm and
 * #renderSpecificFirstPersonHand post them at the same points of the first-person hand render): getMultiBufferSource in a one-parameter
 * listener is legacy buffers of the event's collector (no outline: 1.21.1 handed the hand render's plain buffer source), submitted
 * when the body ends; anywhere else it fails closed.
 */
internal class Neo2612RenderEventListeners(units: List<CompilationUnit>,
    private val nativeFirstPerson: Set<MethodDeclaration> = emptySet(),
    private val isShadowHelperCall: (MethodCallExpr, com.github.javaparser.ast.expr.Expression) -> Boolean = { _, _ -> false },
    private val pkg: () -> String) {
    companion object {
        const val NOTES = "Render event listeners"
        private const val EVENTS = "net.neoforged.neoforge.client.event."
        private val LIVING = setOf("${EVENTS}RenderLivingEvent", "${EVENTS}RenderLivingEvent.Pre", "${EVENTS}RenderLivingEvent.Post")
        private val PLAYER = setOf("${EVENTS}RenderPlayerEvent", "${EVENTS}RenderPlayerEvent.Pre", "${EVENTS}RenderPlayerEvent.Post")
        private val FIRST_PERSON = setOf("${EVENTS}RenderArmEvent", "${EVENTS}RenderHandEvent")
        private val KEPT = setOf("isCanceled", "setCanceled", "getPoseStack", "getPartialTick")
        private val REFUSED = mapOf(
            "getRenderer" to "the 26.1.2 renderer is a render-state renderer whose model and hooks are not the 1.21.1 ones")
        private const val BODY = "modporter\$body"
        /** Simple names of the event types, for the per-file symbol gate. */
        val names = listOf("RenderLivingEvent", "RenderPlayerEvent", "RenderArmEvent", "RenderHandEvent")
    }

    val failures = IdentityHashMap<CompilationUnit, String>()
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val notes = mutableListOf<Pair<CompilationUnit, String>>()
    /** Listener methods whose body runs inside a legacy submission of the event's entity (living and player events with buffers). */
    private val submissionBodies = java.util.Collections.newSetFromMap(IdentityHashMap<MethodDeclaration, Boolean>())
    /** First-person event buffer reads a listener transports. */
    private val firstPersonBuffers = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
    private val claimedNodes = java.util.Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
    private val visibilityPatterns = java.util.Collections.newSetFromMap(IdentityHashMap<InstanceOfExpr, Boolean>())
    private val modelSwapPatterns = java.util.Collections.newSetFromMap(IdentityHashMap<InstanceOfExpr, Boolean>())
    private val operandRewrites = IdentityHashMap<InstanceOfExpr, String>()
    private val visibilityUnitSet = java.util.Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>())
    /** Proven render-event wrapper classes (and static nested subclasses) qualified names -> wrapped 1.21.1 event FQN. */
    private val wrapperEventTypes = mutableMapOf<String, String>()
    private val wrapperOwnedTypes = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
    private val wrapperOwnedParams = java.util.Collections.newSetFromMap(IdentityHashMap<Parameter, Boolean>())
    val claims: Set<Node> get() = claimedNodes
    fun patternOperandRewrites(unit: CompilationUnit): Map<InstanceOfExpr, String> =
        operandRewrites.filterKeys { it.findCompilationUnit().orElse(null) === unit }
    var visibilityMixins = false
        private set
    var used = false
        private set
    /** Whether a living (or player) event body opens a legacy submission: it reads the posting submit's camera state. */
    var livingSubmissions = false
        private set
    /** Whether a player event body opens a legacy submission: AvatarRenderer#submit posts before its LivingEntityRenderer#submit. */
    var playerSubmissions = false
        private set

    init {
        discoverWrappers(units)
        for (unit in units) {
            if (Neo2612EntityRendering.isMixinUnit(unit)) continue
            try {
                bind(unit)
            } catch (failure: RuntimeException) {
                failures[unit] = failure.message ?: failure.toString()
            }
        }
    }

    /**
     * Discovers pure render-event wrapper classes (e.g. cross-loader event abstraction layers) that hold a final
     * RenderLivingEvent or RenderPlayerEvent field initialized in a 1-arg constructor and only expose delegating
     * getters (getEntity, getPoseStack, getPartialTick, getPackedLight, isCanceled, setCanceled, getRenderer,
     * getMultiBufferSource), together with any static nested Pre/Post subclasses calling `super(e)`.
     */
    private fun discoverWrappers(units: List<CompilationUnit>) {
        val playerRendererInterfaceMethods = mutableSetOf<Pair<String, String>>()
        for (unit in units) {
            if (Neo2612EntityRendering.isMixinUnit(unit)) continue
            val text = com.modporter.platforms.SourceMask.mask(unit.toString())
            if (!text.contains("RenderLivingEvent") && !text.contains("RenderPlayerEvent")) continue
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (cls.isInterface) continue
                val fieldDecl = cls.fields.singleOrNull { fd ->
                    fd.isFinal && fd.variables.size == 1 &&
                        qualified(fd.variables.single().type)?.let { it in LIVING || it in PLAYER } == true
                } ?: continue
                val fieldVar = fieldDecl.variables.single()
                val fieldType = fieldVar.type as? ClassOrInterfaceType ?: continue
                val eventFqn = qualified(fieldType) ?: continue
                val isPlayer = eventFqn in PLAYER
                val ctor = cls.constructors.singleOrNull { c ->
                    c.parameters.size == 1 && qualified(c.getParameter(0).type) == eventFqn
                } ?: continue
                val ctorParam = ctor.getParameter(0)
                val ctorParamType = ctorParam.type as? ClassOrInterfaceType ?: continue
                val ctorStmt = ctor.body.statements.singleOrNull() as? ExpressionStmt ?: continue
                val ctorAssign = ctorStmt.expression as? AssignExpr ?: continue
                if (ctorAssign.operator != AssignExpr.Operator.ASSIGN ||
                    (ctorAssign.value as? NameExpr)?.nameAsString != ctorParam.nameAsString) continue
                val fieldName = fieldVar.nameAsString

                // Validate every method in cls only delegates supported members of fieldName.
                val entityCalls = mutableListOf<MethodCallExpr>()
                val lightCalls = mutableListOf<MethodCallExpr>()
                val bufferCalls = mutableListOf<MethodCallExpr>()
                val rendererMethods = mutableListOf<MethodDeclaration>()
                var valid = true
                for (method in cls.methods) {
                    val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == fieldName }
                    if (uses.isEmpty()) continue
                    val singleStmt = method.body.orElse(null)?.statements?.singleOrNull()
                    if (uses.size != 1 || singleStmt == null) { valid = false; break }
                    if (singleStmt is ExpressionStmt) {
                        val voidCall = singleStmt.expression as? MethodCallExpr
                        if (voidCall != null && voidCall.scope.orElse(null) === uses.single() &&
                            voidCall.nameAsString == "setCanceled" && voidCall.arguments.size == 1 &&
                            method.parameters.size == 1 && (voidCall.getArgument(0) as? NameExpr)?.nameAsString == method.getParameter(0).nameAsString
                        ) continue
                        valid = false; break
                    }
                    val ret = singleStmt as? com.github.javaparser.ast.stmt.ReturnStmt
                    val singleCall = ret?.expression?.orElse(null) as? MethodCallExpr
                    if (singleCall == null || singleCall.scope.orElse(null) !== uses.single() || singleCall.arguments.isNotEmpty()) {
                        valid = false; break
                    }
                    when (singleCall.nameAsString) {
                        "getEntity" -> entityCalls += singleCall
                        "getPackedLight" -> lightCalls += singleCall
                        "getMultiBufferSource" -> bufferCalls += singleCall
                        "getPoseStack", "getPartialTick", "isCanceled" -> Unit
                        "getRenderer" -> {
                            if (isPlayer && qualified(method.type) == "net.minecraft.client.renderer.entity.player.PlayerRenderer") {
                                rendererMethods += method
                            } else {
                                valid = false; break
                            }
                        }
                        else -> { valid = false; break }
                    }
                }
                if (!valid) continue

                // Collect static nested subclasses wrapping Pre / Post via single-arg constructor calling super(e).
                val subWrappers = mutableListOf<Triple<ClassOrInterfaceDeclaration, Parameter, String>>()
                for (member in cls.members.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                    if (!member.isStatic || member.isInterface) continue
                    val ext = member.extendedTypes.singleOrNull()?.let(::qualified) ?: continue
                    val clsFqn = cls.fullyQualifiedName.orElse(null) ?: continue
                    if (ext != clsFqn) continue
                    val subCtor = member.constructors.singleOrNull() ?: continue
                    if (subCtor.parameters.size != 1) continue
                    val subParam = subCtor.getParameter(0)
                    val subFqn = qualified(subParam.type) ?: continue
                    if (if (isPlayer) subFqn !in PLAYER else subFqn !in LIVING) continue
                    val superInv = subCtor.body.statements.singleOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                    if (superInv.isThis || superInv.arguments.size != 1 || (superInv.getArgument(0) as? NameExpr)?.nameAsString != subParam.nameAsString) continue
                    if (member.methods.isNotEmpty() || member.fields.isNotEmpty()) continue
                    subWrappers += Triple(member, subParam, subFqn)
                }

                // Register wrapper & plan rewrites.
                cls.fullyQualifiedName.ifPresent { wrapperEventTypes[it] = eventFqn }
                wrapperOwnedTypes += fieldType
                wrapperOwnedTypes += ctorParamType
                wrapperOwnedParams += ctorParam
                for ((subCls, subParam, subFqn) in subWrappers) {
                    subCls.fullyQualifiedName.ifPresent { wrapperEventTypes[it] = subFqn }
                    (subParam.type as? ClassOrInterfaceType)?.let { wrapperOwnedTypes += it }
                    wrapperOwnedParams += subParam
                }
                for (rm in rendererMethods) {
                    for (iface in cls.implementedTypes) {
                        qualified(iface)?.let { playerRendererInterfaceMethods += it to rm.nameAsString }
                    }
                }
                used = true
                actions.getOrPut(unit) { mutableListOf() } += {
                    if (!isPlayer) {
                        fieldVar.setType(StaticJavaParser.parseClassOrInterfaceType(fieldType.nameWithScope + "<?, ?, ?>"))
                        ctorParam.setType(StaticJavaParser.parseClassOrInterfaceType(ctorParamType.nameWithScope + "<?, ?, ?>"))
                        for ((_, subParam, _) in subWrappers) {
                            val st = subParam.type as ClassOrInterfaceType
                            subParam.setType(StaticJavaParser.parseClassOrInterfaceType(st.nameWithScope + "<?, ?, ?>"))
                        }
                    }
                    for (c in entityCalls) c.replace(StaticJavaParser.parseExpression<Expression>("${pkg()}.LegacyRenderEvents.entity($fieldName)"))
                    for (c in lightCalls) c.replace(StaticJavaParser.parseExpression<Expression>("${pkg()}.LegacyRenderEvents.light($fieldName)"))
                    for (c in bufferCalls) c.replace(StaticJavaParser.parseExpression<Expression>("${pkg()}.LegacyRenderEvents.wrapperBuffers($fieldName)"))
                    for (rm in rendererMethods) {
                        rm.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.entity.player.AvatarRenderer<?>"))
                    }
                    if (rendererMethods.isNotEmpty()) {
                        unit.imports.removeIf { !it.isAsterisk && it.nameAsString == "net.minecraft.client.renderer.entity.player.PlayerRenderer" }
                    }
                }
            }
        }
        // Retype PlayerRenderer -> AvatarRenderer<?> on the interface methods implemented by discovered RenderPlayerEvent wrappers.
        if (playerRendererInterfaceMethods.isNotEmpty()) {
            for (unit in units) {
                for (iface in unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { it.isInterface }) {
                    val ifaceFqn = iface.fullyQualifiedName.orElse(null) ?: continue
                    val matched = iface.methods.filter { m ->
                        (ifaceFqn to m.nameAsString) in playerRendererInterfaceMethods &&
                            qualified(m.type) == "net.minecraft.client.renderer.entity.player.PlayerRenderer"
                    }
                    if (matched.isEmpty()) continue
                    actions.getOrPut(unit) { mutableListOf() } += {
                        for (m in matched) {
                            m.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.entity.player.AvatarRenderer<?>"))
                        }
                        if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "PlayerRenderer" }) {
                            unit.imports.removeIf { !it.isAsterisk && it.nameAsString == "net.minecraft.client.renderer.entity.player.PlayerRenderer" }
                        }
                    }
                }
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return actions[unit].orEmpty()
    }

    /** The units whose listener bodies open a legacy submission. */
    fun submissionUnits(): List<CompilationUnit> = submissionBodies.mapNotNull { it.findCompilationUnit().orElse(null) }.distinct()

    /** The units whose RenderLivingEvent.Pre listeners capture head/hat part visibility for ModelFeatureRenderer. */
    fun visibilityUnits(): List<CompilationUnit> = visibilityUnitSet.toList()

    /** Whether [test] is a HeadedModel/HumanoidModel pattern test on `event.getRenderer().getModel()` owned here. */
    fun ownsVisibilityPattern(test: InstanceOfExpr): Boolean = test in visibilityPatterns

    /** Whether [test] is a LivingEntityRenderer pattern test on `event.getRenderer()` for model-swap handling owned here. */
    fun ownsModelSwapPattern(test: InstanceOfExpr): Boolean = test in modelSwapPatterns

    fun notes(fileOf: (CompilationUnit) -> String): List<ReportNote> =
        notes.filter { (unit, _) -> unit !in failures }.map { (unit, text) -> ReportNote(NOTES, fileOf(unit) + text) }

    /**
     * Whether [node] runs directly in a living or player listener body that opens a legacy submission of the event's entity (not in
     * a lambda or class body there, which may run after the body).
     */
    fun inSubmission(node: Node): Boolean {
        val method = node.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        return method in submissionBodies && !deferred(node, method)
    }

    private fun qualified(type: com.github.javaparser.ast.type.Type): String? =
        runCatching { type.resolve().let { if (it.isReferenceType) it.asReferenceType().qualifiedName else null } }.getOrNull()

    private fun deferred(node: Node, method: Node): Boolean =
        generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== method }
            .any { it is LambdaExpr || it is MethodReferenceExpr || it is ObjectCreationExpr && it.anonymousClassBody.isPresent || it is LocalClassDeclarationStmt }

    private fun declarationOf(name: NameExpr): Node? = runCatching { name.resolve().toAst().orElse(null) }.getOrNull()

    private fun bind(unit: CompilationUnit) {
        val text = com.modporter.platforms.SourceMask.mask(unit.toString())
        if (names.none { text.contains(it) }) return
        val instanceTests = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
        for (parameter in unit.findAll(Parameter::class.java)) {
            if (parameter in wrapperOwnedParams) continue
            val name = qualified(parameter.type) ?: continue
            val method = parameter.parentNode.orElse(null) as? MethodDeclaration
            if (name in FIRST_PERSON) {
                if (method != null && method.parameters.size == 1 && method.type.isVoidType && method.body.isPresent) bindFirstPerson(unit, method, parameter)
                continue
            }
            val player = name in PLAYER
            if (!player && name !in LIVING) continue
            require(method != null && method.parameters.size == 1 && method.type.isVoidType && method.body.isPresent) {
                "A 1.21.1 ${name.substringAfterLast('.')} outside a void one-parameter listener method has no 26.1.2 transport: ${parameter.parentNode.orElse(parameter)}"
            }
            require(name.substringAfterLast('.') in setOf("Pre", "Post")) {
                "A listener of the abstract 1.21.1 ${name.substringAfterLast('.')} has no 26.1.2 transport: ${method.declarationAsString}"
            }
            instanceTests += bindListener(unit, method, parameter, player)
        }
        // A first-person event's buffers are transported only in a listener body; 26.1.2 hands a submit collector instead.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getMultiBufferSource" || call.arguments.isNotEmpty() || call in firstPersonBuffers) continue
            val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
            require(owner !in FIRST_PERSON) {
                "The 1.21.1 ${owner!!.substringAfterLast('.')}#getMultiBufferSource has a 26.1.2 transport only in a one-parameter listener body " +
                    "(26.1.2 hands a submit collector): $call"
            }
        }
        // Inline RenderLivingEvent.Pre / Post posted directly inside a LivingEntityRenderer#render override: 26.1.2 posts
        // them from LivingEntityRenderer#submit for the extracted render state, so remove the 1.21.1 manual bus post.
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isPresent || creation.arguments.size != 6) continue
            val createdFqn = qualified(creation.type) ?: continue
            if (createdFqn != "${EVENTS}RenderLivingEvent.Pre" && createdFqn != "${EVENTS}RenderLivingEvent.Post") continue
            val isPre = createdFqn.endsWith(".Pre")
            val ownerClass = creation.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val ownerMethod = creation.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            if (ownerMethod.isStatic || ownerMethod.nameAsString != "render" || ownerMethod.parameters.size != 6) continue
            val isLivingRenderer = runCatching {
                ownerClass.resolve().allAncestors.any { it.qualifiedName == "net.minecraft.client.renderer.entity.LivingEntityRenderer" }
            }.getOrDefault(false)
            if (!isLivingRenderer) continue
            val postCall = (creation.parentNode.orElse(null) as? MethodCallExpr)
                ?.takeIf { it.nameAsString == "post" && it.arguments.singleOrNull() === creation } ?: continue
            val postOwner = runCatching { postCall.resolve().declaringType().qualifiedName }.getOrNull()
                ?: if (postCall.scope.map { it.toString().endsWith("EVENT_BUS") }.orElse(false)) "net.neoforged.bus.api.IEventBus" else null
            if (postOwner != "net.neoforged.bus.api.IEventBus") continue
            if (isPre) {
                val isCanceled = (postCall.parentNode.orElse(null) as? MethodCallExpr)
                    ?.takeIf { it.scope.orElse(null) === postCall && it.nameAsString == "isCanceled" && it.arguments.isEmpty() } ?: continue
                val ifStmt = (isCanceled.parentNode.orElse(null) as? IfStmt)
                    ?.takeIf { it.condition === isCanceled && it.elseStmt.isEmpty } ?: continue
                creation.findAll(ClassOrInterfaceType::class.java).forEach { instanceTests += it }
                claimedNodes += creation
                claimedNodes += postCall
                claimedNodes += isCanceled
                actions.getOrPut(unit) { mutableListOf() } += {
                    ifStmt.remove()
                    unit.imports.filter { !it.isAsterisk && it.nameAsString in setOf("${EVENTS}RenderLivingEvent", "${EVENTS}RenderLivingEvent.Pre", "net.neoforged.neoforge.common.NeoForge") }
                        .filter { imp ->
                            val simple = imp.name.identifier
                            unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == simple && !it.scope.isPresent } &&
                                unit.findAll(NameExpr::class.java).none { it.nameAsString == simple } &&
                                unit.findAll(FieldAccessExpr::class.java).none { it.scope.toString() == simple }
                        }.toList().forEach { it.remove() }
                }
            } else {
                val stmt = (postCall.parentNode.orElse(null) as? ExpressionStmt)
                    ?.takeIf { it.expression === postCall } ?: continue
                creation.findAll(ClassOrInterfaceType::class.java).forEach { instanceTests += it }
                claimedNodes += creation
                claimedNodes += postCall
                actions.getOrPut(unit) { mutableListOf() } += {
                    stmt.remove()
                    unit.imports.filter { !it.isAsterisk && it.nameAsString in setOf("${EVENTS}RenderLivingEvent", "${EVENTS}RenderLivingEvent.Post", "net.neoforged.neoforge.common.NeoForge") }
                        .filter { imp ->
                            val simple = imp.name.identifier
                            unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == simple && !it.scope.isPresent } &&
                                unit.findAll(NameExpr::class.java).none { it.nameAsString == simple } &&
                                unit.findAll(FieldAccessExpr::class.java).none { it.scope.toString() == simple }
                        }.toList().forEach { it.remove() }
                }
            }
        }
        // Wrapper registration class literals paired with a discovered wrapper's constructor reference (e.g. registerWrapper(..., RenderLivingEvent.Post.class, Wrapper.Post::new, ...)).
        if (wrapperEventTypes.isNotEmpty()) {
            for (classExpr in unit.findAll(ClassExpr::class.java)) {
                val type = classExpr.type as? ClassOrInterfaceType ?: continue
                val eventFqn = qualified(type) ?: continue
                if (eventFqn !in LIVING && eventFqn !in PLAYER) continue
                val parentCall = classExpr.parentNode.orElse(null) as? MethodCallExpr ?: continue
                val hasMatchingWrapper = parentCall.arguments.any { arg ->
                    when (arg) {
                        is MethodReferenceExpr -> arg.identifier == "new" &&
                            (arg.scope as? TypeExpr)?.type?.let(::qualified)?.let { wrapperEventTypes[it] == eventFqn } == true
                        is LambdaExpr -> arg.findAll(ObjectCreationExpr::class.java).any { creation ->
                            qualified(creation.type)?.let { wrapperEventTypes[it] == eventFqn } == true
                        }
                        else -> false
                    }
                }
                if (hasMatchingWrapper) {
                    type.findAll(ClassOrInterfaceType::class.java).forEach { instanceTests += it }
                    instanceTests += type
                }
            }
        }
        // Any other reference to the 1.21.1 event types (a field, a local, a lambda parameter, a cast) has no transport.
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (type.nameAsString !in setOf("Pre", "Post", "RenderLivingEvent", "RenderPlayerEvent")) continue
            if (type in instanceTests || type in wrapperOwnedTypes) continue
            val name = qualified(type) ?: continue
            if (name !in LIVING && name !in PLAYER) continue
            if (type.parentNode.orElse(null) is ClassOrInterfaceType) continue
            val owner = type.parentNode.orElse(null)
            require(owner is Parameter && owner.parentNode.orElse(null) is MethodDeclaration) {
                "A 1.21.1 ${name.substringAfterLast('.')} type use outside a listener parameter has no 26.1.2 transport: ${owner ?: type}"
            }
        }
    }

    /**
     * Buffers read from a listener's event stay in its body: the read is the receiver or an argument of a call, or the initializer
     * of a local whose every use is; nothing in between is a lambda or class body.
     */
    private fun requireBodyBound(call: MethodCallExpr, method: MethodDeclaration) {
        fun direct(node: Expression): Boolean {
            val parent = node.parentNode.orElse(null)
            return parent is MethodCallExpr && (parent.scope.orElse(null) === node || parent.arguments.any { it === node }) && !deferred(node, method)
        }
        val declarator = call.parentNode.orElse(null) as? VariableDeclarator
        val local = declarator?.takeIf { it.initializer.orElse(null) === call && it.parentNode.orElse(null) is VariableDeclarationExpr }
        val bound = if (local == null) direct(call) else !deferred(call, method) && method.findAll(NameExpr::class.java)
            .filter { it.nameAsString == local.nameAsString && declarationOf(it) === local }.all { direct(it) }
        require(bound) {
            "The 1.21.1 render event buffers of ${method.nameAsString} may escape the listener body they are submitted at the end of " +
                "(only a direct call receiver or argument, or a local used so, stays in it): ${call.parentNode.orElse(call)}"
        }
    }

    /** Wraps [method]'s body in `try (Type body = open) { ... }`, so what it drew is submitted when it ends (return statements included). */
    private fun wrapBody(method: MethodDeclaration, resource: String) {
        val body = method.body.get()
        val statements = body.statements.toList()
        val wrap = com.github.javaparser.ast.stmt.TryStmt()
        wrap.setResources(com.github.javaparser.ast.NodeList<Expression>(StaticJavaParser.parseVariableDeclarationExpr(resource)))
        val inner = com.github.javaparser.ast.stmt.BlockStmt()
        wrap.setTryBlock(inner)
        body.statements.clear()
        statements.forEach { inner.addStatement(it) }
        body.addStatement(wrap)
    }

    private fun requireSingleDeclaration(method: MethodDeclaration, event: String) {
        val declarations = method.findAll(Node::class.java).count { node ->
            node is Parameter && node.nameAsString == event || node is VariableDeclarator && node.nameAsString == event ||
                node is TypePatternExpr && node.nameAsString == event
        }
        require(declarations == 1) { "Cannot prove which declaration `$event` names in ${method.declarationAsString}" }
        require(method.findAll(Node::class.java).none { it is VariableDeclarator && it.nameAsString == BODY }) {
            "The listener ${method.nameAsString} already declares $BODY"
        }
    }

    /** A RenderArmEvent / RenderHandEvent listener: its buffer reads become legacy buffers of the event's collector. */
    private fun bindFirstPerson(unit: CompilationUnit, method: MethodDeclaration, parameter: Parameter) {
        val event = parameter.nameAsString
        val reads = method.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == "getMultiBufferSource" && call.arguments.isEmpty() &&
                (call.scope.orElse(null) as? NameExpr)?.let { it.nameAsString == event && declarationOf(it) === parameter } == true
        }
        if (reads.isEmpty()) return
        requireSingleDeclaration(method, event)
        reads.forEach { requireBodyBound(it, method) }
        firstPersonBuffers += reads
        if (method in nativeFirstPerson) return
        val line = method.begin.map { it.line }.orElse(0)
        actions.getOrPut(unit) { mutableListOf() } += {
            reads.forEach { it.replace(StaticJavaParser.parseExpression<Expression>("$BODY.buffers()")) }
            wrapBody(method, "${pkg()}.LegacyRenderEvents.FirstPerson $BODY = ${pkg()}.LegacyRenderEvents.open($event)")
        }
        used = true
        notes += unit to ":$line: `${method.nameAsString}` reads the buffers of the 1.21.1 ${(parameter.type as ClassOrInterfaceType).nameAsString}: " +
            "26.1.2 posts it at the same point of the first-person hand render with a submit collector; the body draws into legacy " +
            "buffers of that collector, submitted when it ends"
    }

    /**
     * Method type parameters of a living listener used only in the 1.21.1 event's type arguments (and each other's bounds): the
     * 26.1.2 event takes three wildcards, and the parameters go with them.
     */
    private fun eventTypeParameters(method: MethodDeclaration, parameter: Parameter): List<TypeParameter> {
        val candidates = method.typeParameters.toMutableList()
        fun usesOutside(candidate: TypeParameter): Boolean = method.findAll(ClassOrInterfaceType::class.java).any { use ->
            use.nameAsString == candidate.nameAsString && !use.scope.isPresent &&
                generateSequence<Node>(use) { it.parentNode.orElse(null) }.none { node -> node === parameter.type || candidates.any { it === node } }
        }
        var changed = true
        while (changed) {
            changed = candidates.removeIf { usesOutside(it) }
        }
        // A type parameter used elsewhere stays: the event no longer names it, and its other uses keep their (family-renamed)
        // bounds; getEntity() is the generated helper's inferred type, cast to the parameter's erasure as 1.21.1 cast the event's.
        return candidates
    }

    private fun bindListener(unit: CompilationUnit, method: MethodDeclaration, parameter: Parameter, player: Boolean): List<ClassOrInterfaceType> {
        val event = parameter.nameAsString
        requireSingleDeclaration(method, event)
        val entityCalls = mutableListOf<MethodCallExpr>()
        val lightCalls = mutableListOf<MethodCallExpr>()
        val bufferCalls = mutableListOf<MethodCallExpr>()
        val postFromPreCreations = java.util.Collections.newSetFromMap(IdentityHashMap<ObjectCreationExpr, Boolean>())
        val postFromPreInnerCalls = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
        var hasVisibilityReads = false
        val instanceTests = mutableListOf<ClassOrInterfaceType>()
        val eventClass = runCatching { parameter.type.resolve().asReferenceType() }.getOrNull()
        val isPre = (parameter.type as ClassOrInterfaceType).nameAsString == "Pre" && !player
        if (isPre) {
            for (creation in method.findAll(ObjectCreationExpr::class.java)) {
                if (creation.anonymousClassBody.isPresent || creation.arguments.size != 6) continue
                if (qualified(creation.type) != "${EVENTS}RenderLivingEvent.Post") continue
                val expected = listOf("getEntity", "getRenderer", "getPartialTick", "getPoseStack", "getMultiBufferSource", "getPackedLight")
                val matches = creation.arguments.zip(expected).all { (arg, name) ->
                    arg is MethodCallExpr && arg.nameAsString == name && arg.arguments.isEmpty() &&
                        (arg.scope.orElse(null) as? NameExpr)?.let { it.nameAsString == event && declarationOf(it) === parameter } == true
                }
                if (!matches) continue
                postFromPreCreations += creation
                creation.arguments.filterIsInstance<MethodCallExpr>().forEach { postFromPreInnerCalls += it }
                creation.type.findAll(ClassOrInterfaceType::class.java).forEach { instanceTests += it }
                instanceTests += creation.type
                claimedNodes += creation
            }
        }
        for (use in method.findAll(NameExpr::class.java).filter { it.nameAsString == event }) {
            // `event instanceof` its own class or a superclass, without a pattern: always true for the posted (non-null) event, and
            // the same test of the 26.1.2 raw event class.
            val test = use.parentNode.orElse(null) as? InstanceOfExpr
            if (test != null && test.expression === use && !test.pattern.isPresent && test.type is ClassOrInterfaceType) {
                val tested = qualified(test.type)
                val supertypes = eventClass?.let { runCatching { it.allAncestors.map { ancestor -> ancestor.qualifiedName } + it.qualifiedName }.getOrNull() }
                require(tested != null && supertypes != null && tested in supertypes) {
                    "The 1.21.1 render event of ${method.nameAsString} is tested against a type other than its own class: $test"
                }
                instanceTests += test.type as ClassOrInterfaceType
                continue
            }
            val call = use.parentNode.orElse(null) as? MethodCallExpr
            require(call != null && call.scope.orElse(null) === use) {
                "The 1.21.1 render event of ${method.nameAsString} is used other than as the receiver of its members: ${use.parentNode.orElse(use)}"
            }
            if (call in postFromPreInnerCalls) continue
            when {
                call.nameAsString == "getEntity" && call.arguments.isEmpty() -> entityCalls += call
                call.nameAsString == "getPackedLight" && call.arguments.isEmpty() -> lightCalls += call
                call.nameAsString == "getMultiBufferSource" && call.arguments.isEmpty() -> {
                    requireBodyBound(call, method)
                    bufferCalls += call
                }
                call.nameAsString == "getRenderer" && call.arguments.isEmpty() -> {
                    if (bindShadowHelperRendererRead(unit, method, call)) continue
                    if (bindModelSwapRead(unit, method, call, isPre)) continue
                    require(bindVisibilityModelRead(unit, method, call, isPre, event)) {
                        "The 1.21.1 render event member ${call.nameAsString} of ${method.nameAsString} has no 26.1.2 transport: ${REFUSED.getValue("getRenderer")}: $call"
                    }
                    hasVisibilityReads = true
                }
                call.nameAsString in KEPT -> Unit
                call.nameAsString in REFUSED -> throw IllegalArgumentException("The 1.21.1 render event member ${call.nameAsString} of " +
                    "${method.nameAsString} has no 26.1.2 transport: ${REFUSED.getValue(call.nameAsString)}: $call")
                else -> throw IllegalArgumentException("The 1.21.1 render event member ${call.nameAsString} of ${method.nameAsString} has no 26.1.2 transport: $call")
            }
        }
        val type = parameter.type as ClassOrInterfaceType
        val dropped = if (player) emptyList() else eventTypeParameters(method, parameter)
        val line = method.begin.map { it.line }.orElse(0)
        actions.getOrPut(unit) { mutableListOf() } += {
            for (creation in postFromPreCreations) {
                creation.replace(StaticJavaParser.parseExpression<Expression>("${pkg()}.LegacyRenderEvents.postFromPre($event)"))
            }
            for (call in entityCalls) {
                call.replace(StaticJavaParser.parseExpression<Expression>("${pkg()}.LegacyRenderEvents.entity($event)"))
            }
            for (call in lightCalls) {
                call.replace(StaticJavaParser.parseExpression<Expression>("${pkg()}.LegacyRenderEvents.light($event)"))
            }
            for (call in bufferCalls) {
                call.replace(StaticJavaParser.parseExpression<Expression>("$BODY.buffers()"))
            }
            if (!player) {
                // 26.1.2 RenderLivingEvent<T, S, M>: the listener reads none of the arguments (getEntity is answered by the generated helper).
                parameter.setType(StaticJavaParser.parseClassOrInterfaceType(type.nameWithScope + "<?, ?, ?>"))
                dropped.forEach { method.typeParameters.remove(it) }
            }
            // The body draws into legacy buffers of the event's collector, submitted when it ends (return statements included).
            if (bufferCalls.isNotEmpty()) wrapBody(method, "${pkg()}.LegacyRenderEvents.Body $BODY = ${pkg()}.LegacyRenderEvents.open($event)")
            method.body.get().statements.addFirst(StaticJavaParser.parseStatement("if (!${pkg()}.LegacyRenderEvents.legacy($event)) return;"))
        }
        used = true
        if (bufferCalls.isNotEmpty()) {
            submissionBodies += method
            livingSubmissions = true
            if (player) playerSubmissions = true
        }
        notes += unit to ":$line: `${method.nameAsString}` listens to the 1.21.1 ${type.nameWithScope}: 26.1.2 posts it at the same point " +
            "with a render state; the body runs for the entities 1.21.1 posted it for (${if (player) "players only: a mannequin's avatar " +
            "renderer posts it too" else "not for the 26.1.2-only vanilla types"}) and getEntity() is the entity the state was extracted from" +
            (if (lightCalls.isNotEmpty()) "; getPackedLight() is the state's light" else "") +
            (if (bufferCalls.isNotEmpty()) "; getMultiBufferSource() is legacy buffers of the event's collector, submitted when the body ends, " +
                "with a legacy submission of the entity and the camera state of the posting submit" else "") +
            (if (hasVisibilityReads) "; getRenderer().getModel() for head/hat visibility uses LegacyRenderEvents.modelForVisibility and LegacyModelVisibility" else "") +
            (if (dropped.isNotEmpty()) "; its type parameters ${dropped.joinToString { "`${it.nameAsString}`" }} served only the 1.21.1 event's " +
                "type arguments and go with them" else "")
        return instanceTests
    }

    private fun bindShadowHelperRendererRead(unit: CompilationUnit, method: MethodDeclaration, call: MethodCallExpr): Boolean {
        val declarator = call.parentNode.orElse(null) as? VariableDeclarator ?: return false
        if (declarator.initializer.orElse(null) !== call) return false
        val declExpr = declarator.parentNode.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: return false
        if (declExpr.variables.size != 1) return false
        val name = declarator.nameAsString
        val declarations = method.findAll(Node::class.java).count { node ->
            (node is Parameter && node.nameAsString == name) || (node is VariableDeclarator && node.nameAsString == name) ||
                (node is TypePatternExpr && node.nameAsString == name)
        }
        if (declarations != 1) return false
        val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == name && it.parentNode.orElse(null) !== declarator }
        if (uses.isEmpty() || !uses.all { use ->
                val parent = use.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
                isShadowHelperCall(parent, use)
            }) return false
        val oldType = declarator.type as? ClassOrInterfaceType ?: return false
        claimedNodes += oldType
        claimedNodes += oldType.findAll(Node::class.java)
        claimedNodes += call
        val oldSimple = oldType.nameAsString
        actions.getOrPut(unit) { mutableListOf() } += {
            declarator.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.entity.EntityRenderer<?, ?>"))
            if (oldSimple != "EntityRenderer") {
                for (imported in unit.imports.filter { !it.isAsterisk && it.name.identifier == oldSimple }.toList()) {
                    if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == oldSimple && !it.scope.isPresent } &&
                        unit.findAll(NameExpr::class.java).none { it.nameAsString == oldSimple } &&
                        unit.findAll(MethodReferenceExpr::class.java).none { it.scope.toString() == oldSimple }) {
                        imported.remove()
                    }
                }
            }
        }
        return true
    }

    /**
     * Proves `event.getRenderer().getModel()` on a RenderLivingEvent.Pre is used solely as the operand of an
     * `instanceof HeadedModel h` or `instanceof HumanoidModel<?> h` pattern whose variable only assigns `head`/`hat` `.visible`.
     */
    private fun bindVisibilityModelRead(unit: CompilationUnit, method: MethodDeclaration, rendererCall: MethodCallExpr,
                                        isPre: Boolean, event: String): Boolean {
        if (!isPre || deferred(rendererCall, method)) return false
        val modelCall = (rendererCall.parentNode.orElse(null) as? MethodCallExpr)
            ?.takeIf { it.scope.orElse(null) === rendererCall && it.nameAsString == "getModel" && it.arguments.isEmpty() } ?: return false
        val test = (modelCall.parentNode.orElse(null) as? InstanceOfExpr)
            ?.takeIf { it.expression === modelCall && it.pattern.isPresent } ?: return false
        val patternVar = test.pattern.get() as? TypePatternExpr ?: return false
        val testedType = qualified(test.type)
            ?: (test.type as? ClassOrInterfaceType)?.nameAsString?.let { simple ->
                if (simple == "HeadedModel") "net.minecraft.client.model.HeadedModel"
                else if (simple == "HumanoidModel") "net.minecraft.client.model.HumanoidModel"
                else null
            } ?: return false
        if (testedType !in setOf("net.minecraft.client.model.HeadedModel", "net.minecraft.client.model.HumanoidModel")) return false
        val isHumanoid = testedType == "net.minecraft.client.model.HumanoidModel"
        val varName = patternVar.nameAsString
        val sameNamedDeclarations = method.findAll(Node::class.java).count { node ->
            node is Parameter && node.nameAsString == varName ||
                node is VariableDeclarator && node.nameAsString == varName ||
                node is TypePatternExpr && node.nameAsString == varName
        }
        val uses = method.findAll(NameExpr::class.java).filter { nameExpr ->
            nameExpr.nameAsString == varName && run {
                val decl = declarationOf(nameExpr)
                decl === patternVar || (decl == null && sameNamedDeclarations == 1)
            }
        }
        if (uses.any { deferred(it, method) }) return false
        val validUses = uses.all { use ->
            val parent = use.parentNode.orElse(null)
            val visibleAccess = when {
                parent is MethodCallExpr && parent.scope.orElse(null) === use && parent.nameAsString == "getHead" && parent.arguments.isEmpty() ->
                    parent.parentNode.orElse(null) as? FieldAccessExpr
                isHumanoid && parent is FieldAccessExpr && parent.scope === use && parent.nameAsString in setOf("head", "hat") ->
                    parent.parentNode.orElse(null) as? FieldAccessExpr
                else -> null
            } ?: return@all false
            if (visibleAccess.nameAsString != "visible") return@all false
            val assign = visibleAccess.parentNode.orElse(null) as? AssignExpr ?: return@all false
            assign.target === visibleAccess && assign.operator == AssignExpr.Operator.ASSIGN &&
                assign.parentNode.orElse(null) is com.github.javaparser.ast.stmt.ExpressionStmt
        }
        if (!validUses) return false
        claimedNodes += rendererCall
        claimedNodes += modelCall
        visibilityPatterns += test
        operandRewrites[test] = "${pkg()}.LegacyRenderEvents.modelForVisibility($event)"
        visibilityMixins = true
        visibilityUnitSet += unit
        return true
    }

    /**
     * Proves `event.getRenderer() instanceof LivingEntityRenderer r` in a `RenderLivingEvent.Pre` listener
     * whose pattern variable `r` only tests `r.model instanceof ...` and assigns `r.model = new LegacyModel(...)`:
     * keeps the pattern on native 26.1.2 `LivingEntityRenderer<?, ?, ?>` and routes model reads/writes through
     * `LegacyRenderEvents.swappedModel` / `LegacyRenderEvents.swapModel`.
     */
    private fun bindModelSwapRead(unit: CompilationUnit, method: MethodDeclaration, rendererCall: MethodCallExpr, isPre: Boolean): Boolean {
        if (!isPre || deferred(rendererCall, method)) return false
        val test = (rendererCall.parentNode.orElse(null) as? InstanceOfExpr)
            ?.takeIf { it.expression === rendererCall && it.pattern.isPresent } ?: return false
        val patternVar = test.pattern.get() as? TypePatternExpr ?: return false
        val testedType = qualified(test.type)
            ?: (test.type as? ClassOrInterfaceType)?.nameAsString?.takeIf { it == "LivingEntityRenderer" }
                ?.let { "net.minecraft.client.renderer.entity.LivingEntityRenderer" }
            ?: return false
        if (testedType != "net.minecraft.client.renderer.entity.LivingEntityRenderer") return false
        val varName = patternVar.nameAsString
        val sameNamedDeclarations = method.findAll(Node::class.java).count { node ->
            node is Parameter && node.nameAsString == varName ||
                node is VariableDeclarator && node.nameAsString == varName ||
                node is TypePatternExpr && node.nameAsString == varName
        }
        val uses = method.findAll(NameExpr::class.java).filter { nameExpr ->
            nameExpr.nameAsString == varName && run {
                val decl = declarationOf(nameExpr)
                decl === patternVar || (decl == null && sameNamedDeclarations == 1)
            }
        }
        if (uses.isEmpty() || uses.any { deferred(it, method) }) return false
        val modelReads = mutableListOf<FieldAccessExpr>()
        val modelWrites = mutableListOf<AssignExpr>()
        val valid = uses.all { use ->
            val fa = use.parentNode.orElse(null) as? FieldAccessExpr ?: return@all false
            if (fa.scope !== use || fa.nameAsString != "model") return@all false
            when (val host = fa.parentNode.orElse(null)) {
                is InstanceOfExpr -> {
                    if (host.expression !== fa) return@all false
                    modelReads += fa
                    true
                }
                is AssignExpr -> {
                    if (host.target !== fa || host.operator != AssignExpr.Operator.ASSIGN || host.parentNode.orElse(null) !is ExpressionStmt) {
                        return@all false
                    }
                    modelWrites += host
                    true
                }
                else -> false
            }
        }
        if (!valid) return false
        claimedNodes += rendererCall
        claimedNodes += test
        claimedNodes += test.type
        modelSwapPatterns += test
        livingSubmissions = true
        actions.getOrPut(unit) { mutableListOf() } += {
            for (fa in modelReads) {
                fa.replace(StaticJavaParser.parseExpression<Expression>("${pkg()}.LegacyRenderEvents.swappedModel($varName)"))
            }
            for (assign in modelWrites) {
                val rhs = assign.value.clone()
                assign.replace(MethodCallExpr(StaticJavaParser.parseExpression("${pkg()}.LegacyRenderEvents"), "swapModel")
                    .addArgument(NameExpr(varName))
                    .addArgument(rhs))
            }
            val java21 = com.github.javaparser.JavaParser(
                com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
            )
            val parsed = java21.parseExpression<InstanceOfExpr>(
                "x instanceof net.minecraft.client.renderer.entity.LivingEntityRenderer<?, ?, ?> $varName"
            ).result.orElseThrow()
            parsed.setExpression(test.expression.clone())
            test.replace(parsed)
        }
        return true
    }
}

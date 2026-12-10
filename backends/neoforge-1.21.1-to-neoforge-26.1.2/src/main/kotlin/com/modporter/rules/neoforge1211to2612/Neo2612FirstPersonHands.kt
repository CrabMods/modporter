package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.util.IdentityHashMap

/**
 * Project mixins on the 1.21.1 first-person hand path of PlayerRenderer, retargeted to the same path of 26.1.2
 * AvatarRenderer with their own logic.
 *
 * 1.21.1 PlayerRenderer#renderRightHand/renderLeftHand(PoseStack, MultiBufferSource, int, AbstractClientPlayer) ran
 * ClientHooks.renderSpecificFirstPersonArm and, unless it was cancelled, the private renderHand(PoseStack, MultiBufferSource,
 * int, AbstractClientPlayer, ModelPart arm, ModelPart sleeve), which posed and drew the arm and sleeve. 26.1.2
 * AvatarRenderer#renderRightHand/renderLeftHand(PoseStack, SubmitNodeCollector, int, Identifier, boolean, AbstractClientPlayer)
 * (AvatarRenderer.java:257/:270; the deprecated 5-argument forms delegate to them, :253/:266) run the same hook and, unless it
 * was cancelled, the private renderHand(PoseStack, SubmitNodeCollector, int, Identifier, ModelPart arm, boolean sleeve)
 * (:275, called only from them), which poses and submits the arm and sleeve. So:
 *
 * 1. An `@Inject` at HEAD of renderRightHand/renderLeftHand whose MultiBufferSource parameter is unused takes the 26.1.2
 *    descriptor of the 6-argument method (explicitly: a name-only target would also match the delegating 5-argument form).
 * 2. A `@WrapMethod` of renderHand takes the 26.1.2 descriptor. Its 1.21.1 player argument (the player renderRightHand/
 *    renderLeftHand passed) is the one the generated LegacyFirstPersonHands mixin records at their head, its buffers are
 *    legacy buffers of the hand's collector submitted when renderRightHand/renderLeftHand returns, `original.call` with the
 *    handler's own arguments calls the 26.1.2 renderHand with its own, and `getModel()` on this renderer is the 1.21.1
 *    player model view, which takes the 26.1.2 model's pose when the 26.1.2 renderHand returns. The model value may reach
 *    project code only as a value whose mirrored parts and mirrored mixin-accessor members are read (proven through every
 *    project method it is passed to).
 * 3. An unused `@Shadow` of the 1.21.1 renderer is removed; unique fields stay. Any other member, injector shape or use of a
 *    1.21.1 rendering API in such a mixin fails closed.
 */
internal class Neo2612FirstPersonHands(units: List<CompilationUnit>, private val types: TypeSolver, private val pkg: () -> String,
                                       private val playerModelAccessor: (String) -> Boolean) {
    companion object {
        const val NOTES = "First-person hand mixins"
        const val PLAYER_RENDERER = "net.minecraft.client.renderer.entity.player.PlayerRenderer"
        const val AVATAR_RENDERER = "net.minecraft.client.renderer.entity.player.AvatarRenderer"
        private const val MIXIN = "org.spongepowered.asm.mixin.Mixin"
        private const val INJECT = "org.spongepowered.asm.mixin.injection.Inject"
        private const val SHADOW = "org.spongepowered.asm.mixin.Shadow"
        private const val UNIQUE = "org.spongepowered.asm.mixin.Unique"
        private const val WRAP_METHOD = "com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod"
        private const val OPERATION = "com.llamalad7.mixinextras.injector.wrapoperation.Operation"
        private const val CALLBACK_INFO = "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"
        private const val POSE_STACK = "com.mojang.blaze3d.vertex.PoseStack"
        private const val BUFFERS = "net.minecraft.client.renderer.MultiBufferSource"
        private const val PLAYER = "net.minecraft.client.player.AbstractClientPlayer"
        private const val MODEL_PART = "net.minecraft.client.model.geom.ModelPart"
        private const val PLAYER_MODEL = "net.minecraft.client.model.PlayerModel"
        private val MODEL_TYPES = setOf(PLAYER_MODEL, "net.minecraft.client.model.HumanoidModel", "net.minecraft.client.model.EntityModel")
        private const val HAND_1211 = "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;)V"
        private const val HAND_2612 = "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;ZLnet/minecraft/client/player/AbstractClientPlayer;)V"
        private const val RENDER_HAND_1211 = "renderHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;Lnet/minecraft/client/model/geom/ModelPart;Lnet/minecraft/client/model/geom/ModelPart;)V"
        private const val RENDER_HAND_2612 = "renderHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Lnet/minecraft/client/model/geom/ModelPart;Z)V"
        /** The parts of the 1.21.1 player model the view takes from the 26.1.2 model (LegacyVanillaLayers#viewFirstPerson). */
        private val PARTS = setOf("head", "hat", "body", "rightArm", "leftArm", "rightLeg", "leftLeg", "leftSleeve", "rightSleeve", "leftPants",
            "rightPants", "jacket")
        private const val COLLECTOR = "modporter\$collector"
        private const val SKIN = "modporter\$skinTexture"
        private const val SLEEVE = "modporter\$hasSleeve"
        const val EVIDENCE = "1.21.1 PlayerRenderer.java renderRightHand/renderLeftHand -> renderHand(PoseStack, MultiBufferSource, int, " +
            "AbstractClientPlayer, ModelPart, ModelPart); 26.1.2 AvatarRenderer.java:257/:270 renderRightHand/renderLeftHand(PoseStack, " +
            "SubmitNodeCollector, int, Identifier, boolean, AbstractClientPlayer) -> :275 renderHand(PoseStack, SubmitNodeCollector, int, " +
            "Identifier, ModelPart, boolean) (sha256 2cb94bed47c1d4ee83e4213e0adebab20eb0b61de031f91317f7183eaf66f7ee)"
    }

    val failures = IdentityHashMap<CompilationUnit, String>()
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val notes = mutableListOf<Pair<CompilationUnit, String>>()
    /** Units holding a retargeted mixin (their Curios client calls bind as in any other unit). */
    private val retargeted = java.util.Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>())
    /** Model-view pattern identities validated by this family; later read validation may still reject their unit. */
    private val retargetedPatterns = java.util.Collections.newSetFromMap(IdentityHashMap<InstanceOfExpr, Boolean>())
    private val projectUnits = units
    /** Set when a retargeted mixin exists: the generated LegacyFirstPersonHands mixin and LegacyVanillaLayers are needed. */
    var used = false
        private set

    init {
        for (unit in units) {
            if (!Neo2612EntityRendering.isMixinUnit(unit)) continue
            try {
                bind(unit)
            } catch (failure: RuntimeException) {
                failures[unit] = failure.message ?: failure.toString()
            }
        }
    }

    fun retargets(unit: CompilationUnit): Boolean = unit in retargeted

    /** A pattern whose model-view identity is owned here, so the type delta may retarget its duplicated types. */
    fun retargetsPattern(test: InstanceOfExpr): Boolean = test in retargetedPatterns

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return actions[unit].orEmpty()
    }

    fun notes(fileOf: (CompilationUnit) -> String): List<ReportNote> =
        notes.filter { (unit, _) -> unit !in failures }.map { (unit, text) -> ReportNote(NOTES, fileOf(unit) + text) }

    private fun qualified(annotation: AnnotationExpr): String? = runCatching { annotation.resolve().qualifiedName }.getOrNull()

    private fun qualified(type: com.github.javaparser.ast.type.Type): String? =
        runCatching { type.resolve().let { if (it.isReferenceType) it.asReferenceType().qualifiedName else it.describe() } }.getOrNull()

    private fun member(annotation: AnnotationExpr, name: String): Expression? = when (annotation) {
        is SingleMemberAnnotationExpr -> if (name == "value") annotation.memberValue else null
        is NormalAnnotationExpr -> annotation.pairs.firstOrNull { it.nameAsString == name }?.value
        else -> null
    }

    private fun values(expression: Expression?): List<Expression> = when (expression) {
        null -> emptyList()
        is ArrayInitializerExpr -> expression.values.toList()
        else -> listOf(expression)
    }

    private fun bind(unit: CompilationUnit) {
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixin = type.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" && qualified(it) == MIXIN } ?: continue
            val targets = values(member(mixin, "value")).filterIsInstance<ClassExpr>()
            if (targets.none { qualified(it.type) == PLAYER_RENDERER }) continue
            val handMembers = type.methods.filter { method -> method.annotations.any { annotation ->
                (values(member(annotation, "method")) + values(member(annotation, "value"))).filterIsInstance<StringLiteralExpr>()
                    .any { it.asString().substringBefore('(') in setOf("renderRightHand", "renderLeftHand", "renderHand") }
            } }
            if (handMembers.isEmpty()) continue
            require(targets.size == 1 && values(member(mixin, "targets")).isEmpty()) {
                "A first-person hand mixin of the 1.21.1 PlayerRenderer must target that class alone: $mixin"
            }
            bindMixin(unit, type, mixin, targets.single())
        }
    }

    private fun bindMixin(unit: CompilationUnit, type: ClassOrInterfaceDeclaration, mixin: AnnotationExpr, target: ClassExpr) {
        val where = type.nameAsString
        val unitActions = actions.getOrPut(unit) { mutableListOf() }
        val line = { node: Node -> node.begin.map { it.line }.orElse(0) }
        for (member in type.members) {
            when (member) {
                is FieldDeclaration -> require(member.annotations.any { qualified(it) == UNIQUE }) {
                    "A field of the first-person hand mixin $where must be @Unique: $member"
                }
                is MethodDeclaration -> {
                    val annotation = member.annotations.singleOrNull()
                        ?: throw IllegalArgumentException("A method of the first-person hand mixin $where needs one mixin annotation: ${member.declarationAsString}")
                    when (qualified(annotation)) {
                        INJECT -> bindHead(member, annotation, unitActions)
                        WRAP_METHOD -> bindWrap(member, annotation, unitActions)
                        SHADOW -> {
                            require(!member.body.isPresent && type.findAll(MethodCallExpr::class.java).none { it.nameAsString == member.nameAsString } &&
                                type.findAll(MethodReferenceExpr::class.java).none { it.identifier == member.nameAsString }) {
                                "A @Shadow of the 1.21.1 PlayerRenderer used by the first-person hand mixin $where has no 26.1.2 counterpart: ${member.declarationAsString}"
                            }
                            unitActions += { member.remove() }
                            notes += unit to ":${line(member)}: `$where` declares an unused @Shadow `${member.declarationAsString}` of the 1.21.1 " +
                                "PlayerRenderer, which 26.1.2 AvatarRenderer does not declare: removed"
                        }
                        else -> throw IllegalArgumentException("The first-person hand mixin $where has no 26.1.2 transport for @${annotation.nameAsString} " +
                            member.declarationAsString)
                    }
                }
                else -> throw IllegalArgumentException("The first-person hand mixin $where has a member without a 26.1.2 transport: $member")
            }
        }
        unitActions += {
            target.replace(StaticJavaParser.parseExpression<Expression>("$AVATAR_RENDERER.class"))
            // 26.1.2 has neither name: PlayerRenderer became AvatarRenderer, and the 1.21.1 PlayerModel locals were retyped.
            val named = unit.findAll(ClassOrInterfaceType::class.java).map { it.nameAsString }.toSet()
            unit.imports.removeIf { !it.isStatic && !it.isAsterisk && (it.nameAsString == PLAYER_RENDERER && "PlayerRenderer" !in named ||
                it.nameAsString == PLAYER_MODEL && "PlayerModel" !in named) }
        }
        retargeted += unit
        used = true
        notes += unit to ":${line(type)}: `$where` mixes into the 1.21.1 PlayerRenderer first-person hand path; it is retargeted to 26.1.2 " +
            "AvatarRenderer (its handlers keep their bodies: the 6-argument renderRightHand/renderLeftHand, renderHand with the player " +
            "renderRightHand/renderLeftHand received, legacy buffers of the hand's collector and the 1.21.1 player model view posed as " +
            "26.1.2 renderHand left the model; the first-person arm pose is 26.1.2 vanilla's). Evidence: $EVIDENCE"
    }

    private fun parameterTypes(method: MethodDeclaration): List<String?> = method.parameters.map { qualified(it.type) }

    private fun targetName(annotation: AnnotationExpr): StringLiteralExpr {
        val names = values(member(annotation, "method")) + values(member(annotation, "value")).filter { member(annotation, "method") == null }
        return names.singleOrNull() as? StringLiteralExpr
            ?: throw IllegalArgumentException("A first-person hand injector needs a single method target: $annotation")
    }

    /** An `@Inject` at HEAD of renderRightHand/renderLeftHand. */
    private fun bindHead(method: MethodDeclaration, annotation: AnnotationExpr, unitActions: MutableList<() -> Unit>) {
        val target = targetName(annotation)
        val name = target.asString().substringBefore('(')
        require(name in setOf("renderRightHand", "renderLeftHand") && (target.asString() == name || target.asString() == name + HAND_1211)) {
            "A first-person hand @Inject must target renderRightHand or renderLeftHand of the 1.21.1 PlayerRenderer: $annotation"
        }
        val at = member(annotation, "at") as? AnnotationExpr
        val point = at?.let { member(it, "value") } as? StringLiteralExpr
        require(at != null && point?.asString() == "HEAD" && (at as? NormalAnnotationExpr)?.pairs.orEmpty().all { it.nameAsString == "value" } &&
            (annotation as? NormalAnnotationExpr)?.pairs.orEmpty().all { it.nameAsString in setOf("method", "at") }) {
            "A first-person hand @Inject has a proven 26.1.2 transport only at HEAD: $annotation"
        }
        require(parameterTypes(method) == listOf(POSE_STACK, BUFFERS, "int", PLAYER, CALLBACK_INFO)) {
            "A first-person hand @Inject must take the 1.21.1 renderRightHand parameters and its callback: ${method.declarationAsString}"
        }
        val buffers = method.getParameter(1)
        require(uses(method, buffers).isEmpty()) {
            "A first-person hand @Inject at HEAD uses the 1.21.1 buffers, which 26.1.2 replaced by a submit collector: ${method.declarationAsString}"
        }
        unitActions += {
            target.replace(StringLiteralExpr(name + HAND_2612))
            buffers.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.SubmitNodeCollector"))
            method.parameters.add(3, Parameter(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.resources.Identifier"), SKIN))
            method.parameters.add(4, Parameter(com.github.javaparser.ast.type.PrimitiveType.booleanType(), SLEEVE))
        }
    }

    /** The name expressions of [method] that denote [parameter]. */
    private fun uses(method: MethodDeclaration, parameter: Parameter): List<NameExpr> = usesOf(method, parameter.nameAsString)

    /**
     * The name expressions within [scope] that denote the one declaration of [name] there (a parameter, local or pattern
     * variable): Java forbids a nested local, lambda parameter or pattern to shadow it, and a second declaration of the name in
     * the scope (a field of a local or anonymous class among them) fails closed.
     */
    private fun usesOf(scope: Node, name: String): List<NameExpr> {
        val declarations = scope.findAll(Node::class.java).count { node ->
            node is VariableDeclarator && node.nameAsString == name || node is Parameter && node.nameAsString == name ||
                node is TypePatternExpr && node.nameAsString == name
        }
        require(declarations == 1) { "Cannot prove which declaration `$name` names in ${(scope as? MethodDeclaration)?.declarationAsString ?: scope}" }
        return scope.findAll(NameExpr::class.java).filter { it.nameAsString == name }
    }

    private fun declarationOf(name: NameExpr, scope: Node): Node? = scope.findAll(Node::class.java).firstOrNull { node ->
        node is VariableDeclarator && node.nameAsString == name.nameAsString || node is Parameter && node.nameAsString == name.nameAsString ||
            node is TypePatternExpr && node.nameAsString == name.nameAsString
    }

    /** A `@WrapMethod` of renderHand. */
    private fun bindWrap(method: MethodDeclaration, annotation: AnnotationExpr, unitActions: MutableList<() -> Unit>) {
        val target = targetName(annotation)
        require(target.asString() == RENDER_HAND_1211 || target.asString() == "renderHand") {
            "A first-person hand @WrapMethod must wrap the 1.21.1 PlayerRenderer renderHand: $annotation"
        }
        require((annotation as? NormalAnnotationExpr)?.pairs.orEmpty().all { it.nameAsString == "method" }) {
            "A first-person hand @WrapMethod has a proven transport only with its method target: $annotation"
        }
        require(parameterTypes(method) == listOf(POSE_STACK, BUFFERS, "int", PLAYER, MODEL_PART, MODEL_PART, OPERATION)) {
            "A first-person hand @WrapMethod must take the 1.21.1 renderHand parameters and its operation: ${method.declarationAsString}"
        }
        val body = method.body.orElseThrow { IllegalArgumentException("A first-person hand @WrapMethod needs a body: ${method.declarationAsString}") }
        val parameters = method.parameters.toList()
        parameters.forEach { usesOf(method, it.nameAsString) }
        val buffers = parameters[1]
        val player = parameters[3]
        val arm = parameters[4]
        val sleeve = parameters[5]
        val original = parameters[6]
        // `original` is called only as a statement with the handler's own arguments; arm and sleeve reach nothing else.
        val calls = mutableListOf<MethodCallExpr>()
        for (use in uses(method, original)) {
            val call = use.parentNode.orElse(null) as? MethodCallExpr
            require(call != null && call.scope.orElse(null) === use && call.nameAsString == "call" && call.parentNode.orElse(null) is ExpressionStmt &&
                call.arguments.size == 6 && call.arguments.withIndex().all { (index, argument) ->
                    argument is NameExpr && argument.nameAsString == parameters[index].nameAsString }) {
                "The first-person hand @WrapMethod uses its operation other than as original.call(its own arguments): ${use.parentNode.orElse(use)}"
            }
            calls += call
        }
        for (part in listOf(arm, sleeve)) {
            require(uses(method, part).all { use -> calls.any { call -> call.arguments.any { it === use } } }) {
                "The first-person hand @WrapMethod reads the 1.21.1 ${part.nameAsString} part, which 26.1.2 renderHand does not hand it: ${method.declarationAsString}"
            }
        }
        // getModel() of this renderer: the single initializer of a local the project reads only through mirrored members.
        val models = method.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getModel" && it.arguments.isEmpty() }
        val modelLocals = IdentityHashMap<MethodCallExpr, VariableDeclarator>()
        for (call in models) {
            require(thisRenderer(call.scope.orElse(null))) { "The first-person hand @WrapMethod calls getModel() on another value: $call" }
            val declarator = call.parentNode.orElse(null) as? VariableDeclarator
            require(declarator != null && declarator.initializer.orElse(null) === call &&
                (declarator.parentNode.orElse(null) as? VariableDeclarationExpr)?.variables?.size == 1 && qualified(declarator.type) == PLAYER_MODEL) {
                "The first-person hand @WrapMethod uses getModel() other than to initialize a 1.21.1 PlayerModel local: ${call.parentNode.orElse(call)}"
            }
            requireViewReads(method, declarator, java.util.Collections.newSetFromMap(IdentityHashMap()))
            modelLocals[call] = declarator
        }
        // Any other 1.21.1 rendering API in the handler has no transport here.
        for (expression in method.findAll(Expression::class.java)) {
            if (expression is MethodCallExpr && (calls.any { it === expression } || models.any { it === expression })) continue
            val owner = when (expression) {
                is MethodCallExpr -> runCatching { Neo2612Resolution.method(expression, types).declaringType().qualifiedName }.getOrNull()
                is ObjectCreationExpr -> qualified(expression.type)
                is FieldAccessExpr -> runCatching { Neo2612Resolution.field(expression, types).let { if (it.isField) it.asField().declaringType().qualifiedName else null } }.getOrNull()
                else -> null
            } ?: continue
            require(!(owner.startsWith("net.minecraft.client.renderer.") || owner.startsWith("net.minecraft.client.model."))) {
                "The first-person hand @WrapMethod uses the 1.21.1 rendering API $owner, which has no transport in a mixin: $expression"
            }
        }
        unitActions += {
            target.replace(StringLiteralExpr(RENDER_HAND_2612))
            for (call in calls) {
                call.arguments[1].replace(NameExpr(COLLECTOR))
                call.arguments[3].replace(NameExpr(SKIN))
                call.arguments[5].replace(NameExpr(SLEEVE))
            }
            for ((call, declarator) in modelLocals) {
                // A mixin unit keeps the 1.21.1 PlayerModel name (the delta renames it outside mixins only): the local is retyped here.
                val arguments = (declarator.type as ClassOrInterfaceType).typeArguments.map { list -> "<" + list.joinToString { it.toString() } + ">" }.orElse("")
                call.replace(StaticJavaParser.parseExpression<Expression>("${pkg()}.LegacyVanillaLayers.firstPersonModel(($AVATAR_RENDERER<$PLAYER>) (Object) this)"))
                Neo2612EntityRendering.retypeLocal(declarator, StaticJavaParser.parseClassOrInterfaceType("${pkg()}.LegacyPlayerModel$arguments"))
            }
            val bufferName = buffers.nameAsString
            val playerName = player.nameAsString
            buffers.setName(COLLECTOR)
            buffers.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.SubmitNodeCollector"))
            player.setName(SKIN)
            player.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.resources.Identifier"))
            sleeve.setName(SLEEVE)
            sleeve.setType(com.github.javaparser.ast.type.PrimitiveType.booleanType())
            body.statements.addFirst(StaticJavaParser.parseStatement("$BUFFERS $bufferName = ${pkg()}.LegacyVanillaLayers.firstPersonBuffers();"))
            body.statements.addFirst(StaticJavaParser.parseStatement("$PLAYER $playerName = ${pkg()}.LegacyVanillaLayers.firstPersonPlayer();"))
        }
    }

    /** `this`, `(PlayerRenderer) this` or `((PlayerRenderer) (Object) this)`. */
    private fun thisRenderer(expression: Expression?): Boolean {
        var current = expression
        while (true) {
            current = when (current) {
                is EnclosedExpr -> current.inner
                is CastExpr -> {
                    val name = qualified(current.type)
                    if (name != PLAYER_RENDERER && name != "java.lang.Object") return false
                    current.expression
                }
                is ThisExpr -> return true
                else -> return false
            }
        }
    }

    /**
     * Every read of the view value held by [declaration] (a local, a parameter or a pattern variable) is a mirrored part, a
     * type test, a mirrored accessor of the legacy player model, or an argument of a project method whose parameter is read
     * the same way (each implementation of an interface or abstract method).
     */
    private fun requireViewReads(scope: Node, declaration: Node, visited: MutableSet<Node>) {
        if (!visited.add(declaration)) return
        val name = when (declaration) {
            is VariableDeclarator -> declaration.nameAsString
            is Parameter -> declaration.nameAsString
            is PatternExpr -> (declaration as? TypePatternExpr)?.nameAsString ?: throw IllegalArgumentException("Unsupported pattern: $declaration")
            else -> throw IllegalArgumentException("Unsupported view holder: $declaration")
        }
        for (use in usesOf(scope, name)) {
            require(declarationOf(use, scope) === declaration) { "The view holder `$name` is not the one declaration of its name: $use" }
            val parent = use.parentNode.orElse(null)
            when {
                parent is FieldAccessExpr && parent.scope === use -> require(parent.nameAsString in PARTS && !(parent.parentNode.orElse(null) is AssignExpr &&
                    (parent.parentNode.get() as AssignExpr).target === parent)) {
                    "The 1.21.1 player model view of a first-person hand is read other than for its mirrored parts: $parent"
                }
                parent is InstanceOfExpr -> {
                    val pattern = parent.pattern.orElse(null)
                    if (pattern != null) {
                        require(pattern is TypePatternExpr && qualified(pattern.type) in MODEL_TYPES) {
                            "The 1.21.1 player model view of a first-person hand is bound to an unsupported pattern: $parent"
                        }
                        retargetedPatterns += parent
                        val enclosing = parent.findAncestor(MethodDeclaration::class.java).orElse(null) ?: parent.findAncestor(LambdaExpr::class.java).orElseThrow()
                        requireViewReads(enclosing, pattern, visited)
                    }
                }
                parent is CastExpr -> {
                    val cast = qualified(parent.type)
                    require(cast != null && playerModelAccessor(cast)) {
                        "The 1.21.1 player model view of a first-person hand is cast to ${parent.type}, which the legacy player model does not mirror: $parent"
                    }
                    val enclosed = parent.parentNode.orElse(null) as? EnclosedExpr
                    val call = enclosed?.parentNode?.orElse(null) as? MethodCallExpr
                    require(call != null && call.scope.orElse(null) === enclosed) {
                        "A mirrored accessor cast of the first-person player model view is used other than for an accessor call: $parent"
                    }
                }
                parent is MethodCallExpr && parent.arguments.any { it === use } -> {
                    val index = parent.arguments.indexOfFirst { it === use }
                    val owner = calleeOwner(parent)
                        ?: throw IllegalArgumentException("Cannot resolve the project method the first-person player model view is passed to: $parent")
                    val implementations = implementations(owner, parent.nameAsString, parent.arguments.size)
                    require(implementations.isNotEmpty()) {
                        "The first-person player model view is passed to $owner#${parent.nameAsString}, which is not a project method with a body: $parent"
                    }
                    for (implementation in implementations) requireViewReads(implementation, implementation.getParameter(index), visited)
                }
                else -> throw IllegalArgumentException("The 1.21.1 player model view of a first-person hand is used other than for its mirrored reads: " +
                    "${parent ?: use}")
            }
        }
    }

    /**
     * The declaring type of the method [call] runs: by resolution, else (a receiver JavaParser cannot type inside lambdas)
     * the declared type of the receiver's one declaration in the enclosing method (a pattern variable, local or parameter),
     * or the enclosing class for `this` and an unqualified call.
     */
    private fun calleeOwner(call: MethodCallExpr): String? {
        runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()?.let { return it }
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val declaredType = when (val scope = call.scope.orElse(null)) {
            null, is ThisExpr -> return call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.fullyQualifiedName?.orElse(null)
            is NameExpr -> when (val declaration = runCatching { usesOf(method, scope.nameAsString) }.getOrNull()?.let { declarationOf(scope, method) }) {
                is TypePatternExpr -> declaration.type
                is Parameter -> declaration.type
                is VariableDeclarator -> declaration.type
                else -> null
            }
            else -> null
        } ?: return null
        return qualified(declaredType)
    }

    /** The project methods with a body that a call of [owner]#[name] with [arity] parameters can run. */
    private fun implementations(owner: String, name: String, arity: Int): List<MethodDeclaration> {
        val types = projectUnits.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        val declared = types.firstOrNull { it.fullyQualifiedName.orElse(null) == owner } ?: return emptyList()
        val subtypes = types.filter { type -> type === declared || runCatching {
            type.resolve().allAncestors.any { it.qualifiedName == owner }
        }.getOrDefault(false) }
        return subtypes.flatMap { type -> type.methods.filter { it.nameAsString == name && it.parameters.size == arity && it.body.isPresent } }
    }
}

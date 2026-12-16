package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** The stage supplies a stack. Its pose and a native lines consumer travel
 * together to a single private helper. Change only the helper's nominal
 * matrix import, never a transform, a vertex call or a registration. */
internal object Forge1192StageMatrixFlow : Pass {
    override val name = "Forge 1.19.2 stage matrix forwarding"
    override val order = 104
    private const val ID = "forge1192-stage-matrix-forwarding"
    private const val FROM = "org.joml.Matrix4f"
    private const val TO = "com.mojang.math.Matrix4f"
    private const val EVENT = "net.minecraftforge.client.event.RenderLevelStageEvent"
    private const val SUBSCRIBE = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private const val SUBSCRIBER = "net.minecraftforge.fml.common.Mod.EventBusSubscriber"
    private const val RENDER = "net.minecraft.client.renderer"
    private const val STACK = "com.mojang.blaze3d.vertex.PoseStack"
    private val imports = setOf(FROM, EVENT, SUBSCRIBE, "com.mojang.blaze3d.vertex.VertexConsumer",
        "net.minecraft.client.Minecraft", "$RENDER.RenderType")
    private val owners = imports + setOf(TO, SUBSCRIBER, STACK, "$STACK.Pose", "$EVENT.Stage",
        "$RENDER.RenderBuffers", "$RENDER.MultiBufferSource", "$RENDER.MultiBufferSource.BufferSource")
    private val protectedNames = owners.map { it.substringAfterLast('.') }.toSet()
    override val registeredRuleIds = setOf(ID)

    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private fun process(root: Path, write: Boolean): PassResult {
        val none = PassResult(name, emptyList())
        val ordinary = Forge1192JavaSources.snapshotWithPeers(root)
        val witness = if (ordinary == null) Forge1192JavaSources.coordinateWitness(root) else null
        val graph = ordinary ?: witness?.java ?: return none
        val main = root.resolve("src/main/java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        fun parse(text: String): CompilationUnit? {
            val result = parser.parse(text)
            return if (result.isSuccessful) result.result.orElse(null) else null
        }
        val routes = linkedMapOf<Path, CompilationUnit>()
        for ((file, text) in graph) {
            if (!file.startsWith(main) || FROM !in text || "getPoseStack" !in text || "vertex" !in text) continue
            val unit = parse(text) ?: continue
            if (explicit(unit, FROM) && explicit(unit, EVENT) &&
                unit.findAll(MethodDeclaration::class.java).any { method ->
                    method.isPublic && method.isStatic &&
                        method.parameters.singleOrNull()?.type?.asString() == "RenderLevelStageEvent" &&
                        method.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getPoseStack" }
                }) routes[file] = unit
        }
        val first = routes.keys.firstOrNull() ?: return none
        fun hold(reason: String, file: Path = first) =
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, file, 1, reason)))

        Forge1192NativeOwnerCensus.conflict(root, owners)?.let { return hold(it) }
        val wild = routes.values.flatMap { unit -> unit.imports.filter { it.isAsterisk }.map { it.nameAsString } }
        val declared = mutableSetOf<String>()
        val packages = mutableSetOf<String>()
        val sideOwners = mutableSetOf<String>()
        for ((file, text) in graph) {
            if ("\\u" in text || text.any(Character::isIdentifierIgnorable)) return hold("Encoded stage source graph")
            val unit = routes[file] ?: parse(text) ?: return hold("Unparsed stage source")
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString.orEmpty()
            if (unit.types.any { !declared.add("$pkg." + it.nameAsString) }) return hold("Duplicate stage owner")
            if (pkg in wild && unit.types.any { it.nameAsString in protectedNames })
                return hold("Ambiguous stage wildcard")
            if (unit.types.isNotEmpty() && file.startsWith(main)) packages += pkg
            if (!closedDispatch(unit, sideOwners)) return hold("Open native stage dispatch")
        }

        if (sideOwners.isNotEmpty() && Forge1192NativeOwnerCensus.conflict(root, sideOwners) != null)
            return hold("Open native stage dispatch")

        val changed = linkedMapOf<Path, String>()
        val edits = mutableListOf<Change>()
        for ((file, unit) in routes) {
            val source = graph.getValue(file)
            val origin = unit.imports.singleOrNull { it.nameAsString == FROM }?.name
            if (origin == null || origin.tokenRange.orElse(null)?.toString() != FROM ||
                source.indexOf(FROM) != source.lastIndexOf(FROM) || !closedFlow(unit, packages))
                return hold("Unproved stage matrix ownership or forwarding", file)
            val after = source.replaceFirst(FROM, TO)
            if (parse(after) == null) return hold("Invalid stage matrix output", file)
            changed[file] = after
            edits += Change(file, origin.begin.get().line, "Forward the stage stack's native matrix to line vertices",
                FROM, TO, Confidence.HIGH, ID)
        }
        if (write) {
            val published = if (witness == null) Forge1192JavaSources.publishMainWithPeers(root, graph, changed)
                else Forge1192JavaSources.publishCoordinates(root, witness, changed)
            if (!published) return hold("Stage matrix graph changed during publication")
        }
        return PassResult(name, edits)
    }

    private fun explicit(unit: CompilationUnit, owner: String) = unit.imports.singleOrNull {
        !it.isAsterisk && it.name.identifier == owner.substringAfterLast('.')
    }?.let { !it.isStatic && it.nameAsString == owner } == true

    private fun closedDispatch(unit: CompilationUnit, sideOwners: MutableSet<String>): Boolean {
        if (unit.findAll(ClassOrInterfaceDeclaration::class.java).any { type ->
                (type.extendedTypes + type.implementedTypes).any { it.nameAsString in protectedNames }
            } || unit.findAll(ObjectCreationExpr::class.java).any {
                it.anonymousClassBody.isPresent && it.type.nameAsString in protectedNames
            }) return false
        if (unit.findAll(MethodDeclaration::class.java).any { method ->
                !method.isStatic && when (method.nameAsString) {
                    "pose", "last", "getPoseStack", "getStage", "renderBuffers", "bufferSource" -> method.parameters.isEmpty()
                    "vertex" -> method.parameters.size == 4
                    "getBuffer" -> method.parameters.size == 1
                    else -> false
                }
            }) return false
        val markers = unit.findAll(AnnotationExpr::class.java).filter { it.name.identifier == "Mixin" }
        if (markers.isEmpty()) return true
        return markers.size == 1 && separateTarget(unit, markers.single(), sideOwners)
    }

    // The entity and model families do not inherit the stage, pose stack,
    // buffers or vertex consumers. Pin the actual SDK ancestry as well as
    // the class literal: another source root can replace a native owner.
    private const val ENTITY = "net.minecraft.world.entity.Entity"
    private const val LIVING = "net.minecraft.world.entity.LivingEntity"
    private const val MODEL = "net.minecraft.client.model.HumanoidModel"
    private const val MIXIN = "org.spongepowered.asm.mixin"
    private val entityFamily = setOf(
        ENTITY, "net.minecraft.world.Nameable", "net.minecraft.world.level.entity.EntityAccess",
        "net.minecraft.commands.CommandSource", "net.minecraftforge.common.extensions.IForgeEntity",
        "net.minecraftforge.common.capabilities.CapabilityProvider",
        "net.minecraftforge.common.capabilities.ICapabilityProviderImpl",
        "net.minecraftforge.common.capabilities.ICapabilityProvider",
        "net.minecraftforge.common.capabilities.ICapabilitySerializable",
        "net.minecraftforge.common.util.INBTSerializable",
    )
    private val sideFamilies = mapOf(
        ENTITY to entityFamily,
        LIVING to entityFamily + setOf(LIVING, "net.minecraftforge.common.extensions.IForgeLivingEntity"),
        MODEL to setOf(MODEL, "net.minecraft.client.model.AgeableListModel",
            "net.minecraft.client.model.EntityModel", "net.minecraft.client.model.Model",
            "net.minecraft.client.model.ArmedModel", "net.minecraft.client.model.HeadedModel"),
    )
    private val markerOwners = setOf("Mixin", "Shadow", "Final").associateWith { "$MIXIN.$it" } +
        setOf("Inject", "Redirect", "At").associateWith { "$MIXIN.injection.$it" }
    private val dispatch = setOf("getPoseStack", "last", "pose", "getStage", "renderBuffers",
        "bufferSource", "getBuffer", "vertex")
    private val methodName = Regex("[A-Za-z_][A-Za-z_0-9]*")
    private val internalName = Regex("[A-Za-z_][A-Za-z_0-9]*(?:/[A-Za-z_][A-Za-z_0-9]*)+")

    // This is a non-intersection check, not a validation of a mixin's
    // effectiveness. Only literal, single method selectors are closed here.
    private fun separateSelector(text: String, invocation: Boolean): Boolean {
        val selector = if (invocation) {
            val owner = text.substringBefore(';').removePrefix("L")
            if (!text.startsWith("L") || !internalName.matches(owner) ||
                owner.substringAfterLast('/') in protectedNames) return false
            text.substringAfter(';', "")
        } else text
        val method = selector.substringBefore('(')
        if (!methodName.matches(method) || method in dispatch) return false
        if (selector == method) return !invocation
        var index = method.length + 1
        fun field(): Boolean {
            val next = selector.getOrNull(index++) ?: return false
            if (next != 'L') return next in "BCDFIJSZ"
            val end = selector.indexOf(';', index)
            if (end < 0) return false
            val type = selector.substring(index, end)
            index = end + 1
            return internalName.matches(type) && type.substringAfterLast('/') !in protectedNames
        }
        while (selector.getOrNull(index) != ')') if (!field()) return false
        index++
        return if (selector.getOrNull(index) == 'V') index + 1 == selector.length
        else field() && index == selector.length
    }

    private fun plainShadow(annotation: AnnotationExpr): Boolean {
        if (annotation.nameAsString != "Shadow") return false
        if (annotation.isMarkerAnnotationExpr) return true
        val pair = (annotation as? NormalAnnotationExpr)?.pairs?.singleOrNull() ?: return false
        return pair.nameAsString == "remap" && pair.value.isBooleanLiteralExpr
    }

    private fun injection(annotation: NormalAnnotationExpr): Boolean {
        val options = annotation.pairs.associate { it.nameAsString to it.value }
        if (options.size != annotation.pairs.size || options.keys.any { it !in setOf("method", "at", "remap") } ||
            options["remap"]?.isBooleanLiteralExpr == false) return false
        val method = options["method"] as? StringLiteralExpr ?: return false
        if (!separateSelector(method.value, false)) return false
        val at = options["at"] as? AnnotationExpr ?: return false
        if (at.nameAsString != "At") return false
        if (annotation.nameAsString == "Inject") {
            val where = (at as? SingleMemberAnnotationExpr)?.memberValue as? StringLiteralExpr ?: return false
            return where.value in setOf("HEAD", "RETURN", "TAIL")
        }
        if (annotation.nameAsString != "Redirect" || at !is NormalAnnotationExpr || at.pairs.size != 2) return false
        val location = at.pairs.associate { it.nameAsString to it.value }
        val target = location["target"] as? StringLiteralExpr ?: return false
        return (location["value"] as? StringLiteralExpr)?.value == "INVOKE" && separateSelector(target.value, true)
    }

    private fun separateTarget(
        unit: CompilationUnit, marker: AnnotationExpr, sideOwners: MutableSet<String>,
    ): Boolean {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (!host.isPublic || host.isInterface || !host.isAbstract || host.isFinal ||
            host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            host.annotations.singleOrNull() !== marker ||
            unit.findAll(TypeDeclaration::class.java).size != 1 || unit.findAll(TypeParameter::class.java).isNotEmpty() ||
            unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent } ||
            unit.imports.any { it.isAsterisk || it.isStatic } ||
            host.members.size != host.methods.size + host.fields.size) return false

        val literal = (marker as? SingleMemberAnnotationExpr)?.memberValue as? ClassExpr ?: return false
        val native = sideFamilies.keys.singleOrNull { owner ->
            literal.type.asString() == owner.substringAfterLast('.') && explicit(unit, owner)
        } ?: return false
        if (host.nameAsString == literal.type.asString() || host.nameAsString in markerOwners) return false
        sideOwners += sideFamilies.getValue(native)
        val annotations = unit.findAll(AnnotationExpr::class.java)
        for (annotation in annotations) {
            val owner = markerOwners[annotation.nameAsString] ?: return false
            if (!explicit(unit, owner)) return false
            sideOwners += owner
        }
        var count = 1
        for (field in host.fields) {
            val variable = field.variables.singleOrNull() ?: return false
            if (field.isStatic || variable.initializer.isPresent || variable.nameAsString in dispatch ||
                field.annotations.count(::plainShadow) != 1 ||
                field.annotations.count { it.isMarkerAnnotationExpr && it.nameAsString == "Final" } !=
                field.annotations.size - 1 || field.annotations.size > 2) return false
            count += field.annotations.size
        }
        var hooks = 0
        for (method in host.methods) {
            if (method.isStatic || method.nameAsString in dispatch) return false
            val annotation = method.annotations.singleOrNull() ?: return false
            if (plainShadow(annotation)) {
                if (!method.isAbstract || method.body.isPresent) return false
            } else {
                if (!method.isPrivate || !method.body.isPresent || annotation !is NormalAnnotationExpr ||
                    !injection(annotation)) return false
                count++ // the nested @At
                hooks++
            }
            count++
        }
        return hooks > 0 && count == annotations.size
    }

    private fun closedFlow(unit: CompilationUnit, packages: Set<String>): Boolean {
        if (imports.any { !explicit(unit, it) } || unit.imports.any { it.isStatic || it.isAsterisk &&
                (it.nameAsString !in packages || owners.any { owner -> owner.startsWith(it.nameAsString + ".") })
            }) return false
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (host.isInterface || !host.isFinal || host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            host.typeParameters.isNotEmpty() || host.nameAsString in protectedNames || host.methods.size != 2 ||
            host.members.size != host.fields.size + 2 || host.fields.any { !it.isPrivate || !it.isStatic } ||
            unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent } ||
            unit.findAll(LambdaExpr::class.java).isNotEmpty() || unit.findAll(MethodReferenceExpr::class.java).isNotEmpty())
            return false
        val listener = host.methods.singleOrNull { it.isPublic } ?: return false
        val helper = host.methods.singleOrNull { it.isPrivate } ?: return false
        if (listener.nameAsString == helper.nameAsString || host.methods.any { method ->
                !method.isStatic || !method.type.isVoidType || !method.body.isPresent || method.typeParameters.isNotEmpty() ||
                    method.thrownExceptions.isNotEmpty() || method.receiverParameter.isPresent || method.parameters.any { it.isVarArgs }
            }) return false
        if (listener.annotations.singleOrNull()?.nameAsString != "SubscribeEvent" ||
            host.annotations.any { it.nameAsString != "EventBusSubscriber" || !explicit(unit, SUBSCRIBER) } ||
            unit.findAll(AnnotationExpr::class.java).size != host.annotations.size + 1) return false
        val event = listener.parameters.singleOrNull() ?: return false
        val args = helper.parameters
        if (event.type.asString() != "RenderLevelStageEvent" ||
            args.take(2).map { it.type.asString() } != listOf("VertexConsumer", "Matrix4f") ||
            args.drop(2).any { it.type.asString() !in setOf("double", "float") }) return false

        // Check every use of the imported matrix, including type expressions.
        // A field, pattern variable or parameter must not hide a static receiver.
        val names = unit.findAll(SimpleName::class.java)
        if (names.singleOrNull { it.identifier == "Matrix4f" } !== args[1].type.asClassOrInterfaceType().name ||
            names.any { it.identifier in setOf("Minecraft", "RenderType", "RenderLevelStageEvent") &&
                it.parentNode.orElse(null) !is NameExpr && it !== event.type.asClassOrInterfaceType().name }) return false
        val edges = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == helper.nameAsString }
        if (edges.isEmpty() || edges.any { it.scope.isPresent || it.typeArguments.isPresent ||
                it.arguments.size != args.size || it.parentNode.orElse(null) !is ExpressionStmt ||
                !listener.isAncestorOf(it) }) return false
        return listenerFlow(listener, edges) && vertexFlow(helper)
    }

    private fun call(expr: Expression?, name: String, arity: Int = 0) = (expr as? MethodCallExpr)?.takeIf {
        it.nameAsString == name && it.typeArguments.isEmpty && it.arguments.size == arity
    }

    private fun receiver(expr: Expression?, name: String, arity: Int = 0) = call(expr, name, arity)?.scope?.orElse(null)
    private fun direct(expr: Expression?) = (expr as? NameExpr)?.nameAsString

    // Reject hidden declarations, assignments and captures, not just additional call arguments.
    private inline fun uses(method: MethodDeclaration, declared: SimpleName, accept: (NameExpr) -> Boolean): Boolean {
        val names = method.findAll(SimpleName::class.java).filter { token ->
            // A method selector is not a use of the local (e.g. lines = getBuffer(RenderType.lines())).
            val selector = (token.parentNode.orElse(null) as? MethodCallExpr)?.name
            token.identifier == declared.identifier && token !== declared && token !== selector
        }
        return names.isNotEmpty() && names.all { name ->
            val ref = name.parentNode.orElse(null) as? NameExpr
            ref != null && declared.begin.get().isBefore(name.begin.get()) && accept(ref)
        }
    }

    private inline fun List<VariableDeclarator>.singleOrNullWith(test: (Expression?) -> Boolean) =
        singleOrNull { test(it.initializer.orElse(null)) }

    private fun listenerFlow(method: MethodDeclaration, edges: List<MethodCallExpr>): Boolean {
        val event = method.parameters.first().name
        val body = method.body.get().statements
        val guard = body.firstOrNull() as? IfStmt ?: return false
        val condition = guard.condition as? BinaryExpr ?: return false
        if (!guard.thenStmt.isReturnStmt || guard.elseStmt.isPresent || condition.operator != BinaryExpr.Operator.NOT_EQUALS ||
            direct(receiver(condition.left, "getStage")) != event.identifier ||
            condition.right.toString() != "RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS") return false
        val locals = body.mapNotNull { stmt ->
            val declaration = (stmt as? ExpressionStmt)?.expression as? VariableDeclarationExpr
            declaration?.variables?.singleOrNull()?.takeIf { it.type.asString() == "var" }
        }
        val mc = locals.singleOrNullWith { direct(receiver(it, "getInstance")) == "Minecraft" } ?: return false
        val stack = locals.singleOrNullWith { direct(receiver(it, "getPoseStack")) == event.identifier } ?: return false
        val buffers = locals.singleOrNullWith { direct(receiver(receiver(it, "bufferSource"), "renderBuffers")) == mc.nameAsString }
            ?: return false
        val out = locals.singleOrNullWith {
            direct(receiver(it, "getBuffer", 1)) == buffers.nameAsString &&
                direct(receiver((it as MethodCallExpr).arguments.first(), "lines")) == "RenderType"
        } ?: return false
        val frame = locals.singleOrNullWith { direct(receiver(receiver(it, "pose"), "last")) == stack.nameAsString } ?: return false
        if (edges.any { direct(it.arguments[0]) != out.nameAsString || direct(it.arguments[1]) != frame.nameAsString })
            return false
        return uses(method, event) {
            it === receiver(stack.initializer.get(), "getPoseStack") ||
                it === receiver(condition.left, "getStage") || allowedReceiver(it, "getCamera")
        } &&
            uses(method, mc.name) {
                val field = it.parentNode.orElse(null) as? FieldAccessExpr
                field != null && field.scope === it && field.nameAsString in setOf("level", "player") ||
                    it === receiver(receiver(buffers.initializer.get(), "bufferSource"), "renderBuffers")
            } &&
            uses(method, stack.name) {
                it === receiver(receiver(frame.initializer.get(), "pose"), "last") ||
                    allowedReceiver(it, "pushPose", "translate", "popPose")
            } &&
            uses(method, buffers.name) {
                it === receiver(out.initializer.get(), "getBuffer", 1) || allowedReceiver(it, "endBatch")
            } &&
            uses(method, out.name) { ref -> edges.any { it.arguments[0] === ref } } &&
            uses(method, frame.name) { ref -> edges.any { it.arguments[1] === ref } }
    }

    private fun allowedReceiver(ref: NameExpr, vararg members: String): Boolean {
        val call = ref.parentNode.orElse(null) as? MethodCallExpr ?: return false
        return call.scope.orElse(null) === ref && call.nameAsString in members && call.typeArguments.isEmpty
    }

    private fun vertexFlow(method: MethodDeclaration): Boolean {
        val output = method.parameters[0].name
        val frame = method.parameters[1].name
        val vertices = method.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "vertex" }
        if (vertices.isEmpty() || vertices.any { vertex ->
                direct(receiver(vertex, "vertex", 4)) != output.identifier ||
                    direct(vertex.arguments[0]) != frame.identifier || !terminal(vertex)
            }) return false
        return uses(method, output) { ref -> vertices.any { it.scope.orElse(null) === ref } } &&
            uses(method, frame) { ref -> vertices.any { it.arguments[0] === ref } }
    }

    private fun terminal(vertex: MethodCallExpr): Boolean {
        var current = vertex
        for ((name, count) in listOf("color" to 4, "normal" to 3, "endVertex" to 0)) {
            val next = current.parentNode.orElse(null) as? MethodCallExpr ?: return false
            if (receiver(next, name, count) !== current) return false
            current = next
        }
        return current.parentNode.orElse(null) is ExpressionStmt
    }
}

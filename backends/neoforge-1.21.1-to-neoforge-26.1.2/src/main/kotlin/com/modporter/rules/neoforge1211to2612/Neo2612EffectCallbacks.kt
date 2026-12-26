package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/** Keep the old virtual descriptor while wiring a source server-only removal callback into the new native hook. */
internal class Neo2612EffectCallbacks(private val project: Path, private val units: List<CompilationUnit>, private val types: TypeSolver) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val shapes = listOf(LIVING, "int", REASON)
    private val modId get() = Neo2612Datagen().modId(project)
    private val pkg get() = "com.modporter.generated.$modId.v2612.effects"
    private var helperUsed = false
    private var clientHookUsed = false
    private var bridges = 0
    private fun add(unit: CompilationUnit, action: () -> Unit) { actions.getOrPut(unit) { mutableListOf() } += action }
    private fun parameters(method: com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration) =
        (0 until method.numberOfParams).map { method.getParam(it).type.erasure().describe() }
    private fun effect(type: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration) =
        type.qualifiedName == EFFECT || type.allAncestors.any { it.qualifiedName == EFFECT }

    init {
        val hooks = mutableListOf<Triple<CompilationUnit, ClassOrInterfaceDeclaration, MethodDeclaration>>()
        val clientBridgedOwners = linkedSetOf<String>()
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "onMobRemoved" || method.parameters.size != 3 || method.isStatic) continue
            val resolved = method.resolve()
            if (parameters(resolved) != shapes || !effect(resolved.declaringType())) continue
            require(!Neo2612EntityRendering.isMixinUnit(unit)) { "Effect-removal mixins need target descriptor transport: $method" }
            val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                ?: throw IllegalArgumentException("Effect-removal callback needs a named source owner: $method")
            require(method.isPublic && method.type.isVoidType && method.body.isPresent && !method.isAbstract && method.typeParameters.isEmpty()) {
                "Effect-removal callback must be public concrete void: $method"
            }
            require(resolved.declaringType().allMethods.none { it.name == "onMobRemoved" && parameters(it.declaration) == listOf(SERVER) + shapes }) {
                "Effect class already has the native ServerLevel removal callback: $method"
            }
            val serverOnly = serverOnlyRemoval(method)
            val clientBridgeable = !serverOnly && clientBridgeableSelfEntityRemoval(method)
            require(serverOnly || clientBridgeable) {
                "Source onMobRemoved has client-visible work; the native callback now runs only on ServerLevel: $method"
            }
            if (clientBridgeable) {
                clientHookUsed = true
                clientBridgedOwners += resolved.declaringType().qualifiedName
            }
            hooks += Triple(unit, owner, method)
        }
        val owners = hooks.map { it.second.resolve().qualifiedName }.toSet()
        for ((unit, owner, method) in hooks) {
            val ownerQName = owner.resolve().qualifiedName
            val root = owner.resolve().allAncestors.none { it.qualifiedName in owners }
            val needsClientHook = ownerQName in clientBridgedOwners
            add(unit) {
                method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
                if (needsClientHook && owner.implementedTypes.none { it.asString().endsWith("LegacyClientEffectRemovalHook.Callback") }) {
                    owner.addImplementedType("$pkg.LegacyClientEffectRemovalHook.Callback")
                }
                if (root) owner.addMember(StaticJavaParser.parseBodyDeclaration(
                    "@Override public void onMobRemoved($SERVER modporterLevel, $LIVING modporterEntity, int modporterAmplifier, " +
                        "$REASON modporterReason) { this.onMobRemoved(modporterEntity, modporterAmplifier, modporterReason); }"))
            }
            if (root) bridges++
        }
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "onMobRemoved" || call.arguments.size != 3) continue
                val resolved = Neo2612Resolution.method(call, types)
                if (parameters(resolved) != shapes || !effect(resolved.declaringType())) continue
                if (resolved.declaringType().qualifiedName in owners) continue
                require(resolved.declaringType().qualifiedName == EFFECT && call.scope.orElse(null) is SuperExpr &&
                    call.scope.get().asSuperExpr().typeName.isEmpty) {
                    "Effect-removal call needs its source virtual body or native server context: $call"
                }
                helperUsed = true
                add(unit) { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyEffectCallbacks")); call.setName("emptyRemovalSuper") }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier != "onMobRemoved") continue
                val resolved = reference.resolve()
                require(parameters(resolved) != shapes || !effect(resolved.declaringType()) || resolved.declaringType().qualifiedName in owners) {
                    "Native effect-removal reference needs captured server context: $reference"
                }
            }
        }
    }

    private fun serverOnlyRemoval(method: MethodDeclaration): Boolean {
        val body = method.body.orElseThrow()
        if (body.statements.isEmpty()) return true
        if (body.statements.size != 3) return false
        val local = (body.getStatement(0) as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return false
        val variable = local.variables.singleOrNull() ?: return false
        if (variable.type.resolve().describe() != LEVEL) return false
        val level = variable.initializer.orElse(null) as? MethodCallExpr ?: return false
        if (level.nameAsString != "level" || level.arguments.isNotEmpty() ||
            (level.scope.orElse(null) as? NameExpr)?.nameAsString != method.getParameter(0).nameAsString ||
            Neo2612Resolution.method(level, types).declaringType().qualifiedName != ENTITY) return false
        val branch = body.getStatement(1) as? IfStmt ?: return false
        if (branch.elseStmt.isPresent) return false
        val not = branch.condition as? UnaryExpr ?: return false
        if (not.operator != UnaryExpr.Operator.LOGICAL_COMPLEMENT) return false
        val check = not.expression
        val server = when (check) {
            is MethodCallExpr -> check.nameAsString == "isClientSide" && check.arguments.isEmpty() &&
                (check.scope.orElse(null) as? NameExpr)?.nameAsString == variable.nameAsString &&
                Neo2612Resolution.method(check, types).declaringType().qualifiedName == LEVEL
            is FieldAccessExpr -> check.nameAsString == "isClientSide" && (check.scope as? NameExpr)?.nameAsString == variable.nameAsString &&
                check.resolve().isField && check.resolve().asField().declaringType().qualifiedName == LEVEL
            else -> false
        }
        if (!server) return false
        val superCall = (body.getStatement(2) as? ExpressionStmt)?.expression as? MethodCallExpr ?: return false
        return superCall.nameAsString == "onMobRemoved" && superCall.scope.orElse(null) is SuperExpr &&
            superCall.arguments.map { (it as? NameExpr)?.nameAsString } == method.parameters.map { it.nameAsString } &&
            Neo2612Resolution.method(superCall, types).declaringType().qualifiedName == EFFECT
    }

    /**
     * Recognizes pure self-entity state/dimension cleanup on removal (for example `super.onMobRemoved(...)` plus
     * `entity.refreshDimensions()` or `entity.setNoGravity(boolean)`), which can be safely dispatched on the client
     * via `EntityLeaveLevelEvent` alongside the native `ServerLevel` hook.
     */
    private fun clientBridgeableSelfEntityRemoval(method: MethodDeclaration): Boolean {
        val body = method.body.orElseThrow()
        if (body.statements.isEmpty()) return false
        val entityParam = method.getParameter(0).nameAsString
        var hasSelfRefresh = false
        for (stmt in body.statements) {
            val call = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr ?: return false
            val isSuperRemoval = call.nameAsString == "onMobRemoved" && call.scope.orElse(null) is SuperExpr &&
                call.arguments.map { (it as? NameExpr)?.nameAsString } == method.parameters.map { it.nameAsString } &&
                Neo2612Resolution.method(call, types).declaringType().qualifiedName == EFFECT
            if (isSuperRemoval) continue
            val isSelfEntityCall = (call.scope.orElse(null) as? NameExpr)?.nameAsString == entityParam &&
                when (call.nameAsString) {
                    "refreshDimensions" -> call.arguments.isEmpty() &&
                        Neo2612Resolution.method(call, types).declaringType().qualifiedName == ENTITY
                    "setNoGravity" -> call.arguments.size == 1 && call.getArgument(0) is BooleanLiteralExpr &&
                        Neo2612Resolution.method(call, types).declaringType().qualifiedName == ENTITY
                    else -> false
                }
            if (!isSelfEntityCall) return false
            hasSelfRefresh = true
        }
        return hasSelfRefresh
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun generated(): Map<Path, String> = buildMap {
        if (helperUsed) {
            put(
                project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyEffectCallbacks.java"),
                requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyEffectCallbacks.java.template"))
                    .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
            )
        }
        if (clientHookUsed) {
            put(
                project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyClientEffectRemovalHook.java"),
                requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyClientEffectRemovalHook.java.template"))
                    .bufferedReader().use { it.readText() }
                    .replace("@PACKAGE@", pkg)
                    .replace("@MOD_ID@", modId)
            )
        }
    }
    fun notes(): List<ReportNote> = if (bridges == 0) emptyList() else listOf(ReportNote("Effect removal callbacks",
        "$bridges source server-only effect callbacks retain their original virtual signatures and bodies behind the native ServerLevel entry. " +
            "Source empty base calls keep evaluated arguments; native 26.1.2 removal dispatch no longer invokes these callbacks on the client."))

    private companion object {
        const val EFFECT = "net.minecraft.world.effect.MobEffect"
        const val LIVING = "net.minecraft.world.entity.LivingEntity"
        const val ENTITY = "net.minecraft.world.entity.Entity"
        const val REASON = "net.minecraft.world.entity.Entity.RemovalReason"
        const val LEVEL = "net.minecraft.world.level.Level"
        const val SERVER = "net.minecraft.server.level.ServerLevel"
    }
}

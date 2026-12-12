package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.util.IdentityHashMap

/** Transport instance-bound GeckoLib 4 controller predicates to GeckoLib 5's AnimationTest callback. */
internal object Neo2612GeckoLibControllers {
    const val MODULE = "curse.maven:geckolib-388172"
    const val TARGET = "$MODULE:9770647"
    const val SOURCE_CONTROLLER = "software.bernie.geckolib.animation.AnimationController"
    private const val SOURCE_STATE = "software.bernie.geckolib.animation.AnimationState"
    private const val SOURCE_PLAY_STATE = "software.bernie.geckolib.animation.PlayState"
    private const val TARGET_STATE = "com.geckolib.animation.state.AnimationTest"

    private data class Predicate(
        val method: MethodDeclaration,
        val actor: ClassOrInterfaceDeclaration,
        val creations: List<ObjectCreationExpr>,
        val reads: List<MethodCallExpr>
    )

    private fun predicates(unit: CompilationUnit): List<Predicate> {
        val registrations = IdentityHashMap<MethodDeclaration, MutableList<ObjectCreationExpr>>()
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            // The old four-argument constructor binds the animatable. The new controller gets it from AnimationTest.
            if (creation.type.nameAsString != "AnimationController" || creation.scope.isPresent ||
                creation.arguments.size != 4 || creation.anonymousClassBody.isPresent ||
                !creation.getArgument(0).isThisExpr || creation.getArgument(0).asThisExpr().typeName.isPresent ||
                qualifiedName(creation.type) != SOURCE_CONTROLLER) continue
            val reference = creation.getArgument(3) as? MethodReferenceExpr ?: continue
            if (!reference.scope.isThisExpr || reference.scope.asThisExpr().typeName.isPresent) continue
            val owner = creation.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            if (creation.findAncestor(MethodDeclaration::class.java).orElse(null)?.parentNode?.orElse(null) !== owner) continue
            val method = owner.getMethodsByName(reference.identifier).singleOrNull() ?: continue
            if (!method.isPrivate || method.isStatic || method.parameters.size != 1 ||
                qualifiedName(method.getParameter(0).type as? ClassOrInterfaceType) != SOURCE_STATE ||
                qualifiedName(method.type as? ClassOrInterfaceType) != SOURCE_PLAY_STATE) continue
            registrations.getOrPut(method) { mutableListOf() } += creation
        }
        if (registrations.isEmpty()) return emptyList()

        val calls = unit.findAll(MethodCallExpr::class.java)
        val references = unit.findAll(MethodReferenceExpr::class.java)
        return unit.findAll(MethodDeclaration::class.java).mapNotNull { method ->
            val creations = registrations[method] ?: return@mapNotNull null
            if (calls.any { it.nameAsString == method.nameAsString } ||
                references.any { ref -> ref.identifier == method.nameAsString && creations.none { it.getArgument(3) === ref } }) {
                return@mapNotNull null
            }
            val reads = stateReads(method) ?: return@mapNotNull null
            val actor = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return@mapNotNull null
            Predicate(method, actor, creations, reads)
        }
    }

    fun movementActors(unit: CompilationUnit): Set<String> = predicates(unit).mapNotNullTo(linkedSetOf()) {
        if (it.reads.any { read -> read.nameAsString == "isMoving" }) it.actor.fullyQualifiedName.orElse(null) else null
    }

    fun plan(unit: CompilationUnit, movementActors: Set<String> = emptySet()): List<() -> Unit> {
        val owners = linkedMapOf<String, ClassOrInterfaceDeclaration>()
        val edits = predicates(unit).mapNotNull { predicate ->
            val actor = predicate.actor.fullyQualifiedName.orElse(null)
            if (predicate.reads.any { it.nameAsString == "isMoving" }) {
                if (actor == null || actor !in movementActors) return@mapNotNull null
                owners[actor] = predicate.actor
            }
            val param = predicate.method.getParameter(0)
            val edit: () -> Unit = {
                val animatable = param.type.asClassOrInterfaceType().typeArguments.orElseThrow().single()
                param.setType(StaticJavaParser.parseClassOrInterfaceType("$TARGET_STATE<$animatable>"))
                predicate.reads.forEach { read ->
                    when (read.nameAsString) {
                        "getController" -> read.setName("controller")
                        "getAnimatable" -> read.setName("animatable")
                        "isMoving" -> {
                            read.setName("getData")
                            read.addArgument(Neo2612GeckoLibMovement.ticketExpr(requireNotNull(actor)))
                        }
                    }
                }
                predicate.creations.forEach { it.arguments.removeAt(0) }
            }
            edit
        }
        if (edits.isEmpty()) return emptyList()
        return edits + {
            owners.forEach { (name, actor) -> Neo2612GeckoLibMovement.declareTicket(actor, name) }
            if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "AnimationState" }) {
                unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == SOURCE_STATE }
            }
        }
    }

    private fun stateReads(method: MethodDeclaration): List<MethodCallExpr>? {
        val param = method.getParameter(0)
        if (param.type.asClassOrInterfaceType().typeArguments.orElse(null)?.size != 1) return null
        val body = method.body.orElse(null) ?: return null
        val reads = mutableListOf<MethodCallExpr>()
        for (name in body.findAll(NameExpr::class.java).filter { it.nameAsString == param.nameAsString }) {
            val call = name.parentNode.orElse(null) as? MethodCallExpr ?: return null
            if (call.scope.orElse(null) !== name || call.findAncestor(MethodDeclaration::class.java).orElse(null) !== method) return null
            when (call.nameAsString) {
                "getController" -> {
                    val action = call.parentNode.orElse(null) as? MethodCallExpr ?: return null
                    if (call.arguments.isNotEmpty() || action.scope.orElse(null) !== call ||
                        action.nameAsString != "setAnimation" || action.arguments.size != 1) return null
                }
                "getAnimatable" -> if (call.arguments.isNotEmpty()) return null
                "setAnimation", "setAndContinue", "isCurrentAnimation", "isCurrentAnimationStage", "setControllerSpeed" ->
                    if (call.arguments.size != 1) return null
                "isMoving" -> if (call.arguments.isNotEmpty() ||
                    runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() != SOURCE_STATE) return null
                else -> return null
            }
            reads += call
        }
        return reads
    }

    private fun qualifiedName(type: ClassOrInterfaceType?): String? =
        runCatching { type?.resolve()?.asReferenceType()?.qualifiedName }.getOrNull()
}

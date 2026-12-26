package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Keep the legacy drop bodies where the source dispatch is known. */
internal class Neo2612EntityDrops(private val project: Path, private val units: List<CompilationUnit>, private val types: TypeSolver) {
    private var used=false
    private var hangingUsed=false
    private val root="net.minecraft.world.entity.Entity"
    private val hanging="net.minecraft.world.entity.decoration.HangingEntity"
    private val params=setOf(listOf("net.minecraft.world.level.ItemLike"),listOf("net.minecraft.world.level.ItemLike","int"),
        listOf("net.minecraft.world.item.ItemStack"),listOf("net.minecraft.world.item.ItemStack","float"))
    private val pkg get()="com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entities"
    private val stackDropOverrideClasses = linkedSetOf<String>()
    private val bridgedOverrideClasses = mutableSetOf<String>()
    private var checked=false
    private fun parameters(method:com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration)=
        (0 until method.numberOfParams).map {method.getParam(it).type.erasure().describe()}
    private fun entity(type:com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration)=
        type.qualifiedName==root||type.allAncestors.any{it.qualifiedName==root}
    private fun overrides() {
        if(checked)return
        checked=true
        for(unit in units)for(method in unit.findAll(MethodDeclaration::class.java)) {
            if(method.nameAsString!="spawnAtLocation"||method.isStatic||method.parameters.size !in 1..2)continue
            val resolved=method.resolve()
            val sig = parameters(resolved)
            if (sig !in params || !entity(resolved.declaringType())) continue
            if (sig == listOf("net.minecraft.world.item.ItemStack") && method.isPublic && method.body.isPresent) {
                stackDropOverrideClasses += resolved.declaringType().qualifiedName
                used = true
                continue
            }
            throw IllegalArgumentException("A source spawnAtLocation override needs a virtual drop-hook transport: ${resolved.qualifiedSignature}")
        }
    }
    fun plan(unit:CompilationUnit):List<()->Unit> {
        val actions=mutableListOf<()->Unit>()
        overrides()
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val fqn = decl.fullyQualifiedName.orElse(null) ?: continue
            if (fqn !in stackDropOverrideClasses || !bridgedOverrideClasses.add(fqn)) continue
            val method = decl.methods.singleOrNull { m ->
                m.nameAsString == "spawnAtLocation" && !m.isStatic && m.parameters.size == 1 &&
                    runCatching { parameters(m.resolve()) == listOf("net.minecraft.world.item.ItemStack") }.getOrDefault(false)
            } ?: continue
            val iface = "$pkg.LegacyEntityDrops.StackDropOverride"
            val hasServerOverride = decl.methods.any { m ->
                m.nameAsString == "spawnAtLocation" && !m.isStatic && m.parameters.size == 2 &&
                    runCatching { parameters(m.resolve()) == listOf("net.minecraft.server.level.ServerLevel", "net.minecraft.world.item.ItemStack") }.getOrDefault(false)
            }
            actions += {
                method.annotations.filter { it.nameAsString in setOf("Override", "java.lang.Override") }.forEach { it.remove() }
                if (decl.implementedTypes.none { it.asString().endsWith("StackDropOverride") }) {
                    decl.addImplementedType(StaticJavaParser.parseClassOrInterfaceType(iface))
                }
                if (!hasServerOverride) {
                    decl.addMember(StaticJavaParser.parseBodyDeclaration(
                        "@Override public net.minecraft.world.entity.item.ItemEntity spawnAtLocation(net.minecraft.server.level.ServerLevel modporterLevel, net.minecraft.world.item.ItemStack modporterStack) { return this.spawnAtLocation(modporterStack); }"
                    ))
                }
            }
        }
        for(call in unit.findAll(MethodCallExpr::class.java)) {
            if(call.nameAsString!="spawnAtLocation"||call.arguments.size !in 1..2)continue
            val resolved=Neo2612Resolution.method(call,types)
            if(parameters(resolved) !in params || !entity(resolved.declaringType()))continue
            val declaringName = resolved.declaringType().qualifiedName
            val isStackOverride = declaringName in stackDropOverrideClasses && parameters(resolved) == listOf("net.minecraft.world.item.ItemStack")
            require(declaringName == root || declaringName == hanging || isStackOverride) {"Drop receiver uses a non-default source override: $call"}
            val scope=call.scope.orElse(null)
            val isSuperSingleStack = scope is SuperExpr && parameters(resolved) == listOf("net.minecraft.world.item.ItemStack")
            val receiver=when(scope) {
                null,is SuperExpr -> {
                    require(scope !is SuperExpr||scope.typeName.isEmpty) {"Qualified super drop needs its enclosing receiver: $call"}
                    require(generateSequence(call.parentNode.orElse(null)){it.parentNode.orElse(null)}
                        .takeWhile{it !is ClassOrInterfaceDeclaration}.none{it is ObjectCreationExpr && it.anonymousClassBody.isPresent}) {
                        "Implicit outer entity drop inside an anonymous class needs a qualified receiver: $call"
                    }
                    ThisExpr()
                }
                else -> scope
            }
            val declaration=if(receiver is ThisExpr) call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().resolve()
                else Neo2612Resolution.type(receiver,types).asReferenceType().typeDeclaration.orElseThrow()
            val isHanging = declaration.qualifiedName == hanging || declaration.allAncestors.any { it.qualifiedName == hanging }
            require(declaration.qualifiedName != root || provenNonHanging(receiver, call)) {
                "Drop receiver may be a HangingEntity, whose spawnAtLocation overrides Entity: $call"
            }
            val adapter = if (isHanging) {
                hangingUsed = true
                "LegacyHangingEntityDrops"
            } else {
                used = true
                "LegacyEntityDrops"
            }
            actions += {
                if (isSuperSingleStack) {
                    call.setName("spawnAtLocationDefault")
                }
                call.setScope(StaticJavaParser.parseExpression("$pkg.$adapter"))
                call.arguments.addFirst(receiver)
            }
        }
        for(reference in unit.findAll(MethodReferenceExpr::class.java).filter{it.identifier=="spawnAtLocation"}) {
            val resolved=reference.resolve()
            require(parameters(resolved) !in params || !entity(resolved.declaringType())) {
                "Drop method reference needs a captured receiver and override proof: $reference"
            }
        }
        return actions
    }

    /**
     * Proves a statically typed `Entity` receiver cannot be a `HangingEntity` at [call] because an enclosing
     * `if (... && receiver instanceof Subtype)` narrows the exact same receiver expression to a disjoint `Entity`
     * class hierarchy (e.g. `LivingEntity`, `Mob`, `Player`).
     */
    private fun provenNonHanging(receiver: Expression, call: MethodCallExpr): Boolean {
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val rootName = when (receiver) {
            is NameExpr -> receiver.nameAsString
            is MethodCallExpr -> (receiver.scope.orElse(null) as? NameExpr)?.nameAsString
            is FieldAccessExpr -> (receiver.scope as? NameExpr)?.nameAsString
            else -> null
        }
        if (rootName != null && method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == rootName }) {
            return false
        }
        val receiverText = receiver.toString()
        fun conjuncts(expr: Expression): List<Expression> = when (expr) {
            is EnclosedExpr -> conjuncts(expr.inner)
            is BinaryExpr -> if (expr.operator == BinaryExpr.Operator.AND) conjuncts(expr.left) + conjuncts(expr.right) else listOf(expr)
            else -> listOf(expr)
        }
        var current: com.github.javaparser.ast.Node? = call
        while (current != null && current !== method) {
            val parent = current.parentNode.orElse(null)
            if (parent is com.github.javaparser.ast.stmt.IfStmt && parent.thenStmt.let { it === current || it.isAncestorOf(current) }) {
                for (cond in conjuncts(parent.condition)) {
                    val check = cond as? InstanceOfExpr ?: continue
                    if (check.expression.toString() != receiverText) continue
                    val target = runCatching { check.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
                    if (!target.isClass) continue
                    val qn = target.qualifiedName
                    if (qn != root && qn != hanging && entity(target) && target.allAncestors.none { it.qualifiedName == hanging }) {
                        return true
                    }
                }
            }
            current = parent
        }
        return false
    }

    fun generated(): Map<Path, String> = buildList {
        if (used) add("LegacyEntityDrops")
        if (hangingUsed) add("LegacyHangingEntityDrops")
    }.associate { name ->
        project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to requireNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/$name.java.template")).bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    }
}

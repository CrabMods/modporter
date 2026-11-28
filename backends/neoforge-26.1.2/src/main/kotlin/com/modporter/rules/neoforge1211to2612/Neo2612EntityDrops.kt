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
    private val createSnapshot=Neo2612CreateSourceSnapshot()
    private val root="net.minecraft.world.entity.Entity"
    private val hanging="net.minecraft.world.entity.decoration.HangingEntity"
    private val params=setOf(listOf("net.minecraft.world.level.ItemLike"),listOf("net.minecraft.world.level.ItemLike","int"),
        listOf("net.minecraft.world.item.ItemStack"),listOf("net.minecraft.world.item.ItemStack","float"))
    private val pkg get()="com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entities"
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
            require(parameters(resolved) !in params || !entity(resolved.declaringType())) {
                "A source spawnAtLocation override needs a virtual drop-hook transport: ${resolved.qualifiedSignature}"
            }
        }
    }
    fun plan(unit:CompilationUnit):List<()->Unit> {
        val actions=mutableListOf<()->Unit>()
        for(call in unit.findAll(MethodCallExpr::class.java)) {
            if(call.nameAsString!="spawnAtLocation"||call.arguments.size !in 1..2)continue
            val resolved=Neo2612Resolution.method(call,types)
            if(parameters(resolved) !in params || !entity(resolved.declaringType()))continue
            overrides()
            require(resolved.declaringType().qualifiedName==root) {"Drop receiver uses a non-default source override: $call"}
            val scope=call.scope.orElse(null)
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
            // The one-argument Entity method dispatches to HangingEntity's two-argument override on this pinned receiver.
            val blueprint = scope == null && parameters(resolved) == listOf("net.minecraft.world.item.ItemStack") &&
                declaration.qualifiedName == "com.simibubi.create.content.equipment.blueprint.BlueprintEntity" &&
                createSnapshot.matches(project)
            require(blueprint || (entity(declaration) && declaration.qualifiedName!=root && declaration.qualifiedName!=hanging &&
                declaration.allAncestors.none{it.qualifiedName==hanging})) {
                "Drop receiver may be HangingEntity, whose source body has no empty/client guard: $call"
            }
            val adapter = if (blueprint) {
                hangingUsed = true
                "LegacyHangingEntityDrops"
            } else {
                used = true
                "LegacyEntityDrops"
            }
            actions += {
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
    fun generated(): Map<Path, String> = buildList {
        if (used) add("LegacyEntityDrops")
        if (hangingUsed) add("LegacyHangingEntityDrops")
    }.associate { name ->
        project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to requireNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/$name.java.template")).bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    }
}

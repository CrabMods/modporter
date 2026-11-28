package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.util.IdentityHashMap

/** Keeps the source Entity.kill removal and game event for self calls that may run on either side. */
internal class Neo2612EntityKill(units: List<CompilationUnit>, private val types: TypeSolver) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()

    init {
        for (unit in units) {
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (method.nameAsString != "kill" || method.parameters.isNotEmpty() || method.isStatic || !method.type.isVoidType) continue
                val resolved = method.resolve().declaringType()
                if (!isEntity(resolved)) continue
                val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                require(owner != null && method.isPublic && method.body.isPresent && method.typeParameters.isEmpty() &&
                    method.thrownExceptions.isEmpty() && !Neo2612EntityRendering.isMixinUnit(unit)) {
                    "Entity#kill override needs a concrete named project owner: ${method.declarationAsString}"
                }
                require(resolved.allMethods.none { it.name == "kill" && it.declaration.numberOfParams == 1 &&
                    it.declaration.getParam(0).type.erasure().describe() == SERVER_LEVEL }) {
                    "${resolved.qualifiedName} already declares or inherits kill(ServerLevel)"
                }
                add(unit) {
                    method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                    owner.addMember(StaticJavaParser.parseBodyDeclaration(
                        "@Override public void kill($SERVER_LEVEL level) { this.kill(); }"
                    ))
                }
            }

            val helpers = IdentityHashMap<ClassOrInterfaceDeclaration, MutableSet<String>>()
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "kill" || call.arguments.isNotEmpty()) continue
                val scope = call.scope.orElse(null)
                if (scope != null && !(scope is ThisExpr && scope.typeName.isEmpty) &&
                    !(scope is SuperExpr && scope.typeName.isEmpty)) continue
                val method = Neo2612Resolution.method(call, types)
                if (method.declaringType().qualifiedName != ENTITY || method.returnType.describe() != "void") continue
                val parent = generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                    .first { it is ClassOrInterfaceDeclaration || it is ObjectCreationExpr && it.anonymousClassBody.isPresent }
                require(parent is ClassOrInterfaceDeclaration && !Neo2612EntityRendering.isMixinUnit(unit)) {
                    "Legacy Entity#kill call needs a named non-mixin self receiver: $call"
                }
                val useSuper = scope is SuperExpr
                val helper = if (useSuper) "modporterKillFromBase" else "modporterKillOnEitherSide"
                if (helpers.getOrPut(parent) { mutableSetOf() }.add(helper)) {
                    require(parent.resolve().allMethods.none { it.name == helper }) { "${parent.nameAsString} already uses $helper" }
                    val receiver = if (useSuper) "super" else "this"
                    add(unit) {
                        parent.addMember(StaticJavaParser.parseBodyDeclaration(
                            """
                            private void $helper() {
                                net.minecraft.world.level.Level level = this.level();
                                if (level instanceof $SERVER_LEVEL) {
                                    $receiver.kill(($SERVER_LEVEL) level);
                                } else {
                                    this.remove($ENTITY.RemovalReason.KILLED);
                                    this.gameEvent(net.minecraft.world.level.gameevent.GameEvent.ENTITY_DIE);
                                }
                            }
                            """.trimIndent()
                        ))
                    }
                }
                add(unit) {
                    call.setName(helper)
                    if (useSuper) call.setScope(ThisExpr())
                }
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    private fun isEntity(type: ResolvedReferenceTypeDeclaration): Boolean =
        type.qualifiedName == ENTITY || type.allAncestors.any { it.qualifiedName == ENTITY }

    private companion object {
        const val ENTITY = "net.minecraft.world.entity.Entity"
        const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
    }
}

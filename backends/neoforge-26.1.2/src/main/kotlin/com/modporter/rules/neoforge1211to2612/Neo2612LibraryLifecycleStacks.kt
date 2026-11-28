// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import java.nio.file.Path

/** Move a library test's discarded stack construction to the first server starting after WorldLoader binds components. */
internal object Neo2612LibraryLifecycleStacks {
    private const val SETUP = "net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent"
    private const val BUS = "net.neoforged.bus.api.IEventBus"
    private const val PROVIDER = "com.tterrag.registrate.util.entry.ItemProviderEntry"

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        if (!ClientContracts.isLibrary(project)) return emptyList()
        val root = project.toAbsolutePath().normalize()
        val file = unit.storage.map { it.path.toAbsolutePath().normalize() }.orElse(null) ?: return emptyList()
        if (!file.startsWith(root)) return emptyList()
        val relative = root.relativize(file)
        if (relative.nameCount < 4 || relative.getName(0).toString() != "src" || relative.getName(2).toString() != "java") return emptyList()
        val owner = Neo2612ModMetadata.sourceSetOwner(project, relative.getName(1).toString()) ?: return emptyList()

        val actions = mutableListOf<() -> Unit>()
        val names = unit.findAll(SimpleName::class.java).mapTo(mutableSetOf()) { it.identifier }
        fun name(base: String): String = generateSequence(0) { it + 1 }.map { if (it == 0) base else "$base$it" }.first { names.add(it) }
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val param = method.parameters.singleOrNull() ?: continue
            val body = method.body.orElse(null) ?: continue
            if (runCatching { param.type.resolve().describe() }.getOrNull() != SETUP) continue
            for (statement in body.statements.filterIsInstance<ExpressionStmt>()) {
                val call = statement.expression as? MethodCallExpr ?: continue
                if (call.nameAsString != "asStack" || call.arguments.isNotEmpty()) continue
                val bound = runCatching { call.resolve() }.getOrNull() ?: continue
                if (bound.declaringType().qualifiedName != PROVIDER) continue
                require(Neo2612ModMetadata.namespaceOwner(project, owner.modId) == owner) { "Ambiguous library test mod owner: $file" }
                val source = bound.toAst().orElse(null) as? MethodDeclaration
                val returns = source?.body?.orElse(null)?.statements?.singleOrNull() as? ReturnStmt
                val construction = returns?.expression?.orElse(null) as? ObjectCreationExpr
                val scope = call.scope.orElse(null) as? NameExpr
                val field = scope?.let { runCatching { it.resolve().toAst().orElse(null) }.getOrNull() }
                val declaration = when (field) {
                    is VariableDeclarator -> field.parentNode.orElse(null) as? FieldDeclaration
                    is FieldDeclaration -> field
                    else -> null
                }
                val listeners = unit.findAll(MethodReferenceExpr::class.java).filter { reference ->
                    reference.identifier == method.nameAsString && reference.scope.isThisExpr
                }
                val add = listeners.singleOrNull()?.parentNode?.orElse(null) as? MethodCallExpr
                require(bound.returnType.describe() == "net.minecraft.world.item.ItemStack" &&
                    construction?.type?.nameAsString == "ItemStack" && construction.arguments.singleOrNull()?.isThisExpr == true &&
                    method.isPrivate && !method.isStatic && declaration?.isFinal == true &&
                    !declaration.isStatic && add?.nameAsString == "addListener" &&
                    add.arguments.singleOrNull() === listeners.single() &&
                    add.scope.map { runCatching { it.calculateResolvedType().describe() }.getOrNull() }.orElse(null) == BUS) {
                    "Cannot defer a library test stack without a final holder and one common-setup listener: $call"
                }
                val ran = name("modporterStackChecked")
                val event = name("modporterServerStart")
                val deferred = StaticJavaParser.parseStatement("""{
                    var $ran = new java.util.concurrent.atomic.AtomicBoolean();
                    net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                        (net.neoforged.neoforge.event.server.ServerAboutToStartEvent $event) -> {
                            if ($ran.compareAndSet(false, true)) $call;
                        });
                    }
                """.trimIndent())
                actions += { check(statement.replace(deferred)) }
            }
        }
        return actions
    }
}

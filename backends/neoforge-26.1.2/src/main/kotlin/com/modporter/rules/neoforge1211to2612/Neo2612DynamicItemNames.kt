// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import java.nio.file.Path
import java.util.IdentityHashMap

/** Preserve source-owned description dispatch when the native item getter became final. */
internal class Neo2612DynamicItemNames(private val project: Path, private val mixins: Neo2612GeneratedMixins) {
    private val owners = IdentityHashMap<CompilationUnit, MutableList<ClassOrInterfaceDeclaration>>()
    private val modId: String? by lazy { Neo2612ModMetadata.modIdOrNull(project) }
    private val pkg: String by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.items" }
    private val hook: String by lazy { "modporter\$${Neo2612Datagen().modId(project)}\$legacyDescriptionId" }

    internal class NamePlan(val initial: (ExplicitConstructorInvocationStmt, Int) -> Expression, val rewrite: () -> Unit)

    fun bind(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, method: MethodDeclaration, returned: Expression): NamePlan? {
        val id = modId ?: return null
        val resolvedOwner = owner.resolve()
        if (resolvedOwner.allAncestors.none { it.qualifiedName == ITEM }) return null
        require(resolvedOwner.allMethods.none {
            it.name == hook || (it.name == "getDescriptionId" && it.declaration.numberOfParams == 1 &&
                it.declaration.declaringType().qualifiedName != ITEM)
        }) {
            "Dynamic item name already has a source naming bridge: ${resolvedOwner.qualifiedName}"
        }
        val superCalls = returned.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "getDescriptionId" && it.arguments.isEmpty() && it.scope.orElse(null) is SuperExpr
        }
        val isBlockItem = resolvedOwner.allAncestors.any { it.qualifiedName == BLOCK_ITEM }
        if (superCalls.isNotEmpty()) {
            require(isBlockItem) {
                "Dynamic item name calls super.getDescriptionId() outside a BlockItem hierarchy: ${resolvedOwner.qualifiedName}"
            }
        }
        if (!isProvenTransport(owner, returned, isBlockItem, superCalls)) return null
        if (owners.isEmpty()) mixins.register(project, Neo2612GeneratedMixins.Mixin(
            name = "DynamicItemNameMixin",
            source = template("DynamicItemNameMixin").replace("@CONTRACT@", "$pkg.LegacyDynamicItemName"),
            target = ITEM,
            targetSource = "net/minecraft/world/item/Item.java",
            targetSourceSha256 = "ef86298f06ad1b1db649e668d1eedaa7a703a07f2cab154994f3df76086f6885",
            family = "legacy dynamic item names"
        ))
        owners.getOrPut(unit) { mutableListOf() } += owner
        return NamePlan(
            initial = { invocation, index ->
                constructorInitialExpression(owner, invocation, index, returned, isBlockItem, id)
            },
            rewrite = {
                superCalls.forEach { it.setScope(MethodCallExpr(ThisExpr(), "getBlock")) }
                method.setName(hook)
            }
        )
    }

    private fun isProvenTransport(
        owner: ClassOrInterfaceDeclaration,
        returned: Expression,
        isBlockItem: Boolean,
        superCalls: List<MethodCallExpr>
    ): Boolean {
        val directCtors = owner.constructors.filter { ctor ->
            (ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt)?.isThis != true
        }
        if (directCtors.isEmpty()) return false
        val instanceFields = owner.fields.filter { !it.isStatic }
            .flatMap { it.variables }.map { it.nameAsString }.toSet()
        val ctorsSafe = directCtors.all { ctor ->
            val paramNames = ctor.parameters.map { it.nameAsString }.toSet()
            val ctorInitializedFields = ctor.body.findAll(AssignExpr::class.java)
                .mapNotNull { assign ->
                    if (assign.operator != AssignExpr.Operator.ASSIGN) return@mapNotNull null
                    val target = assign.target
                    val fieldName = when {
                        target is FieldAccessExpr && target.scope is ThisExpr -> target.nameAsString
                        target is NameExpr && target.nameAsString in instanceFields && target.nameAsString !in paramNames ->
                            target.nameAsString
                        else -> null
                    } ?: return@mapNotNull null
                    val valueName = (assign.value as? NameExpr)?.nameAsString ?: return@mapNotNull null
                    fieldName.takeIf { it in instanceFields && valueName == it && valueName in paramNames }
                }
                .toSet()
            val badCall = returned.findAll(MethodCallExpr::class.java).any { call ->
                if (call.nameAsString == "getDescriptionId" && call.arguments.isEmpty() && call.scope.orElse(null) is SuperExpr) {
                    !isBlockItem
                } else {
                    call.scope.isEmpty || call.scope.orElse(null) is ThisExpr || call.scope.orElse(null) is SuperExpr
                }
            }
            if (badCall) return@all false
            val badThisField = returned.findAll(FieldAccessExpr::class.java).any { fa ->
                fa.scope is ThisExpr && fa.nameAsString !in ctorInitializedFields
            }
            if (badThisField) return@all false
            val bareNames = returned.findAll(NameExpr::class.java)
            val usesUnprovenField = bareNames.any { name ->
                name.nameAsString in instanceFields && name.nameAsString !in ctorInitializedFields
            }
            if (usesUnprovenField) return@all false
            returned.findAll(ThisExpr::class.java).all { t ->
                val fa = t.parentNode.orElse(null) as? FieldAccessExpr
                fa != null && fa.scope === t && fa.nameAsString in ctorInitializedFields
            } && returned.findAll(SuperExpr::class.java).all { s ->
                val mc = s.parentNode.orElse(null) as? MethodCallExpr
                mc != null && mc.scope.orElse(null) === s && mc.nameAsString == "getDescriptionId" && mc.arguments.isEmpty()
            }
        }
        if (ctorsSafe) return true
        return isBlockItem && superCalls.isNotEmpty() &&
            returned.findAll(com.github.javaparser.ast.expr.StringLiteralExpr::class.java).any { it.asString().startsWith("item.") }
    }

    private fun constructorInitialExpression(
        owner: ClassOrInterfaceDeclaration,
        invocation: ExplicitConstructorInvocationStmt,
        propertiesIndex: Int,
        returned: Expression,
        isBlockItem: Boolean,
        id: String
    ): Expression {
        val ctor = invocation.findAncestor(ConstructorDeclaration::class.java).orElse(null)
        val paramNames = ctor?.parameters?.map { it.nameAsString }.orEmpty().toSet()
        val copy = returned.clone()
        val blockArg = if (isBlockItem && invocation.arguments.isNotEmpty() && propertiesIndex != 0) {
            invocation.getArgument(0).clone()
        } else null
        var safe = true
        for (call in copy.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getDescriptionId" && call.arguments.isEmpty() && call.scope.orElse(null) is SuperExpr) {
                if (blockArg != null) call.setScope(blockArg.clone()) else safe = false
            } else if (call.scope.isEmpty || call.scope.orElse(null) is ThisExpr || call.scope.orElse(null) is SuperExpr) {
                safe = false
            }
        }
        val instanceFields = owner.fields.filter { !it.isStatic }.flatMap { it.variables }.map { it.nameAsString }.toSet()
        for (fa in copy.findAll(FieldAccessExpr::class.java)) {
            if (fa.scope is ThisExpr) {
                if (fa.nameAsString in paramNames) fa.replace(NameExpr(fa.nameAsString))
                else safe = false
            }
        }
        if (copy.findAll(ThisExpr::class.java).isNotEmpty() || copy.findAll(SuperExpr::class.java).isNotEmpty()) {
            safe = false
        }
        for (name in copy.findAll(NameExpr::class.java)) {
            if (name.nameAsString in instanceFields && name.nameAsString !in paramNames) safe = false
        }
        if (safe) return copy
        val properties = invocation.getArgument(propertiesIndex).clone()
        return StaticJavaParser.parseExpression("\"item.$id.\" + $properties.effectiveModel().getPath()")
    }

    fun lateActions(unit: CompilationUnit): List<() -> Unit> = owners[unit].orEmpty().map { owner ->
        { owner.addImplementedType(StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyDynamicItemName")); Unit }
    }

    fun printed(unit: CompilationUnit, text: String): String = owners[unit].orEmpty().fold(text) { current, owner ->
        Neo2612PrintedSource.classHeader(owner, current)
    }

    fun generated(): Map<Path, String> = if (owners.isEmpty()) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyDynamicItemName.java") to
            template("LegacyDynamicItemName").replace("@PACKAGE@", pkg)
    )

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }.replace("@HOOK@", hook)

    private companion object {
        const val ITEM = "net.minecraft.world.item.Item"
        const val BLOCK_ITEM = "net.minecraft.world.item.BlockItem"
    }
}

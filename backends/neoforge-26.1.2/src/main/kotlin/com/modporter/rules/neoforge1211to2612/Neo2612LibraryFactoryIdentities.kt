// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt

/**
 * Registrate queues each creator with a DeferredHolder for the same registration in AbstractRegistrate#accept.
 * Builder#get returns that holder without forcing its value. Use its key on the final properties returned by
 * the callback, matching the construction boundary used by 26.1.2 Items#register and Blocks#register.
 */
internal object Neo2612LibraryFactoryIdentities {
    private const val REGISTRATE = "com.tterrag.registrate"
    private const val BUILDER = "$REGISTRATE.builders.Builder"
    private const val ENTRY = "$REGISTRATE.util.entry.RegistryEntry"
    private const val FACTORY = "$REGISTRATE.util.nullness.NonNullFunction"
    private const val HOLDER = "net.neoforged.neoforge.registries.DeferredHolder"
    private const val REFLECTION = "net.neoforged.fml.util.ObfuscationReflectionHelper"
    private const val KEY_LOOKUP = "this.get().getKey()"
    private val propertyTypes = mapOf(
        "$REGISTRATE.builders.BlockBuilder" to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
        "$REGISTRATE.builders.ItemBuilder" to "net.minecraft.world.item.Item.Properties"
    )

    fun plan(unit: CompilationUnit): List<() -> Unit> = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().mapNotNull { owner ->
        val name = owner.fullyQualifiedName.orElse(null) ?: return@mapNotNull null
        val expectedProperties = propertyTypes[name] ?: return@mapNotNull null
        val method = owner.getMethodsByName("createEntry").singleOrNull { it.parameters.isEmpty() } ?: return@mapNotNull null
        val body = method.body.orElseThrow { IllegalArgumentException("$name#createEntry has no source body") }
        val result = (body.statements.lastOrNull() as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr
        require(!method.isStatic && result != null && result.nameAsString == "apply" && result.arguments.size == 1 &&
            body.findAll(ReturnStmt::class.java).size == 1) {
            "$name#createEntry does not return one direct properties factory call"
        }
        val field = (result.scope.orElse(null) as? NameExpr)?.resolve()
        require(field != null && field.isField && field.asField().declaringType().qualifiedName == name &&
            field.type.erasure().describe() == FACTORY) {
            "$name#createEntry has no source-owned Registrate factory: $result"
        }

        val argument = result.getArgument(0)
        if (argument is MethodCallExpr && argument.nameAsString == "setId" && argument.arguments.size == 1) {
            val writtenKey = argument.getArgument(0).toString()
            if (writtenKey == KEY_LOOKUP || body.findAll(VariableDeclarator::class.java).any {
                    it.nameAsString == writtenKey && it.initializer.map { value -> value.toString() }.orElse(null) == KEY_LOOKUP
                }) return@mapNotNull null
        }
        require(argument is NameExpr && argument.resolve().type.describe() == expectedProperties) {
            "$name#createEntry does not pass a local value of $expectedProperties: $result"
        }
        val getter = owner.resolve().allMethods.singleOrNull { usage ->
            usage.name == "get" && usage.noParams == 0 && usage.declaration.declaringType().qualifiedName == BUILDER &&
                usage.returnType().erasure().describe() == ENTRY
        }
        val sourceGetter = getter?.declaration?.toAst()?.orElse(null) as? MethodDeclaration
        val getBody = sourceGetter?.body?.orElse(null)?.statements?.singleOrNull() as? ReturnStmt
        val get = getBody?.expression?.orElse(null) as? MethodCallExpr
        val holder = getter?.returnType()?.asReferenceType()?.typeDeclaration?.orElse(null)
        val key = holder?.allMethods?.singleOrNull { usage ->
            usage.name == "getKey" && usage.noParams == 0 && usage.declaration.declaringType().qualifiedName == HOLDER &&
                usage.returnType().erasure().describe() == "net.minecraft.resources.ResourceKey"
        }
        require(get != null && get.nameAsString == "get" && get.scope.map { it.toString() }.orElse(null) == "getOwner()" &&
            get.arguments.map { it.toString() } == listOf("getName()", "getRegistryKey()") && key != null &&
            owner.getMethodsByName("get").none { it.parameters.isEmpty() }) {
            "$name#createEntry cannot read a key from the inherited Registrate holder"
        }
        val resetCalls = body.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "setPrivateValue" && it.arguments.lastOrNull()?.let { field ->
                field.isStringLiteralExpr && field.asStringLiteralExpr().asString() == "drops"
            } == true
        }
        val reset = resetCalls.singleOrNull()?.let { call ->
            val statement = call.parentNode.orElse(null) as? ExpressionStmt
            require(name.endsWith(".BlockBuilder") && statement?.parentNode?.orElse(null) === body && call.arguments.size == 4 &&
                call.resolve().declaringType().qualifiedName == REFLECTION &&
                (call.getArgument(0) as? ClassExpr)?.type?.resolve()?.describe() == expectedProperties &&
                call.getArgument(1).toString() == argument.toString() && call.getArgument(2).isNullLiteralExpr) {
                "$name#createEntry has a different source loot reset: $call"
            }
            requireNotNull(statement)
        }
        require(resetCalls.isEmpty() || reset != null) { "$name#createEntry has multiple source loot resets" }
        var id = KEY_LOOKUP
        if (reset != null) {
            val used = method.findAll(SimpleName::class.java).mapTo(mutableSetOf()) { it.identifier }
            id = generateSequence(0) { it + 1 }.map { suffix ->
                "modporterRegistrationKey" + if (suffix == 0) "" else suffix.toString()
            }.first { it !in used }
        }
        val identified = StaticJavaParser.parseExpression<Expression>("${argument.nameAsString}.setId($id)")
        val applyIdentity: () -> Unit = {
            if (reset != null) {
                // 1.21.1 null drops on the builder's fresh/copied properties selected blocks/<id>.
                // 26.1.2 effectiveDrops dereferences a DependantName, even with an explicit block id.
                // Use the public override at the old reset site so the normal callback can still replace it.
                val at = body.statements.indexOf(reset)
                check(at >= 0)
                val restore = StaticJavaParser.parseStatement(
                    "${argument.nameAsString}.overrideLootTable(java.util.Optional.of(net.minecraft.resources.ResourceKey.create(" +
                        "net.minecraft.core.registries.Registries.LOOT_TABLE, $id.identifier().withPrefix(\"blocks/\"))));"
                )
                check(reset.replace(restore))
                body.addStatement(at, StaticJavaParser.parseStatement("var $id = $KEY_LOOKUP;"))
                if (unit.findAll(SimpleName::class.java).none { it.identifier == "ObfuscationReflectionHelper" &&
                        it.findAncestor(com.github.javaparser.ast.ImportDeclaration::class.java).isEmpty }) {
                    unit.imports.filter { !it.isStatic && it.nameAsString == REFLECTION }.forEach { it.remove() }
                }
            }
            result.setArgument(0, identified)
        }
        applyIdentity
    }
}

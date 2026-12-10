package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt

/** A versioned delegating inventory increments its version only when a transfer changes its child. */
internal object Neo2612LegacyVersionedInventory {
    private const val MODIFIABLE = "net.neoforged.neoforge.items.IItemHandlerModifiable"
    private const val STACK = "net.minecraft.world.item.ItemStack"

    fun plan(type: ClassOrInterfaceDeclaration, supportPackage: () -> String): (() -> Unit)? {
        if (type.isInterface || type.isAbstract || type.extendedTypes.isNotEmpty()) return null
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(MODIFIABLE)) return null

        val instanceFields = type.fields.filterNot { it.isStatic }.flatMap { f -> f.variables.map { it to f } }
        val delegateField = instanceFields.singleOrNull { (v, _) ->
            runCatching { v.type.resolve().describe() == MODIFIABLE }.getOrDefault(false)
        }?.first?.nameAsString ?: return null

        val versionCandidates = instanceFields.filter { (v, _) -> v.type.asString() == "int" }
        val incrementMethod = type.methods.singleOrNull { m ->
            !m.isStatic && m.type.isVoidType && m.parameters.isEmpty() &&
                m.body.map { b ->
                    b.statements.size == 1 && (b.statements.single() as? ExpressionStmt)?.expression?.let { expr ->
                        (expr is UnaryExpr && expr.operator in setOf(UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.PREFIX_INCREMENT) &&
                            expr.expression is NameExpr) ||
                            (expr is AssignExpr && expr.operator == AssignExpr.Operator.PLUS)
                    } == true
                }.orElse(false)
        } ?: return null

        val unaryTarget = (incrementMethod.body.get().statements.single() as ExpressionStmt).expression.let { expr ->
            when (expr) {
                is UnaryExpr -> (expr.expression as? NameExpr)?.nameAsString
                is AssignExpr -> (expr.target as? NameExpr)?.nameAsString
                else -> null
            }
        } ?: return null
        val versionField = versionCandidates.singleOrNull { (v, _) -> v.nameAsString == unaryTarget }?.first?.nameAsString
            ?: return null

        val pureGetters = listOf(
            "getSlots" to emptyList(),
            "getSlotLimit" to listOf("int"),
            "isItemValid" to listOf("int", STACK),
            "getStackInSlot" to listOf("int")
        )
        for ((name, params) in pureGetters) {
            val m = type.getMethodsByName(name).singleOrNull() ?: return null
            if (m.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() } != params) return null
            val ret = (m.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr
                ?: return null
            if (ret.nameAsString != name || (ret.scope.orElse(null) as? NameExpr)?.nameAsString != delegateField) return null
        }

        val mutators = listOf("insertItem", "extractItem", "setStackInSlot")
        for (name in mutators) {
            val m = type.getMethodsByName(name).singleOrNull() ?: return null
            if (name == "setStackInSlot" && m.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() } != listOf("int", STACK)) {
                return null
            }
            val body = m.body.orElse(null) ?: return null
            val callsIncrement = body.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == incrementMethod.nameAsString && it.arguments.isEmpty() && it.scope.isEmpty
            }
            val delegates = body.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == name && (it.scope.orElse(null) as? NameExpr)?.nameAsString == delegateField
            }
            val hasFieldWrite = body.findAll(AssignExpr::class.java).any { assign ->
                val target = assign.target
                (target is NameExpr || (target is FieldAccessExpr && target.scope.isThisExpr))
            }
            if (!callsIncrement || !delegates || hasFieldWrite) return null
        }

        val pkg = supportPackage()
        val bridge = "$pkg.LegacyItemHandler"
        val journal = "$pkg.LegacyInventoryVersion"
        val className = type.nameAsString
        val incName = incrementMethod.nameAsString
        return {
            type.addImplementedType(bridge)
            type.addMember(StaticJavaParser.parseBodyDeclaration("""
                private final $journal modporterVersionJournal =
                    new $journal(() -> this.$versionField, value -> this.$versionField = value);
            """.trimIndent()))
            incrementMethod.body.orElseThrow().statements.addFirst(
                StaticJavaParser.parseStatement("this.modporterVersionJournal.beforeIncrement();"))
            for (name in mutators) {
                val condition = if (name == "setStackInSlot") "$journal.active()" else "!simulate && $journal.active()"
                type.getMethodsByName(name).single().body.orElseThrow().statements.addFirst(
                    StaticJavaParser.parseStatement("if ($condition) $bridge.nativeOf(this.modporterNativeInventory());"))
            }
            type.addMember(StaticJavaParser.parseBodyDeclaration("""
                private $bridge modporterNativeInventory() {
                    if (getClass() != $className.class || !($delegateField instanceof $bridge)) {
                        throw new IllegalArgumentException("Versioned inventory has no verified native delegate");
                    }
                    return ($bridge) $delegateField;
                }
            """.trimIndent()))
            for (name in listOf("insert", "extract")) {
                type.addMember(StaticJavaParser.parseBodyDeclaration("""
                    @Override
                    public int $name(int index, net.neoforged.neoforge.transfer.item.ItemResource resource,
                                      int amount, net.neoforged.neoforge.transfer.transaction.TransactionContext transaction) {
                        int changed = this.modporterNativeInventory().$name(index, resource, amount, transaction);
                        if (changed != 0) this.$incName();
                        return changed;
                    }
                """.trimIndent()))
            }
        }
    }
}

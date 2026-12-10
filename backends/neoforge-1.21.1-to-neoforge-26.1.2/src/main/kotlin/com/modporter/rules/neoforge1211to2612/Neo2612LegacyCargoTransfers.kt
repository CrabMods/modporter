package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr

/** Route cargo mutations through the child inventories, publishing the owner's version on root commit. */
internal object Neo2612LegacyCargoTransfers {
    private const val INV_WRAPPER = "net.neoforged.neoforge.items.wrapper.InvWrapper"
    private const val ATOMIC_INT = "java.util.concurrent.atomic.AtomicInteger"

    fun planExternalStorage(unit: CompilationUnit, pkg: String): (() -> Unit)? {
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val attachExternal = owner.getMethodsByName("attachExternal").singleOrNull()
        if (attachExternal != null) {
            val combined = attachExternal.findAll(ObjectCreationExpr::class.java).singleOrNull {
                !it.anonymousClassBody.isPresent && it.arguments.size == 1 &&
                    runCatching { it.type.resolve().describe() == Neo2612ItemHandlerProviders.COMBINED }.getOrDefault(false)
            } ?: return null
            val arg = combined.getArgument(0).clone()
            return {
                check(combined.replace(StaticJavaParser.parseExpression<ObjectCreationExpr>(
                    "new $pkg.LegacyCombinedItemHandler($arg)"
                )))
            }
        }
        val extra = owner.getMethodsByName("addExtraInventories").singleOrNull() ?: return null
        val attachment = extra.findAll(MethodCallExpr::class.java).singleOrNull { call ->
            call.nameAsString == "attachExternal" && call.arguments.size == 1 &&
                (call.getArgument(0) as? ObjectCreationExpr)?.let { arg ->
                    !arg.anonymousClassBody.isPresent && arg.arguments.size == 1 &&
                        runCatching { arg.type.resolve().describe() == INV_WRAPPER }.getOrDefault(false)
                } == true
        } ?: return null
        val containerArg = attachment.getArgument(0).asObjectCreationExpr().getArgument(0).clone()
        return {
            attachment.setArgument(0, StaticJavaParser.parseExpression("$pkg.LegacyItemHandler.wrapCartInventory($containerArg)"))
            unit.imports.removeIf { it.nameAsString == INV_WRAPPER }
        }
    }

    fun plan(type: ClassOrInterfaceDeclaration, bridge: String): (() -> Unit)? {
        if (type.isInterface) return null
        val outer = type.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val hasVersion = outer.fields.any { f ->
            !f.isStatic && f.variables.any { v ->
                v.nameAsString == "version" && runCatching { v.type.resolve().describe() == ATOMIC_INT }.getOrDefault(false)
            }
        }
        if (!hasVersion || outer.getMethodsByName("changeDetected").none { it.parameters.isEmpty() && it.type.isVoidType }) {
            return null
        }
        val extendsCombined = runCatching {
            type.resolve().allAncestors.any { it.qualifiedName == Neo2612ItemHandlerProviders.COMBINED }
        }.getOrDefault(false)
        if (!extendsCombined) return null

        val legacyUpdates = listOf("insertItem", "extractItem", "setStackInSlot").mapNotNull { name ->
            type.getMethodsByName(name).singleOrNull()?.findAll(MethodCallExpr::class.java)?.singleOrNull {
                it.nameAsString == "changeDetected" && it.scope.isEmpty && it.arguments.isEmpty()
            }
        }
        if (legacyUpdates.size != 3) return null

        return {
            for (update in legacyUpdates) {
                check(update.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> changeDetected())")))
            }
            for (operation in listOf("insert", "extract")) {
                type.addMember(StaticJavaParser.parseMethodDeclaration("""
                    @Override public int $operation(int slot, net.neoforged.neoforge.transfer.item.ItemResource resource,
                        int amount, net.neoforged.neoforge.transfer.transaction.TransactionContext transaction) {
                        int moved = super.$operation(slot, resource, amount, transaction);
                        if (moved > 0) $bridge.afterCommit(() -> changeDetected());
                        return moved;
                    }
                """.trimIndent()))
            }
        }
    }
}

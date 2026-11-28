package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr

/** Route cargo mutations through the child inventories, publishing the train's version on root commit. */
internal object Neo2612CreateCargoTransfers {
    const val TYPE = "com.simibubi.create.content.contraptions.minecart.TrainCargoManager.CargoInvWrapper"

    fun plan(type: ClassOrInterfaceDeclaration, bridge: String): () -> Unit {
        val legacyUpdates = listOf("insertItem", "extractItem", "setStackInSlot").map { name ->
            type.getMethodsByName(name).single().findAll(MethodCallExpr::class.java).single {
                it.nameAsString == "changeDetected" && it.scope.isEmpty && it.arguments.isEmpty()
            }
        }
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

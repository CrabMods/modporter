package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr

/** Route cargo mutations through the child inventories, publishing the train's version on root commit. */
internal object Neo2612CreateCargoTransfers {
    const val TYPE = "com.simibubi.create.content.contraptions.minecart.TrainCargoManager.CargoInvWrapper"
    private const val MANAGER = "com.simibubi.create.content.contraptions.MountedStorageManager"
    private const val CART = "com.simibubi.create.content.contraptions.mounted.MountedContraption"
    val storageOwners = setOf(MANAGER, CART)

    fun planExternalStorage(unit: CompilationUnit, pkg: String): () -> Unit {
        val owner = unit.getType(0)
        if (owner.fullyQualifiedName.orElseThrow() == MANAGER) {
            val combined = owner.getMethodsByName("attachExternal").single().findAll(ObjectCreationExpr::class.java)
                .single { it.toString() == "new CombinedInvWrapper(all)" }
            require(combined.type.resolve().describe() == Neo2612ItemHandlerProviders.COMBINED)
            return {
                check(combined.replace(StaticJavaParser.parseExpression<ObjectCreationExpr>(
                    "new $pkg.LegacyCombinedItemHandler(all)"
                )))
            }
        }
        val attachment = owner.getMethodsByName("addExtraInventories").single().findAll(MethodCallExpr::class.java)
            .single { it.toString() == "storage.attachExternal(new InvWrapper(container))" }
        val original = attachment.getArgument(0).asObjectCreationExpr()
        require(original.type.resolve().describe() == "net.neoforged.neoforge.items.wrapper.InvWrapper")
        return {
            attachment.setArgument(0, StaticJavaParser.parseExpression("$pkg.LegacyItemHandler.wrapCartInventory(container)"))
            check(unit.imports.single { it.nameAsString == "net.neoforged.neoforge.items.wrapper.InvWrapper" }.remove())
        }
    }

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

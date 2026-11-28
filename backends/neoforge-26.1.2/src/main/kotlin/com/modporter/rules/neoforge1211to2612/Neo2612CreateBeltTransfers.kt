package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt

/** A belt's segment handlers share a transport queue and the counts of stacks already on the belt. */
internal object Neo2612CreateBeltTransfers {
    private const val BELT = "com.simibubi.create.content.kinetics.belt.transport."
    private const val INVENTORY = BELT + "BeltInventory"
    private const val SEGMENT = BELT + "ItemHandlerBeltSegment"
    private const val TX = "net.neoforged.neoforge.transfer.transaction"
    private const val JOURNAL = "modporterJournalPendingTransfers"
    val sourceTypes = setOf(INVENTORY, SEGMENT)

    fun plan(type: ClassOrInterfaceDeclaration, owner: String, namespace: String): () -> Unit {
        if (owner == INVENTORY) return inventoryJournal(type)
        require(owner == SEGMENT)
        val bridge = "$namespace.LegacyItemHandler"
        val insert = type.getMethodsByName("insertItem").single()
        val addItem = insert.findAll(MethodCallExpr::class.java).single { it.nameAsString == "addItem" }
        val addStatement = addItem.parentNode.orElseThrow() as ExpressionStmt
        val insertion = addStatement.parentNode.orElseThrow() as BlockStmt
        require((insertion.parentNode.orElseThrow() as IfStmt).condition.toString() == "!simulate")
        val last = insertion.statements.takeLast(2)
        require(last.map { it.asExpressionStmt().expression.asMethodCallExpr().nameAsString } == listOf("setChanged", "sendData"))

        val extraction = type.getMethodsByName("extractItem").single().body.orElseThrow()
        val split = extraction.statements.single { statement ->
            val expression = (statement as? ExpressionStmt)?.expression
            expression?.isVariableDeclarationExpr == true &&
                expression.asVariableDeclarationExpr().variables.single().nameAsString == "extracted"
        }
        val notify = extraction.findAll(MethodCallExpr::class.java).single { it.nameAsString == "notifyUpdate" }
        require(extraction.findAll(IfStmt::class.java).any { it.condition.toString() == "!simulate" })

        return {
            type.addImplementedType(bridge)
            insertion.addStatement(insertion.statements.indexOf(addStatement),
                StaticJavaParser.parseStatement("this.beltInventory.$JOURNAL();"))
            val deferredPublish = StaticJavaParser.parseStatement("$bridge.afterCommit(() -> { ${last.joinToString(" ")} });")
            check(last.first().replace(deferredPublish))
            check(last.last().remove())
            extraction.addStatement(extraction.statements.indexOf(split),
                StaticJavaParser.parseStatement("if (!simulate) this.beltInventory.$JOURNAL();"))
            check(notify.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> beltInventory.belt.notifyUpdate())")))
        }
    }

    private fun inventoryJournal(type: ClassOrInterfaceDeclaration): () -> Unit = {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val state = parser.parseBodyDeclaration<RecordDeclaration>("""
            private record ModporterBeltTransfers(
                java.util.List<TransportedItemStack> added,
                java.util.List<TransportedItemStack> removed,
                java.util.Map<net.minecraft.world.item.ItemStack, Integer> counts
            ) {}
        """.trimIndent())
        check(state.isSuccessful) { state.problems.joinToString("\n") }
        type.addMember(state.result.orElseThrow())
        type.addMember(StaticJavaParser.parseBodyDeclaration("""
            private final $TX.SnapshotJournal<ModporterBeltTransfers> modporterPendingTransfers = new $TX.SnapshotJournal<>() {
                @Override protected ModporterBeltTransfers createSnapshot() {
                    java.util.Map<net.minecraft.world.item.ItemStack, Integer> counts = new java.util.IdentityHashMap<>();
                    for (TransportedItemStack transported : items) {
                        if (!transported.stack.isEmpty()) counts.put(transported.stack, transported.stack.getCount());
                    }
                    return new ModporterBeltTransfers(new java.util.ArrayList<>(toInsert), new java.util.ArrayList<>(toRemove), counts);
                }
                @Override protected void revertToSnapshot(ModporterBeltTransfers old) {
                    toInsert.clear();
                    toInsert.addAll(old.added());
                    toRemove.clear();
                    toRemove.addAll(old.removed());
                    old.counts().forEach(net.minecraft.world.item.ItemStack::setCount);
                }
            };
        """.trimIndent()))
        type.addMember(StaticJavaParser.parseMethodDeclaration("""
            @SuppressWarnings("deprecation")
            void $JOURNAL() {
                var transaction = $TX.Transaction.getCurrentOpenedTransaction();
                if (transaction != null) modporterPendingTransfers.updateSnapshots(transaction);
            }
        """.trimIndent()))
    }
}

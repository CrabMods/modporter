package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt

/** The deployer exposes its overflow and fake player's selected item through one handler. */
internal object Neo2612CreateDeployerTransfers {
    private const val DEPLOYER = "com.simibubi.create.content.kinetics.deployer."
    private const val HANDLER = DEPLOYER + "DeployerItemHandler"
    private const val BLOCK_ENTITY = DEPLOYER + "DeployerBlockEntity"
    private const val PLAYER = DEPLOYER + "DeployerFakePlayer"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val TX = "net.neoforged.neoforge.transfer.transaction"
    private const val MAIN_HAND = "net.minecraft.world.entity.EquipmentSlot.MAINHAND"
    val sourceTypes = setOf(HANDLER, BLOCK_ENTITY, PLAYER)

    fun plan(type: ClassOrInterfaceDeclaration, owner: String, namespace: String): () -> Unit = when (owner) {
        HANDLER -> handler(type, "$namespace.LegacyItemHandler")
        BLOCK_ENTITY -> overflow(type)
        PLAYER -> hand(type, "$namespace.LegacyItemHandler")
        else -> error("Unexpected deployer type $owner")
    }

    private fun handler(type: ClassOrInterfaceDeclaration, bridge: String): () -> Unit {
        val set = type.getMethodsByName("set").single()
        val equip = set.findAll(MethodCallExpr::class.java).single { it.nameAsString == "setItemInHand" }
        require(equip.scope.orElse(null)?.toString() == "player" && equip.arguments.size == 2)
        val extract = type.getMethodsByName("extractItem").single()
        val overflowSet = type.getMethodsByName("setStackInSlot").single().findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "set" && it.scope.orElse(null)?.toString() == "be.overflowItems"
        }.parentNode.orElseThrow() as ExpressionStmt
        val observers = listOf(set, extract).flatMap { method ->
            method.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString in setOf("setChanged", "sendData") && it.scope.orElse(null)?.toString() == "be"
            }
        }
        require(observers.size == 5)
        return {
            type.addImplementedType(bridge)
            check(equip.replace(StaticJavaParser.parseExpression<MethodCallExpr>("player.modporterSetTransferHand(stack)")))
            before(overflowSet, "be.modporterJournalOverflow();")
            before(localStatement(extract, "extracted"), "if (!simulate) be.modporterJournalOverflow();")
            before(localStatement(extract, "toReturn"), "player.modporterJournalHand();")
            for (observer in observers) {
                check(observer.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> $observer)")))
            }
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override public int insert(int slot, net.neoforged.neoforge.transfer.item.ItemResource resource,
                    int amount, $TX.TransactionContext transaction) {
                    if (player == null || be.getLevel() == null || be.getLevel().isClientSide()) return 0;
                    return $bridge.super.insert(slot, resource, amount, transaction);
                }
            """.trimIndent()))
        }
    }

    private fun localStatement(method: MethodDeclaration, name: String): ExpressionStmt =
        method.findAll(VariableDeclarator::class.java).single { it.nameAsString == name }
            .parentNode.orElseThrow().parentNode.orElseThrow() as ExpressionStmt

    private fun before(write: ExpressionStmt, source: String) {
        val block = write.parentNode.orElseThrow() as BlockStmt
        block.addStatement(block.statements.indexOf(write), StaticJavaParser.parseStatement(source))
    }

    private fun overflow(type: ClassOrInterfaceDeclaration): () -> Unit = {
        addRecord(type, """
            private record ModporterOverflow(java.util.List<$STACK> list,
                java.util.List<$STACK> entries, java.util.List<Integer> counts) {}
        """.trimIndent())
        type.addMember(StaticJavaParser.parseBodyDeclaration("""
            private final $TX.SnapshotJournal<ModporterOverflow> modporterOverflowJournal = new $TX.SnapshotJournal<>() {
                @Override protected ModporterOverflow createSnapshot() {
                    return new ModporterOverflow(overflowItems, new java.util.ArrayList<>(overflowItems),
                        overflowItems.stream().map($STACK::getCount).toList());
                }
                @Override protected void revertToSnapshot(ModporterOverflow saved) {
                    overflowItems = saved.list();
                    overflowItems.clear();
                    overflowItems.addAll(saved.entries());
                    for (int index = 0; index < overflowItems.size(); index++) {
                        $STACK entry = overflowItems.get(index);
                        if (entry != $STACK.EMPTY) entry.setCount(saved.counts().get(index));
                    }
                }
            };
        """.trimIndent()))
        type.addMember(StaticJavaParser.parseMethodDeclaration("""
            @SuppressWarnings("deprecation")
            void modporterJournalOverflow() {
                var transaction = $TX.Transaction.getCurrentOpenedTransaction();
                if (transaction != null) modporterOverflowJournal.updateSnapshots(transaction);
            }
        """.trimIndent()))
    }

    private fun hand(type: ClassOrInterfaceDeclaration, bridge: String): () -> Unit = {
        addRecord(type, "private record ModporterHand($STACK stack, int count) {}")
        type.addMember(StaticJavaParser.parseBodyDeclaration("""
            private final java.util.Map<Integer, $TX.SnapshotJournal<ModporterHand>> modporterHandJournals = new java.util.HashMap<>();
        """.trimIndent()))
        type.addMember(StaticJavaParser.parseMethodDeclaration("""
            @SuppressWarnings("deprecation")
            void modporterJournalHand() {
                var transaction = $TX.Transaction.getCurrentOpenedTransaction();
                if (transaction == null) return;
                int slot = getInventory().getSelectedSlot();
                modporterHandJournals.computeIfAbsent(slot, index -> new $TX.SnapshotJournal<ModporterHand>() {
                    @Override protected ModporterHand createSnapshot() {
                        $STACK previous = getInventory().getItem(index);
                        return new ModporterHand(previous, previous.getCount());
                    }
                    @Override protected void revertToSnapshot(ModporterHand saved) {
                        if (saved.stack() != $STACK.EMPTY) saved.stack().setCount(saved.count());
                        getInventory().setItem(index, saved.stack());
                    }
                }).updateSnapshots(transaction);
            }
        """.trimIndent()))
        type.addMember(StaticJavaParser.parseMethodDeclaration("""
            @SuppressWarnings("deprecation")
            void modporterSetTransferHand($STACK stack) {
                if ($TX.Transaction.getCurrentOpenedTransaction() == null) {
                    setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, stack);
                    return;
                }
                modporterJournalHand();
                $STACK previous = getMainHandItem().copy();
                $STACK equipped = stack.copy();
                setItemSlot($MAIN_HAND, stack, true);
                $bridge.afterCommit(() -> onEquipItem($MAIN_HAND, previous, equipped));
            }
        """.trimIndent()))
    }

    private fun addRecord(type: ClassOrInterfaceDeclaration, source: String) {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val record = parser.parseBodyDeclaration<RecordDeclaration>(source)
        check(record.isSuccessful) { record.problems.joinToString("\n") }
        type.addMember(record.result.orElseThrow())
    }
}

package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt

/** Chute and drain handlers journal their backing slot on the owner and only publish after a root commit. */
internal object Neo2612CreateItemSlotTransfers {
    private const val CHUTE = "com.simibubi.create.content.logistics.chute."
    private const val HANDLER = CHUTE + "ChuteItemHandler"
    private const val BLOCK_ENTITY = CHUTE + "ChuteBlockEntity"
    private const val DRAIN = "com.simibubi.create.content.fluids.drain."
    private const val DRAIN_HANDLER = DRAIN + "ItemDrainItemHandler"
    private const val DRAIN_ENTITY = DRAIN + "ItemDrainBlockEntity"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val TRANSPORTED = "com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack"
    private const val TX = "net.neoforged.neoforge.transfer.transaction"
    private const val TRANSFER = "modporterSetTransferItem"
    val sourceTypes = setOf(HANDLER, BLOCK_ENTITY, DRAIN_HANDLER, DRAIN_ENTITY)

    fun plan(type: ClassOrInterfaceDeclaration, owner: String, namespace: String): () -> Unit {
        val bridge = "$namespace.LegacyItemHandler"
        if (owner == DRAIN_ENTITY) return drainJournal(type)
        if (owner == DRAIN_HANDLER) return drainHandler(type, bridge)
        if (owner == HANDLER) {
            val writes = listOf("insertItem", "extractItem").map { name ->
                type.getMethodsByName(name).single().findAll(MethodCallExpr::class.java).single { call ->
                    call.nameAsString == "setItem" && call.scope.orElseThrow().toString() == "blockEntity" &&
                        call.arguments.size == 1 && call.resolve().declaringType().qualifiedName == BLOCK_ENTITY
                }
            }
            return {
                type.addImplementedType(bridge)
                writes.forEach { it.setName(TRANSFER) }
            }
        }
        require(owner == BLOCK_ENTITY && type.getMethodsByName(TRANSFER).isEmpty())
        return {
            type.addMember(StaticJavaParser.parseBodyDeclaration("""
                private final $TX.SnapshotJournal<$STACK> modporterItemJournal = new $TX.SnapshotJournal<>() {
                    @Override protected $STACK createSnapshot() { return ChuteBlockEntity.this.item; }
                    @Override protected void revertToSnapshot($STACK original) { ChuteBlockEntity.this.item = original; }
                };
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @SuppressWarnings("deprecation")
                void $TRANSFER($STACK stack) {
                    var transaction = $TX.Transaction.getCurrentOpenedTransaction();
                    if (transaction == null) {
                        setItem(stack);
                        return;
                    }
                    float insertionPos = getItemMotion() < 0 ? 1 : 0;
                    modporterItemJournal.updateSnapshots(transaction);
                    item = stack;
                    $bridge.afterCommit(() -> {
                        itemPosition.startWithValue(insertionPos);
                        invVersionTracker.reset();
                        if (!level.isClientSide()) {
                            notifyUpdate();
                            award(AllAdvancements.CHUTE);
                        }
                    });
                }
            """.trimIndent()))
        }
    }

    private fun drainJournal(type: ClassOrInterfaceDeclaration): () -> Unit = {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val record = parser.parseBodyDeclaration<RecordDeclaration>(
            "private record ModporterHeldItem($TRANSPORTED held, $STACK stack) {}"
        )
        check(record.isSuccessful) { record.problems.joinToString("\n") }
        type.addMember(record.result.orElseThrow())
        type.addMember(StaticJavaParser.parseBodyDeclaration("""
            private final $TX.SnapshotJournal<ModporterHeldItem> modporterItemJournal = new $TX.SnapshotJournal<>() {
                @Override protected ModporterHeldItem createSnapshot() {
                    var held = ItemDrainBlockEntity.this.heldItem;
                    return new ModporterHeldItem(held, held == null ? null : held.stack);
                }
                @Override protected void revertToSnapshot(ModporterHeldItem old) {
                    ItemDrainBlockEntity.this.heldItem = old.held();
                    if (old.held() != null) old.held().stack = old.stack();
                }
            };
        """.trimIndent()))
        type.addMember(StaticJavaParser.parseMethodDeclaration("""
            @SuppressWarnings("deprecation")
            void modporterJournalHeldItem() {
                var transaction = $TX.Transaction.getCurrentOpenedTransaction();
                if (transaction != null) modporterItemJournal.updateSnapshots(transaction);
            }
        """.trimIndent()))
    }

    private fun drainHandler(type: ClassOrInterfaceDeclaration, bridge: String): () -> Unit {
        val mutators = listOf("insertItem", "extractItem").map { name ->
            val method = type.getMethodsByName(name).single()
            val branch = method.findAll(IfStmt::class.java).single { it.condition.toString() == "!simulate" }
            val body = branch.thenStmt as BlockStmt
            val notify = body.findAll(MethodCallExpr::class.java).single {
                it.nameAsString == "notifyUpdate" && it.scope.orElseThrow().toString() == "blockEntity" && it.arguments.isEmpty()
            }
            body to notify
        }
        return {
            type.addImplementedType(bridge)
            for ((body, notify) in mutators) {
                body.addStatement(0, StaticJavaParser.parseStatement("blockEntity.modporterJournalHeldItem();"))
                check(notify.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> blockEntity.notifyUpdate())")))
            }
        }
    }
}

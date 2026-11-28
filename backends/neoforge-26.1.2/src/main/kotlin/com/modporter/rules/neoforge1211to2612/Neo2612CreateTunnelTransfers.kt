package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.RecordDeclaration

/** The tunnel owns distribution state and delegates extraction to the belt underneath it. */
internal object Neo2612CreateTunnelTransfers {
    private const val TUNNEL = "com.simibubi.create.content.logistics.tunnel."
    private const val ENTITY = TUNNEL + "BrassTunnelBlockEntity"
    private const val HANDLER = TUNNEL + "BrassTunnelItemHandler"
    private const val TX = "net.neoforged.neoforge.transfer.transaction"
    private const val ITEM = "net.neoforged.neoforge.transfer.item.ItemResource"
    val sourceTypes = setOf(ENTITY, HANDLER)

    fun plan(type: ClassOrInterfaceDeclaration, owner: String, namespace: String): () -> Unit {
        val bridge = "$namespace.LegacyItemHandler"
        if (owner == ENTITY) return journalDistribution(type, bridge)
        require(owner == HANDLER)

        return {
            type.addImplementedType(bridge)
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override public int insert(int slot, $ITEM resource, int amount, $TX.TransactionContext transaction) {
                    if (blockEntity.hasDistributionBehaviour()) return $bridge.super.insert(slot, resource, amount, transaction);
                    if (amount < 0) throw new IllegalArgumentException("Negative insert amount");
                    if (amount == 0 || resource.isEmpty()) return 0;
                    var belt = $bridge.nativeOf(blockEntity.getBeltCapability().orElse(null));
                    return belt == null ? 0 : belt.insert(slot, resource, amount, transaction);
                }
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override public int extract(int slot, $ITEM resource, int amount, $TX.TransactionContext transaction) {
                    if (amount < 0) throw new IllegalArgumentException("Negative extract amount");
                    if (amount == 0 || resource.isEmpty()) return 0;
                    var belt = $bridge.nativeOf(blockEntity.getBeltCapability().orElse(null));
                    return belt == null ? 0 : belt.extract(slot, resource, amount, transaction);
                }
            """.trimIndent()))
        }
    }

    private fun journalDistribution(type: ClassOrInterfaceDeclaration, bridge: String): () -> Unit {
        val setter = type.getMethodsByName("setStackToDistribute").single().body.orElseThrow()
        val first = setter.statements.first()
        val notifications = setter.statements.takeLast(2)
        require(first.toString() == "stackToDistribute = stack;")
        require(notifications.map { it.toString() } == listOf("sendData();", "setChanged();"))

        return {
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
            val state = parser.parseBodyDeclaration<RecordDeclaration>("""
                private record ModporterTunnelState(ItemStack stack, Direction enteredFrom, float progress, boolean arrived) {}
            """.trimIndent())
            check(state.isSuccessful) { state.problems.joinToString("\n") }
            type.addMember(state.result.orElseThrow())
            type.addMember(StaticJavaParser.parseBodyDeclaration("""
                private final $TX.SnapshotJournal<ModporterTunnelState> modporterTunnelJournal = new $TX.SnapshotJournal<>() {
                    @Override protected ModporterTunnelState createSnapshot() {
                        return new ModporterTunnelState(stackToDistribute, stackEnteredFrom, distributionProgress, newItemArrived);
                    }
                    @Override protected void revertToSnapshot(ModporterTunnelState saved) {
                        stackToDistribute = saved.stack();
                        stackEnteredFrom = saved.enteredFrom();
                        distributionProgress = saved.progress();
                        newItemArrived = saved.arrived();
                    }
                };
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @SuppressWarnings("deprecation")
                private void modporterJournalTunnel() {
                    var transaction = $TX.Transaction.getCurrentOpenedTransaction();
                    if (transaction != null) modporterTunnelJournal.updateSnapshots(transaction);
                }
            """.trimIndent()))
            setter.addStatement(0, StaticJavaParser.parseStatement("modporterJournalTunnel();"))
            check(notifications.first().replace(StaticJavaParser.parseStatement(
                "$bridge.afterCommit(() -> { sendData(); setChanged(); });"
            )))
            check(notifications.last().remove())
        }
    }
}

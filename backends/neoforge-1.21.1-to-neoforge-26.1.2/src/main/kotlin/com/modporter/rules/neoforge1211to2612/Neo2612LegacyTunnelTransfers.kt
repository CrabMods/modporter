package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.RecordDeclaration

/** A distribution tunnel owns distribution state and delegates extraction to the belt underneath it. */
internal object Neo2612LegacyTunnelTransfers {
    private const val HANDLER = "net.neoforged.neoforge.items.IItemHandler"
    private const val BLOCK_ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val DIRECTION = "net.minecraft.core.Direction"
    private const val TX = "net.neoforged.neoforge.transfer.transaction"
    private const val ITEM = "net.neoforged.neoforge.transfer.item.ItemResource"

    fun plan(type: ClassOrInterfaceDeclaration, namespace: String): (() -> Unit)? {
        if (type.isInterface) return null
        val bridge = "$namespace.LegacyItemHandler"
        if (isTunnelBlockEntity(type)) return journalDistribution(type, bridge)
        if (isTunnelHandler(type)) return tunnelHandler(type, bridge)
        return null
    }

    private fun isTunnelBlockEntity(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.getMethodsByName("modporterJournalTunnel").isNotEmpty()) return false
        val isBe = runCatching { type.resolve().allAncestors.any { it.qualifiedName == BLOCK_ENTITY } }.getOrDefault(false)
        if (!isBe) return false
        val hasStack = type.getFieldByName("stackToDistribute").map {
            !it.isStatic && runCatching { it.getVariable(0).type.resolve().describe() == STACK }.getOrDefault(false)
        }.orElse(false)
        val hasDir = type.getFieldByName("stackEnteredFrom").map {
            !it.isStatic && runCatching { it.getVariable(0).type.resolve().describe() == DIRECTION }.getOrDefault(false)
        }.orElse(false)
        val hasProgress = type.getFieldByName("distributionProgress").map { !it.isStatic && it.getVariable(0).type.asString() == "float" }.orElse(false)
        val hasArrived = type.getFieldByName("newItemArrived").map { !it.isStatic && it.getVariable(0).type.asString() == "boolean" }.orElse(false)
        return hasStack && hasDir && hasProgress && hasArrived &&
            type.getMethodsByName("hasDistributionBehaviour").isNotEmpty() &&
            type.getMethodsByName("getBeltCapability").isNotEmpty() &&
            type.getMethodsByName("setStackToDistribute").size == 1
    }

    private fun isTunnelHandler(type: ClassOrInterfaceDeclaration): Boolean {
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(HANDLER)) return false
        val beField = type.getFieldByName("blockEntity").orElse(null) ?: return false
        val validBe = runCatching {
            val decl = beField.getVariable(0).type.resolve().asReferenceType().typeDeclaration.orElse(null)
                ?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
            decl != null && isTunnelBlockEntity(decl)
        }.getOrDefault(false)
        return validBe && type.getMethodsByName("insertItem").size == 1 && type.getMethodsByName("extractItem").size == 1
    }

    private fun tunnelHandler(type: ClassOrInterfaceDeclaration, bridge: String): () -> Unit = {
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

    private fun journalDistribution(type: ClassOrInterfaceDeclaration, bridge: String): (() -> Unit)? {
        val setter = type.getMethodsByName("setStackToDistribute").single().body.orElse(null) ?: return null
        val first = setter.statements.firstOrNull() ?: return null
        val notifications = setter.statements.takeLast(2)
        if (first.toString() != "stackToDistribute = stack;" ||
            notifications.map { it.toString() } != listOf("sendData();", "setChanged();")) return null

        return {
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
            val state = parser.parseBodyDeclaration<RecordDeclaration>("""
                private record ModporterTunnelState($STACK stack, $DIRECTION enteredFrom, float progress, boolean arrived) {}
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

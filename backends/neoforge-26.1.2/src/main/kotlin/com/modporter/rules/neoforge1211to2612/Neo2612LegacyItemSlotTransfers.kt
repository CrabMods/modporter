package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt

/** Single-slot and drain handlers journal their backing slot on the owner and only publish after a root commit. */
internal object Neo2612LegacyItemSlotTransfers {
    private const val HANDLER = "net.neoforged.neoforge.items.IItemHandler"
    private const val BLOCK_ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val TX = "net.neoforged.neoforge.transfer.transaction"
    private const val TRANSFER = "modporterSetTransferItem"

    fun plan(type: ClassOrInterfaceDeclaration, namespace: String): (() -> Unit)? {
        if (type.isInterface) return null
        val bridge = "$namespace.LegacyItemHandler"
        return when {
            isSingleSlotBlockEntity(type) -> slotJournal(type, bridge)
            isSingleSlotHandler(type) -> slotHandler(type, bridge)
            isDrainBlockEntity(type) -> drainJournal(type)
            isDrainHandler(type) -> drainHandler(type, bridge)
            else -> null
        }
    }

    private fun isSingleSlotBlockEntity(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.getMethodsByName(TRANSFER).isNotEmpty()) return false
        val isBe = runCatching { type.resolve().allAncestors.any { it.qualifiedName == BLOCK_ENTITY } }.getOrDefault(false)
        if (!isBe) return false
        val hasItem = type.getFieldByName("item").map {
            !it.isStatic && runCatching { it.getVariable(0).type.resolve().describe() == STACK }.getOrDefault(false)
        }.orElse(false)
        return hasItem && type.getFieldByName("itemPosition").isPresent &&
            type.getFieldByName("invVersionTracker").isPresent &&
            type.getMethodsByName("getItemMotion").isNotEmpty() &&
            type.getMethodsByName("setItem").any { m ->
                m.parameters.size == 1 && runCatching { m.getParameter(0).type.resolve().describe() == STACK }.getOrDefault(false)
            }
    }

    private fun isSingleSlotHandler(type: ClassOrInterfaceDeclaration): Boolean {
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(HANDLER)) return false
        val beField = type.getFieldByName("blockEntity").orElse(null) ?: return false
        val validBe = runCatching {
            val decl = beField.getVariable(0).type.resolve().asReferenceType().typeDeclaration.orElse(null)
                ?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
            decl != null && isSingleSlotBlockEntity(decl)
        }.getOrDefault(false)
        if (!validBe) return false
        return listOf("insertItem", "extractItem").all { name ->
            type.getMethodsByName(name).singleOrNull()?.findAll(MethodCallExpr::class.java)?.count { call ->
                call.nameAsString == "setItem" && call.scope.orElse(null)?.toString() == "blockEntity" && call.arguments.size == 1
            } == 1
        }
    }

    private fun isDrainBlockEntity(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.getMethodsByName("modporterJournalHeldItem").isNotEmpty()) return false
        val isBe = runCatching { type.resolve().allAncestors.any { it.qualifiedName == BLOCK_ENTITY } }.getOrDefault(false)
        if (!isBe) return false
        val heldField = type.getFieldByName("heldItem").orElse(null) ?: return false
        if (heldField.isStatic) return false
        val hasStackField = runCatching {
            val decl = heldField.getVariable(0).type.resolve().asReferenceType().typeDeclaration.orElse(null)
                ?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
            decl?.getFieldByName("stack")?.map { f ->
                runCatching { f.getVariable(0).type.resolve().describe() == STACK }.getOrDefault(false)
            }?.orElse(false) == true
        }.getOrDefault(false)
        return hasStackField && type.getFieldByName("processingTicks").isPresent &&
            type.getMethodsByName("getHeldItemStack").isNotEmpty()
    }

    private fun isDrainHandler(type: ClassOrInterfaceDeclaration): Boolean {
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(HANDLER)) return false
        val beField = type.getFieldByName("blockEntity").orElse(null) ?: return false
        val validBe = runCatching {
            val decl = beField.getVariable(0).type.resolve().asReferenceType().typeDeclaration.orElse(null)
                ?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
            decl != null && isDrainBlockEntity(decl)
        }.getOrDefault(false)
        return validBe && listOf("insertItem", "extractItem").all { name ->
            val m = type.getMethodsByName(name).singleOrNull() ?: return@all false
            val branch = m.findAll(IfStmt::class.java).singleOrNull { it.condition.toString() == "!simulate" }
            val body = branch?.thenStmt as? BlockStmt ?: return@all false
            body.findAll(MethodCallExpr::class.java).count {
                it.nameAsString == "notifyUpdate" && it.scope.orElse(null)?.toString() == "blockEntity" && it.arguments.isEmpty()
            } == 1
        }
    }

    private fun slotHandler(type: ClassOrInterfaceDeclaration, bridge: String): () -> Unit {
        val writes = listOf("insertItem", "extractItem").map { name ->
            type.getMethodsByName(name).single().findAll(MethodCallExpr::class.java).single { call ->
                call.nameAsString == "setItem" && call.scope.orElseThrow().toString() == "blockEntity" && call.arguments.size == 1
            }
        }
        return {
            type.addImplementedType(bridge)
            writes.forEach { it.setName(TRANSFER) }
        }
    }

    private fun slotJournal(type: ClassOrInterfaceDeclaration, bridge: String): () -> Unit {
        val setItem = type.getMethodsByName("setItem").single {
            it.parameters.size == 1 && runCatching { it.getParameter(0).type.resolve().describe() == STACK }.getOrDefault(false)
        }
        val awardCall = setItem.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "award" }
        val awardStatement = awardCall?.let { "\n                            $it;" }.orEmpty()
        val className = type.nameAsString
        return {
            type.addMember(StaticJavaParser.parseBodyDeclaration("""
                private final $TX.SnapshotJournal<$STACK> modporterItemJournal = new $TX.SnapshotJournal<>() {
                    @Override protected $STACK createSnapshot() { return $className.this.item; }
                    @Override protected void revertToSnapshot($STACK original) { $className.this.item = original; }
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
                            notifyUpdate();$awardStatement
                        }
                    });
                }
            """.trimIndent()))
        }
    }

    private fun drainJournal(type: ClassOrInterfaceDeclaration): () -> Unit {
        val className = type.nameAsString
        val heldTypeName = type.getFieldByName("heldItem").orElseThrow().getVariable(0).type.asString()
        return {
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
            val record = parser.parseBodyDeclaration<RecordDeclaration>(
                "private record ModporterHeldItem($heldTypeName held, $STACK stack) {}"
            )
            check(record.isSuccessful) { record.problems.joinToString("\n") }
            type.addMember(record.result.orElseThrow())
            type.addMember(StaticJavaParser.parseBodyDeclaration("""
                private final $TX.SnapshotJournal<ModporterHeldItem> modporterItemJournal = new $TX.SnapshotJournal<>() {
                    @Override protected ModporterHeldItem createSnapshot() {
                        var held = $className.this.heldItem;
                        return new ModporterHeldItem(held, held == null ? null : held.stack);
                    }
                    @Override protected void revertToSnapshot(ModporterHeldItem old) {
                        $className.this.heldItem = old.held();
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

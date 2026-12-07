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
internal object Neo2612LegacyBeltTransfers {
    private const val HANDLER = "net.neoforged.neoforge.items.IItemHandler"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val TX = "net.neoforged.neoforge.transfer.transaction"
    private const val JOURNAL = "modporterJournalPendingTransfers"

    fun plan(type: ClassOrInterfaceDeclaration, namespace: String): (() -> Unit)? {
        if (type.isInterface) return null
        if (isBeltInventory(type)) return inventoryJournal(type)
        if (!isBeltSegmentHandler(type)) return null

        val invField = type.fields.singleOrNull { field ->
            !field.isStatic && field.variables.size == 1 &&
                runCatching {
                    val decl = field.getVariable(0).type.resolve().asReferenceType().typeDeclaration.orElse(null)
                        ?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
                    decl != null && isBeltInventory(decl)
                }.getOrDefault(false)
        }?.variables?.single()?.nameAsString ?: return null

        val invType = type.fields.single { it.variables.single().nameAsString == invField }
            .getVariable(0).type.resolve().asReferenceType().typeDeclaration.orElseThrow()
            .toAst().orElseThrow() as ClassOrInterfaceDeclaration
        val beltField = invType.fields.singleOrNull { field ->
            !field.isStatic && field.variables.size == 1 &&
                field.getVariable(0).type.asString().endsWith("BeltBlockEntity")
        }?.variables?.single()?.nameAsString ?: "belt"

        val bridge = "$namespace.LegacyItemHandler"
        val insert = type.getMethodsByName("insertItem").singleOrNull() ?: return null
        val addItem = insert.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "addItem" } ?: return null
        val addStatement = addItem.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val insertion = addStatement.parentNode.orElse(null) as? BlockStmt ?: return null
        if ((insertion.parentNode.orElse(null) as? IfStmt)?.condition?.toString() != "!simulate") return null
        val last = insertion.statements.takeLast(2)
        if (last.size != 2 || last.mapNotNull {
                (it as? ExpressionStmt)?.expression?.let { expr -> (expr as? MethodCallExpr)?.nameAsString }
            } != listOf("setChanged", "sendData")) return null

        val extraction = type.getMethodsByName("extractItem").singleOrNull()?.body?.orElse(null) ?: return null
        val split = extraction.statements.singleOrNull { statement ->
            val expression = (statement as? ExpressionStmt)?.expression
            expression?.isVariableDeclarationExpr == true &&
                expression.asVariableDeclarationExpr().variables.singleOrNull()?.nameAsString == "extracted"
        } ?: return null
        val notify = extraction.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "notifyUpdate" } ?: return null
        if (extraction.findAll(IfStmt::class.java).none { it.condition.toString() == "!simulate" }) return null

        return {
            type.addImplementedType(bridge)
            insertion.addStatement(insertion.statements.indexOf(addStatement),
                StaticJavaParser.parseStatement("this.$invField.$JOURNAL();"))
            val deferredPublish = StaticJavaParser.parseStatement("$bridge.afterCommit(() -> { ${last.joinToString(" ")} });")
            check(last.first().replace(deferredPublish))
            check(last.last().remove())
            extraction.addStatement(extraction.statements.indexOf(split),
                StaticJavaParser.parseStatement("if (!simulate) this.$invField.$JOURNAL();"))
            check(notify.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> $invField.$beltField.notifyUpdate())")))
        }
    }

    private fun isBeltInventory(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.isInterface || type.getFieldByName("modporterPendingTransfers").isPresent) return false
        val itemsField = type.getFieldByName("items").orElse(null) ?: return false
        val toInsertField = type.getFieldByName("toInsert").orElse(null) ?: return false
        val toRemoveField = type.getFieldByName("toRemove").orElse(null) ?: return false
        if (itemsField.isStatic || toInsertField.isStatic || toRemoveField.isStatic) return false
        val elemType = runCatching {
            itemsField.getVariable(0).type.resolve().asReferenceType()
                .takeIf { it.qualifiedName == "java.util.List" }
                ?.typeParametersValues()?.singleOrNull()?.asReferenceType()
        }.getOrNull() ?: return false
        if (runCatching { toInsertField.getVariable(0).type.resolve().asReferenceType().typeParametersValues().singleOrNull()?.asReferenceType()?.qualifiedName }.getOrNull() != elemType.qualifiedName) return false
        if (runCatching { toRemoveField.getVariable(0).type.resolve().asReferenceType().typeParametersValues().singleOrNull()?.asReferenceType()?.qualifiedName }.getOrNull() != elemType.qualifiedName) return false
        val elemDecl = elemType.typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        val hasStackField = elemDecl.getFieldByName("stack").map { f ->
            !f.isStatic && !f.isFinal && runCatching { f.getVariable(0).type.resolve().describe() == STACK }.getOrDefault(false)
        }.orElse(false)
        return hasStackField && type.getMethodsByName("addItem").isNotEmpty() && type.getMethodsByName("getStackAtOffset").isNotEmpty()
    }

    private fun isBeltSegmentHandler(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.isInterface || type.extendedTypes.isNotEmpty()) return false
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(HANDLER)) return false
        return type.getMethodsByName("insertItem").size == 1 && type.getMethodsByName("extractItem").size == 1
    }

    private fun inventoryJournal(type: ClassOrInterfaceDeclaration): () -> Unit {
        val elemTypeName = type.getFieldByName("items").orElseThrow().getVariable(0).type
            .asClassOrInterfaceType().typeArguments.orElseThrow().single().toString()
        return {
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
            val state = parser.parseBodyDeclaration<RecordDeclaration>("""
                private record ModporterBeltTransfers(
                    java.util.List<$elemTypeName> added,
                    java.util.List<$elemTypeName> removed,
                    java.util.Map<$STACK, Integer> counts
                ) {}
            """.trimIndent())
            check(state.isSuccessful) { state.problems.joinToString("\n") }
            type.addMember(state.result.orElseThrow())
            type.addMember(StaticJavaParser.parseBodyDeclaration("""
                private final $TX.SnapshotJournal<ModporterBeltTransfers> modporterPendingTransfers = new $TX.SnapshotJournal<>() {
                    @Override protected ModporterBeltTransfers createSnapshot() {
                        java.util.Map<$STACK, Integer> counts = new java.util.IdentityHashMap<>();
                        for ($elemTypeName transported : items) {
                            if (!transported.stack.isEmpty()) counts.put(transported.stack, transported.stack.getCount());
                        }
                        return new ModporterBeltTransfers(new java.util.ArrayList<>(toInsert), new java.util.ArrayList<>(toRemove), counts);
                    }
                    @Override protected void revertToSnapshot(ModporterBeltTransfers old) {
                        toInsert.clear();
                        toInsert.addAll(old.added());
                        toRemove.clear();
                        toRemove.addAll(old.removed());
                        old.counts().forEach($STACK::setCount);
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
}

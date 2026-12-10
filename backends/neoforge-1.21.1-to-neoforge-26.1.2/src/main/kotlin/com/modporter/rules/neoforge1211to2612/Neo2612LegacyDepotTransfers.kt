package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt

/** A depot's held item and queued arrivals are owned by the behavior. Its processing output already has a journal. */
internal object Neo2612LegacyDepotTransfers {
    private const val HANDLER = "net.neoforged.neoforge.items.IItemHandler"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val TX = "net.neoforged.neoforge.transfer.transaction"
    private const val JOURNAL = "modporterJournalDepot"

    fun plan(type: ClassOrInterfaceDeclaration, namespace: String): (() -> Unit)? {
        if (type.isInterface) return null
        val bridge = "$namespace.LegacyItemHandler"
        return when {
            isDepotBehaviour(type) -> behaviour(type, bridge)
            isDepotItemHandler(type) -> handler(type, bridge)
            isAutoScheduleStation(type) -> station(type)
            else -> null
        }
    }

    private fun isDepotBehaviour(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.getMethodsByName(JOURNAL).isNotEmpty()) return false
        val heldField = type.getFieldByName("heldItem").orElse(null) ?: return false
        val incomingField = type.getFieldByName("incoming").orElse(null) ?: return false
        val callbackField = type.getFieldByName("onHeldInserted").orElse(null) ?: return false
        if (heldField.isStatic || incomingField.isStatic || callbackField.isStatic) return false
        val heldFqn = runCatching { heldField.getVariable(0).type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return false
        val incomingElem = runCatching {
            incomingField.getVariable(0).type.resolve().asReferenceType()
                .takeIf { it.qualifiedName == "java.util.List" }
                ?.typeParametersValues()?.singleOrNull()?.asReferenceType()?.qualifiedName
        }.getOrNull() ?: return false
        val callbackType = runCatching { callbackField.getVariable(0).type.resolve().describe() }.getOrNull()
        return heldFqn == incomingElem && callbackType == "java.util.function.Consumer<$STACK>" &&
            type.getMethodsByName("insert").size == 1 && type.getMethodsByName("canMergeItems").isNotEmpty()
    }

    private fun isDepotItemHandler(type: ClassOrInterfaceDeclaration): Boolean {
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(HANDLER)) return false
        val behaviourField = type.getFieldByName("behaviour").orElse(null) ?: return false
        val validBehaviour = runCatching {
            val decl = behaviourField.getVariable(0).type.resolve().asReferenceType().typeDeclaration.orElse(null)
                ?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
            decl != null && isDepotBehaviour(decl)
        }.getOrDefault(false)
        return validBehaviour && type.getMethodsByName("insertItem").size == 1 && type.getMethodsByName("extractItem").size == 1
    }

    private fun isAutoScheduleStation(type: ClassOrInterfaceDeclaration): Boolean {
        val method = type.getMethodsByName("applyAutoSchedule").singleOrNull { it.parameters.isEmpty() } ?: return false
        val first = method.body.orElse(null)?.statements?.firstOrNull()?.toString() ?: return false
        if (first != "ItemStack stack = getAutoSchedule();") return false
        return type.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "withCallback" && it.arguments.size == 1 && it.getArgument(0).toString() == "s -> applyAutoSchedule()"
        }
    }

    private fun handler(type: ClassOrInterfaceDeclaration, bridge: String): (() -> Unit)? {
        val insert = type.getMethodsByName("insertItem").single()
        val extract = type.getMethodsByName("extractItem").single()
        val extractWrite = extract.findAll(IfStmt::class.java).singleOrNull { it.condition.toString() == "!simulate" }
            ?.thenStmt as? BlockStmt ?: return null
        val notifications = listOf(insert, extract).mapNotNull { method ->
            method.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "notifyUpdate" }
        }
        if (notifications.size != 2) return null
        return {
            type.addImplementedType(bridge)
            extractWrite.addStatement(0, StaticJavaParser.parseStatement("behaviour.$JOURNAL();"))
            for (notify in notifications) {
                check(notify.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> $notify)")))
            }
        }
    }

    private fun behaviour(type: ClassOrInterfaceDeclaration, bridge: String): (() -> Unit)? {
        val insert = type.getMethodsByName("insert").single()
        val body = insert.body.orElse(null) ?: return null
        val mergeWrites = insert.findAll(IfStmt::class.java).filter { it.condition.toString() == "!simulate" }
        if (mergeWrites.size != 2 || !mergeWrites.all { it.thenStmt.isBlockStmt }) return null
        val simulationExit = body.statements.filterIsInstance<IfStmt>().singleOrNull { it.condition.toString() == "simulate" }
            ?: return null
        val sounds = insert.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "playOnServer" }
        if (sounds.size != 2) return null
        val callback = insert.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "accept" } ?: return null
        val transportedTypeName = type.getFieldByName("heldItem").orElseThrow().getVariable(0).type.asString()
        return {
            addJournal(type, transportedTypeName)
            for (write in mergeWrites) write.thenStmt.asBlockStmt().addStatement(0, StaticJavaParser.parseStatement("$JOURNAL();"))
            body.addStatement(body.statements.indexOf(simulationExit) + 1, StaticJavaParser.parseStatement("$JOURNAL();"))
            for (sound in sounds) {
                check(sound.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> $sound)")))
            }
            check(callback.replace(StaticJavaParser.parseExpression<MethodCallExpr>("modporterPublishInsertion(heldItem.stack)")))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @SuppressWarnings("deprecation")
                private void modporterPublishInsertion($STACK stack) {
                    if ($TX.Transaction.getCurrentOpenedTransaction() == null) {
                        onHeldInserted.accept(stack);
                        return;
                    }
                    var callback = onHeldInserted;
                    var inserted = stack.copy();
                    $bridge.afterCommit(() -> callback.accept(inserted));
                }
            """.trimIndent()))
        }
    }

    private fun addJournal(type: ClassOrInterfaceDeclaration, transportedTypeName: String) {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val state = parser.parseBodyDeclaration<RecordDeclaration>("""
            private record ModporterDepotState($transportedTypeName held, $STACK stack, java.util.List<$transportedTypeName> incoming) {}
        """.trimIndent())
        check(state.isSuccessful) { state.problems.joinToString("\n") }
        type.addMember(state.result.orElseThrow())
        type.addMember(StaticJavaParser.parseBodyDeclaration("""
            private final $TX.SnapshotJournal<ModporterDepotState> modporterDepotJournal = new $TX.SnapshotJournal<>() {
                @Override protected ModporterDepotState createSnapshot() {
                    return new ModporterDepotState(heldItem, heldItem == null ? null : heldItem.stack,
                        new java.util.ArrayList<>(incoming));
                }
                @Override protected void revertToSnapshot(ModporterDepotState old) {
                    heldItem = old.held();
                    if (heldItem != null) heldItem.stack = old.stack();
                    incoming.clear();
                    incoming.addAll(old.incoming());
                }
            };
        """.trimIndent()))
        type.addMember(StaticJavaParser.parseMethodDeclaration("""
            @SuppressWarnings("deprecation")
            void $JOURNAL() {
                var transaction = $TX.Transaction.getCurrentOpenedTransaction();
                if (transaction != null) modporterDepotJournal.updateSnapshots(transaction);
            }
        """.trimIndent()))
    }

    private fun station(type: ClassOrInterfaceDeclaration): () -> Unit {
        val method = type.getMethodsByName("applyAutoSchedule").single()
        val body = method.body.orElseThrow()
        val callback = type.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "withCallback" && it.arguments.size == 1 && it.getArgument(0).toString() == "s -> applyAutoSchedule()"
        }
        return {
            method.addParameter(STACK, "stack")
            body.statements.removeAt(0)
            type.addMember(StaticJavaParser.parseMethodDeclaration(
                "private void applyAutoSchedule() { applyAutoSchedule(getAutoSchedule()); }"
            ))
            callback.setArgument(0, StaticJavaParser.parseExpression("this::applyAutoSchedule"))
        }
    }
}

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
internal object Neo2612CreateDepotTransfers {
    private const val DEPOT = "com.simibubi.create.content.logistics.depot."
    private const val BEHAVIOUR = DEPOT + "DepotBehaviour"
    private const val HANDLER = DEPOT + "DepotItemHandler"
    private const val STATION = "com.simibubi.create.content.trains.station.StationBlockEntity"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val TRANSPORTED = "com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack"
    private const val TX = "net.neoforged.neoforge.transfer.transaction"
    private const val JOURNAL = "modporterJournalDepot"
    val sourceTypes = setOf(BEHAVIOUR, HANDLER, STATION)

    fun plan(type: ClassOrInterfaceDeclaration, owner: String, namespace: String): () -> Unit {
        val bridge = "$namespace.LegacyItemHandler"
        return when (owner) {
            BEHAVIOUR -> behaviour(type, bridge)
            HANDLER -> handler(type, bridge)
            else -> {
                require(owner == STATION)
                station(type)
            }
        }
    }

    private fun handler(type: ClassOrInterfaceDeclaration, bridge: String): () -> Unit {
        val insert = type.getMethodsByName("insertItem").single()
        val extract = type.getMethodsByName("extractItem").single()
        val extractWrite = extract.findAll(IfStmt::class.java).single { it.condition.toString() == "!simulate" }.thenStmt as BlockStmt
        val notifications = listOf(insert, extract).map { method ->
            method.findAll(MethodCallExpr::class.java).single { it.nameAsString == "notifyUpdate" }
        }
        return {
            type.addImplementedType(bridge)
            extractWrite.addStatement(0, StaticJavaParser.parseStatement("behaviour.$JOURNAL();"))
            for (notify in notifications) {
                check(notify.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> $notify)")))
            }
        }
    }

    private fun behaviour(type: ClassOrInterfaceDeclaration, bridge: String): () -> Unit {
        val insert = type.getMethodsByName("insert").single()
        val body = insert.body.orElseThrow()
        val mergeWrites = insert.findAll(IfStmt::class.java).filter { it.condition.toString() == "!simulate" }
        require(mergeWrites.size == 2 && mergeWrites.all { it.thenStmt.isBlockStmt })
        val simulationExit = body.statements.filterIsInstance<IfStmt>().single { it.condition.toString() == "simulate" }
        val sounds = insert.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "playOnServer" }
        require(sounds.size == 2)
        val callback = insert.findAll(MethodCallExpr::class.java).single { it.nameAsString == "accept" }
        return {
            addJournal(type)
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

    private fun addJournal(type: ClassOrInterfaceDeclaration) {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val state = parser.parseBodyDeclaration<RecordDeclaration>("""
            private record ModporterDepotState($TRANSPORTED held, $STACK stack, java.util.List<$TRANSPORTED> incoming) {}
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
        require(body.statements.first().toString() == "ItemStack stack = getAutoSchedule();")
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

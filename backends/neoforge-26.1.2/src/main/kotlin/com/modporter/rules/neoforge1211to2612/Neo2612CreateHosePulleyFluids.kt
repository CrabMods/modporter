package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt

/** Keep the pinned pulley search and its effects inside the native transfer transaction. */
internal object Neo2612CreateHosePulleyFluids {
    private const val FLUIDS = "com.simibubi.create.content.fluids"
    private const val HANDLER = "$FLUIDS.hosePulley.HosePulleyFluidHandler"
    private const val MANIPULATION = "$FLUIDS.transfer.FluidManipulationBehaviour"
    private const val FILLING = "$FLUIDS.transfer.FluidFillingBehaviour"
    private const val DRAINING = "$FLUIDS.transfer.FluidDrainingBehaviour"
    private const val TRANSACTION = "net.neoforged.neoforge.transfer.transaction"

    val owners = setOf(HANDLER, MANIPULATION, FILLING, DRAINING)

    fun plan(unit: CompilationUnit, owner: String, bridge: String, journal: String): List<() -> Unit> {
        val type = unit.getType(0).asClassOrInterfaceDeclaration()
        if (owner == HANDLER) {
            val contract = type.implementedTypes.single()
            require(contract.resolve().describe() == "net.neoforged.neoforge.fluids.capability.IFluidHandler" &&
                type.getMethodsByName("getFluidInTank").size == 1) { "Create hose pulley changed its source fluid provider" }
            val members = members("Handler", journal)
            val fill = type.getMethodsByName("fill").single().body.orElseThrow()
            val drain = type.getMethodsByName("drainInternal").single().body.orElseThrow()
            return listOf({
                check(contract.replace(StaticJavaParser.parseClassOrInterfaceType(bridge)))
                fill.addStatement(0, StaticJavaParser.parseStatement("$journal.watch(filler.getWorld());"))
                drain.addStatement(0, StaticJavaParser.parseStatement("$journal.watch(drainer.getWorld());"))
                members.forEach { type.addMember(it) }
            })
        }

        val entryPoints = when (owner) {
            FILLING -> setOf("tryDeposit")
            DRAINING -> setOf("pullNext")
            else -> setOf("counterpartActed")
        }
        val members = members(type.nameAsString.removePrefix("Fluid").removeSuffix("Behaviour"), journal)
        val edits = mutableListOf<() -> Unit>()
        edits += { members.forEach { type.addMember(it) } }
        for (method in entryPoints) {
            val body = type.getMethodsByName(method).single().body.orElseThrow()
            edits += { body.addStatement(0, StaticJavaParser.parseStatement("modporterSnapshotSearch();")) }
        }

        if (owner != MANIPULATION) {
            val queue = type.getFieldByName("queue").orElseThrow().variables.single()
            val createQueue = type.constructors.single().findAll(ObjectCreationExpr::class.java).single {
                it.type.nameAsString == "ObjectHeapPriorityQueue"
            }
            require(queue.type.asString() == "PriorityQueue<BlockPosEntry>" && createQueue.arguments.size == 1) {
                "Create hose pulley changed the source search heap"
            }
            edits += {
                queue.setType(StaticJavaParser.parseType("$journal.SearchQueue<BlockPosEntry>"))
                createQueue.setType(StaticJavaParser.parseClassOrInterfaceType("$journal.SearchQueue<>"))
                unit.imports.removeIf { it.nameAsString in setOf("it.unimi.dsi.fastutil.PriorityQueue",
                    "it.unimi.dsi.fastutil.objects.ObjectHeapPriorityQueue") }
            }
        }

        for (call in type.findAll(MethodCallExpr::class.java)) {
            val scope = call.scope.orElse(null)?.toString() ?: continue
            val name = call.nameAsString
            when {
                name in setOf("getBlockState", "getFluidState") && scope in setOf("world", "getWorld()") ->
                    edits += { call.setScope(StaticJavaParser.parseExpression<MethodCallExpr>("$journal.view($scope)")) }
                name == "getCollisionShape" && call.arguments.firstOrNull()?.toString() in setOf("world", "getWorld()") ->
                    edits += { call.setArgument(0, StaticJavaParser.parseExpression("$journal.view(${call.getArgument(0)})")) }
                name == "canSurvive" && call.arguments.firstOrNull()?.toString() == "world" ->
                    edits += { call.setArgument(0, StaticJavaParser.parseExpression("$journal.view(world)")) }
                name == "setBlock" && scope == "world" -> {
                    require(call.arguments.size == 3 && call.parentNode.orElse(null) is ExpressionStmt) {
                        "Create hose pulley now uses the immediate world write result: $call"
                    }
                    edits += {
                        check(call.replace(StaticJavaParser.parseExpression<MethodCallExpr>(
                            "$journal.setBlock(world, ${call.arguments.joinToString()})")))
                    }
                }
                name == "scheduleTick" && scope == "world" -> {
                    val statement = call.parentNode.orElseThrow() as ExpressionStmt
                    require(call.arguments.size == 3 && call.getArgument(0).toString() == "pos") {
                        "Create hose pulley changed its scheduled fluid update position"
                    }
                    edits += {
                        val block = statement.parentNode.orElseThrow() as BlockStmt
                        block.addStatement(block.statements.indexOf(statement),
                            StaticJavaParser.parseStatement("BlockPos scheduledPos = pos.immutable();"))
                        call.setArgument(0, StaticJavaParser.parseExpression("scheduledPos"))
                        defer(call, journal, "world")
                    }
                }
                name == "dropResources" && scope == "Block" -> {
                    val body = type.getMethodsByName("replaceBlock").single().body.orElseThrow()
                    require(body.statements.size == 2 && call.getArgument(3).toString() == "blockEntity") {
                        "Create hose pulley changed the block drop source"
                    }
                    edits += {
                        call.setArgument(3, StaticJavaParser.parseExpression("state.hasBlockEntity() ? world.getBlockEntity(pos) : null"))
                        body.statements.removeAt(0)
                        defer(call, journal, "world")
                    }
                }
                (scope == "blockEntity" && name in setOf("award", "sendData")) ||
                    (scope == "world" && name == "playSound") || (scope == "AllPackets" && name == "sendToNear") ||
                    (scope == "serverTickList" && name == "clearArea") -> {
                    require(call.parentNode.orElse(null) is ExpressionStmt) { "Create hose pulley now consumes an effect result: $call" }
                    val level = if (scope == "blockEntity") "getWorld()" else "world"
                    edits += { defer(call, journal, level) }
                }
            }
        }
        return edits
    }

    private fun defer(call: MethodCallExpr, journal: String, world: String) {
        check(call.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$journal.afterCommit($world, () -> $call)")))
    }

    private fun members(kind: String, journal: String): List<com.github.javaparser.ast.body.BodyDeclaration<*>> {
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/CreateHosePulley$kind.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@JOURNAL@", journal).replace("@TRANSACTION@", TRANSACTION)
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val parsed = parser.parse("class Members {\n$source\n}")
        check(parsed.isSuccessful) { "Could not parse the Create hose pulley $kind members: ${parsed.problems}" }
        return parsed.result.orElseThrow().getType(0).members.toList()
    }
}

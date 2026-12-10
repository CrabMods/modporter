package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt

/** Keep world-flooding fluid search and its effects inside the native transfer transaction. */
internal object Neo2612LegacyWorldFloodFluids {
    private const val HANDLER = "net.neoforged.neoforge.fluids.capability.IFluidHandler"
    private const val FLUID = "net.minecraft.world.level.material.Fluid"
    private const val BLOCK_POS = "net.minecraft.core.BlockPos"
    private const val BOUNDING_BOX = "net.minecraft.world.level.levelgen.structure.BoundingBox"
    private const val TRANSACTION = "net.neoforged.neoforge.transfer.transaction"

    private enum class Role { HANDLER, MANIPULATION, FILLING, DRAINING }

    fun plan(unit: CompilationUnit, bridge: String, journal: String): List<() -> Unit> {
        val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val role = classify(type) ?: return emptyList()
        if (role == Role.HANDLER) {
            val contract = type.implementedTypes.single()
            val members = members("Handler", journal)
            val fill = type.getMethodsByName("fill").single().body.orElseThrow()
            val drain = type.getMethodsByName("drainInternal").single().body.orElseThrow()
            val fillerField = type.fields.first { f ->
                runCatching {
                    val decl = f.getVariable(0).type.resolve().asReferenceType().typeDeclaration.orElse(null)
                        ?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
                    decl != null && classify(decl) == Role.FILLING
                }.getOrDefault(false)
            }.variables.single().nameAsString
            val drainerField = type.fields.first { f ->
                runCatching {
                    val decl = f.getVariable(0).type.resolve().asReferenceType().typeDeclaration.orElse(null)
                        ?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
                    decl != null && classify(decl) == Role.DRAINING
                }.getOrDefault(false)
            }.variables.single().nameAsString
            return listOf({
                check(contract.replace(StaticJavaParser.parseClassOrInterfaceType(bridge)))
                fill.addStatement(0, StaticJavaParser.parseStatement("$journal.watch($fillerField.getWorld());"))
                drain.addStatement(0, StaticJavaParser.parseStatement("$journal.watch($drainerField.getWorld());"))
                members.forEach { type.addMember(it) }
            })
        }

        val (kind, entryPoints) = when (role) {
            Role.FILLING -> "Filling" to setOf("tryDeposit")
            Role.DRAINING -> "Draining" to setOf("pullNext")
            Role.MANIPULATION -> "Manipulation" to setOf("counterpartActed")
            else -> error("Unexpected role")
        }
        val members = members(kind, journal)
        val edits = mutableListOf<() -> Unit>()
        edits += { members.forEach { type.addMember(it) } }
        for (method in entryPoints) {
            val body = type.getMethodsByName(method).single().body.orElseThrow()
            edits += { body.addStatement(0, StaticJavaParser.parseStatement("modporterSnapshotSearch();")) }
        }

        if (role != Role.MANIPULATION) {
            val queue = type.getFieldByName("queue").orElseThrow().variables.single()
            val createQueue = type.constructors.single().findAll(ObjectCreationExpr::class.java).single {
                it.type.nameAsString == "ObjectHeapPriorityQueue"
            }
            require(queue.type.asString() == "PriorityQueue<BlockPosEntry>" && createQueue.arguments.size == 1) {
                "World flood fluid handler changed its search heap"
            }
            edits += {
                queue.setType(StaticJavaParser.parseType("$journal.SearchQueue<BlockPosEntry>"))
                createQueue.setType(StaticJavaParser.parseClassOrInterfaceType("$journal.SearchQueue<>"))
                unit.imports.removeIf {
                    it.nameAsString in setOf("it.unimi.dsi.fastutil.PriorityQueue",
                        "it.unimi.dsi.fastutil.objects.ObjectHeapPriorityQueue")
                }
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
                        "World flood fluid handler now uses the immediate world write result: $call"
                    }
                    edits += {
                        check(call.replace(StaticJavaParser.parseExpression<MethodCallExpr>(
                            "$journal.setBlock(world, ${call.arguments.joinToString()})")))
                    }
                }
                name == "scheduleTick" && scope == "world" -> {
                    val statement = call.parentNode.orElseThrow() as ExpressionStmt
                    require(call.arguments.size == 3 && call.getArgument(0).toString() == "pos") {
                        "World flood fluid handler changed its scheduled fluid update position"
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
                        "World flood fluid handler changed the block drop source"
                    }
                    edits += {
                        call.setArgument(3, StaticJavaParser.parseExpression("state.hasBlockEntity() ? world.getBlockEntity(pos) : null"))
                        body.statements.removeAt(0)
                        defer(call, journal, "world")
                    }
                }
                (scope == "blockEntity" && name in setOf("award", "sendData")) ||
                    (scope == "world" && name == "playSound") ||
                    (name == "sendToNear" && call.arguments.firstOrNull()?.toString() in setOf("world", "getWorld()")) ||
                    (scope == "serverTickList" && name == "clearArea") -> {
                    require(call.parentNode.orElse(null) is ExpressionStmt) { "World flood fluid handler now consumes an effect result: $call" }
                    val level = if (scope == "blockEntity") "getWorld()" else "world"
                    edits += { defer(call, journal, level) }
                }
            }
        }
        return edits
    }

    private fun classify(type: ClassOrInterfaceDeclaration): Role? {
        if (type.isInterface) return null
        if (isManipulationBase(type)) return Role.MANIPULATION
        val extendsManipulation = type.extendedTypes.singleOrNull()?.let {
            runCatching {
                val decl = it.resolve().asReferenceType().typeDeclaration.orElse(null)
                    ?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
                decl != null && isManipulationBase(decl)
            }.getOrDefault(false)
        } ?: false
        if (extendsManipulation) {
            if (isFilling(type)) return Role.FILLING
            if (isDraining(type)) return Role.DRAINING
            return null
        }
        return if (isFloodHandler(type)) Role.HANDLER else null
    }

    private fun isManipulationBase(type: ClassOrInterfaceDeclaration): Boolean {
        if (!type.isAbstract) return false
        val hasArea = type.getFieldByName("affectedArea").map {
            runCatching { it.getVariable(0).type.resolve().describe() == BOUNDING_BOX }.getOrDefault(false)
        }.orElse(false)
        val hasRoot = type.getFieldByName("rootPos").map {
            runCatching { it.getVariable(0).type.resolve().describe() == BLOCK_POS }.getOrDefault(false)
        }.orElse(false)
        return hasArea && hasRoot &&
            type.getFieldByName("infinite").isPresent &&
            type.getFieldByName("counterpartActed").isPresent &&
            type.getFieldByName("frontier").isPresent &&
            type.getFieldByName("visited").isPresent &&
            type.getFieldByName("revalidateIn").isPresent &&
            type.getMethodsByName("counterpartActed").size == 1
    }

    private fun isFilling(type: ClassOrInterfaceDeclaration): Boolean =
        type.getFieldByName("queue").isPresent &&
            type.getFieldByName("infinityCheckFrontier").isPresent &&
            type.getFieldByName("infinityCheckVisited").isPresent &&
            type.getMethodsByName("tryDeposit").any { m ->
                m.parameters.size == 3 &&
                    runCatching { m.getParameter(0).type.resolve().describe() == FLUID && m.getParameter(1).type.resolve().describe() == BLOCK_POS }.getOrDefault(false)
            }

    private fun isDraining(type: ClassOrInterfaceDeclaration): Boolean =
        type.getFieldByName("queue").isPresent &&
            type.getFieldByName("validationSet").isPresent &&
            type.getFieldByName("validationFrontier").isPresent &&
            type.getFieldByName("validationVisited").isPresent &&
            type.getFieldByName("newValidationSet").isPresent &&
            type.getMethodsByName("pullNext").any { m ->
                m.parameters.size == 2 &&
                    runCatching { m.getParameter(0).type.resolve().describe() == BLOCK_POS }.getOrDefault(false)
            }

    private fun isFloodHandler(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.extendedTypes.isNotEmpty()) return false
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(HANDLER)) return false
        if (type.getMethodsByName("getFluidInTank").size != 1 ||
            type.getMethodsByName("fill").size != 1 ||
            type.getMethodsByName("drainInternal").size != 1) return false
        val hasFilling = type.fields.any { f ->
            runCatching {
                val decl = f.getVariable(0).type.resolve().asReferenceType().typeDeclaration.orElse(null)
                    ?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
                decl != null && classify(decl) == Role.FILLING
            }.getOrDefault(false)
        }
        val hasDraining = type.fields.any { f ->
            runCatching {
                val decl = f.getVariable(0).type.resolve().asReferenceType().typeDeclaration.orElse(null)
                    ?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
                decl != null && classify(decl) == Role.DRAINING
            }.getOrDefault(false)
        }
        return hasFilling && hasDraining
    }

    private fun defer(call: MethodCallExpr, journal: String, world: String) {
        check(call.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$journal.afterCommit($world, () -> $call)")))
    }

    private fun members(kind: String, journal: String): List<com.github.javaparser.ast.body.BodyDeclaration<*>> {
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyWorldFlood$kind.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@JOURNAL@", journal).replace("@TRANSACTION@", TRANSACTION)
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val parsed = parser.parse("class Members {\n$source\n}")
        check(parsed.isSuccessful) { "Could not parse the legacy world flood $kind members: ${parsed.problems}" }
        return parsed.result.orElseThrow().getType(0).members.toList()
    }
}

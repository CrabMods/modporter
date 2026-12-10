package com.modporter.rules.legacy

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/** Adapt legacy tile declarations only after proving direct vanilla ownership. */
internal object Forge1710To189TileEntities {
    private const val tileEntity = "net.minecraft.tileentity.TileEntity"
    private const val syncPacket = "net.minecraft.network.play.server.S35PacketUpdateTileEntity"
    private const val iTickable = "net.minecraft.util.ITickable"
    private val coordinates = mapOf("xCoord" to "getX", "yCoord" to "getY", "zCoord" to "getZ")
    data class Edit(val line: Int, val before: String, val after: String)
    data class Result(val source: String, val edits: List<Edit>)

    private fun ancestry(node: Node) = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }

    fun rewrite(source: String): Result {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val parsed = parser.parse(source)
        require(parsed.isSuccessful) { "Cannot parse Java 8 source: " + parsed.problems.joinToString() }
        val unit = parsed.result.orElseThrow()
        val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic }.map { it.nameAsString }
        fun hasType(type: ClassOrInterfaceType, fq: String): Boolean {
            if (type.nameWithScope == fq) return true
            val shortName = fq.substringAfterLast('.')
            return type.nameWithScope == shortName && fq in imports &&
                unit.findAll(TypeDeclaration::class.java).none { it.nameAsString == shortName } &&
                unit.findAll(TypeParameter::class.java).none { it.nameAsString == shortName }
        }
        val tiles = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().filter {
            !it.isInterface && it.extendedTypes.singleOrNull()?.let { base -> hasType(base, tileEntity) } == true &&
                it.getMethodsByName("getPos").isEmpty()
        }
        if (tiles.isEmpty()) return Result(source, emptyList())

        LexicalPreservingPrinter.setup(unit)
        val changes = mutableListOf<Edit>()
        fun edit(node: Node, old: String, new: String) {
            changes += Edit(node.range.orElseThrow().begin.line, old, new)
        }
        for (tile in tiles) {
            fun owned(node: Node): Boolean {
                val ancestors = ancestry(node).takeWhile { it !== tile }.toList()
                if (ancestors.any {
                        it is TypeDeclaration<*> || (it is ObjectCreationExpr && it.anonymousClassBody.isPresent)
                    }) return false
                return ancestors.filterIsInstance<MethodDeclaration>().firstOrNull()?.isStatic == false
            }
            val shadowed = (tile.findAll(VariableDeclarator::class.java).map { it.nameAsString } +
                tile.findAll(Parameter::class.java).map { it.nameAsString }).toSet()

            // Process parent constructors before individual reads so exactly one position is sent.
            val packetSites = tile.findAll(ObjectCreationExpr::class.java).filter {
                owned(it) && hasType(it.type, syncPacket) && it.arguments.size == 5 &&
                    it.scope.isEmpty && it.anonymousClassBody.isEmpty &&
                    it.arguments.take(3).mapNotNull(::rawCoordinate) == coordinates.keys.toList() &&
                    shadowed.none { name -> name in coordinates } &&
                    it.arguments.drop(3).none { argument ->
                        argument.findAll(Expression::class.java).any { nested -> rawCoordinate(nested) in coordinates }
                    }
            }
            for (packet in packetSites) {
                // A fresh expression avoids cloning original lexical tokens onto the new argument list.
                val newCall = "new ${packet.type}(getPos(), ${packet.arguments[3]}, ${packet.arguments[4]})"
                val replacement = parser.parseExpression<ObjectCreationExpr>(newCall).result.orElseThrow()
                edit(packet, packet.toString(), newCall)
                check(packet.replace(replacement))
            }

            val reads = tile.findAll(Expression::class.java).mapNotNull { expression ->
                val raw = rawCoordinate(expression) ?: return@mapNotNull null
                val getter = coordinates[raw] ?: return@mapNotNull null
                if (raw in shadowed || !owned(expression) || isWrite(expression)) return@mapNotNull null
                expression to getter
            }
            for ((node, getter) in reads) {
                val replacement = MethodCallExpr(MethodCallExpr("getPos"), getter)
                edit(node, node.toString(), replacement.toString())
                check(node.replace(replacement))
            }

            val tick = tile.getMethodsByName("updateEntity").singleOrNull() ?: continue
            if (tick.parameters.isNotEmpty() || !tick.type.isVoidType || tick.isStatic || !tick.isPublic ||
                !tick.isAnnotationPresent("Override") || tick.body.isEmpty ||
                tile.getMethodsByName("update").isNotEmpty() || tile.getMethodsByName("canUpdate").isNotEmpty()
            ) continue
            val legacySuperTicks = tick.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString == "updateEntity" && it.scope.orElse(null) is SuperExpr
            }
            if (legacySuperTicks.any {
                    it.arguments.isNotEmpty() || it.parentNode.orElse(null) !is ExpressionStmt ||
                        it.parentNode.orElseThrow().parentNode.orElse(null) !== tick.body.orElseThrow()
                }) continue
            if (tile.findAll(MethodCallExpr::class.java).any { it.nameAsString == "updateEntity" && it !in legacySuperTicks }) continue
            // Mojang 1.7.10 TileEntity.func_145845_h just returns; actual Forge 1291 leaves it unmodified.
            for (call in legacySuperTicks) {
                val statement = call.parentNode.orElseThrow()
                edit(statement, statement.toString(), "")
                check(statement.remove())
            }
            edit(tick, tick.nameAsString, "update")
            tick.setName("update")
            if (tile.implementedTypes.none { hasType(it, iTickable) }) {
                tile.implementedTypes.add(parser.parseClassOrInterfaceType(iTickable).result.orElseThrow())
                edit(tile, "", "implements $iTickable")
            }
        }
        if (changes.isEmpty()) return Result(source, emptyList())
        val output = LexicalPreservingPrinter.print(unit)
        require(parser.parse(output).isSuccessful) { "Generated tile declarations did not reparse" }
        return Result(output, changes)
    }

    private fun rawCoordinate(e: Expression): String? = when (e) {
        is NameExpr -> e.nameAsString
        is FieldAccessExpr -> e.nameAsString.takeIf { e.scope is ThisExpr && (e.scope as ThisExpr).typeName.isEmpty }
        else -> null
    }

    private fun isWrite(expression: Expression): Boolean {
        var target: Node = expression
        while (target.parentNode.orElse(null) is EnclosedExpr) target = target.parentNode.orElseThrow()
        return when (val parent = target.parentNode.orElse(null)) {
            is AssignExpr -> parent.target === target
            is UnaryExpr -> parent.operator in setOf(
                UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
                UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT
            )
            else -> false
        }
    }
}

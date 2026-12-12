package com.modporter.rules.legacy

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path

/** Port checked member changes on vanilla API owners. */
internal class Forge1710To189VanillaMembersPass : Pass {
    override val name = "Minecraft 1.8.9 vanilla member migration"
    override val order = 165

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val writes = linkedMapOf<Path, String>()
        Forge1710To189JavaLayout.javaFiles(project).forEach { file ->
            val source = Files.readString(file)
            if ("stackTagCompound" !in source && "setBlockName" !in source && "func_148857_g" !in source) return@forEach
            val relative = project.relativize(file)
            val result = try {
                Forge1710To189VanillaMembers.rewrite(source)
            } catch (e: IllegalArgumentException) {
                errors += "$relative: ${e.message}"
                return@forEach
            }
            errors += result.refused.map { "$relative: $it" }
            changes += result.edits.map {
                Change(relative, it.line, "Port a proven vanilla member", it.before, it.after,
                    Confidence.HIGH, "forge1710-forge189-vanilla-member")
            }
            if (result.source != source) writes[file] = result.source
        }
        if (apply && errors.isEmpty()) writes.forEach { (file, source) -> Files.writeString(file, source) }
        return PassResult(name, if (apply && errors.isNotEmpty()) emptyList() else changes, errors)
    }
}

internal object Forge1710To189VanillaMembers {
    private const val stack = "net.minecraft.item.ItemStack"
    private const val tilePacket = "net.minecraft.network.play.server.S35PacketUpdateTileEntity"
    private val blocks = setOf("net.minecraft.block.Block", "net.minecraft.block.BlockContainer")
    private val mutatingUnary = setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
        UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)

    data class Edit(val line: Int, val before: String, val after: String)
    data class Result(val source: String, val edits: List<Edit>, val refused: List<String>)

    fun rewrite(source: String): Result {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val parsed = parser.parse(source)
        require(parsed.isSuccessful) { "Cannot parse Java 8 source: ${parsed.problems.joinToString()}" }
        val unit = parsed.result.orElseThrow()
        val imports = unit.imports.filterNot { it.isStatic || it.isAsterisk }.map { it.nameAsString }
        val localTypes = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString }

        fun exact(type: String, fq: String): Boolean {
            val simple = fq.substringAfterLast('.')
            return type == fq || (type == simple && fq in imports && simple !in localTypes &&
                imports.count { it.substringAfterLast('.') == simple } == 1)
        }
        fun Node.ancestors() = generateSequence(parentNode.orElse(null)) { it.parentNode.orElse(null) }.toList()
        fun receiverType(use: Node, receiver: NameExpr): String? {
            val name = receiver.nameAsString
            val ancestors = use.ancestors()
            val owner = ancestors.filterIsInstance<TypeDeclaration<*>>().firstOrNull() as? ClassOrInterfaceDeclaration
                ?: return null
            val inner = ancestors.takeWhile { it !== owner }
            if (inner.any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) return null
            val callable = inner.filterIsInstance<CallableDeclaration<*>>().firstOrNull() ?: return null
            val parameters = callable.findAll(Parameter::class.java).filter { it.nameAsString == name }
            val locals = callable.findAll(VariableDeclarator::class.java).filter { it.nameAsString == name }
            if (locals.isNotEmpty()) {
                val binding = locals.singleOrNull() ?: return null
                val statement = binding.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                    ?: return null
                val visible = parameters.isEmpty() && inner.filterIsInstance<BlockStmt>().any {
                    it === statement.parentNode.orElse(null)
                } && statement.end.orElseThrow().isBefore(use.begin.orElseThrow())
                return binding.typeAsString.takeIf { visible }
            }
            if (parameters.isNotEmpty()) {
                val binding = parameters.singleOrNull() ?: return null
                return binding.typeAsString.takeIf { callable.parameters.any { it === binding } && !binding.isVarArgs }
            }
            return owner.getFieldByName(name).orElse(null)?.variables?.firstOrNull { it.nameAsString == name }
                ?.typeAsString
        }

        fun ownsStack(use: FieldAccessExpr): Boolean {
            val receiver = use.scope as? NameExpr ?: return false
            return receiverType(use, receiver)?.let { exact(it, stack) } == true
        }

        val edits = mutableListOf<Edit>()
        val refused = mutableListOf<String>()
        val ownedTags = unit.findAll(FieldAccessExpr::class.java)
            .filter { it.nameAsString == "stackTagCompound" && ownsStack(it) }
        LexicalPreservingPrinter.setup(unit)
        fun replace(node: Node, after: String) {
            val expression = parser.parseExpression<MethodCallExpr>(after)
            require(expression.isSuccessful) { "Cannot parse the generated vanilla call" }
            edits += Edit(node.begin.orElseThrow().line, node.toString(), after)
            check(node.replace(expression.result.orElseThrow()))
        }
        for (access in ownedTags) {
            val lvalue = generateSequence<Node>(access) { it.parentNode.orElse(null) as? EnclosedExpr }.last()
            val parent = lvalue.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === lvalue) {
                if (parent.operator != AssignExpr.Operator.ASSIGN ||
                    parent.parentNode.orElse(null) !is ExpressionStmt ||
                    parent.value.findAll(FieldAccessExpr::class.java).any { candidate -> ownedTags.any { it === candidate } }
                ) {
                    refused += "line ${access.begin.orElseThrow().line}: unsupported tag assignment with overlapping edits or a consumed result"
                } else replace(parent, "${access.scope}.setTagCompound(${parent.value})")
            } else if (parent is UnaryExpr && parent.operator in mutatingUnary) {
                refused += "line ${access.begin.orElseThrow().line}: cannot preserve a tag increment"
            } else replace(access, "${access.scope}.getTagCompound()")
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "func_148857_g" && call.arguments.isEmpty()) {
                val receiver = call.scope.orElse(null) as? NameExpr ?: continue
                val type = receiverType(call, receiver) ?: continue
                if (exact(type, tilePacket)) replace(call, "$receiver.getNbtCompound()")
                continue
            }
            if (call.nameAsString != "setBlockName" || call.arguments.size != 1) continue
            val receiver = call.scope.orElse(null)
            if (receiver != null && receiver !is ThisExpr && receiver !is SuperExpr) continue
            if ((receiver as? ThisExpr)?.typeName?.isPresent == true ||
                (receiver as? SuperExpr)?.typeName?.isPresent == true) continue
            val ancestors = call.ancestors()
            val owner = ancestors.filterIsInstance<TypeDeclaration<*>>().firstOrNull() as? ClassOrInterfaceDeclaration
                ?: continue
            if (ancestors.takeWhile { it !== owner }.any {
                    it is ObjectCreationExpr && it.anonymousClassBody.isPresent
                }) continue
            val superclass = owner.extendedTypes.singleOrNull()?.nameWithScope ?: continue
            if (blocks.none { exact(superclass, it) } ||
                owner.methods.any { it.nameAsString in setOf("setBlockName", "setUnlocalizedName") } ||
                unit.imports.any { it.isStatic && (it.isAsterisk || it.nameAsString.endsWith(".setBlockName")) }
            ) continue
            val before = call.toString()
            call.setName("setUnlocalizedName")
            edits += Edit(call.begin.orElseThrow().line, before, call.toString())
        }
        if (refused.isNotEmpty()) return Result(source, emptyList(), refused)
        if (edits.isEmpty()) return Result(source, emptyList(), emptyList())
        val output = LexicalPreservingPrinter.print(unit)
        require(parser.parse(output).isSuccessful) { "Generated vanilla member calls did not reparse" }
        require(output != source) { "Printed source did not retain the vanilla member changes" }
        return Result(output, edits, emptyList())
    }
}

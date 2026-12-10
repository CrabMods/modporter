package com.modporter.rules.legacy

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/** Bridge exact legacy override signatures, retaining original int-coordinate callback bodies. */
internal object Forge1710To189BlockCallbacks {
    private const val world = "net.minecraft.world.World"
    private const val player = "net.minecraft.entity.player.EntityPlayer"
    private const val living = "net.minecraft.entity.EntityLivingBase"
    private const val item = "net.minecraft.item.ItemStack"
    private const val pos = "net.minecraft.util.BlockPos"
    private const val state = "net.minecraft.block.state.IBlockState"
    private const val facing = "net.minecraft.util.EnumFacing"

    private data class Signature(
        val returns: String,
        val parameters: List<String>,
        val untouchedTail: List<Int>,
        val derivedValue: Pair<Int, String>? = null,
        val hasFacing: Boolean = false
    )
    private val signatures = mapOf(
        "onBlockPlacedBy" to Signature("void", listOf(world, "int", "int", "int", living, item), listOf(4, 5)),
        "onBlockActivated" to Signature("boolean", listOf(world, "int", "int", "int", player, "int", "float", "float", "float"),
            listOf(4, 6, 7, 8), 5 to "facing", true),
        "onBlockHarvested" to Signature("void", listOf(world, "int", "int", "int", "int", player), listOf(5), 4 to "metadata")
    )
    data class Edit(val line: Int, val method: String, val before: String, val after: String)
    data class Result(val source: String, val edits: List<Edit>)

    fun rewrite(source: String): Result {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val parsed = parser.parse(source)
        require(parsed.isSuccessful) { "Cannot parse Java 8 source: " + parsed.problems.joinToString() }
        val unit = parsed.result.orElseThrow()
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }
        fun exact(name: String, fq: String): Boolean {
            if (name == fq) return true
            val simple = fq.substringAfterLast('.')
            return name == simple && fq in imports &&
                unit.findAll(TypeDeclaration::class.java).none { it.nameAsString == simple } &&
                unit.findAll(TypeParameter::class.java).none { it.nameAsString == simple }
        }
        val blocks = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().filter { local ->
            !local.isInterface && local.extendedTypes.singleOrNull()?.let { base ->
                listOf("net.minecraft.block.Block", "net.minecraft.block.BlockContainer").any { exact(base.nameWithScope, it) }
            } == true
        }
        if (blocks.isEmpty()) return Result(source, emptyList())
        val changes = mutableListOf<Edit>()
        LexicalPreservingPrinter.setup(unit)
        for (block in blocks) for ((name, signature) in signatures) {
            val method = block.getMethodsByName(name).singleOrNull() ?: continue
            if (method.typeAsString != signature.returns || !method.isPublic || method.isStatic ||
                !method.isAnnotationPresent("Override") ||
                method.parameters.size != signature.parameters.size ||
                method.parameters.zip(signature.parameters).any { (param, owner) ->
                    param.isVarArgs || param.annotations.isNotEmpty() || !exact(param.typeAsString, owner)
                }) continue
            val body = method.body.orElse(null) ?: continue
            val oldParams = method.parameters.toList()
            val names = oldParams.map { it.nameAsString }
            val delegates = method.findAll(MethodCallExpr::class.java).filter { it.nameAsString == name }
            if (delegates.any { call ->
                    call.scope.orElse(null) !is SuperExpr || (call.scope.orElseThrow() as SuperExpr).typeName.isPresent ||
                        call.arguments.map { it.toString() } != names
                }) continue
            val occupied = (names + block.findAll(NameExpr::class.java).map { it.nameAsString } +
                block.findAll(VariableDeclarator::class.java).map { it.nameAsString } +
                block.findAll(Parameter::class.java).map { it.nameAsString }).toMutableSet()
            fun fresh(base: String) = generateSequence(0) { it + 1 }.map { if (it == 0) base else "$base$it" }
                .first { occupied.add(it) }
            val posName = fresh("modporterPos")
            val stateName = fresh("modporterState")
            val facingName = if (signature.hasFacing) fresh("modporterFacing") else null

            fun parameter(type: String, binding: String) = parser.parseParameter("$type $binding").result.orElseThrow()
            val replacement = NodeList<Parameter>()
            replacement.add(parameter(oldParams[0].typeAsString, names[0]))
            replacement.add(parameter(pos, posName))
            replacement.add(parameter(state, stateName))
            signature.untouchedTail.forEachIndexed { i, index ->
                if (facingName != null && i == 1) replacement.add(parameter(facing, facingName))
                replacement.add(parameter(oldParams[index].typeAsString, names[index]))
            }
            val oldDeclaration = oldParams.joinToString(", ")
            val newDeclaration = replacement.joinToString(", ")
            val line = method.range.orElseThrow().begin.line
            for (call in delegates) {
                val args = replacement.joinToString(", ") { it.nameAsString }
                val updated = parser.parseExpression<MethodCallExpr>("super.$name($args)").result.orElseThrow()
                check(call.replace(updated))
            }
            val bindings = listOf("X", "Y", "Z").mapIndexedNotNull { i, axis ->
                val binding = names[i + 1]
                if (body.findAll(NameExpr::class.java).none { it.nameAsString == binding }) null
                else "int $binding = $posName.get$axis();"
            }.toMutableList()
            signature.derivedValue?.let { (index, kind) ->
                val binding = names[index]
                if (body.findAll(NameExpr::class.java).any { it.nameAsString == binding }) {
                    val value = if (kind == "metadata") "getMetaFromState($stateName)" else "$facingName.getIndex()"
                    bindings += "int $binding = $value;"
                }
            }
            method.setParameters(replacement)
            bindings.asReversed().forEach { body.addStatement(0, parser.parseStatement(it).result.orElseThrow()) }
            changes += Edit(line, name, oldDeclaration, newDeclaration)
        }
        if (changes.isEmpty()) return Result(source, emptyList())
        val output = LexicalPreservingPrinter.print(unit)
        require(parser.parse(output).isSuccessful) { "Generated Block callbacks did not reparse" }
        return Result(output, changes)
    }
}

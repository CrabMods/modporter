package com.modporter.rules.legacy

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/** Coordinate collapse for methods whose owner is proven to be a Minecraft World. */
internal object Forge1710To189WorldPositions {
    private const val worldOwner = "net.minecraft.world.World"
    private const val tileOwner = "net.minecraft.tileentity.TileEntity"
    private const val pos = "net.minecraft.util.BlockPos"
    private val methods = setOf("getBlock", "getBlockMetadata", "getTileEntity", "isAirBlock",
        "markBlockForUpdate", "setBlockToAir")
    data class Edit(val line: Int, val oldCall: String, val newCall: String)
    data class Result(val source: String, val edits: List<Edit>)

    fun rewrite(source: String): Result {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val parsed = parser.parse(source)
        require(parsed.isSuccessful) { "Cannot parse Java 8 source: " + parsed.problems.joinToString() }
        val unit = parsed.result.orElseThrow()
        val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic }.map { it.nameAsString }
        fun exact(type: String, fq: String): Boolean {
            if (type == fq) return true
            val simple = fq.substringAfterLast('.')
            return type == simple && fq in imports && unit.findAll(TypeDeclaration::class.java).none {
                it.nameAsString == simple
            } && unit.findAll(TypeParameter::class.java).none { it.nameAsString == simple }
        }
        fun ownerProven(call: MethodCallExpr): Boolean {
            val path = generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }.toList()
            val method = path.filterIsInstance<MethodDeclaration>().firstOrNull() ?: return false
            val inner = path.takeWhile { it !== method }
            if (inner.any { it is TypeDeclaration<*> || (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) }) {
                return false
            }
            val receiver = call.scope.orElse(null)
            if (receiver is NameExpr) {
                val name = receiver.nameAsString
                if (method.findAll(VariableDeclarator::class.java).any { it.nameAsString == name }) return false
                val parameters = method.findAll(Parameter::class.java).filter { it.nameAsString == name }
                val param = method.parameters.firstOrNull { it.nameAsString == name }
                if (param != null) return parameters.size == 1 && !param.isVarArgs && exact(param.typeAsString, worldOwner)
                if (name != "worldObj" || parameters.isNotEmpty()) return false
                if (unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == "worldObj" }) return false
            } else {
                if (receiver !is MethodCallExpr || receiver.scope.isPresent ||
                    receiver.nameAsString != "getWorldObj" || receiver.arguments.isNotEmpty()
                ) return false
                if (unit.findAll(MethodDeclaration::class.java).any { it.nameAsString == "getWorldObj" }) return false
            }
            if (method.isStatic) return false
            val type = path.filterIsInstance<TypeDeclaration<*>>().firstOrNull() as? ClassOrInterfaceDeclaration
                ?: return false
            if (path.takeWhile { it !== type }.any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) return false
            return type.extendedTypes.singleOrNull()?.let { exact(it.nameWithScope, tileOwner) } == true
        }
        fun topLevelClass(call: MethodCallExpr): ClassOrInterfaceDeclaration? =
            generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                .filterIsInstance<TypeDeclaration<*>>().lastOrNull()
                .let { it as? ClassOrInterfaceDeclaration }?.takeUnless { it.isInterface }

        val targets = unit.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString in methods && it.arguments.size == 3 && ownerProven(it) &&
                (it.nameAsString != "getBlockMetadata" || topLevelClass(it) != null)
        }
        if (targets.isEmpty()) return Result(source, emptyList())

        // Replace outer calls first; replacing a child then a parent can make lexical-preserving
        // token ranges overlap. Nested legacy calls need independent typing and are left for review.
        val targetSet = targets.toSet()
        val safe = targets.filter { call ->
            call.findAll(MethodCallExpr::class.java).none { it !== call && it in targetSet } &&
                generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                    .none { it is MethodCallExpr && it in targetSet }
        }
        if (safe.isEmpty()) return Result(source, emptyList())
        // A helper receives the original receiver and coordinates as arguments, so the block
        // state read and each original argument are evaluated exactly once.
        val occupied = Regex("[A-Za-z_$][A-Za-z0-9_$]*").findAll(source).map { it.value }.toSet()
        val metadataName = generateSequence(0) { it + 1 }
            .map { if (it == 0) "modporterBlockMetadata" else "modporterBlockMetadata$it" }
            .first { it !in occupied }
        val metadataOwners = safe.filter { it.nameAsString == "getBlockMetadata" }
            .mapNotNull { topLevelClass(it) }.distinct()
        LexicalPreservingPrinter.setup(unit)
        val edits = safe.map { call ->
            val old = call.toString()
            val arguments = call.arguments.joinToString(", ")
            val receiverNode = checkNotNull(call.scope.orElse(null))
            val receiver = if (receiverNode is MethodCallExpr) "getWorld()" else receiverNode.toString()
            val target = when (call.nameAsString) {
                "getBlock" -> "$receiver.getBlockState(new $pos($arguments)).getBlock()"
                "getBlockMetadata" -> "$metadataName($receiver, new $pos($arguments))"
                else -> "$receiver.${call.nameAsString}(new $pos($arguments))"
            }
            val replacement = parser.parseExpression<MethodCallExpr>(target)
            require(replacement.isSuccessful) { "Cannot parse generated World call" }
            val line = call.range.orElseThrow().begin.line
            check(call.replace(replacement.result.orElseThrow())) { "Could not replace World call" }
            Edit(line, old, target)
        }
        for (owner in metadataOwners) {
            val helper = parser.parseBodyDeclaration<MethodDeclaration>("""
                private static int $metadataName($worldOwner world, $pos position) {
                    net.minecraft.block.state.IBlockState state = world.getBlockState(position);
                    return state.getBlock().getMetaFromState(state);
                }
            """.trimIndent())
            require(helper.isSuccessful) { "Cannot parse the generated block metadata reader" }
            owner.members.add(helper.result.orElseThrow())
        }
        val output = LexicalPreservingPrinter.print(unit)
        require(parser.parse(output).isSuccessful) { "Generated World calls did not reparse" }
        return Result(output, edits)
    }
}

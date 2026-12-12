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
    private const val blockOwner = "net.minecraft.block.Block"
    private const val stateOwner = "net.minecraft.block.state.IBlockState"
    private val coordinateReads = setOf("getBlock", "getTileEntity", "isAirBlock", "markBlockForUpdate", "setBlockToAir")

    private enum class Bridge(val stem: String) {
        READ_METADATA("modporterBlockMetadata"),
        SET_BLOCK("modporterSetBlock"),
        WRITE_METADATA("modporterWriteBlockMetadata")
    }

    private fun bridge(call: MethodCallExpr): Bridge? = when (call.nameAsString) {
        "getBlockMetadata" -> Bridge.READ_METADATA.takeIf { call.arguments.size == 3 }
        "setBlock" -> Bridge.SET_BLOCK.takeIf { call.arguments.size == 4 || call.arguments.size == 6 }
        "setBlockMetadataWithNotify" -> Bridge.WRITE_METADATA.takeIf { call.arguments.size == 5 }
        else -> null
    }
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

        val targets = unit.findAll(MethodCallExpr::class.java).filter { call ->
            val kind = bridge(call)
            val coordinateOperation = call.nameAsString in coordinateReads && call.arguments.size == 3
            (coordinateOperation || (kind != null && topLevelClass(call) != null)) && ownerProven(call)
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
        // The receiver, coordinates, block, metadata, and flags are evaluated in the same
        // order as in the old call, before the bridge reads or changes the world.
        val occupied = Regex("[A-Za-z_$][A-Za-z0-9_$]*").findAll(source)
            .map { it.value }.toMutableSet()
        val helpers = linkedMapOf<Bridge, String>()
        val additions = linkedMapOf<ClassOrInterfaceDeclaration, MutableSet<Bridge>>()
        for (call in safe) {
            val kind = bridge(call) ?: continue
            val owner = checkNotNull(topLevelClass(call))
            additions.getOrPut(owner) { linkedSetOf() }.add(kind)
            helpers.getOrPut(kind) {
                generateSequence(0) { it + 1 }
                    .map { if (it == 0) kind.stem else "${kind.stem}$it" }
                    .first { occupied.add(it) }
            }
        }
        LexicalPreservingPrinter.setup(unit)
        val edits = safe.map { call ->
            val old = call.toString()
            val coordinates = call.arguments.take(3).joinToString(", ")
            val blockPos = "new $pos($coordinates)"
            val receiverNode = checkNotNull(call.scope.orElse(null))
            val receiver = if (receiverNode is MethodCallExpr) "getWorld()" else receiverNode.toString()
            val kind = bridge(call)
            val target = if (kind == null) {
                if (call.nameAsString == "getBlock") "$receiver.getBlockState($blockPos).getBlock()"
                else "$receiver.${call.nameAsString}($blockPos)"
            } else {
                val args = mutableListOf(receiver, blockPos)
                args += call.arguments.drop(3).map { it.toString() }
                if (kind == Bridge.SET_BLOCK && call.arguments.size == 4) args += listOf("0", "3")
                "${helpers.getValue(kind)}(${args.joinToString(", ")})"
            }
            val replacement = parser.parseExpression<MethodCallExpr>(target)
            require(replacement.isSuccessful) { "Cannot parse generated World call" }
            val line = call.range.orElseThrow().begin.line
            check(call.replace(replacement.result.orElseThrow())) { "Could not replace World call" }
            Edit(line, old, target)
        }
        for ((owner, kinds) in additions) for (kind in kinds) {
            val helper = parser.parseBodyDeclaration<MethodDeclaration>(bridgeBody(kind, helpers.getValue(kind)))
            require(helper.isSuccessful) { "Cannot parse the generated World bridge" }
            owner.members.add(helper.result.orElseThrow())
        }
        val output = LexicalPreservingPrinter.print(unit)
        require(parser.parse(output).isSuccessful) { "Generated World calls did not reparse" }
        return Result(output, edits)
    }

    private fun bridgeBody(kind: Bridge, name: String): String {
        // The old mutation methods checked these bounds before looking up a chunk or block.
        val bounds = """
            java.util.Objects.requireNonNull(world);
            if (position.getX() < -30000000 || position.getX() >= 30000000 ||
                position.getZ() < -30000000 || position.getZ() >= 30000000 ||
                position.getY() < 0 || position.getY() >= 256) {
                return false;
            }
        """.trimIndent().prependIndent("    ")
        return when (kind) {
            Bridge.READ_METADATA -> """
                private static int $name($worldOwner world, $pos position) {
                    $stateOwner state = world.getBlockState(position);
                    return state.getBlock().getMetaFromState(state);
                }
            """.trimIndent()
            Bridge.SET_BLOCK ->
                "private static boolean $name($worldOwner world, $pos position, $blockOwner block, int metadata, int flags) {\n" +
                    "$bounds\n    return world.setBlockState(position, block.getStateFromMeta(metadata & 15), flags);\n}"
            Bridge.WRITE_METADATA ->
                "private static boolean $name($worldOwner world, $pos position, int metadata, int flags) {\n" +
                    "$bounds\n    $stateOwner current = world.getBlockState(position);\n" +
                    "    $blockOwner block = current.getBlock();\n" +
                    "    return world.setBlockState(position, block.getStateFromMeta(metadata & 15), flags);\n}"
        }
    }

}

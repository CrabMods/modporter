package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/** Catnip removed these methods in 1.0.52+mc26.1.2. Their 1.21.1 data keys remain part of existing saves. */
internal class Neo2612CatnipNbt {
    private var used = false
    private var lerpedFloatUsed = false
    private val createSnapshot = Neo2612CreateSourceSnapshot()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (arity[call.nameAsString] != call.arguments.size) continue
            // None of these old methods has a target overload on the moved class. Target javac catches unbound calls.
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (!legacy(method)) continue
            if (method.name in lerpedFloatMethods) {
                if (!createSnapshot.matches(project)) continue
                lerpedFloatUsed = true
            }
            val receiver = call.scope.orElse(null)
            if (method.isStatic && receiver != null) {
                require(isTypeQualifier(receiver, types)) { "Catnip NBT static qualifier evaluates a source value: $call" }
            } else if (!method.isStatic) {
                require(receiver != null && receiver !is SuperExpr) { "Catnip NBT dispatch needs an explicit receiver: $call" }
            }
            val helper = helper(project, call, types)
            actions += call to {
                val arguments = NodeList<Expression>()
                if (!method.isStatic) arguments.add(call.scope.orElseThrow().clone())
                call.arguments.forEach { arguments.add(it.clone()) }
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), call.nameAsString, arguments)
                call.comment.ifPresent { replacement.setComment(it.clone()) }
                check(call.replace(replacement)) { "Cannot replace Catnip NBT call: $call" }
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier !in arity) continue
            val method = runCatching { reference.resolve() }.getOrNull() ?: continue
            if (!legacy(method)) continue
            if (method.name in lerpedFloatMethods) {
                if (!createSnapshot.matches(project)) continue
                lerpedFloatUsed = true
            }
            require(isTypeQualifier(reference.scope, types)) {
                "A bound Catnip NBT reference requires preserving eager receiver evaluation: $reference"
            }
            val helper = helper(project, reference, types)
            actions += reference to {
                val replacement = reference.clone().setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(helper)))
                check(reference.replace(replacement)) { "Cannot replace Catnip NBT reference: $reference" }
            }
        }
        for (imported in unit.imports.filter { it.isStatic && !it.isAsterisk && it.nameAsString in staticImports }) {
            val helper = helper(project)
            val name = imported.nameAsString.substringAfterLast('.')
            actions += imported to { imported.setName("$helper.$name") }
            used = true
        }
        return actions
    }

    private fun legacy(method: ResolvedMethodDeclaration): Boolean {
        val owner = when (method.name) {
            in enumMethods -> NBT_HELPER
            in lerpedFloatMethods -> LERPED_FLOAT
            else -> BLOCK_FACE
        }
        if (method.declaringType().qualifiedName != owner || method.numberOfParams != arity[method.name] ||
            method.isStatic != (method.name !in lerpedFloatMethods && method.name != "serializeNBT")) return false
        val parameters = (0 until method.numberOfParams).map {
            val type = method.getParam(it).type.erasure()
            if (type.isReferenceType) type.asReferenceType().qualifiedName else type.describe()
        }
        return parameters == when (method.name) {
            "readEnum" -> listOf(COMPOUND, "java.lang.String", "java.lang.Class")
            "writeEnum" -> listOf(COMPOUND, "java.lang.String", "java.lang.Enum")
            "fromNBT" -> listOf(COMPOUND)
            "readNBT" -> listOf(COMPOUND, "boolean")
            else -> emptyList()
        }
    }

    private fun isTypeQualifier(scope: Expression, types: TypeSolver): Boolean {
        if (scope !is NameExpr && scope !is FieldAccessExpr && scope !is TypeExpr) return false
        val context = JavaParserFactory.getContext(scope, types)
        val text = scope.toString()
        return !context.solveSymbol(text.substringBefore('.')).isSolved && context.solveType(text).isSolved
    }

    private fun helper(project: Path, node: Node, types: TypeSolver): String {
        require(!JavaParserFactory.getContext(node, types).solveSymbol("com").isSolved) {
            "Catnip NBT helper package is shadowed: $node"
        }
        used = true
        return helper(project)
    }

    private fun helper(project: Path): String =
        "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.nbt.LegacyCatnipNbt"

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val qualified = helper(project)
        val floatMethods = if (lerpedFloatUsed) {
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCatnipLerpedFloatMethods.java.template"))
                .bufferedReader().use { it.readText() }.trimEnd() + "\n"
        } else ""
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCatnipNbt.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
            .replace("@LERPED_FLOAT_METHODS@", floatMethods)
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    companion object {
        private const val BLOCK_FACE = "net.createmod.catnip.math.BlockFace"
        private const val LERPED_FLOAT = "net.createmod.catnip.animation.LerpedFloat"
        private const val NBT_HELPER = "net.createmod.catnip.nbt.NBTHelper"
        private const val COMPOUND = "net.minecraft.nbt.CompoundTag"
        private val enumMethods = setOf("readEnum", "writeEnum")
        private val lerpedFloatMethods = setOf("readNBT", "writeNBT")
        private val arity = mapOf("serializeNBT" to 0, "fromNBT" to 1, "readEnum" to 3, "writeEnum" to 3, "readNBT" to 2, "writeNBT" to 0)
        private val staticImports = enumMethods.map { "$NBT_HELPER.$it" }.toSet() + "$BLOCK_FACE.fromNBT"
        val names = listOf(BLOCK_FACE, NBT_HELPER, LERPED_FLOAT) + arity.keys
    }
}

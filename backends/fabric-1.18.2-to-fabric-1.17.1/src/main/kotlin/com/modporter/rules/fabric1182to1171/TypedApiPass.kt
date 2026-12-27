package com.modporter.rules.fabric1182to1171

import com.sun.source.tree.BinaryTree
import com.sun.source.tree.CompilationUnitTree
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.LiteralTree
import com.sun.source.tree.MemberReferenceTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.NewClassTree
import com.sun.source.tree.ParenthesizedTree
import com.sun.source.tree.Tree
import com.sun.source.tree.TypeCastTree
import com.sun.source.tree.UnaryTree
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import java.util.Locale
import javax.lang.model.element.Element
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.ArrayType
import javax.lang.model.type.TypeKind
import javax.lang.model.type.TypeMirror
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Attribute both source sets in memory. No compiler output, classpath discovery or annotation processing. */
internal class TypedApiPass(private val plan: BackportPlan) {
    private data class Binding(val member: Member, val static: Boolean)
    private class Source(path: Path, private val text: String) :
        SimpleJavaFileObject(path.toUri(), JavaFileObject.Kind.SOURCE) {
        override fun getCharContent(ignoreEncodingErrors: Boolean) = text
    }

    fun planJava() {
        val java = plan.root.resolve("src/main/java")
        val resources = plan.root.resolve("src/main/resources")
        val inputs = linkedMapOf<Path, String>()
        for (file in plan.files()) {
            plan.location = file
            if (file.startsWith(resources)) continue
            require(file.startsWith(java) && file.fileName.toString().endsWith(".java")) {
                "Unverified source set or language: $file"
            }
            inputs[file] = plan.read(file)
        }
        require(inputs.isNotEmpty()) { "No Java sources in src/main/java" }
        val edits = mutableMapOf<Path, MutableList<Edit>>()
        val expected = attribute(inputs, plan.sdk.source, 17, edits)
        val outputs = inputs.mapValues { (file, _) -> plan.stage(file, edits[file].orEmpty()) }
        val actual = attribute(outputs, plan.sdk.target, 16, null)
        require(actual == expected) { "Member binding changed during target attribution" }
    }

    private fun attribute(
        files: Map<Path, String>, sdk: Endpoint, release: Int, edits: MutableMap<Path, MutableList<Edit>>?
    ): Map<Path, List<Binding>> {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Full JDK 17+ required" }
        val diagnostics = DiagnosticCollector<JavaFileObject>()
        val bindings = linkedMapOf<Path, List<Binding>>()
        compiler.getStandardFileManager(diagnostics, Locale.ROOT, Charsets.UTF_8).use { manager ->
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH, sdk.classpath)
            manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList())
            val options = listOf("--release", release.toString(), "-proc:none", "-implicit:none")
            val task = compiler.getTask(null, manager, diagnostics, options, null,
                files.map { Source(it.key, it.value) }) as JavacTask
            val units = task.parse().toList()
            task.analyze()
            diagnostics.diagnostics.firstOrNull { it.kind == Diagnostic.Kind.ERROR }?.let { diagnostic ->
                diagnostic.source?.let { plan.location = Path.of(it.toUri()) }
                plan.line = diagnostic.lineNumber.toInt().coerceAtLeast(1)
                throw BackportRefusal("Java $release attribution failed")
            }
            require(units.size == files.size) { "Incomplete Java attribution" }
            for (unit in units) {
                val file = Path.of(unit.sourceFile.toUri())
                plan.location = file
                plan.line = 1
                val pkg = unit.packageName?.toString().orEmpty() + "."
                require(listOf("net.minecraft.", "net.fabricmc.", "org.spongepowered.asm.mixin.").none { pkg.startsWith(it) }) {
                    "Project source shadows an SDK namespace"
                }
                val scanner = Scanner(task, unit, files.getValue(file), edits?.getOrPut(file) { mutableListOf() })
                scanner.scan(unit, Unit)
                bindings[file] = scanner.bindings
            }
        }
        return bindings
    }

    private inner class Scanner(
        val task: JavacTask, val unit: CompilationUnitTree, val text: String, val edits: MutableList<Edit>?
    ) : TreePathScanner<Unit, Unit>() {
        private val trees = Trees.instance(task)
        private val positions = trees.sourcePositions
        val bindings = mutableListOf<Binding>()

        private fun descriptor(type: TypeMirror): String = when (type.kind) {
            TypeKind.VOID -> "V"
            TypeKind.BOOLEAN -> "Z"
            TypeKind.BYTE -> "B"
            TypeKind.CHAR -> "C"
            TypeKind.SHORT -> "S"
            TypeKind.INT -> "I"
            TypeKind.LONG -> "J"
            TypeKind.FLOAT -> "F"
            TypeKind.DOUBLE -> "D"
            TypeKind.ARRAY -> "[" + descriptor((type as ArrayType).componentType)
            TypeKind.DECLARED -> {
                val element = task.types.asElement(type) as TypeElement
                "L" + task.elements.getBinaryName(element).toString().replace('.', '/') + ";"
            }
            else -> error("Unprovable descriptor $type")
        }

        private fun member(method: ExecutableElement): Member {
            val owner = method.enclosingElement as TypeElement
            val parameters = method.parameters.joinToString("") { descriptor(task.types.erasure(it.asType())) }
            return Member(task.elements.getBinaryName(owner).toString(), method.simpleName.toString(),
                "($parameters)" + descriptor(task.types.erasure(method.returnType)))
        }

        private fun guard(tree: Tree, symbol: Element?) {
            if (symbol == null) return
            val owner = when (symbol) {
                is TypeElement -> symbol
                else -> symbol.enclosingElement as? TypeElement
            } ?: return
            val name = owner.qualifiedName.toString()
            if (name.startsWith("org.spongepowered.asm.mixin.") || name.startsWith("com.llamalad7.mixinextras.")) {
                throw BackportRefusal("Unmapped Mixin selector or target")
            }
            if (!name.startsWith("net.minecraft.") && !name.startsWith("net.fabricmc.fabric.api.")) return
            val pos = positions.getStartPosition(unit, tree)
            if (pos >= 0) plan.line = unit.lineMap.getLineNumber(pos).toInt()
            if (forbiddenPackages.any { name.startsWith(it) } ||
                owner.simpleName.toString() in heightTypes || symbol.simpleName.toString() in heightMembers) {
                throw BackportRefusal("World generation or vertical bounds require a separate contract")
            }
        }

        override fun visitIdentifier(node: IdentifierTree, data: Unit) {
            guard(node, trees.getElement(currentPath))
            super.visitIdentifier(node, data)
        }

        override fun visitMemberSelect(node: MemberSelectTree, data: Unit) {
            guard(node, trees.getElement(currentPath))
            super.visitMemberSelect(node, data)
        }

        private fun number(value: Any?): Number? = if (value is Char) value.code else value as? Number

        // Javac supplies the promoted type at *each* node. Narrow int results before
        // evaluating their parents. A long shift distance never widens the left operand.
        private fun constant(path: TreePath): Number? {
            fun operand(tree: Tree) = constant(TreePath(path, tree))
            val kind = trees.getTypeMirror(path)?.kind ?: return null
            val value = when (val tree = path.leaf) {
                is LiteralTree -> return number(tree.value)
                is IdentifierTree, is MemberSelectTree ->
                    return number((trees.getElement(path) as? VariableElement)?.constantValue)
                is ParenthesizedTree -> return operand(tree.expression)
                is TypeCastTree -> {
                    val n = operand(tree.expression) ?: return null
                    return when (kind) {
                        TypeKind.BYTE -> n.toInt().toByte()
                        TypeKind.SHORT -> n.toInt().toShort()
                        TypeKind.CHAR -> n.toInt().toChar().code
                        TypeKind.INT -> n.toInt()
                        TypeKind.LONG -> n.toLong()
                        TypeKind.FLOAT -> n.toFloat()
                        TypeKind.DOUBLE -> n.toDouble()
                        else -> null
                    }
                }
                is UnaryTree -> {
                    val n = operand(tree.expression) ?: return null
                    when (tree.kind) {
                        Tree.Kind.UNARY_PLUS -> return n
                        Tree.Kind.UNARY_MINUS -> when (n) {
                            is Double -> return -n
                            is Float -> return -n
                            else -> -n.toLong()
                        }
                        Tree.Kind.BITWISE_COMPLEMENT -> n.toLong().inv()
                        else -> return null
                    }
                }
                is BinaryTree -> {
                    if (kind != TypeKind.INT && kind != TypeKind.LONG) return null
                    val a = operand(tree.leftOperand)?.toLong() ?: return null
                    val b = operand(tree.rightOperand)?.toLong() ?: return null
                    val distance = b.toInt() and (if (kind == TypeKind.INT) 31 else 63)
                    when (tree.kind) {
                        Tree.Kind.PLUS -> a + b
                        Tree.Kind.MINUS -> a - b
                        Tree.Kind.MULTIPLY -> a * b
                        Tree.Kind.DIVIDE -> if (b != 0L) a / b else return null
                        Tree.Kind.REMAINDER -> if (b != 0L) a % b else return null
                        Tree.Kind.AND -> a and b
                        Tree.Kind.OR -> a or b
                        Tree.Kind.XOR -> a xor b
                        Tree.Kind.LEFT_SHIFT -> a shl distance
                        Tree.Kind.RIGHT_SHIFT -> a shr distance
                        Tree.Kind.UNSIGNED_RIGHT_SHIFT ->
                            if (kind == TypeKind.INT) (a.toInt() ushr distance).toLong() else a ushr distance
                        else -> return null
                    }
                }
                else -> return null
            }
            return if (kind == TypeKind.INT) value.toInt() else value
        }

        private fun checkY(tree: Tree) {
            val pos = positions.getStartPosition(unit, tree)
            if (pos >= 0) plan.line = unit.lineMap.getLineNumber(pos).toInt()
            val y = constant(TreePath(currentPath, tree))?.toDouble()
                ?: throw BackportRefusal("Cannot prove the vertical block coordinate is in 0..255")
            if (!(y >= 0 && y < 256)) throw BackportRefusal("Block position depends on expanded world height")
        }

        override fun visitNewClass(node: NewClassTree, data: Unit) {
            val constructor = trees.getElement(currentPath) as? ExecutableElement ?: error("Unresolved constructor")
            guard(node, constructor)
            val owner = (constructor.enclosingElement as TypeElement).qualifiedName.toString()
            if (owner in positionTypes && node.arguments.size == 3) {
                checkY(node.arguments[1])
            }
            super.visitNewClass(node, data)
        }

        override fun visitMemberReference(node: MemberReferenceTree, data: Unit) {
            val symbol = trees.getElement(currentPath)
            guard(node, symbol)
            if (symbol is ExecutableElement && member(symbol).owner in YarnNames.owners) {
                error("Method reference requires a separate Yarn contract")
            }
            super.visitMemberReference(node, data)
        }

        override fun visitMethodInvocation(node: MethodInvocationTree, data: Unit) {
            val method = trees.getElement(currentPath) as? ExecutableElement
                ?: error("Unresolved invocation")
            guard(node, method)
            val owner = (method.enclosingElement as TypeElement).qualifiedName.toString()
            if (owner in positionTypes && method.simpleName.contentEquals("<init>") && node.arguments.size == 3) {
                checkY(node.arguments[1])
            }
            if (owner.startsWith("net.minecraft.") || owner.startsWith("net.fabricmc.")) {
                val old = member(method)
                val projected = if (edits != null && old.owner in YarnNames.owners && old.name != "<init>") {
                    plan.sdk.source.mappings.project(old, plan.sdk.target.mappings).also { plan.verifiedCalls++ }
                } else old
                bindings += Binding(projected, Modifier.STATIC in method.modifiers)
                if (old != projected) {
                    val select = node.methodSelect as? MemberSelectTree ?: error("Unqualified Yarn call: $old")
                    val end = positions.getEndPosition(unit, select).toInt()
                    val start = end - old.name.length
                    require(start >= 0 && end <= text.length && select.identifier.toString() == old.name &&
                        text.substring(start, end) == old.name) { "No exact method token for $old" }
                    // Capture the existing receiver and argument list by retaining their original spans.
                    // Nested calls get their own disjoint token edits. No expression is copied or hoisted.
                    requireNotNull(edits).add(Edit(start, old.name, projected.name))
                }
            }
            super.visitMethodInvocation(node, data)
        }
    }

    companion object {
        private val positionTypes = setOf("net.minecraft.util.math.BlockPos", "net.minecraft.util.math.BlockPos.Mutable")
        private val forbiddenPackages = listOf("net.minecraft.world.gen.", "net.minecraft.world.biome.",
            "net.minecraft.world.dimension.", "net.minecraft.structure.", "net.fabricmc.fabric.api.biome.",
            "net.fabricmc.fabric.api.structure.")
        private val heightTypes = setOf("HeightLimitView", "Heightmap", "VerticalBlockSample", "ChunkSectionPos")
        private val heightMembers = setOf("getBottomY", "getTopY", "getHeight", "getBottomSectionCoord",
            "getTopSectionCoord", "getSectionIndex", "getSectionIndexFromSectionCoord", "countVerticalSections",
            "getSectionCoord", "isOutOfHeightLimit", "getLogicalHeight", "getMinimumY", "getSeaLevel",
            "getMinBuildHeight", "getMaxBuildHeight", "getHeightLimitView", "getMinY", "getMaxY",
            "MIN_HEIGHT", "MAX_HEIGHT", "MIN_Y", "MAX_Y", "WORLD_HEIGHT", "MIN_BUILD_HEIGHT", "MAX_BUILD_HEIGHT")
    }
}

package com.modporter.rules.fabric1182to1171

import com.sun.source.tree.CompilationUnitTree
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.LiteralTree
import com.sun.source.tree.MemberReferenceTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.NewClassTree
import com.sun.source.tree.ParenthesizedTree
import com.sun.source.tree.Tree
import com.sun.source.tree.UnaryTree
import com.sun.source.util.JavacTask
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
                error("Java $release attribution failed: " + diagnostic.getMessage(Locale.ROOT))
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
                error("Unmapped Mixin selector or target: $name")
            }
            if (!name.startsWith("net.minecraft.") && !name.startsWith("net.fabricmc.fabric.api.")) return
            val pos = positions.getStartPosition(unit, tree)
            if (pos >= 0) plan.line = unit.lineMap.getLineNumber(pos).toInt()
            require(forbiddenPackages.none { name.startsWith(it) } &&
                owner.simpleName.toString() !in heightTypes && symbol.simpleName.toString() !in heightMembers) {
                "World generation or vertical bounds require a separate contract: $name.${symbol.simpleName}"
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

        private fun constant(tree: Tree): Double? = when (tree) {
            is LiteralTree -> (tree.value as? Number)?.toDouble()
            is ParenthesizedTree -> constant(tree.expression)
            is UnaryTree -> when (tree.kind) {
                Tree.Kind.UNARY_MINUS -> constant(tree.expression)?.let { -it }
                Tree.Kind.UNARY_PLUS -> constant(tree.expression)
                else -> null
            }
            is IdentifierTree, is MemberSelectTree -> {
                val variable = trees.getElement(trees.getPath(unit, tree)) as? VariableElement
                (variable?.constantValue as? Number)?.toDouble()
            }
            else -> null
        }

        override fun visitNewClass(node: NewClassTree, data: Unit) {
            val constructor = trees.getElement(currentPath) as? ExecutableElement ?: error("Unresolved constructor")
            guard(node, constructor)
            val owner = (constructor.enclosingElement as TypeElement).qualifiedName.toString()
            if (owner in positionTypes && node.arguments.size == 3) {
                constant(node.arguments[1])?.let { y ->
                    require(y >= 0 && y < 256) { "Block position depends on expanded world height: $y" }
                }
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
            if (owner.startsWith("net.minecraft.") || owner.startsWith("net.fabricmc.")) {
                val old = member(method)
                val projected = if (edits != null && old.owner in YarnNames.owners && old.name != "<init>") {
                    plan.sdk.source.mappings.project(old, plan.sdk.target.mappings)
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

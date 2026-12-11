package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import javax.lang.model.element.*
import javax.tools.*

/** Field migration limited to two exact SDKs and a complete validated source-only cohort. */
internal object ForgeTypedBlocksFieldPlanner {
    private const val owner = "net.minecraft.init.Blocks"
    private const val block = "net.minecraft.block."
    private data class Field(val old: String, val target: String, val descriptorType: String, val srg: String)
    private val catalog = listOf(
        Field("grass", "GRASS", "BlockGrass", "field_150349_c"), Field("dirt", "DIRT", "Block", "field_150346_d"),
        Field("flowing_water", "FLOWING_WATER", "BlockDynamicLiquid", "field_150358_i"), Field("water", "WATER", "BlockStaticLiquid", "field_150355_j"),
        Field("sand", "SAND", "BlockSand", "field_150354_m"), Field("gravel", "GRAVEL", "Block", "field_150351_n"),
        Field("vine", "VINE", "Block", "field_150395_bd"), Field("sapling", "SAPLING", "Block", "field_150345_g"),
        Field("flowing_lava", "FLOWING_LAVA", "BlockDynamicLiquid", "field_150356_k"), Field("lava", "LAVA", "BlockStaticLiquid", "field_150353_l"),
        Field("log2", "LOG2", "Block", "field_150363_s"), Field("leaves2", "LEAVES2", "BlockLeaves", "field_150361_u")
    ).associateBy(Field::old)
    private data class Site(val start: Int, val end: Int, val field: Field)

    fun prepare(path: Path, before: String, oldSdk: Path, targetSdk: Path): String {
        require("\\u" !in before) { "Escaped Java is not supported by the Blocks compiler proof" }
        val planned = try {
            analyze(path, before, oldSdk, "old") { graph -> select(graph, before) }.sortedBy(Site::end)
        } catch (oldFailure: AttributionFailure) {
            // A valid target-shaped file is a no-op, never justification for editing an unresolved old file.
            try {
                analyze(path, before, targetSdk, "target") { graph -> verifyAlreadyTarget(graph) }
            } catch (newFailure: AttributionFailure) {
                throw oldFailure
            }
            return before
        }
        if (planned.isEmpty()) return before
        var shift = 0
        val expected = sortedMapOf<Int, Pair<Int,Field>>()
        for (site in planned) {
            val start = site.start + shift
            val end = site.end + shift + site.field.target.length - site.field.old.length
            require(expected.put(end, start to site.field) == null) { "Conflicting Blocks edits" }
            shift += site.field.target.length - site.field.old.length
        }
        val after = StringBuilder(before).apply {
            planned.asReversed().forEach { s -> replace(s.end - s.field.old.length, s.end, s.field.target) }
        }.toString()
        analyze(path, after, targetSdk, "target") { graph -> checkFinal(graph, expected) }
        return after
    }

    private class AttributionFailure(message: String) : IllegalArgumentException(message)
    private data class Scope(val unit: CompilationUnitTree, val trees: Trees)
    private fun <R> analyze(file: Path, text: String, sdk: Path, side: String, block: (Scope) -> R): R {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "A full JDK is required for Blocks attribution" }
        val diag = DiagnosticCollector<JavaFileObject>()
        return compiler.getStandardFileManager(diag, null, Charsets.UTF_8).use { f ->
            f.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList<Path>())
            f.setLocationFromPaths(StandardLocation.CLASS_PATH, listOf(sdk))
            val src = object : SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
                override fun getCharContent(ignore: Boolean): CharSequence = text
            }
            val task = compiler.getTask(null, f, diag, listOf("-proc:none", "-source", "8", "-target", "8"),
                null, listOf(src)) as JavacTask
            val unit = task.parse().single()
            val pkg = unit.packageName?.toString().orEmpty()
            require(pkg != "net.minecraft" && !pkg.startsWith("net.minecraft.") &&
                pkg != "net.minecraftforge" && !pkg.startsWith("net.minecraftforge.")) {
                "Authored stock namespace conflicts with Blocks ownership"
            }
            task.analyze()
            val errors = diag.diagnostics.filter { it.kind == Diagnostic.Kind.ERROR }
            if (errors.isNotEmpty()) throw AttributionFailure(
                "$side javac attribution rejected the complete Blocks source (first error at line " + errors.first().lineNumber + ")"
            )
            block(Scope(unit, Trees.instance(task)))
        }
    }



    private fun Scope.stockType(x: Element?): Boolean {
        val t = x as? TypeElement ?: return false
        return t.qualifiedName.contentEquals(owner) && trees.getPath(t) == null
    }

    private fun Scope.stockField(x: Element?, spec: Field, name: String): Boolean {
        val v = x as? VariableElement ?: return false
        return v.kind == ElementKind.FIELD && stockType(v.enclosingElement) &&
            v.modifiers == setOf(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL) &&
            v.simpleName.contentEquals(name) && v.asType().toString() == block + spec.descriptorType
    }

    private fun looksLikeBlocks(tree: ExpressionTree): Boolean =
        tree.toString() == "Blocks" || tree.toString() == owner

    private fun verifyAlreadyTarget(scope: Scope) {
        object : TreePathScanner<Unit,Unit>() {
            override fun visitMemberSelect(node: MemberSelectTree, ignored: Unit?) {
                require(node.identifier.toString() !in catalog || !looksLikeBlocks(node.expression)) {
                    "Legacy or shadowed Blocks selector cannot be treated as a migrated no-op"
                }
                super.visitMemberSelect(node,ignored)
            }
        }.scan(scope.unit,null)
    }

    private fun select(scope: Scope, source: String): List<Site> = with(scope) {
        val sites = mutableListOf<Site>()
        object : TreePathScanner<Unit,Unit>() {
            override fun visitImport(node: ImportTree, ignored: Unit?) {
                val name = node.qualifiedIdentifier.toString()
                require(!node.isStatic || !name.startsWith(owner + ".") ||
                    (name.substringAfterLast('.') !in catalog && !name.endsWith(".*"))) {
                    "Static Blocks imports are outside the explicit qualifier profile"
                }
                super.visitImport(node, ignored)
            }

            override fun visitMemberSelect(node: MemberSelectTree, ignored: Unit?) {
                val hit = catalog[node.identifier.toString()]
                if (hit != null && (looksLikeBlocks(node.expression) ||
                    stockField(trees.getElement(currentPath), hit, hit.old))) {
                    require(stockField(trees.getElement(currentPath), hit, hit.old)) {
                        "Legacy Blocks selector does not belong to the native typed owner"
                    }
                    require(stockType(trees.getElement(TreePath(currentPath, node.expression)))) {
                        "Only a selected stock Blocks type qualifier is supported; leave access through authored or evaluated qualifier held"
                    }
                    val start = trees.sourcePositions.getStartPosition(unit,node).toInt()
                    val end = trees.sourcePositions.getEndPosition(unit,node).toInt()
                    require(start >= 0 && end in (start+hit.old.length+1)..source.length &&
                        source.substring(end-hit.old.length,end) == hit.old) { "No exact old Blocks field token at attributed source range" }
                    sites.add(Site(start,end,hit))
                }
                super.visitMemberSelect(node, ignored)
            }
        }.scan(unit, null)
        sites
    }

    private fun checkFinal(scope: Scope, expected: Map<Int, Pair<Int,Field>>) = with(scope) {
        val actual = mutableSetOf<Int>()
        object : TreePathScanner<Unit,Unit>() {
            override fun visitMemberSelect(node: MemberSelectTree, ignored: Unit?) {
                val end = trees.sourcePositions.getEndPosition(unit,node).toInt()
                val match = expected[end]
                if (match != null && trees.sourcePositions.getStartPosition(unit,node).toInt() == match.first) {
                    require(stockField(trees.getElement(currentPath), match.second, match.second.target) &&
                        stockType(trees.getElement(TreePath(currentPath, node.expression)))) {
                        "Staged Blocks field does not match target stock owner/descriptor for ${match.second.srg}"
                    }
                    actual.add(end)
                }
                super.visitMemberSelect(node, ignored)
            }
        }.scan(unit, null)
        require(actual == expected.keys) { "Missing staged target Blocks field at an expected exact range" }
    }
}

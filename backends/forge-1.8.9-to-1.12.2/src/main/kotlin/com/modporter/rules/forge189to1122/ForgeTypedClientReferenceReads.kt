package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.ReportNote
import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import java.util.Locale
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.tools.*

internal class ForgeTypedClientReferenceReadsPass(manifest: Path) : ForgeTypedPinnedSelectorPass(
    manifest, ForgeTypedClientReferenceReadsPass.profile,
    "Forge client reference reads (scoped)", "Retain a direct stock client field read",
    ReportNote("Direct references, not a client run",
        "Both SDKs attribute the selected fields and their receivers. Other target errors may remain. " +
            "No lifecycle, startup, rendering or complete compilation proof."),
    ForgeTypedClientReferenceReads::prepare
) {
    companion object {
        const val profile = "forge1122-typed-client-reference-reads-v1"
    }
}

/**
 * Migrate only public, mutable client reference reads in a clean old graph. Other APIs
 * may still be unresolved on the target. This is a separate opt-in, not a fallback
 * for the complete-graph field profile or the primitive-math/slot/world cohort.
 */
internal object ForgeTypedClientReferenceReads {
    private val schema = ForgeTypedMinecraftClientFieldPass.clientReferences
    private val byNext = schema.fields.associateBy { it.target }
    private const val maxErrors = 2000
    private const val screen = "net.minecraft.client.gui.GuiScreen"

    private data class Site(val file: Path, val dot: Int)
    private data class Read(val site: Site, val line: Int, val field: NativeRegistryField, val receiver: String)
    private data class Problem(val site: Site, val start: Int, val end: Int, val code: String, val message: String)
    private data class Scan(val reads: List<Read>, val errors: List<Problem>)
    private fun held(file: Path, line: Int, reason: String): Nothing =
        throw ForgeTypedRegistryFieldPlanner.HeldField(file, maxOf(1, line), reason)

    fun prepare(
        texts: Map<Path, String>, old: List<Path>, target: List<Path>
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(texts.values.none { "\\u" in it }) { "Escaped Java cannot prove a client reference preimage" }
        if (texts.values.none { source -> schema.fields.any { it.old in source } }) return emptyList()
        val originals = scan(texts, old, true)
        if (originals.reads.isEmpty()) return emptyList()
        val edits = originals.reads.groupBy { it.site.file }.mapValues { e -> e.value.sortedBy { it.site.dot } }
        val candidates = mutableMapOf<Site, Read>()
        val revised = texts.toMutableMap()
        for ((file, reads) in edits) {
            val text = StringBuilder(texts.getValue(file))
            var delta = 0
            for (read in reads) {
                val at = read.site.copy(dot = read.site.dot + delta)
                val start = at.dot + 1
                val from = read.field.old
                require(candidates.put(at, read.copy(site = at)) == null && text.substring(start, start + from.length) == from) {
                    "Overlapping or inconsistent client reference"
                }
                text.replace(start, start + from.length, read.field.target)
                delta += read.field.target.length - from.length
            }
            revised[file] = text.toString()
        }

        // javac points a missing member diagnostic at the dot. No unlocated, truncated,
        // reclassified or additional target error is allowed to disappear with that dot.
        val unresolved = originals.reads.associateBy { it.site }.toMutableMap()
        val before = scan(texts, target, null)
        val expected = before.errors.mapNotNull { issue ->
            val removed = unresolved.remove(issue.site)
            if (removed != null) {
                if (issue.code != "compiler.err.cant.resolve.location" ||
                    issue.end != issue.site.dot + 1 + removed.field.old.length || issue.start !in 0 until issue.site.dot)
                    held(issue.site.file, removed.line, "Not a missing target client field")
                null
            } else {
                fun translate(original: Int, boundary: Boolean): Int {
                    var offset = 0
                    for (read in edits[issue.site.file].orEmpty()) {
                        if (original < read.site.dot || (boundary && original == read.site.dot)) break
                        if (original <= read.site.dot + read.field.old.length)
                            held(issue.site.file, read.line, "Ambiguous target client field diagnostic")
                        offset += read.field.target.length - read.field.old.length
                    }
                    return original + offset
                }
                issue.copy(site = issue.site.copy(dot = translate(issue.site.dot, false)),
                    start = translate(issue.start, true), end = translate(issue.end, true))
            }
        }
        unresolved.values.firstOrNull()?.let {
            held(it.site.file, it.line, "The missing client field does not have a distinct target diagnostic")
        }
        val after = scan(revised, target, false, candidates.keys)
        val anchor = originals.reads.first()
        if (after.reads.size != candidates.size || after.reads.associateBy { it.site } != candidates)
            held(anchor.site.file, anchor.line, "A staged client field or receiver did not retain its exact role")
        if (after.errors.groupingBy { it }.eachCount() != expected.groupingBy { it }.eachCount())
            held(anchor.site.file, anchor.line, "The client selection changes another target diagnostic")
        return edits.map { (file, reads) ->
            ForgeTypedRegistryFieldPlanner.Prepared(file, revised.getValue(file), reads.map { it.line })
        }
    }

    private fun scan(
        texts: Map<Path, String>, cp: List<Path>, old: Boolean?, selected: Set<Site> = emptySet()
    ): Scan {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "A full JDK is required for reference reads" }
        val diag = DiagnosticCollector<JavaFileObject>()
        return compiler.getStandardFileManager(diag, Locale.ROOT, Charsets.UTF_8).use { files ->
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList<Path>())
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, cp)
            val paths = texts.keys.associateBy(Path::toUri)
            val inputs = texts.map { (file, text) ->
                object : SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
                    override fun getCharContent(ignore: Boolean): CharSequence = text
                }
            }
            val options = listOf("-proc:none", "-source", "8", "-target", "8", "-Xmaxerrs", maxErrors.toString())
            val task = compiler.getTask(null, files, diag, options, null, inputs) as JavacTask
            val units = task.parse().toList()
            require(units.size == texts.size && units.map { it.sourceFile.toUri() }.toSet() == paths.keys) {
                "Incomplete client compiler graph"
            }
            for (unit in units) {
                val pkg = unit.packageName?.toString().orEmpty()
                require(pkg != "net.minecraft" && !pkg.startsWith("net.minecraft.") &&
                    pkg != "net.minecraftforge" && !pkg.startsWith("net.minecraftforge.")) {
                    "Authored stock namespace conflicts with client ownership"
                }
            }
            require(diag.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }) { "Malformed Java client graph" }
            // A comment mentioning the old spelling must not turn a second pass into an old compile.
            if (old == true) {
                var any = false
                val finder = object : TreePathScanner<Unit, Unit>() {
                    override fun visitMemberSelect(node: MemberSelectTree, p: Unit) {
                        if (node.identifier.toString() in schema.byOldName) any = true
                        super.visitMemberSelect(node, p)
                    }
                }
                units.forEach { finder.scan(it, Unit) }
                if (!any) return@use Scan(emptyList(), emptyList())
            }
            task.analyze()
            val diagnostics = diag.diagnostics.filter { it.kind == Diagnostic.Kind.ERROR }
            require(diagnostics.size < maxErrors) { "Possibly truncated javac reference diagnostics" }
            if (old == true && diagnostics.isNotEmpty()) {
                val first = diagnostics.first()
                held(paths.getValue(requireNotNull(first.source).toUri()), first.lineNumber.toInt(),
                    "The complete old client source graph does not attribute cleanly")
            }
            val errors = diagnostics.map {
                val file = paths.getValue(requireNotNull(it.source).toUri())
                require(it.position in 0L..texts.getValue(file).length.toLong()) { "Unlocated javac client diagnostic" }
                val extent = -1L..texts.getValue(file).length.toLong()
                require(it.startPosition in extent && it.endPosition in extent) { "Invalid client diagnostic range" }
                Problem(Site(file, it.position.toInt()), it.startPosition.toInt(), it.endPosition.toInt(),
                    it.code, it.getMessage(Locale.ROOT))
            }
            val trees = Trees.instance(task)
            val reads = mutableListOf<Read>()
            if (old != null) for (unit in units) {
                val file = paths.getValue(unit.sourceFile.toUri())
                val scope = ForgeTypedRegistryFieldPlanner.Scope(file, unit, trees, task.elements)
                scope.collect(texts.getValue(file), old, selected, reads)
            }
            Scan(reads, errors)
        }
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.collect(
        text: String, old: Boolean, selected: Set<Site>, reads: MutableList<Read>
    ) {
        val positions = trees.sourcePositions
        fun stock(t: Element?, name: String) = t is TypeElement && t.qualifiedName.contentEquals(name) &&
            trees.getPath(t) == null && elements.getTypeElement(name) == t
        fun declared(t: javax.lang.model.type.TypeMirror?, name: String) =
            t?.kind == TypeKind.DECLARED && stock((t as DeclaredType).asElement(), name)

        fun receiver(path: TreePath, line: Int): String {
            val leaf = path.leaf
            fun deny(): Nothing = held(file, line, "Unsupported client receiver or dispatch")
            if (!declared(trees.getTypeMirror(path), schema.owner)) deny()
            if (leaf is MethodInvocationTree) {
                val call = leaf.methodSelect as? MemberSelectTree ?: deny()
                val methodPath = TreePath(path, call)
                val method = trees.getElement(methodPath) as? ExecutableElement ?: deny()
                if (!stock(method.enclosingElement, schema.owner) || !method.simpleName.contentEquals("getMinecraft") ||
                    !stock(trees.getElement(TreePath(methodPath, call.expression)), schema.owner) ||
                    !declared(method.returnType, schema.owner) || !method.modifiers.containsAll(setOf(Modifier.PUBLIC, Modifier.STATIC)) ||
                    method.parameters.isNotEmpty() || leaf.arguments.isNotEmpty() || leaf.typeArguments.isNotEmpty()) deny()
                return "singleton"
            }
            if (leaf !is IdentifierTree &&
                (leaf !is MemberSelectTree || (leaf.expression as? IdentifierTree)?.name?.contentEquals("this") != true)) deny()
            val variable = trees.getElement(path) as? VariableElement ?: deny()
            if (!declared(variable.asType(), schema.owner)) deny()
            if (variable.kind == ElementKind.PARAMETER && leaf is IdentifierTree) return "parameter:" + variable.simpleName
            val owner = variable.enclosingElement as? TypeElement ?: deny()
            if (variable.kind != ElementKind.FIELD || Modifier.STATIC in variable.modifiers) deny()
            if (stock(owner, screen) && variable.simpleName.contentEquals("mc") && leaf is MemberSelectTree &&
                Modifier.PUBLIC in variable.modifiers && Modifier.FINAL !in variable.modifiers) return "screen.mc"
            if (owner.qualifiedName.isEmpty() || trees.getPath(variable) == null ||
                !variable.modifiers.containsAll(setOf(Modifier.PRIVATE, Modifier.FINAL))) deny()
            return "field:" + owner.qualifiedName + "." + variable.simpleName
        }

        object : TreePathScanner<Unit, Unit>() {
            override fun visitMemberSelect(node: MemberSelectTree, p: Unit) {
                super.visitMemberSelect(node, p)
                val spelling = node.identifier.toString()
                val field = (if (old) schema.byOldName else byNext)[spelling] ?: return
                val dot = positions.getEndPosition(unit, node.expression).toInt()
                val site = Site(file, dot)
                if (!old && site !in selected) return
                val line = unit.lineMap.getLineNumber(dot.toLong().coerceAtLeast(0)).toInt()
                if (dot < 0 || !text.startsWith("." + spelling, dot) ||
                    positions.getEndPosition(unit, node).toInt() != dot + 1 + spelling.length)
                    held(file, line, "Only contiguous client reference tokens are supported")
                val variable = trees.getElement(currentPath) as? VariableElement
                    ?: held(file, line, "Unresolved client field")
                if (!stock(variable.enclosingElement, schema.owner) || variable.kind != ElementKind.FIELD ||
                    Modifier.PUBLIC !in variable.modifiers || Modifier.STATIC in variable.modifiers ||
                    Modifier.FINAL in variable.modifiers || !declared(variable.asType(), field.descriptorType) ||
                    !declared(trees.getTypeMirror(currentPath), field.descriptorType))
                    held(file, line, "The exact stock mutable client field is required")
                var path = currentPath
                while (path.parentPath?.leaf is ParenthesizedTree) path = path.parentPath
                val parent = path.parentPath?.leaf
                if ((parent is AssignmentTree && parent.variable === path.leaf) ||
                    (parent is CompoundAssignmentTree && parent.variable === path.leaf) ||
                    (parent is UnaryTree && parent.kind in setOf(Tree.Kind.PREFIX_INCREMENT, Tree.Kind.PREFIX_DECREMENT,
                        Tree.Kind.POSTFIX_INCREMENT, Tree.Kind.POSTFIX_DECREMENT)))
                    held(file, line, "Client field writes are not reads")
                reads += Read(site, line, field, receiver(TreePath(currentPath, node.expression), line))
            }
        }.scan(unit, Unit)
    }
}

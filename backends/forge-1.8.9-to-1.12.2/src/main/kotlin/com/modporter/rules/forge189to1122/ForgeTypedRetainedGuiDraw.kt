package com.modporter.rules.forge189to1122

import com.sun.source.tree.ClassTree
import com.sun.source.tree.ExpressionStatementTree
import com.sun.source.tree.MemberReferenceTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.MethodTree
import com.sun.source.tree.Tree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.NestingKind
import javax.lang.model.element.TypeElement
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/** A source-only, closed receiver contract; no open legacy callback signature is removed. */
internal object ForgeTypedRetainedGuiDraw {
    private const val owner = "net.minecraft.client.gui.GuiButton"
    private const val client = "net.minecraft.client.Minecraft"
    private val legacy = listOf(client, "int", "int")
    private val target = legacy + "float"
    private val flags = setOf(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
    private val parms = listOf("legacyClient", "legacyMouseX", "legacyMouseY", "nativePartialTick")
    private data class Edit(val start: Int, val end: Int, val after: String)
    private data class Site(val owner: String, val body: String, val line: Int, val edits: List<Edit>)

    fun prepare(
        planner: ForgeTypedRegistryFieldPlanner,
        sources: Map<Path, String>,
        oldSdk: Path,
        targetSdk: Path,
        writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact GUI draw callback profile" }
        val selected = planner.analyze(sources, listOf(oldSdk), "old") { graph ->
            val proposals = graph.associate { scope -> scope.file to oldSites(scope, sources.getValue(scope.file)) }
            if (proposals.values.any { it.isNotEmpty() })
                graph.forEach { scope -> guardCohortReferences(scope, sources.getValue(scope.file)) }
            proposals
        }.filterValues { it.isNotEmpty() }
        require(!writing || selected.size <= 1) { "The GUI draw profile can write only one guarded Java file" }
        if (selected.isEmpty()) return emptyList()

        val staged = sources.toMutableMap()
        val prepared = selected.map { (file, sites) ->
            val edits = sites.flatMap(Site::edits).sortedBy(Edit::start)
            require(edits.zipWithNext().none { (x, y) -> x.end > y.start }) { "Conflicting GUI draw edits" }
            val original = sources.getValue(file)
            val changed = StringBuilder(original).apply {
                edits.asReversed().forEach { replace(it.start, it.end, it.after) }
            }.toString()
            staged[file] = changed
            ForgeTypedRegistryFieldPlanner.Prepared(file, changed, sites.map(Site::line))
        }

        planner.analyze(staged, listOf(targetSdk), "target") { graph ->
            graph.forEach { scope -> selected[scope.file]?.let { verify(scope, staged.getValue(scope.file), it) } }
        }
        return prepared
    }

    private fun method(e: ExecutableElement, params: List<String>): Boolean =
        e.simpleName.contentEquals("drawButton") && !e.isVarArgs &&
            e.modifiers == setOf(Modifier.PUBLIC) && e.returnType.kind == TypeKind.VOID &&
            e.parameters.map { it.asType().toString() } == params

    private fun ForgeTypedRegistryFieldPlanner.Scope.stock(params: List<String>): ExecutableElement {
        val type = requireNotNull(elements.getTypeElement(owner)) { "Missing native GuiButton declaration" }
        require(trees.getPath(type) == null) { "GuiButton is not the exact stock declaration" }
        return type.enclosedElements.filterIsInstance<ExecutableElement>().singleOrNull { method(it, params) }
            ?: throw IllegalArgumentException("Missing exact native GuiButton.drawButton descriptor")
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.span(node: Tree, source: String): IntRange {
        val pos = trees.sourcePositions
        val start = pos.getStartPosition(unit, node).toInt()
        val end = pos.getEndPosition(unit, node).toInt()
        require(start >= 0 && end in (start + 1)..source.length) { "No exact GUI callback scope" }
        return start until end
    }

    private fun oldSites(scope: ForgeTypedRegistryFieldPlanner.Scope, source: String): List<Site> = with(scope) {
        val native = stock(legacy)
        val matches = mutableListOf<Site>()
        object : TreePathScanner<Unit, Unit>() {
            override fun visitMethod(node: MethodTree, unused: Unit?) {
                val item = trees.getElement(currentPath) as? ExecutableElement
                val declaring = item?.enclosingElement as? TypeElement
                if (item != null && declaring != null && elements.overrides(item, native, declaring)) {
                    val methodSpan = span(node, source)
                    val line = unit.lineMap.getLineNumber(methodSpan.first.toLong()).toInt()
                    fun hold(reason: String): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(file, line, reason)
                    val type = currentPath.parentPath?.leaf as? ClassTree
                    val parent = (declaring.superclass as? DeclaredType)?.asElement()
                    if (!method(item, legacy) || declaring.nestingKind != NestingKind.MEMBER || declaring.modifiers != flags ||
                        parent != native.enclosingElement || type == null || type.implementsClause.isNotEmpty() ||
                        declaring.typeParameters.isNotEmpty() || item.typeParameters.isNotEmpty() ||
                        node.body == null || node.throws.isNotEmpty() ||
                        declaring.enclosedElements.filterIsInstance<ExecutableElement>().any {
                            it.simpleName.contentEquals("drawButton") && (it.isVarArgs || it.parameters.size == target.size)
                        }) hold("Only a closed private static final direct GuiButton callback with no four-argument or variadic author overload is supported")
                    // Nested receiver trees cannot be smuggled through a super call or reference.
                    object : TreePathScanner<Unit, Unit>() {
                        override fun visitMethodInvocation(call: MethodInvocationTree, ignored: Unit?) {
                            val sel = call.methodSelect as? MemberSelectTree
                            if (sel?.identifier?.contentEquals("drawButton") == true &&
                                (sel.expression.toString() == "super" || sel.expression.toString().endsWith(".super")))
                                hold("Legacy super.drawButton needs its separate partial-tick migration")
                            super.visitMethodInvocation(call, ignored)
                        }
                        override fun visitMemberReference(ref: MemberReferenceTree, ignored: Unit?) {
                            if (ref.name.contentEquals("drawButton")) hold("Legacy drawButton member references are outside this profile")
                            super.visitMemberReference(ref, ignored)
                        }
                    }.scan(TreePath(currentPath, node.body), null)
                    val annotations = node.modifiers.annotations
                    val edits = mutableListOf<Edit>()
                    if (annotations.isNotEmpty()) {
                        if (annotations.size != 1) hold("The callback has annotations that cannot be mirrored safely")
                        val annotation = annotations.single()
                        val ap = TreePath(TreePath(currentPath, node.modifiers), annotation)
                        val symbol = trees.getElement(TreePath(ap, annotation.annotationType)) as? TypeElement
                        if (symbol?.qualifiedName?.contentEquals("java.lang.Override") != true)
                            hold("Only the exact Java Override source annotation can be removed")
                        val at = span(annotation, source)
                        edits.add(Edit(at.first, at.last + 1, ""))
                    }
                    val newline = if ("\r\n" in source) "\r\n" else "\n"
                    val wrapper = newline + "    @java.lang.Override" + newline +
                        "    public void drawButton($client ${parms[0]}, int ${parms[1]}, int ${parms[2]}, float ${parms[3]}) {" +
                        newline + "        this.drawButton(${parms.take(3).joinToString(", ")});" + newline + "    }"
                    edits.add(Edit(methodSpan.last + 1, methodSpan.last + 1, wrapper))
                    val body = source.substring(span(node.body, source))
                    matches.add(Site(declaring.qualifiedName.toString(), body, line, edits))
                }
                super.visitMethod(node, unused)
            }
        }.scan(unit, null)
        require(matches.map(Site::owner).distinct().size == matches.size) { "Ambiguous old GUI callback owners" }
        matches
    }

    private fun guardCohortReferences(scope: ForgeTypedRegistryFieldPlanner.Scope, source: String) = with(scope) {
        object : TreePathScanner<Unit, Unit>() {
            override fun visitMemberReference(ref: MemberReferenceTree, ignored: Unit?) {
                if (ref.name.contentEquals("drawButton")) {
                    val start = span(ref, source).first
                    throw ForgeTypedRegistryFieldPlanner.HeldField(file, unit.lineMap.getLineNumber(start.toLong()).toInt(),
                        "A cohort drawButton member reference could change overload binding")
                }
                super.visitMemberReference(ref, ignored)
            }
        }.scan(unit, null)
    }

    private fun verify(scope: ForgeTypedRegistryFieldPlanner.Scope, source: String, sites: List<Site>) = with(scope) {
        val native = stock(target)
        val proof = sites.associateBy(Site::owner)
        val seen = mutableSetOf<String>()
        object : TreePathScanner<Unit, Unit>() {
            override fun visitMethod(node: MethodTree, unused: Unit?) {
                val item = trees.getElement(currentPath) as? ExecutableElement
                val declaring = item?.enclosingElement as? TypeElement
                val key = declaring?.qualifiedName?.toString()
                val spec = proof[key]
                if (item != null && declaring != null && spec != null && method(item, target)) {
                    require(elements.overrides(item, native, declaring)) { "Staged callback is not the exact target native override" }
                    val retained = declaring.enclosedElements.filterIsInstance<ExecutableElement>().singleOrNull { method(it, legacy) }
                        ?: throw IllegalArgumentException("Original three-argument author callback was not retained")
                    val legacyBody = ((trees.getTree(retained) as? MethodTree)?.body)
                        ?: throw IllegalArgumentException("Missing preserved author callback body")
                    require(source.substring(span(legacyBody, source)) == spec.body) { "Authored callback body changed" }
                    val stm = node.body?.statements?.singleOrNull() as? ExpressionStatementTree
                    val call = stm?.expression as? MethodInvocationTree
                    val sel = call?.methodSelect as? MemberSelectTree
                    require(stm != null && call != null && sel != null && sel.expression.toString() == "this" &&
                        call.arguments.map { it.toString() } == parms.take(3) &&
                        trees.getElement(TreePath(TreePath(TreePath(currentPath, node.body), stm), call)) == retained) {
                        "Staged callback does not directly call the preserved author method"
                    }
                    require(key != null && seen.add(key)) { "Duplicate staged GUI callback" }
                }
                super.visitMethod(node, unused)
            }
        }.scan(unit, null)
        require(seen == proof.keys) { "Missing exact staged native GUI callback" }
    }
}

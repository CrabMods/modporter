package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.tools.*

/** This is a namespace preparation step. It does not change the old lightmap descriptor. */
internal object ForgeTypedLayerNames {
    private const val layers = "net.minecraft.client.renderer.entity.layers."
    private const val base = layers + "LayerArmorBase"
    private const val biped = layers + "LayerBipedArmor"
    private const val living = "net.minecraft.entity.EntityLiving"
    private const val render = "net.minecraft.client.renderer.entity.RenderLiving"
    private const val lamp = "func_177105_a"

    // Stable 22 mcp-srg.srg, SHA-256 a8486671a5e85153773eaac313f8babd1913b41524b45e92d42e6cf019e658eb.
    private val fields = linkedMapOf("field_177189_c" to "modelLeggings", "field_177186_d" to "modelArmor")
    private val symbols = fields + (lamp to "setLightmap")
    private data class Site(val start: Int, val line: Int, val srg: String) {
        val name get() = symbols.getValue(srg)
    }
    private data class Key(val path: Path, val at: Int)

    fun prepare(texts: Map<Path, String>, old: List<Path>, target: List<Path>): List<ForgeTypedRegistryFieldPlanner.Prepared> {
        if (texts.values.none { s -> symbols.keys.any(s::contains) }) return emptyList()
        val first = texts.keys.first()
        fun demand(ok: Boolean, why: String) {
            if (!ok) throw ForgeTypedRegistryFieldPlanner.HeldField(first, 1, why)
        }
        demand(texts.values.none { "\\u" in it }, "Java Unicode escapes can obscure layer member spelling")
        val edits = unresolved(texts, old)
        if (edits.isEmpty()) return emptyList()
        val after = texts.toMutableMap()
        val expected = mutableMapOf<Key, Site>()
        for ((file, sites) in edits) {
            val source = texts.getValue(file)
            val buffer = StringBuilder(source.length)
            var offset = 0
            for (site in sites.sortedBy { it.start }) {
                demand(site.start >= offset && source.startsWith(site.srg, site.start), "Overlapping layer sites")
                buffer.append(source, offset, site.start)
                demand(expected.put(Key(file, buffer.length), site) == null, "Duplicate layer member target")
                buffer.append(site.name)
                offset = site.start + site.srg.length
            }
            after[file] = buffer.append(source, offset, source.length).toString()
        }
        val planner = ForgeTypedRegistryFieldPlanner(TypedRegistryFieldSchema(base, "", emptyList()))
        try {
            planner.analyze(after, old, "named old") { scopes ->
                val found = mutableSetOf<Key>()
                for (scope in scopes) if (scope.file in edits) {
                    inspect(scope, after.getValue(scope.file), expected, found)
                }
                demand(expected.keys == found, "Unverified named old layer selection")
            }
        } catch (e: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            throw ForgeTypedRegistryFieldPlanner.HeldField(first, 1, requireNotNull(e.message))
        }
        // A package-only compilation unit asks javac for the target binary declarations.
        // It supplies no classes. We never claim that the author's target source compiled here.
        planner.analyze(mapOf(first to "package modporter.sdkcheck;"), target, "target SDK") { scopes ->
            verifyTarget(scopes.single())
        }
        return edits.map { (path, sites) ->
            ForgeTypedRegistryFieldPlanner.Prepared(path, after.getValue(path), sites.map { it.line })
        }
    }

    private fun unresolved(texts: Map<Path, String>, cp: List<Path>): Map<Path, List<Site>> {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Expected a JDK for layer attribution" }
        val diagnostics = DiagnosticCollector<JavaFileObject>()
        val paths = texts.keys.associateBy(Path::toUri)
        val selectors = linkedMapOf<Key, Site>()
        compiler.getStandardFileManager(diagnostics, null, Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList<Path>())
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH, cp)
            val inputs = texts.map { (path, text) ->
                object : SimpleJavaFileObject(path.toUri(), JavaFileObject.Kind.SOURCE) {
                    override fun getCharContent(ignoreEncodingErrors: Boolean) = text
                }
            }
            val task = compiler.getTask(null, fm, diagnostics,
                listOf("-proc:none", "-source", "8", "-target", "8", "-Xmaxerrs", "1000"), null, inputs) as JavacTask
            val units = task.parse().toList()
            require(units.size == texts.size && units.map { it.sourceFile.toUri() }.toSet() == paths.keys)
            for (unit in units) {
                val file = paths.getValue(unit.sourceFile.toUri())
                val source = texts.getValue(file)
                val positions = com.sun.source.util.Trees.instance(task).sourcePositions
                object : TreePathScanner<Unit, Unit>() {
                    override fun visitMemberSelect(t: MemberSelectTree, arg: Unit?) {
                        val code = t.identifier.toString()
                        if (code in symbols) {
                            val start = positions.getEndPosition(unit, t).toInt() - code.length
                            val line = unit.lineMap.getLineNumber(start.toLong()).toInt()
                            if (start < 1 || !source.startsWith("." + code, start - 1) ||
                                selectors.put(Key(file, start - 1), Site(start, line, code)) != null)
                                throw ForgeTypedRegistryFieldPlanner.HeldField(file, line, "Expected a direct SRG member token")
                        }
                        super.visitMemberSelect(t, arg)
                    }
                }.scan(unit, null)
            }
            if (selectors.isEmpty()) return emptyMap()
            task.analyze()
            val seen = mutableSetOf<Key>()
            for (d in diagnostics.diagnostics.filter { it.kind == Diagnostic.Kind.ERROR }) {
                val path = d.source?.toUri()?.let(paths::get) ?: texts.keys.first()
                val key = Key(path, d.position.toInt())
                if (d.code !in setOf("compiler.err.cant.resolve", "compiler.err.cant.resolve.location",
                        "compiler.err.cant.resolve.location.args", "compiler.err.cant.resolve.args") ||
                    key !in selectors || !seen.add(key))
                    throw ForgeTypedRegistryFieldPlanner.HeldField(path, maxOf(1, d.lineNumber.toInt()),
                        "Old attribution failed outside an unresolved renderer spelling")
            }
            for ((key, site) in selectors) if (key !in seen)
                throw ForgeTypedRegistryFieldPlanner.HeldField(key.path, site.line, "The raw spelling already binds or is ambiguous")
        }
        return selectors.entries.groupBy({ it.key.path }, { it.value })
    }

    private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, source: String,
                        expected: Map<Key, Site>, found: MutableSet<Key>) = with(scope) {
        val pos = trees.sourcePositions
        fun oldType(e: Element?, name: String) = e is TypeElement && e.qualifiedName.contentEquals(name) &&
            trees.getPath(e) == null && elements.getTypeElement(name) == e
        fun check(site: Site, valid: Boolean, why: String) {
            if (!valid) throw ForgeTypedRegistryFieldPlanner.HeldField(file, site.line, why)
        }
        fun fail(site: Site, why: String): Nothing =
            throw ForgeTypedRegistryFieldPlanner.HeldField(file, site.line, why)
        fun TreePath.up() = requireNotNull(parentPath)
        fun field(path: TreePath, target: MemberSelectTree, site: Site) {
            val ref = trees.getElement(path) as? VariableElement ?: fail(site, "Expected a stock armor field")
            check(site, ref.kind == ElementKind.FIELD && oldType(ref.enclosingElement, base) &&
                ref.modifiers == setOf(Modifier.PROTECTED) && target.expression is IdentifierTree &&
                target.expression.toString() == "this", "Expected the inherited protected armor model field on this")
            val assignment = path.up().leaf as? AssignmentTree ?: fail(site, "Expected armor initialization")
            val statement = path.up().up().leaf as? ExpressionStatementTree ?: fail(site, "Expected an assignment statement")
            val block = path.up().up().up().leaf as? BlockTree ?: fail(site, "Expected the initArmor body")
            val methodPath = path.up().up().up().up()
            val method = methodPath.leaf as? MethodTree ?: fail(site, "Expected the initArmor override")
            val body = methodPath.up().leaf as? ClassTree ?: fail(site, "Expected an anonymous armor layer")
            val call = methodPath.up().up().leaf as? NewClassTree ?: fail(site, "Expected a direct anonymous armor layer")
            val owner = trees.getElement(methodPath.up()) as? TypeElement ?: fail(site, "Unknown anonymous armor layer")
            val parent = (owner.superclass as? DeclaredType)?.asElement()
            val members = body.members.filterNot { it is MethodTree && it.name.contentEquals("<init>") }
            val index = fields.keys.indexOf(site.srg)
            check(site, oldType(parent, biped) && owner.nestingKind == NestingKind.ANONYMOUS &&
                call.classBody === body && members == listOf(method) && method.name.contentEquals("initArmor") &&
                method.parameters.isEmpty() && method.modifiers.flags == setOf(Modifier.PROTECTED) &&
                method.returnType.toString() == "void" && method.body === block &&
                block.statements.size == 2 && block.statements[index] === statement &&
                statement.expression === assignment && assignment.variable === target &&
                assignment.expression is NewClassTree, "Expected only the two stock armor model assignments in order")
            for ((i, oldName) in fields.keys.withIndex()) {
                val q = block.statements[i] as? ExpressionStatementTree ?: fail(site, "Missing armor model assignment")
                val sel = (q.expression as? AssignmentTree)?.variable as? MemberSelectTree ?: fail(site, "Missing armor model field")
                val start = pos.getEndPosition(unit, sel).toInt() - sel.identifier.length
                check(site, expected[Key(file, start)]?.srg == oldName, "Both armor fields must have the original SRG names")
            }
        }

        fun lightmap(path: TreePath, target: MemberSelectTree, site: Site) {
            val fn = trees.getElement(path) as? ExecutableElement ?: fail(site, "Expected a native lightmap call")
            val call = path.up().leaf as? MethodInvocationTree ?: fail(site, "Expected a lightmap invocation")
            val receiver = target.expression as? MemberSelectTree ?: fail(site, "Expected a final renderer field")
            val element = trees.getElement(TreePath(path, receiver)) as? VariableElement ?: fail(site, "Unresolved renderer")
            check(site, fn.kind == ElementKind.METHOD && oldType(fn.enclosingElement, render) &&
                fn.modifiers == setOf(Modifier.PUBLIC) && fn.parameters.size == 2 && fn.parameters.last().asType().kind == TypeKind.FLOAT &&
                fn.returnType.kind == TypeKind.VOID && call.methodSelect === target && call.arguments.size == 2 &&
                call.typeArguments.isEmpty() && call.arguments.all { it is IdentifierTree } &&
                path.up().up().leaf is ExpressionStatementTree && receiver.expression is IdentifierTree &&
                receiver.expression.toString() == "this" && element.kind == ElementKind.FIELD &&
                element.modifiers == setOf(Modifier.PRIVATE, Modifier.FINAL),
                "Expected the untouched two-argument lightmap call on a final renderer field")
            val t = fn.parameters.first().asType()
            check(site, (t as? javax.lang.model.type.TypeVariable)?.upperBound?.toString() == living ||
                t.toString() == living, "The native lightmap descriptor changed")
            val receiverType = (element.asType() as? DeclaredType)?.asElement() as? TypeElement
                ?: fail(site, "Unknown renderer owner")
            check(site, oldType(receiverType, render) || (oldType((receiverType.superclass as? DeclaredType)?.asElement(), render) &&
                trees.getPath(receiverType) != null && receiverType.enclosedElements.none {
                    it.simpleName.contentEquals(site.srg) || it.simpleName.contentEquals(site.name)
                }), "Unknown renderer or shadowed lightmap declaration")
        }
        object : TreePathScanner<Unit, Unit>() {
            override fun visitMemberSelect(t: MemberSelectTree, arg: Unit?) {
                val start = pos.getEndPosition(unit, t).toInt() - t.identifier.length
                val key = Key(file, start)
                expected[key]?.let { site ->
                    check(site, site.name == t.identifier.toString() && source.startsWith("." + site.name, start - 1) &&
                        found.add(key), "Layer selector token or owner is ambiguous")
                    if (site.srg == lamp) lightmap(currentPath, t, site) else field(currentPath, t, site)
                }
                super.visitMemberSelect(t, arg)
            }
        }.scan(unit, null)
    }

    private fun verifyTarget(g: ForgeTypedRegistryFieldPlanner.Scope) = with(g) {
        fun cls(q: String): TypeElement = requireNotNull(elements.getTypeElement(q)) { "Target renderer missing" }
        val sub = cls(biped)
        val owner = cls(base)
        require((sub.superclass as? DeclaredType)?.asElement() == owner) { "Unexpected target armor hierarchy" }
        for (name in fields.values) {
            val f = elements.getAllMembers(sub).filter { it.kind == ElementKind.FIELD && it.simpleName.contentEquals(name) }.singleOrNull()
            require(f != null && f.enclosingElement == owner && f.modifiers == setOf(Modifier.PROTECTED) &&
                (f.asType() as? javax.lang.model.type.TypeVariable)?.upperBound?.toString() == "net.minecraft.client.model.ModelBase") {
                "The target armor field no longer has the expected declaration"
            }
        }
        val methods = cls(render).enclosedElements.filterIsInstance<ExecutableElement>()
            .filter { it.simpleName.contentEquals(symbols.getValue(lamp)) }
        val method = methods.singleOrNull()
        require(method != null && method.parameters.size == 1 && method.modifiers == setOf(Modifier.PUBLIC) &&
            method.returnType.kind == TypeKind.VOID &&
            ((method.parameters.first().asType() as? javax.lang.model.type.TypeVariable)?.upperBound?.toString() == living ||
                method.parameters.first().asType().toString() == living)) {
            "Recheck the target lightmap overload before using this spelling profile"
        }
    }
}

package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Preserves the old narrowed square root only for fresh, locally observed vectors. */
internal class Forge1165LegacyVec3NormalizationPass(private val marker: Path) : Pass {
    override val name = "Forge typed legacy vector normalization"
    override val order = 99
    override val registeredRuleIds = setOf(profile)
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private data class Edit(val start: Int, val end: Int, val post: String)
    private data class Hit(
        val local: VariableElement?,
        val top: ClassTree?,
        val method: MethodTree?,
        val edits: List<Edit>,
        val match: RuleExecution.Match,
        var reads: Int = 0,
        var escaped: Boolean = false,
    )
    private data class UnitResult(val hits: List<Hit>, val extras: List<Edit>, val blocked: Boolean)
    private data class Snapshot(val file: Path, val text: String) {
        fun asInput() = object : SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors: Boolean) = text
        }
    }

    private fun member(p: TreePath?): MethodInvocationTree? = p?.leaf as? MethodInvocationTree
    private fun id(t: javax.lang.model.type.TypeMirror?): String? =
        ((t as? DeclaredType)?.asElement() as? TypeElement)?.qualifiedName?.toString()

    private fun methodName(i: MethodInvocationTree): String? = when (val s = i.methodSelect) {
        is IdentifierTree -> s.name.toString()
        is MemberSelectTree -> s.identifier.toString()
        else -> null
    }

    private fun ctor(p: TreePath, trees: Trees, owner: String): Boolean {
        val v = p.leaf as? NewClassTree ?: return false
        val c = trees.getElement(p) as? ExecutableElement ?: return false
        val t = c.enclosingElement as? TypeElement ?: return false
        return t.qualifiedName.contentEquals(owner) && trees.getPath(c) == null && trees.getPath(t) == null &&
            c.kind == ElementKind.CONSTRUCTOR && Modifier.PUBLIC in c.modifiers &&
            c.parameters.map { it.asType().kind } == listOf(TypeKind.DOUBLE, TypeKind.DOUBLE, TypeKind.DOUBLE) &&
            v.arguments.size == 3 && v.classBody == null && v.enclosingExpression == null && v.typeArguments.isEmpty()
    }

    private fun nativeMethod(p: TreePath, trees: Trees, owner: String, name: String, params: List<TypeKind>): Boolean {
        val m = trees.getElement(p) as? ExecutableElement ?: return false
        val t = m.enclosingElement as? TypeElement ?: return false
        return m.kind == ElementKind.METHOD && m.simpleName.contentEquals(name) && id(m.returnType) == owner &&
            t.qualifiedName.contentEquals(owner) && trees.getPath(t) == null && trees.getPath(m) == null &&
            Modifier.PUBLIC in m.modifiers && Modifier.STATIC !in m.modifiers &&
            m.parameters.map { it.asType().kind } == params
    }

    private fun fieldRead(p: TreePath, trees: Trees, owner: String): Boolean {
        val f = trees.getElement(p) as? VariableElement ?: return false
        val t = f.enclosingElement as? TypeElement ?: return false
        return f.kind == ElementKind.FIELD && f.simpleName.toString() in axes &&
            t.qualifiedName.contentEquals(owner) && trees.getPath(t) == null && trees.getPath(f) == null &&
            f.asType().kind == TypeKind.DOUBLE && Modifier.PUBLIC in f.modifiers &&
            Modifier.FINAL in f.modifiers && Modifier.STATIC !in f.modifiers
    }

    private fun unwrap(p: TreePath): TreePath {
        var q = p
        while (q.leaf is ParenthesizedTree) q = TreePath(q, (q.leaf as ParenthesizedTree).expression)
        return q
    }

    private fun parents(p: TreePath) = generateSequence(p) { it.parentPath }

    private fun check(
        sources: List<Snapshot>, jar: Path, old: Boolean, execution: RuleExecution,
    ): Pair<Map<Path, UnitResult>, Boolean> {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Native vector binding needs a full JDK" }
        val d = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(d, null, Charsets.UTF_8).use { mgr ->
            mgr.setLocationFromPaths(StandardLocation.CLASS_PATH, listOf(jar))
            val inputs = sources.associateBy { it.file.toUri() }
            val task = compiler.getTask(null, mgr, d, listOf("-proc:none", "--release", if (old) "8" else "17"),
                null, sources.map { it.asInput() }) as JavacTask
            val units = task.parse().toList()
            task.analyze()
            val trees = Trees.instance(task)
            require(units.map { it.sourceFile.toUri() }.toSet() == inputs.keys)
            val owner = if (old) sourceType else targetType
            val simple = owner.substringAfterLast('.')
            val results = linkedMapOf<Path, UnitResult>()
            for (u in units) {
                val f = inputs.getValue(u.sourceFile.toUri())
                val hits = mutableListOf<Hit>()
                val extras = mutableListOf<Edit>()
                var blocked = u.packageName?.toString()?.let { it == "net.minecraft" || it.startsWith("net.minecraft.") || it == "java" || it.startsWith("java.") } ?: false
                val pos = trees.sourcePositions
                fun span(t: Tree): IntRange? {
                    val a = pos.getStartPosition(u, t)
                    val b = pos.getEndPosition(u, t)
                    return if (a < 0 || b <= a || b > f.text.length) null else a.toInt() until b.toInt()
                }
                fun spanEdit(t: Tree, preimages: Set<String>, after: String): Edit? = span(t)?.let {
                    if (f.text.substring(it) !in preimages) null else Edit(it.first, it.last + 1, after)
                }
                if (old) {
                    for (i in u.imports.filter { !it.isStatic && it.qualifiedIdentifier.toString() == owner }) {
                        val r = span(i)
                        if (r == null || !f.text.substring(r).matches(Regex("import[ \\t]+" + Regex.escape(owner) + "[ \\t]*;"))) blocked = true
                        else extras.add(Edit(r.first, r.last + 1, ""))
                    }
                    if (f.text.contains(helperName)) blocked = true
                }
                object : TreePathScanner<Unit, Unit>() {
                    override fun visitImport(t: ImportTree, x: Unit) {
                        if (!t.isStatic && t.qualifiedIdentifier.toString().substringAfterLast('.') in setOf("java", "net")) blocked = true
                        super.visitImport(t, x)
                    }
                    override fun visitClass(t: ClassTree, x: Unit) {
                        if (t.simpleName.contentEquals("net") || t.simpleName.contentEquals("java")) blocked = true
                        super.visitClass(t, x)
                    }
                    override fun visitVariable(t: VariableTree, x: Unit) {
                        if (t.name.contentEquals("net") || t.name.contentEquals("java")) blocked = true
                        super.visitVariable(t, x)
                    }
                    override fun visitTypeParameter(t: TypeParameterTree, x: Unit) {
                        if (t.name.contentEquals("net") || t.name.contentEquals("java")) blocked = true
                        super.visitTypeParameter(t, x)
                    }
                    override fun visitMethodInvocation(t: MethodInvocationTree, x: Unit) {
                        val here = currentPath
                        val callName = methodName(t)
                        val methodSelect = t.methodSelect as? MemberSelectTree
                        val recv = methodSelect?.let { unwrap(TreePath(TreePath(here, it), it.expression)) }
                        val symbol = trees.getElement(here) as? ExecutableElement
                        val boundOwner = (symbol?.enclosingElement as? TypeElement)?.qualifiedName?.toString()
                        val freshHint = (recv?.leaf as? NewClassTree)?.identifier?.toString() in setOf(simple, owner)
                        val oldHit = old && callName == "normalize" && (boundOwner == owner || freshHint || recv?.let { id(trees.getTypeMirror(it)) == owner } == true)
                        val targetHit = !old && callName == helperName
                        if (oldHit || targetHit) {
                            val line = u.lineMap.getLineNumber(pos.getStartPosition(u, t).coerceAtLeast(0)).toInt()
                            val outcome = execution.match(profile, f.file, line)
                            fun observe(): Hit? {
                                val parentSelPath = here.parentPath ?: return null
                                val parentSel = parentSelPath.leaf as? MemberSelectTree ?: return null
                                val scalePath = parentSelPath.parentPath ?: return null
                                val scale = member(scalePath) ?: return null
                                if (parentSel.expression !== t || scale.methodSelect !== parentSel || scale.arguments.size != 1 || scale.typeArguments.isNotEmpty() ||
                                    !nativeMethod(scalePath, trees, owner, "scale", listOf(TypeKind.DOUBLE))) return null
                                val localPath = scalePath.parentPath ?: return null
                                val local = localPath.leaf as? VariableTree ?: return null
                                val e = trees.getElement(localPath) as? VariableElement ?: return null
                                if (local.initializer !== scale || e.kind != ElementKind.LOCAL_VARIABLE || id(e.asType()) != owner) return null
                                val top = parents(here).filter { it.leaf is ClassTree }.firstOrNull() ?: return null
                                val declaration = top.leaf as ClassTree
                                if (declaration.kind != Tree.Kind.CLASS || top.parentPath?.leaf !is CompilationUnitTree) return null
                                val method = parents(here).map { it.leaf }.filterIsInstance<MethodTree>().firstOrNull() ?: return null
                                val argsPath: TreePath
                                if (old) {
                                    if (!nativeMethod(here, trees, owner, "normalize", emptyList()) ||
                                        t.arguments.isNotEmpty() || t.typeArguments.isNotEmpty() || recv == null || methodSelect == null) return null
                                    argsPath = recv
                                } else {
                                    if (t.arguments.size != 1 || t.typeArguments.isNotEmpty() || symbol == null ||
                                        symbol.enclosingElement != trees.getElement(top) || trees.getPath(symbol) == null ||
                                        !symbol.modifiers.containsAll(setOf(Modifier.PRIVATE, Modifier.STATIC)) ||
                                        id(symbol.returnType) != owner || symbol.parameters.map { id(it.asType()) } != listOf(owner)) return null
                                    argsPath = unwrap(TreePath(here, t.arguments.single()))
                                }
                                if (!ctor(argsPath, trees, owner)) return null
                                if (!old) return Hit(e, declaration, method, emptyList(), outcome)
                                val edits = mutableListOf<Edit>()
                                val init = argsPath.leaf as NewClassTree
                                edits += spanEdit(init.identifier, setOf(simple, owner), targetType) ?: return null
                                edits += spanEdit(local.type, setOf(simple, owner), targetType) ?: return null
                                val recvSpan = span(requireNotNull(methodSelect).expression) ?: return null
                                val fullSpan = span(t) ?: return null
                                if (!Regex("\\s*\\.\\s*normalize\\s*\\(\\s*\\)").matches(
                                        f.text.substring(recvSpan.last + 1, fullSpan.last + 1))) return null
                                edits += Edit(recvSpan.last + 1, fullSpan.last + 1, ")")
                                edits += Edit(recvSpan.first, recvSpan.first, "$helperName(")
                                return Hit(e, declaration, method, edits, outcome)
                            }
                            hits += observe() ?: Hit(null, null, null, emptyList(), outcome)
                        }
                        super.visitMethodInvocation(t, x)
                    }
                }.scan(u, Unit)
                val variables = hits.mapNotNull { h -> h.local?.let { it to h } }.toMap()
                if (variables.isNotEmpty()) {
                    object : TreePathScanner<Unit, Unit>() {
                        override fun visitIdentifier(t: IdentifierTree, x: Unit) {
                            val h = variables[trees.getElement(currentPath)]
                            if (h != null) {
                                val p = currentPath.parentPath
                                val s = p?.leaf as? MemberSelectTree
                                val until = parents(currentPath).drop(1).takeWhile { it.leaf != h.method }.toList()
                                val nested = until.any { it.leaf is LambdaExpressionTree || it.leaf is ClassTree || it.leaf is MethodTree }
                                if (p == null || s == null || s.expression !== t || !fieldRead(p, trees, owner) || nested)
                                    h.escaped = true
                                else h.reads++
                            }
                            super.visitIdentifier(t, x)
                        }
                    }.scan(u, Unit)
                }
                if (old && hits.isNotEmpty() && !blocked) {
                    for (c in hits.mapNotNull { it.top }.toSet()) {
                        val end = span(c)?.last
                        if (end == null || f.text[end] != '}') blocked = true
                        else extras.add(Edit(end, end, helper))
                    }
                }
                results[f.file] = UnitResult(hits, extras, blocked)
            }
            return results to d.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }
        }
    }

    private fun cohort(root: Path): List<Snapshot> {
        require(root.toRealPath() == root)
        val src = root.resolve("src")
        val java = src.resolve("main/java")
        if (!Files.exists(src, NOFOLLOW_LINKS)) return emptyList()
        require(src.toRealPath() == src)
        var bytes = 0L
        return Files.walk(src).use { p ->
            p.sorted().filter { !it.startsWith(src.resolve("test")) }.map { f ->
                require(!Files.isSymbolicLink(f)) { "Redirected production vector source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production vector source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Vector cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }

    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val raw = Forge1165TranslatableConstructorPass.readNativeInput(marker, 16384)
            val lines = raw.removeSuffix("\n").split('\n')
            require(lines.size == 3 && lines[0] == profile) { "Expected vector normalization profile and two independently pinned stock SDKs" }
            val a = Path.of(lines[1])
            val b = Path.of(lines[2])
            val verifySdk = Forge1165TranslatableConstructorPass.openNativeValuePair(a, b)
            val root = projectDir.toAbsolutePath().normalize()
            val source = cohort(root)
            if (source.isEmpty()) return PassResult(name, emptyList())
            val exec = RuleExecution()
            val (checked, oldValid) = check(source, a, true, exec)
            val hits = checked.values.flatMap { it.hits }
            fun held(reason: String): PassResult {
                hits.forEach { it.match.refuse(reason) }
                return exec.recordIn(PassResult(name, emptyList(), skipped = listOf(reason)))
            }
            if (hits.isEmpty()) return PassResult(name, emptyList())
            if (!oldValid || checked.values.any { it.blocked } || hits.any { it.local == null || it.escaped || it.reads == 0 })
                return held("Vector normalization requires a fresh exact constructor, one scale, and only same-method native x/y/z reads of its local result")
            val after = source.map { f ->
                val u = checked.getValue(f.file)
                val edits = (if (u.hits.isEmpty()) emptyList() else u.extras + u.hits.flatMap { it.edits }).sortedByDescending { it.start }
                require(edits.zipWithNext().all { (a, b) -> b.end <= a.start }) { "Overlapping vector edit" }
                f.copy(text = edits.fold(f.text) { s, e -> s.replaceRange(e.start, e.end, e.post) })
            }
            val (rebound, newValid) = check(after, b, false, RuleExecution())
            if (!newValid || rebound.values.any { u -> u.blocked || u.hits.any { it.local == null || it.escaped } } ||
                checked.any { (p, u) -> u.hits.map { it.reads } != rebound.getValue(p).hits.map { it.reads } }) {
                return held("Emitted vector did not rebind exactly to the private compatibility method, native scale and local field observers")
            }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker, 16384) == raw && cohort(root) == source) {
                    "Vector source or selection changed during verification"
                }
            }
            val plans = source.zip(after).filter { (a, b) -> a.text != b.text }
                .map { (a, b) -> Forge1165NamespaceWriteback.Plan(a.file, a.text, b.text) }
            verify()
            val io = if (write) Forge1165NamespaceWriteback().publish(plans, ::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(), emptyList())
            checked.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.match.accept() }
            exec.recordIn(PassResult(name, plans.filter { it.path in io.written }.map {
                Change(it.path, 1, "Preserve old float-rounded native vector normalization", it.before, it.after, Confidence.HIGH, profile)
            }, errors = io.errors))
        } catch (e: Exception) {
            PassResult(name, emptyList(), errors = listOf(e.message ?: "Vector normalization binding failed"))
        }
    }

    companion object {
        const val profile = "forge-native-java-legacy-vec3-normalize-v1"
        private const val sourceType = "net.minecraft.util.math.vector.Vector3d"
        private const val targetType = "net.minecraft.world.phys.Vec3"
        private const val helperName = "modPorterLegacyVectorNormalize1165"
        private val axes = setOf("x", "y", "z")
        private val helper = """

    // Forge 1.16.5 normalizes using a float-rounded length, before widening it to double.
    private static $targetType $helperName($targetType v) {
        double length = (double) (float) java.lang.Math.sqrt(v.x * v.x + v.y * v.y + v.z * v.z);
        return length < 1.0E-4D ? $targetType.ZERO :
            new $targetType(v.x / length, v.y / length, v.z / length);
    }
"""
    }
}

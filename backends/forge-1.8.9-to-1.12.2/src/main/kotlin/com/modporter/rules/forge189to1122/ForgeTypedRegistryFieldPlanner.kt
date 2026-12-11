package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.util.Elements
import javax.tools.*

internal data class NativeRegistryField(
    val old: String,
    val target: String,
    val descriptorType: String,
    val srg: String,
    val registryKey: String
)

internal enum class NativeFieldAccess { STATIC_FINAL_TYPE, INSTANCE_PUBLIC_MUTABLE, INSTANCE_PUBLIC_FINAL, INSTANCE_PROTECTED_MUTABLE }

internal data class HeldNativeOverride(val name: String, val parameters: List<String>, val returns: String)

internal data class TypedRegistryFieldSchema(
    val owner: String,
    val descriptorRoot: String,
    val fields: List<NativeRegistryField>,
    val held: Map<String, String> = emptyMap(),
    val access: NativeFieldAccess = NativeFieldAccess.STATIC_FINAL_TYPE,
    val heldOverrides: List<HeldNativeOverride> = emptyList()
) {
    val label = owner.substringAfterLast('.')
    val byOldName = fields.associateBy(NativeRegistryField::old)
    init {
        require(byOldName.size == fields.size && fields.map(NativeRegistryField::target).distinct().size == fields.size) {
            "Duplicate native registry field mapping for $owner"
        }
    }
}

/** Shared two-SDK classifier for exact static-final vanilla registry field selections. */
internal class ForgeTypedRegistryFieldPlanner(private val schema: TypedRegistryFieldSchema) {
    private val owner = schema.owner
    private val label = schema.label
    private val catalog = schema.byOldName
    private val instance = schema.access != NativeFieldAccess.STATIC_FINAL_TYPE
    private data class Site(val start: Int, val end: Int, val field: NativeRegistryField, val line: Int)
    private data class Expected(val start: Int, val site: Site)
    data class Prepared(val file: Path, val text: String, val lines: List<Int>)
    class HeldField(val file: Path, val line: Int, message: String) : IllegalArgumentException(message)

    fun prepare(sources: Map<Path, String>, oldSdk: Path, targetSdk: Path, writing: Boolean): List<Prepared> =
        prepareUnion(sources, oldSdk, targetSdk, writing, listOf(schema))

    fun prepareUnion(
        sources: Map<Path, String>, oldSdk: Path, targetSdk: Path,
        writing: Boolean, schemas: List<TypedRegistryFieldSchema>
    ): List<Prepared> =
        prepareUnion(sources, listOf(oldSdk), listOf(targetSdk), writing, schemas)

    fun prepareUnion(
        sources: Map<Path, String>, oldClasspath: List<Path>, targetClasspath: List<Path>,
        writing: Boolean, schemas: List<TypedRegistryFieldSchema>,
        oldMatches: ((Map<String, Int>) -> Unit)? = null
    ): List<Prepared> {
        require(schemas.isNotEmpty() && schemas.map { it.owner }.distinct().size == schemas.size)
        val classifiers = schemas.map(::ForgeTypedRegistryFieldPlanner)
        require(sources.values.none { "\\u" in it }) { "Escaped Java is not supported by the $label compiler proof" }
        data class Planned(val classifier: ForgeTypedRegistryFieldPlanner, val site: Site)
        val plannedByFile = try {
            analyze(sources, oldClasspath, "old") { graph ->
                val all = mutableMapOf<Path, MutableList<Planned>>()
                for (classifier in classifiers) {
                    val selected = graph.associate { scope ->
                        scope.file to classifier.select(scope, sources.getValue(scope.file))
                    }.filterValues { it.isNotEmpty() }
                    for ((file, sites) in selected)
                        all.getOrPut(file) { mutableListOf() }.addAll(sites.map { Planned(classifier, it) })
                }
                val seen = all.values.flatten().groupingBy { it.classifier }.eachCount()
                oldMatches?.invoke(seen.mapKeys { (classifier, _) -> classifier.owner })
                // Classify every owner before reporting a held callback, but do not
                // credit or stage any edit if any relevant callback is still held.
                for (classifier in classifiers)
                    if (classifier in seen && classifier.schema.heldOverrides.isNotEmpty())
                        graph.forEach(classifier::verifyHeldOverrides)
                all.mapValues { (_, plans) -> plans.sortedBy { it.site.end } }
            }
        } catch (oldFailure: AttributionFailure) {
            // An observed old input must prove its old graph; a target-only no-op
            // must not hide missing old classpath inputs.
            if (oldMatches != null) throw oldFailure
            // Re-entry is a no-op only after attributing the complete target cohort.
            try {
                analyze(sources, targetClasspath, "target") { graph ->
                    graph.forEach { scope -> classifiers.forEach { it.verifyAlreadyTarget(scope) } }
                }
            } catch (newFailure: AttributionFailure) {
                throw oldFailure
            }
            return emptyList()
        }
        if (plannedByFile.isEmpty()) {
            if (oldMatches != null) analyze(sources, targetClasspath, "target") { graph ->
                graph.forEach { scope -> classifiers.forEach { it.verifyAlreadyTarget(scope) } }
            }
            return emptyList()
        }
        require(!writing || plannedByFile.size == 1) {
            "The $label profile can atomically write one edited Java unit per closed cohort"
        }
        val finalBlocks = plannedByFile.mapValues { (file, planned) ->
            val expected = mutableMapOf<ForgeTypedRegistryFieldPlanner, MutableMap<Int, Expected>>()
            val ends = planned.map { it.site.end }.toIntArray()
            val offsets = IntArray(planned.size + 1)
            var priorEnd = 0
            for ((i, plan) in planned.withIndex()) {
                val (classifier, site) = plan
                require(site.end - site.field.old.length >= priorEnd) { "Conflicting typed field edits" }
                // The member-select may contain another edit in its receiver; that edit
                // moves its end but not its start.
                val index = ends.binarySearch(site.start, toIndex = i)
                val start = site.start + offsets[if (index < 0) -index - 1 else index + 1]
                offsets[i + 1] = offsets[i] + site.field.target.length - site.field.old.length
                val end = site.end + offsets[i + 1]
                check(expected.getOrPut(classifier) { sortedMapOf() }.put(end, Expected(start, site)) == null)
                priorEnd = site.end
            }
            val after = StringBuilder(sources.getValue(file)).apply {
                planned.asReversed().forEach { (_, s) -> replace(s.end - s.field.old.length, s.end, s.field.target) }
            }.toString()
            Prepared(file, after, planned.map { it.site.line }) to expected
        }
        val staged = sources.toMutableMap().also { bytes ->
            finalBlocks.forEach { (file, changed) -> bytes[file] = changed.first.text }
        }
        analyze(staged, targetClasspath, "target") { graph ->
            graph.forEach { scope ->
                finalBlocks[scope.file]?.second?.forEach { (classifier, expected) ->
                    classifier.checkFinal(scope, expected)
                }
            }
        }
        return finalBlocks.values.map { it.first }
    }

    /** One old attribution and one complete staged target attribution for disjoint field and constructor edits. */
    fun prepareConstructionWithFields(
        sources: Map<Path, String>, oldSdk: Path, targetSdk: Path,
        writing: Boolean, contract: TypedConstructionContract
    ): List<Prepared> {
        require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact stock construction profile" }
        data class Move(
            val start: Int, val end: Int, val replacement: String, val line: Int,
            val field: Site? = null, val construction: TypedConstructionContract.Kind? = null
        )
        data class TargetConstruction(val start: Int, val end: Int, val kind: TypedConstructionContract.Kind)
        data class Proof(
            val update: Prepared, val fields: Map<Int, Expected>, val constructions: Set<TargetConstruction>
        )
        val plans = try {
            analyze(sources, listOf(oldSdk), "old") { graph ->
                graph.associate { scope ->
                    val source = sources.getValue(scope.file)
                    val fields = select(scope, source).map { site ->
                        Move(site.end - site.field.old.length, site.end, site.field.target, site.line, field = site)
                    }
                    val constructors = contract.select(scope.file, scope.unit, scope.trees, source, false).map { site ->
                        Move(site.start, site.end, site.replacement, site.line, construction = site.kind)
                    }
                    if (fields.isNotEmpty() && schema.heldOverrides.isNotEmpty()) verifyHeldOverrides(scope)
                    scope.file to (fields + constructors).sortedBy(Move::end)
                }.filterValues { it.isNotEmpty() }
            }
        } catch (oldFailure: AttributionFailure) {
            try {
                analyze(sources, listOf(targetSdk), "target") { graph ->
                    graph.forEach { scope ->
                        verifyAlreadyTarget(scope)
                        contract.select(scope.file, scope.unit, scope.trees, sources.getValue(scope.file), true)
                    }
                }
            } catch (targetFailure: AttributionFailure) {
                throw oldFailure
            }
            return emptyList()
        }
        if (plans.isEmpty()) return emptyList()
        require(!writing || plans.size == 1) {
            "The stock construction profile can atomically write one edited Java unit per closed cohort"
        }
        val final = plans.mapValues { (file, moves) ->
            val ends = moves.map(Move::end).toIntArray()
            val offsets = IntArray(moves.size + 1)
            val expectedFields = sortedMapOf<Int, Expected>()
            val expectedConstructors = mutableSetOf<TargetConstruction>()
            var priorEnd = 0
            for ((i, move) in moves.withIndex()) {
                require(move.start >= priorEnd) { "Conflicting stock construction and field edits" }
                val start = move.start + offsets[i]
                val newEnd = start + move.replacement.length
                offsets[i + 1] = newEnd - move.end
                move.field?.let { field ->
                    val index = ends.binarySearch(field.start, toIndex = i)
                    val startOfReceiver = field.start + offsets[if (index < 0) -index - 1 else index + 1]
                    check(expectedFields.put(newEnd, Expected(startOfReceiver, field)) == null)
                }
                move.construction?.let { kind -> check(expectedConstructors.add(TargetConstruction(start, newEnd, kind))) }
                priorEnd = move.end
            }
            val after = StringBuilder(sources.getValue(file)).apply {
                moves.asReversed().forEach { move -> replace(move.start, move.end, move.replacement) }
            }.toString()
            Proof(Prepared(file, after, moves.map(Move::line)), expectedFields, expectedConstructors)
        }
        val staged = sources.toMutableMap().also { material ->
            final.forEach { (file, proof) -> material[file] = proof.update.text }
        }
        analyze(staged, listOf(targetSdk), "target") { graph ->
            graph.forEach { scope ->
                val witness = final[scope.file] ?: return@forEach
                checkFinal(scope, witness.fields)
                val packetUses = contract.select(scope.file, scope.unit, scope.trees, staged.getValue(scope.file), true)
                    .map { TargetConstruction(it.start, it.end, it.kind) }.toSet()
                require(packetUses == witness.constructions) {
                    "Staged construction does not match exact target stock owner, signature and source spans"
                }
            }
        }
        return final.values.map(Proof::update)
    }

    class AttributionFailure(message: String) : IllegalArgumentException(message)
    internal data class Scope(val file: Path, val unit: CompilationUnitTree, val trees: Trees, val elements: Elements)
    internal fun <R> analyze(sources: Map<Path, String>, classpath: List<Path>, side: String, block: (List<Scope>) -> R): R {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "A full JDK is required for $label attribution" }
        val diag = DiagnosticCollector<JavaFileObject>()
        return compiler.getStandardFileManager(diag, null, Charsets.UTF_8).use { f ->
            f.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList<Path>())
            f.setLocationFromPaths(StandardLocation.CLASS_PATH, classpath)
            val paths = sources.keys.associateBy(Path::toUri)
            val inputs = sources.map { (file, text) ->
                object : SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
                    override fun getCharContent(ignore: Boolean): CharSequence = text
                }
            }
            val task = compiler.getTask(null, f, diag, listOf("-proc:none", "-source", "8", "-target", "8", "-Xmaxerrs", "1000"),
                null, inputs) as JavacTask
            val units = task.parse().toList()
            require(units.size == sources.size && units.map { it.sourceFile.toUri() }.toSet() == paths.keys) {
                "Compiler units do not match the exact $label source cohort"
            }
            for (unit in units) {
                val pkg = unit.packageName?.toString().orEmpty()
                require(pkg != "net.minecraft" && !pkg.startsWith("net.minecraft.") &&
                    pkg != "net.minecraftforge" && !pkg.startsWith("net.minecraftforge.")) {
                    "Authored stock namespace conflicts with $label ownership"
                }
            }
            task.analyze()
            val errors = diag.diagnostics.filter { it.kind == Diagnostic.Kind.ERROR }
            if (errors.isNotEmpty()) throw AttributionFailure(
                "$side javac attribution rejected the complete $label source (${errors.size} reported errors; first at line " +
                    errors.first().lineNumber + ")"
            )
            val trees = Trees.instance(task)
            block(units.map { Scope(paths.getValue(it.sourceFile.toUri()), it, trees, task.elements) })
        }
    }

    private fun Scope.stockType(x: Element?): Boolean {
        val t = x as? TypeElement ?: return false
        return t.qualifiedName.contentEquals(owner) && trees.getPath(t) == null
    }

    private fun Scope.stockField(x: Element?, spec: NativeRegistryField, name: String): Boolean {
        val v = x as? VariableElement ?: return false
        val modifiers = when (schema.access) {
            NativeFieldAccess.STATIC_FINAL_TYPE -> setOf(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
            NativeFieldAccess.INSTANCE_PUBLIC_MUTABLE -> setOf(Modifier.PUBLIC)
            NativeFieldAccess.INSTANCE_PUBLIC_FINAL -> setOf(Modifier.PUBLIC, Modifier.FINAL)
            NativeFieldAccess.INSTANCE_PROTECTED_MUTABLE -> setOf(Modifier.PROTECTED)
        }
        return v.kind == ElementKind.FIELD && stockType(v.enclosingElement) && v.modifiers == modifiers &&
            v.simpleName.contentEquals(name) && v.asType().toString() == schema.descriptorRoot + spec.descriptorType
    }

    private fun verifyHeldOverrides(scope: Scope) = with(scope) {
        val nativeOwner = requireNotNull(elements.getTypeElement(owner)) { "Missing exact native $label callback owner" }
        require(stockType(nativeOwner)) { "Callback owner is not the exact native $label declaration" }
        val methods = nativeOwner.enclosedElements.filterIsInstance<ExecutableElement>()
        val held = schema.heldOverrides.associateWith { spec ->
            methods.singleOrNull { m -> m.simpleName.contentEquals(spec.name) &&
                m.parameters.map { it.asType().toString() } == spec.parameters &&
                m.returnType.toString() == spec.returns }
                ?: throw IllegalArgumentException("Unverifiable native $label callback " + spec.name)
        }
        object : TreePathScanner<Unit,Unit>() {
            override fun visitMethod(node: MethodTree, ignored: Unit?) {
                val current = trees.getElement(currentPath) as? ExecutableElement
                val declaring = current?.enclosingElement as? TypeElement
                if (current != null && declaring != null) {
                    val retained = held.entries.firstOrNull { (spec, stock) ->
                        current.simpleName.contentEquals(spec.name) && elements.overrides(current, stock, declaring)
                    }
                    if (retained != null) {
                        val start = trees.sourcePositions.getStartPosition(unit, node)
                        require(start >= 0) { "No exact source position for the held $label override" }
                        throw HeldField(file, unit.lineMap.getLineNumber(start).toInt(),
                            "Native $label override ${retained.key.name} requires its separate callback migration")
                    }
                }
                super.visitMethod(node, ignored)
            }
        }.scan(unit, null)
    }

    private fun looksLikeOwner(tree: ExpressionTree): Boolean =
        tree.toString() == label || tree.toString() == owner

    private fun verifyAlreadyTarget(scope: Scope) {
        object : TreePathScanner<Unit,Unit>() {
            override fun visitMemberSelect(node: MemberSelectTree, ignored: Unit?) {
                require((node.identifier.toString() !in catalog && node.identifier.toString() !in schema.held) ||
                    !looksLikeOwner(node.expression)) {
                    "Legacy or shadowed $label selector cannot be treated as a migrated no-op"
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
                    (name.substringAfterLast('.') !in catalog && name.substringAfterLast('.') !in schema.held && !name.endsWith(".*"))) {
                    "Static $label imports are outside the explicit qualifier profile"
                }
                super.visitImport(node, ignored)
            }

            override fun visitIdentifier(node: IdentifierTree, ignored: Unit?) {
                if (instance) {
                    val hit = catalog[node.name.toString()]
                    if (hit != null && stockField(trees.getElement(currentPath), hit, hit.old)) {
                        val start = trees.sourcePositions.getStartPosition(unit, node)
                        require(start in 0L until source.length.toLong()) { "No exact held $label field source position" }
                        throw HeldField(file, unit.lineMap.getLineNumber(start).toInt(),
                            "Native $label.${hit.old} is held: this profile requires an explicit instance receiver")
                    }
                }
                super.visitIdentifier(node, ignored)
            }

            override fun visitMemberSelect(node: MemberSelectTree, ignored: Unit?) {
                val name = node.identifier.toString()
                val element = trees.getElement(currentPath) as? VariableElement
                schema.held[name]?.let { reason ->
                    if (element?.kind == ElementKind.FIELD && stockType(element.enclosingElement)) {
                        val start = trees.sourcePositions.getStartPosition(unit, node)
                        require(start in 0L until source.length.toLong()) { "No exact held $label field source position" }
                        throw HeldField(file, unit.lineMap.getLineNumber(start).toInt(), "Native $label.$name is held: $reason")
                    }
                }
                val hit = catalog[name]
                if (hit != null && ((!instance && looksLikeOwner(node.expression)) ||
                    stockField(trees.getElement(currentPath), hit, hit.old))) {
                    require(stockField(trees.getElement(currentPath), hit, hit.old)) {
                        "Legacy $label selector does not belong to the native typed owner"
                    }
                    require(instance || stockType(trees.getElement(TreePath(currentPath, node.expression)))) {
                        "Only a selected stock $label type qualifier is supported; leave access through authored or evaluated qualifier held"
                    }
                    val start = trees.sourcePositions.getStartPosition(unit,node).toInt()
                    val end = trees.sourcePositions.getEndPosition(unit,node).toInt()
                    require(start >= 0 && end in (start+hit.old.length+1)..source.length &&
                        source.substring(end-hit.old.length,end) == hit.old) { "No exact old $label field token at attributed source range" }
                    sites.add(Site(start,end,hit,unit.lineMap.getLineNumber(start.toLong()).toInt()))
                }
                super.visitMemberSelect(node, ignored)
            }
        }.scan(unit, null)
        sites
    }

    private fun checkFinal(scope: Scope, expected: Map<Int, Expected>) = with(scope) {
        val actual = mutableSetOf<Int>()
        object : TreePathScanner<Unit,Unit>() {
            override fun visitMemberSelect(node: MemberSelectTree, ignored: Unit?) {
                val end = trees.sourcePositions.getEndPosition(unit,node).toInt()
                val match = expected[end]
                if (match != null && trees.sourcePositions.getStartPosition(unit,node).toInt() == match.start) {
                    val field = match.site.field
                    if (!(stockField(trees.getElement(currentPath), field, field.target) &&
                        (instance || stockType(trees.getElement(TreePath(currentPath, node.expression)))))) {
                        val reason = "Staged $label field does not match target stock owner/descriptor for ${field.srg}"
                        if (instance) throw HeldField(file, match.site.line, reason)
                        throw IllegalArgumentException("$reason (stock key ${field.registryKey})")
                    }
                    actual.add(end)
                }
                super.visitMemberSelect(node, ignored)
            }
        }.scan(unit, null)
        require(actual == expected.keys) { "Missing staged target $label field at an expected exact range" }
    }
}

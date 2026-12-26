package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.io.path.*

/**
 * Optional integrations whose dependency has no NeoForge 26.1.2 build.
 *
 * Design (decided by references and guards only, never by mod or dependency names):
 *
 * 1. The dependency's types are the class files of its resolved 1.21.1 JAR(s), minus names that another
 *    resolved artifact or the project itself also provides. Its mod ids are the `[[mods]]` of the JAR's
 *    mods.toml. A guard is a side-effect-free test that is false whenever one of those mods is absent:
 *    `ModList.get().isLoaded(C)`, `ModList.get().getModContainerById(C).isPresent()`,
 *    `LoadingModList.get()/FMLLoader.getLoadingModList().getModFileById(C) != null`, where C is a constant
 *    string naming the mod id, or a project `static final boolean` field / no-argument static method whose
 *    whole value is such a test (directly, or memoized as `if (F == null) F = <guard>; return F;` with F
 *    assigned nowhere else). Every guard of every dependency without a 26.1.2 build counts, because
 *    none of those mods can be installed on 26.1.2.
 * 2. A reference is guarded when it is evaluated only after a guard succeeded: inside the then-branch of
 *    an `if` whose condition is a conjunction containing a guard, the right operand of `&&` whose left
 *    operand contains a guard, the then-operand of `?:` led by a guard, the else-branch of
 *    `if (!guard ...)`, the right operand of `!guard || ...`, or the statements after an early exit
 *    `if (!guard ...) { ...; return|throw; }` in the same block. An action (method reference or lambda) is
 *    also dead when it is registered in a guarded action holder: a class whose final `Runnable` field is
 *    invoked (`x.a.run()`, its only use) only after its final `BooleanSupplier` field of the same object
 *    returned true, where the registration passes a guard supplier for that field (directly to the
 *    constructor, or through a static method that forwards both parameters to it and uses them nowhere else).
 * 3. Integration classes are the compilation units with an unguarded reference to a dependency type,
 *    plus (to a fixed point) units referenced only by integration units, and units that reach an
 *    integration unit but are themselves entered only through dead entries; none of the added units
 *    may have a loading annotation, be a mixin or be named by a resource.
 * 4. Every entry into an integration class must be provably unreachable without the dependency:
 *    a code reference (type, member or reflective class-name string) from a kept unit must be guarded;
 *    an annotation on an integration class must be the dependency's own (scanned only by the
 *    dependency) or one that loads nothing (nullness, distribution markers, mixin and event-method
 *    annotations); a mixin must target only dependency types; a service entry must implement a
 *    dependency service interface. Anything else is an unproven entry and fails closed.
 * 5. The exclusion removes exactly the integration units, the guarded statements (an `if` led by the
 *    guard, or its dead branch), guarded operands (replaced by `false` or the live branch), registered
 *    dead actions (replaced by the no-op `() -> {}`, so the holder keeps its registration and reporting),
 *    imports of removed or dependency types, the integration's service lines and mixin config entries.
 *    Nothing else changes; each edited unit must still parse.
 * 6. A data generator statement is also a dead entry: a statement of a method body of a class that extends
 *    `net.minecraft.data.recipes.RecipeProvider` (through project sources and the class files of the other resolved
 *    artifacts) and dereferences a dependency type without another guard. Its guard is the dependency closure itself:
 *    the dependency has no 26.1.2 build, so the statement can never run at 26.1.2 and is skipped. Its outputs are
 *    attributed from source, never by comparing outputs: the statement must be one call `x.m(output, id...)` whose
 *    first argument is the method's `RecipeOutput` parameter and whose remaining arguments are a literal recipe id
 *    (a constant namespace and path, a `ResourceLocation.fromNamespaceAndPath/parse/withDefaultNamespace` of
 *    constants, or a constant id string), giving `data/<ns>/recipe/<path>.json` and every advancement whose
 *    `rewards.recipes` names that id. Each attributed file must exist in the accepted 1.21.1 output
 *    (`src/generated/resources`), reference the dependency (an id in one of its namespaces or its condition) and
 *    carry a `neoforge:mod_loaded` condition on one of its mod ids; no other statement may write the same id and no
 *    static resource may have its path. Those files are carried (Neo2612CarriedOutputs); anything else fails closed.
 */
internal class Neo2612OptionalIntegrations(private val module: Path) {
    /** A dependency without a 26.1.2 build, with its resolved 1.21.1 JARs. */
    class Dependency(val module: String, val jars: List<Path>, val modIds: Set<String>,
        /** Libraries only this (and other removed) declarations bring in: their types leave with it. */
        val libraries: List<Path> = emptyList())

    class Result(
        val edits: Map<Path, String>,
        val deletions: Set<Path>,
        /** Dependencies no project source or resource names. */
        val unreferenced: Set<String>,
        val errors: List<String>,
        /** Per dependency: the evidence lines for the report. */
        val evidence: Map<String, List<String>>,
        /** Accepted 1.21.1 outputs of the skipped data generator statements of kept units. */
        val carried: List<Neo2612CarriedOutputs.Output> = emptyList()
    )

    private sealed interface Target
    private data class ProjectTarget(val unit: Int) : Target
    private data class DependencyTarget(val dependency: Int, val name: String) : Target

    private class Ref(val node: Node, val target: Target, val reflective: Boolean = false)

    private inner class SourceUnit(val index: Int, val file: Path, val text: String, val cu: CompilationUnit) {
        val pkg: String = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val declared: List<TypeDeclaration<*>> = cu.findAll(TypeDeclaration::class.java).filter { it.fullyQualifiedName.isPresent }
        val names: Map<String, String> = declared.associate { it.nameAsString to it.fullyQualifiedName.get() }
        val singleImports = cu.imports.filter { !it.isStatic && !it.isAsterisk }.associate { it.name.identifier to it.nameAsString }
        val onDemand = cu.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }
        val staticSingle = cu.imports.filter { it.isStatic && !it.isAsterisk }.associate { it.name.identifier to it.name.qualifier.get().asString() }
        val lineStarts: IntArray = buildList { add(0); text.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }.toIntArray()
        val display: String get() = module.relativize(file).toString().replace('\\', '/')
        fun offset(position: com.github.javaparser.Position) = lineStarts[position.line - 1] + position.column - 1
        fun range(node: Node): IntRange = node.range.get().let { offset(it.begin) until offset(it.end) + 1 }
        fun line(node: Node) = node.range.map { it.begin.line }.orElse(0)
        fun snippet(node: Node) = node.toString().lineSequence().first().trim().let { if (it.length > 120) it.take(117) + "..." else it }
    }

    private val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
    private lateinit var units: List<SourceUnit>
    private val projectTypes = HashMap<String, Int>()
    private val dependencyTypes = HashMap<String, Int>()
    private val dependencyPackages = HashSet<String>()
    private val sharedPackages = HashSet<String>()
    private lateinit var guardIds: Set<String>
    private lateinit var allRefs: List<List<Ref>>
    private var dependencyList: List<Dependency> = emptyList()
    private var otherJars: List<Path> = emptyList()

    fun analyze(dependencies: List<Dependency>, otherArtifacts: List<Path>, guardModIds: Set<String>): Result {
        val errors = mutableListOf<String>()
        guardIds = guardModIds
        dependencyList = dependencies
        otherJars = otherArtifacts
        val files = sourceFiles("java")
        units = files.mapIndexed { index, file ->
            val text = file.readText()
            val parsed = parser.parse(text)
            require(parsed.isSuccessful && parsed.result.isPresent) { "${module.relativize(file)}: Java source does not parse: ${parsed.problems.joinToString()}" }
            SourceUnit(index, file, text, parsed.result.get())
        }
        units.forEach { unit -> unit.declared.forEach { projectTypes[it.fullyQualifiedName.get()] = unit.index } }
        val projectPackages = units.map { it.pkg }.toSet()
        // Names another kept artifact provides (a shaded library shared by two JARs) are not this dependency's.
        val otherNames = HashSet<String>()
        otherArtifacts.forEach { jar -> classNames(jar).forEach { otherNames += it; sharedPackages += it.substringBeforeLast('.', "") } }
        sharedPackages += projectPackages
        dependencies.forEachIndexed { index, dependency ->
            (dependency.jars + dependency.libraries).flatMap { classNames(it) }.forEach { name ->
                if (name !in projectTypes && name !in otherNames) {
                    dependencyTypes.putIfAbsent(name, index)
                    dependencyPackages += name.substringBeforeLast('.', "")
                }
            }
        }
        // Other JVM languages are not analysed: any mention of a dependency package there is unproven.
        listOf("kotlin", "groovy", "scala").flatMap { sourceFiles(it) }.forEach { file ->
            val text = file.readText()
            dependencyPackages.firstOrNull { it.isNotEmpty() && text.contains(it) }?.let {
                errors += "${module.relativize(file)}: non-Java source names dependency package $it; only Java sources can be proven"
            }
        }

        val refs = units.map { references(it) }
        allRefs = refs
        val referenced = BooleanArray(dependencies.size)
        refs.flatten().forEach { ref -> (ref.target as? DependencyTarget)?.let { referenced[it.dependency] = true } }
        units.forEach { unit -> unit.cu.imports.forEach { import -> importTarget(unit, import)?.let { if (it is DependencyTarget) referenced[it.dependency] = true } } }
        val resources = resourceReferences()

        // JavaParser nodes compare structurally; guards belong to the node instance.
        val guards = java.util.IdentityHashMap<Node, GuardSite?>()
        val deadMethods = units.indices.associateWith { java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodDeclaration, Boolean>()) }
        fun deadMethodSite(unit: SourceUnit, node: Node): GuardSite? {
            val method = generateSequence<Node>(node) { it.parentNode.orElse(null) }.firstOrNull { it is MethodDeclaration } as? MethodDeclaration ?: return null
            if (method !in deadMethods.getValue(unit.index)) return null
            return GuardSite(Shape.DEAD_METHOD, method, proof = "method `${method.nameAsString}` requires an unavailable dependency and has no live callers")
        }
        fun site(unit: SourceUnit, node: Node) = deadMethodSite(unit, node)
            ?: guards.getOrPut(node) { guardSite(unit, node) ?: registeredSite(unit, node) ?: carriedSite(unit, node) }
        // 3. Integration units: unguarded dependency references (unless confined to dead non-override methods whose
        //    only callers live inside integration units or guarded sites), then units used only by integration units.
        val integration = linkedMapOf<Int, String>()
        val candidateMethodOnlyUnits = mutableListOf<Int>()
        refs.forEachIndexed { index, list ->
            val unguarded = list.filter { it.target is DependencyTarget && site(units[index], it.node) == null }
            if (unguarded.isEmpty()) return@forEachIndexed
            val allInPrunableSignature = unguarded.all { ref ->
                val method = generateSequence<Node>(ref.node) { it.parentNode.orElse(null) }.firstOrNull { it is MethodDeclaration } as? MethodDeclaration
                    ?: return@all false
                val body = method.body.orElse(null)
                (body == null || !contains(body, ref.node)) && isStructurallyPrunableMethod(units[index], method)
            }
            if (allInPrunableSignature) {
                candidateMethodOnlyUnits += index
            } else {
                val ref = unguarded.first()
                val target = ref.target as DependencyTarget
                integration[index] = "references ${target.name} (${units[index].display}:${units[index].line(ref.node)})"
            }
        }
        // Promote candidate units to dead-method pruning only when every caller of those methods is inside an
        // integration unit or behind a guard; otherwise fail closed by classifying the unit as an integration class.
        var resolvedCandidates = true
        while (resolvedCandidates) {
            resolvedCandidates = false
            val iter = candidateMethodOnlyUnits.iterator()
            while (iter.hasNext()) {
                val index = iter.next()
                val unit = units[index]
                val unguarded = refs[index].filter { it.target is DependencyTarget && site(unit, it.node) == null }
                val methods = unguarded.mapNotNull { ref ->
                    generateSequence<Node>(ref.node) { it.parentNode.orElse(null) }.firstOrNull { it is MethodDeclaration } as? MethodDeclaration
                }.distinctBy { System.identityHashCode(it) }
                if (methods.all { m -> hasOnlyDeadCallers(unit, m, integration.keys, ::site) }) {
                    deadMethods.getValue(index).addAll(methods)
                    iter.remove()
                    resolvedCandidates = true
                }
            }
        }
        for (index in candidateMethodOnlyUnits) {
            val unit = units[index]
            val ref = refs[index].first { it.target is DependencyTarget && site(unit, it.node) == null }
            val target = ref.target as DependencyTarget
            integration[index] = "references ${target.name} (${unit.display}:${unit.line(ref.node)})"
        }
        val referrers = units.indices.associateWith { mutableSetOf<Int>() }
        refs.forEachIndexed { from, list -> list.forEach { ref -> (ref.target as? ProjectTarget)?.unit?.takeIf { it != from }?.let { referrers.getValue(it) += from } } }
        val resourceNamed = resources.mapNotNull { it.unit }.toSet()
        val helperOf = HashMap<Int, Set<Int>>()
        var grew = true
        while (grew) {
            grew = false
            for (unit in units) {
                if (unit.index in integration || unit.index in resourceNamed) continue
                if (isMixin(unit) || loadingAnnotations(unit).isNotEmpty()) continue
                val from = referrers.getValue(unit.index)
                if (from.isNotEmpty() && integration.keys.containsAll(from)) {
                    integration[unit.index] = "used only by integration classes " + from.sorted().joinToString { units[it].display }
                    helperOf[unit.index] = from.toSet()
                    grew = true
                    continue
                }
            }
            // Units entered only through dead entries (guarded, or registered behind a guard) or from each other are
            // unreachable without the mods; those from which an integration unit is reachable go with it.
            val dead = units.map { it.index }.filter { index ->
                index !in integration && index !in resourceNamed && referrers.getValue(index).isNotEmpty() && !isMixin(units[index]) && loadingAnnotations(units[index]).isEmpty()
            }.toMutableSet()
            var shrank = true
            while (shrank) {
                shrank = dead.removeAll { index ->
                    referrers.getValue(index).any { source -> source !in dead && source !in integration &&
                        refs[source].any { (it.target as? ProjectTarget)?.unit == index && site(units[source], it.node) == null } }
                }
            }
            var reaching = true
            while (reaching) {
                reaching = false
                for (index in dead.toList()) {
                    if (index in integration) continue
                    val bridge = refs[index].firstOrNull { ref -> (ref.target as? ProjectTarget)?.unit?.let { it in integration } == true } ?: continue
                    val reached = (bridge.target as ProjectTarget).unit
                    val unit = units[index]
                    val entries = referrers.getValue(index).filter { it !in integration && it != index }.flatMap { source ->
                        refs[source].filter { (it.target as? ProjectTarget)?.unit == index }.map { "${units[source].display}:${units[source].line(it.node)}" } }
                    integration[index] = "reaches integration class ${units[reached].display} (${unit.display}:${unit.line(bridge.node)}) and is entered only through dead entries" +
                        if (entries.isEmpty()) "" else " (${entries.distinct().joinToString()})"
                    helperOf[index] = setOf(reached)
                    reaching = true
                    grew = true
                }
            }
        }

        fun owner(index: Int, depth: Int = 0): Int? = dependencyOf(index, refs)
            ?: if (depth < 8) helperOf[index].orEmpty().firstNotNullOfOrNull { owner(it, depth + 1) } else null

        // 4. Entries into the integration units.
        val edits = units.associate { it.index to mutableListOf<Edit>() }
        val evidence = linkedMapOf<String, MutableList<String>>()
        fun note(dependency: Int?, text: String) {
            val keys = if (dependency != null) listOf(dependencies[dependency].module) else dependencies.indices.filter { referenced[it] }.map { dependencies[it].module }
            keys.forEach { evidence.getOrPut(it) { mutableListOf() } += text }
        }
        for (index in integration.keys) {
            val unit = units[index]
            loadingAnnotations(unit).forEach { (annotation, name) ->
                errors += "${unit.display}:${unit.line(annotation)}: integration class is loaded by @$name without its dependency"
            }
        }
        for (reference in resources) {
            val unit = reference.unit ?: continue
            if (unit !in integration) continue
            when (reference.kind) {
                ResourceKind.SERVICE -> if (reference.dependency == null && reference.serviceOwner !in integration) {
                    errors += "${reference.display}: service entry ${reference.name} is loaded through ${reference.service}, which is not a dependency or integration interface"
                }
                ResourceKind.MIXIN -> {
                    val targets = mixinTargets(units[unit])
                    if (targets.isEmpty() || targets.any { it !is DependencyTarget }) {
                        errors += "${reference.display}: mixin ${reference.name} also targets classes outside its dependency"
                    }
                }
                ResourceKind.OTHER -> errors += "${reference.display}: resource names integration class ${reference.name}; only service and mixin entries can be proven"
            }
        }
        for (unit in units) {
            if (unit.index in integration) continue
            for (ref in refs[unit.index]) {
                val target = ref.target
                val entersIntegration = target is ProjectTarget && target.unit in integration
                if (!entersIntegration && target !is DependencyTarget) continue
                val guard = site(unit, ref.node)
                if (guard == null) {
                    val what = if (target is ProjectTarget) "integration class ${units[target.unit].display}" else (target as DependencyTarget).name
                    errors += "${unit.display}:${unit.line(ref.node)}: unguarded entry into $what: `${unit.snippet(ref.node)}`"
                    // Why the entered class stayed an integration class although it is a data generator.
                    if (target is ProjectTarget) carryFailures.remove(target.unit)?.let { errors += it }
                    continue
                }
                edits.getValue(unit.index) += guard.edit(unit).also { it.dependency = (target as? DependencyTarget)?.dependency ?: owner((target as ProjectTarget).unit) }
            }
            for (import in unit.cu.imports) {
                val target = importTarget(unit, import) ?: continue
                if (target is DependencyTarget || (target is ProjectTarget && target.unit in integration)) {
                    edits.getValue(unit.index) += removal(unit, import, "removed import ${import.nameAsString}").also {
                        it.dependency = (target as? DependencyTarget)?.dependency ?: owner((target as ProjectTarget).unit)
                    }
                }
            }
        }

        // 5. Apply.
        val output = linkedMapOf<Path, String>()
        val deletions = integration.keys.map { units[it].file }.toSet()
        for (unit in units) {
            if (unit.index in integration) continue
            val list = edits.getValue(unit.index)
            if (list.isEmpty()) continue
            val applied = apply(unit.text, list)
            val reparsed = parser.parse(applied)
            if (!reparsed.isSuccessful) {
                errors += "${unit.display}: excluding guarded entries leaves unparsable source: ${reparsed.problems.firstOrNull()}"
                continue
            }
            output[unit.file] = applied
            outermost(list).forEach { edit -> note(edit.dependency, "${unit.display}:${edit.line}: ${edit.description}") }
        }
        pruneSourceAssertionTests(integration, output, edits, errors, ::owner, ::note)
        for ((index, reason) in integration) {
            val dependency = owner(index)
            note(dependency, "removed integration class ${units[index].display} (${reason})")
        }
        val resourceEdits = resourceRemovals(resources.filter { it.unit in integration && it.kind != ResourceKind.OTHER })
        resourceEdits.forEach { (file, text) -> output[file] = text }
        resources.filter { it.unit in integration && it.kind != ResourceKind.OTHER }.forEach { note(it.dependency ?: owner(it.unit!!), "${it.display}: removed ${it.kind.name.lowercase()} entry ${it.name}") }
        val unreferenced = dependencies.indices.filter { !referenced[it] }.map { dependencies[it].module }.toSet()
        return Result(output, deletions, unreferenced, errors, evidence, carriedOutputs(integration.keys, errors))
    }

    private fun dependencyOf(unit: Int, refs: List<List<Ref>>) = refs[unit].firstNotNullOfOrNull { (it.target as? DependencyTarget)?.dependency }

    private sealed interface TestReadTarget {
        data class Retired(val display: String, val dependency: Int?) : TestReadTarget
        data class KeptEdited(val unit: SourceUnit, val afterText: String) : TestReadTarget
        data object Unrelated : TestReadTarget
    }

    /**
     * Updates JUnit source-assertion tests when optional integrations without a 26.1.2 build are excluded:
     * 1) Clears a `@Test` body whose only resolved source inputs are deleted integration files.
     * 2) Prunes `() -> assertTrue(var.contains("RetiredClass"), ...)` arms inside `assertAll(...)` when the kept
     *    subject file lost that uniquely-owned integration class via exclusion.
     */
    private fun pruneSourceAssertionTests(
        integration: Map<Int, String>,
        output: MutableMap<Path, String>,
        edits: Map<Int, MutableList<Edit>>,
        errors: MutableList<String>,
        owner: (Int) -> Int?,
        note: (Int?, String) -> Unit
    ) {
        if (integration.isEmpty()) return
        val unitsByDisplay = units.associateBy { it.display }
        val allTopLevelBySimple = linkedMapOf<String, MutableList<Pair<SourceUnit, String>>>()
        for (u in units) {
            for (t in u.cu.types) {
                val fqn = t.fullyQualifiedName.orElse(null) ?: continue
                allTopLevelBySimple.getOrPut(t.nameAsString) { mutableListOf() } += u to fqn
            }
        }
        val retiredUniqueTypes = linkedMapOf<String, Int?>()
        for ((simple, decls) in allTopLevelBySimple) {
            val single = decls.singleOrNull() ?: continue
            val (u, fqn) = single
            if (u.index in integration) {
                val dep = owner(u.index)
                retiredUniqueTypes[simple] = dep
                retiredUniqueTypes[fqn] = dep
            }
        }

        fun unwrapLiteralPath(expr: Expression): String? = when (val u = unwrap(expr)) {
            is StringLiteralExpr -> u.asString()
            is MethodCallExpr -> when {
                u.nameAsString == "of" && u.arguments.size == 1 && u.scope.map { it.toString() in setOf("Path", "java.nio.file.Path") }.orElse(false) ->
                    (unwrap(u.getArgument(0)) as? StringLiteralExpr)?.asString()
                u.nameAsString == "get" && u.arguments.size == 1 && u.scope.map { it.toString() in setOf("Paths", "java.nio.file.Paths") }.orElse(false) ->
                    (unwrap(u.getArgument(0)) as? StringLiteralExpr)?.asString()
                else -> null
            }
            else -> null
        }

        fun resolveTarget(rawPath: String): TestReadTarget {
            val norm = rawPath.replace('\\', '/').trimStart('/')
            if (!norm.endsWith(".java")) return TestReadTarget.Unrelated
            val matched = unitsByDisplay[norm]
                ?: (if ("src/" !in norm) units.singleOrNull { it.display.endsWith("/$norm") } else null)
                ?: return TestReadTarget.Unrelated
            if (matched.index in integration) return TestReadTarget.Retired(matched.display, owner(matched.index))
            val editedText = output[matched.file]
            return if (editedText != null) TestReadTarget.KeptEdited(matched, editedText) else TestReadTarget.Unrelated
        }

        fun isFilesReadString(call: MethodCallExpr): Boolean =
            call.nameAsString == "readString" && call.arguments.size in 1..2 &&
                call.scope.map { it.toString() in setOf("Files", "java.nio.file.Files") }.orElse(false)

        fun isReadHelperMethod(decl: MethodDeclaration): Boolean {
            if (decl.typeAsString != "String" || decl.parameters.size != 1) return false
            if (decl.getParameter(0).typeAsString !in setOf("String", "java.lang.String", "Path", "java.nio.file.Path")) return false
            val ret = decl.body.orElse(null)?.statements?.singleOrNull()?.let { it as? ReturnStmt }?.expression?.orElse(null) ?: return false
            val inner = unwrap(ret) as? MethodCallExpr ?: return false
            if (!isFilesReadString(inner)) return false
            val pName = decl.getParameter(0).nameAsString
            return when (val arg = unwrap(inner.getArgument(0))) {
                is NameExpr -> arg.nameAsString == pName
                is MethodCallExpr -> arg.arguments.size == 1 && (unwrap(arg.getArgument(0)) as? NameExpr)?.nameAsString == pName &&
                    ((arg.nameAsString == "of" && arg.scope.map { it.toString() in setOf("Path", "java.nio.file.Path") }.orElse(false)) ||
                        (arg.nameAsString == "get" && arg.scope.map { it.toString() in setOf("Paths", "java.nio.file.Paths") }.orElse(false)))
                else -> false
            }
        }

        for (unit in units) {
            if (unit.index in integration || !unit.display.startsWith("src/test/java/") || "org.junit.jupiter" !in unit.text) continue
            val newEdits = mutableListOf<Edit>()
            for (cls in unit.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val readHelpers = cls.methods.filter(::isReadHelperMethod).map { it.nameAsString }.toSet()
                for (method in cls.methods) {
                    if (method.annotations.none { it.nameAsString.substringAfterLast('.') == "Test" }) continue
                    if (method.parameters.isNotEmpty() || method.type.asString() != "void") continue
                    val body = method.body.orElse(null) ?: continue

                    val reads = mutableListOf<TestReadTarget>()
                    var hasUnresolvedRead = false
                    for (call in body.findAll(MethodCallExpr::class.java)) {
                        val isRead = isFilesReadString(call) || (!call.scope.isPresent && call.arguments.size == 1 && call.nameAsString in readHelpers)
                        if (!isRead) continue
                        val lit = unwrapLiteralPath(call.getArgument(0))
                        if (lit != null) reads += resolveTarget(lit) else hasUnresolvedRead = true
                    }
                    if (!hasUnresolvedRead && reads.isNotEmpty() && reads.all { it is TestReadTarget.Retired } &&
                        body.findAll(MethodCallExpr::class.java).none { it.nameAsString in setOf("assertFalse", "assertThrows") }) {
                        val retired = reads.filterIsInstance<TestReadTarget.Retired>()
                        newEdits += Edit(
                            unit.range(body),
                            "{}",
                            "cleared assertions reading retired integration file ${retired.joinToString { it.display }}",
                            unit.line(method),
                            retired.firstNotNullOfOrNull { it.dependency }
                        )
                        continue
                    }

                    val editedSubjects = reads.filterIsInstance<TestReadTarget.KeptEdited>()
                    if (editedSubjects.isEmpty() || retiredUniqueTypes.isEmpty()) continue
                    for (call in body.findAll(MethodCallExpr::class.java)) {
                        if (call.nameAsString != "assertAll" || call.arguments.size < 2) continue
                        if (!call.arguments.all { it is LambdaExpr && it.parameters.isEmpty() }) continue
                        val deadIndices = linkedSetOf<Int>()
                        val removedSyms = linkedSetOf<String>()
                        var firstDep: Int? = null
                        for ((idx, arg) in call.arguments.withIndex()) {
                            val lam = arg as LambdaExpr
                            val stmt = (lam.body as? BlockStmt)?.statements?.singleOrNull() ?: lam.body
                            val assertCall = (stmt as? ExpressionStmt)?.expression?.let(::unwrap) as? MethodCallExpr ?: continue
                            if (assertCall.nameAsString != "assertTrue" || assertCall.arguments.size !in 1..2) continue
                            val containsCall = unwrap(assertCall.getArgument(0)) as? MethodCallExpr ?: continue
                            if (containsCall.nameAsString != "contains" || containsCall.arguments.size != 1) continue
                            val sym = (unwrap(containsCall.getArgument(0)) as? StringLiteralExpr)?.asString() ?: continue
                            if (sym !in retiredUniqueTypes) continue
                            val stripped = editedSubjects.any { sym in it.unit.text && sym !in it.afterText }
                            if (!stripped) continue
                            deadIndices += idx
                            removedSyms += sym
                            if (firstDep == null) firstDep = retiredUniqueTypes[sym]
                        }
                        if (deadIndices.isNotEmpty() && deadIndices.size < call.arguments.size) {
                            val keptArgs = call.arguments.indices
                                .filter { it !in deadIndices }
                                .joinToString(", ") { unit.text.substring(unit.range(call.getArgument(it))) }
                            newEdits += Edit(
                                unit.range(call),
                                "${call.nameAsString}($keptArgs)",
                                "removed assertions checking retired integration symbol(s) ${removedSyms.joinToString()}",
                                unit.line(call),
                                firstDep
                            )
                        }
                    }
                }
            }
            if (newEdits.isEmpty()) continue
            val combined = edits.getValue(unit.index) + newEdits
            val applied = apply(unit.text, combined)
            val reparsed = parser.parse(applied)
            if (!reparsed.isSuccessful) {
                errors += "${unit.display}: pruning retired integration assertions leaves unparsable source: ${reparsed.problems.firstOrNull()}"
                continue
            }
            output[unit.file] = applied
            outermost(newEdits).forEach { edit -> note(edit.dependency, "${unit.display}:${edit.line}: ${edit.description}") }
        }
    }

    private fun sourceFiles(language: String): List<Path> {
        val src = module.resolve("src")
        if (!src.isDirectory()) return emptyList()
        return src.listDirectoryEntries().filter { it.resolve(language).isDirectory() }.flatMap { set ->
            Files.walk(set.resolve(language)).use { paths -> paths.filter { it.isRegularFile() && it.extension in setOf("java", "kt", "kts", "groovy", "scala") }.toList() }
        }.filter { language != "java" || it.extension == "java" }.sorted()
    }

    // ---- Names ---------------------------------------------------------------------------------

    private fun classify(name: String): Target? {
        projectTypes[name]?.let { return ProjectTarget(it) }
        dependencyTypes[name]?.let { return DependencyTarget(it, name) }
        var prefix = name
        while (prefix.contains('.')) {
            prefix = prefix.substringBeforeLast('.')
            projectTypes[prefix]?.let { return ProjectTarget(it) }
            dependencyTypes[prefix]?.let { return DependencyTarget(it, prefix) }
        }
        return null
    }

    private fun resolveSimple(unit: SourceUnit, name: String): Target? {
        unit.names[name]?.let { return ProjectTarget(unit.index) }
        unit.singleImports[name]?.let { return classify(it) }
        projectTypes[if (unit.pkg.isEmpty()) name else "${unit.pkg}.$name"]?.let { return ProjectTarget(it) }
        for (pkg in unit.onDemand) if (classifyExact("$pkg.$name")) return classify("$pkg.$name")
        return null
    }

    private fun classifyExact(name: String) = name in projectTypes || name in dependencyTypes

    private fun resolveDotted(unit: SourceUnit, dotted: String): Target? {
        val first = dotted.substringBefore('.')
        resolveSimple(unit, first)?.let { target ->
            if (target is DependencyTarget && dotted.contains('.')) {
                val nested = target.name + dotted.removePrefix(first)
                return DependencyTarget(target.dependency, if (nested in dependencyTypes) nested else target.name)
            }
            return target
        }
        return if (dotted.contains('.')) classify(dotted) else null
    }

    /** An external (non-project, non-dependency) type name as far as imports determine it. */
    private fun externalNames(unit: SourceUnit, name: String): List<String> {
        if (name.contains('.')) return listOf(name)
        unit.singleImports[name]?.let { return listOf(it) }
        return listOf("java.lang.$name") + unit.onDemand.map { "$it.$name" }
    }

    private fun importTarget(unit: SourceUnit, import: ImportDeclaration): Target? = when {
        import.isStatic -> classify(if (import.isAsterisk) import.nameAsString else import.name.qualifier.get().asString())
        import.isAsterisk -> {
            val pkg = import.nameAsString
            if (pkg in dependencyPackages && pkg !in sharedPackages) DependencyTarget(dependencyTypes.entries.first { it.key.startsWith("$pkg.") }.value, "$pkg.*")
            else classify(pkg)?.takeIf { classifyExact(pkg) }
        }
        else -> classify(import.nameAsString)
    }

    private fun references(unit: SourceUnit): List<Ref> {
        val refs = mutableListOf<Ref>()
        val cu = unit.cu
        fun inImport(node: Node): Boolean {
            var current: Node? = node
            while (current != null) { if (current is ImportDeclaration || current is com.github.javaparser.ast.PackageDeclaration) return true; current = current.parentNode.orElse(null) }
            return false
        }
        cu.findAll(ClassOrInterfaceType::class.java).forEach { type ->
            val parent = type.parentNode.orElse(null)
            if (parent is ClassOrInterfaceType && parent.scope.orElse(null) === type) return@forEach
            resolveDotted(unit, type.nameWithScope)?.let { refs += Ref(type, it) }
        }
        cu.findAll(NameExpr::class.java).forEach { name ->
            if (inImport(name)) return@forEach
            val target = resolveSimple(unit, name.nameAsString) ?: unit.staticSingle[name.nameAsString]?.let { classify(it) }
            target?.let { refs += Ref(name, it) }
        }
        cu.findAll(FieldAccessExpr::class.java).forEach { access ->
            val parent = access.parentNode.orElse(null)
            if (parent is FieldAccessExpr && parent.scope === access) return@forEach
            if (!pureName(access)) return@forEach
            val text = access.toString()
            if (resolveSimple(unit, text.substringBefore('.')) != null) return@forEach
            classify(text)?.let { refs += Ref(access, it) }
        }
        cu.findAll(MethodCallExpr::class.java).forEach { call ->
            if (call.scope.isPresent) return@forEach
            unit.staticSingle[call.nameAsString]?.let { owner -> classify(owner)?.let { refs += Ref(call, it) } }
        }
        cu.findAll(AnnotationExpr::class.java).forEach { annotation ->
            if (inImport(annotation)) return@forEach
            resolveDotted(unit, annotation.nameAsString)?.let { refs += Ref(annotation, it) }
        }
        cu.findAll(StringLiteralExpr::class.java).forEach { literal ->
            val value = literal.asString().replace('/', '.').replace('$', '.')
            projectTypes[value]?.let { refs += Ref(literal, ProjectTarget(it), reflective = true) }
        }
        if (isMixin(unit)) mixinAnnotation(unit)?.findAll(StringLiteralExpr::class.java)?.forEach { literal ->
            (classify(literal.asString().replace('/', '.').replace('$', '.')) as? DependencyTarget)?.let { refs += Ref(literal, it) }
        }
        cu.imports.filter { it.isStatic && it.isAsterisk }.forEach { import ->
            // An on-demand static import of a dependency type makes every unqualified name a possible reference.
            classify(import.nameAsString)?.let { if (it is DependencyTarget) refs += Ref(import, it) }
        }
        return refs.filter { (it.target as? ProjectTarget)?.unit != unit.index }
    }

    private fun pureName(expression: Expression): Boolean = when (expression) {
        is NameExpr -> true
        is FieldAccessExpr -> pureName(expression.scope)
        else -> false
    }

    // ---- Guards --------------------------------------------------------------------------------

    private fun unwrap(expression: Expression): Expression = if (expression is EnclosedExpr) unwrap(expression.inner) else expression

    private fun names(unit: SourceUnit, expression: Expression, type: String): Boolean = when (expression) {
        is NameExpr -> type.substringAfterLast('.') == expression.nameAsString && expression.nameAsString !in unit.names &&
            (unit.singleImports[expression.nameAsString] == type || type.substringBeforeLast('.') in unit.onDemand)
        is FieldAccessExpr -> pureName(expression) && expression.toString() == type
        else -> false
    }

    private fun constant(unit: SourceUnit, expression: Expression, depth: Int = 0): String? {
        if (depth > 4) return null
        return when (val e = unwrap(expression)) {
            is StringLiteralExpr -> e.asString()
            is BinaryExpr -> if (e.operator == BinaryExpr.Operator.PLUS) constant(unit, e.left, depth + 1)?.let { l -> constant(unit, e.right, depth + 1)?.let { l + it } } else null
            is NameExpr, is FieldAccessExpr -> staticFinal(unit, e)?.let { (owner, initializer) -> constant(owner, initializer, depth + 1) }
            else -> null
        }
    }

    /** The initializer of the project `static final` field an expression names, with its unit. */
    private fun staticFinal(unit: SourceUnit, expression: Expression): Pair<SourceUnit, Expression>? {
        val (owner, name) = when (expression) {
            is NameExpr -> {
                val local = fieldsNamed(unit, expression.nameAsString)
                if (local.size == 1) return unit to local.single()
                val imported = unit.staticSingle[expression.nameAsString] ?: return null
                imported to expression.nameAsString
            }
            is FieldAccessExpr -> {
                val scope = expression.scope
                val type = if (pureName(scope)) resolveDotted(unit, scope.toString()) else null
                val ownerUnit = (type as? ProjectTarget)?.unit ?: return null
                val candidates = fieldsNamed(units[ownerUnit], expression.nameAsString)
                return if (candidates.size == 1) units[ownerUnit] to candidates.single() else null
            }
            else -> return null
        }
        val ownerUnit = projectTypes[owner] ?: return null
        val candidates = fieldsNamed(units[ownerUnit], name)
        return if (candidates.size == 1) units[ownerUnit] to candidates.single() else null
    }

    private fun fieldsNamed(unit: SourceUnit, name: String): List<Expression> = unit.cu.findAll(FieldDeclaration::class.java)
        .filter { it.isStatic && it.isFinal }.flatMap { it.variables }.filter { it.nameAsString == name }.mapNotNull { it.initializer.orElse(null) }

    /** Whether [expression] is a guard: false whenever a mod without a 26.1.2 build is absent. */
    private fun isGuard(unit: SourceUnit, expression: Expression, depth: Int = 0, allowImpure: Boolean = false): Boolean {
        if (depth > 8) return false
        val e = unwrap(expression)
        fun guardedId(argument: Expression) = constant(unit, argument) in guardIds
        return when (e) {
            is MethodCallExpr -> when {
                isDirectModCall(unit, e, ::guardedId) -> true
                e.arguments.isEmpty() -> {
                    staticMethod(unit, e)?.let { (owner, body) -> isGuard(owner, body, depth + 1, allowImpure) }
                        ?: instanceGuardCall(unit, e, depth + 1, allowImpure)
                }
                else -> {
                    paramStaticGuardCall(unit, e, allowImpure)
                        || instanceGuardCall(unit, e, depth + 1, allowImpure)
                }
            }
            is BinaryExpr -> isDirectModBinary(unit, e, ::guardedId)
            is NameExpr, is FieldAccessExpr -> staticFinal(unit, e)?.let { (owner, initializer) -> isGuard(owner, initializer, depth + 1, allowImpure = true) } ?: false
            else -> false
        }
    }

    private fun isModListCall(unit: SourceUnit, scope: Expression?): Boolean =
        scope is MethodCallExpr && scope.nameAsString == "get" && scope.arguments.isEmpty() &&
            scope.scope.map { names(unit, it, "net.neoforged.fml.ModList") }.orElse(false)

    private fun isLoadingListCall(unit: SourceUnit, scope: Expression?): Boolean =
        scope is MethodCallExpr && scope.arguments.isEmpty() && (
            (scope.nameAsString == "get" && scope.scope.map { names(unit, it, "net.neoforged.fml.loading.LoadingModList") }.orElse(false)) ||
                (scope.nameAsString == "getLoadingModList" && scope.scope.map { names(unit, it, "net.neoforged.fml.loading.FMLLoader") }.orElse(false)))

    private fun isDirectModCall(unit: SourceUnit, call: MethodCallExpr, matchesId: (Expression) -> Boolean): Boolean = when {
        call.nameAsString == "isLoaded" && call.arguments.size == 1 && isModListCall(unit, call.scope.orElse(null)) -> matchesId(call.arguments[0])
        call.nameAsString == "isPresent" && call.arguments.isEmpty() -> call.scope.orElse(null).let { inner ->
            inner is MethodCallExpr && inner.nameAsString == "getModContainerById" && inner.arguments.size == 1 &&
                isModListCall(unit, inner.scope.orElse(null)) && matchesId(inner.arguments[0])
        }
        else -> false
    }

    private fun isModFileLookup(unit: SourceUnit, expr: Expression, matchesId: (Expression) -> Boolean): Boolean =
        unwrap(expr).let {
            it is MethodCallExpr && it.nameAsString == "getModFileById" && it.arguments.size == 1 &&
                (isLoadingListCall(unit, it.scope.orElse(null)) || isModListCall(unit, it.scope.orElse(null))) &&
                matchesId(it.arguments[0])
        }

    private fun isDirectModBinary(unit: SourceUnit, expr: BinaryExpr, matchesId: (Expression) -> Boolean): Boolean =
        expr.operator == BinaryExpr.Operator.NOT_EQUALS && listOf(expr.left to expr.right, expr.right to expr.left).any { (call, other) ->
            unwrap(other) is NullLiteralExpr && isModFileLookup(unit, call, matchesId)
        }

    private fun isDirectModCheckExpr(unit: SourceUnit, expr: Expression, matchesId: (Expression) -> Boolean): Boolean = when (val u = unwrap(expr)) {
        is MethodCallExpr -> isDirectModCall(unit, u, matchesId)
        is BinaryExpr -> isDirectModBinary(unit, u, matchesId) ||
            (u.operator == BinaryExpr.Operator.AND && (isDirectModCheckExpr(unit, u.left, matchesId) || isDirectModCheckExpr(unit, u.right, matchesId)))
        else -> false
    }

    private fun isAbsentCheckExpr(unit: SourceUnit, expr: Expression, matchesId: (Expression) -> Boolean, modFileLocals: Set<String>): Boolean = when (val u = unwrap(expr)) {
        is UnaryExpr -> u.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT && isDirectModCheckExpr(unit, u.expression, matchesId)
        is BinaryExpr -> u.operator == BinaryExpr.Operator.EQUALS && listOf(u.left to u.right, u.right to u.left).any { (lhs, rhs) ->
            unwrap(rhs) is NullLiteralExpr && (isModFileLookup(unit, lhs, matchesId) || (unwrap(lhs) as? NameExpr)?.nameAsString in modFileLocals)
        }
        is MethodCallExpr -> u.nameAsString == "isEmpty" && u.arguments.isEmpty() && u.scope.orElse(null).let { inner ->
            inner is MethodCallExpr && inner.nameAsString == "getModContainerById" && inner.arguments.size == 1 &&
                isModListCall(unit, inner.scope.orElse(null)) && matchesId(inner.arguments[0])
        }
        else -> false
    }

    private fun returnsOnlyFalse(stmt: Statement): Boolean = when (stmt) {
        is ReturnStmt -> (stmt.expression.orElse(null)?.let(::unwrap) as? BooleanLiteralExpr)?.value == false
        is BlockStmt -> stmt.statements.lastOrNull()?.let(::returnsOnlyFalse) == true &&
            stmt.findAll(ReturnStmt::class.java).all { (it.expression.orElse(null)?.let(::unwrap) as? BooleanLiteralExpr)?.value == false }
        else -> false
    }

    private fun isReassigned(scope: Node, name: String): Boolean =
        scope.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name }

    private data class ParamGuard(val paramIndex: Int, val pure: Boolean)
    private val paramGuardCache = java.util.IdentityHashMap<MethodDeclaration, ParamGuard?>()
    private val paramGuardActive = java.util.IdentityHashMap<MethodDeclaration, Boolean>()

    /**
     * A project static boolean method `m(..., String modId, ...)` that provably returns false whenever `modId` is
     * absent (via a direct check, delegation to another guard method, or an early `return false` before any other return).
     * Never caches inconclusive results caused by recursion cycles or depth cutoffs.
     */
    private fun paramStaticGuard(owner: SourceUnit, method: MethodDeclaration, depth: Int = 0): Pair<ParamGuard?, Boolean> {
        if (paramGuardCache.containsKey(method)) return paramGuardCache[method] to true
        if (depth > 8 || paramGuardActive.containsKey(method)) return null to false
        if (!method.isStatic || method.type.asString() != "boolean" || method.parameters.isEmpty()) return null to true
        val statements = method.body.orElse(null)?.statements ?: return null to true
        paramGuardActive[method] = true
        var cacheable = true
        val result = try {
            run {
                for ((idx, param) in method.parameters.withIndex()) {
                    if (param.isVarArgs || param.type.asString() !in setOf("String", "java.lang.String")) continue
                    val paramName = param.nameAsString
                    if (isReassigned(method, paramName)) continue
                    val matchesParam: (Expression) -> Boolean = { (unwrap(it) as? NameExpr)?.nameAsString == paramName }
                    // Direct single-statement return or delegation.
                    (statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)?.let { ret ->
                        val unwrapped = unwrap(ret)
                        if (isDirectModCheckExpr(owner, unwrapped, matchesParam)) return@run ParamGuard(idx, pure = true)
                        if (unwrapped is MethodCallExpr && unwrapped.arguments.isNotEmpty()) {
                            val callee = resolveStaticMethod(owner, unwrapped)
                            if (callee != null && callee.second !== method) {
                                val (delegated, calleeCacheable) = paramStaticGuard(callee.first, callee.second, depth + 1)
                                if (!calleeCacheable) cacheable = false
                                if (delegated != null && delegated.paramIndex < unwrapped.arguments.size &&
                                    matchesParam(unwrapped.arguments[delegated.paramIndex])) {
                                    return@run ParamGuard(idx, pure = delegated.pure)
                                }
                            }
                        }
                    }
                    // Early-return guard before any non-false return statement.
                    val modFileLocals = mutableSetOf<String>()
                    var sawNonTrivialBeforeCheck = false
                    var proven = false
                    for (stmt in statements) {
                        if (stmt is IfStmt && stmt.elseStmt.isEmpty &&
                            isAbsentCheckExpr(owner, stmt.condition, matchesParam, modFileLocals) &&
                            returnsOnlyFalse(stmt.thenStmt)) {
                            proven = true
                            break
                        }
                        // No non-false return may execute before the absent-mod check.
                        if (stmt.findAll(ReturnStmt::class.java).any { (it.expression.orElse(null)?.let(::unwrap) as? BooleanLiteralExpr)?.value != false }) {
                            break
                        }
                        var recordedLookup = false
                        if (stmt is ExpressionStmt) {
                            val decl = stmt.expression as? VariableDeclarationExpr
                            if (decl != null && decl.variables.size == 1) {
                                val variable = decl.variables[0]
                                val init = variable.initializer.orElse(null)
                                if (init != null && isModFileLookup(owner, init, matchesParam) && !isReassigned(method, variable.nameAsString)) {
                                    modFileLocals += variable.nameAsString
                                    recordedLookup = true
                                }
                            }
                        }
                        if (!recordedLookup) sawNonTrivialBeforeCheck = true
                    }
                    if (proven) return@run ParamGuard(idx, pure = !sawNonTrivialBeforeCheck)
                }
                null
            }
        } finally {
            paramGuardActive.remove(method)
        }
        val finalCacheable = cacheable || result != null
        if (finalCacheable) paramGuardCache[method] = result
        return result to finalCacheable
    }

    private fun resolveStaticMethod(unit: SourceUnit, call: MethodCallExpr): Pair<SourceUnit, MethodDeclaration>? {
        val owner = call.scope.map { scope -> if (pureName(scope)) (resolveDotted(unit, scope.toString()) as? ProjectTarget)?.unit else null }
            .orElse(unit.staticSingle[call.nameAsString]?.let { projectTypes[it] } ?: unit.index) ?: return null
        val candidates = units[owner].cu.findAll(MethodDeclaration::class.java).filter {
            it.nameAsString == call.nameAsString && it.isStatic && it.parameters.size == call.arguments.size
        }
        return candidates.singleOrNull()?.let { units[owner] to it }
    }

    private fun paramStaticGuardCall(unit: SourceUnit, call: MethodCallExpr, allowImpure: Boolean): Boolean {
        val (owner, method) = resolveStaticMethod(unit, call) ?: return false
        val guard = paramStaticGuard(owner, method, depth = 0).first ?: return false
        if (!allowImpure && !guard.pure) return false
        val arg = call.arguments.getOrNull(guard.paramIndex) ?: return false
        return constant(unit, arg) in guardIds
    }

    /** A base class storing a modId passed to `super(modId)` and an installed flag set only from a mod-list lookup on it. */
    private data class BaseModFlag(val unitIndex: Int, val type: ClassOrInterfaceDeclaration, val getter: String, val modIdParamIndex: Int, val constructorArity: Int)

    private val baseModFlags: List<BaseModFlag> by lazy {
        units.flatMap { unit ->
            unit.declared.filterIsInstance<ClassOrInterfaceDeclaration>().filter { !it.isInterface }.mapNotNull { type ->
                findBaseModFlag(unit, type)
            }
        }
    }

    private fun findBaseModFlag(unit: SourceUnit, type: ClassOrInterfaceDeclaration): BaseModFlag? {
        val modIdFields = type.fields.filter { !it.isStatic && it.isFinal && it.elementType.asString() in setOf("String", "java.lang.String") }
            .flatMap { it.variables }.filter { it.initializer.isEmpty }.map { it.nameAsString }
        val flagFields = type.fields.filter { !it.isStatic && !it.isFinal && it.isPrivate && it.elementType.asString() == "boolean" }
            .flatMap { it.variables }.filter { v -> v.initializer.map { (unwrap(it) as? BooleanLiteralExpr)?.value == false }.orElse(true) }
            .map { it.nameAsString }
        if (modIdFields.isEmpty() || flagFields.isEmpty()) return null
        for (modIdField in modIdFields) {
            val ctor = type.constructors.singleOrNull() ?: continue
            val modIdParamIndex = ctor.parameters.indexOfFirst { param ->
                param.type.asString() in setOf("String", "java.lang.String") &&
                    ctor.body.statements.any { stmt ->
                        val assign = (stmt as? ExpressionStmt)?.expression as? AssignExpr ?: return@any false
                        val targetName = when (val t = assign.target) {
                            is NameExpr -> t.nameAsString
                            is FieldAccessExpr -> if (t.scope is ThisExpr) t.nameAsString else null
                            else -> null
                        }
                        targetName == modIdField && (assign.value as? NameExpr)?.nameAsString == param.nameAsString
                    }
            }
            if (modIdParamIndex < 0) continue
            val matchesModIdField: (Expression) -> Boolean = { expr ->
                when (val u = unwrap(expr)) {
                    is NameExpr -> u.nameAsString == modIdField
                    is FieldAccessExpr -> u.scope is ThisExpr && u.nameAsString == modIdField
                    else -> false
                }
            }
            for (flagField in flagFields) {
                val assignments = type.findAll(AssignExpr::class.java).filter { a ->
                    when (val t = a.target) {
                        is NameExpr -> t.nameAsString == flagField
                        is FieldAccessExpr -> t.scope is ThisExpr && t.nameAsString == flagField
                        else -> false
                    }
                }
                if (assignments.size != 1) continue
                val assign = assignments.single()
                val assignMethod = assign.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                val modFileLocals = assignMethod.body.orElse(null)?.statements.orEmpty().mapNotNull { stmt ->
                    val decl = (stmt as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return@mapNotNull null
                    val v = decl.variables.singleOrNull() ?: return@mapNotNull null
                    val init = v.initializer.orElse(null) ?: return@mapNotNull null
                    if (isModFileLookup(unit, init, matchesModIdField) && !isReassigned(assignMethod, v.nameAsString)) v.nameAsString else null
                }.toSet()
                val rhsValid = isDirectModCheckExpr(unit, assign.value, matchesModIdField) ||
                    (unwrap(assign.value) as? BinaryExpr)?.let { b ->
                        b.operator == BinaryExpr.Operator.NOT_EQUALS && listOf(b.left to b.right, b.right to b.left).any { (l, r) ->
                            unwrap(r) is NullLiteralExpr && (unwrap(l) as? NameExpr)?.nameAsString in modFileLocals
                        }
                    } == true
                if (!rhsValid) continue
                val getter = type.methods.singleOrNull { m ->
                    !m.isStatic && !m.isAbstract && m.parameters.isEmpty() && m.type.asString() == "boolean" &&
                        (m.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)?.let { ret ->
                            when (val u = unwrap(ret)) {
                                is NameExpr -> u.nameAsString == flagField
                                is FieldAccessExpr -> u.scope is ThisExpr && u.nameAsString == flagField
                                else -> false
                            }
                        } == true
                } ?: continue
                return BaseModFlag(unit.index, type, getter.nameAsString, modIdParamIndex, ctor.parameters.size)
            }
        }
        return null
    }

    /** If [type] extends a [BaseModFlag] and every constructor passes a guarded modId to `super(...)`, returns its getter name. */
    private fun guardedSubclassFlagGetter(unit: SourceUnit, type: ClassOrInterfaceDeclaration): String? {
        if (type.isInterface) return null
        val extended = type.extendedTypes.singleOrNull() ?: return null
        val target = resolveDotted(unit, extended.nameWithScope) as? ProjectTarget ?: return null
        val base = baseModFlags.firstOrNull { it.unitIndex == target.unit && it.type.nameAsString == extended.nameAsString } ?: return null
        if (type.methods.any { it.nameAsString == base.getter && it.parameters.isEmpty() }) return null
        val typeName = type.nameAsString
        val hasSubclassOverriding = units.any { u ->
            u.declared.filterIsInstance<ClassOrInterfaceDeclaration>().any { sub ->
                sub !== type && sub.extendedTypes.any { it.nameAsString == typeName } &&
                    sub.methods.any { it.nameAsString == base.getter && it.parameters.isEmpty() }
            }
        }
        if (hasSubclassOverriding) return null
        val ctors = type.constructors
        if (ctors.isEmpty()) return null
        val allGuarded = ctors.all { ctor ->
            val superCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return@all false
            !superCall.isThis && superCall.arguments.size == base.constructorArity &&
                constant(unit, superCall.arguments[base.modIdParamIndex]) in guardIds
        }
        return if (allGuarded) base.getter else null
    }

    private fun instanceGuardCall(unit: SourceUnit, call: MethodCallExpr, depth: Int, allowImpure: Boolean): Boolean {
        if (depth > 4) return false
        val scope = call.scope.orElse(null)
        if (scope != null && scope !is ThisExpr) return false
        val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val flagGetter = guardedSubclassFlagGetter(unit, enclosing) ?: return false
        if (call.nameAsString == flagGetter && call.arguments.isEmpty()) return true
        // Instance helper on the same guarded subclass whose body exits with `return false` when `!flagGetter()`.
        val helper = enclosing.methods.singleOrNull {
            !it.isStatic && it.nameAsString == call.nameAsString && it.parameters.size == call.arguments.size && it.type.asString() == "boolean"
        } ?: return false
        // Require no subclass overriding this helper.
        val typeName = enclosing.nameAsString
        if (units.any { u -> u.declared.filterIsInstance<ClassOrInterfaceDeclaration>().any { sub ->
                sub !== enclosing && sub.extendedTypes.any { it.nameAsString == typeName } &&
                    sub.methods.any { it.nameAsString == helper.nameAsString && it.parameters.size == helper.parameters.size }
            } }) return false
        // Call arguments may have side effects: allow as a leading guard only when zero-arg (otherwise allowImpure / conjunction only).
        if (!allowImpure && call.arguments.isNotEmpty()) return false
        val stmts = helper.body.orElse(null)?.statements ?: return false
        val first = stmts.firstOrNull() ?: return false
        fun isNegatedFlag(expr: Expression): Boolean {
            val u = unwrap(expr) as? UnaryExpr ?: return false
            if (u.operator != UnaryExpr.Operator.LOGICAL_COMPLEMENT) return false
            val inner = unwrap(u.expression) as? MethodCallExpr ?: return false
            return inner.nameAsString == flagGetter && inner.arguments.isEmpty() && inner.scope.map { it is ThisExpr }.orElse(true)
        }
        return first is IfStmt && first.elseStmt.isEmpty && isNegatedFlag(first.condition) && returnsOnlyFalse(first.thenStmt)
    }

    private fun isStructurallyPrunableMethod(unit: SourceUnit, method: MethodDeclaration): Boolean {
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (owner.isInterface || method.isAbstract || method.isPublic || method.isProtected) return false
        if (method.annotations.any { externalNames(unit, it.nameAsString).contains("java.lang.Override") }) return false
        // Must carry no loading/event annotations.
        val hasLoadingAnnotation = method.annotations.any { ann ->
            val name = ann.nameAsString
            when (resolveDotted(unit, name)) {
                is DependencyTarget -> false
                is ProjectTarget -> true
                null -> externalNames(unit, name).none { it in inertAnnotations || inertPrefixes.any { prefix -> it.startsWith(prefix) } } ||
                    externalNames(unit, name).contains("net.neoforged.bus.api.SubscribeEvent")
            }
        }
        if (hasLoadingAnnotation) return false
        // Cannot prune methods that might override a superclass or interface contract.
        if (owner.implementedTypes.isNotEmpty()) return false
        for (ext in owner.extendedTypes) {
            val superTarget = resolveDotted(unit, ext.nameWithScope) as? ProjectTarget ?: return false
            if (units[superTarget.unit].cu.findAll(MethodDeclaration::class.java).any { it.nameAsString == method.nameAsString }) return false
        }
        return true
    }

    private fun hasOnlyDeadCallers(owner: SourceUnit, method: MethodDeclaration, integrationUnits: Set<Int>, site: (SourceUnit, Node) -> GuardSite?): Boolean {
        val name = method.nameAsString
        for (u in units) {
            if (u.index in integrationUnits) continue
            for (call in u.cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != name) continue
                if (u === owner && contains(method, call)) continue
                if (site(u, call) == null) return false
            }
            for (ref in u.cu.findAll(MethodReferenceExpr::class.java)) {
                if (ref.identifier != name) continue
                if (u === owner && contains(method, ref)) continue
                if (site(u, ref) == null) return false
            }
        }
        return true
    }

    /** The returned expression of a project no-argument static method whose body is `return <expression>;`. */
    private fun staticMethod(unit: SourceUnit, call: MethodCallExpr): Pair<SourceUnit, Expression>? {
        val owner = call.scope.map { scope -> if (pureName(scope)) (resolveDotted(unit, scope.toString()) as? ProjectTarget)?.unit else null }
            .orElse(unit.staticSingle[call.nameAsString]?.let { projectTypes[it] } ?: unit.index) ?: return null
        val methods = units[owner].cu.findAll(MethodDeclaration::class.java).filter { it.nameAsString == call.nameAsString && it.isStatic && it.parameters.isEmpty() }
        return methods.singleOrNull()?.let { guardBody(units[owner], it) }
    }

    /**
     * The value of a no-argument static method: `return <expression>;`, or the memoized
     * `if (F == null) F = <expression>; return F;` where the static field F has no other assignment.
     */
    private fun guardBody(owner: SourceUnit, method: MethodDeclaration): Pair<SourceUnit, Expression>? {
        val body = method.body.orElse(null)?.statements ?: return null
        (body.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)?.let { return owner to it }
        if (body.size != 2) return null
        val test = body[0] as? IfStmt ?: return null
        val field = ((body[1] as? ReturnStmt)?.expression?.orElse(null) as? NameExpr)?.nameAsString ?: return null
        val condition = unwrap(test.condition) as? BinaryExpr ?: return null
        if (test.elseStmt.isPresent || condition.operator != BinaryExpr.Operator.EQUALS ||
            setOf(condition.left, condition.right).none { (it as? NameExpr)?.nameAsString == field } || setOf(condition.left, condition.right).none { it is NullLiteralExpr }) return null
        val assignment = ((test.thenStmt as? BlockStmt)?.statements?.singleOrNull() ?: test.thenStmt).let { (it as? ExpressionStmt)?.expression as? AssignExpr } ?: return null
        if ((assignment.target as? NameExpr)?.nameAsString != field || assignment.operator != AssignExpr.Operator.ASSIGN) return null
        val declaration = owner.cu.findAll(FieldDeclaration::class.java).filter { it.isStatic && !it.isFinal }.flatMap { it.variables }.singleOrNull { it.nameAsString == field } ?: return null
        if (declaration.initializer.map { it !is NullLiteralExpr }.orElse(false)) return null
        val assignments = units.flatMap { unit -> unit.cu.findAll(AssignExpr::class.java).map { unit to it } }.filter { (unit, a) ->
            val target = a.target
            (target is NameExpr && target.nameAsString == field && unit === owner) ||
                (target is FieldAccessExpr && target.nameAsString == field && (target.scope is ThisExpr && unit === owner ||
                    pureName(target.scope) && (resolveDotted(unit, target.scope.toString()) as? ProjectTarget)?.unit == owner.index)) }.map { it.second }
        if (assignments.size != 1 || assignments.single() !== assignment) return null
        return owner to assignment.value
    }

    private fun conjunctionGuard(unit: SourceUnit, expression: Expression): Boolean = unwrap(expression).let {
        isGuard(unit, it, allowImpure = true) || (it is BinaryExpr && it.operator == BinaryExpr.Operator.AND && (conjunctionGuard(unit, it.left) || conjunctionGuard(unit, it.right)))
    }

    /** The guard is evaluated first, so a false guard short-circuits everything else. */
    private fun leadingGuard(unit: SourceUnit, expression: Expression): Boolean = unwrap(expression).let {
        isGuard(unit, it, allowImpure = false) || (it is BinaryExpr && it.operator == BinaryExpr.Operator.AND && leadingGuard(unit, it.left))
    }

    /** True, with no other evaluation, whenever the guarded mod is absent. */
    private fun trueWhenAbsent(unit: SourceUnit, expression: Expression): Boolean = unwrap(expression).let {
        (it is UnaryExpr && it.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT && leadingGuard(unit, it.expression)) ||
            (it is BinaryExpr && it.operator == BinaryExpr.Operator.OR && trueWhenAbsent(unit, it.left))
    }

    private fun abrupt(statement: Statement): Boolean = when (statement) {
        is ReturnStmt, is ThrowStmt -> true
        is BlockStmt -> statement.statements.lastOrNull()?.let { abrupt(it) } ?: false
        else -> false
    }

    private enum class Shape { IF_THEN, IF_ELSE, AND_RIGHT, OR_RIGHT, TERNARY_THEN, TERNARY_ELSE, EARLY_EXIT, REGISTERED, CARRIED, DEAD_METHOD }
    private inner class GuardSite(val shape: Shape, val node: Node, val block: BlockStmt? = null, val leading: Boolean = true, val proof: String = "") {
        fun edit(unit: SourceUnit): Edit = when (shape) {
            Shape.DEAD_METHOD -> removal(unit, node, "removed dead integration method `${(node as MethodDeclaration).nameAsString}`: $proof")
            Shape.REGISTERED -> Edit(unit.range(node), "() -> {}", "replaced the registered action `${unit.snippet(node)}` with a no-op: $proof", unit.line(node))
            Shape.CARRIED -> removal(unit, node, "skipped the data generator statement `${unit.snippet(node)}`: $proof")
            Shape.IF_THEN -> {
                val statement = node as IfStmt
                val guard = "`${unit.snippet(statement.condition)}`"
                when {
                    !leading -> Edit(unit.range(statement.thenStmt), "{}", "emptied the then-branch guarded by $guard", unit.line(statement))
                    statement.elseStmt.isPresent -> Edit(unit.range(statement), unit.text.substring(unit.range(statement.elseStmt.get())),
                        "kept only the else-branch of the statement guarded by $guard", unit.line(statement))
                    else -> removal(unit, statement, "removed the statement guarded by $guard")
                }
            }
            Shape.IF_ELSE -> (node as IfStmt).let { Edit(unit.range(it), unit.text.substring(unit.range(it.thenStmt)),
                "kept only the branch taken without the mod (`${unit.snippet(it.condition)}`)", unit.line(it)) }
            Shape.AND_RIGHT, Shape.OR_RIGHT -> (node as BinaryExpr).let { Edit(unit.range(it.right), "false",
                "replaced the operand evaluated only after `${unit.snippet(it.left)}` with false", unit.line(it)) }
            Shape.TERNARY_THEN -> (node as ConditionalExpr).let { Edit(unit.range(it), "(" + unit.text.substring(unit.range(it.elseExpr)) + ")",
                "kept the branch taken without the mod (`${unit.snippet(it.condition)}`)", unit.line(it)) }
            Shape.TERNARY_ELSE -> (node as ConditionalExpr).let { Edit(unit.range(it), "(" + unit.text.substring(unit.range(it.thenExpr)) + ")",
                "kept the branch taken without the mod (`${unit.snippet(it.condition)}`)", unit.line(it)) }
            Shape.EARLY_EXIT -> {
                val statement = node as IfStmt
                val last = block!!.statements.last()
                Edit(unit.range(statement).first until unit.range(last).last + 1, unit.text.substring(unit.range(statement.thenStmt)),
                    "kept the early exit taken without the mod (`${unit.snippet(statement.condition)}`) and removed the statements after it", unit.line(statement))
            }
        }
    }

    private fun guardSite(unit: SourceUnit, node: Node): GuardSite? {
        var child: Node = node
        var parent = node.parentNode.orElse(null)
        while (parent != null) {
            when (parent) {
                is IfStmt -> {
                    if (child === parent.thenStmt && conjunctionGuard(unit, parent.condition)) return GuardSite(Shape.IF_THEN, parent, leading = leadingGuard(unit, parent.condition))
                    if (child === parent.elseStmt.orElse(null) && trueWhenAbsent(unit, parent.condition)) return GuardSite(Shape.IF_ELSE, parent)
                }
                is BinaryExpr -> {
                    if (parent.operator == BinaryExpr.Operator.AND && child === parent.right && conjunctionGuard(unit, parent.left)) return GuardSite(Shape.AND_RIGHT, parent)
                    if (parent.operator == BinaryExpr.Operator.OR && child === parent.right && trueWhenAbsent(unit, parent.left)) return GuardSite(Shape.OR_RIGHT, parent)
                }
                is ConditionalExpr -> {
                    if (child === parent.thenExpr && leadingGuard(unit, parent.condition)) return GuardSite(Shape.TERNARY_THEN, parent)
                    if (child === parent.elseExpr && trueWhenAbsent(unit, parent.condition)) return GuardSite(Shape.TERNARY_ELSE, parent)
                }
                is BlockStmt -> {
                    val index = parent.statements.indexOfFirst { it === child }
                    for (j in 0 until index) {
                        val earlier = parent.statements[j]
                        if (earlier is IfStmt && !earlier.elseStmt.isPresent && trueWhenAbsent(unit, earlier.condition) && abrupt(earlier.thenStmt)) {
                            return GuardSite(Shape.EARLY_EXIT, earlier, parent)
                        }
                    }
                }
                is BodyDeclaration<*> -> if (parent.parentNode.orElse(null) is TypeDeclaration<*>) return null
                is ImportDeclaration, is CompilationUnit -> return null
            }
            child = parent
            parent = parent.parentNode.orElse(null)
        }
        return null
    }

    // ---- Guarded action holders ------------------------------------------------------------------

    /** A class whose final [action] Runnable runs only after its final [check] BooleanSupplier of the same object returned true. */
    private class Holder(val unit: Int, val type: ClassOrInterfaceDeclaration, val action: String, val check: String, val evidence: String)

    private val holders: List<Holder> by lazy {
        units.flatMap { unit ->
            unit.declared.filterIsInstance<ClassOrInterfaceDeclaration>().filter { !it.isInterface }.flatMap { type ->
                val fields = type.fields.filter { it.isFinal && !it.isStatic }
                fun named(fqn: String) = fields.filter { field -> externalNames(unit, field.elementType.asString()).contains(fqn) }.flatMap { it.variables }.map { it.nameAsString }
                val checks = named("java.util.function.BooleanSupplier")
                named("java.lang.Runnable").mapNotNull { action -> guardedInvocations(unit, type, action, checks)?.let { (check, evidence) -> Holder(unit.index, type, action, check, evidence) } }
            }
        }
    }

    /** The check field guarding every invocation of [action], when every use of [action] is such an invocation. */
    private fun guardedInvocations(owner: SourceUnit, type: ClassOrInterfaceDeclaration, action: String, checks: List<String>): Pair<String, String>? {
        if (checks.isEmpty()) return null
        // Inside the holder only the constructors may name the field (assigning it from a parameter).
        val inside = type.findAll(NameExpr::class.java).filter { it.nameAsString == action && generateSequence<Node>(it) { n -> n.parentNode.orElse(null) }.none { n -> n is ConstructorDeclaration } }
        if (inside.isNotEmpty()) return null
        val used = mutableSetOf<String>()
        val evidence = mutableListOf<String>()
        for (unit in units) for (access in unit.cu.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == action }) {
            if (access.scope is ThisExpr && generateSequence<Node>(access) { it.parentNode.orElse(null) }.any { it === type } &&
                (access.parentNode.orElse(null) as? AssignExpr)?.target === access) continue
            val call = access.parentNode.orElse(null) as? MethodCallExpr ?: return null
            if (call.nameAsString != "run" || call.arguments.isNotEmpty() || call.scope.orElse(null) !== access) return null
            val receiver = access.scope as? NameExpr ?: return null
            val check = checks.firstOrNull { checkDominates(unit, call, receiver.nameAsString, it) } ?: return null
            used += check
            evidence += "${unit.display}:${unit.line(call)}"
        }
        return if (used.size == 1 && evidence.isNotEmpty()) used.single() to "${owner.display} runs ${type.nameAsString}.$action only after ${type.nameAsString}.${used.single()} returned true (${evidence.joinToString()})" else null
    }

    /** Whether [call] runs only after `receiver.check.getAsBoolean()` returned true, with [receiver] never reassigned. */
    private fun checkDominates(unit: SourceUnit, call: MethodCallExpr, receiver: String, check: String): Boolean {
        val method = generateSequence<Node>(call) { it.parentNode.orElse(null) }.firstOrNull { it is CallableDeclaration<*> } ?: return false
        if (method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == receiver }) return false
        if (method.findAll(UnaryExpr::class.java).any { (it.expression as? NameExpr)?.nameAsString == receiver }) return false
        fun checks(expression: Expression): Boolean = when (val e = unwrap(expression)) {
            is MethodCallExpr -> (e.nameAsString == "getAsBoolean" && e.arguments.isEmpty() && e.scope.orElse(null).let { s ->
                    s is FieldAccessExpr && s.nameAsString == check && (s.scope as? NameExpr)?.nameAsString == receiver }) ||
                (e.arguments.size == 1 && (e.arguments[0] as? NameExpr)?.nameAsString == receiver && checkHelper(unit, e, check))
            else -> false
        }
        var child: Node = call
        var parent = call.parentNode.orElse(null)
        while (parent != null && parent !== method) {
            if (parent is IfStmt && child === parent.thenStmt && checks(parent.condition)) return true
            if (parent is BlockStmt) {
                val index = parent.statements.indexOfFirst { it === child }
                for (j in 0 until index) {
                    val earlier = parent.statements[j] as? IfStmt ?: continue
                    val condition = unwrap(earlier.condition)
                    if (!earlier.elseStmt.isPresent && abrupt(earlier.thenStmt) && condition is UnaryExpr &&
                        condition.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT && checks(condition.expression)) return true
                }
            }
            if (parent is LambdaExpr || (parent is BodyDeclaration<*> && parent !== method)) return false
            child = parent
            parent = parent.parentNode.orElse(null)
        }
        return false
    }

    /** A project static method `m(p)` whose result is true only when `p.check.getAsBoolean()` returned true. */
    private fun checkHelper(unit: SourceUnit, call: MethodCallExpr, check: String): Boolean {
        val owner = call.scope.map { scope -> if (pureName(scope)) (resolveDotted(unit, scope.toString()) as? ProjectTarget)?.unit else null }.orElse(unit.index) ?: return false
        val method = units[owner].cu.findAll(MethodDeclaration::class.java).singleOrNull { it.nameAsString == call.nameAsString && it.parameters.size == 1 && it.isStatic } ?: return false
        val parameter = method.parameters[0].nameAsString
        fun returnsCheck(statement: Statement?) = (statement as? ReturnStmt)?.expression?.orElse(null)?.let { e ->
            e is MethodCallExpr && e.nameAsString == "getAsBoolean" && e.arguments.isEmpty() && e.scope.orElse(null).let { s ->
                s is FieldAccessExpr && s.nameAsString == check && (s.scope as? NameExpr)?.nameAsString == parameter } } ?: false
        val body = method.body.orElse(null)?.statements ?: return false
        if (body.size == 1 && returnsCheck(body[0])) return true
        val attempt = body.singleOrNull() as? TryStmt ?: return false
        if (attempt.finallyBlock.isPresent || attempt.resources.isNotEmpty() || attempt.tryBlock.statements.size != 1 || !returnsCheck(attempt.tryBlock.statements[0])) return false
        return attempt.catchClauses.all { clause ->
            val returns = clause.body.findAll(ReturnStmt::class.java)
            returns.size == 1 && returns.single() === clause.body.statements.lastOrNull() && (returns.single().expression.orElse(null) as? BooleanLiteralExpr)?.value == false
        }
    }

    /** A supplier argument that is a guard: `T::m` naming a guard method, or `() -> <guard>`. */
    private fun guardSupplier(unit: SourceUnit, argument: Expression): String? = when (argument) {
        is MethodReferenceExpr -> {
            val scope = argument.scope
            val owner = if (scope is TypeExpr) (resolveDotted(unit, scope.type.asString()) as? ProjectTarget)?.unit else null
            val method = owner?.let { o -> units[o].cu.findAll(MethodDeclaration::class.java).singleOrNull { it.nameAsString == argument.identifier && it.isStatic && it.parameters.isEmpty() } }
            method?.let { guardBody(units[owner], it) }?.takeIf { (u, e) -> isGuard(u, e) }?.let { argument.toString() }
        }
        is LambdaExpr -> if (argument.parameters.isEmpty()) {
            val body = argument.body
            val expression = (body as? ExpressionStmt)?.expression ?: ((body as? BlockStmt)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
            expression?.takeIf { isGuard(unit, it) }?.let { argument.toString() }
        } else null
        else -> null
    }

    /** The parameter list a call with [count] arguments binds to, when exactly one of [candidates] accepts it. */
    private fun <T : CallableDeclaration<*>> binding(candidates: List<T>, count: Int): T? = candidates.filter { callable ->
        val size = callable.parameters.size
        val varargs = callable.parameters.lastOrNull()?.isVarArgs == true
        size == count || (varargs && count >= size - 1)
    }.singleOrNull()

    /** An action argument that a guarded holder runs only after the guard passed with it returned true. */
    private fun registeredSite(unit: SourceUnit, node: Node): GuardSite? {
        var current: Node = node
        while (true) {
            val parent = current.parentNode.orElse(null) ?: return null
            if ((current is MethodReferenceExpr || current is LambdaExpr) && (parent is MethodCallExpr || parent is ObjectCreationExpr)) {
                val arguments = (parent as com.github.javaparser.ast.nodeTypes.NodeWithArguments<*>).arguments
                val index = arguments.indexOfFirst { it === current }
                if (index >= 0) return registration(unit, parent, arguments.toList(), index, current as Expression)
            }
            if (parent is BodyDeclaration<*> || parent is CompilationUnit) return null
            current = parent
        }
    }

    private fun registration(unit: SourceUnit, call: Node, arguments: List<Expression>, index: Int, action: Expression): GuardSite? {
        if (action is LambdaExpr && action.parameters.isNotEmpty()) return null
        // Direct construction of a holder, or a static method forwarding two parameters into one.
        fun holderFor(type: String, owner: SourceUnit): Holder? = holders.firstOrNull { holder ->
            (resolveDotted(owner, type) as? ProjectTarget)?.unit == holder.unit && holder.type.nameAsString == type.substringAfterLast('.') }
        fun constructorFields(holder: Holder, count: Int): Map<Int, String>? {
            val constructor = binding(holder.type.constructors, count) ?: return null
            return constructor.parameters.withIndex().associate { (position, parameter) ->
                val assigned = constructor.body.statements.mapNotNull { (it as? ExpressionStmt)?.expression as? AssignExpr }.filter { assign ->
                    (assign.value as? NameExpr)?.nameAsString == parameter.nameAsString }.mapNotNull { (it.target as? FieldAccessExpr)?.takeIf { f -> f.scope is ThisExpr }?.nameAsString }
                position to (assigned.singleOrNull() ?: "")
            }
        }
        val (holder, actionPosition, checkPosition) = when (call) {
            is ObjectCreationExpr -> {
                val holder = holderFor(call.type.nameWithScope, unit) ?: return null
                val fields = constructorFields(holder, arguments.size) ?: return null
                Triple(holder, index.takeIf { fields[it] == holder.action } ?: return null, fields.entries.singleOrNull { it.value == holder.check }?.key ?: return null)
            }
            is MethodCallExpr -> {
                val owner = call.scope.map { scope -> if (pureName(scope)) (resolveDotted(unit, scope.toString()) as? ProjectTarget)?.unit else null }.orElse(unit.index) ?: return null
                val method = binding(units[owner].cu.findAll(MethodDeclaration::class.java).filter { it.nameAsString == call.nameAsString && it.isStatic }, arguments.size) ?: return null
                if (index >= method.parameters.size || method.parameters[index].isVarArgs) return null
                val creations = method.findAll(ObjectCreationExpr::class.java)
                val creation = creations.singleOrNull() ?: return null
                val holder = holderFor(creation.type.nameWithScope, units[owner]) ?: return null
                val fields = constructorFields(holder, creation.arguments.size) ?: return null
                fun forwarded(parameter: String, field: String): Boolean {
                    val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == parameter }
                    return uses.size == 1 && creation.arguments.indexOfFirst { it === uses.single() }.let { it >= 0 && fields[it] == field }
                }
                val actionParameter = method.parameters[index].nameAsString
                val checkIndex = method.parameters.indexOfFirst { forwarded(it.nameAsString, holder.check) }
                if (!forwarded(actionParameter, holder.action) || checkIndex < 0) return null
                Triple(holder, index, checkIndex)
            }
            else -> return null
        }
        if (actionPosition != index) return null
        val guard = guardSupplier(unit, arguments.getOrNull(checkPosition) ?: return null) ?: return null
        return GuardSite(Shape.REGISTERED, action, proof = "it is registered with the guard `$guard`, and ${holder.evidence}")
    }

    // ---- Data generator statements ---------------------------------------------------------------

    private class Carry(val unit: Int, val statement: Statement, val outputs: List<Neo2612CarriedOutputs.Output>, val proof: String)
    private val carries = java.util.IdentityHashMap<Statement, Carry?>()
    /** Per unit: why a data generator statement that needs a dependency could not be carried. */
    private val carryFailures = linkedMapOf<Int, MutableList<String>>()
    private val providerTypes = java.util.IdentityHashMap<TypeDeclaration<*>, Boolean>()

    /** A reference inside a recipe provider statement whose outputs are carried: the statement is skipped at 26.1.2. */
    private fun carriedSite(unit: SourceUnit, node: Node): GuardSite? {
        if (allRefs[unit.index].none { it.target is DependencyTarget }) return null
        val statement = providerStatement(unit, node) ?: return null
        val carry = if (carries.containsKey(statement)) carries[statement] else carry(unit, statement).also { carries[statement] = it }
        return carry?.let { GuardSite(Shape.CARRIED, it.statement, proof = it.proof) }
    }

    /** The statement of a recipe provider's method body that contains [node]. */
    private fun providerStatement(unit: SourceUnit, node: Node): Statement? {
        var child: Node = node
        var parent = node.parentNode.orElse(null)
        while (parent != null) {
            if (parent is BlockStmt) {
                val method = parent.parentNode.orElse(null)
                if (method is MethodDeclaration && method.body.orElse(null) === parent) {
                    val type = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
                    return (child as? Statement)?.takeIf { recipeProvider(unit, type) }
                }
            }
            if (parent is TypeDeclaration<*> || parent is CompilationUnit) return null
            child = parent
            parent = parent.parentNode.orElse(null)
        }
        return null
    }

    /** Whether [type] extends the 1.21.1 RecipeProvider, through project sources and the other artifacts' class files. */
    private fun recipeProvider(unit: SourceUnit, type: ClassOrInterfaceDeclaration, depth: Int = 0): Boolean = providerTypes.getOrPut(type) {
        depth < 16 && type.extendedTypes.any { extended ->
            val name = extended.nameWithScope
            when (val target = resolveDotted(unit, name)) {
                is ProjectTarget -> units[target.unit].declared.filterIsInstance<ClassOrInterfaceDeclaration>()
                    .singleOrNull { it.nameAsString == name.substringAfterLast('.') }?.let { recipeProvider(units[target.unit], it, depth + 1) } ?: false
                is DependencyTarget -> false
                null -> externalNames(unit, name).any { libraryExtends(it, RECIPE_PROVIDER, 0) }
            }
        }
    }

    private fun libraryExtends(name: String, target: String, depth: Int): Boolean {
        if (name == target) return true
        if (depth > 16) return false
        val (jar, entry) = libraryClasses[name] ?: return false
        val supertypes = runCatching { ZipFile(jar.toFile()).use { zip -> zip.getInputStream(zip.getEntry(entry)).use { supertypes(it.readBytes()) } } }.getOrNull() ?: return false
        return supertypes.any { libraryExtends(it, target, depth + 1) }
    }

    /** Class files of the other resolved artifacts by canonical name. */
    private val libraryClasses: Map<String, Pair<Path, String>> by lazy {
        val index = HashMap<String, Pair<Path, String>>()
        for (jar in otherJars) runCatching {
            ZipFile(jar.toFile()).use { zip ->
                zip.entries().asSequence().filter { it.name.endsWith(".class") && !it.name.startsWith("META-INF/") }.forEach { entry ->
                    index.putIfAbsent(entry.name.removeSuffix(".class").replace('/', '.').replace('$', '.'), jar to entry.name)
                }
            }
        }
        index
    }

    private fun contains(ancestor: Node, node: Node): Boolean = generateSequence(node) { it.parentNode.orElse(null) }.any { it === ancestor }

    /** The skip and the carried outputs of a provider statement that dereferences a dependency type, or null. */
    private fun carry(unit: SourceUnit, statement: Statement): Carry? {
        val inside = allRefs[unit.index].filter { ref ->
            ref.target is DependencyTarget && contains(statement, ref.node) && guardSite(unit, ref.node) == null && registeredSite(unit, ref.node) == null
        }
        if (inside.isEmpty()) return null
        val where = "${unit.display}:${unit.line(statement)}"
        val owners = inside.map { (it.target as DependencyTarget).dependency }.distinct()
        val integration = owners.joinToString { dependencyList[it].module }
        val needs = inside.map { (it.target as DependencyTarget).name }.distinct().joinToString()
        fun fail(reason: String): Carry? {
            carryFailures.getOrPut(unit.index) { mutableListOf() } +=
                "$where: data generator statement `${unit.snippet(statement)}` needs $needs ($integration has no 26.1.2 build), but its outputs cannot be carried: $reason"
            return null
        }
        val call = (statement as? ExpressionStmt)?.expression as? MethodCallExpr
            ?: return fail("only a single recipe output call `x.m(output, id)` can be attributed")
        val method = statement.parentNode.flatMap { it.parentNode }.orElse(null) as MethodDeclaration
        if (!recipeOutputSink(unit, call, method)) return fail("its first argument is not the method's unassigned RecipeOutput parameter")
        val id = recipeId(unit, call.arguments.drop(1)) ?: return fail("its output id is not a literal recipe id")
        val accepted = module.resolve("src/generated/resources")
        if (!accepted.isDirectory()) return fail("there is no accepted 1.21.1 data generator output (src/generated/resources)")
        val modIds = owners.flatMap { dependencyList[it].modIds }.toSet()
        if (modIds.isEmpty()) return fail("$integration declares no mod id that could condition its outputs")
        val recipe = accepted.resolve("data/${id.substringBefore(':')}/recipe/${id.substringAfter(':')}.json")
        if (!recipe.isRegularFile()) return fail("recipe $id is not in the accepted 1.21.1 output (${module.relativize(recipe).toString().replace('\\', '/')})")
        val writers = outputCalls[id].orEmpty().filter { (_, other) -> !contains(statement, other) }
        if (writers.isNotEmpty()) return fail("${writers.joinToString { (owner, other) -> "${owner.display}:${owner.line(other)}" }} also writes recipe $id")
        val outputs = mutableListOf<Neo2612CarriedOutputs.Output>()
        for (file in listOf(recipe) + advancementsRewarding[id].orEmpty()) {
            val relative = accepted.relativize(file).toString().replace('\\', '/')
            val json = runCatching { Json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull() ?: return fail("$relative is not a JSON object")
            if (!mentions(json, modIds)) return fail("$relative references none of ${modIds.joinToString()}")
            if (!conditioned(json, modIds)) return fail("$relative has no top-level neoforge:mod_loaded condition on ${modIds.joinToString()}, so 26.1.2 would decode it")
            if (file != recipe) {
                val rewards = ((json["rewards"] as? JsonObject)?.get("recipes") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                if (rewards != listOf(id)) return fail("$relative also rewards ${rewards.filter { it != id }.joinToString()}")
            }
            if (module.resolve("src/main/resources").resolve(relative).exists()) return fail("$relative is also a static resource")
            outputs += Neo2612CarriedOutputs.Output(relative, file, sha256(file), id, where, integration, modIds)
        }
        val proof = "$integration has no NeoForge 26.1.2 build, so the statement can never run at 26.1.2 (its guard is the 26.1.2 dependency closure); " +
            "its accepted 1.21.1 output ${outputs.joinToString { it.path }} (conditioned on neoforge:mod_loaded ${modIds.joinToString()}) is carried to ${Neo2612CarriedOutputs.ROOT}"
        return Carry(unit.index, statement, outputs, proof)
    }

    /** The call's first argument is a never-reassigned RecipeOutput parameter of [method]. */
    private fun recipeOutputSink(unit: SourceUnit, call: MethodCallExpr, method: CallableDeclaration<*>?): Boolean {
        val sink = call.arguments.firstOrNull() as? NameExpr ?: return false
        if (method == null) return false
        val parameter = method.parameters.singleOrNull { it.nameAsString == sink.nameAsString } ?: return false
        val type = parameter.type.asString()
        return resolveDotted(unit, type) == null && RECIPE_OUTPUT in externalNames(unit, type) &&
            method.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == sink.nameAsString }
    }

    /** A literal recipe id: a constant namespace and path, or one constant location. */
    private fun recipeId(unit: SourceUnit, arguments: List<Expression>): String? = when (arguments.size) {
        1 -> location(unit, arguments[0])
        2 -> constant(unit, arguments[0])?.let { namespace -> constant(unit, arguments[1])?.let { "$namespace:$it" } }
        else -> null
    }?.takeIf { RECIPE_ID.matches(it) }

    private fun location(unit: SourceUnit, expression: Expression): String? {
        val e = unwrap(expression)
        constant(unit, e)?.let { return if (':' in it) it else "minecraft:$it" }
        if (e !is MethodCallExpr || !e.scope.map { names(unit, it, RESOURCE_LOCATION) }.orElse(false)) return null
        val values = e.arguments.map { constant(unit, it) ?: return null }
        return when {
            e.nameAsString == "fromNamespaceAndPath" && values.size == 2 -> "${values[0]}:${values[1]}"
            e.nameAsString == "parse" && values.size == 1 -> values[0].let { if (':' in it) it else "minecraft:$it" }
            e.nameAsString == "withDefaultNamespace" && values.size == 1 -> "minecraft:${values[0]}"
            else -> null
        }
    }

    /** Literal recipe ids of every recipe output call in the project (a RecipeOutput parameter, then a literal id). */
    private val outputCalls: Map<String, List<Pair<SourceUnit, MethodCallExpr>>> by lazy {
        val index = linkedMapOf<String, MutableList<Pair<SourceUnit, MethodCallExpr>>>()
        for (unit in units) for (call in unit.cu.findAll(MethodCallExpr::class.java)) {
            if (call.arguments.size !in 2..3) continue
            val callable = generateSequence<Node>(call) { it.parentNode.orElse(null) }.firstOrNull { it is CallableDeclaration<*> } as? CallableDeclaration<*>
            if (!recipeOutputSink(unit, call, callable)) continue
            recipeId(unit, call.arguments.drop(1))?.let { index.getOrPut(it) { mutableListOf() } += unit to call }
        }
        index
    }

    /** Accepted 1.21.1 advancements by the recipe ids they reward. */
    private val advancementsRewarding: Map<String, List<Path>> by lazy {
        val index = linkedMapOf<String, MutableList<Path>>()
        val data = module.resolve("src/generated/resources/data")
        val namespaces = if (data.isDirectory()) Files.list(data).use { it.toList() }.sorted() else emptyList()
        for (namespace in namespaces) {
            val root = namespace.resolve("advancement")
            if (!root.isDirectory()) continue
            Files.walk(root).use { files -> files.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList() }.forEach { file ->
                val rewards = runCatching { ((Json.parseToJsonElement(file.readText()) as? JsonObject)?.get("rewards") as? JsonObject)?.get("recipes") as? JsonArray }.getOrNull()
                rewards.orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.distinct().forEach { index.getOrPut(it) { mutableListOf() }.add(file) }
            }
        }
        index
    }

    /** Whether the data names the integration: its condition, or an id in one of its namespaces. */
    private fun mentions(element: JsonElement, modIds: Set<String>): Boolean = when (element) {
        is JsonObject -> isModLoaded(element, modIds) || element.values.any { mentions(it, modIds) }
        is JsonArray -> element.any { mentions(it, modIds) }
        is JsonPrimitive -> element.isString && modIds.any { element.content.removePrefix("#").startsWith("$it:") }
    }

    /** A top-level `neoforge:conditions` entry that is false whenever the integration is absent. */
    private fun conditioned(json: JsonObject, modIds: Set<String>) =
        (json["neoforge:conditions"] as? JsonArray)?.any { it is JsonObject && isModLoaded(it, modIds) } == true

    private fun isModLoaded(condition: JsonObject, modIds: Set<String>) =
        (condition["type"] as? JsonPrimitive)?.contentOrNull == "neoforge:mod_loaded" && (condition["modid"] as? JsonPrimitive)?.contentOrNull in modIds

    /** Carried outputs of the statements of kept units; one output path has one statement. */
    private fun carriedOutputs(integration: Set<Int>, errors: MutableList<String>): List<Neo2612CarriedOutputs.Output> {
        val kept = carries.values.filterNotNull().filter { it.unit !in integration }
            .sortedWith(compareBy<Carry>({ units[it.unit].display }, { units[it.unit].line(it.statement) }))
        val outputs = kept.flatMap { it.outputs }
        outputs.groupBy { it.path }.filterValues { it.size > 1 }.forEach { (path, list) ->
            errors += "Data generator statements ${list.joinToString { it.statement }} carry the same output $path"
        }
        return outputs.distinctBy { it.path }
    }

    // ---- Loading annotations and mixins ----------------------------------------------------------

    private val inertAnnotations = setOf("java.lang.Override", "java.lang.Deprecated", "java.lang.SuppressWarnings", "java.lang.FunctionalInterface",
        "java.lang.SafeVarargs", "net.minecraft.MethodsReturnNonnullByDefault", "net.minecraft.FieldsAreNonnullByDefault",
        "net.neoforged.api.distmarker.OnlyIn", "net.neoforged.bus.api.SubscribeEvent",
        "net.minecraft.gametest.framework.GameTest", "net.minecraft.gametest.framework.BeforeBatch", "net.minecraft.gametest.framework.AfterBatch",
        "net.minecraft.gametest.framework.GameTestGenerator")
    private val inertPrefixes = listOf("org.jetbrains.annotations.", "javax.annotation.", "org.jspecify.annotations.", "com.google.errorprone.annotations.",
        // Guava's annotations package is named at run time: the shadow jar relocates com.google.common string constants.
        "org.checkerframework.", listOf("com", "google", "common", "annotations", "").joinToString("."), "org.spongepowered.asm.mixin.", "com.llamalad7.mixinextras.")

    /** Annotations on the unit's types, methods, fields and constructors that a loader other than the dependency acts on. */
    private fun loadingAnnotations(unit: SourceUnit): List<Pair<AnnotationExpr, String>> {
        val owners = unit.cu.findAll(BodyDeclaration::class.java).filter { it is TypeDeclaration<*> || it is MethodDeclaration || it is FieldDeclaration || it is ConstructorDeclaration }
        return owners.flatMap { owner -> (owner as com.github.javaparser.ast.nodeTypes.NodeWithAnnotations<*>).annotations.map { owner to it } }.mapNotNull { (owner, annotation) ->
            val name = annotation.nameAsString
            when (resolveDotted(unit, name)) {
                is DependencyTarget -> null
                is ProjectTarget -> annotation to name
                null -> when {
                    externalNames(unit, name).any { it in inertAnnotations || inertPrefixes.any { prefix -> it.startsWith(prefix) } } -> null
                    // The platform registers the subscriber without the dependency; that entry is inert when nothing it runs does anything.
                    owner is TypeDeclaration<*> && externalNames(unit, name).any { it in subscriberAnnotations } && inertSubscriber(unit, owner) -> null
                    else -> annotation to name
                }
            }
        }
    }

    private val subscriberAnnotations = setOf("net.neoforged.fml.common.EventBusSubscriber", "net.neoforged.fml.common.Mod.EventBusSubscriber")

    /**
     * A subscriber the platform registers is inert without the mod when its static initialisation has no effect
     * (no static blocks, static fields only constant or absent initialisers) and every `@SubscribeEvent` body
     * is a single statement led by a guard or starts with an early exit taken without the mod.
     */
    private fun inertSubscriber(unit: SourceUnit, type: TypeDeclaration<*>): Boolean {
        if (type.members.any { it is InitializerDeclaration && it.isStatic }) return false
        val fields = type.members.filterIsInstance<FieldDeclaration>().filter { it.isStatic }
        if (fields.any { field -> field.variables.any { variable -> variable.initializer.map { it !is LiteralExpr }.orElse(false) } }) return false
        return type.methods.filter { method -> method.annotations.any { externalNames(unit, it.nameAsString).contains("net.neoforged.bus.api.SubscribeEvent") } }.all { method ->
            val statements = method.body.map { it.statements.toList() }.orElse(emptyList())
            val first = statements.firstOrNull() as? IfStmt
            statements.isEmpty() ||
                (statements.size == 1 && first != null && !first.elseStmt.isPresent && leadingGuard(unit, first.condition)) ||
                (first != null && !first.elseStmt.isPresent && trueWhenAbsent(unit, first.condition) && abrupt(first.thenStmt))
        }
    }

    private fun mixinAnnotation(unit: SourceUnit) = unit.cu.types.firstOrNull()?.annotations?.firstOrNull { annotation ->
        externalNames(unit, annotation.nameAsString).contains("org.spongepowered.asm.mixin.Mixin")
    }

    private fun isMixin(unit: SourceUnit) = unit.cu.types.any { type -> type.annotations.any { externalNames(unit, it.nameAsString).contains("org.spongepowered.asm.mixin.Mixin") } }

    private fun mixinTargets(unit: SourceUnit): List<Target?> {
        val annotation = mixinAnnotation(unit) ?: return emptyList()
        val values = when (annotation) {
            is SingleMemberAnnotationExpr -> listOf("value" to annotation.memberValue)
            is NormalAnnotationExpr -> annotation.pairs.map { it.nameAsString to it.value }
            else -> emptyList()
        }
        return values.filter { it.first in setOf("value", "targets") }.flatMap { (_, value) ->
            val elements = if (value is ArrayInitializerExpr) value.values.toList() else listOf(value)
            elements.map { element ->
                when (element) {
                    is ClassExpr -> resolveDotted(unit, element.type.asString().substringBefore('<'))
                    is StringLiteralExpr -> classify(element.asString().replace('/', '.').replace('$', '.'))
                    else -> null
                }
            }
        }
    }

    // ---- Resources -----------------------------------------------------------------------------

    private enum class ResourceKind { SERVICE, MIXIN, OTHER }
    private class ResourceReference(val file: Path, val display: String, val kind: ResourceKind, val name: String, val unit: Int?,
        val dependency: Int?, val service: String = "", val serviceOwner: Int? = null)

    private fun resourceFiles(): List<Path> {
        val src = module.resolve("src")
        if (!src.isDirectory()) return emptyList()
        return src.listDirectoryEntries().flatMap { set -> listOf("resources", "templates").map { set.resolve(it) } }.filter { it.isDirectory() }.flatMap { root ->
            Files.walk(root).use { paths -> paths.filter { it.isRegularFile() && Files.size(it) < 4_000_000 }.toList() }
        }.filter { file -> file.extension in setOf("json", "json5", "toml", "txt", "cfg", "properties", "mcmeta", "yml", "yaml", "xml", "") || file.parent.endsWith("META-INF/services") }.sorted()
    }

    private fun resourceReferences(): List<ResourceReference> {
        val references = mutableListOf<ResourceReference>()
        val identifier = Regex("""[A-Za-z_$][\w$]*(?:[./][A-Za-z_$][\w$]*)+""")
        for (file in resourceFiles()) {
            val text = runCatching { file.readText() }.getOrNull() ?: continue
            val display = module.relativize(file).toString().replace('\\', '/')
            val service = file.parent.endsWith("META-INF/services")
            val mixinNames = if (file.extension == "json") mixinEntries(text) else emptyMap()
            val claimed = HashSet<String>()
            mixinNames.forEach { (entry, fqn) ->
                val target = classify(fqn)
                claimed += entry
                if (target is ProjectTarget && projectTypes[fqn] == target.unit) references += ResourceReference(file, display, ResourceKind.MIXIN, entry, target.unit, null)
            }
            for (match in identifier.findAll(text)) {
                val name = match.value.replace('/', '.').replace('$', '.')
                if (match.value in claimed) continue
                val unit = projectTypes[name] ?: continue
                if (service) {
                    val iface = file.name
                    val owner = classify(iface)
                    references += ResourceReference(file, display, ResourceKind.SERVICE, match.value, unit, (owner as? DependencyTarget)?.dependency,
                        iface, (owner as? ProjectTarget)?.unit)
                } else references += ResourceReference(file, display, ResourceKind.OTHER, match.value, unit, null)
            }
        }
        return references
    }

    /** Entries of a mixin configuration (an object with a `package` and mixin arrays), mapped to class names. */
    private fun mixinEntries(text: String): Map<String, String> {
        val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return emptyMap()
        val pkg = (root["package"] as? JsonPrimitive)?.contentOrNull ?: return emptyMap()
        val arrays = listOf("mixins", "client", "server").mapNotNull { root[it] as? JsonArray }
        if (arrays.isEmpty()) return emptyMap()
        return arrays.flatten().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.associateWith { "$pkg.$it".replace('$', '.') }
    }

    private fun resourceRemovals(references: List<ResourceReference>): Map<Path, String> {
        val output = linkedMapOf<Path, String>()
        for ((file, list) in references.groupBy { it.file }) {
            var text = file.readText()
            for (reference in list) {
                text = when (reference.kind) {
                    ResourceKind.SERVICE -> text.lineSequence().filterNot { it.substringBefore('#').trim() == reference.name }.joinToString("\n")
                    ResourceKind.MIXIN -> removeJsonString(text, reference.name)
                    ResourceKind.OTHER -> text
                }
            }
            output[file] = text
        }
        return output
    }

    /** Remove one string element (and its separating comma) from a JSON array, keeping the layout. */
    private fun removeJsonString(text: String, value: String): String {
        val token = Regex("\"" + Regex.escape(value) + "\"")
        val match = token.findAll(text).toList().singleOrNull() ?: throw IllegalArgumentException("Mixin entry $value is not unique")
        var start = match.range.first
        var end = match.range.last + 1
        val after = Regex("""^\s*,""").find(text.substring(end))
        if (after != null) end += after.value.length
        else {
            val before = Regex(""",\s*$""").find(text.substring(0, start))
            if (before != null) start = before.range.first
        }
        // Drop the whole line when the entry was alone on it.
        val lineStart = text.lastIndexOf('\n', start - 1) + 1
        val lineEnd = text.indexOf('\n', end).let { if (it < 0) text.length else it }
        return if (text.substring(lineStart, start).isBlank() && text.substring(end, lineEnd).isBlank() && lineEnd < text.length) text.removeRange(lineStart, lineEnd + 1)
        else text.removeRange(start, end)
    }

    // ---- Edits ---------------------------------------------------------------------------------

    private class Edit(val range: IntRange, val replacement: String, val description: String, val line: Int, var dependency: Int? = null)

    private fun removal(unit: SourceUnit, node: Node, description: String): Edit {
        var range = unit.range(node)
        val parent = node.parentNode.orElse(null)
        if (node is Statement && parent is IfStmt && parent.elseStmt.orElse(null) === node) {
            // `else if (guard) ...`: drop the else part of the enclosing statement.
            return Edit(unit.range(parent.thenStmt).last + 1 until range.last + 1, "", description, unit.line(node))
        }
        if (node is Statement && parent !is BlockStmt && parent !is com.github.javaparser.ast.stmt.SwitchEntry) return Edit(range, "{}", description, unit.line(node))
        val text = unit.text
        val lineStart = text.lastIndexOf('\n', range.first - 1) + 1
        val lineEnd = text.indexOf('\n', range.last + 1).let { if (it < 0) text.length else it }
        if (text.substring(lineStart, range.first).isBlank() && text.substring(range.last + 1, lineEnd).isBlank()) {
            range = lineStart until minOf(text.length, lineEnd + 1)
        }
        return Edit(range, "", description, unit.line(node))
    }

    /** The edits not contained in another edit; overlapping edits that do not nest are a defect. */
    private fun outermost(edits: List<Edit>): List<Edit> {
        val sorted = edits.sortedWith(compareBy<Edit> { it.range.first }.thenByDescending { it.range.last })
        val kept = mutableListOf<Edit>()
        for (edit in sorted) {
            val last = kept.lastOrNull()
            if (last != null && edit.range.first <= last.range.last) {
                require(edit.range.last <= last.range.last) { "Overlapping exclusion edits at ${edit.line}" }
                continue
            }
            kept += edit
        }
        return kept
    }

    private fun apply(text: String, edits: List<Edit>): String {
        var result = text
        for (edit in outermost(edits).asReversed()) result = result.replaceRange(edit.range, edit.replacement)
        return result
    }

    companion object {
        private const val RECIPE_PROVIDER = "net.minecraft.data.recipes.RecipeProvider"
        private const val RECIPE_OUTPUT = "net.minecraft.data.recipes.RecipeOutput"
        private const val RESOURCE_LOCATION = "net.minecraft.resources.ResourceLocation"
        private val RECIPE_ID = Regex("""[a-z0-9_.-]+:[a-z0-9_./-]+""")

        /** Canonical class names in a JAR (nested names with dots; anonymous and local classes skipped). */
        fun classNames(jar: Path): Set<String> = runCatching {
            ZipFile(jar.toFile()).use { zip ->
                zip.entries().asSequence().map { it.name }.filter { it.endsWith(".class") && !it.startsWith("META-INF/") && '/' in it }
                    .map { it.removeSuffix(".class") }.filterNot { it.endsWith("module-info") || it.endsWith("package-info") }
                    .filterNot { name -> name.substringAfterLast('/').split('$').drop(1).any { it.isEmpty() || it[0].isDigit() } }
                    .map { it.replace('/', '.').replace('$', '.') }.toSet()
            }
        }.getOrDefault(emptySet())

        /** Mod ids a JAR declares in its NeoForge/Forge mods.toml. */
        fun modIds(jar: Path): Set<String> = runCatching {
            ZipFile(jar.toFile()).use { zip ->
                listOf("META-INF/neoforge.mods.toml", "META-INF/mods.toml").mapNotNull { zip.getEntry(it) }.flatMap { entry ->
                    val text = zip.getInputStream(entry).bufferedReader().readText()
                    tomlTables(text).filter { it.first == "[[mods]]" }.mapNotNull { Regex("""(?m)^\s*modId\s*=\s*["']([^"']+)["']""").find(it.second)?.groupValues?.get(1) }
                }.toSet()
            }
        }.getOrDefault(emptySet())

        /** `(header, body)` for each TOML table; the preamble has an empty header. */
        fun tomlTables(text: String): List<Pair<String, String>> {
            val tables = mutableListOf<Pair<String, String>>()
            var header = ""
            val body = StringBuilder()
            for (line in text.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("[")) {
                    tables += header to body.toString(); body.clear()
                    header = trimmed.substringBefore('#').trim().replace(Regex("""\s+"""), "")
                } else body.appendLine(line)
            }
            tables += header to body.toString()
            return tables
        }

        fun sha256(file: Path): String = MessageDigest.getInstance("SHA-256").let { digest ->
            Files.newInputStream(file).use { input -> val buffer = ByteArray(65536); while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
            digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** The superclass and interfaces a class file names (JVMS 4.1, 4.4), as canonical names. */
        internal fun supertypes(bytes: ByteArray): List<String> {
            val input = java.io.DataInputStream(bytes.inputStream())
            require(input.readInt() == 0xCAFEBABE.toInt()) { "Not a class file" }
            input.readUnsignedShort(); input.readUnsignedShort()
            val count = input.readUnsignedShort()
            val utf8 = arrayOfNulls<String>(count)
            val classes = IntArray(count)
            var index = 1
            while (index < count) {
                when (val tag = input.readUnsignedByte()) {
                    1 -> utf8[index] = input.readUTF()
                    7 -> classes[index] = input.readUnsignedShort()
                    8, 16, 19, 20 -> input.readUnsignedShort()
                    3, 4, 9, 10, 11, 12, 17, 18 -> input.readInt()
                    5, 6 -> { input.readLong(); index++ }
                    15 -> { input.readUnsignedByte(); input.readUnsignedShort() }
                    else -> throw IllegalArgumentException("Unknown constant pool tag $tag")
                }
                index++
            }
            input.readUnsignedShort() // access flags
            input.readUnsignedShort() // this_class
            val superclass = input.readUnsignedShort()
            val interfaces = List(input.readUnsignedShort()) { input.readUnsignedShort() }
            return (listOf(superclass).filter { it != 0 } + interfaces).map { requireNotNull(utf8[classes[it]]).replace('/', '.').replace('$', '.') }
        }

        internal data class ClassSurface(
            val isInterface: Boolean,
            val fields: List<Pair<String, String>>,
            val methods: List<Pair<String, String>>
        )

        /** Field and method names + JVM descriptors read directly from a classfile (JVMS 4.1/4.5/4.6). */
        internal fun classSurface(bytes: ByteArray): ClassSurface {
            val input = java.io.DataInputStream(bytes.inputStream())
            require(input.readInt() == 0xCAFEBABE.toInt()) { "Not a class file" }
            input.readUnsignedShort(); input.readUnsignedShort()
            val count = input.readUnsignedShort()
            val utf8 = arrayOfNulls<String>(count)
            var index = 1
            while (index < count) {
                when (val tag = input.readUnsignedByte()) {
                    1 -> utf8[index] = input.readUTF()
                    7, 8, 16, 19, 20 -> input.readUnsignedShort()
                    3, 4, 9, 10, 11, 12, 17, 18 -> input.readInt()
                    5, 6 -> { input.readLong(); index++ }
                    15 -> { input.readUnsignedByte(); input.readUnsignedShort() }
                    else -> throw IllegalArgumentException("Unknown constant pool tag $tag")
                }
                index++
            }
            val accessFlags = input.readUnsignedShort()
            input.readUnsignedShort() // this_class
            input.readUnsignedShort() // super_class
            val interfacesCount = input.readUnsignedShort()
            repeat(interfacesCount) { input.readUnsignedShort() }
            fun readMembers(): List<Pair<String, String>> {
                val memberCount = input.readUnsignedShort()
                return List(memberCount) {
                    input.readUnsignedShort() // access_flags
                    val nameIndex = input.readUnsignedShort()
                    val descIndex = input.readUnsignedShort()
                    val attrCount = input.readUnsignedShort()
                    repeat(attrCount) {
                        input.readUnsignedShort() // attribute_name_index
                        val len = input.readInt()
                        val toSkip = Integer.toUnsignedLong(len)
                        var skipped = 0L
                        while (skipped < toSkip) {
                            val step = input.skip(toSkip - skipped)
                            if (step > 0) skipped += step
                            else if (input.read() < 0) throw java.io.EOFException("Unexpected EOF skipping classfile attribute")
                            else skipped += 1
                        }
                    }
                    requireNotNull(utf8[nameIndex]) to requireNotNull(utf8[descIndex])
                }
            }
            val fields = readMembers()
            val methods = readMembers()
            return ClassSurface((accessFlags and 0x0200) != 0, fields, methods)
        }
    }
}

package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.io.path.*

@Serializable
private data class GameTestEvidence(val version: String, val source: String, val sha256: String, val members: List<String>)
@Serializable
private data class TestFrameworkContracts(val holder: String, val emptyTemplate: String, val targetGameTest: String, val carriedAttributes: List<String>)
@Serializable
private data class GameTestContracts(val testAnnotation: String, val holderAnnotation: String, val prefixAnnotation: String,
    val helper: String, val assertException: String, val registerEvent: String, val frameworkPackages: List<String>,
    val testFramework: TestFrameworkContracts, val removedTypes: Map<String, String>, val evidence: List<GameTestEvidence>)

/** Structure templates the ported tests load, shared with the resource pass (which owns binary resource writes). */
class Neo2612GameTestStructures {
    data class Requirement(val javaRoot: Path, val structure: String, val test: String)
    val required = mutableListOf<Requirement>()
}

/**
 * 1.21.1 discovered `@GameTest` methods of `@GameTestHolder` classes reflectively and named them in
 * GameTestRegistry#turnMethodIntoTestFunction. 26.1.2 runs registry-bound FunctionGameTestInstance values, which
 * NeoForge registers through RegisterGameTestsEvent (instances) and RegisterEvent for Registries.TEST_FUNCTION.
 * Every test is bound up front from source: its 1.21.1 name, template, batch, timing and required flags become one
 * explicit registration in a generated per-mod registrar. Shapes whose 1.21.1 tests were computed at runtime
 * (generators, reflective test-function factories, event-registered methods, batch callbacks) are refused.
 */
class Neo2612GameTests(private val project: Path, units: List<Pair<CompilationUnit, Path>>, private val types: TypeSolver,
    mixins: Neo2612GeneratedMixins,
    private val structures: Neo2612GameTestStructures? = null, private val typeRenames: Map<String, String> = emptyMap()) {
    private val data = Json.decodeFromString<GameTestContracts>(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/gametest-contracts.json"))
        .bufferedReader().use { it.readText() })
    private data class BoundTest(val id: String, val structure: String, val environment: String, val call: String, val source: String,
        val maxTicks: Int, val setupTicks: Int, val required: Boolean, val rotation: String, val manualOnly: Boolean, val skyAccess: Boolean)
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val creations = IdentityHashMap<CompilationUnit, MutableList<ObjectCreationExpr>>()
    private val blockLookups = IdentityHashMap<CompilationUnit, MutableList<MethodCallExpr>>()
    private val tests = linkedMapOf<Path, MutableList<BoundTest>>()
    private val environments = linkedMapOf<Path, LinkedHashMap<String, String>>()
    private val shims = linkedSetOf<Path>()
    private val untypedBlockLookups = linkedSetOf<Path>()
    private val modIds = linkedMapOf<Path, String>()
    private val reflective = Neo2612ReflectiveGameTests(project, units, mixins)
    private val selectionMixins = IdentityHashMap<CompilationUnit, String>()
    private val frameworkScopes = IdentityHashMap<Node, Boolean>()
    private val frameworkStaticOwners = mutableMapOf<String, Boolean>()

    init {
        val errors = mutableListOf<String>()
        val removedSimple = data.removedTypes.keys.associateBy { it.substringAfterLast('.') }
        val annotationNames = setOf(data.testAnnotation, data.holderAnnotation, data.prefixAnnotation) + data.removedTypes.keys
        // Only units naming the framework, or a source subtype of one of its types, can bind framework members.
        val frameworkSubtypes = mutableSetOf<String>()
        var grown = true
        while (grown) {
            grown = false
            for ((unit, _) in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (type.nameAsString in frameworkSubtypes) continue
                if ((type.extendedTypes + type.implementedTypes).any { it.nameAsString in frameworkSubtypes || it.nameAsString.contains("GameTest") ||
                        it.toString().contains(".gametest.") }) { frameworkSubtypes += type.nameAsString; grown = true }
            }
        }
        val names = frameworkSubtypes.map { Regex("\\b${Regex.escape(it)}\\b") }
        for ((unit, root) in units) {
            if (reflective.replacement(unit) != null) continue
            val selection = gameTestServerSelection(unit)
            if (selection != null) {
                selectionMixins[unit] = selection
                continue
            }
            val text = unit.toString()
            if (!text.contains("gametest", ignoreCase = true) && names.none { it.containsMatchIn(text) }) continue
            fun fail(node: Node, message: String) { errors += "$message: ${describe(node)}" }
            val handledAnnotations = java.util.Collections.newSetFromMap(IdentityHashMap<AnnotationExpr, Boolean>())
            var hasBoundTests = false
            // Holders and their tests.
            for (type in unit.findAll(TypeDeclaration::class.java)) {
                val holder = type.annotations.firstOrNull { annotation(it) == data.holderAnnotation } ?: continue
                handledAnnotations += holder
                val namespace = try { annotationValue(holder, "value")?.let { constant(it) as String } ?: "minecraft" }
                    catch (failure: Exception) { fail(holder, "GameTest holder namespace is not a source constant (${failure.message})"); continue }
                val classPrefix = type.annotations.firstOrNull { annotation(it) == data.prefixAnnotation }
                classPrefix?.let { handledAnnotations += it }
                if (!publiclyReachable(type)) { fail(type, "GameTest holder is not public from the reflective 1.21.1 registry"); continue }
                for (method in type.methods) {
                    val test = method.annotations.firstOrNull { annotation(it) == data.testAnnotation }
                    val methodPrefix = method.annotations.firstOrNull { annotation(it) == data.prefixAnnotation }
                    methodPrefix?.let { handledAnnotations += it }
                    if (test == null) continue
                    handledAnnotations += test
                    try {
                        val bound = bind(unit, root, type, method, test, namespace, methodPrefix ?: classPrefix)
                        tests.getOrPut(root) { mutableListOf() } += bound
                        hasBoundTests = true
                    } catch (failure: Exception) { fail(method, "Cannot bind 1.21.1 GameTest ${failure.message}") }
                }
                actions.getOrPut(unit) { mutableListOf() } += { handledAnnotations.forEach { it.remove() } }
            }
            // Every remaining framework annotation or removed type has no proven target binding.
            for (annotation in unit.findAll(AnnotationExpr::class.java)) {
                if (annotation in handledAnnotations || reflective.handles(annotation)) continue
                if (annotation.nameAsString.substringAfterLast('.') !in annotationNames.map { it.substringAfterLast('.') }) continue
                val name = annotation(annotation)
                when (name) {
                    data.testAnnotation -> when (val outcome = bindTestFramework(unit, annotation)) {
                        null -> fail(annotation, "@GameTest outside a @GameTestHolder was registered or read reflectively at 1.21.1 runtime")
                        "" -> hasBoundTests = true
                        else -> fail(annotation, "Cannot bind NeoForge testframework GameTest: $outcome")
                    }
                    data.prefixAnnotation -> fail(annotation, "@PrefixGameTestTemplate outside a @GameTestHolder has no static test binding")
                    in data.removedTypes -> fail(annotation, "${name!!.substringAfterLast('.')} has no 26.1.2 binding: ${data.removedTypes.getValue(name)}")
                }
            }
            for (reference in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (reference.nameAsString !in removedSimple || reference.findAncestor(AnnotationExpr::class.java).isPresent || reflective.handles(reference)) continue
                val resolved = runCatching { reference.resolve() }.getOrNull()
                val fqn = if (resolved?.isReferenceType == true) resolved.asReferenceType().qualifiedName else null
                if (fqn in data.removedTypes) fail(reference, "${reference.nameAsString} has no 26.1.2 binding: ${data.removedTypes.getValue(fqn!!)}")
            }
            for (imported in unit.imports) {
                if (reflective.handles(imported)) continue
                val name = imported.nameAsString
                if (imported.isAsterisk) continue
                val owner = if (imported.isStatic) name.substringBeforeLast('.') else name
                if (owner in data.removedTypes) fail(imported, "Import of a removed GameTest type")
                if (!imported.isStatic && name in setOf(data.testAnnotation, data.holderAnnotation, data.prefixAnnotation))
                    actions.getOrPut(unit) { mutableListOf() } += { imported.remove() }
            }
            // 1.21.1 RegisterGameTestsEvent#register(Class|Method) collected methods reflectively at runtime.
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "register" }) {
                if (reflective.handles(call)) continue
                val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                if (owner == data.registerEvent) fail(call, "RegisterGameTestsEvent#register collected test methods reflectively; 26.1.2 needs registry-bound test instances")
            }
            // Members of the framework must exist in 26.1.2, or have an explicit transport below.
            for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
                if (reflective.handles(creation)) continue
                if (creation.type.nameAsString != data.assertException.substringAfterLast('.')) {
                    checkTargetMember(creation)?.let { fail(creation, it) }
                    continue
                }
                val constructor = runCatching { creation.resolve() }.getOrNull()
                if (constructor == null) { fail(creation, "Cannot resolve GameTest exception constructor"); continue }
                if (constructor.declaringType().qualifiedName != data.assertException) continue
                val parameters = (0 until constructor.numberOfParams).map { constructor.getParam(it).type.describe() }
                if (parameters != listOf("java.lang.String")) { checkTargetMember(creation)?.let { fail(creation, it) }; continue }
                if (creation.anonymousClassBody.isPresent) { fail(creation, "Anonymous GameTestAssertException subclass needs an explicit message contract"); continue }
                creations.getOrPut(unit) { mutableListOf() } += creation
                shims.add(root)
                modIds[root] = modId(root)
                val target = "${generatedPackage(root)}.LegacyGameTestAssertException"
                actions.getOrPut(unit) { mutableListOf() } += { creation.setType(StaticJavaParser.parseClassOrInterfaceType(target)) }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (reflective.handles(call)) continue
                if (!bindUntypedBlockLookup(unit, root, call)) checkTargetMember(call)?.let { fail(call, it) }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (!reflective.handles(reference)) checkTargetMember(reference)?.let { fail(reference, it) }
            }
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                for (parent in type.extendedTypes) {
                    if (parent.nameAsString != data.assertException.substringAfterLast('.')) continue
                    val resolved = runCatching { parent.resolve().asReferenceType().qualifiedName }.getOrNull()
                    if (resolved == data.assertException) fail(type, "GameTestAssertException subclass constructors need an explicit 26.1.2 message contract")
                }
            }
            if (hasBoundTests) migrateVersionRelativeFixtures(unit)
        }
        // Test identities are registry keys in 26.1.2: duplicates were tolerated by the 1.21.1 list registry only.
        val all = tests.values.flatten()
        all.groupBy { it.id }.filterValues { it.size > 1 }.forEach { (id, duplicates) ->
            errors += "GameTest identity $id is declared by ${duplicates.joinToString { it.source }}; 26.1.2 test instances need unique registry keys"
        }
        require(errors.isEmpty()) { errors.joinToString("; ") }
        for ((root, bound) in tests) for (test in bound) structures?.required?.add(Neo2612GameTestStructures.Requirement(root, test.structure, test.id))
    }

    /**
     * Migrates GameTest fixtures that pin 1.21.1's DataVersion (3955) to 26.1.2 (4790) when checked
     * alongside `SharedConstants.getCurrentVersion().getDataVersion()`, and moves `"1.21.2", 4080`
     * future-version test fixtures to `"26.1.3", 4900`.
     */
    private fun migrateVersionRelativeFixtures(unit: CompilationUnit) {
        fun unwrap(expression: Expression): Expression {
            var current = expression
            while (current is EnclosedExpr) current = current.inner
            return current
        }
        fun hasCurrentDataVersionCall(node: Node): Boolean = node.findAll(MethodCallExpr::class.java).any { call ->
            call.nameAsString in setOf("getDataVersion", "dataVersion") &&
                (call.scope.orElse(null)?.let { unwrap(it) } as? MethodCallExpr)?.nameAsString == "getCurrentVersion"
        }
        val unitActions = actions.getOrPut(unit) { mutableListOf() }
        for (expr in unit.findAll(BinaryExpr::class.java)) {
            if (expr.operator !in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS)) continue
            val literals = listOf(unwrap(expr.left), unwrap(expr.right))
                .filterIsInstance<IntegerLiteralExpr>()
                .filter { runCatching { it.asNumber().toLong() }.getOrNull() == 3955L }
            if (literals.isEmpty()) continue
            val contextNode: Node = expr.findAncestor(Statement::class.java).orElse(null)
                ?: expr.findAncestor(MethodDeclaration::class.java).orElse(null)
                ?: continue
            if (!hasCurrentDataVersionCall(contextNode)) continue
            for (literal in literals) {
                unitActions += { literal.setValue("4790") }
            }
        }
        val invocations = unit.findAll(MethodCallExpr::class.java).map { it.arguments } +
            unit.findAll(ObjectCreationExpr::class.java).map { it.arguments }
        for (args in invocations) {
            for (i in 0 until args.size - 1) {
                val versionArg = unwrap(args[i]) as? StringLiteralExpr ?: continue
                val dataVersionArg = unwrap(args[i + 1]) as? IntegerLiteralExpr ?: continue
                if (versionArg.asString() == "1.21.2" && runCatching { dataVersionArg.asNumber().toLong() }.getOrNull() == 4080L) {
                    unitActions += {
                        versionArg.setValue("26.1.3")
                        dataVersionArg.setValue("4900")
                    }
                }
            }
        }
    }

    private fun describe(node: Node): String {
        val type = (node as? TypeDeclaration<*>) ?: node.findAncestor(TypeDeclaration::class.java).orElse(null)
        val line = node.range.map { it.begin.line }.orElse(0)
        return "${type?.fullyQualifiedName?.orElse(type.nameAsString) ?: "<unit>"}:$line ${node.toString().lineSequence().first().take(160)}"
    }

    private fun annotation(annotation: AnnotationExpr): String? {
        val simple = annotation.nameAsString.substringAfterLast('.')
        val known = (setOf(data.testAnnotation, data.holderAnnotation, data.prefixAnnotation) + data.removedTypes.keys).map { it.substringAfterLast('.') }
        if (simple !in known) return null
        return runCatching { annotation.resolve().qualifiedName }.getOrElse {
            throw IllegalArgumentException("Cannot resolve GameTest annotation ${annotation.nameAsString}: ${it.message}")
        }
    }

    /**
     * 1.21.1 NeoForge testframework tests: a `@TestHolder` method whose vanilla `@GameTest` the framework itself read
     * (AbstractTest#configureGameTest). 26.1.2's testframework reads its own `net.neoforged.testframework.gametest.GameTest`
     * through the same method, so the annotation moves there with values that keep the 1.21.1 test data. Returns null
     * when the method is not a testframework test, "" when bound, otherwise the reason it cannot be bound.
     */
    private fun bindTestFramework(unit: CompilationUnit, annotation: AnnotationExpr): String? {
        val method = annotation.parentNode.orElse(null) as? MethodDeclaration ?: return null
        fun named(candidate: AnnotationExpr, fqn: String) = candidate.nameAsString.substringAfterLast('.') == fqn.substringAfterLast('.') &&
            runCatching { candidate.resolve().qualifiedName }.getOrNull() == fqn
        if (method.annotations.none { named(it, data.testFramework.holder) }) return null
        if (annotation is SingleMemberAnnotationExpr) return "@GameTest has no value() attribute"
        val pairs = (annotation as? NormalAnnotationExpr)?.pairs?.associate { it.nameAsString to it.value }.orEmpty()
        val unknown = pairs.keys - data.testFramework.carriedAttributes.toSet() - setOf("templateNamespace", "manualOnly")
        if (unknown.isNotEmpty()) return "unknown attributes $unknown"
        return try {
            val namespace = pairs["templateNamespace"]?.let { constant(it) as String } ?: ""
            val template = pairs["template"]?.let { constant(it) as String } ?: ""
            val emptyTemplate = method.annotations.any { named(it, data.testFramework.emptyTemplate) }
            val values = linkedMapOf<String, String>()
            for ((name, value) in pairs) if (name in data.testFramework.carriedAttributes && name != "template" && name != "setupTicks") values[name] = value.toString()
            when {
                namespace.isNotBlank() -> {
                    // 1.21.1: ResourceLocation.fromNamespaceAndPath(templateNamespace, template); 26.1.2 reads template as written.
                    require(Regex("[a-z0-9_.-]+").matches(namespace) && Regex("[a-z0-9_./-]+").matches(template)) { "template $namespace:$template is not an identifier" }
                    values["template"] = "\"$namespace:$template\""
                }
                template.isNotBlank() && emptyTemplate ->
                    throw IllegalArgumentException("1.21.1 ignored template \"$template\" beside @EmptyTemplate without a templateNamespace; 26.1.2 would load it")
                template.isNotBlank() -> values["template"] = pairs.getValue("template").toString()
            }
            pairs["setupTicks"]?.let { value ->
                val ticks = constant(value) as Long
                require(ticks in 0..Int.MAX_VALUE) { "setupTicks $ticks does not fit the 26.1.2 int attribute" }
                values["setupTicks"] = ticks.toString()
            }
            pairs["manualOnly"]?.let { value ->
                // The 1.21.1 framework never read manualOnly; 26.1.2 honors it.
                require(constant(value) == false) { "1.21.1 testframework ignored manualOnly = true; 26.1.2 would make the test manual-only" }
            }
            val text = "@${data.testFramework.targetGameTest}" + if (values.isEmpty()) "" else values.entries.joinToString(", ", "(", ")") { "${it.key} = ${it.value}" }
            val replacement = StaticJavaParser.parseAnnotation(text)
            actions.getOrPut(unit) { mutableListOf() } += { annotation.replace(replacement) }
            ""
        } catch (failure: Exception) { failure.message ?: failure.javaClass.simpleName }
    }

    private fun annotationValue(annotation: AnnotationExpr, name: String): Expression? = when (annotation) {
        is MarkerAnnotationExpr -> null
        is SingleMemberAnnotationExpr -> if (name == "value") annotation.memberValue else throw IllegalArgumentException("Unexpected single-member annotation ${annotation.nameAsString}")
        is NormalAnnotationExpr -> annotation.pairs.firstOrNull { it.nameAsString == name }?.value
        else -> throw IllegalArgumentException("Unsupported annotation form ${annotation.nameAsString}")
    }

    /** Compile-time constant folding over source declarations only; library constants are not readable here. */
    private fun constant(expression: Expression, seen: MutableSet<Node> = mutableSetOf()): Any = when (expression) {
        is StringLiteralExpr -> expression.asString()
        is TextBlockLiteralExpr -> expression.asString()
        is IntegerLiteralExpr -> expression.asNumber().toLong()
        is LongLiteralExpr -> expression.asNumber().toLong()
        is BooleanLiteralExpr -> expression.value
        is EnclosedExpr -> constant(expression.inner, seen)
        is UnaryExpr -> {
            val value = constant(expression.expression, seen)
            when (expression.operator) {
                UnaryExpr.Operator.MINUS -> -(value as Long)
                UnaryExpr.Operator.PLUS -> value as Long
                UnaryExpr.Operator.LOGICAL_COMPLEMENT -> !(value as Boolean)
                else -> throw IllegalArgumentException("Unsupported constant operator in $expression")
            }
        }
        is BinaryExpr -> {
            val left = constant(expression.left, seen); val right = constant(expression.right, seen)
            when (expression.operator) {
                BinaryExpr.Operator.PLUS -> if (left is String || right is String) "$left$right" else (left as Long) + (right as Long)
                BinaryExpr.Operator.MULTIPLY -> Math.multiplyExact(Math.toIntExact(left as Long), Math.toIntExact(right as Long)).toLong()
                else -> throw IllegalArgumentException("Unsupported constant operator in $expression")
            }
        }
        is NameExpr, is FieldAccessExpr -> {
            val resolved = when (expression) { is NameExpr -> expression.resolve(); else -> (expression as FieldAccessExpr).resolve() }
            require(resolved.isField) { "$expression is not a constant field" }
            val declarator = when (val ast = runCatching { resolved.toAst().orElse(null) }.getOrNull()) {
                is VariableDeclarator -> ast
                is FieldDeclaration -> ast.variables.firstOrNull { it.nameAsString == resolved.name }
                else -> null
            } ?: throw IllegalArgumentException("$expression is not declared in project source")
            val field = declarator.parentNode.orElse(null) as? FieldDeclaration ?: throw IllegalArgumentException("$expression has no field declaration")
            val inInterface = (field.parentNode.orElse(null) as? ClassOrInterfaceDeclaration)?.isInterface == true
            require((field.isStatic && field.isFinal) || inInterface) { "$expression is not a static final constant" }
            require(seen.add(declarator)) { "Cyclic constant $expression" }
            try {
                constant(declarator.initializer.orElseThrow { IllegalArgumentException("$expression has no initializer") }, seen)
            } finally {
                seen.remove(declarator)
            }
        }
        else -> throw IllegalArgumentException("Unsupported constant expression $expression")
    }

    private fun publiclyReachable(type: TypeDeclaration<*>): Boolean {
        var current: Node? = type
        while (current != null) {
            if (current is TypeDeclaration<*>) {
                if (!current.isPublic && !(current.parentNode.orElse(null) is TypeDeclaration<*> &&
                        (current.parentNode.get() as? ClassOrInterfaceDeclaration)?.isInterface == true)) return false
                if (current.isNestedType && current is ClassOrInterfaceDeclaration && !current.isStatic && !current.isInterface) return false
                if (current is ClassOrInterfaceDeclaration && current.isLocalClassDeclaration) return false
            }
            current = current.parentNode.orElse(null)
        }
        return true
    }

    private fun bind(unit: CompilationUnit, root: Path, type: TypeDeclaration<*>, method: MethodDeclaration, test: AnnotationExpr,
                     holderNamespace: String, prefixAnnotation: AnnotationExpr?): BoundTest {
        val owner = type.fullyQualifiedName.orElseThrow { IllegalArgumentException("${method.nameAsString} has no canonical owner") }
        val source = "$owner#${method.nameAsString}"
        val known = setOf("timeoutTicks", "batch", "skyAccess", "rotationSteps", "required", "manualOnly", "templateNamespace",
            "template", "setupTicks", "attempts", "requiredSuccesses")
        (test as? NormalAnnotationExpr)?.pairs?.forEach { require(it.nameAsString in known) { "$source: unknown @GameTest attribute ${it.nameAsString}" } }
        require(test !is SingleMemberAnnotationExpr) { "$source: @GameTest has no value() attribute" }
        fun string(name: String, default: String) = annotationValue(test, name)?.let { constant(it) as String } ?: default
        fun long(name: String, default: Long) = annotationValue(test, name)?.let { constant(it) as Long } ?: default
        fun bool(name: String, default: Boolean) = annotationValue(test, name)?.let { constant(it) as Boolean } ?: default
        require(method.parameters.size == 1 && !method.parameters[0].isVarArgs &&
            method.parameters[0].type.resolve().describe() == data.helper) { "$source must take exactly one ${data.helper}" }
        require(method.typeParameters.isEmpty()) { "$source declares type parameters" }
        require(method.isPublic) { "$source is not public; the 1.21.1 reflective invoker could not call it" }
        // Template naming and namespace: GameTestRegistry#turnMethodIntoTestFunction and GameTestHooks (1.21.1).
        val ascii = Regex("[\\x20-\\x7e]+")
        require(ascii.matches(type.nameAsString) && ascii.matches(method.nameAsString)) { "$source: lowercase naming is locale-sensitive for non-ASCII names" }
        val prefix = prefixAnnotation?.let { annotationValue(it, "value")?.let { value -> constant(value) as Boolean } ?: true } ?: true
        val classPart = type.nameAsString.lowercase(Locale.ROOT)
        val testName = (if (prefix) "$classPart." else "") + method.nameAsString.lowercase(Locale.ROOT)
        val namespace = string("templateNamespace", "").ifEmpty { holderNamespace }
        val template = string("template", "")
        val structurePath = if (template.isEmpty()) testName else (if (prefix) "$classPart." else "") + template
        val id = "$namespace:$testName"
        val structure = "$namespace:$structurePath"
        val validNamespace = Regex("[a-z0-9_.-]+"); val validPath = Regex("[a-z0-9_./-]+")
        require(validNamespace.matches(namespace) && validPath.matches(testName)) { "$source: test identity $id is not a 26.1.2 Identifier" }
        require(validPath.matches(structurePath)) { "$source: structure $structure is not a 26.1.2 Identifier" }
        val timeout = long("timeoutTicks", 100)
        require(timeout in 1..Int.MAX_VALUE) { "$source: timeoutTicks $timeout is not a positive TestData max_ticks" }
        val setup = long("setupTicks", 0)
        require(setup in 0..Int.MAX_VALUE) { "$source: setupTicks $setup is not a non-negative TestData setup_ticks" }
        val rotation = when (long("rotationSteps", 0)) { 0L -> "NONE"; 1L -> "CLOCKWISE_90"; 2L -> "CLOCKWISE_180"; 3L -> "COUNTERCLOCKWISE_90"
            else -> throw IllegalArgumentException("$source: rotationSteps outside StructureUtils#getRotationForRotationSteps") }
        val attempts = long("attempts", 1); val successes = long("requiredSuccesses", 1)
        // 1.21.1 NeoForge passes requiredSuccesses as maxAttempts and attempts as requiredSuccesses; only the default
        // pair is unaffected by that argument order.
        require(attempts == 1L && successes == 1L) { "$source: non-default attempts/requiredSuccesses were swapped by 1.21.1 GameTestRegistry; refusing to choose a meaning" }
        val batch = string("batch", "defaultBatch")
        val environment = environmentPath(root, batch, source)
        val call = if (method.isStatic) "legacy($owner::${method.nameAsString})" else {
            val declaration = type as? ClassOrInterfaceDeclaration
            require(declaration != null && !declaration.isInterface && !declaration.isAbstract && declaration.typeParameters.isEmpty()) {
                "$source: instance tests need a concrete non-generic class the 1.21.1 registry could instantiate"
            }
            val constructors = declaration.constructors
            require(constructors.isEmpty() || constructors.any { it.parameters.isEmpty() && it.isPublic && it.thrownExceptions.isEmpty() }) {
                "$source: instance tests need a public no-argument constructor"
            }
            "legacy(helper -> new $owner().${method.nameAsString}(helper))"
        }
        modIds[root] = modId(root)
        return BoundTest(id, structure, environment, call, source, timeout.toInt(), setup.toInt(), bool("required", true), rotation,
            bool("manualOnly", false), bool("skyAccess", false))
    }

    /** 1.21.1 batches are global strings; each distinct batch of a mod becomes one empty environment holder. */
    private fun environmentPath(root: Path, batch: String, source: String): String {
        val path = if (Regex("[a-z0-9_./-]+").matches(batch)) batch
            else batch.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase(Locale.ROOT)
        require(Regex("[a-z0-9_./-]+").matches(path)) { "$source: batch '$batch' has no injective 26.1.2 environment path" }
        val owners = environments.getOrPut(root) { linkedMapOf() }
        val previous = owners.putIfAbsent(path, batch)
        require(previous == null || previous == batch) { "$source: batches '$previous' and '$batch' map to the same environment $path" }
        return path
    }

    private fun modId(root: Path): String = modIds.getOrPut(root) {
        val normalizedProject = project.toAbsolutePath().normalize()
        val normalizedRoot = root.toAbsolutePath().normalize()
        val main = normalizedProject.resolve("src/main/java")
        if (normalizedRoot == main) return@getOrPut Neo2612Datagen().modId(project)
        val toml = root.parent.resolve("resources/META-INF/neoforge.mods.toml")
        if (toml.exists()) {
            val ids = Regex("""(?m)^\s*modId\s*=\s*["']([a-z][a-z0-9_]{1,63})["']""").findAll(toml.readText()).map { it.groupValues[1] }.toList()
            require(ids.size == 1) { "GameTests in ${project.relativize(root)} need one literal modId in $toml" }
            return@getOrPut ids.single()
        }
        // Multiloader sibling common main roots (e.g. ../common/src/main/java) share the loader module's modId.
        // In-project secondary source sets (e.g. src/gametest/java) must still declare their own neoforge.mods.toml.
        if (!normalizedRoot.startsWith(normalizedProject) && normalizedRoot.endsWith(Path.of("src", "main", "java"))) {
            return@getOrPut Neo2612Datagen().modId(project)
        }
        throw IllegalArgumentException("GameTests in ${project.relativize(root)} belong to no mod: its source set has no META-INF/neoforge.mods.toml")
    }

    private fun generatedPackage(root: Path) = "com.modporter.generated.${modId(root)}.v2612.gametest"

    private fun bindUntypedBlockLookup(unit: CompilationUnit, root: Path, call: MethodCallExpr): Boolean {
        if (call.nameAsString != "getBlockEntity" || call.arguments.size != 1) return false
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        if (method.declaringType().qualifiedName != data.helper ||
            method.getParam(0).type.erasure().describe() != "net.minecraft.core.BlockPos") return false
        val sourceReceiver = call.scope.orElse(null)
        if (sourceReceiver == null) {
            val owner = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.resolve() ?: return false
            if (owner.qualifiedName != data.helper && owner.allAncestors.none { it.qualifiedName == data.helper }) return false
        }
        val receiver = when (sourceReceiver) {
            null -> ThisExpr()
            is SuperExpr -> ThisExpr().also { expression -> sourceReceiver.typeName.ifPresent { expression.setTypeName(it.clone()) } }
            else -> sourceReceiver
        }
        val support = "${generatedPackage(root)}.LegacyGameTestBlockEntities"
        untypedBlockLookups.add(root)
        blockLookups.getOrPut(unit) { mutableListOf() } += call
        actions.getOrPut(unit) { mutableListOf() } += {
            call.setScope(StaticJavaParser.parseExpression(support))
            call.arguments.addFirst(receiver)
        }
        return true
    }

    private fun isFrameworkOwner(type: ResolvedReferenceTypeDeclaration): Boolean =
        type.packageName in data.frameworkPackages || type.qualifiedName == data.registerEvent

    private fun mayInheritFrameworkMember(type: ResolvedReferenceTypeDeclaration): Boolean =
        isFrameworkOwner(type) || type.allAncestors.any { ancestor ->
            ancestor.typeDeclaration.map(::isFrameworkOwner).orElse(true)
        }

    /** An unqualified invocation can only use an enclosing type or a matching static import. */
    private fun mayCallFrameworkWithoutReceiver(call: MethodCallExpr): Boolean {
        val unit = call.findCompilationUnit().orElse(null) ?: return true
        for (imported in unit.imports) {
            if (!imported.isStatic || !imported.isAsterisk && imported.name.identifier != call.nameAsString) continue
            val owner = if (imported.isAsterisk) imported.nameAsString else imported.nameAsString.substringBeforeLast('.')
            val mayReach = frameworkStaticOwners.getOrPut(owner) {
                runCatching { mayInheritFrameworkMember(types.solveType(owner)) }.getOrDefault(true)
            }
            if (mayReach) return true
        }
        for (scope in generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }) {
            val mayReach = when (scope) {
                is TypeDeclaration<*> -> frameworkScopes.getOrPut(scope) {
                    runCatching { mayInheritFrameworkMember(scope.resolve()) }.getOrDefault(true)
                }
                is ObjectCreationExpr -> scope.anonymousClassBody.isPresent && frameworkScopes.getOrPut(scope) {
                    runCatching {
                        val parent = scope.type.resolve().asReferenceType().typeDeclaration.orElseThrow()
                        mayInheritFrameworkMember(parent)
                    }.getOrDefault(true)
                }
                is EnumConstantDeclaration -> scope.classBody.isNotEmpty()
                else -> false
            }
            if (mayReach) return true
        }
        return false
    }

    /** A framework member resolved in 1.21.1 must exist with the same name and erased parameters in 26.1.2. */
    private fun checkTargetMember(node: Node): String? {
        if (node is MethodCallExpr && node.scope.isEmpty && !mayCallFrameworkWithoutReceiver(node)) return null
        if (node is ObjectCreationExpr) {
            // Constructors always belong to the constructed type, independent of overload resolution.
            val owner = runCatching { node.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()
            if (owner != null && !isFrameworkOwner(owner)) return null
        }
        val resolved: ResolvedMethodLikeDeclaration = runCatching {
            when (node) {
                is MethodCallExpr -> node.resolve()
                is ObjectCreationExpr -> node.resolve()
                is MethodReferenceExpr -> node.resolve()
                else -> null
            }
        }.getOrNull() ?: return null
        val owner = resolved.declaringType()
        if (!isFrameworkOwner(owner)) return null
        val name = if (node is ObjectCreationExpr) "<init>" else resolved.name
        val parameters = runCatching { "(" + (0 until resolved.numberOfParams).joinToString("") { jvm(resolved.getParam(it).type) } + ")" }
            .getOrElse { return "Cannot describe GameTest framework member ${resolved.qualifiedSignature}: ${it.message}" }
        val pending = ArrayDeque(listOf(binaryName(owner))); val seen = mutableSetOf<String>()
        while (pending.isNotEmpty()) {
            val candidate = pending.removeFirst()
            if (!seen.add(candidate)) continue
            if (targetMembers[candidate]?.any { it.first == name && it.second.startsWith(parameters) } == true) return null
            if (name != "<init>") pending += targetSupertypes[candidate].orEmpty()
        }
        return "GameTest framework member ${owner.qualifiedName}#$name$parameters has no 26.1.2 counterpart (target-members-26.1.2.tsv.gz)"
    }

    private fun binaryName(owner: ResolvedReferenceTypeDeclaration): String =
        if (owner.packageName.isEmpty()) owner.className.replace('.', '$') else owner.packageName + "." + owner.className.replace('.', '$')

    /** JVM erasure of a resolved 1.21.1 parameter type, matching the descriptors of the target member table. */
    private fun jvm(type: com.github.javaparser.resolution.types.ResolvedType): String {
        val erased = type.erasure()
        return when {
            erased.isArray -> "[" + jvm(erased.asArrayType().componentType)
            erased.isPrimitive -> when (erased.asPrimitive().describe()) {
                "boolean" -> "Z"; "byte" -> "B"; "char" -> "C"; "short" -> "S"; "int" -> "I"; "long" -> "J"; "float" -> "F"; "double" -> "D"
                else -> throw IllegalArgumentException("Unknown primitive ${erased.describe()}")
            }
            erased.isReferenceType -> {
                val declaration = erased.asReferenceType().typeDeclaration.orElseThrow()
                // Parameter types renamed by the api-types delta keep their member identity in the target table.
                val renamed = typeRenames[declaration.qualifiedName]
                "L" + (renamed ?: binaryName(declaration)).replace('.', '/') + ";"
            }
            else -> throw IllegalArgumentException("Cannot erase ${type.describe()}")
        }
    }

    fun plan(unit: CompilationUnit, reprints: MutableList<Expression>): List<() -> Unit> {
        creations[unit]?.let { reprints += it }
        blockLookups[unit]?.let { reprints += it }
        return actions[unit].orEmpty() + reflective.plan(unit, reprints)
    }

    /**
     * GameTestServer#create formerly took the selected collection of TestFunctions. With registry-bound tests,
     * evaluateTestsToRun passes the eligible Holder references to divideIntoBatches. Keep the project's original
     * filtering and order, translate legacy TestFunction.testName to the registered path, and intercept that collection.
     * The target invocation is from NeoForge 26.1.2.126 GameTestServer.java (SHA-256 bd39c7a6720d633360d4461d7e9cd5ecdc09e8f7dbcb25e55d1bda854ed719ba).
     */
    private fun gameTestServerSelection(unit: CompilationUnit): String? {
        val testFunction = "net.minecraft.gametest.framework.TestFunction"
        if (unit.imports.none { !it.isStatic && it.nameAsString == testFunction }) return null
        fun named(annotation: AnnotationExpr, type: String) =
            annotation.nameAsString.substringAfterLast('.') == type.substringAfterLast('.') &&
                runCatching { annotation.resolve().qualifiedName }.getOrNull() == type
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val mixin = type.annotations.singleOrNull { named(it, "org.spongepowered.asm.mixin.Mixin") } ?: return null
        val target = annotationValue(mixin, "value") as? ClassExpr ?: return null
        if (runCatching { target.type.resolve().describe() }.getOrNull() != "net.minecraft.gametest.framework.GameTestServer") return null
        val method = type.members.singleOrNull() as? MethodDeclaration ?: return null
        val injected = method.annotations.singleOrNull {
            named(it, "org.spongepowered.asm.mixin.injection.ModifyVariable")
        } as? NormalAnnotationExpr ?: return null
        val at = annotationValue(injected, "at") as? AnnotationExpr ?: return null
        val collection = "java.util.Collection<$testFunction>"
        require(injected.pairs.map { it.nameAsString }.toSet() == setOf("method", "at", "argsOnly") &&
            (annotationValue(injected, "method") as? StringLiteralExpr)?.value == "create" &&
            (annotationValue(injected, "argsOnly") as? BooleanLiteralExpr)?.value == true &&
            named(at, "org.spongepowered.asm.mixin.injection.At") &&
            (annotationValue(at, "value") as? StringLiteralExpr)?.value == "HEAD" &&
            method.isStatic && method.type.resolve().describe() == collection &&
            method.parameters.singleOrNull()?.type?.resolve()?.describe() == collection
        ) { "Unsupported legacy GameTestServer selection hook: ${describe(method)}" }
        val originals = method.findAll(ClassOrInterfaceType::class.java)
        val references = originals.indices.filter { index -> originals[index].nameAsString == "TestFunction" }
        require(references.all { runCatching { originals[it].resolve().describe() }.getOrNull() == testFunction }) {
            "Cannot bind the source TestFunction selection type: ${describe(method)}"
        }
        val calls = method.findAll(MethodCallExpr::class.java)
        val nameCalls = calls.indices.filter { calls[it].nameAsString == "testName" }
        require(nameCalls.all { index ->
            val call = calls[index]
            call.scope.isPresent && call.arguments.isEmpty() &&
                runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == testFunction
        }) { "Cannot bind the legacy GameTest name query: ${describe(method)}" }
        val methods = method.findAll(MethodReferenceExpr::class.java)
        val nameReferences = methods.indices.filter { methods[it].identifier == "testName" }
        require(nameReferences.all { index ->
            runCatching { methods[index].resolve().declaringType().qualifiedName }.getOrNull() == testFunction
        }) { "Cannot bind the legacy GameTest name method reference: ${describe(method)}" }

        val clone = unit.clone()
        val newMethod = (clone.types.single() as ClassOrInterfaceDeclaration).methods.single()
        val clonedTypes = newMethod.findAll(ClassOrInterfaceType::class.java)
        val clonedCalls = newMethod.findAll(MethodCallExpr::class.java)
        val clonedReferences = newMethod.findAll(MethodReferenceExpr::class.java)
        for (index in references) check(clonedTypes[index].replace(StaticJavaParser.parseClassOrInterfaceType(
            "net.minecraft.core.Holder.Reference<net.minecraft.gametest.framework.GameTestInstance>"
        )))
        for (index in nameCalls) {
            val call = clonedCalls[index]
            val receiver = call.scope.orElseThrow().clone()
            call.setScope(MethodCallExpr(MethodCallExpr(receiver, "key"), "identifier"))
            call.setName("getPath")
        }
        val used = newMethod.findAll(SimpleName::class.java).map { it.identifier }.toSet()
        val parameter = generateSequence(0) { it + 1 }.map { "modporterTest$it" }.first { it !in used }
        for (index in nameReferences) check(clonedReferences[index].replace(StaticJavaParser.parseExpression<Expression>(
            "$parameter -> $parameter.key().identifier().getPath()"
        )))
        newMethod.annotations.single { it.nameAsString == injected.nameAsString }.replace(StaticJavaParser.parseAnnotation(
            """
            @org.spongepowered.asm.mixin.injection.ModifyArg(
                method = "evaluateTestsToRun(Lnet/minecraft/server/level/ServerLevel;)Ljava/util/List;",
                at = @org.spongepowered.asm.mixin.injection.At(value = "INVOKE", target = "Lnet/minecraft/gametest/framework/GameTestBatchFactory;divideIntoBatches(Ljava/util/Collection;Lnet/minecraft/gametest/framework/GameTestBatchFactory${'$'}TestDecorator;Lnet/minecraft/server/level/ServerLevel;)Ljava/util/List;"),
                index = 0, require = 1
            )
            """.trimIndent()
        ))
        clone.imports.removeIf { imported -> imported.nameAsString in setOf(
            testFunction, "org.spongepowered.asm.mixin.injection.ModifyVariable"
        ) }
        return clone.toString()
    }

    fun replacement(unit: CompilationUnit): String? = reflective.replacement(unit) ?: selectionMixins[unit]

    private fun selectVanillaHelperRoots(roots: Set<Path>): List<Path> {
        val normalizedProject = project.toAbsolutePath().normalize()
        val main = normalizedProject.resolve("src/main/java")
        val byPkg = linkedMapOf<String, MutableList<Path>>()
        for (root in roots) {
            byPkg.getOrPut(generatedPackage(root)) { mutableListOf() }.add(root.toAbsolutePath().normalize())
        }
        return byPkg.values.flatMap { group ->
            val external = group.filter { !it.startsWith(normalizedProject) }.distinct()
            val otherInProject = group.filter { it.startsWith(normalizedProject) && it != main }.distinct()
            val hasMain = main in group
            buildList {
                addAll(external)
                addAll(otherInProject)
                if (hasMain && external.isEmpty()) add(main)
            }
        }
    }

    fun generated(): Map<Path, String> {
        val output = linkedMapOf<Path, String>()
        val normalizedProject = project.toAbsolutePath().normalize()
        val mainRoot = normalizedProject.resolve("src/main/java")
        for (root in selectVanillaHelperRoots(shims)) {
            val pkg = generatedPackage(root)
            output[root.resolve(pkg.replace('.', '/')).resolve("LegacyGameTestAssertException.java")] =
                requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyGameTestAssertException.java.template"))
                    .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        }
        for (root in selectVanillaHelperRoots(untypedBlockLookups)) {
            val pkg = generatedPackage(root)
            output[root.resolve(pkg.replace('.', '/')).resolve("LegacyGameTestBlockEntities.java")] =
                requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyGameTestBlockEntities.java.template"))
                    .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        }
        // NeoForge @EventBusSubscriber registrars must live in a NeoForge source root, never in a sibling common root.
        val registrarTests = linkedMapOf<Path, MutableList<BoundTest>>()
        val registrarEnvs = linkedMapOf<Path, LinkedHashMap<String, String>>()
        val registrarModIds = linkedMapOf<Path, String>()
        for ((root, bound) in tests) {
            val normalizedRoot = root.toAbsolutePath().normalize()
            val targetRoot = if (!normalizedRoot.startsWith(normalizedProject)) mainRoot else normalizedRoot
            registrarTests.getOrPut(targetRoot) { mutableListOf() } += bound
            registrarEnvs.getOrPut(targetRoot) { linkedMapOf() }.putAll(environments.getValue(root))
            registrarModIds[targetRoot] = modId(root)
        }
        for ((targetRoot, bound) in registrarTests) {
            val id = registrarModIds.getValue(targetRoot)
            val pkg = "com.modporter.generated.$id.v2612.gametest"
            output[targetRoot.resolve(pkg.replace('.', '/')).resolve("LegacyGameTests.java")] = registrar(pkg, id, registrarEnvs.getValue(targetRoot), bound)
        }
        return output + reflective.generated()
    }

    private fun javaString(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun registrar(pkg: String, modId: String, batches: Map<String, String>, bound: List<BoundTest>): String = buildString {
        appendLine("// SPDX-License-Identifier: Apache-2.0")
        appendLine("package $pkg;")
        appendLine()
        appendLine("/**")
        appendLine(" * Generated by ModPorter from the 1.21.1 @GameTest declarations of this source set. Each registration keeps the")
        appendLine(" * 1.21.1 test name, structure template, batch, timeout, setup ticks, required flag and rotation")
        appendLine(" * (GameTestRegistry#turnMethodIntoTestFunction); test functions keep 1.21.1 exception wrapping.")
        appendLine(" */")
        appendLine("@net.neoforged.fml.common.EventBusSubscriber(modid = ${javaString(modId)})")
        appendLine("public final class LegacyGameTests {")
        appendLine("    private static final net.minecraft.server.level.TicketType LEGACY_SPAWN_CHUNKS =")
        appendLine("        new net.minecraft.server.level.TicketType(")
        appendLine("            net.minecraft.server.level.TicketType.NO_TIMEOUT,")
        appendLine("            net.minecraft.server.level.TicketType.FLAG_LOADING | net.minecraft.server.level.TicketType.FLAG_SIMULATION")
        appendLine("        );")
        appendLine()
        appendLine("    private LegacyGameTests() {}")
        appendLine()
        appendLine("    @net.neoforged.bus.api.SubscribeEvent")
        appendLine("    public static void prepareLegacySpawnChunks(net.neoforged.neoforge.event.server.ServerStartingEvent event) {")
        appendLine("        net.minecraft.server.MinecraftServer server = event.getServer();")
        appendLine("        if (!(server instanceof net.minecraft.gametest.framework.GameTestServer)) {")
        appendLine("            return;")
        appendLine("        }")
        appendLine("        net.minecraft.server.level.ServerLevel overworld = server.overworld();")
        appendLine("        if (overworld == null) {")
        appendLine("            return;")
        appendLine("        }")
        appendLine("        net.minecraft.world.level.ChunkPos origin = new net.minecraft.world.level.ChunkPos(0, 0);")
        appendLine("        overworld.getChunkSource().addTicketWithRadius(LEGACY_SPAWN_CHUNKS, origin, 3);")
        appendLine("        for (int cx = -3; cx <= 3; cx++) {")
        appendLine("            for (int cz = -3; cz <= 3; cz++) {")
        appendLine("                overworld.getChunk(cx, cz);")
        appendLine("            }")
        appendLine("        }")
        appendLine("    }")
        appendLine()
        appendLine("    @FunctionalInterface")
        appendLine("    private interface LegacyTest {")
        appendLine("        void run(net.minecraft.gametest.framework.GameTestHelper helper) throws Throwable;")
        appendLine("    }")
        appendLine()
        appendLine("    /** GameTestRegistry#turnMethodIntoConsumer: runtime exceptions propagate, other throwables are wrapped. */")
        appendLine("    private static java.util.function.Consumer<net.minecraft.gametest.framework.GameTestHelper> legacy(LegacyTest test) {")
        appendLine("        return helper -> {")
        appendLine("            try {")
        appendLine("                test.run(helper);")
        appendLine("            } catch (RuntimeException exception) {")
        appendLine("                throw exception;")
        appendLine("            } catch (Throwable throwable) {")
        appendLine("                throw new RuntimeException(throwable);")
        appendLine("            }")
        appendLine("        };")
        appendLine("    }")
        appendLine()
        appendLine("    private static void function(net.neoforged.neoforge.registries.RegisterEvent event, String id,")
        appendLine("            java.util.function.Consumer<net.minecraft.gametest.framework.GameTestHelper> test) {")
        appendLine("        event.register(net.minecraft.core.registries.Registries.TEST_FUNCTION, net.minecraft.resources.Identifier.parse(id), () -> test);")
        appendLine("    }")
        appendLine()
        appendLine("    private static void test(net.neoforged.neoforge.event.RegisterGameTestsEvent event, String id,")
        appendLine("            net.minecraft.core.Holder<net.minecraft.gametest.framework.TestEnvironmentDefinition<?>> environment, String structure,")
        appendLine("            int maxTicks, int setupTicks, boolean required, net.minecraft.world.level.block.Rotation rotation, boolean manualOnly, boolean skyAccess) {")
        appendLine("        net.minecraft.resources.Identifier identifier = net.minecraft.resources.Identifier.parse(id);")
        appendLine("        event.registerTest(identifier, new net.minecraft.gametest.framework.FunctionGameTestInstance(")
        appendLine("            net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.TEST_FUNCTION, identifier),")
        appendLine("            new net.minecraft.gametest.framework.TestData<>(environment, net.minecraft.resources.Identifier.parse(structure),")
        appendLine("                maxTicks, setupTicks, required, rotation, manualOnly, 1, 1, skyAccess, 0)));")
        appendLine("    }")
        appendLine()
        appendLine("    @net.neoforged.bus.api.SubscribeEvent")
        appendLine("    public static void registerFunctions(net.neoforged.neoforge.registries.RegisterEvent event) {")
        appendLine("        // 1.21.1 registered test methods only while GameTests were enabled (GameTestHooks#registerGametests).")
        appendLine("        if (!event.getRegistryKey().equals(net.minecraft.core.registries.Registries.TEST_FUNCTION)")
        appendLine("                || !net.neoforged.neoforge.gametest.GameTestHooks.isGametestEnabled()) {")
        appendLine("            return;")
        appendLine("        }")
        for (test in bound) {
            appendLine("        // ${test.source}")
            appendLine("        function(event, ${javaString(test.id)}, ${test.call});")
        }
        appendLine("    }")
        appendLine()
        appendLine("    @net.neoforged.bus.api.SubscribeEvent")
        appendLine("    public static void registerTests(net.neoforged.neoforge.event.RegisterGameTestsEvent event) {")
        val variables = linkedMapOf<String, String>()
        batches.keys.forEachIndexed { index, path ->
            val variable = "batch$index"
            variables[path] = variable
            appendLine("        // 1.21.1 batch ${javaString(batches.getValue(path))}")
            appendLine("        net.minecraft.core.Holder<net.minecraft.gametest.framework.TestEnvironmentDefinition<?>> $variable =")
            appendLine("            event.registerEnvironment(net.minecraft.resources.Identifier.parse(${javaString("$modId:$path")}));")
        }
        for (test in bound) {
            appendLine("        test(event, ${javaString(test.id)}, ${variables.getValue(test.environment)}, ${javaString(test.structure)}, ${test.maxTicks}, ${test.setupTicks}, ${test.required},")
            appendLine("            net.minecraft.world.level.block.Rotation.${test.rotation}, ${test.manualOnly}, ${test.skyAccess});")
        }
        appendLine("    }")
        appendLine("}")
    }

    companion object {
        private val targetRows: List<List<String>> by lazy {
            val stream = requireNotNull(Neo2612GameTests::class.java.getResourceAsStream("/rules/neoforge1211to2612/target-members-26.1.2.tsv.gz"))
            GZIPInputStream(stream).bufferedReader().useLines { lines ->
                lines.filter { !it.startsWith("#") }.map { it.split('\t') }.filter { it.size >= 4 }.toList()
            }
        }
        /** Declared methods of the pinned 26.1.2 game and NeoForge jars: owner -> (name, descriptor). */
        private val targetMembers: Map<String, List<Pair<String, String>>> by lazy {
            targetRows.filter { it[0] == "M" }.groupBy({ it[1] }, { it[2] to it[3] })
        }
        /** Direct supertypes recorded in the same table (S rows). */
        private val targetSupertypes: Map<String, List<String>> by lazy {
            targetRows.filter { it[0] == "S" }.groupBy({ it[1] }, { it[2] })
        }
    }
}

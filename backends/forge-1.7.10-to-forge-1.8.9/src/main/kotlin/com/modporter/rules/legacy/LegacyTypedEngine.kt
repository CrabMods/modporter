package com.modporter.rules.legacy

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.BodyDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayAccessExpr
import com.github.javaparser.ast.expr.ArrayCreationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.SwitchStmt
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.types.ResolvedType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import java.lang.invoke.MethodType
import java.lang.reflect.Modifier as MemberModifier
import java.nio.file.Files
import java.nio.file.Path

/**
 * Typed SDK migration. Every rewrite is keyed by the declaration a reference resolves to in the source SDK, so a
 * rule applies to every mod alike. Mod code keeps its legacy method shapes; target SDK entry points reach them
 * through generated bridges, and SDK-owned call sites move to the target API. Removed SDK types become generated
 * compatibility types in the mod's own package.
 */
internal class LegacyTypedEngine(
    private val project: Path,
    private val files: List<Path>,
    private val source: LegacySdkIndex,
    private val target: LegacySdkIndex,
    private val classpath: List<Path>,
    private val rules: LegacyApiRules,
    private val renames: LegacyRenames,
    private val compatSources: (String) -> String?,
    private val compatIndex: Set<String>
) {
    data class Edit(val file: Path, val line: Int, val rule: String, val before: String, val after: String)
    data class Result(val sources: Map<Path, String>, val generated: Map<Path, String>, val edits: List<Edit>,
                      val errors: List<String>, val unresolved: Int)

    private class Unit(val file: Path, val cu: CompilationUnit) {
        val typePlans = mutableListOf<Pair<ClassOrInterfaceType, String>>()
        val exprPlans = mutableListOf<Plan>()
        val declPlans = mutableListOf<() -> kotlin.Unit>()
        /** Imported source type simple names whose target type has another simple name: old simple -> target canonical. */
        val simpleRenames = HashMap<String, String>()
        /** Target canonical names this file may write by simple name (its import is kept or added). */
        val simpleUsable = HashSet<String>()
        var tokens: Set<String> = emptySet()
    }

    private class Plan(val node: Node, val depth: Int, val run: () -> kotlin.Unit)

    /** A mod type with its resolved ancestry in source SDK terms. */
    private class ModType(val name: String, val decl: Node, val unit: Unit) {
        var superName: String? = null
        val interfaces = mutableListOf<String>()
        val sdkAncestors = LinkedHashSet<String>()
        val modAncestors = LinkedHashSet<String>()
        val libraryOverrides = HashMap<String, String>()
        val declared = HashSet<String>()      // name + params descriptor
        val declaredNames = HashSet<String>() // name/arity, fields as name
        var isInterface = false
        var isAbstract = false
        val added = HashSet<String>()         // name/arity planned by bridges and injections
        val renamedAway = HashSet<String>()   // name/arity of declarations a rename rule moves
    }

    private val errors = mutableListOf<String>()
    private companion object {
        private const val VARARGS = 0x0080
        private val PRIMITIVE_ACCESSORS = mapOf("I" to "Int", "J" to "Long", "F" to "Float", "D" to "Double",
            "Z" to "Boolean", "B" to "Byte", "S" to "Short", "C" to "Char")
        private val PRIMITIVE_NAMES = mapOf("I" to "int", "J" to "long", "F" to "float", "D" to "double",
            "Z" to "boolean", "B" to "byte", "S" to "short", "C" to "char")
        private val REFLECTIVE_LOOKUPS = setOf("getMethod", "getDeclaredMethod", "getField", "getDeclaredField")
        private val PRIMITIVE_WIDENING = mapOf("B" to "SIJFD", "S" to "IJFD", "C" to "IJFD", "I" to "JFD", "J" to "FD", "F" to "D")
        private val BOXES = mapOf("Z" to "Ljava/lang/Boolean;", "B" to "Ljava/lang/Byte;", "S" to "Ljava/lang/Short;",
            "C" to "Ljava/lang/Character;", "I" to "Ljava/lang/Integer;", "J" to "Ljava/lang/Long;",
            "F" to "Ljava/lang/Float;", "D" to "Ljava/lang/Double;")
        const val PUBLIC = 0x0001
        const val BRIDGE = 0x0040
        const val SYNTHETIC = 0x1000
    }
    private val targetPackages by lazy { target.packages() }
    private val edits = mutableListOf<Edit>()
    private val units = mutableListOf<Unit>()
    private val modTypes = LinkedHashMap<String, ModType>()
    private val usedKeys = HashSet<String>()
    private val switchLabels = mutableListOf<Expression>()
    private val compatUsed = LinkedHashSet<String>()
    private val syntaxParser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
    private var unresolved = 0
    private lateinit var compat: String
    private val derived by lazy { LegacyDerivedRules(source, target, ::mapDesc) }

    fun run(): Result {
        val roots = files.map { sourceRoot(it) }.distinct()
        val solver = CombinedTypeSolver(ReflectionTypeSolver(true))
        classpath.forEach { solver.add(JarTypeSolver(it)) }
        val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        roots.forEach { solver.add(JavaParserTypeSolver(it, configuration)) }
        configuration.setSymbolResolver(JavaSymbolSolver(solver))
        val parser = JavaParser(configuration)
        for (file in files) {
            val parsed = parser.parse(file)
            val cu = parsed.result.orElse(null)
            if (!parsed.isSuccessful || cu == null) {
                errors += "${rel(file)}: Java source does not parse: ${parsed.problems.firstOrNull()?.message}"
                continue
            }
            // JavaParser tokenizes >> and >>> as individual > tokens. Its lexical observer throws
            // on operand replacement in those expressions. Print the AST for those units only.
            val rightShift = cu.findAll(BinaryExpr::class.java).any {
                it.operator == BinaryExpr.Operator.SIGNED_RIGHT_SHIFT || it.operator == BinaryExpr.Operator.UNSIGNED_RIGHT_SHIFT
            }
            if (!rightShift) LexicalPreservingPrinter.setup(cu)
            units += Unit(file, cu)
        }
        compat = compatPackage()
        units.forEach { collectTypes(it) }
        resolveAncestry()
        planAccidentalOverrides()
        units.forEach { analyze(it) }
        planCommandContracts()
        propagateSuperExceptions()
        planInheritance()
        planImplementations()
        planModClasses()
        verifyAbstracts()
        val sources = LinkedHashMap<Path, String>()
        val compatUsers = LinkedHashSet<Path>()
        for (unit in units) {
            val before = Files.readString(unit.file)
            val after = apply(unit, before)
            if (after != before) sources[unit.file] = after
            if ("$compat." in after) compatUsers.add(sourceRoot(unit.file))
        }
        return Result(sources, generateCompat(roots, compatUsers), edits, errors.distinct(), unresolved)
    }

    // ---- discovery ------------------------------------------------------------------------------------------

    private fun sourceRoot(file: Path): Path {
        val text = Files.readString(file)
        val pkg = Regex("""(?m)^\s*package\s+([\w.]+)\s*;""").find(text)?.groupValues?.get(1).orEmpty()
        var root = file.parent
        repeat(if (pkg.isEmpty()) 0 else pkg.count { it == '.' } + 1) { root = root.parent }
        return root
    }

    private fun rel(file: Path) = project.relativize(file).toString().replace('\\', '/')

    /**
     * A required, already ported dependency may expose relocated SDK interfaces in its public
     * signatures. The consumer must share those binary names and must not package a second
     * copy. Resolve only declared mandatory dependencies, never optional library imports.
     */
    private fun linkedCompatibilityPackage(): String? {
        val packages = target.packages().filter { pkg ->
            pkg.endsWith(".modporterlegacy") && target.has("$pkg.IIcon") && target.has("$pkg.LegacyBlock")
        }
        if (packages.isEmpty()) return null
        val required = linkedSetOf<String>()
        for (unit in units) {
            for (annotation in unit.cu.findAll(com.github.javaparser.ast.expr.NormalAnnotationExpr::class.java)) {
                if (annotation.name.identifier != "Mod" || runCatching { annotation.resolve().qualifiedName }.getOrNull()
                    != "cpw.mods.fml.common.Mod") continue
                val owner = annotation.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                val expression = annotation.pairs.singleOrNull { it.nameAsString == "dependencies" }?.value ?: continue
                val seen = hashSetOf<String>()
                fun constant(expr: Expression): String? = when(expr) {
                    is StringLiteralExpr -> expr.asString()
                    is NameExpr -> if (!seen.add(expr.nameAsString)) null else owner.fields.filter { it.isStatic && it.isFinal }
                        .flatMap { it.variables }.singleOrNull { it.nameAsString == expr.nameAsString }
                        ?.initializer?.orElse(null)?.let(::constant)
                    is FieldAccessExpr -> runCatching {
                        val field = expr.resolve().asField()
                        val type = binaryName(field.declaringType().asReferenceType())
                        source.declaredFields(type).singleOrNull { it.name == field.name }?.constantString
                    }.getOrNull()
                    is BinaryExpr -> if (expr.operator != BinaryExpr.Operator.PLUS) null else constant(expr.left)?.let { left ->
                        constant(expr.right)?.let { right -> left + right }
                    }
                    else -> null
                }
                val text = constant(expression) ?: continue
                for (part in text.split(';')) {
                    if (part.substringBefore(':').trim() in setOf("required-after","required-before","required")) {
                        required += part.substringAfter(':').substringBefore('@').trim()
                    }
                }
            }
        }
        if (required.isEmpty()) return null
        val providers = target.classes.values.filter { it.modId in required }.mapNotNull { entry ->
            packages.filter { entry.name.startsWith(it.removeSuffix("modporterlegacy")) }.maxByOrNull { it.length }
        }.distinct()
        require(providers.size <= 1) { "Required libraries expose different legacy interface packages: $providers" }
        return providers.singleOrNull()
    }

    private fun compatPackage(): String {
        linkedCompatibilityPackage()?.let { return it }
        val mods = units.mapNotNull { unit ->
            unit.cu.findAll(AnnotationExpr::class.java).firstOrNull {
                it.nameAsString == "Mod" || it.nameAsString == "cpw.mods.fml.common.Mod"
            }?.let { unit.cu.packageDeclaration.map { p -> p.nameAsString }.orElse("") }
        }.filter { it.isNotEmpty() }.ifEmpty {
            // A standalone Forge API can declare its ownership exclusively through package-info.java.
            units.mapNotNull { unit ->
                val pkg = unit.cu.packageDeclaration.orElse(null) ?: return@mapNotNull null
                val api = pkg.annotations.any { annotation ->
                    annotation.name.identifier == "API" &&
                        runCatching { annotation.resolve().qualifiedName }.getOrNull() == "cpw.mods.fml.common.API"
                }
                pkg.nameAsString.takeIf { api }
            }
        }
        require(mods.isNotEmpty()) { "No @Mod class or Forge @API package declares the source namespace" }
        var prefix = mods.first().split('.')
        for (pkg in mods.drop(1)) {
            val parts = pkg.split('.')
            prefix = prefix.zip(parts).takeWhile { it.first == it.second }.map { it.first }
        }
        val base = (if (prefix.isEmpty()) mods.first().split('.') else prefix).joinToString(".")
        return "$base.modporterlegacy"
    }

    private fun collectTypes(unit: Unit) {
        for (decl in unit.cu.findAll(TypeDeclaration::class.java)) {
            val name = try { binaryName(decl.resolve()) } catch (e: Exception) { continue }
            val type = ModType(name, decl, unit)
            type.isInterface = decl is ClassOrInterfaceDeclaration && decl.isInterface
            type.isAbstract = decl is ClassOrInterfaceDeclaration && decl.isAbstract
            for (member in decl.members) {
                when (member) {
                    is MethodDeclaration -> {
                        type.declaredNames += member.nameAsString + "/" + member.parameters.size
                        runCatching { type.declared += member.nameAsString + paramDesc(member.resolve()) }
                    }
                    is FieldDeclaration -> member.variables.forEach { type.declaredNames += it.nameAsString }
                    else -> Unit
                }
            }
            modTypes[name] = type
        }
    }

    private fun resolveAncestry() {
        for (type in modTypes.values) {
            val decl = type.decl as TypeDeclaration<*>
            val resolved = runCatching { decl.resolve() }.getOrNull() ?: continue
            if (decl is ClassOrInterfaceDeclaration) {
                for (extended in decl.extendedTypes) runCatching {
                    val name = binaryName(extended.resolve().asReferenceType().typeDeclaration.get())
                    if (decl.isInterface) type.interfaces += name else type.superName = name
                }.onFailure { failure("${rel(type.unit.file)}: unresolved supertype ${extended.nameWithScope}", it) }
                for (implemented in decl.implementedTypes) runCatching {
                    type.interfaces += binaryName(implemented.resolve().asReferenceType().typeDeclaration.get())
                }.onFailure { failure("${rel(type.unit.file)}: unresolved interface ${implemented.nameWithScope}", it) }
            }
            try {
                for (ancestor in resolved.getAllAncestors()) {
                    val declaration = ancestor.typeDeclaration.orElseThrow()
                    val name = binaryName(declaration)
                    if (source.has(name)) type.sdkAncestors += name else if (name in modTypes) type.modAncestors += name
                    if (name in rules.libraryOverrideOwners) {
                        for (member in declaration.declaredMethods) {
                            val signature = member.name + paramDesc(member)
                            if (rules.override("$name#$signature")?.flag("library") == true) {
                                type.libraryOverrides.putIfAbsent(signature, name)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                failure("${rel(type.unit.file)}: unresolved ancestry of ${type.name}", e)
            }
        }
    }

    /** Mod methods renamed because the target SDK declares their signature: "owner#name(params)" -> new name. */
    private val accidentalRenames = HashMap<String, String>()

    /**
     * A mod method whose signature no source SDK ancestor declared, but a target SDK ancestor does, would override
     * or clash with that target method (a mod getName() where the target inventory names itself with getName()).
     * The method's family across the mod hierarchy, its calls included, gets a name of its own; the target method
     * keeps the meaning the target gives it.
     */
    private fun planAccidentalOverrides() {
        class Declared(val type: ModType, val method: MethodDeclaration, val signature: String)
        val declared = modTypes.values.flatMap { type ->
            val decl = type.decl as? TypeDeclaration<*> ?: return@flatMap emptyList<Declared>()
            decl.methods.mapNotNull { method ->
                val params = try { paramDesc(method.resolve()) } catch (e: Exception) { return@mapNotNull null }
                Declared(type, method, method.nameAsString + params)
            }
        }
        fun overridesSource(item: Declared) = item.type.sdkAncestors.any { up ->
            source.declaredMethods(up).any { it.name + it.params == item.signature && !it.isPrivate }
        }
        fun clashesWithTarget(item: Declared): Boolean {
            val name = item.method.nameAsString
            val params = mapDesc(item.signature.substring(name.length))
            return item.type.sdkAncestors.map { mapType(it) }.filter { !isCompat(it) && target.has(it) }
                .flatMap { target.ancestors(it) }.distinct().any { up ->
                    target.declaredMethods(up).any { it.name == name && it.params == params && it.isVisible }
                }
        }
        val bySignature = declared.groupBy { it.signature }
        val done = HashSet<Declared>()
        for (seed in declared) {
            if (seed in done || overridesSource(seed) || !clashesWithTarget(seed)) continue
            val family = LinkedHashSet<Declared>()
            val queue = ArrayDeque(listOf(seed))
            while (queue.isNotEmpty()) {
                val next = queue.removeFirst()
                if (!family.add(next)) continue
                bySignature[next.signature].orEmpty().filter { other ->
                    other.type.name in next.type.modAncestors || next.type.name in other.type.modAncestors
                }.forEach(queue::add)
            }
            done += family
            if (family.any { overridesSource(it) }) continue
            // A writable entity name already exposed as a JavaBean property has the target
            // name API. Renaming only its getter breaks callers that see an Entity after a
            // spawn/save round trip. Do not merge it with an independent legacy name override.
            if (family.all { keepsEntityName(it.type, it.method) }) continue
            val name = seed.method.nameAsString
            val arity = seed.method.parameters.size
            var fresh = "mod" + name.replaceFirstChar { it.uppercaseChar() }
            var suffix = 2
            val base = fresh
            while (family.any { "$fresh/$arity" in it.type.declaredNames }) fresh = base + suffix++
            for (item in family) {
                accidentalRenames["${item.type.name}#${item.signature}"] = fresh
                item.type.renamedAway += "$name/$arity"
                item.type.unit.declPlans += { item.method.setName(fresh) }
                edits += Edit(item.type.unit.file, line(item.method), "forge1710-189-own-name", "${item.type.name}#${item.signature}", fresh)
            }
        }
    }

    private fun keepsEntityName(type: ModType, method: MethodDeclaration): Boolean {
        val base = "net.minecraft.entity.Entity"
        if (method.nameAsString != "getName" || method.parameters.isNotEmpty() || !method.isPublic ||
            method.isStatic || base !in type.sdkAncestors || renames.method("$base#getCommandSenderName()") != "getName") return false
        val getter = target.visibleMethod(base, "getName", "()") ?: return false
        if (getter.isStatic || getter.isFinal || getter.desc != "()Ljava/lang/String;") return false
        val hierarchy = listOf(type) + type.modAncestors.mapNotNull { modTypes[it] }
        if (hierarchy.any { "getCommandSenderName()" in it.declared || "func_70005_c_()" in it.declared }) return false
        val decl = type.decl as? TypeDeclaration<*> ?: return false
        val returned = method.body.orElse(null)?.statements?.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt
            ?: return false
        fun property(expr: Expression?): String? = when (expr) {
            is FieldAccessExpr -> if (expr.scope is ThisExpr) expr.nameAsString else null
            is NameExpr -> expr.nameAsString
            else -> null
        }
        val name = property(returned.expression.orElse(null)) ?: return false
        val field = decl.fields.filter { !it.isStatic }.flatMap { it.variables }.singleOrNull { it.nameAsString == name } ?: return false
        if (runCatching { desc(field.type.resolve()) }.getOrNull() != "Ljava/lang/String;") return false
        return decl.methods.any { setter ->
            if (setter.nameAsString != "setName" || !setter.isPublic || setter.isStatic || !setter.type.isVoidType ||
                setter.parameters.size != 1 || runCatching { paramDesc(setter.resolve()) }.getOrNull() != "(Ljava/lang/String;)") return@any false
            val stmt = setter.body.orElse(null)?.statements?.singleOrNull() as? ExpressionStmt ?: return@any false
            val assignment = stmt.expression as? AssignExpr ?: return@any false
            val parameter = setter.getParameter(0).nameAsString
            assignment.operator == AssignExpr.Operator.ASSIGN && property(assignment.target) == name &&
                (assignment.target !is NameExpr || parameter != name) && (assignment.value as? NameExpr)?.nameAsString == parameter
        }
    }

    private val traceUnresolved = System.getProperty("modporter.legacy.traceUnresolved") == "true"

    /** A reference the solver could not type is left as written; the trace names it for diagnosis. */
    private fun unresolvedAt(unit: Unit, node: Node, error: Throwable) {
        unresolved++
        if (traceUnresolved) System.err.println("modporter_unresolved ${where(unit, node)}: ${node.toString().lineSequence().first().take(120)} " +
            "(${error.javaClass.simpleName}: ${error.message?.lineSequence()?.firstOrNull()?.take(160)})")
    }

    private fun failure(message: String, error: Throwable) {
        unresolved++
        errors += "$message (${error.javaClass.simpleName}: ${error.message?.lineSequence()?.firstOrNull()?.take(160)})"
    }

    // ---- naming ---------------------------------------------------------------------------------------------

    private fun binaryName(decl: ResolvedReferenceTypeDeclaration): String {
        val pkg = decl.packageName
        val cls = decl.className.replace('.', '$')
        return if (pkg.isEmpty()) cls else "$pkg.$cls"
    }

    private fun desc(type: ResolvedType): String = when {
        type.isPrimitive -> LegacyApiRules.descriptor(type.asPrimitive().describe())
        type.isVoid -> "V"
        type.isArray -> "[" + desc(type.asArrayType().componentType)
        type.isReferenceType -> "L" + binaryName(type.asReferenceType().typeDeclaration.get()).replace('.', '/') + ";"
        type.isTypeVariable || type.isWildcard -> desc(type.erasure()).takeIf { !type.erasure().isTypeVariable }
            ?: "Ljava/lang/Object;"
        else -> "Ljava/lang/Object;"
    }

    private fun paramDesc(method: ResolvedMethodLikeDeclaration) =
        "(" + (0 until method.numberOfParams).joinToString("") { desc(method.getParam(it).type) } + ")"

    /** The target binary name of a source SDK type, `$C` expanded. */
    private fun mapType(name: String): String {
        rules.types[name]?.let { return expand(it) }
        val outer = name.substringBefore('$')
        if (outer != name) rules.types[outer]?.let { return expand(it) + name.substring(outer.length) }
        for ((old, new) in rules.packages) if (name.startsWith(old)) return new + name.removePrefix(old)
        return name
    }

    private fun mapDesc(desc: String) = Regex("L([^;]+);").replace(desc) {
        "L" + mapType(it.groupValues[1].replace('/', '.')).replace('.', '/') + ";"
    }

    private fun isCompat(name: String) = name.startsWith("$compat.")

    private fun expand(text: String): String {
        Regex("\\\$C\\.([A-Z]\\w*)").findAll(text).forEach { compatUsed += it.groupValues[1] }
        return text.replace("\$C", compat)
    }

    private fun canonical(binary: String) = binary.replace('$', '.')

    // ---- analysis -------------------------------------------------------------------------------------------

    private fun analyze(unit: Unit) {
        planImportedNames(unit)
        for (literal in unit.cu.findAll(StringLiteralExpr::class.java)) {
            val target = LegacyMinecraftVersionPins.replacement(literal) ?: continue
            edits += Edit(unit.file, line(literal), "forge1710-189-minecraft-version", literal.value, target)
            unit.exprPlans += Plan(literal, depth(literal)) { literal.setValue(target) }
        }
        for (expr in unit.cu.findAll(NameExpr::class.java)) planTypeScope(unit, expr)
        for (expr in unit.cu.findAll(FieldAccessExpr::class.java)) planQualifiedType(unit, expr)
        for (stmt in unit.cu.findAll(SwitchStmt::class.java)) planSwitch(unit, stmt)
        for (stmt in unit.cu.findAll(ForEachStmt::class.java)) planTypedIterable(unit, stmt)
        for (stmt in unit.cu.findAll(SwitchStmt::class.java)) planSwitchScopes(unit, stmt)
        for (expr in unit.cu.findAll(BinaryExpr::class.java)) planConcatenation(unit, expr)
        for (type in unit.cu.findAll(ClassOrInterfaceType::class.java)) planType(unit, type)
        for (call in unit.cu.findAll(MethodCallExpr::class.java)) planCall(unit, call)
        for (reference in unit.cu.findAll(MethodReferenceExpr::class.java)) planSrgReference(unit, reference)
        for (expr in unit.cu.findAll(FieldAccessExpr::class.java)) planField(unit, expr, expr.nameAsString, expr.scope)
        for (expr in unit.cu.findAll(NameExpr::class.java)) planField(unit, expr, expr.nameAsString, null)
        for (assignment in unit.cu.findAll(AssignExpr::class.java)) planAssignmentAdapter(unit, assignment)
        for (expr in unit.cu.findAll(ObjectCreationExpr::class.java)) planNew(unit, expr)
        for (stmt in unit.cu.findAll(ExplicitConstructorInvocationStmt::class.java)) checkSuperConstructor(unit, stmt)
        for (decl in unit.cu.findAll(ClassOrInterfaceDeclaration::class.java)) checkImplicitSuperConstructor(unit, decl)
        for (method in unit.cu.findAll(MethodDeclaration::class.java)) {
            planCommandComparison(unit, method)
            planPrivateLifecycleAnnotation(unit, method)
            planPlayerArmorEvent(unit, method)
            planEmptyArmorIcons(unit, method)
            planArmorDisplayDefault(unit, method)
            planOverride(unit, method)
        }
        for (local in unit.cu.findAll(VariableDeclarator::class.java)) {
            planConfigChildren(unit, local)
            planGenericSdkResult(unit, local)
        }
        for (method in unit.cu.findAll(MethodDeclaration::class.java)) planErasedOverride(unit, method)
        for (type in unit.cu.findAll(ClassOrInterfaceType::class.java)) planLostTypeArguments(unit, type)
    }

    // A raw source ConfigElement could assign getChildElements() to an unrelated List<T>.
    // Only change a local receiving this precise SDK result. Keep its initializer and every use.
    /** The source SDK exposed raw lists. If the target field now promises a subtype of the
     * loop variable, the unchecked List<Super> cast is both redundant and illegal. */
    private fun planTypedIterable(unit: Unit, loop: ForEachStmt) {
        val cast = loop.iterable as? CastExpr ?: return
        val field = cast.expression as? FieldAccessExpr ?: return
        val declaration = runCatching { field.resolve().asField() }.getOrNull() ?: return
        val owner = runCatching { binaryName(declaration.declaringType().asReferenceType()) }.getOrNull() ?: return
        val old = source.findField(owner,field.nameAsString) ?: return
        if (old.desc != "Ljava/util/List;" || old.signature != null) return
        val to = target.visibleField(mapType(owner),field.nameAsString) ?: return
        val signature = to.signature ?: return
        val concrete = Regex("""Ljava/util/List<L([a-zA-Z0-9_/]+);>;""").matchEntire(signature)
            ?.groupValues?.get(1)?.replace('/','.') ?: return
        val written = runCatching { cast.type.resolve().asReferenceType() }.getOrNull() ?: return
        if (written.qualifiedName !in setOf("java.util.List", "java.util.ArrayList")) return
        val element = written.typeParametersValues().singleOrNull()?.takeIf { it.isReferenceType }
            ?.asReferenceType()?.qualifiedName ?: return
        val variable = loop.variable.variables.singleOrNull() ?: return
        val bound = runCatching { variable.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return
        if (bound != element || !target.isSubtype(concrete,mapType(bound))) return
        unit.exprPlans += Plan(cast,depth(cast)) { cast.replace(cast.expression.clone()) }
        edits += Edit(unit.file,line(cast),"forge1710-189-typed-iterable",cast.typeAsString,signature)
    }

    private fun planGenericSdkResult(unit: Unit, local: VariableDeclarator) {
        val call = local.initializer.orElse(null) as? MethodCallExpr ?: return
        if (call.nameAsString !in setOf("getEffects","getEnchantments")) return
        val method = runCatching { call.resolve() }.getOrNull() ?: return
        val owner = runCatching { binaryName(method.declaringType()) }.getOrNull() ?: return
        val expected = when (owner + "#" + method.name) {
            "net.minecraft.item.ItemPotion#getEffects" -> "java.util.List<net.minecraft.potion.PotionEffect>"
            "net.minecraft.enchantment.EnchantmentHelper#getEnchantments" -> "java.util.Map<java.lang.Integer, java.lang.Integer>"
            else -> return
        }
        val type = local.type as? ClassOrInterfaceType ?: return
        val container = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return
        if (container != expected.substringBefore('<') || type.typeArguments.isEmpty ||
            (local.parentNode.orElse(null) as? VariableDeclarationExpr)?.variables?.size != 1) return
        val signature = target.visibleMethod(owner, method.name, paramDesc(method))?.signature ?: return
        val actual = signature.substringAfter(')')
        if (actual != "Ljava/util/List<Lnet/minecraft/potion/PotionEffect;>;" &&
            actual != "Ljava/util/Map<Ljava/lang/Integer;Ljava/lang/Integer;>;") return
        val old = type.toString()
        unit.declPlans += { local.setType(StaticJavaParser.parseClassOrInterfaceType(expected)) }
        edits += Edit(unit.file, line(type), "forge1710-189-generic-sdk-return", old, expected)
    }

    private fun planConfigChildren(unit: Unit, local: VariableDeclarator) {
        val call = local.initializer.orElse(null) as? MethodCallExpr ?: return
        if (call.nameAsString != "getChildElements" || call.arguments.isNotEmpty()) return
        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return
        if (declaration.variables.size != 1) return
        val list = local.type as? ClassOrInterfaceType ?: return
        val element = list.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return
        val receiver = call.scope.orElse(null) as? ObjectCreationExpr ?: return
        val owner = runCatching { receiver.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return
        if (owner != "net.minecraftforge.common.config.ConfigElement" || receiver.type.typeArguments.isPresent) return
        val before = source.visibleMethod(owner, call.nameAsString, "()") ?: return
        if (before.desc != "()Ljava/util/List;") return
        val result = target.visibleMethod(owner, call.nameAsString, "()") ?: return
        val targetElement = "net.minecraftforge.fml.client.config.IConfigElement"
        if (result.signature != "()Ljava/util/List<L" + targetElement.replace('.', '/') + ";>;") return
        if (runCatching { list.resolve().asReferenceType().qualifiedName }.getOrNull() != "java.util.List") return
        val old = runCatching { element.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return
        if (mapType(old) == targetElement || old !in modTypes) return
        unit.declPlans += { local.setType(StaticJavaParser.parseClassOrInterfaceType("java.util.List<$targetElement>")) }
        edits += Edit(unit.file, line(element), "forge1710-189-config-children", old, targetElement)
    }

    // Rendering can observe a newly equipped stack before its first armor tick.
    // Reuse a proven initial value in display expressions, without writing client state.
    private fun planArmorDisplayDefault(unit: Unit, method: MethodDeclaration) {
        if (method.typeAsString !in setOf("String", "java.lang.String") || method.parameters.size != 1 ||
            method.isStatic || !method.body.isPresent) return
        val type = modTypes[enclosingType(method)] ?: return
        if ("net.minecraft.item.ItemArmor" !in type.sdkAncestors ||
            runCatching { paramDesc(method.resolve()) }.getOrNull() != "(Lnet/minecraft/item/ItemStack;)") return
        val owner = type.decl as? TypeDeclaration<*> ?: return
        val tick = owner.methods.singleOrNull { it.nameAsString == "onArmorTick" && !it.isStatic &&
            runCatching { paramDesc(it.resolve()) }.getOrNull() ==
                "(Lnet/minecraft/world/World;Lnet/minecraft/entity/player/EntityPlayer;Lnet/minecraft/item/ItemStack;)" } ?: return
        val first = (tick.body.orElse(null)?.statements?.firstOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr ?: return
        if (first.scope.isPresent || first.arguments.singleOrNull()?.toString() != tick.getParameter(2).nameAsString) return
        val initializer = owner.methods.singleOrNull { it.isPrivate && it.type.isVoidType && it.nameAsString == first.nameAsString &&
            runCatching { paramDesc(it.resolve()) }.getOrNull() == "(Lnet/minecraft/item/ItemStack;)" } ?: return
        val stack = method.getParameter(0).nameAsString
        for (test in method.findAll(com.github.javaparser.ast.expr.ConditionalExpr::class.java)) {
            val read = test.condition as? MethodCallExpr ?: continue
            if (read.nameAsString != "getBoolean" || read.scope.orElse(null)?.toString() != "$stack.stackTagCompound") continue
            val key = read.arguments.singleOrNull() as? StringLiteralExpr ?: continue
            val value = initialStackBoolean(initializer, key) ?: continue
            val guarded = "($stack.getTagCompound() == null || !$stack.getTagCompound().hasKey($key) ? " +
                "$value : $stack.getTagCompound().getBoolean($key))"
            unit.declPlans += { test.setCondition(StaticJavaParser.parseExpression(guarded)) }
            edits += Edit(unit.file, line(test), "forge1710-189-initial-armor-display", read.toString(), guarded)
        }
    }

    // Only a proven empty source icon callback opts into the target material/slot model.
    private fun planEmptyArmorIcons(unit: Unit, method: MethodDeclaration) {
        if (method.nameAsString != "registerIcons" || method.parameters.size != 1 || method.isStatic ||
            method.body.orElse(null)?.statements?.isEmpty() != true) return
        val decl = method.parentNode.orElse(null) as? TypeDeclaration<*> ?: return
        val type = modTypes.values.firstOrNull { it.decl === decl } ?: return
        if ("net.minecraft.item.ItemArmor" !in type.sdkAncestors || decl.methods.any { it.nameAsString == "legacyEmptyArmorIcons" }) return
        if (runCatching { paramDesc(method.resolve()) }.getOrNull() != "(Lnet/minecraft/client/renderer/texture/IIconRegister;)") return
        unit.declPlans += {
            decl.addMember(StaticJavaParser.parseMethodDeclaration("public boolean legacyEmptyArmorIcons() { return true; }"))
        }
        edits += Edit(unit.file, line(method), "forge1710-189-untextured-armor", method.nameAsString, "legacyEmptyArmorIcons")
    }

    // The old EventBus discovered public methods only. FML lifecycle messages are not EventBus
    // events; making the method public would register an invalid signature on the target.
    private fun planPlayerArmorEvent(unit: Unit, method: MethodDeclaration) {
        if (method.parameters.size != 1 || method.getParameter(0).typeAsString.substringAfterLast('.') != "SetArmorModel") return
        val param = runCatching { method.getParameter(0).type.resolve().asReferenceType().qualifiedName }.getOrNull()
        if (param != "net.minecraftforge.client.event.RenderPlayerEvent.SetArmorModel") return
        if (method.annotations.none { a -> runCatching { a.resolve().qualifiedName }.getOrNull() ==
                "cpw.mods.fml.common.eventhandler.SubscribeEvent" }) return
        val decl = method.parentNode.orElse(null) as? TypeDeclaration<*> ?: return
        val hook = "modporterLegacyArmorLayer"
        if (decl.methods.any { it.nameAsString == hook }) {
            errors += "${where(unit,method)}: collision with armor event bridge"
            return
        }
        val owner = expand("\$C.LegacyRenderPasses")
        unit.declPlans += {
            val prefix = if (method.isStatic) "static " else ""
            val body = "@net.minecraftforge.fml.common.eventhandler.SubscribeEvent public " + prefix +
                "void " + hook + "(net.minecraftforge.client.event.RenderPlayerEvent.Pre event) { " +
                owner + ".attachArmor(event.renderer); }"
            decl.addMember(StaticJavaParser.parseMethodDeclaration(body))
        }
        edits += Edit(unit.file,line(method),"forge1710-189-armor-event",method.nameAsString,hook)
    }

    private fun planPrivateLifecycleAnnotation(unit: Unit, method: MethodDeclaration) {
        if (!method.isPrivate || method.parameters.size != 1) return
        val subscription = method.annotations.firstOrNull { annotation ->
            annotation.name.identifier == "SubscribeEvent" &&
                runCatching { annotation.resolve().qualifiedName }.getOrNull() == "cpw.mods.fml.common.eventhandler.SubscribeEvent"
        } ?: return
        val parameter = runCatching {
            binaryName(method.getParameter(0).type.resolve().asReferenceType().typeDeclaration.orElseThrow())
        }.getOrNull() ?: return
        if (!source.isSubtype(parameter, "cpw.mods.fml.common.event.FMLEvent")) return
        unit.declPlans += { subscription.remove() }
        edits += Edit(unit.file, line(subscription), "forge1710-189-inactive-lifecycle-subscription", subscription.toString(), "")
    }

    private fun typeParameterCount(index: LegacySdkIndex, binary: String): Int = index.classes[binary]?.signature?.let {
        runCatching { javassist.bytecode.SignatureAttribute.toClassSignature(it).parameters.size }.getOrDefault(0)
    } ?: 0

    /** A source SDK class whose type parameters the target class dropped (the Forge config elements). */
    private fun lostTypeParameters(binary: String): Boolean {
        val mapped = mapType(binary)
        return typeParameterCount(source, binary) > 0 && target.has(mapped) && typeParameterCount(target, mapped) == 0
    }

    /** Type arguments of a source SDK class the target no longer parameterizes are dropped. */
    private fun planLostTypeArguments(unit: Unit, type: ClassOrInterfaceType) {
        if (type.typeArguments.map { it.isEmpty() }.orElse(true)) return
        val binary = try {
            binaryName(type.resolve().asReferenceType().typeDeclaration.orElseThrow())
        } catch (e: Exception) {
            return
        }
        if (!source.has(binary) || !lostTypeParameters(binary)) return
        // Replaced rather than edited in place: the lexical printer cannot observe a removed type-argument list.
        unit.declPlans += {
            if (type.parentNode.isPresent) type.replace(fresh(type).also { it.removeTypeArguments() })
        }
        edits += Edit(unit.file, line(type), "forge1710-189-raw-type", binary, "type arguments dropped")
    }

    /**
     * An override of a method whose parameter was the type variable of a class the target no longer parameterizes
     * (DummyConfigElement.set(T)) takes the erasure, as the target method does, and casts it back for its body.
     */
    private fun planErasedOverride(unit: Unit, method: MethodDeclaration) {
        if (method.isStatic || method.isPrivate) return
        val type = enclosingType(method)?.let { modTypes[it] } ?: return
        val resolved = try { method.resolve() } catch (e: Exception) { return }
        val params = try { paramDesc(resolved) } catch (e: Exception) { return }
        val overridden = type.sdkAncestors.filter { lostTypeParameters(it) }.firstNotNullOfOrNull { up ->
            source.declaredMethods(up).firstOrNull { it.name == method.nameAsString && it.params == params && !it.isStatic && it.isVisible }
        } ?: return
        val generic = overridden.signature?.let {
            runCatching { javassist.bytecode.SignatureAttribute.toMethodSignature(it).parameterTypes }.getOrNull()
        } ?: return
        val erased = LegacyDerivedRules.split(params)
        if (generic.size != erased.size) return
        val indices = generic.indices.filter { i ->
            val declared = generic[i]
            val variable = declared is javassist.bytecode.SignatureAttribute.TypeVariable ||
                (declared as? javassist.bytecode.SignatureAttribute.ArrayType)?.componentType is javassist.bytecode.SignatureAttribute.TypeVariable
            val own = resolved.getParam(i).type
            variable && (own.isTypeVariable || own.isArray && own.asArrayType().componentType.isTypeVariable)
        }
        if (indices.isEmpty()) return
        val taken = method.findAll(VariableDeclarator::class.java).mapTo(HashSet()) { it.nameAsString }
        method.parameters.forEach { taken += it.nameAsString }
        unit.declPlans += {
            for (i in indices) {
                val parameter = method.parameters[i]
                val name = parameter.nameAsString
                val written = parameter.typeAsString
                var fresh = name + "Erased"
                var suffix = 2
                while (fresh in taken) fresh = name + "Erased" + suffix++
                taken += fresh
                parameter.setType(StaticJavaParser.parseType(LegacyDerivedRules.javaType(mapDesc(erased[i]))))
                parameter.setName(fresh)
                method.body.ifPresent {
                    it.statements.addFirst(StaticJavaParser.parseStatement("@SuppressWarnings(\"unchecked\") $written $name = ($written) $fresh;"))
                }
            }
        }
        edits += Edit(unit.file, line(method), "forge1710-189-erased-override", "${overridden.owner}#${overridden.name}$params", "erased parameters")
    }

    /**
     * Decompiled source declares a local again in a later case group of the same switch, where the original had a
     * block per group; javac rejects it in either version. The later declaration and its uses in its group get a
     * fresh name, unless a following group uses the name without declaring it.
     */
    private fun planSwitchScopes(unit: Unit, stmt: SwitchStmt) {
        fun declared(entry: com.github.javaparser.ast.stmt.SwitchEntry) = entry.statements.flatMap { statement ->
            ((statement as? ExpressionStmt)?.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr)
                ?.variables?.map { it.nameAsString }.orEmpty()
        }
        val callable = stmt.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
        val taken = (callable ?: stmt).findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
            .mapTo(HashSet()) { it.nameAsString }
        callable?.parameters?.forEach { taken += it.nameAsString }
        val seen = HashSet<String>()
        for ((index, entry) in stmt.entries.withIndex()) {
            for ((position, statement) in entry.statements.withIndex()) {
                val declaration = (statement as? ExpressionStmt)?.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr
                    ?: continue
                for (variable in declaration.variables) {
                    val name = variable.nameAsString
                    if (seen.add(name)) continue
                    val usedLater = stmt.entries.drop(index + 1).any { later ->
                        name !in declared(later) && later.findAll(NameExpr::class.java).any { it.nameAsString == name }
                    }
                    if (usedLater) continue
                    var suffix = 2
                    while ("$name$suffix" in taken) suffix++
                    val fresh = "$name$suffix"
                    taken += fresh
                    val uses = entry.statements.drop(position).flatMap { it.findAll(NameExpr::class.java) }
                        .filter { it.nameAsString == name }
                    unit.declPlans += {
                        variable.setName(fresh)
                        uses.forEach { it.setName(fresh) }
                    }
                    edits += Edit(unit.file, line(variable), "forge1710-189-switch-scope", name, fresh)
                }
            }
        }
    }

    /**
     * A target SDK class that binds a generic superclass's type parameter (a renderer of one entity class) reaches
     * the source signature only through a compiler bridge; an override with the source parameter types would clash
     * with it. The override takes the bound parameter types and so overrides the bound method.
     */
    /** A source override of [generic], a method whose parameter types the target superclass [base] binds. */
    /** Whether code at [node] may use a protected target member of [owner]: within a subclass body, nested ones included. */
    private fun protectedAccessible(node: Node, owner: String): Boolean {
        var decl = node.findAncestor(TypeDeclaration::class.java).orElse(null)
        while (decl != null) {
            val name = try { binaryName(decl.resolve()) } catch (e: Exception) { null }
            val type = name?.let { modTypes[it] }
            if (type != null && type.sdkAncestors.any { target.isSubtype(mapType(it), owner) }) return true
            decl = decl.findAncestor(TypeDeclaration::class.java).orElse(null)
        }
        return false
    }

    private class Binding(val base: String, val generic: LegacySdkIndex.Member, val to: List<String>) {
        val from = LegacyDerivedRules.split(generic.params)
    }

    private fun binding(modType: ModType?, name: String, params: String): Binding? {
        val base = generateSequence(modType?.superName) { modTypes[it]?.superName }.firstOrNull { source.has(it) } ?: return null
        val mappedBase = mapType(base)
        val erased = mapDesc(params)
        val generic = target.ancestors(mappedBase).firstNotNullOfOrNull { up ->
            target.declaredMethods(up).firstOrNull {
                it.name == name && it.params == erased && it.flags and (BRIDGE or SYNTHETIC) == 0 && !it.isStatic
            }
        } ?: return null
        val to = target.boundParams(mappedBase, generic)
        val binding = Binding(base, generic, to)
        if (to == binding.from) return null
        return binding.takeIf { b -> b.to.indices.none { b.to[it] != b.from[it] && !b.to[it].startsWith("L") } }
    }

    private fun planBridgedParameters(unit: Unit, method: MethodDeclaration, modType: ModType?, name: String, params: String) {
        val binding = binding(modType, name, params) ?: return
        if (modType != null && rendersOutsideBound(modType)) {
            planUnboundBase(unit, modType, binding)
            return
        }
        unit.declPlans += {
            binding.to.forEachIndexed { i, type ->
                if (type != binding.from[i]) method.parameters[i].setType(StaticJavaParser.parseType(LegacyDerivedRules.javaType(type)))
            }
        }
        edits += Edit(unit.file, line(method), "forge1710-189-bound-override", "$name${binding.generic.params}",
            name + binding.to.joinToString("", "(", ")"))
    }

    private val outsideBound = HashMap<String, Boolean>()

    /**
     * Whether a mod class overrides bridged methods for objects outside the type its SDK superclass binds (a
     * renderer extending a vanilla one for another entity class): the target's bridge would reject those objects.
     */
    private fun rendersOutsideBound(modType: ModType): Boolean = outsideBound.getOrPut(modType.name) {
        val decl = modType.decl as? ClassOrInterfaceDeclaration ?: return@getOrPut false
        decl.methods.any { method ->
            val params = try { paramDesc(method.resolve()) } catch (e: Exception) { return@any false }
            val binding = binding(modType, method.nameAsString, params) ?: return@any false
            binding.to.indices.filter { binding.to[it] != binding.from[it] }.any { i ->
                val parameter = method.parameters.getOrNull(i)?.nameAsString
                val bound = LegacyDerivedRules.javaType(binding.to[i])
                method.findAll(CastExpr::class.java).any { cast ->
                    (cast.expression as? NameExpr)?.nameAsString == parameter && castsOutside(cast, bound)
                }
            }
        }
    }

    private fun castsOutside(cast: CastExpr, bound: String): Boolean {
        val name = try {
            binaryName(cast.type.resolve().asReferenceType().typeDeclaration.get())
        } catch (e: Exception) {
            return false
        }
        modTypes[name]?.let { mod -> return mod.sdkAncestors.none { mapType(it) == bound } }
        if (!source.has(name)) return false
        val mapped = mapType(name)
        return !target.isSubtype(mapped, bound) && !target.isSubtype(bound, mapped)
    }

    private val unboundBases = HashSet<String>()

    /**
     * A mod class that extends an SDK class only to replace what it draws, for objects outside the type that class
     * binds, extends the generic ancestor instead, bound to the source parameter type. Only where it overrides
     * every method the skipped classes declare, so it inherits nothing from them either way.
     */
    private fun planUnboundBase(unit: Unit, modType: ModType, binding: Binding) {
        if (!unboundBases.add(modType.name)) return
        val decl = modType.decl as ClassOrInterfaceDeclaration
        val generic = binding.generic.owner.takeIf { target.classes[it]?.isInterface == false && it != mapType(binding.base) }
        val skipped = source.ancestors(binding.base).filter { source.classes[it]?.isInterface == false }
            .takeWhile { mapType(it) != generic }
        val inherited = skipped.flatMap { source.declaredMethods(it) }.filter {
            !it.isPrivate && !it.isStatic && it.name != "<init>" && it.name != "<clinit>" &&
                it.flags and (BRIDGE or SYNTHETIC) == 0 && "${it.name}/${argumentCount(it.desc)}" !in modType.declaredNames
        }
        if (generic == null || inherited.isNotEmpty()) {
            errors += "${rel(unit.file)}: ${modType.name} extends ${binding.base} for objects outside its bound type" +
                inherited.joinToString(prefix = " and inherits ") { it.owner + "#" + it.name + it.desc }
            return
        }
        val index = binding.to.indices.first { binding.to[it] != binding.from[it] }
        val argument = LegacyDerivedRules.javaType(binding.from[index])
        val base = canonical(generic)
        unit.declPlans += {
            decl.extendedTypes[0] = StaticJavaParser.parseClassOrInterfaceType("$base<$argument>")
        }
        edits += Edit(unit.file, line(decl), "forge1710-189-unbound-base", binding.base, "$base<$argument>")
    }

    private fun line(node: Node) = node.begin.map { it.line }.orElse(0)
    private fun where(unit: Unit, node: Node) = "${rel(unit.file)}:${line(node)}"

    private fun depth(node: Node): Int {
        var depth = 0
        var current = node.parentNode.orElse(null)
        while (current != null) { depth++; current = current.parentNode.orElse(null) }
        return depth
    }

    private fun planType(unit: Unit, type: ClassOrInterfaceType) {
        val parent = type.parentNode.orElse(null)
        if (parent is ClassOrInterfaceType && parent.scope.orElse(null) === type) return
        val resolved = try { type.resolve() } catch (e: Exception) { return }
        if (!resolved.isReferenceType) return
        val name = binaryName(resolved.asReferenceType().typeDeclaration.orElse(null) ?: return)
        if (!source.has(name)) return
        val declaration = type.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
        val compatibleBase = rules.superclasses[name]
        if (compatibleBase != null && declaration?.extendedTypes?.any { it === type } == true) {
            unit.typePlans += type to expand(compatibleBase)
            return
        }
        val mapped = mapType(name)
        if (mapped == name) {
            if (!target.has(name)) errors += "${where(unit, type)}: source SDK type $name has no target type or rule"
            return
        }
        val first = generateSequence(type) { it.scope.orElse(null) }.last().nameAsString
        val imported = unit.cu.imports.any { !it.isStatic && !it.isAsterisk && it.name.identifier == first }
        if (imported && first !in unit.simpleRenames &&
            name.substringAfterLast('$').substringAfterLast('.') == mapped.substringAfterLast('$').substringAfterLast('.')) {
            return // the rewritten import carries it
        }
        unit.typePlans += type to mapped
    }

    /**
     * Imported source types, explicit or by wildcard, whose target type can be written by simple name, and those
     * whose simple name changes (their references are rewritten with the import).
     */
    private fun planImportedNames(unit: Unit) {
        val cu = unit.cu
        val ownPackage = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        unit.tokens = Regex("""[A-Za-z_$][\w$]*""").findAll(print(cu)).map { it.value }.toSet()
        val declared = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            modTypes.keys.filter { it.substringBeforeLast('.') == ownPackage && '$' !in it }.map { it.substringAfterLast('.') }
        val provided = HashMap<String, MutableSet<String>>() // simple -> target canonical names imports provide
        val mappedImports = LinkedHashMap<String, String>()   // old binary -> target binary, imported source types
        for (import in cu.imports) {
            if (import.isStatic) continue
            val candidates = if (import.isAsterisk) {
                source.classes.keys.filter { it.substringBeforeLast('.') == import.nameAsString && '$' !in it &&
                    it.substringAfterLast('.') in unit.tokens }
            } else listOfNotNull(binaryOf(import.nameAsString))
            if (import.isAsterisk && candidates.isEmpty()) continue
            if (candidates.isEmpty()) {
                provided.getOrPut(import.name.identifier) { HashSet() } += import.nameAsString
                continue
            }
            for (binary in candidates) {
                val mapped = mapType(binary)
                mappedImports[binary] = mapped
                provided.getOrPut(canonical(mapped).substringAfterLast('.')) { HashSet() } += canonical(mapped)
            }
        }
        for ((binary, mapped) in mappedImports) {
            if ('$' in binary) continue
            val canonicalName = canonical(mapped)
            val newSimple = canonicalName.substringAfterLast('.')
            val oldSimple = binary.substringAfterLast('.')
            val clash = newSimple in declared && "$ownPackage.$newSimple" != canonicalName ||
                provided[newSimple].orEmpty().any { it != canonicalName }
            if (!clash) unit.simpleUsable += canonicalName
            if (oldSimple != newSimple) unit.simpleRenames[oldSimple] = canonicalName
        }
    }

    /** A static member scope that names an imported source type whose simple name changes. */
    private fun planTypeScope(unit: Unit, expr: NameExpr) {
        val canonicalName = unit.simpleRenames[expr.nameAsString] ?: return
        val parent = expr.parentNode.orElse(null)
        val scope = parent is FieldAccessExpr && parent.scope === expr ||
            parent is MethodCallExpr && parent.scope.orElse(null) === expr ||
            parent is com.github.javaparser.ast.expr.MethodReferenceExpr && parent.scope === expr
        if (!scope) return
        if (runCatching { expr.resolve() }.isSuccess) return // a variable that shares the name
        unit.exprPlans += Plan(expr, depth(expr)) {
            if (canonicalName in unit.simpleUsable) expr.setName(canonicalName.substringAfterLast('.'))
            else expr.replace(StaticJavaParser.parseExpression<Expression>(canonicalName))
        }
    }

    /** A fully qualified source type written as an expression scope, such as `cpw.mods.fml.relauncher.Side.CLIENT`. */
    private fun planQualifiedType(unit: Unit, expr: FieldAccessExpr) {
        val text = expr.toString()
        if (!text.matches(Regex("[a-z_][\\w]*(\\.[\\w]+)+"))) return
        val binary = binaryOf(text) ?: return
        val parent = expr.parentNode.orElse(null)
        // The longest qualified type name decides (`a.b.Outer.Inner`, not `a.b.Outer`).
        if (parent is FieldAccessExpr && parent.scope === expr && binaryOf(parent.toString()) != null) return
        val scope = parent is FieldAccessExpr && parent.scope === expr ||
            parent is MethodCallExpr && parent.scope.orElse(null) === expr ||
            parent is com.github.javaparser.ast.expr.MethodReferenceExpr && parent.scope === expr
        if (!scope) return
        val mapped = mapType(binary)
        if (mapped == binary) return
        if (runCatching { expr.resolve() }.isSuccess) return // a field chain, not a type name
        unit.exprPlans += Plan(expr, depth(expr)) {
            expr.replace(StaticJavaParser.parseExpression<Expression>(canonical(mapped)))
        }
        edits += Edit(unit.file, line(expr), "forge1710-189-type", text, canonical(mapped))
    }

    private fun receiverType(scope: Expression?): String? {
        if (scope == null) return null
        return try {
            val type = scope.calculateResolvedType()
            if (type.isReferenceType) binaryName(type.asReferenceType().typeDeclaration.get()) else null
        } catch (e: Exception) { null }
    }

    /** The enclosing mod type that supplies an implicit receiver for a member of [owner]. */
    private fun implicitReceiver(node: Node, owner: String): Pair<String?, Expression>? {
        var current: Node? = node.parentNode.orElse(null)
        var innermost = true
        while (current != null) {
            val here = current
            if (here is ObjectCreationExpr && here.anonymousClassBody.isPresent) {
                val base = runCatching { binaryName(here.type.resolve().asReferenceType().typeDeclaration.get()) }.getOrNull()
                if (base != null && inherits(base, owner)) return null to ThisExpr()
                innermost = false
            }
            if (here is TypeDeclaration<*>) {
                val name = runCatching { binaryName(here.resolve()) }.getOrNull()
                if (name != null && inherits(name, owner)) {
                    return name to if (innermost) ThisExpr() else ThisExpr(Name(here.nameAsString))
                }
                if (here.isStatic || here is ClassOrInterfaceDeclaration && here.isInterface) return null
                innermost = false
            }
            current = here.parentNode.orElse(null)
        }
        return null
    }

    private fun inherits(type: String, owner: String): Boolean {
        if (type == owner) return true
        modTypes[type]?.let { return owner in it.sdkAncestors || owner in it.modAncestors }
        return source.isSubtype(type, owner)
    }

    /** The receiver is a mod class whose compatibility superclass, replacing [owner] or a subclass of it, declares [signature]. */
    private fun compatReceiver(call: MethodCallExpr, scope: Expression?, owner: String, signature: String): Boolean {
        val name = when (scope) {
            null -> implicitReceiver(call, owner)?.first
            is ThisExpr -> if (scope.typeName.isPresent) null else enclosingType(call)
            is SuperExpr -> if (scope.typeName.isPresent) null else enclosingType(call)
            else -> receiverType(scope)
        } ?: return false
        val type = modTypes[name] ?: return false
        val base = compatBase(type) ?: return false
        val replaced = replacedBase(type) ?: return false
        // Protected members are reachable through this, super or an implicit receiver; other receivers need public ones.
        val inherited = scope == null || scope is ThisExpr || scope is SuperExpr
        return (replaced == owner || source.isSubtype(replaced, owner)) && signature in compatDeclares(base, !inherited)
    }

    private fun isModReceiver(node: Node, scope: Expression?, owner: String): Boolean {
        if (scope == null) return implicitReceiver(node, owner)?.first?.let { it in modTypes } ?: false
        if (scope is ThisExpr) return true
        if (scope is SuperExpr) return false
        return receiverType(scope)?.let { it in modTypes } ?: false
    }

    private fun sourceOverrideOwner(ancestors: Collection<String>, name: String, params: String): String? =
        ancestors.firstOrNull { owner ->
            source.declaredMethods(owner).any { it.name == name && it.params == params && !it.isStatic && it.isVisible }
        }

    private val srgMethodName = Regex("""func_\d+_[a-zA-Z_]+""")

    private fun srgOverrideName(owner: String, name: String, params: String): String? {
        if (!srgMethodName.matches(name)) return null
        val key = "$owner#$name$params"
        if (rules.override(key) != null) return null
        val renamed = renames.method(key) ?: return null
        return renamed.takeIf { target.visibleMethod(mapType(owner), it, mapDesc(params))?.isStatic == false }
    }

    private fun planSrgReference(unit: Unit, reference: MethodReferenceExpr) {
        if (!srgMethodName.matches(reference.identifier)) return
        val method = runCatching { reference.resolve() }.getOrNull() ?: return
        if (method.isStatic) return
        val owner = runCatching { binaryName(method.declaringType()) }.getOrNull() ?: return
        val params = runCatching { paramDesc(method) }.getOrNull() ?: return
        val sdk = if (source.has(owner)) owner else
            sourceOverrideOwner(modTypes[owner]?.sdkAncestors.orEmpty(), method.name, params) ?: return
        val name = srgOverrideName(sdk, method.name, params) ?: return
        unit.exprPlans += Plan(reference, depth(reference)) { reference.setIdentifier(name) }
    }

    // Both source overloads share a prefix and a varargs tail. JavaParser can report them as
    // ambiguous even when javac selects the String modId overload. Keep overload selection in javac.
    private fun planBlockRegistration(unit: Unit, call: MethodCallExpr): Boolean {
        if (call.nameAsString != "registerBlock" || call.arguments.size < 4) return false
        val owner = "cpw.mods.fml.common.registry.GameRegistry"
        if (source.declaredMethods(owner).none { it.isStatic && it.name == call.nameAsString &&
                    it.params == "(Lnet/minecraft/block/Block;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)" }) return false
        val scope = call.scope.orElse(null)
        val method = runCatching { call.resolve() }.getOrNull()
        if (method != null) {
            if (!method.isStatic || runCatching { method.declaringType().qualifiedName }.getOrNull() != owner) return false
        } else {
            if (scope == null) return false
            val simple = owner.substringAfterLast('.')
            if (scope.toString() != owner && (scope !is NameExpr || scope.nameAsString != simple ||
                    unit.cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == owner })) return false
            val first = scope.toString().substringBefore('.')
            if (unit.cu.findAll(VariableDeclarator::class.java).any { it.nameAsString == first } ||
                unit.cu.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString == first } ||
                unit.cu.findAll(TypeDeclaration::class.java).any { it.nameAsString == first }) return false
        }
        if (scope != null && (scope.toString() !in setOf(owner, owner.substringAfterLast('.')) ||
                scope is NameExpr && runCatching { scope.resolve().let { it.isField || it.isVariable || it.isParameter } }.getOrDefault(false))) {
            errors += "${where(unit, call)}: cannot discard the receiver of a static registry call"
            return true
        }
        val targetName = expand("\$C.LegacyRegistry")
        unit.exprPlans += Plan(call, depth(call)) {
            call.setScope(StaticJavaParser.parseExpression<Expression>(targetName))
        }
        edits += Edit(unit.file, line(call), "forge1710-189-block-registration", owner, targetName)
        return true
    }

    // Transport's 7.2 missing-mappings handler removes the translation prefix for pipe items.
    // Forge invokes that handler for saves, but never for lookups from third-party recipes.
    private fun planTransportLookup(unit: Unit, call: MethodCallExpr): Boolean {
        val module = (call.arguments[0] as? StringLiteralExpr)?.asString() ?: return false
        val key = (call.arguments[1] as? StringLiteralExpr)?.asString() ?: return false
        val family = "buildcraft.BuildCraftTransport"
        val prefix = "item.buildcraftPipe."
        if (!key.startsWith(prefix) || key.length == prefix.length ||
            target.visibleMethod(family, "remap", "(Lnet/minecraftforge/fml/common/event/FMLMissingMappingsEvent;)") == null
        ) return false
        val suffix = key.removePrefix(prefix)
        val fields = listOf(source, target).map { sdk ->
            if (sdk.classes[family]?.modId != module) return false
            sdk.declaredFields(family).singleOrNull {
                it.isStatic && it.isVisible && it.desc == "Lnet/minecraft/item/Item;" && it.name.lowercase() == suffix
            }?.name ?: return false
        }
        if (fields[0] != fields[1]) return false
        val mapped = key.removePrefix("item.")
        unit.exprPlans += Plan(call, depth(call)) { call.setArgument(1, StringLiteralExpr(mapped)) }
        edits += Edit(unit.file, line(call), "forge1710-189-transport-registry-key", key, mapped)
        return true
    }

    private fun planCall(unit: Unit, call: MethodCallExpr) {
        if (planBlockRegistration(unit, call)) return
        val method = try { call.resolve() } catch (e: Exception) { unresolvedAt(unit, call, e); return }
        if (planBytecodeLink(unit, call, method)) return
        if (call.nameAsString == "getMemberStack" && call.arguments.size == 2 &&
            runCatching { method.declaringType().qualifiedName }.getOrNull() == "forestry.api.genetics.ISpeciesRoot") {
            val ordinal = call.arguments[1] as? MethodCallExpr
            val species = ordinal?.scope?.orElse(null)
            if (ordinal?.nameAsString == "ordinal" && ordinal.arguments.isEmpty() && species != null &&
                receiverType(species)?.let { target.isSubtype(it,"forestry.api.genetics.ISpeciesType") } == true) {
                unit.exprPlans += Plan(call, depth(call)) { call.setArgument(1, ordinal.scope.get().clone()) }
                edits += Edit(unit.file,line(call),"forge1710-189-enum-argument",ordinal.toString(),species.toString())
                return
            }
        }
        planArgumentAdapters(unit, call, call.arguments, method)
        val owner = runCatching { binaryName(method.declaringType()) }.getOrNull() ?: return
        val params = try { paramDesc(method) } catch (e: Exception) { unresolved++; return }
        // Source automation could call Item.onItemUse without a player. A target item can
        // consult canPlayerEdit, so pass Forge's automation identity on the authoritative side.
        if (owner == "net.minecraft.item.Item" && method.name == "onItemUse" &&
            params == "(Lnet/minecraft/item/ItemStack;Lnet/minecraft/entity/player/EntityPlayer;Lnet/minecraft/world/World;IIIIFFF)" &&
            call.arguments[1].isNullLiteralExpr && call.scope.isPresent && !call.scope.get().isSuperExpr) {
            val tick = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            val queued = tick?.nameAsString == "updateEntity" && tick.parameters.isEmpty() &&
                call.parentNode.orElse(null) is com.github.javaparser.ast.stmt.ExpressionStmt &&
                modTypes.values.any { it.decl === tick.parentNode.orElse(null) && "net.minecraft.tileentity.TileEntity" in it.sdkAncestors }
            val action = if (queued) "queue" else "use"
            val rule = LegacyApiRules.Entry("call", owner, emptyMap(),
                "\$C.LegacyAutomation.$action(\$r, \$0, \$1, \$2, new net.minecraft.util.BlockPos(\$3, \$4, \$5), " +
                    "\$C.LegacyDirections.getOrientation(\$6), \$7, \$8, \$9)", 0)
            planTemplate(unit, call, rule, call.scope.get(), call.arguments.toList(), null, owner, false)
            return
        }
        if (owner == "cpw.mods.fml.common.registry.GameRegistry" && method.name == "findItem" &&
            params == "(Ljava/lang/String;Ljava/lang/String;)" && planTransportLookup(unit, call)) return
        if (owner == "cpw.mods.fml.common.registry.GameRegistry" && method.name == "findItemStack" &&
            params == "(Ljava/lang/String;Ljava/lang/String;I)" &&
            (call.arguments[0] as? StringLiteralExpr)?.asString() == "BuildCraft|Silicon") {
            // BuildCraft moved its named chipset stacks out of FML's custom-stack table.
            // Both libraries expose the same enumerable keys and stack factory.
            val family = "buildcraft.silicon.ItemRedstoneChipset\$Chipset"
            if (listOf(source,target).all { index ->
                index.visibleMethod(family,"getChipsetName","()")?.desc == "()Ljava/lang/String;" &&
                    index.visibleMethod(family,"getStack","()")?.desc == "()Lnet/minecraft/item/ItemStack;"
                }) {
                val rule = LegacyApiRules.Entry("call",owner,emptyMap(),"\$C.LegacyChipsets.find(\$0, \$1, \$2)",0)
                planTemplate(unit,call,rule,call.scope.orElse(null),call.arguments.toList(),null,owner,true)
                return
            }
        }
        if (owner == "java.lang.Class") planReflection(unit, call, method.name, rules.call("$owner#${method.name}$params", false) != null)
        if (owner == "java.lang.Enum" || owner == "java.lang.Object") {
            val receiver = receiverType(call.scope.orElse(null))
            if (receiver != null && source.has(receiver)) {
                rules.call("$receiver#${method.name}$params", false)?.let { rule ->
                    planTemplate(unit, call, rule, call.scope.orElse(null), call.arguments.toList(), null, receiver, false)
                }
            }
            return
        }
        stringifiedArgument(owner, method.name, params)?.let { index -> planStringArgument(unit, call, index) }
        val scope = call.scope.orElse(null)
        // A rule for the method's first declaration also covers SDK subclasses that redeclare it.
        val key = "$owner#${method.name}$params".let { exact ->
            if (rules.call(exact, scope is SuperExpr) != null || !source.has(owner)) exact
            else source.ancestors(owner).filter { up -> source.declaredMethods(up).any { it.name == method.name && it.params == params } }
                .map { "$it#${method.name}$params" }.firstOrNull { rules.call(it, scope is SuperExpr) != null } ?: exact
        }
        val rule = rules.call(key, scope is SuperExpr)
        if (!source.has(owner)) {
            // A mod that bundles its own source copy of a library API keeps that copy's shape (it is ported as mod code).
            if (rule?.flag("library") == true && owner !in modTypes) {
                val bridgedField = rule.flags["reflective-field"]
                if (bridgedField != null && unrelatedLookup(call, owner, bridgedField)) {
                    if (owner == "java.lang.Class") planReflection(unit, call, method.name, false)
                    return
                }
                planTemplate(unit, call, rule, scope, call.arguments.toList(), null, owner, method.isStatic)
                return
            }
            val mod = modTypes[owner] ?: return
            accidentalRenames["$owner#${method.name}$params"]?.let { fresh ->
                unit.exprPlans += Plan(call, depth(call)) { call.setName(fresh) }
                return
            }
            if (method.isStatic || method.accessSpecifier() == com.github.javaparser.ast.AccessSpecifier.PRIVATE) return
            val sdk = mod.libraryOverrides[method.name + params]
                ?: sourceOverrideOwner(mod.sdkAncestors, method.name, params) ?: return
            // As for overrides, a rule for the method's first declaration covers SDK subclasses that redeclare it.
            val ruled = mod.sdkAncestors.filter { up ->
                source.declaredMethods(up).any { it.name == method.name && it.params == params && !it.isStatic && it.isVisible }
            }.firstNotNullOfOrNull { rules.override("$it#${method.name}$params") }
            val renamed = (rules.override("$sdk#${method.name}$params") ?: ruled)?.flags?.get("rename")
                ?: srgOverrideName(sdk, method.name, params)
            if (renamed != null) {
                unit.exprPlans += Plan(call, depth(call)) { call.setName(renamed) }
            }
            return
        }
        // A compatibility superclass declares source members of the class it replaces; the mod class calls its own.
        if (!method.isStatic && compatReceiver(call, scope, owner, method.name + simpleParams(params))) return
        val modReceiver = !method.isStatic && isModReceiver(call, scope, owner)
        if (modReceiver) usedKeys += key
        rules.override(key)?.flags?.get("rename")?.let { renamed ->
            // A super call through a mod parent must invoke the retained source callback there.
            // Calling the target bridge instead would dispatch back into the child indefinitely.
            val parent = if (scope is SuperExpr && scope.typeName.isEmpty)
                enclosingType(call)?.let { modTypes[it]?.superName }?.let { modTypes[it] } else null
            val inheritsCallback = parent != null && rules.inherits.any { entry ->
                entry.kind == "inherit" && entry.flag("always") && entry.owner in parent.sdkAncestors &&
                    entry.key.substringAfter('#').substringBefore('(') == renamed &&
                    members(entry.body).any { memberName(it) == "$renamed/" + method.numberOfParams }
            }
            if (modReceiver || inheritsCallback) {
                unit.exprPlans += Plan(call, depth(call)) { call.setName(renamed) }
                return
            }
        }
        if (modReceiver && inheritedMember(owner, method.name, method.numberOfParams)) return
        if (rule != null) {
            planTemplate(unit, call, rule, scope, call.arguments.toList(), null, owner, method.isStatic)
            return
        }
        val mappedOwner = mapType(owner)
        if (isCompat(mappedOwner)) {
            requireExplicitCompatMember(unit, call, owner, key)
            return
        }
        val found = target.visibleMethod(mappedOwner, method.name, mapDesc(params))
        if (found != null) {
            if (scope is SuperExpr && "java.io.IOException" in found.exceptions &&
                source.findMethod(owner, method.name, params)?.exceptions?.contains("java.io.IOException") == false) {
                planCheckedSuperHelper(unit, call, params)
            }
            val before = runCatching { mapDesc("()" + desc(method.returnType)).substringAfter(')') }.getOrNull()
            val after = found.desc.substringAfter(')')
            if (before == null || returnFits(after, before) || acceptsWiderReturn(call, after)) return
            errors += "${where(unit, call)}: call $key now returns $after instead of $before"
            return
        }
        val renamed = renames.method(key)
        if (renamed != null && target.visibleMethod(mappedOwner, renamed, mapDesc(params)) != null) {
            unit.exprPlans += Plan(call, depth(call)) { call.setName(renamed) }
            edits += Edit(unit.file, line(call), "forge1710-189-srg-rename", method.name, renamed)
            return
        }
        val ret = runCatching { desc(method.returnType) }.getOrNull()
        val candidates = target.ancestors(mappedOwner).flatMap { target.declaredMethods(it) }
            .filter { it.name == method.name && it.isVisible && it.isStatic == method.isStatic }
            .distinctBy { it.params }
        widenedOverload(candidates, argumentDescs(call.arguments, params))?.let { chosen ->
            val before = ret?.let { mapDesc("()$it").substringAfter(')') }
            val after = chosen.desc.substringAfter(')')
            if (before == null || returnFits(after, before) || acceptsWiderReturn(call, after)) {
                edits += Edit(unit.file, line(call), "forge1710-189-widened-overload", key, "$mappedOwner#${chosen.name}${chosen.desc}")
                return
            }
        }
        if (ret != null) derived.call(owner, mappedOwner, method.name, params, ret, method.isStatic, renamed)?.let { rule ->
            planTemplate(unit, call, rule, scope, call.arguments.toList(), null, owner, method.isStatic)
            return
        }
        errors += "${where(unit, call)}: no target member or rule for call $key"
    }

    /**
     * Reflective references to SDK and paired library classes by name follow the typed ones: `Class.forName("x")` with
     * a literal source class takes the target name (type rules), and a literal member looked up on such a class
     * (`getMethod`, `getDeclaredMethod`, `getField`, `getDeclaredField` with class-literal parameters) must exist on the
     * target class, so a lookup the target no longer answers fails here instead of at run time.
     */
    // Loading a game-facing compatibility class in an early class transformer can recurse into
    // the transformer itself. Leave unrelated literal lookups and accesses on their locals native.
    private fun unrelatedLookup(call: MethodCallExpr, owner: String, field: String): Boolean {
        val lookup = when (owner) {
            "java.lang.Class" -> call
            "java.lang.reflect.Field" -> when (val receiver = call.scope.orElse(null)) {
                is MethodCallExpr -> receiver
                is NameExpr -> localInitializer(receiver) as? MethodCallExpr ?: return false
                else -> return false
            }
            else -> return false
        }
        if (lookup.nameAsString !in setOf("getField", "getDeclaredField")) return false
        if (lookup !== call && runCatching { lookup.resolve().declaringType().qualifiedName }.getOrNull() != "java.lang.Class") return false
        val name = lookup.arguments.singleOrNull() as? StringLiteralExpr ?: return false
        return name.asString() != field
    }

    private fun localInitializer(scope: NameExpr): Expression? {
        val body = generateSequence(scope.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .firstOrNull { it is com.github.javaparser.ast.body.CallableDeclaration<*> ||
                it is com.github.javaparser.ast.body.InitializerDeclaration } ?: return null
        if (body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == scope.nameAsString }) return null
        val local = body.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == scope.nameAsString }
            ?: return null
        val resolved = runCatching { scope.resolve().toAst().orElse(null) }.getOrNull()
        if (resolved !== local && resolved !== local.parentNode.orElse(null)) return null
        return local.initializer.orElse(null)
    }

    private fun planReflection(unit: Unit, call: MethodCallExpr, name: String, ruled: Boolean) {
        if (name == "forName") {
            val literal = call.arguments.firstOrNull() as? StringLiteralExpr ?: return
            val sourceName = literal.asString()
            if (!source.has(sourceName)) return
            val mapped = mapType(sourceName)
            // Class.forName is a lookup of the actual runtime class, not an adapter instance.
            if (isCompat(mapped) && target.has(sourceName)) return
            if (isCompat(mapped) || !target.has(mapped)) {
                errors += "${where(unit, call)}: reflective class $sourceName has no target type or rule"
                return
            }
            if (mapped != sourceName) {
                unit.exprPlans += Plan(literal, depth(literal)) { literal.replace(StringLiteralExpr(mapped)) }
                edits += Edit(unit.file, line(call), "forge1710-189-reflective-class", sourceName, mapped)
            }
            return
        }
        // A rule for the lookup itself (renamed SDK members resolved at run time) answers for it.
        if (name !in REFLECTIVE_LOOKUPS || ruled) return
        // A discarded lookup can be a development-name probe. Preserve the lookup/exception
        // contract with the corresponding MCP method. Never retarget a Method used for invocation.
        if (name == "getMethod" && call.parentNode.orElse(null) is ExpressionStmt &&
            reflectedClass(call.scope.orElse(null)) == "net.minecraft.world.World" &&
            (call.arguments.firstOrNull() as? StringLiteralExpr)?.asString() == "getBlock" &&
            call.arguments.size == 4 && call.arguments.drop(1).all { (it as? ClassExpr)?.typeAsString == "int" } &&
            target.visibleMethod("net.minecraft.world.World","getBlockState","(Lnet/minecraft/util/BlockPos;)") != null) {
            unit.exprPlans += Plan(call,depth(call)) {
                call.setArguments(NodeList<Expression>(StringLiteralExpr("getBlockState"),
                    ClassExpr(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.util.BlockPos"))))
            }
            edits += Edit(unit.file, line(call), "forge1710-189-world-lookup", "getBlock", "getBlockState")
            return
        }
        val member = (call.arguments.firstOrNull() as? StringLiteralExpr)?.asString() ?: return
        val owner = reflectedClass(call.scope.orElse(null)) ?: return
        if (!source.has(owner)) return
        val mapped = mapType(owner)
        val declaredOnly = name.startsWith("getDeclared")
        if (name=="getDeclaredMethod" && member.startsWith("func_") && call.arguments.size==1) {
            val renamed = srgOverrideName(owner,member,"()") ?: renames.method("$owner#$member()")
            if (renamed != null && target.declaredMethods(mapped).any { it.name==renamed && it.params=="()" }) {
                unit.exprPlans += Plan(call,depth(call)) {
                    val replacement=StaticJavaParser.parseExpression<Expression>(
                        "net.minecraftforge.fml.relauncher.ReflectionHelper.findMethod(" +
                        canonical(mapped) + ".class, null, new String[] {\"" + renamed + "\", \"" + member + "\"})")
                    replace(call,replacement)
                }
                edits += Edit(unit.file,line(call),"forge1710-189-reflected-srg-method",member,renamed)
                return
            }
        }
        val found = if (name.endsWith("Field")) {
            if (declaredOnly) target.declaredFields(mapped).any { it.name == member } else target.findField(mapped, member)?.isVisible == true
        } else {
            val types = call.arguments.drop(1).map { argument ->
                val type = (argument as? ClassExpr)?.type ?: return
                runCatching { desc(type.resolve()) }.getOrNull() ?: return
            }
            val params = mapDesc("(" + types.joinToString("") + ")")
            if (declaredOnly) target.declaredMethods(mapped).any { it.name == member && it.params == params }
            else target.findMethod(mapped, member, params)?.isVisible == true
        }
        if (!found) errors += "${where(unit, call)}: reflective member $owner#$member has no target member"
    }

    /** The literal class a reflective lookup runs on: `Class.forName("x")`, `X.class`, or a local initialized so once. */
    private fun reflectedClass(scope: Expression?): String? = when (scope) {
        is MethodCallExpr -> if (scope.nameAsString == "forName") (scope.arguments.firstOrNull() as? StringLiteralExpr)?.asString() else null
        is ClassExpr -> runCatching { desc(scope.type.resolve()) }.getOrNull()
            ?.takeIf { it.startsWith("L") }?.let { it.substring(1, it.length - 1).replace('/', '.') }
        is NameExpr -> {
            val body = generateSequence(scope.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                .firstOrNull { it is com.github.javaparser.ast.body.CallableDeclaration<*> || it is com.github.javaparser.ast.body.InitializerDeclaration }
            val declarators = body?.findAll(VariableDeclarator::class.java)?.filter { it.nameAsString == scope.nameAsString }.orEmpty()
            val assigned = body?.findAll(AssignExpr::class.java)?.any { (it.target as? NameExpr)?.nameAsString == scope.nameAsString } ?: true
            declarators.singleOrNull()?.takeIf { !assigned }?.initializer?.orElse(null)?.let { reflectedClass(it) }
        }
        else -> null
    }

    private fun planBytecodeLink(unit: Unit, call: MethodCallExpr, method: ResolvedMethodDeclaration): Boolean {
        if (call.arguments.size != 3 || call.arguments.any { it !is StringLiteralExpr }) return false
        val (owner, name, descriptor) = call.arguments.map { it.asStringLiteralExpr().asString() }
        if (!owner.startsWith("net/minecraft/")) return false
        val rule = source.ancestors(owner.replace('/', '.')).firstNotNullOfOrNull { candidate ->
            rules.bytecodeLink(candidate, name, descriptor)
        } ?: return false
        val returnType = runCatching { method.returnType.asReferenceType().qualifiedName }.getOrNull()
        if (returnType != "codechicken.lib.asm.ObfMapping") return false

        val mapping = call.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator
        val methodBody = call.findAncestor(MethodDeclaration::class.java).orElse(null)?.body?.orElse(null)
        val emitter = rule.flags.getValue("emitter")
        val opcode = rule.flags.getValue("opcode")
        val usages = methodBody?.findAll(NameExpr::class.java)?.filter { it.nameAsString == mapping?.nameAsString }.orEmpty()
        val compatibleUses = usages.isNotEmpty() && usages.all { use ->
            val invocation = use.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
            invocation.scope.orElse(null) === use && invocation.nameAsString == emitter &&
                invocation.arguments.getOrNull(1)?.toString()?.substringAfterLast('.') == opcode
        }
        val scope = call.scope.orElse(null)
        val declaringClass = method.declaringType().className.substringAfterLast('.')
        if (!method.isStatic || (scope != null && scope.toString().substringAfterLast('.') != declaringClass) || !compatibleUses) {
            errors += "${where(unit, call)}: bytecode link $owner#$name must be used only by $emitter with $opcode"
            return true
        }

        val before = call.toString()
        unit.exprPlans += Plan(call, depth(call)) {
            val replacement = StaticJavaParser.parseExpression<Expression>(expand(rule.body))
            replacement.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "\$resolve" }.forEach { targetLink ->
                targetLink.setName(call.nameAsString)
                call.scope.ifPresent { targetLink.setScope(it.clone()) }
            }
            replace(call, replacement)
            edits += Edit(unit.file, line(call), "forge1710-189-bytecode-link", before, replacement.toString())
        }
        return true
    }

    private fun acceptsWiderReturn(call: MethodCallExpr, descriptor: String): Boolean {
        val value = generateSequence<Expression>(call) { it.parentNode.orElse(null) as? EnclosedExpr }.last()
        val parent = value.parentNode.orElse(null)
        if (parent is ExpressionStmt && parent.expression === value) return true
        if (parent !is MethodCallExpr || parent.scope.orElse(null) !== value ||
            !descriptor.startsWith("L") || !descriptor.endsWith(";")) return false

        // A call used as a receiver can accept the broader type when the same consumed
        // method descriptor still exists. Assignments and argument conversions stay checked.
        val requested = runCatching { parent.resolve() }.getOrNull() ?: return false
        if (requested.isStatic) return false
        val params = runCatching { mapDesc(paramDesc(requested)) }.getOrNull() ?: return false
        val returns = runCatching { mapDesc("()" + desc(requested.returnType)).substringAfter(')') }
            .getOrNull() ?: return false
        val owner = descriptor.substring(1, descriptor.length - 1).replace('/', '.')
        target.visibleMethod(owner, requested.name, params)?.let {
            return !it.isStatic && returnFits(it.desc.substringAfter(')'), returns)
        }

        return javaClass(owner)?.methods?.any { candidate ->
            candidate.name == requested.name && !MemberModifier.isStatic(candidate.modifiers) &&
                MethodType.methodType(candidate.returnType, candidate.parameterTypes.toList())
                    .toMethodDescriptorString() == params + returns
        } == true
    }

    private fun javaClass(name: String): Class<*>? = if (name.startsWith("java.")) {
        runCatching { Class.forName(name, false, null) }.getOrNull()
    } else null

    /** True when an `inherit` rule re-declares the member on mod classes, so mod receivers keep it. */
    private fun inheritedMember(owner: String, name: String, arity: Int) = inheritedNames(owner).contains("$name/$arity")

    private val inheritedCache = HashMap<String, Set<String>>()
    private fun inheritedNames(owner: String): Set<String> = inheritedCache.getOrPut(owner) {
        rules.inherits.filter { it.kind == "inherit" && (it.owner == owner || source.isSubtype(owner, it.owner) || source.isSubtype(it.owner, owner)) }
            .flatMap { entry -> members(entry.body).map { memberName(it) } }.toSet()
    }

    private fun planField(unit: Unit, expr: Expression, name: String, scope: Expression?) {
        val value = try {
            when (expr) {
                is FieldAccessExpr -> expr.resolve()
                is NameExpr -> expr.resolve()
                else -> return
            }
        } catch (e: Exception) {
            // JavaParser sometimes misses locals declared outside a standalone nested block.
            // Only recover a write for a proven SDK receiver and an exact field with a write rule.
            val parent = expr.parentNode.orElse(null)
            if (scope is NameExpr && parent is AssignExpr && parent.target === expr) {
                val owner = receiverType(scope) ?: enclosingLocalType(expr, scope)
                val key = "$owner#$name"
                val rule = rules.set(key)
                if (owner != null && rule != null && source.findField(owner, name)?.isStatic == false) {
                    planWrite(unit, expr, parent, rule, scope, owner, false, key)
                    return
                }
            }
            if (expr is NameExpr && scope == null && planImplicitHiddenField(unit,expr,name)) return
            planHistoricalField(unit, expr, name, scope)
            return
        }
        val (owner, static) = when {
            value.isField -> (runCatching { binaryName(value.asField().declaringType().asReferenceType()) }.getOrNull() ?: return) to value.asField().isStatic
            value.isEnumConstant -> (runCatching { binaryName(value.type.asReferenceType().typeDeclaration.get()) }.getOrNull() ?: return) to true
            else -> return
        }
        if (switchLabels.any { it === expr }) return
        val key = "$owner#$name"
        val parent = expr.parentNode.orElse(null)
        val write = parent is AssignExpr && parent.target === expr ||
            parent is UnaryExpr && parent.operator.name.contains("CREMENT")
        if (key == "net.minecraft.tileentity.TileEntitySign#signText" && parent is ArrayAccessExpr && parent.name === expr &&
            target.findField(owner, name)?.desc == "[Lnet/minecraft/util/IChatComponent;") {
            val assignment = parent.parentNode.orElse(null) as? AssignExpr
            if (assignment != null && assignment.target === parent && assignment.operator == AssignExpr.Operator.ASSIGN &&
                assignment.parentNode.orElse(null) is ExpressionStmt) {
                unit.exprPlans += Plan(assignment,depth(assignment)) {
                    assignment.setValue(ObjectCreationExpr(null,StaticJavaParser.parseClassOrInterfaceType(
                        "net.minecraft.util.ChatComponentText"), NodeList<Expression>(assignment.value.clone())))
                }
                edits += Edit(unit.file,line(expr),"forge1710-189-sign-text",key,"ChatComponentText")
                return
            }
        }
        val rule = if (write) rules.set(key) else rules.get(key)
        if (!source.has(owner) && rule?.flag("library") != true) return
        val modReceiver = !static && isModReceiver(expr, scope, owner)
        if (modReceiver) usedKeys += key
        if (modReceiver && inheritedNames(owner).contains(name)) return
        if (rule != null) {
            if (write) planWrite(unit, expr, parent!!, rule, scope, owner, static, key)
            else planTemplate(unit, expr, rule, scope, emptyList(), null, owner, static)
            return
        }
        val mappedOwner = mapType(owner)
        if (isCompat(mappedOwner)) {
            requireExplicitCompatMember(unit, expr, owner, key)
            return
        }
        target.visibleField(mappedOwner, name)?.let { found ->
            if (found.flags and PUBLIC == 0 &&
                ((source.findField(owner, name)?.flags ?: 0) and PUBLIC != 0 || renames.hidden("$mappedOwner#$name") != null) &&
                (!protectedAccessible(expr, found.owner) ||
                    !static && scope != null && scope !is ThisExpr && scope !is SuperExpr &&
                    receiverType(scope)?.let { source.has(it) } == true)) {
                if (planHidden(unit, expr, parent, write, owner, name, scope, static, key)) return
                errors += "${where(unit, expr)}: field $key is protected in the target"
                return
            }
            if (write && found.isFinal && source.findField(owner, name)?.isFinal == false) {
                errors += "${where(unit, expr)}: field $key is final in the target and cannot be written"
                return
            }
            val before = source.findField(owner, name)?.desc?.let { mapDesc(it) }
            if (before == null || before == found.desc) return
            // A read stays valid when the field now holds a subtype; its members are checked where they are used.
            if (!write && before.startsWith("L") && found.desc.startsWith("L") &&
                target.isSubtype(found.desc.drop(1).dropLast(1).replace('/', '.'), before.drop(1).dropLast(1).replace('/', '.'))) return
            if (!write && narrowedReadFits(expr, before, found.desc)) return
            errors += "${where(unit, expr)}: field $key changed type from $before to ${found.desc}"
            return
        }
        val renamed = renames.field(key)
        if (renamed != null && target.visibleField(mappedOwner, renamed) != null) {
            // A local or parameter can already have the new field name. Keep the original receiver,
            // including an enclosing instance when the reference occurs in a nested class.
            val receiver = if (expr is NameExpr && !static) {
                implicitReceiver(expr, owner)?.second ?: run {
                    errors += "${where(unit, expr)}: no implicit receiver for renamed field $key"
                    return
                }
            } else null
            unit.exprPlans += Plan(expr, depth(expr)) {
                when (expr) {
                    is FieldAccessExpr -> expr.setName(renamed)
                    is NameExpr -> if (receiver == null) expr.setName(renamed) else replace(expr, FieldAccessExpr(receiver, renamed))
                }
            }
            edits += Edit(unit.file, line(expr), "forge1710-189-srg-rename", name, renamed)
            return
        }
        if (planHidden(unit, expr, parent, write, owner, name, scope, static, key)) return
        errors += "${where(unit, expr)}: no target member or rule for field ${if (write) "write" else "read"} $key"
    }

    /**
     * A field the source SDK exposed that the target keeps, unchanged in type, behind tighter access: reached by
     * reflection under its development (MCP) and production (SRG) names, so reads and writes keep their meaning.
     */
    private fun planHidden(unit: Unit, expr: Expression, parent: Node?, write: Boolean, owner: String, name: String,
                           scope: Expression?, static: Boolean, key: String): Boolean {
        val mappedOwner = mapType(owner)
        val targetName = renames.field(key)?.takeIf { target.findField(mappedOwner, it) != null } ?: name
        val found = target.findField(mappedOwner, targetName) ?: return false
        val srg = renames.hidden("${found.owner}#${found.name}") ?: return false
        val before = source.findField(owner, name) ?: return false
        if (found.isStatic != static || mapDesc(before.desc) != found.desc || write && found.isFinal && !before.isFinal) return false
        val accessor = PRIMITIVE_ACCESSORS[found.desc]
        val arguments = "${if (static) "null" else "\$r"}, ${found.owner.replace('$', '.')}.class, \"${found.name}\", \"$srg\""
        val read = if (accessor != null) "\$C.LegacyFields.get$accessor($arguments)"
            else "((${sourceTypeName(found.desc)}) \$C.LegacyFields.get($arguments))"
        val get = LegacyApiRules.Entry("get", key, emptyMap(), read, 0)
        if (!write) {
            planTemplate(unit, expr, get, scope, emptyList(), null, owner, static)
            return true
        }
        val set = LegacyApiRules.Entry("set", key, emptyMap(), "\$C.LegacyFields.set${accessor.orEmpty()}($arguments, \$v)", 0)
        planWrite(unit, expr, parent!!, set, scope, owner, static, key, get)
        return true
    }

    /**
     * A read of a field that now declares a supertype of its source type (an `ArrayList` became a `List`) holds the
     * same object, so it keeps its meaning where it is only iterated or is the receiver of a method the new type has.
     */
    private fun narrowedReadFits(expr: Expression, before: String, after: String): Boolean {
        if (!before.startsWith("L") || !after.startsWith("L")) return false
        val old = before.drop(1).dropLast(1).replace('/', '.')
        val new = after.drop(1).dropLast(1).replace('/', '.')
        val oldClass = javaClass(old)
        val newClass = javaClass(new)
        val widened = if (oldClass != null && newClass != null) newClass.isAssignableFrom(oldClass) else target.isSubtype(old, new)
        if (!widened) return false
        val parent = expr.parentNode.orElse(null)
        return when {
            parent is com.github.javaparser.ast.stmt.ForEachStmt && parent.iterable === expr ->
                newClass?.let { Iterable::class.java.isAssignableFrom(it) } ?: target.isSubtype(new, "java.lang.Iterable")
            parent is MethodCallExpr && parent.scope.orElse(null) === expr -> {
                val name = parent.nameAsString
                val arity = parent.arguments.size
                newClass?.methods?.any { it.name == name && (it.parameterCount == arity || it.isVarArgs) }
                    ?: target.ancestors(new).any { type ->
                        target.declaredMethods(type).any { it.name == name && argumentCount(it.desc) == arity }
                    }
            }
            else -> false
        }
    }

    /** Java source spelling of a field descriptor. */
    private fun sourceTypeName(desc: String): String = when {
        desc.startsWith("[") -> sourceTypeName(desc.drop(1)) + "[]"
        desc.startsWith("L") -> desc.drop(1).dropLast(1).replace('/', '.').replace('$', '.')
        else -> PRIMITIVE_NAMES.getValue(desc)
    }

    /**
     * A source access transformer can make an otherwise private inherited field visible to
     * javac. Only recover names with a known SDK owner and no local or project shadow.
     */
    private fun planImplicitHiddenField(unit: Unit, expr: NameExpr, name: String): Boolean {
        val type = enclosingType(expr)?.let { modTypes[it] } ?: return false
        val owner = type.sdkAncestors.firstOrNull { candidate ->
            renames.hidden("$candidate#$name") != null && source.declaredFields(candidate).any { it.name == name && !it.isStatic }
        } ?: return false
        if (unit.cu.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
            unit.cu.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString == name }) return false
        if (type.modAncestors.any { parent ->
            (modTypes[parent]?.decl as? TypeDeclaration<*>)?.fields?.any { f -> f.variables.any { it.nameAsString == name } } == true
        }) return false
        val parent = expr.parentNode.orElse(null)
        val write = parent is AssignExpr && parent.target === expr ||
            parent is UnaryExpr && parent.operator.name.contains("CREMENT")
        return planHidden(unit,expr,parent,write,owner,name,null,false,"$owner#$name")
    }

    private fun planHistoricalField(unit: Unit, expr: Expression, name: String, scope: Expression?) {
        if (scope == null || name !in rules.historicalFields) return
        val owner = receiverType(scope) ?: enclosingLoopReceiverType(expr, scope) ?: return
        val rule = rules.get("$owner#$name")?.takeIf { it.flag("historical") } ?: return
        val parent = expr.parentNode.orElse(null)
        if (parent is AssignExpr && parent.target === expr || parent is UnaryExpr && parent.operator.name.contains("CREMENT")) {
            errors += "${where(unit, expr)}: cannot write historical field $owner#$name"
            return
        }
        planTemplate(unit, expr, rule, scope, emptyList(), null, owner, false)
    }

    /** Resolve an earlier local when JavaParser cannot resolve it from an enhanced-for iterator expression. */
    private fun enclosingLoopReceiverType(expression: Expression, receiver: Expression): String? {
        val loop = expression.parentNode.orElse(null) as? ForEachStmt ?: return null
        if (loop.iterable !== expression) return null
        return enclosingLocalType(loop, receiver)
    }

    private fun enclosingLocalType(site: Node, receiver: Expression): String? {
        val name = (receiver as? NameExpr)?.nameAsString ?: return null
        var child: Node = site
        for (scope in generateSequence(site.parentNode.orElse(null)) { it.parentNode.orElse(null) }) {
            when (scope) {
                is com.github.javaparser.ast.stmt.BlockStmt -> {
                    val declaration = scope.statements.takeWhile { it !== child }.asReversed().firstNotNullOfOrNull {
                        val local = (it as? ExpressionStmt)?.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr
                        local?.variables?.firstOrNull { variable -> variable.nameAsString == name }
                    }
                    if (declaration != null) return runCatching {
                        binaryName(declaration.type.resolve().asReferenceType().typeDeclaration.orElseThrow())
                    }.getOrNull()
                }
                is com.github.javaparser.ast.body.CallableDeclaration<*> -> {
                    val parameter = scope.parameters.firstOrNull { it.nameAsString == name } ?: return null
                    return runCatching {
                        binaryName(parameter.type.resolve().asReferenceType().typeDeclaration.orElseThrow())
                    }.getOrNull()
                }
                is ForEachStmt, is com.github.javaparser.ast.stmt.ForStmt, is TryStmt,
                is com.github.javaparser.ast.stmt.CatchClause, is com.github.javaparser.ast.expr.LambdaExpr,
                is TypeDeclaration<*> -> return null
            }
            child = scope
        }
        return null
    }

    private fun planWrite(unit: Unit, expr: Expression, parent: Node, rule: LegacyApiRules.Entry, scope: Expression?,
                          owner: String, static: Boolean, key: String, getRule: LegacyApiRules.Entry? = rules.get(key)) {
        if (parent is AssignExpr && parent.operator == AssignExpr.Operator.ASSIGN) {
            planTemplate(unit, parent, rule, scope, emptyList(), parent.value, owner, static)
            return
        }
        val get = getRule
        val name = key.substringAfter('#')
        // Without a get rule the current value is the field itself, when the target still has it readable.
        val plainRead = get == null && target.visibleField(mapType(owner), name) != null
        val target = parent as Expression
        val statement = target.parentNode.orElse(null) as? ExpressionStmt
        // A receiver that may have effects is read once: a statement-level write takes it into a local first.
        val hoisted = if (scope != null && !simple(scope) && statement != null &&
            statement.parentNode.orElse(null) !is LambdaExpr) receiverTypeName(scope) else null
        if (get == null && !plainRead || scope != null && !simple(scope) && hoisted == null) {
            errors += "${where(unit, expr)}: compound write of $key needs a get rule and a receiver read once"
            return
        }
        unit.exprPlans += Plan(target, depth(target)) {
            val liveScope = (expr as? FieldAccessExpr)?.scope ?: scope
            val local = if (hoisted == null) null else generateSequence(0) { it + 1 }
                .map { if (it == 0) "modporterReceiver" else "modporterReceiver$it" }.first { it !in unit.tokens }
            val receiver = if (local != null) NameExpr(local) else liveScope?.clone()
            val current = if (get != null) instantiate(unit, expr, get.body, receiver, emptyList(), null, owner, static)
                else if (receiver != null) FieldAccessExpr(receiver.clone(), name) else NameExpr(name)
            val value: Expression = when (target) {
                is AssignExpr -> BinaryExpr(current, EnclosedExpr(target.value.clone()), target.operator.toBinaryOperator().get())
                is UnaryExpr -> BinaryExpr(current, IntegerLiteralExpr("1"),
                    if (target.operator.name.contains("INCREMENT")) BinaryExpr.Operator.PLUS else BinaryExpr.Operator.MINUS)
                else -> error("unexpected write")
            }
            if (target is UnaryExpr && target.operator.isPostfix && target.parentNode.orElse(null) !is ExpressionStmt) {
                errors += "${where(unit, target)}: increment of $key is used as a value"
                return@Plan
            }
            val replacement = instantiate(unit, expr, rule.body, receiver?.clone(), emptyList(), value, owner, static)
            if (local != null && statement != null) {
                val declaration = VariableDeclarationExpr(VariableDeclarator(
                    StaticJavaParser.parseClassOrInterfaceType(hoisted!!), local, liveScope!!.clone()))
                statement.replace(BlockStmt(NodeList(ExpressionStmt(declaration), ExpressionStmt(replacement))))
            } else replace(target, replacement)
        }
    }

    /** The target type a receiver expression is declared with, written out in full. */
    private fun receiverTypeName(scope: Expression): String? {
        val type = try { scope.calculateResolvedType() } catch (e: Exception) { return null }
        if (!type.isReferenceType) return null
        val decl = type.asReferenceType().typeDeclaration.orElse(null) ?: return null
        if (type.asReferenceType().typeParametersValues().isNotEmpty()) return null
        return mapType(binaryName(decl)).replace('$', '.')
    }

    private fun planNew(unit: Unit, expr: ObjectCreationExpr) {
        val ctor = try { expr.resolve() } catch (e: Exception) {
            // Class resolution can still prove a unique overload when JavaParser cannot
            // type an argument referring to an old coordinate field of a generic owner.
            val binary = runCatching { expr.type.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (binary != null && !expr.anonymousClassBody.isPresent && source.has(binary)) {
                val candidate = source.declaredMethods(binary).singleOrNull {
                    it.name == "<init>" && it.flags and PUBLIC != 0 && it.flags and 0x80 == 0 &&
                        argumentCount(it.desc) == expr.arguments.size
                }
                val template = candidate?.let { rules.construct(binary+it.params) }
                if (template != null) {
                    planTemplate(unit,expr,template,null,expr.arguments.toList(),null,binary,true)
                    return
                }
            }
            unresolvedAt(unit, expr, e)
            return
        }
        planArgumentAdapters(unit, expr, expr.arguments, ctor)
        val owner = runCatching { binaryName(ctor.declaringType()) }.getOrNull() ?: return
        if (!source.has(owner)) return
        val params = try { paramDesc(ctor) } catch (e: Exception) { unresolved++; return }
        val key = "$owner$params"
        val rule = rules.construct(key)
        if (rule != null) {
            if (expr.anonymousClassBody.isPresent) {
                if (rule.flag("abstract")) return
                // The source item renderer split into an entity renderer and a GUI renderer.
                // Keep the anonymous body only when it customizes dropped-item callbacks.
                if (owner == "net.minecraft.client.renderer.entity.RenderItem" && params == "()" &&
                    expr.anonymousClassBody.get().any { it is MethodDeclaration && it.nameAsString == "shouldBob" &&
                        it.parameters.isEmpty() && it.typeAsString == "boolean" }) {
                    val variable = expr.parentNode.orElse(null) as? VariableDeclarator
                    val renderer = "net.minecraft.client.renderer.entity.RenderEntityItem"
                    if (variable != null && target.visibleMethod(renderer,"shouldBob","()") != null &&
                        runCatching { variable.type.resolve().asReferenceType().qualifiedName }.getOrNull() == owner) {
                        unit.declPlans += {
                            variable.setType(StaticJavaParser.parseClassOrInterfaceType(renderer))
                            expr.setType(StaticJavaParser.parseClassOrInterfaceType(renderer))
                            expr.addArgument("net.minecraft.client.Minecraft.getMinecraft().getRenderManager()")
                            expr.addArgument("net.minecraft.client.Minecraft.getMinecraft().getRenderItem()")
                        }
                        edits += Edit(unit.file,line(expr),"forge1710-189-entity-item-renderer",owner,renderer)
                        return
                    }
                }
                errors += "${where(unit, expr)}: constructor rule $key cannot keep an anonymous class body"
                return
            }
            planTemplate(unit, expr, rule, null, expr.arguments.toList(), null, owner, true)
            return
        }
        val mappedOwner = mapType(owner)
        if (isCompat(mappedOwner)) {
            requireExplicitCompatMember(unit, expr, owner, key)
            return
        }
        val wanted = target.constructorParams(mappedOwner, mapDesc(params))
        if (target.declaredMethods(mappedOwner).any { it.name == "<init>" && it.params == wanted }) return
        if (target.classes[mappedOwner]?.outer == null) {
            val ctors = target.declaredMethods(mappedOwner).filter { it.name == "<init>" && it.isVisible }
            widenedOverload(ctors, argumentDescs(expr.arguments, params))?.let { chosen ->
                edits += Edit(unit.file, line(expr), "forge1710-189-widened-overload", key, "$mappedOwner${chosen.params}")
                return
            }
        }
        if (derived.prependsRenderManager(mappedOwner, params)) {
            unit.exprPlans += Plan(expr, depth(expr)) {
                expr.arguments.addFirst(StaticJavaParser.parseExpression(LegacyDerivedRules.RENDER_MANAGER_VALUE))
            }
            edits += Edit(unit.file, line(expr), "forge1710-189-render-manager", key, "render manager first")
            return
        }
        errors += "${where(unit, expr)}: no target constructor or rule for $key"
    }

    private fun planArgumentAdapters(unit: Unit, invocation: Expression, arguments: NodeList<Expression>,
                                     declaration: ResolvedMethodLikeDeclaration) {
        if (rules.argumentTargets.isEmpty()) return
        for (index in 0 until minOf(arguments.size, declaration.numberOfParams)) {
            val parameter = declaration.getParam(index).type
            if (!parameter.isReferenceType) continue
            val formal = parameter.asReferenceType().qualifiedName
            if (formal !in rules.argumentTargets) continue
            val argument = arguments[index]
            val actual = receiverType(argument) ?: continue
            val rule = rules.argument(actual, formal) ?: continue
            unit.exprPlans += Plan(invocation, depth(invocation)) {
                val expression = arguments[index]
                val replacement = instantiate(unit, expression, rule.body, null, listOf(expression), null, actual, true)
                arguments[index] = replacement
                edits += Edit(unit.file, line(expression), "forge1710-189-argument", actual, formal)
            }
        }
    }

    private fun planAssignmentAdapter(unit: Unit, assignment: AssignExpr) {
        if (rules.argumentTargets.isEmpty() || assignment.operator != AssignExpr.Operator.ASSIGN) return
        val formal = receiverType(assignment.target) ?: return
        if (formal !in rules.argumentTargets) return
        val actual = receiverType(assignment.value) ?: return
        val rule = rules.argument(actual, formal) ?: return
        unit.exprPlans += Plan(assignment, depth(assignment)) {
            val value = assignment.value
            assignment.setValue(instantiate(unit, value, rule.body, null, listOf(value), null, actual, true))
            edits += Edit(unit.file, line(value), "forge1710-189-assignment", actual, formal)
        }
    }

    /**
     * A checked compatibility type accepts exactly the members its rules name and the members its compatibility
     * class declares itself, with the same parameter types once mapped. Anything else would not compile there.
     */
    private fun requireExplicitCompatMember(unit: Unit, node: Node, owner: String, key: String) {
        if (owner !in rules.checkedCompatTypes) return
        val compatName = mapType(owner).removePrefix("$compat.")
        val member = key.substring(owner.length)
        val signature = when {
            member.startsWith("#") && '(' in member ->
                member.substring(1, member.indexOf('(')) + simpleParams(member.substring(member.indexOf('(')))
            member.startsWith("#") -> member.substring(1)
            else -> "<init>" + simpleParams(member)
        }
        if (signature in compatDeclares(compatName)) return
        errors += "${where(unit, node)}: no compatibility rule for $key"
    }

    private val compatDeclarations = HashMap<String, Set<String>>()

    /** Non-private members a compatibility class declares: field names, and methods as `name(simple types)`. */
    /** Members of compatibility class [name] that mod code in another package can reach: public, or protected for subclasses. */
    private fun compatDeclares(name: String, publicOnly: Boolean = false): Set<String> =
        compatDeclarations.getOrPut(name + if (publicOnly) "#public" else "") {
        val text = compatSources(name) ?: return@getOrPut emptySet()
        val type = syntaxParser.parse(text.replace("\$C", "compat")).result.orElse(null)?.types?.firstOrNull()
            ?: return@getOrPut emptySet()
        val declared = HashSet<String>()
        val interfaceType = type is ClassOrInterfaceDeclaration && type.isInterface
        fun reachable(member: com.github.javaparser.ast.nodeTypes.modifiers.NodeWithAccessModifiers<*>) =
            interfaceType || member.isPublic || !publicOnly && member.isProtected
        for (member in type.members) {
            when (member) {
                is FieldDeclaration -> if (reachable(member)) member.variables.forEach { declared += it.nameAsString }
                is MethodDeclaration -> if (reachable(member)) declared += member.nameAsString +
                    member.parameters.joinToString(",", "(", ")") { simpleTypeName(it.type.asString()) + if (it.isVarArgs) "[]" else "" }
                is ConstructorDeclaration -> if (reachable(member)) declared += "<init>" +
                    member.parameters.joinToString(",", "(", ")") { simpleTypeName(it.type.asString()) + if (it.isVarArgs) "[]" else "" }
                else -> Unit
            }
        }
        declared
    }

    private fun simpleTypeName(written: String): String {
        val bare = written.replace(Regex("<.*>"), "")
        val dims = bare.count { it == '[' }
        return bare.substringBefore('[').substringAfterLast('.').substringAfterLast('$') + "[]".repeat(dims)
    }

    /** `(Lnet/minecraft/block/Block;D)` as the simple names of the mapped target types: `(Block,double)`. */
    private fun simpleParams(descriptor: String): String {
        val names = ArrayList<String>()
        var i = descriptor.indexOf('(') + 1
        val end = descriptor.indexOf(')')
        while (i < end) {
            var dims = 0
            while (descriptor[i] == '[') { dims++; i++ }
            val base = when (val c = descriptor[i]) {
                'L' -> {
                    val close = descriptor.indexOf(';', i)
                    val name = mapType(descriptor.substring(i + 1, close).replace('/', '.'))
                    i = close
                    name.substringAfterLast('.').substringAfterLast('$')
                }
                'Z' -> "boolean"; 'B' -> "byte"; 'C' -> "char"; 'S' -> "short"; 'I' -> "int"
                'J' -> "long"; 'F' -> "float"; 'D' -> "double"
                else -> error("bad descriptor $descriptor at $c")
            }
            i++
            names += base + "[]".repeat(dims)
        }
        return names.joinToString(",", "(", ")")
    }

    private fun checkSuperConstructor(unit: Unit, stmt: ExplicitConstructorInvocationStmt) {
        val ctor = try { stmt.resolve() } catch (e: Exception) { unresolvedAt(unit, stmt, e); return }
        val owner = runCatching { binaryName(ctor.declaringType()) }.getOrNull() ?: return
        if (!source.has(owner)) return
        val params = try { paramDesc(ctor) } catch (e: Exception) { return }
        val mappedOwner = rules.superclasses[owner]?.let(::expand) ?: mapType(owner)
        if (isCompat(mappedOwner)) return
        val wanted = target.constructorParams(mappedOwner, mapDesc(params))
        if (target.declaredMethods(mappedOwner).any { it.name == "<init>" && it.params == wanted }) return
        rules.construct("$owner$params", true)?.let { rule ->
            if (rule.flag("super")) {
                usedKeys += "$owner$params"
                unit.exprPlans += Plan(stmt, depth(stmt)) {
                    val call = instantiate(unit, stmt, rule.body, null, stmt.arguments.toList(), null, owner, true)
                    if (call is MethodCallExpr) stmt.setArguments(call.arguments)
                }
                return
            }
        }
        if (derived.prependsRenderManager(mappedOwner, params)) {
            unit.exprPlans += Plan(stmt, depth(stmt)) {
                stmt.arguments.addFirst(StaticJavaParser.parseExpression(LegacyDerivedRules.RENDER_MANAGER_VALUE))
            }
            edits += Edit(unit.file, line(stmt), "forge1710-189-render-manager", "$owner$params", "render manager first")
            return
        }
        errors += "${where(unit, stmt)}: no target super constructor for $owner$params"
    }

    /**
     * A constructor without an explicit this(...) or super(...) call, or the default constructor of a class
     * without constructors, calls the superclass's no-argument constructor. When a source SDK superclass lost
     * that constructor, a super rule for it supplies the explicit call.
     */
    private fun checkImplicitSuperConstructor(unit: Unit, decl: ClassOrInterfaceDeclaration) {
        if (decl.isInterface) return
        val extended = decl.extendedTypes.firstOrNull() ?: return
        val owner = runCatching { binaryName(extended.resolve().asReferenceType().typeDeclaration.get()) }.getOrNull() ?: return
        if (!source.has(owner)) return
        val mappedOwner = rules.superclasses[owner]?.let(::expand) ?: mapType(owner)
        if (isCompat(mappedOwner)) return
        val noArguments = target.constructorParams(mappedOwner, "()")
        if (target.declaredMethods(mappedOwner).any { it.name == "<init>" && it.params == noArguments }) return
        val implicit = decl.constructors.filter { it.body.statements.firstOrNull() !is ExplicitConstructorInvocationStmt }
        if (decl.constructors.isNotEmpty() && implicit.isEmpty()) return
        val rule = rules.construct("$owner()", true)
        val renderManager = rule == null && derived.prependsRenderManager(mappedOwner, "()")
        if (rule == null && !renderManager) {
            errors += "${where(unit, decl)}: no target super constructor for $owner() (implicit super call)"
            return
        }
        if (rule != null) usedKeys += "$owner()"
        unit.declPlans += {
            val constructors = if (decl.constructors.isNotEmpty()) implicit else {
                val access = listOf(Modifier.Keyword.PUBLIC, Modifier.Keyword.PROTECTED, Modifier.Keyword.PRIVATE)
                    .filter { decl.hasModifier(it) }
                listOf(decl.addConstructor(*access.toTypedArray()))
            }
            for (constructor in constructors) {
                val arguments = if (rule != null) {
                    (instantiate(unit, constructor, rule.body, null, emptyList(), null, owner, true) as MethodCallExpr).arguments
                } else NodeList<Expression>(StaticJavaParser.parseExpression<Expression>(LegacyDerivedRules.RENDER_MANAGER_VALUE))
                constructor.body.statements.addFirst(ExplicitConstructorInvocationStmt(false, null, arguments))
            }
        }
        edits += Edit(unit.file, line(decl), if (rule != null) "forge1710-189-new" else "forge1710-189-render-manager", "$owner()",
            rule?.body?.trim()?.take(200) ?: "render manager first")
    }

    // ---- null-mapped enums ----------------------------------------------------------------------------------

    /** True when [expr] cannot evaluate to the null a source SDK value (such as an UNKNOWN constant) maps to. */
    private fun provenNonNull(expr: Expression): Boolean {
        val e = if (expr is EnclosedExpr) expr.inner else expr
        when (e) {
            is ThisExpr, is ObjectCreationExpr, is ClassExpr -> return true
            is LiteralExpr -> return e !is com.github.javaparser.ast.expr.NullLiteralExpr
            is ArrayAccessExpr -> return nonNullElements(e.name)
            is MethodCallExpr -> {
                val resolved = try { e.resolve() } catch (x: Exception) { return false }
                val owner = runCatching { binaryName(resolved.declaringType()) }.getOrNull() ?: return false
                val rule = rules.call("$owner#${resolved.name}${runCatching { paramDesc(resolved) }.getOrNull()}", false)
                return rule?.flag("keepsnonnull") == true && e.scope.isPresent && provenNonNull(e.scope.get())
            }
            is FieldAccessExpr, is NameExpr -> {
                val value = try { if (e is FieldAccessExpr) e.resolve() else (e as NameExpr).resolve() } catch (x: Exception) { return false }
                if (value.isEnumConstant) {
                    val owner = runCatching { binaryName(value.type.asReferenceType().typeDeclaration.get()) }.getOrNull() ?: return false
                    return rules.get("$owner#${value.name}") == null
                }
                if (e is NameExpr) return foreachOverNonNull(e)
                return false
            }
            else -> return false
        }
    }

    private fun nonNullElements(array: Expression): Boolean {
        val e = if (array is EnclosedExpr) array.inner else array
        if (e !is FieldAccessExpr && e !is NameExpr) return false
        val value = try { if (e is FieldAccessExpr) e.resolve() else (e as NameExpr).resolve() } catch (x: Exception) { return false }
        if (!value.isField) return false
        val owner = runCatching { binaryName(value.asField().declaringType().asReferenceType()) }.getOrNull() ?: return false
        return rules.get("$owner#${value.name}")?.flag("nonnull-elements") == true
    }

    /** A for-each variable over a non-null-element array that the loop never reassigns. */
    private fun foreachOverNonNull(name: NameExpr): Boolean {
        var current: Node? = name.parentNode.orElse(null)
        while (current != null) {
            val here = current
            if (here is ForEachStmt) {
                val variable = here.variable.variables.singleOrNull()
                if (variable != null && variable.nameAsString == name.nameAsString) {
                    if (!nonNullElements(here.iterable)) return false
                    val body = here.body
                    val reassigned = body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name.nameAsString }
                    val shadowed = body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == name.nameAsString } ||
                        body.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString == name.nameAsString }
                    return !reassigned && !shadowed
                }
            }
            if (here is MethodDeclaration || here is ConstructorDeclaration || here is TypeDeclaration<*> ||
                here is com.github.javaparser.ast.expr.LambdaExpr) return false
            current = here.parentNode.orElse(null)
        }
        return false
    }

    /** Switches over a source enum whose target maps a constant to null select on the source ordinal instead. */
    private fun planSwitch(unit: Unit, stmt: SwitchStmt) {
        val type = receiverType(stmt.selector) ?: return
        if (!source.has(type)) return
        val rule = rules.switchRule(type) ?: return
        val constants = source.enumConstants(type)
        val labels = stmt.entries.flatMap { it.labels }
        val nullLabel = labels.any { label -> label is NameExpr && rules.get("$type#${label.nameAsString}") != null }
        if (!nullLabel && provenNonNull(stmt.selector)) return
        for (label in labels) {
            val ordinal = (label as? NameExpr)?.let { constants.indexOf(it.nameAsString) } ?: -1
            if (ordinal < 0) {
                errors += "${where(unit, label)}: switch label $label is not a constant of $type"
                return
            }
            switchLabels += label
            unit.exprPlans += Plan(label, depth(label)) { label.replace(IntegerLiteralExpr(ordinal.toString())) }
        }
        unit.exprPlans += Plan(stmt, depth(stmt)) {
            stmt.setSelector(instantiate(unit, stmt, rule.body, stmt.selector, emptyList(), null, type, false))
        }
        edits += Edit(unit.file, line(stmt), "forge1710-189-switch", stmt.selector.toString(), "ordinal switch")
    }

    /** JDK members that convert an Object argument to text, with that argument's index. */
    private fun stringifiedArgument(owner: String, name: String, params: String): Int? = when {
        params != "(Ljava/lang/Object;)" -> null
        owner == "java.lang.StringBuilder" && name == "append" -> 0
        owner == "java.lang.StringBuffer" && name == "append" -> 0
        owner == "java.lang.String" && name == "valueOf" -> 0
        owner == "java.io.PrintStream" && (name == "print" || name == "println") -> 0
        else -> null
    }

    private fun toStringRule(expr: Expression): Pair<String, LegacyApiRules.Entry>? {
        val type = receiverType(expr) ?: return null
        if (!source.has(type)) return null
        return rules.call("$type#toString()", false)?.let { type to it }
    }

    private fun stringBody(rule: LegacyApiRules.Entry, operand: Expression) =
        if (rule.nonnull != null && provenNonNull(operand)) rule.nonnull else rule.body

    /** Implicit string conversion of a source value keeps the source's text (`String + value`). */
    private fun planConcatenation(unit: Unit, expr: BinaryExpr) {
        if (expr.operator != BinaryExpr.Operator.PLUS) return
        val text = try { expr.calculateResolvedType().describe() == "java.lang.String" } catch (e: Exception) { false }
        if (!text) return
        for (left in listOf(true, false)) {
            val operand = if (left) expr.left else expr.right
            val (type, rule) = toStringRule(operand) ?: continue
            val body = stringBody(rule, operand)
            unit.exprPlans += Plan(expr, depth(expr)) {
                val current = if (left) expr.left else expr.right
                val converted = instantiate(unit, expr, body, current, emptyList(), null, type, false)
                if (left) expr.setLeft(converted) else expr.setRight(converted)
            }
        }
    }

    private fun planStringArgument(unit: Unit, call: MethodCallExpr, index: Int) {
        val argument = call.arguments.getOrNull(index) ?: return
        val (type, rule) = toStringRule(argument) ?: return
        val body = stringBody(rule, argument)
        unit.exprPlans += Plan(call, depth(call)) {
            call.setArgument(index, instantiate(unit, call, body, call.arguments[index], emptyList(), null, type, false))
        }
    }

    // ---- templates ------------------------------------------------------------------------------------------

    private fun simple(expr: Expression): Boolean = when (expr) {
        is NameExpr, is ThisExpr, is LiteralExpr, is ClassExpr -> true
        is FieldAccessExpr -> simple(expr.scope)
        is EnclosedExpr -> simple(expr.inner)
        is CastExpr -> simple(expr.expression)
        else -> false
    }

    private fun primary(expr: Expression) = expr is MethodCallExpr || expr is FieldAccessExpr || expr is NameExpr ||
        expr is ObjectCreationExpr || expr is ArrayAccessExpr || expr is LiteralExpr || expr is EnclosedExpr ||
        expr is ThisExpr || expr is SuperExpr || expr is ClassExpr || expr is ArrayCreationExpr

    private fun argumentPosition(node: Node): Boolean {
        val parent = node.parentNode.orElse(null) ?: return true
        return parent is MethodCallExpr && parent.arguments.any { it === node } ||
            parent is ObjectCreationExpr && parent.arguments.any { it === node } ||
            parent is ExplicitConstructorInvocationStmt || parent is ExpressionStmt ||
            parent is com.github.javaparser.ast.body.VariableDeclarator ||
            parent is AssignExpr && parent.value === node || parent is EnclosedExpr ||
            parent is com.github.javaparser.ast.stmt.ReturnStmt
    }

    private fun replace(node: Node, replacement: Expression) {
        val value = if (!primary(replacement) && !argumentPosition(node)) EnclosedExpr(replacement) else replacement
        node.replace(value)
    }

    private fun planTemplate(unit: Unit, node: Expression, rule: LegacyApiRules.Entry, scope: Expression?,
                             args: List<Expression>, value: Expression?, owner: String, static: Boolean) {
        val before = node.toString().take(200)
        val body = if (rule.nonnull != null && scope != null && provenNonNull(scope)) rule.nonnull else rule.body
        unit.exprPlans += Plan(node, depth(node)) {
            val currentScope = when (node) {
                is MethodCallExpr -> node.scope.orElse(null)
                is FieldAccessExpr -> node.scope
                is AssignExpr -> (node.target as? FieldAccessExpr)?.scope
                else -> scope
            }
            val currentArgs = when (node) {
                is MethodCallExpr -> node.arguments.toList()
                is ObjectCreationExpr -> node.arguments.toList()
                else -> args
            }
            val currentValue = (node as? AssignExpr)?.value ?: value
            try {
                val replacement = instantiate(unit, node, body, currentScope, currentArgs, currentValue, owner, static)
                if (rule.flag("forward-tail")) {
                    require(replacement is MethodCallExpr && node is MethodCallExpr) { "Expected a variable argument call" }
                    for (extra in currentArgs.drop(1)) replacement.addArgument(extra.clone())
                }
                replace(node, replacement)
                edits += Edit(unit.file, line(node), "forge1710-189-${rule.kind}", before, replacement.toString().take(200))
            } catch (e: IllegalArgumentException) {
                errors += "${where(unit, node)}: ${e.message}"
            }
        }
    }

    private fun instantiate(unit: Unit, site: Node, body: String, scope: Expression?, args: List<Expression>,
                            value: Expression?, owner: String, static: Boolean): Expression {
        val text = expand(body.trim())
        val holder = StaticJavaParser.parseExpression<Expression>("java.util.Objects.requireNonNull($text)") as MethodCallExpr
        val placeholders = holder.findAll(NameExpr::class.java).filter { it.nameAsString.startsWith("$") }
        val counts = placeholders.groupingBy { it.nameAsString }.eachCount()
        for (placeholder in placeholders) {
            val name = placeholder.nameAsString
            if (name == "\$player") {
                placeholder.replace(scopePlayer(site) ?: StaticJavaParser.parseExpression(expand("\$C.LegacyInventories.player()")))
                continue
            }
            val actual: Expression? = when {
                name == "\$r" -> scope
                name == "\$v" -> value
                name.drop(1).all { it.isDigit() } -> args.getOrNull(name.drop(1).toInt())
                    ?: throw IllegalArgumentException("template argument $name is missing in $text")
                else -> throw IllegalArgumentException("unknown template placeholder $name")
            }
            if (actual == null && name == "\$r") {
                val parent = placeholder.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) === placeholder) {
                    parent.removeScope(); continue
                }
                if (static && parent is FieldAccessExpr && parent.scope === placeholder) {
                    parent.replace(NameExpr(parent.nameAsString)); continue
                }
                if (static) throw IllegalArgumentException("static member template uses a receiver: $text")
                val receiver = implicitReceiver(site, owner)?.second
                    ?: throw IllegalArgumentException("no implicit receiver of $owner for $text")
                placeholder.replace(receiver)
                continue
            }
            requireNotNull(actual) { "template placeholder $name has no value in $text" }
            // Only the replaced call itself dispatches through an unqualified super; the template's other uses of the
            // receiver (such as converting an argument with the block's own state mapping) mean the object itself.
            val superReceiver = name == "\$r" && actual is SuperExpr && !actual.typeName.isPresent
            if (superReceiver && (counts[name] ?: 0) > 1) {
                val root = holder.arguments[0]
                if (!(root is MethodCallExpr && root.scope.orElse(null) === placeholder)) {
                    placeholder.replace(ThisExpr())
                    continue
                }
            }
            if ((counts[name] ?: 0) > 1 && !simple(actual) && !superReceiver) {
                throw IllegalArgumentException("template evaluates $name more than once; ${actual} is not side-effect free")
            }
            val copy = actual.clone()
            val parent = placeholder.parentNode.orElse(null)
            val argument = parent is MethodCallExpr && parent.arguments.any { it === placeholder } ||
                parent is ObjectCreationExpr && parent.arguments.any { it === placeholder }
            placeholder.replace(if (!primary(copy) && !argument) EnclosedExpr(copy) else copy)
        }
        return holder.arguments[0].also { it.remove() }
    }

    /**
     * The one player variable in scope at [site] (a parameter of the enclosing method, constructor or lambda, or a
     * local declared before it), the player a source API call implicitly acted for; null when there is none or
     * more than one.
     */
    private fun scopePlayer(site: Node): Expression? {
        val player = "net.minecraft.entity.player.EntityPlayer"
        fun isPlayer(type: com.github.javaparser.ast.type.Type): Boolean = runCatching {
            val resolved = type.resolve()
            resolved.isReferenceType && binaryName(resolved.asReferenceType().typeDeclaration.get()).let {
                it == player || source.has(it) && source.isSubtype(it, player) ||
                    modTypes[it]?.sdkAncestors?.contains(player) == true
            }
        }.getOrDefault(false)
        val found = LinkedHashSet<String>()
        var child: Node = site
        var current: Node? = site.parentNode.orElse(null)
        while (current != null) {
            val here = current
            when (here) {
                is com.github.javaparser.ast.stmt.BlockStmt -> for (stmt in here.statements) {
                    if (stmt === child) break
                    stmt.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                        .filter { it.parentNode.orElse(null)?.parentNode?.orElse(null) === stmt && isPlayer(it.type) }
                        .forEach { found += it.nameAsString }
                }
                is com.github.javaparser.ast.body.CallableDeclaration<*> ->
                    here.parameters.filter { isPlayer(it.type) }.forEach { found += it.nameAsString }
                is com.github.javaparser.ast.expr.LambdaExpr ->
                    here.parameters.filter { !it.type.isUnknownType && isPlayer(it.type) }.forEach { found += it.nameAsString }
            }
            if (here is TypeDeclaration<*> || here is ObjectCreationExpr && here.anonymousClassBody.isPresent) break
            if (here is com.github.javaparser.ast.body.CallableDeclaration<*>) break
            child = here
            current = here.parentNode.orElse(null)
        }
        return found.singleOrNull()?.let { NameExpr(it) }
    }

    // ---- declarations ---------------------------------------------------------------------------------------

    private fun enclosingType(node: Node): String? {
        var current: Node? = node.parentNode.orElse(null)
        while (current != null) {
            val here = current
            if (here is ObjectCreationExpr && here.anonymousClassBody.isPresent) return null
            if (here is TypeDeclaration<*>) return runCatching { binaryName(here.resolve()) }.getOrNull()
            current = here.parentNode.orElse(null)
        }
        return null
    }

    private fun anonymousBase(node: Node): String? {
        val parent = node.parentNode.orElse(null)
        if (parent is ObjectCreationExpr && parent.anonymousClassBody.isPresent) {
            return runCatching { binaryName(parent.type.resolve().asReferenceType().typeDeclaration.get()) }.getOrNull()
        }
        return null
    }

    /** A source display formatter can dereference an optional NBT lookup unconditionally.
     * Retain the formatter for all present values, and let Item supply the ordinary label
     * for an absent value. Do not catch exceptions or change the stack being tested. */
    private fun planOptionalDisplayArgument(unit: Unit, method: MethodDeclaration) {
        val stack = method.getParameter(0).nameAsString
        for (format in method.findAll(MethodCallExpr::class.java)) {
            if (format.nameAsString != "format" || format.arguments.size != 2 ||
                format.scope.orElse(null)?.toString() !in setOf("String","java.lang.String") ||
                format.arguments[0] !is NameExpr && format.arguments[0] !is StringLiteralExpr) continue
            val property = format.arguments[1] as? MethodCallExpr ?: continue
            if (property.arguments.isNotEmpty()) continue
            val lookup = property.scope.orElse(null) as? MethodCallExpr ?: continue
            if ((lookup.arguments.singleOrNull() as? NameExpr)?.nameAsString != stack) continue
            val resolved = runCatching { lookup.resolve() }.getOrNull() ?: continue
            if (!resolved.isStatic || runCatching { paramDesc(resolved) }.getOrNull() != "(Lnet/minecraft/item/ItemStack;)") continue
            val owner = runCatching { binaryName(resolved.declaringType()) }.getOrNull() ?: continue
            val decl = modTypes[owner]?.decl as? TypeDeclaration<*> ?: continue
            val factory = decl.methods.singleOrNull {
                it.nameAsString == resolved.name && it.isStatic && it.parameters.size==1 &&
                    runCatching { paramDesc(it.resolve()) }.getOrNull()=="(Lnet/minecraft/item/ItemStack;)"
            } ?: continue
            val steps = factory.body.orElse(null)?.statements ?: continue
            if (steps.size!=3 || !steps[2].isReturnStmt ||
                steps[2].asReturnStmt().expression.orElse(null)?.isNullLiteralExpr!=true) continue
            val first = (steps[0] as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: continue
            val tag = first.variables.singleOrNull() ?: continue
            val read = tag.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (read.nameAsString!="getTagCompound" || read.arguments.isNotEmpty() ||
                (read.scope.orElse(null) as? NameExpr)?.nameAsString!=factory.getParameter(0).nameAsString) continue
            val branch = steps[1] as? com.github.javaparser.ast.stmt.IfStmt ?: continue
            if (!branch.thenStmt.isReturnStmt || branch.elseStmt.isPresent) continue
            val condition = branch.condition as? BinaryExpr ?: continue
            if (condition.operator!=BinaryExpr.Operator.AND || condition.left.toString() != tag.nameAsString+" != null") continue
            val test = condition.right as? MethodCallExpr ?: continue
            if (test.nameAsString!="hasKey" || (test.scope.orElse(null) as? NameExpr)?.nameAsString!=tag.nameAsString) continue
            val assignment = format.parentNode.orElse(null) as? AssignExpr ?: continue
            if (assignment.value !== format || assignment.operator!=AssignExpr.Operator.ASSIGN || assignment.target !is NameExpr) continue
            val statement = assignment.parentNode.orElse(null) as? ExpressionStmt ?: continue
            val local = generateSequence("displayValue") { it+"_" }.first { it !in unit.tokens }
            val returnType = runCatching { resolved.returnType.asReferenceType().qualifiedName }.getOrNull() ?: continue
            unit.declPlans += {
                val code = property.scope.get().toString()
                property.setScope(NameExpr(local))
                val block = StaticJavaParser.parseBlock(
                    "{ $returnType $local = $code; if ($local == null) return super.getItemStackDisplayName($stack); $statement }")
                statement.replace(block)
            }
            edits += Edit(unit.file,line(lookup),"forge1710-189-optional-display-value",lookup.toString(),"super.getItemStackDisplayName")
        }
    }

    private fun planOverride(unit: Unit, method: MethodDeclaration) {
        if (method.isStatic || method.isPrivate) return
        val ownerName = enclosingType(method)
        val anonymous = if (ownerName == null) anonymousBase(method) else null
        val sdkAncestors: Collection<String> = when {
            ownerName != null -> modTypes[ownerName]?.sdkAncestors ?: return
            anonymous != null -> if (source.has(anonymous)) source.ancestors(anonymous)
                else modTypes[anonymous]?.let { it.sdkAncestors } ?: return
            else -> return
        }
        val resolved = try { method.resolve() } catch (e: Exception) { unresolvedAt(unit, method.name, e); return }
        val params = try { paramDesc(resolved) } catch (e: Exception) { unresolvedAt(unit, method.name, e); return }
        val name = method.nameAsString
        val modType = ownerName?.let { modTypes[it] }
        val sdkOwner = modType?.libraryOverrides?.get(name + params)
            ?: sourceOverrideOwner(sdkAncestors, name, params)
            ?: sdkAncestors.firstOrNull { up ->
                rules.override("$up#$name$params") != null && source.declaredMethods(up).any {
                    it.name == name && it.params == params && !it.isStatic
                }
            } ?: return
        if (sdkOwner == "net.minecraft.item.Item" && name == "getItemStackDisplayName" &&
            params == "(Lnet/minecraft/item/ItemStack;)" && !method.isAbstract) {
            planOptionalDisplayArgument(unit,method)
        }
        if (sdkOwner == "codechicken.lib.data.MCDataInput" && name == "readVarShort" && params == "()" &&
            target.visibleMethod(sdkOwner, "readUByte", "()")?.desc == "()S") {
            LegacyVarShort.wideExtension(method)?.let { extension ->
                unit.exprPlans += Plan(extension, depth(extension)) { extension.setName("readUByte") }
                edits += Edit(unit.file, line(extension), "forge1710-189-varshort-extension", "readUShort()", "readUByte()")
            }
        }
        // A rule for the method's first declaration also covers SDK subclasses that redeclare it.
        val exact = "$sdkOwner#$name$params"
        val key = if (rules.override(exact) != null || modType?.libraryOverrides?.containsKey(name + params) == true) exact
            else sdkAncestors.filter { owner ->
                source.declaredMethods(owner).any { it.name == name && it.params == params && !it.isStatic && it.isVisible }
            }.map { "$it#$name$params" }.firstOrNull { rules.override(it) != null } ?: exact
        usedKeys += key
        val viaMod = modType != null && modType.modAncestors.any { modTypes[it]?.declared?.contains(name + params) == true }
        val rule = rules.override(key)
        if (rule != null) {
            if (rule.flag("empty-only") && method.body.orElse(null)?.statements?.isEmpty() != true) {
                errors += "${where(unit, method)}: removed callback $key has a live body"
                return
            }
            rule.flags["unused"]?.let { index ->
                val parameter = method.parameters[index.toInt()].nameAsString
                val usesParameter = method.body.orElse(null)?.findAll(NameExpr::class.java)
                    ?.any { it.nameAsString == parameter } == true
                if (usesParameter) {
                    errors += "${where(unit, method)}: override $key uses source callback data that the target does not provide"
                    return
                }
            }
            applyOverride(unit, method, rule, key, modType, viaMod)
            return
        }
        if (inheritedNames(sdkOwner).contains("$name/${method.parameters.size}")) {
            if (!viaMod) unit.declPlans += { stripOverride(method) }
            return
        }
        val mappedOwner = mapType(sdkOwner)
        if (isCompat(mappedOwner)) return
        target.visibleMethod(mappedOwner, name, mapDesc(params))?.let { found ->
            if (found.isFinal) {
                errors += "${where(unit, method)}: override $key is final in the target"
                return
            }
            val declared = source.findMethod(sdkOwner, name, params) ?: return
            val before = mapDesc(declared.desc).substringAfter(')')
            val after = found.desc.substringAfter(')')
            if (returnFits(before, after)) {
                if (method.isProtected && found.flags and PUBLIC != 0 && declared.flags and PUBLIC == 0) {
                    unit.declPlans += { method.setProtected(false).setPublic(true) }
                    edits += Edit(unit.file, line(method), "forge1710-189-public-override", key, "public $name")
                }
                if (!viaMod) planCheckedSuperExceptions(unit, method, declared, found)
                else viaModOverrides += ViaModOverride(unit, method, name + params)
                if (!viaMod) planBridgedParameters(unit, method, modType, name, params)
                return
            }
            errors += "${where(unit, method)}: override $key must now return $after instead of $before"
            return
        }
        val renamed = renames.method(key)
        if (renamed != null && target.visibleMethod(mappedOwner, renamed, mapDesc(params)) != null) {
            if (srgOverrideName(sdkOwner, name, params) == renamed) {
                planSrgOverride(unit, method, modType, name, renamed, params)
                return
            }
            if (!viaMod) modType?.added?.add("$renamed/${method.parameters.size}")
            if (!viaMod) unit.declPlans += {
                stripOverride(method)
                val bridge = fresh(method)
                bridge.setName(renamed)
                bridge.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "SideOnly" }
                bridge.addMarkerAnnotation("Override")
                bridge.modifiers.removeIf { it.keyword == Modifier.Keyword.ABSTRACT || it.keyword == Modifier.Keyword.FINAL }
                val call = MethodCallExpr(null, name, NodeList(method.parameters.map { NameExpr(it.nameAsString) as Expression }))
                bridge.setBody(com.github.javaparser.ast.stmt.BlockStmt(NodeList(
                    if (method.type.isVoidType) ExpressionStmt(call) else com.github.javaparser.ast.stmt.ReturnStmt(call))))
                insertAfter(method, bridge)
                edits += Edit(unit.file, line(method), "forge1710-189-srg-bridge", name, renamed)
            }
            return
        }
        val ret = source.findMethod(sdkOwner, name, params)?.desc?.substringAfter(')')
        val sideOnly = method.annotations.filter { it.nameAsString.endsWith("SideOnly") }.map { sideOnlyText(it) }
        if (ret != null) derived.override(sdkOwner, mappedOwner, name, params, ret, renamed, sideOnly)?.let { bridge ->
            applyOverride(unit, method, bridge, key, modType, viaMod)
            return
        }
        // A compatibility superclass that keeps the source class declares the source member: the override stays.
        val base = modType?.let { compatBase(it) }
        val replaced = modType?.let { replacedBase(it) }
        if (base != null && replaced != null && (replaced == sdkOwner || source.isSubtype(replaced, sdkOwner)) &&
            compatSignature(method) in compatDeclares(base)) return
        errors += "${where(unit, method)}: override $key has no target counterpart or rule"
    }

    private fun planSrgOverride(
        unit: Unit, method: MethodDeclaration, modType: ModType?, name: String, renamed: String, params: String
    ) {
        val owner = method.parentNode.orElseThrow()
        val related = modType?.let { type -> modTypes.values.filter {
            it.name in type.modAncestors || type.name in it.modAncestors
        }.map { it.decl } }.orEmpty()
        val collision = (listOf(owner) + related).any { type ->
            type.childNodes.filterIsInstance<MethodDeclaration>().any { existing ->
                existing.nameAsString == renamed && existing.parameters.size == method.parameters.size &&
                    runCatching { mapDesc(paramDesc(existing.resolve())) == mapDesc(params) }.getOrDefault(true)
            }
        }
        if (collision) {
            errors += "${where(unit, method)}: cannot migrate $name$params to $renamed: a mod declaration already uses that signature"
            return
        }

        // ForgeGradle reobfuscates the target spelling back to the existing SRG name. A wrapper would
        // compile in MCP names but introduce a duplicate descriptor in the distributable class.
        modType?.renamedAway?.add("$name/${method.parameters.size}")
        modType?.added?.add("$renamed/${method.parameters.size}")
        unit.declPlans += {
            method.setName(renamed)
            edits += Edit(unit.file, line(method), "forge1710-189-srg-override-rename", name, renamed)
        }
    }

    private class ViaModOverride(val unit: Unit, val method: MethodDeclaration, val signature: String)
    private val viaModOverrides = ArrayList<ViaModOverride>()
    /** Checked exceptions a mod method now declares because the target method it calls through super does. */
    private val addedThrows = HashMap<String, Set<String>>()

    /**
     * A mod override that calls super where the super method is a mod override that now throws a checked
     * exception (a GUI base class whose mouseClicked calls the target's) declares it as well, down the hierarchy.
     */
    private fun planCommandComparison(unit: Unit, method: MethodDeclaration) {
        if (!method.isPublic || method.isStatic || method.nameAsString!="compareTo" ||
            method.typeAsString!="int" || method.parameters.size!=1) return
        val owner = modTypes[enclosingType(method)] ?: return
        val command = "net.minecraft.command.ICommand"
        if (command !in owner.sdkAncestors ||
            target.classes[command]?.signature?.contains("Ljava/lang/Comparable<Lnet/minecraft/command/ICommand;>;") != true ||
            runCatching { paramDesc(method.resolve()) }.getOrNull() != "(Ljava/lang/Object;)") return
        if ("compareTo(Lnet/minecraft/command/ICommand;)" in owner.declared) {
            errors += "${where(unit,method)}: competing typed command comparator"
            return
        }
        val arg=method.getParameter(0)
        unit.declPlans += { arg.setType(StaticJavaParser.parseClassOrInterfaceType(command)) }
        edits += Edit(unit.file,line(arg),"forge1710-189-comparable-command","java.lang.Object",command)
    }

    private fun planCommandContracts() {
        // CommandException became checked in the target. Subcommand interfaces do not
        // necessarily extend ICommand, though their implementations use the same SDK calls.
        val exception = "net.minecraft.command.CommandException"
        if (source.classes[exception]?.superName != "java.lang.RuntimeException" ||
            target.classes[exception]?.superName != "java.lang.Exception") return
        val signature = "(Lnet/minecraft/command/ICommandSender;[Ljava/lang/String;)"
        val required = mutableSetOf<MethodDeclaration>()
        for (type in modTypes.values) {
            val decl = type.decl as? TypeDeclaration<*> ?: continue
            for (method in decl.methods) {
                if (!method.type.isVoidType || method.parameters.size != 2 || !method.body.isPresent ||
                    runCatching { paramDesc(method.resolve()) }.getOrNull() != signature) continue
                if (sourceOverrideOwner(type.sdkAncestors,method.nameAsString,signature) != null) continue
                val contracts = type.modAncestors.mapNotNull { modTypes[it] }.filter { it.isInterface &&
                    method.nameAsString + signature in it.declared }
                if (contracts.isEmpty()) continue
                val usesCommands = bodyThrows(method,listOf(exception)) ||
                    method.findAll(MethodCallExpr::class.java).any { call ->
                        runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() ==
                            "net.minecraft.command.CommandBase" && call.nameAsString.startsWith("parse")
                    }
                if (!usesCommands) continue
                required += method
                for (contract in contracts) {
                    val owner = contract.decl as? TypeDeclaration<*> ?: continue
                    required += owner.methods.filter { it.nameAsString == method.nameAsString &&
                        runCatching { paramDesc(it.resolve()) }.getOrNull() == signature }
                }
            }
        }
        for (method in required) {
            val type = modTypes[enclosingType(method)] ?: continue
            if (method.thrownExceptions.any { runCatching {
                    targetSubtype(exception,it.resolve().asReferenceType().qualifiedName)
                }.getOrDefault(false) }) continue
            type.unit.declPlans += { method.addThrownException(StaticJavaParser.parseClassOrInterfaceType(exception)) }
            edits += Edit(type.unit.file,line(method),"forge1710-189-checked-command",method.nameAsString,exception)
        }
    }

    private fun propagateSuperExceptions() {
        val done = HashSet<ViaModOverride>()
        var changed = true
        while (changed) {
            changed = false
            for (item in viaModOverrides) {
                if (item in done) continue
                val owner = enclosingType(item.method) ?: continue
                val name = item.method.nameAsString
                val inherited = item.method.findAll(MethodCallExpr::class.java).filter { call ->
                    val scope = call.scope.orElse(null)
                    scope is SuperExpr && !scope.typeName.isPresent && call.nameAsString == name &&
                        generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                            .takeWhile { it !== item.method }.none { it is MethodDeclaration || it is TryStmt || it is LambdaExpr }
                }.flatMap { call ->
                    val called = runCatching { call.resolve() }.getOrNull() ?: return@flatMap emptyList<String>()
                    val calledOwner = runCatching { binaryName(called.declaringType()) }.getOrNull() ?: return@flatMap emptyList<String>()
                    val signature = runCatching { called.name + paramDesc(called) }.getOrNull()
                    addedThrows["$calledOwner#$signature"].orEmpty()
                }.toSet()
                if (inherited.isEmpty()) continue
                done += item
                changed = true
                addedThrows["$owner#${item.signature}"] = inherited
                val declared = item.method.thrownExceptions.mapNotNull {
                    runCatching { javaClass(it.resolve().asReferenceType().qualifiedName) }.getOrNull()
                }
                val added = inherited.filter { exception ->
                    val type = javaClass(exception) ?: return@filter true
                    declared.none { it.isAssignableFrom(type) }
                }
                if (added.isEmpty()) continue
                item.unit.declPlans += {
                    for (exception in added) item.method.addThrownException(StaticJavaParser.parseClassOrInterfaceType(exception))
                    edits += Edit(item.unit.file, line(item.method), "forge1710-189-checked-super-call", "$owner#${item.signature}",
                        added.joinToString(", "))
                }
            }
        }
    }

    // Overridden callbacks can declare the SDK's new IOException. An unrelated helper cannot
    // widen its contract, so a direct super call in it propagates the failure as UncheckedIOException.
    private fun planCheckedSuperHelper(unit: Unit, call: MethodCallExpr, params: String) {
        val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return
        val method = statement.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return
        if (method.nameAsString == call.nameAsString && runCatching { paramDesc(method.resolve()) }.getOrNull() == params) return
        if (method.thrownExceptions.any { runCatching {
            javaClass(it.resolve().asReferenceType().qualifiedName)?.isAssignableFrom(java.io.IOException::class.java)
        }.getOrNull() == true }) return
        if (generateSequence(statement.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                .takeWhile { it !== method }.any { it is TryStmt || it is LambdaExpr }) return
        val error = generateSequence("modporterIo") { it + "_" }.first { it !in unit.tokens }
        unit.declPlans += {
            val wrapped = StaticJavaParser.parseStatement(
                "try {} catch (java.io.IOException $error) { throw new java.io.UncheckedIOException($error); }"
            ).asTryStmt()
            wrapped.tryBlock.addStatement(statement.clone())
            statement.replace(wrapped)
        }
        edits += Edit(unit.file, line(call), "forge1710-189-checked-super-helper", call.nameAsString, "UncheckedIOException")
    }

    private fun planCheckedSuperExceptions(
        unit: Unit, method: MethodDeclaration, before: LegacySdkIndex.Member, after: LegacySdkIndex.Member
    ) {
        val declared = method.thrownExceptions.mapNotNull {
            runCatching { mapType(binaryName(it.resolve().asReferenceType().typeDeclaration.get())) }.getOrNull()
        }
        val added = (after.exceptions - before.exceptions.toSet()).filter { exception ->
            targetChecked(exception) && declared.none { targetSubtype(exception, it) }
        }
        if (added.isEmpty()) return

        val callsOverriddenMethod = method.findAll(MethodCallExpr::class.java).any { call ->
            val scope = call.scope.orElse(null)
            if (scope !is SuperExpr || scope.typeName.isPresent || call.nameAsString != before.name) return@any false
            val context = generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                .takeWhile { it !== method }.toList()
            if (context.any { it is MethodDeclaration || it is TryStmt }) return@any false
            val called = runCatching { call.resolve() }.getOrNull() ?: return@any false
            runCatching {
                binaryName(called.declaringType()) == before.owner && paramDesc(called) == before.params
            }.getOrDefault(false)
        }
        if (!callsOverriddenMethod && !bodyThrows(method, added)) return
        enclosingType(method)?.let { addedThrows["$it#${before.name}${before.params}"] = added.toSet() }
        unit.declPlans += {
            for (name in added) method.addThrownException(StaticJavaParser.parseClassOrInterfaceType(name))
            edits += Edit(unit.file, line(method), "forge1710-189-checked-super-call",
                before.owner + "#" + before.name + before.params, added.joinToString(", "))
        }
    }

    /**
     * Whether the target class [name] is a checked exception (a source unchecked one may be: the source command
     * exceptions were runtime exceptions), judged by its first ancestor outside the SDK.
     */
    private fun targetChecked(name: String): Boolean {
        var current: String? = name
        val seen = HashSet<String>()
        while (current != null && seen.add(current)) {
            javaClass(current)?.let { return Exception::class.java.isAssignableFrom(it) && !RuntimeException::class.java.isAssignableFrom(it) }
            current = target.classes[current]?.superName
        }
        return false
    }

    /** Whether target class [name] is [ancestor] or extends it, through SDK classes and then java.* classes. */
    private fun targetSubtype(name: String, ancestor: String): Boolean {
        if (name == ancestor || target.isSubtype(name, ancestor)) return true
        val ancestorClass = javaClass(ancestor) ?: return false
        var current: String? = name
        val seen = HashSet<String>()
        while (current != null && seen.add(current)) {
            javaClass(current)?.let { return ancestorClass.isAssignableFrom(it) }
            current = target.classes[current]?.superName
        }
        return false
    }

    /**
     * Whether the override's own body (outside nested declarations, lambdas and try blocks) can throw one of the
     * target's newly checked [added] exceptions: a throw of such a type, or a call to an SDK method whose target
     * namesakes declare one. The source let them propagate unchecked; the override now declares them.
     */
    private fun bodyThrows(method: MethodDeclaration, added: List<String>): Boolean {
        fun direct(node: Node) = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .takeWhile { it !== method }
            .none { it is MethodDeclaration || it is TryStmt || it is LambdaExpr || it is ObjectCreationExpr && it.anonymousClassBody.isPresent }
        fun covered(exception: String) = added.any { targetSubtype(exception, it) }
        val throws = method.findAll(com.github.javaparser.ast.stmt.ThrowStmt::class.java).any { stmt ->
            direct(stmt) && runCatching {
                covered(mapType(binaryName(stmt.expression.calculateResolvedType().asReferenceType().typeDeclaration.get())))
            }.getOrDefault(false)
        }
        if (throws) return true
        return method.findAll(MethodCallExpr::class.java).any { call ->
            if (!direct(call)) return@any false
            val called = runCatching { call.resolve() }.getOrNull() ?: return@any false
            val owner = runCatching { binaryName(called.declaringType()) }.getOrNull() ?: return@any false
            source.has(owner) && target.declaredMethods(mapType(owner))
                .any { it.name == call.nameAsString && it.exceptions.any(::covered) }
        }
    }

    /** SideOnly as fully qualified source text, so a generated bridge carries it without an import. */
    private fun sideOnlyText(annotation: com.github.javaparser.ast.expr.AnnotationExpr): String {
        val value = annotation.toString().substringAfter('(', "").substringBeforeLast(')', "")
        val side = value.substringAfterLast('.').trim()
        return "@net.minecraftforge.fml.relauncher.SideOnly(net.minecraftforge.fml.relauncher.Side.$side)"
    }

    private fun applyOverride(unit: Unit, method: MethodDeclaration, rule: LegacyApiRules.Entry, key: String,
                              modType: ModType?, viaMod: Boolean) {
        val name = method.nameAsString
        run {
            val renamed = rule.flags["rename"]
            if (renamed != null) {
                modType?.renamedAway?.add("$name/${method.parameters.size}")
                modType?.added?.add("$renamed/${method.parameters.size}")
            }
            if (!viaMod) modType?.added?.addAll(members(rule.body).map { memberName(it) })
            unit.declPlans += {
                if (renamed != null) {
                    method.setName(renamed)
                    if (!viaMod && !rule.flag("retain") && !hasModDeclaration(modType, renamed, method.parameters.size)) {
                        stripOverride(method)
                    }
                } else if (!viaMod && !rule.flag("retain")) stripOverride(method)
                if (!viaMod && rule.body.isNotBlank()) addMembers(unit, method, rule.body, renamed ?: name, modType)
                edits += Edit(unit.file, line(method), "forge1710-189-override", key, renamed ?: "bridge")
            }
        }
    }

    /**
     * Target descriptors of a call's arguments: each argument's own static type (a `null` literal as `null`), else the
     * declared source parameter, so overload resolution is replayed with what the compiler will see.
     */
    private fun argumentDescs(arguments: List<Expression>, params: String): List<String> {
        val declared = LegacyDerivedRules.split(mapDesc(params))
        return arguments.mapIndexed { index, argument ->
            if (argument is com.github.javaparser.ast.expr.NullLiteralExpr) "null"
            else runCatching { mapDesc("(" + desc(argument.calculateResolvedType()) + ")").let { it.substring(1, it.length - 1) } }
                .getOrNull()?.takeIf { it.isNotEmpty() } ?: declared.getOrElse(index) { declared.lastOrNull() ?: "Ljava/lang/Object;" }
        }
    }

    /**
     * The target member that Java's overload resolution picks for [arguments] among [candidates] (strict and loose
     * invocation, then variable arity), when exactly one most specific member applies: the library widened a
     * parameter (a type to its supertype, a trailing array to varargs) and the unchanged source still compiles to it.
     */
    private fun widenedOverload(candidates: List<LegacySdkIndex.Member>, arguments: List<String>): LegacySdkIndex.Member? {
        fun applicable(member: LegacySdkIndex.Member, boxing: Boolean, varargs: Boolean): List<String>? {
            val params = LegacyDerivedRules.split(member.params)
            if (!varargs) {
                if (params.size != arguments.size) return null
                return params.takeIf { arguments.indices.all { i -> convertible(arguments[i], params[i], boxing) } }
            }
            if (member.flags and VARARGS == 0 || params.isEmpty() || arguments.size < params.size - 1) return null
            val fixed = params.dropLast(1)
            val element = params.last().removePrefix("[")
            val expanded = fixed + List(arguments.size - fixed.size) { element }
            return expanded.takeIf { arguments.indices.all { i -> convertible(arguments[i], expanded[i], true) } }
        }
        for ((boxing, varargs) in listOf(false to false, true to false, true to true)) {
            val found = candidates.mapNotNull { member -> applicable(member, boxing, varargs)?.let { member to it } }
            if (found.isEmpty()) continue
            val specific = found.filter { (_, mine) ->
                found.all { (_, other) -> mine.indices.all { i -> convertible(mine[i], other[i], false) } }
            }
            return specific.singleOrNull()?.first
        }
        return null
    }

    /** Method invocation conversion of a value of descriptor [from] to a parameter of descriptor [to]. */
    private fun convertible(from: String, to: String, boxing: Boolean): Boolean {
        if (from == to) return true
        val reference = to.startsWith("L") || to.startsWith("[")
        if (from == "null") return reference
        if (from.length == 1 && to.length == 1) return to in (PRIMITIVE_WIDENING[from] ?: "")
        if (from.length == 1) return boxing && reference && BOXES[from]?.let { convertible(it, to, false) } == true
        if (to.length == 1) return boxing && BOXES[to] == from
        if (to == "Ljava/lang/Object;") return true
        if (from.startsWith("[")) {
            if (to == "Ljava/lang/Cloneable;" || to == "Ljava/io/Serializable;") return true
            if (!to.startsWith("[")) return false
            val a = from.substring(1); val b = to.substring(1)
            return if (a.length == 1 || b.length == 1) a == b else convertible(a, b, false)
        }
        if (to.startsWith("[")) return false
        val a = from.substring(1, from.length - 1).replace('/', '.')
        val b = to.substring(1, to.length - 1).replace('/', '.')
        modTypes[a]?.let { mod ->
            return (mod.modAncestors + mod.sdkAncestors.map { mapType(it) }).any { it == b || target.has(it) && target.isSubtype(it, b) }
        }
        if (target.has(a)) return target.isSubtype(a, b)
        val classes = javaClass(a) to javaClass(b)
        return classes.first != null && classes.second != null && classes.second!!.isAssignableFrom(classes.first!!)
    }

    /** True when a value of descriptor [actual] can stand where [expected] is declared (same type or a subtype). */
    private fun returnFits(actual: String, expected: String): Boolean {
        if (actual == expected) return true
        if (!actual.startsWith("L") || !expected.startsWith("L")) return false
        val a = actual.substring(1, actual.length - 1).replace('/', '.')
        val b = expected.substring(1, expected.length - 1).replace('/', '.')
        return b == "java.lang.Object" || target.has(a) && target.isSubtype(a, b)
    }

    private fun hasModDeclaration(type: ModType?, name: String, arity: Int): Boolean =
        type != null && type.modAncestors.any { modTypes[it]?.declaredNames?.contains("$name/$arity") == true }

    /** A copy without lexical-preservation text, so later changes to it print (a plain clone prints the original). */
    private fun <T : Node> fresh(node: T): T {
        @Suppress("UNCHECKED_CAST")
        val copy = node.clone() as T
        copy.walk { if (it.containsData(LexicalPreservingPrinter.NODE_TEXT_DATA)) it.removeData(LexicalPreservingPrinter.NODE_TEXT_DATA) }
        return copy
    }

    private fun stripOverride(method: MethodDeclaration) {
        method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
    }

    private fun members(body: String): List<BodyDeclaration<*>> {
        if (body.isBlank()) return emptyList()
        val text = body.replace("\$C", "C__")
        val parsed = StaticJavaParser.parse("class Holder__ { $text\n}")
        return parsed.getType(0).members.toList()
    }

    private fun memberName(member: BodyDeclaration<*>): String = when (member) {
        is MethodDeclaration -> member.nameAsString + "/" + member.parameters.size
        is FieldDeclaration -> member.variables.first().nameAsString
        else -> member.toString()
    }

    /** Parse [body] in target terms and add its members next to [anchor] or into [type]. */
    private fun addMembers(unit: Unit, anchor: MethodDeclaration?, body: String, legacyName: String, type: ModType?,
                           into: Node? = null) {
        val text = expand(body).replace("\$self", legacyName)
        val parsed = StaticJavaParser.parse("class Holder__ { $text\n}").getType(0).members.toList()
        for (member in parsed) {
            val copy = member.clone()
            if (anchor != null) insertAfter(anchor, copy) else addTo(into!!, copy)
        }
    }

    private fun insertAfter(anchor: BodyDeclaration<*>, member: BodyDeclaration<*>) {
        val parent = anchor.parentNode.orElse(null)
        @Suppress("UNCHECKED_CAST")
        val list = when (parent) {
            is TypeDeclaration<*> -> parent.members
            is ObjectCreationExpr -> parent.anonymousClassBody.get()
            else -> error("member without a body")
        } as NodeList<BodyDeclaration<*>>
        list.addAfter(member, anchor)
    }

    private fun addTo(owner: Node, member: BodyDeclaration<*>) {
        when (owner) {
            is TypeDeclaration<*> -> owner.addMember(member)
            is ObjectCreationExpr -> owner.anonymousClassBody.get().add(member)
        }
    }

    /** Topmost mod classes below [owner]: no mod superclass of theirs is already below [owner]. */
    private fun topmost(owner: String): List<ModType> = modTypes.values.filter { type ->
        !type.isInterface && type.decl !is EnumDeclaration && owner in type.sdkAncestors &&
            type.modAncestors.none { modTypes[it]?.let { up -> !up.isInterface && owner in up.sdkAncestors } == true }
    }

    private fun wanted(entry: LegacyApiRules.Entry): Boolean {
        val keys = entry.flags["used"].orEmpty().split(';').filter { it.isNotBlank() } +
            listOfNotNull(entry.key.takeIf { '#' in it })
        return entry.flag("always") || keys.any { LegacyApiRules.normalizeKey(it) in usedKeys }
    }

    private fun topmostFor(type: ModType, owner: String) = !type.isInterface && type.decl !is EnumDeclaration &&
        owner in type.sdkAncestors &&
        type.modAncestors.none { modTypes[it]?.let { up -> !up.isInterface && owner in up.sdkAncestors } == true }

    /** Re-declare legacy members on topmost mod classes; the most derived owner wins for each member. */
    private fun planInheritance() {
        for (type in modTypes.values) {
            val decl = type.decl as? TypeDeclaration<*> ?: continue
            val applicable = rules.inherits.filter { topmostFor(type, it.owner) && wanted(it) }
            if (applicable.isEmpty()) continue
            for (entry in applicable.filter { it.kind == "inherit-implements" }) {
                val iface = expand(entry.body.trim())
                if (decl is ClassOrInterfaceDeclaration && type.interfaces.none { canonical(mapType(it)) == iface } &&
                    decl.implementedTypes.none { it.nameWithScope == iface }) {
                    type.unit.declPlans += { decl.addImplementedType(iface) }
                }
            }
            val chosen = LinkedHashMap<String, LegacyApiRules.Entry>()
            // A compatibility superclass keeps the source class's own members; the mod class inherits them from it.
            val fromBase = compatBase(type)?.let { compatDeclares(it) }.orEmpty()
            for (entry in applicable.filter { it.kind == "inherit" }) {
                if (entry.flag("stateless") && statefulBelow(type, entry.owner, entry.flags["stateless"].orEmpty())) continue
                if (members(entry.body).any { compatSignature(it) in fromBase }) continue
                for (name in members(entry.body).map { memberName(it) }) {
                    val previous = chosen[name]
                    if (previous == null || source.isSubtype(entry.owner, previous.owner)) chosen[name] = entry
                }
            }
            for (entry in chosen.values.distinct()) {
                val names = members(entry.body).map { memberName(it) }
                if (names.any { chosen[it] !== entry }) continue
                if (names.any { it in type.declaredNames && it !in type.renamedAway || it in type.added }) continue
                type.unit.declPlans += { addMembers(type.unit, null, entry.body, "", type, decl) }
                names.forEach { type.added += it }
            }
        }
    }

    private fun planModClasses() {
        for (entry in rules.entries.filter { it.kind == "modclass" }) {
            for (type in modTypes.values) {
                val decl = type.decl as? TypeDeclaration<*> ?: continue
                if (decl.annotations.none { it.nameAsString == "Mod" || it.nameAsString.endsWith(".Mod") }) continue
                val body = entry.body.replace("\$class", decl.nameAsString)
                val names = members(body).map { memberName(it) }
                if (names.any { it in type.declaredNames || it in type.added }) continue
                type.unit.declPlans += { addMembers(type.unit, null, body, "", type, decl) }
                type.added += names
            }
        }
    }

    /** True when a target SDK class between [type] and [owner] declares [method] (it owns its own state). */
    /** The compatibility class a superclass rule puts under the SDK end of this type's mod class chain, if any. */
    private fun compatBase(type: ModType): String? {
        var name = type.superName
        val seen = HashSet<String>()
        while (name != null && name in modTypes && seen.add(name)) name = modTypes[name]?.superName
        if (name == null) return null
        val base = rules.superclasses[name]?.let { expand(it.trim()) } ?: mapType(name).takeIf { isCompat(it) } ?: return null
        return base.removePrefix("$compat.")
    }

    /** The source SDK class a superclass rule replaces at the SDK end of this type's mod class chain, if any. */
    private fun replacedBase(type: ModType): String? {
        var name = type.superName
        val seen = HashSet<String>()
        while (name != null && name in modTypes && seen.add(name)) name = modTypes[name]?.superName
        return name?.takeIf { it in rules.superclasses || source.has(it) && isCompat(mapType(it)) }
    }

    /** A member as [compatDeclares] spells it: a field's name, a method's name with its simple parameter types. */
    private fun compatSignature(member: BodyDeclaration<*>): String = when (member) {
        is MethodDeclaration -> member.nameAsString +
            member.parameters.joinToString(",", "(", ")") { simpleTypeName(it.type.asString()) + if (it.isVarArgs) "[]" else "" }
        is FieldDeclaration -> member.variables.first().nameAsString
        else -> member.toString()
    }

    private fun statefulBelow(type: ModType, owner: String, method: String): Boolean {
        val chain = generateSequence(type.superName) { modTypes[it]?.superName ?: source.classes[it]?.superName }
            .takeWhile { it != owner }.filter { source.has(it) }.map { mapType(it) }.toList()
        return chain.any { cls -> target.declaredMethods(cls).any { it.name == method } }
    }

    private fun planImplementations() {
        for (entry in rules.implementations) {
            val all = members(entry.body)
            for (type in topmost(entry.owner)) {
                // A target SDK superclass may already implement a member concretely (an inventory extending a vanilla one).
                val classes = type.sdkAncestors.map { mapType(it) }.filter { target.classes[it]?.isInterface == false }
                val needed = all.filter { member ->
                    val name = memberName(member)
                    val inherited = type.modAncestors.any { modTypes[it]?.declaredNames?.contains(name) == true }
                    val concrete = member is MethodDeclaration && classes.any { base -> target.ancestors(base).any { up ->
                        target.declaredMethods(up).any { it.name == member.nameAsString && !it.isAbstract &&
                            argumentCount(it.desc) == member.parameters.size }
                    } }
                    name !in type.declaredNames && name !in type.added && !inherited && !concrete
                }
                if (needed.isEmpty()) continue
                val body = needed.joinToString("\n\n") { it.toString().replace("C__", "\$C") }
                type.unit.declPlans += { addMembers(type.unit, null, body, "", type, type.decl) }
                needed.forEach { type.added += memberName(it) }
            }
        }
    }

    /** Every concrete mod class must implement the target SDK's abstract methods after the port. */
    private fun verifyAbstracts() {
        for (type in modTypes.values) {
            if (type.isInterface || type.isAbstract || type.decl is EnumDeclaration) continue
            val available = HashSet<String>()
            (listOf(type.name) + type.modAncestors).forEach { name ->
                modTypes[name]?.let { available += it.declaredNames; available += it.added }
            }
            // A compatibility superclass replacing a source SDK class implements that class's target abstracts itself.
            val replaced = replacedBase(type)
            val classes = type.sdkAncestors.filter { it != replaced }.map { mapType(it) }
                .filter { !isCompat(it) && target.has(it) && target.classes[it]?.isInterface == false }
            // A source SDK superclass's interface binds the port only where the target superclass still has it.
            val declaredInterfaces = (listOf(type.name) + type.modAncestors).flatMap { modTypes[it]?.interfaces.orEmpty() }
                .filter { source.has(it) }.map { mapType(it) }.filter { !isCompat(it) && target.has(it) }
            val mapped = (classes + declaredInterfaces).flatMap { target.ancestors(it) }.distinct()
            val required = mapped.flatMap { target.declaredMethods(it) }.filter { it.isAbstract }.distinctBy { it.name + it.params }
            for (missing in required) {
                if ("${missing.name}/${argumentCount(missing.desc)}" in available) continue
                val concrete = classes.any { base -> target.ancestors(base).any { up ->
                    target.declaredMethods(up).any { it.name == missing.name && it.params == missing.params && !it.isAbstract }
                } }
                if (concrete) continue
                errors += "${rel(type.unit.file)}: ${type.name} lacks target abstract ${missing.owner}#${missing.name}${missing.desc}"
            }
        }
    }

    private fun argumentCount(desc: String): Int {
        var count = 0
        var i = 1
        while (desc[i] != ')') {
            while (desc[i] == '[') i++
            if (desc[i] == 'L') i = desc.indexOf(';', i)
            i++; count++
        }
        return count
    }

    // ---- application ----------------------------------------------------------------------------------------

    private fun apply(unit: Unit, before: String): String {
        val formattedBefore = if (unit.cu.containsData(LexicalPreservingPrinter.NODE_TEXT_DATA)) null else unit.cu.toString()
        for ((type, mapped) in unit.typePlans.sortedByDescending { depth(it.first) }) {
            val originalName = type.nameWithScope
            val top = canonical(mapped.substringBefore('$'))
            val written = if (top in unit.simpleUsable) canonical(mapped).removePrefix(top.substringBeforeLast('.') + ".")
                else canonical(mapped)
            val replacement = StaticJavaParser.parseClassOrInterfaceType(written)
            // A target class that no longer has type parameters takes no type arguments.
            type.typeArguments.ifPresent {
                if (!target.has(mapped) || typeParameterCount(target, mapped) > 0) replacement.setTypeArguments(it)
            }
            val token = type.name.tokenRange.orElse(null)?.begin
            if (type.scope.isEmpty && replacement.scope.isEmpty && token != null) {
                // Declaration types can share their original token across several declarators, including arrays.
                token.setText(replacement.nameAsString)
                type.name.setIdentifier(replacement.nameAsString)
            } else {
                try {
                    type.replace(replacement)
                } catch (e: UnsupportedOperationException) {
                    type.setScope(replacement.scope.orElse(null))
                    type.setName(replacement.name)
                }
            }
            edits += Edit(unit.file, line(type), "forge1710-189-type", originalName, canonical(mapped))
        }
        for (plan in unit.exprPlans.sortedByDescending { it.depth }) plan.run()
        unit.declPlans.forEach { it() }
        rewriteImports(unit)
        unshadowQualifiers(unit)
        val lexical = print(unit.cu)
        if (formattedBefore == lexical) return before
        val printed = syntaxParser.parse(lexical)
        if (printed.isSuccessful) {
            // JavaParser can successfully reparse text that silently retained a field's old
            // type argument or array component when its replacement was qualified.
            // Removing @Override after a marker annotation can concatenate the remaining
            // annotation and the access modifier. Check the parsed declaration, not just syntax.
            fun annotations(cu: CompilationUnit) = cu.findAll(MethodDeclaration::class.java).map { method ->
                method.annotations.map { it.nameAsString } to method.modifiers.map { it.keyword }
            }
            if (annotations(printed.result.orElseThrow()) != annotations(unit.cu)) {
                val restored = unit.cu.toString()
                if (syntaxParser.parse(restored).isSuccessful) return restored
                errors += "${rel(unit.file)}: invalid method annotations after migration"
                return before
            }
            if (unit.typePlans.isEmpty()) return lexical
            fun declarations(cu: CompilationUnit) = cu.findAll(VariableDeclarator::class.java).map {
                it.nameAsString to it.typeAsString
            }
            if (declarations(printed.result.orElseThrow()) == declarations(unit.cu)) return lexical
        }

        // Adding an implements clause can concatenate it with the preceding type in the lexical output.
        val formatted = unit.cu.toString()
        val parsed = syntaxParser.parse(formatted)
        if (!parsed.isSuccessful) {
            errors += "${rel(unit.file)}: migrated Java does not parse: ${parsed.problems.firstOrNull()?.message}"
        }
        return formatted
    }

    /**
     * Emitted static references are package qualified (`net.minecraft.x.Y.f()`). Where a variable named like the
     * first package segment is declared (a parameter `net`), Java reads that segment as the variable; those
     * references use the class's simple name, imported, unless another type of the file has that name.
     */
    private fun unshadowQualifiers(unit: Unit) {
        val cu = unit.cu
        for (root in cu.findAll(NameExpr::class.java).toList()) {
            val first = root.nameAsString
            if (!first.first().isLowerCase()) continue
            var node: Expression = root
            var dotted = first
            var reference: FieldAccessExpr? = null
            while (true) {
                val parent = node.parentNode.orElse(null) as? FieldAccessExpr ?: break
                if (parent.scope !== node) break
                dotted += "." + parent.nameAsString
                if (parent.nameAsString.first().isUpperCase() && (target.has(dotted) || dotted.startsWith("$compat."))) {
                    reference = parent
                    break
                }
                node = parent
            }
            if (reference == null) continue
            val scope = root.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
            val variables = scope.findAll(com.github.javaparser.ast.body.Parameter::class.java).map { it.nameAsString } +
                scope.findAll(VariableDeclarator::class.java).map { it.nameAsString }
            if (first !in variables) continue
            val simple = dotted.substringAfterLast('.')
            val conflict = cu.findAll(TypeDeclaration::class.java).any { it.nameAsString == simple } ||
                cu.imports.any { !it.isAsterisk && !it.isStatic && it.name.identifier == simple && it.nameAsString != dotted }
            if (conflict) continue
            reference.replace(NameExpr(simple))
            if (cu.imports.none { !it.isStatic && it.nameAsString == dotted }) cu.addImport(dotted)
            edits += Edit(unit.file, line(root), "forge1710-189-unshadowed", dotted, simple)
        }
    }

    private fun print(cu: CompilationUnit) = try {
        if (cu.containsData(LexicalPreservingPrinter.NODE_TEXT_DATA)) LexicalPreservingPrinter.print(cu) else cu.toString()
    } catch (e: Exception) {
        cu.toString()
    }

    private fun rewriteImports(unit: Unit) {
        val cu = unit.cu
        val ownPackage = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val tokens = unit.tokens + Regex("""[A-Za-z_$][\w$]*""").findAll(print(cu)).map { it.value }.toSet()
        val explicit = cu.imports.filter { !it.isAsterisk && !it.isStatic }.map { it.name.identifier }.toMutableSet()
        val additions = mutableListOf<ImportDeclaration>()
        for (import in cu.imports.toList()) {
            val name = import.nameAsString
            val typeName = if (import.isStatic && !import.isAsterisk) name.substringBeforeLast('.') else name
            val binary = binaryOf(typeName)
            if (import.isAsterisk && !import.isStatic && binary == null) {
                val pkgTypes = source.classes.keys.filter { it.substringBeforeLast('.') == name && '$' !in it }
                if (pkgTypes.isEmpty()) continue
                val packageSurvives = name in targetPackages
                for (type in pkgTypes) {
                    val simple = type.substringAfterLast('.')
                    if (simple !in tokens || simple in explicit) continue
                    if (modTypes.keys.any { it == "$ownPackage.$simple" }) continue
                    val mapped = mapType(type)
                    if (mapped == type && packageSurvives) continue
                    if (canonical(mapped) !in unit.simpleUsable) continue // written fully qualified
                    if (additions.any { it.nameAsString == canonical(mapped) }) continue
                    additions += ImportDeclaration(canonical(mapped), false, false)
                    explicit += simple
                }
                if (!packageSurvives) import.remove()
                continue
            }
            if (binary == null) continue
            val mapped = mapType(binary)
            if (mapped == binary) {
                if (!target.has(binary)) errors += "${rel(unit.file)}:${line(import)}: import of removed source SDK type $binary"
                continue
            }
            val replacement = canonical(mapped)
            val newName = if (import.isStatic && !import.isAsterisk) replacement + "." + name.substringAfterLast('.') else replacement
            if (!import.isStatic && !import.isAsterisk && newName.substringAfterLast('.') != name.substringAfterLast('.')) {
                val duplicate = cu.imports.any { it !== import && !it.isStatic && !it.isAsterisk && it.nameAsString == newName } ||
                    additions.any { it.nameAsString == newName }
                if (newName !in unit.simpleUsable || duplicate) {
                    import.remove()
                    continue
                }
            }
            import.setName(newName)
            edits += Edit(unit.file, line(import), "forge1710-189-import", name, newName)
        }
        additions.forEach { cu.addImport(it) }
    }

    /** Binary name of a dotted source SDK type name, nested types included. */
    private fun binaryOf(dotted: String): String? {
        if (source.has(dotted)) return dotted
        val parts = dotted.split('.')
        for (split in parts.size - 1 downTo 1) {
            val candidate = parts.take(split).joinToString(".") + "$" + parts.drop(split).joinToString("$")
            if (source.has(candidate)) return candidate
        }
        return null
    }

    // ---- compatibility runtime ------------------------------------------------------------------------------

    /**
     * The runtime goes into the source root of the @Mod class, unless a root that Forge's build compiles first
     * (the `api` source set, which `main` depends on) uses it too: then into that root, so every root sees it.
     */
    private fun generateCompat(roots: List<Path>, users: Set<Path>): Map<Path, String> {
        if (compatUsed.isEmpty()) return emptyMap()
        val modRoot = units.firstOrNull { unit ->
            unit.cu.findAll(AnnotationExpr::class.java).any { it.nameAsString == "Mod" || it.nameAsString.endsWith(".Mod") }
        }?.let { sourceRoot(it.file) } ?: roots.first()
        val apiRoot = users.firstOrNull { root ->
            val parts = project.relativize(root).map { it.toString() }
            parts.size >= 3 && parts.takeLast(3) == listOf("src", "api", "java")
        }
        val root = apiRoot ?: modRoot
        val out = LinkedHashMap<Path, String>()
        val pending = ArrayDeque(compatUsed.toList())
        val done = HashSet<String>()
        while (pending.isNotEmpty()) {
            val name = pending.removeFirst()
            if (!done.add(name)) continue
            if (target.has("$compat.$name")) continue
            val text = compatSources(name)
            if (text == null) {
                errors += "compatibility class $name has no template"
                continue
            }
            Regex("""\b[A-Z]\w*\b""").findAll(text).map { it.value }.filter { it in compatIndex && it != name }.forEach { pending += it }
            out[root.resolve(compat.replace('.', '/')).resolve("$name.java")] = text.replace("\$C", compat)
        }
        return out
    }
}

/** Match only the two guarded assignments that initialize a missing compound and a missing flag. */
internal fun initialStackBoolean(initializer: MethodDeclaration, key: StringLiteralExpr): Boolean? {
    val name = initializer.parameters.singleOrNull()?.nameAsString ?: return null
    val body = initializer.body.orElse(null)?.statements ?: return null
    if (body.size != 2 || body.any { !it.isIfStmt || it.asIfStmt().elseStmt.isPresent }) return null
    val create = body[0].asIfStmt()
    val set = body[1].asIfStmt()
    val tag = "$name.stackTagCompound"
    if (create.condition.toString() != "$tag == null" ||
        create.thenStmt.toString() != "$tag = new NBTTagCompound();" ||
        set.condition.toString() != "!$tag.hasKey($key)") return null
    val assignment = (set.thenStmt as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
    if (assignment.nameAsString != "setBoolean" || assignment.scope.orElse(null)?.toString() != tag ||
        assignment.arguments.size != 2 || assignment.arguments[0] != key) return null
    return assignment.arguments[1].takeIf { it.isBooleanLiteralExpr }?.asBooleanLiteralExpr()?.value
}

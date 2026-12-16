package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayAccessExpr
import com.github.javaparser.ast.expr.ArrayCreationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.type.ArrayType
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.WildcardType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.types.ResolvedType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import java.nio.file.Files
import java.nio.file.Path

/**
 * Symbol-resolved Forge 1.8.9 -> Forge 1.12.2 AST migration engine.
 * Every rule is keyed by SDK binary declarations; private/final target members emit static Forge Access Transformers
 * rather than reflection.
 */
internal class Forge189TypedEngine(
    private val project: Path,
    private val files: List<Path>,
    private val source: Forge189SdkIndex,
    private val target: Forge189SdkIndex,
    private val classpath: List<Path>,
    private val rules: Forge189ApiRules,
    private val renames: Forge189MemberRenames,
    private val compatSources: (String) -> String?,
    private val compatIndex: Set<String>
) {
    data class Edit(val file: Path, val line: Int, val rule: String, val before: String, val after: String)
    data class Result(
        val sources: Map<Path, String>,
        val generated: Map<Path, String>,
        val edits: List<Edit>,
        val errors: List<String>,
        val atEntries: Set<String>
    )

    // JavaParser repeatedly asks for the index of the same child when resolving
    // names. Delegate the first lookup to preserve structural equality, including
    // duplicate statements. Memoization is restricted to the read-only planning phase.
    internal class PlanningStatements(original: NodeList<Statement>) : NodeList<Statement>(original) {
        private var positions: java.util.IdentityHashMap<Statement, Int>? = null
        fun start() { positions = java.util.IdentityHashMap() }
        fun finish() { positions = null }
        override fun indexOf(element: Statement): Int {
            val cache = positions ?: return super.indexOf(element)
            return cache.getOrPut(element) { super.indexOf(element) }
        }
    }

    private class Unit(val file: Path, val cu: CompilationUnit) {
        val blocks = mutableListOf<PlanningStatements>()
        val typePlans = mutableListOf<Pair<ClassOrInterfaceType, String>>()
        val exprPlans = mutableListOf<Plan>()
        val declPlans = mutableListOf<() -> kotlin.Unit>()
        val simpleRenames = HashMap<String, String>()
        val simpleUsable = HashSet<String>()
        var tokens: Set<String> = emptySet()
        var forceFormattedPrint: Boolean = false
    }

    private class Plan(val node: Node, val depth: Int, val run: () -> kotlin.Unit)

    private class ModType(val name: String, val decl: TypeDeclaration<*>, val unit: Unit) {
        val sdkAncestors = LinkedHashSet<String>()
        val modAncestors = LinkedHashSet<String>()
        val declared = HashSet<String>()
        val added = HashSet<String>()
        val addedFromRule = HashSet<String>()
    }

    private companion object {
        const val PUBLIC = 0x0001
        const val PROTECTED = 0x0004
        const val VARARGS = 0x0080
        const val ENTITY = "net.minecraft.entity.Entity"
        const val ENTITY_FX = "net.minecraft.client.particle.EntityFX"
        const val ITEM_STACK = "net.minecraft.item.ItemStack"
        const val INVENTORY_PLAYER = "net.minecraft.entity.player.InventoryPlayer"
        const val ITEM_STACK_HANDLER = "net.minecraftforge.items.ItemStackHandler"
        const val GUI_FACTORY = "net.minecraftforge.fml.client.IModGuiFactory"
        val INVENTORY_LIST_FIELDS = setOf("mainInventory", "armorInventory")
        val AT_DIRECTIVE = Regex("""^//\s*AT:\s*(.+)$""", RegexOption.MULTILINE)
    }

    private val errors = mutableListOf<String>()
    private val edits = mutableListOf<Edit>()
    private val units = mutableListOf<Unit>()
    private val modTypes = LinkedHashMap<String, ModType>()
    private val compatUsed = LinkedHashSet<String>()
    private val atEntries = LinkedHashSet<String>()
    private val anonAdded = java.util.IdentityHashMap<ObjectCreationExpr, HashSet<String>>()
    private val clashedMethods = HashMap<Pair<String, String>, String>()
    private val targetPackages by lazy { target.packages() }
    private val syntaxParser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
    private lateinit var compat: String
    private val derived by lazy { Forge189DerivedRules(source, target, ::mapDesc) }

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
            val rightShift = cu.findAll(BinaryExpr::class.java).any {
                it.operator == BinaryExpr.Operator.SIGNED_RIGHT_SHIFT || it.operator == BinaryExpr.Operator.UNSIGNED_RIGHT_SHIFT
            }
            val hasInterface = cu.findAll(ClassOrInterfaceDeclaration::class.java).any { it.isInterface }
            val unit = Unit(file, cu)
            for (block in cu.findAll(BlockStmt::class.java)) {
                if (block.statements.size < 32) continue
                val indexed = PlanningStatements(block.statements)
                block.setStatements(indexed)
                unit.blocks.add(indexed)
            }
            if (!rightShift && !hasInterface) LexicalPreservingPrinter.setup(cu)
            units += unit
        }

        compat = compatPackage()
        units.forEach { collectTypes(it) }
        resolveAncestry()
        planSdkReturnClashes()
        planRenamedOverrides()
        for (unit in units) {
            unit.blocks.forEach { it.start() }
            try {
                analyze(unit)
            } finally {
                unit.blocks.forEach { it.finish() }
                localBindings.clear()
            }
        }
        planMissingImplementations()
        planGuiFactories()
        widenAtOverriddenMethods()

        val sources = LinkedHashMap<Path, String>()
        val compatUsers = LinkedHashSet<Path>()
        for (unit in units) {
            val before = Files.readString(unit.file)
            val after = apply(unit, before)
            if (after != before) sources[unit.file] = after
            if ("$compat." in after) compatUsers.add(sourceRoot(unit.file))
        }
        val generated = generateCompat(roots, compatUsers)
        return Result(sources, generated, edits, errors.distinct(), atEntries)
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

    private fun compatPackage(): String {
        val mods = units.mapNotNull { unit ->
            unit.cu.findAll(AnnotationExpr::class.java).firstOrNull {
                it.nameAsString == "Mod" || it.nameAsString == "net.minecraftforge.fml.common.Mod"
            }?.let { unit.cu.packageDeclaration.map { p -> p.nameAsString }.orElse("") }
        }.filter { it.isNotEmpty() }.ifEmpty {
            units.mapNotNull { unit ->
                val pkg = unit.cu.packageDeclaration.orElse(null) ?: return@mapNotNull null
                val api = pkg.annotations.any {
                    it.name.identifier == "API" && runCatching { it.resolve().qualifiedName }.getOrNull() == "net.minecraftforge.fml.common.API"
                }
                pkg.nameAsString.takeIf { api }
            }
        }
        val basePkg = if (mods.isEmpty()) {
            units.firstNotNullOfOrNull { it.cu.packageDeclaration.map { p -> p.nameAsString }.orElse(null)?.substringBefore('.') }
                ?: "modporter"
        } else {
            var prefix = mods.first().split('.')
            for (pkg in mods.drop(1)) {
                val parts = pkg.split('.')
                prefix = prefix.zip(parts).takeWhile { it.first == it.second }.map { it.first }
            }
            (if (prefix.isEmpty()) mods.first().split('.') else prefix).joinToString(".")
        }
        return "$basePkg.modporter1122"
    }

    private fun collectTypes(unit: Unit) {
        for (decl in unit.cu.findAll(TypeDeclaration::class.java)) {
            val name = runCatching { binaryName(decl.resolve()) }.getOrNull() ?: continue
            val type = ModType(name, decl, unit)
            for (member in decl.methods) {
                runCatching { type.declared += member.nameAsString + paramDesc(member.resolve()) }
            }
            modTypes[name] = type
        }
    }

    private fun resolveAncestry() {
        for (type in modTypes.values) {
            val resolved = runCatching { type.decl.resolve() }.getOrNull() ?: continue
            runCatching {
                for (ancestor in resolved.getAllAncestors()) {
                    val name = binaryName(ancestor.typeDeclaration.orElseThrow())
                    if (source.has(name)) type.sdkAncestors += name else if (name in modTypes) type.modAncestors += name
                }
            }
        }
    }

    // ---- naming ---------------------------------------------------------------------------------------------

    private fun binaryName(decl: ResolvedReferenceTypeDeclaration): String {
        val pkg = decl.packageName
        val cls = decl.className.replace('.', '$')
        return if (pkg.isEmpty()) cls else "$pkg.$cls"
    }

    private fun desc(type: ResolvedType): String = when {
        type.isPrimitive -> Forge189ApiRules.descriptor(type.asPrimitive().describe())
        type.isVoid -> "V"
        type.isArray -> "[" + desc(type.asArrayType().componentType)
        type.isReferenceType -> "L" + binaryName(type.asReferenceType().typeDeclaration.get()).replace('.', '/') + ";"
        type.isTypeVariable || type.isWildcard -> desc(type.erasure()).takeIf { !type.erasure().isTypeVariable }
            ?: "Ljava/lang/Object;"
        else -> "Ljava/lang/Object;"
    }

    private fun paramDesc(declaration: ResolvedMethodLikeDeclaration): String =
        "(" + (0 until declaration.numberOfParams).joinToString("") { desc(declaration.getParam(it).type) } + ")"

    private fun mapType(name: String): String {
        rules.types[name]?.let { return expand(it) }
        rules.packages.firstOrNull { name.startsWith(it.first) }?.let { return it.second + name.removePrefix(it.first) }
        if ('$' in name) {
            val outer = name.substringBeforeLast('$')
            val inner = name.substringAfterLast('$')
            val mappedOuter = mapType(outer)
            if (mappedOuter != outer) return "$mappedOuter$$inner"
        }
        return name
    }

    private fun rawMappedType(name: String): String = mapType(name).substringBefore('<')

    private fun mapDesc(descriptor: String): String =
        Regex("L([^;]+);").replace(descriptor) { "L" + rawMappedType(it.groupValues[1].replace('/', '.')).replace('.', '/') + ";" }

    private fun isCompat(name: String) = name.startsWith("$compat.")

    private val compatPlaceholder = Regex("""[$]C(?![A-Za-z0-9_])""")

    private fun expand(template: String): String = compatPlaceholder.replace(template) { compat }.also { expanded ->
        Regex("""${Regex.escape(compat)}\.([A-Z]\w*)""").findAll(expanded).forEach { m ->
            compatUsed += m.groupValues[1]
        }
    }

    private fun markCompatUsed(simple: String) {
        if (simple in compatIndex) compatUsed += simple
    }

    private fun canonical(name: String) = name.replace('$', '.')

    private fun binaryOf(dotted: String): String? {
        if (source.has(dotted)) return dotted
        val parts = dotted.split('.')
        for (split in parts.size - 1 downTo 1) {
            val candidate = parts.take(split).joinToString(".") + "$" + parts.drop(split).joinToString("$")
            if (source.has(candidate)) return candidate
        }
        return null
    }

    private fun line(node: Node) = node.begin.map { it.line }.orElse(0)
    private fun where(unit: Unit, node: Node) = "${rel(unit.file)}:${line(node)}"

    private fun depth(node: Node): Int {
        var d = 0
        var current = node.parentNode.orElse(null)
        while (current != null) { d++; current = current.parentNode.orElse(null) }
        return d
    }

    // ---- analysis -------------------------------------------------------------------------------------------

    private fun analyze(unit: Unit) {
        planImportedNames(unit)
        val cu = unit.cu
        cu.findAll(ClassOrInterfaceType::class.java).forEach { planType(unit, it) }
        planChunkGeneratorLocals(unit)
        cu.findAll(NameExpr::class.java).forEach {
            planTypeScope(unit, it)
            planField(unit, it, it.nameAsString, null)
        }
        cu.findAll(FieldAccessExpr::class.java).forEach {
            planQualifiedType(unit, it)
            if (!planInventoryLength(unit, it)) {
                planField(unit, it, it.nameAsString, it.scope)
            }
        }
        cu.findAll(ArrayAccessExpr::class.java).forEach { planInventoryArrayAccess(unit, it) }
        cu.findAll(AssignExpr::class.java).forEach { planInventoryAssign(unit, it) }
        cu.findAll(VariableDeclarator::class.java).forEach { planInventoryVarInit(unit, it) }
        cu.findAll(VariableDeclarationExpr::class.java).forEach { planDynamicMethodLookup(unit, it) }
        cu.findAll(BinaryExpr::class.java).forEach {
            planItemStackNullComparison(unit, it)
            planInventoryTotalSize(unit, it)
        }
        cu.findAll(CastExpr::class.java).forEach { planLegacyRegistryArrayCast(unit, it) }
        cu.findAll(InstanceOfExpr::class.java).forEach { planInstanceOf(unit, it) }
        cu.findAll(MethodCallExpr::class.java).forEach { planCall(unit, it) }
        cu.findAll(ObjectCreationExpr::class.java).forEach { planNew(unit, it) }
        cu.findAll(ExplicitConstructorInvocationStmt::class.java).forEach { planSuperCtor(unit, it) }
        cu.findAll(MethodDeclaration::class.java).forEach { planOverride(unit, it) }
    }

    private fun planType(unit: Unit, type: ClassOrInterfaceType) {
        val parent = type.parentNode.orElse(null)
        if (parent is ClassOrInterfaceType && parent.scope.orElse(null) === type) return
        val typeArgs = type.typeArguments.orElse(null)
        if (typeArgs != null && typeArgs.size == 2) {
            val firstArg = typeArgs[0] as? ClassOrInterfaceType
            val secondArg = typeArgs[1] as? ClassOrInterfaceType
            if (firstArg != null && secondArg != null &&
                firstArg.typeArguments.isEmpty && secondArg.typeArguments.isEmpty &&
                (firstArg.nameAsString == "IProperty" || firstArg.nameWithScope == "net.minecraft.block.properties.IProperty") &&
                (secondArg.nameAsString == "Comparable" || secondArg.nameWithScope == "java.lang.Comparable")
            ) {
                val firstBin = runCatching { firstArg.resolve() }.getOrNull()
                    ?.takeIf { it.isReferenceType }
                    ?.let { it.asReferenceType().typeDeclaration.orElse(null) }
                    ?.let { binaryName(it) }
                if (firstBin == "net.minecraft.block.properties.IProperty") {
                    unit.forceFormattedPrint = true
                    unit.declPlans += {
                        if (firstArg.typeArguments.isEmpty) firstArg.setTypeArguments(NodeList(WildcardType()))
                        if (secondArg.typeArguments.isEmpty) secondArg.setTypeArguments(NodeList(WildcardType()))
                    }
                    edits += Edit(unit.file, line(type), "forge189-1122-property-wildcards", type.toString(), "${type.nameWithScope}<IProperty<?>, Comparable<?>>")
                }
            }
        }
        val name = runCatching { type.resolve() }.getOrNull()
            ?.takeIf { it.isReferenceType }
            ?.let { it.asReferenceType().typeDeclaration.orElse(null) }
            ?.let { binaryName(it) }
            ?: binaryOf(type.nameWithScope)
            ?: return
        if (!source.has(name)) return
        val isSuperclassSite = (parent is ClassOrInterfaceDeclaration && type in parent.extendedTypes) ||
            (parent is ObjectCreationExpr && parent.type === type && parent.anonymousClassBody.isPresent)
        val superMapped = if (isSuperclassSite) rules.superclasses[name]?.let { expand(it) } else null
        val mapped = superMapped ?: mapType(name)
        if (mapped == name) return
        val first = generateSequence(type) { it.scope.orElse(null) }.last().nameAsString
        val imported = unit.cu.imports.any { !it.isStatic && !it.isAsterisk && it.name.identifier == first }
        val nestedOuterMatches = '$' !in name ||
            ('$' in mapped && mapType(name.substringBeforeLast('$')) == mapped.substringBeforeLast('$'))
        if (superMapped == null && '<' !in mapped && imported && first !in unit.simpleRenames && nestedOuterMatches &&
            name.substringAfterLast('$').substringAfterLast('.') == mapped.substringAfterLast('$').substringAfterLast('.')) {
            return
        }
        unit.typePlans += type to mapped
    }

    private fun planChunkGeneratorLocals(unit: Unit) {
        val cu = unit.cu
        for (vd in cu.findAll(VariableDeclarator::class.java)) {
            val vde = vd.parentNode.orElse(null) as? VariableDeclarationExpr ?: continue
            if (vde.variables.size != 1) continue
            val declType = vd.type as? ClassOrInterfaceType ?: continue
            val resolvedType = runCatching { declType.resolve() }.getOrNull()
                ?.takeIf { it.isReferenceType }
                ?.let { binaryName(it.asReferenceType().typeDeclaration.orElse(null) ?: return@let null) }
                ?: continue
            if (resolvedType != "net.minecraft.world.chunk.IChunkProvider") continue
            val scopeNode: Node = vde.findAncestor(MethodDeclaration::class.java).orElse(null)
                ?: vde.findAncestor(ConstructorDeclaration::class.java).orElse(null)
                ?: vde.findAncestor(BlockStmt::class.java).orElse(null)
                ?: continue
            val varName = vd.nameAsString
            val assignedServerGen = scopeNode.findAll(AssignExpr::class.java).any { assign ->
                val t = assign.target
                val v = assign.value
                t is NameExpr && t.nameAsString == varName &&
                    v is FieldAccessExpr && v.nameAsString == "serverChunkGenerator" &&
                    runCatching { binaryName(v.resolve().asField().declaringType().asReferenceType()) }.getOrNull() ==
                    "net.minecraft.world.gen.ChunkProviderServer"
            }
            if (!assignedServerGen) continue
            val usedAsCallReceiver = scopeNode.findAll(MethodCallExpr::class.java).any { call ->
                val sc = call.scope.orElse(null)
                sc is NameExpr && sc.nameAsString == varName
            }
            if (usedAsCallReceiver) continue
            unit.declPlans += {
                vd.setType(StaticJavaParser.parseClassOrInterfaceType("Object"))
            }
            edits += Edit(unit.file, line(vd), "forge189-1122-widen-chunk-generator", declType.asString(), "Object")
        }
    }

    private fun planImportedNames(unit: Unit) {
        val cu = unit.cu
        val ownPackage = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        unit.tokens = Regex("""[A-Za-z_$][\w$]*""").findAll(print(cu)).map { it.value }.toSet()
        val declared = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            modTypes.keys.filter { it.substringBeforeLast('.') == ownPackage && '$' !in it }.map { it.substringAfterLast('.') }
        val provided = HashMap<String, MutableSet<String>>()
        val mappedImports = LinkedHashMap<String, String>()
        for (import in cu.imports) {
            if (import.isStatic) continue
            val candidates = if (import.isAsterisk) {
                source.classes.keys.filter { it.substringBeforeLast('.') == import.nameAsString && '$' !in it && it.substringAfterLast('.') in unit.tokens }
            } else listOfNotNull(binaryOf(import.nameAsString))
            if (import.isAsterisk && candidates.isEmpty()) continue
            if (candidates.isEmpty()) {
                provided.getOrPut(import.name.identifier) { HashSet() } += import.nameAsString
                continue
            }
            for (binary in candidates) {
                val mapped = mapType(binary)
                mappedImports[binary] = mapped
                val rawCanonical = canonical(mapped.substringBefore('<'))
                provided.getOrPut(rawCanonical.substringAfterLast('.')) { HashSet() } += rawCanonical
            }
        }
        for ((binary, mapped) in mappedImports) {
            val canonicalName = canonical(mapped)
            val rawCanonical = canonical(mapped.substringBefore('<'))
            val newSimple = rawCanonical.substringAfterLast('.')
            val oldSimple = binary.substringAfterLast('$').substringAfterLast('.')
            val clash = newSimple in declared && "$ownPackage.$newSimple" != rawCanonical ||
                provided[newSimple].orEmpty().any { it != rawCanonical }
            if (!clash && '<' !in canonicalName) unit.simpleUsable += rawCanonical
            if (oldSimple != newSimple || '<' in canonicalName) unit.simpleRenames[oldSimple] = canonicalName
        }
    }

    private fun movedNestedSdkType(unit: Unit, expr: FieldAccessExpr): String? {
        val scopeExpr = expr.scope as? NameExpr ?: return null
        val outerSimple = scopeExpr.nameAsString
        val outerBinary = unit.cu.imports.firstNotNullOfOrNull { imp ->
            if (imp.isStatic) null
            else if (!imp.isAsterisk && imp.name.identifier == outerSimple) binaryOf(imp.nameAsString)
            else if (imp.isAsterisk) "${imp.nameAsString}.$outerSimple".takeIf { source.has(it) }
            else null
        } ?: return null
        val nestedBinary = "$outerBinary$${expr.nameAsString}"
        if (!source.has(nestedBinary)) return null
        val mappedNested = mapType(nestedBinary)
        val mappedOuter = mapType(outerBinary)
        return if (mappedNested != nestedBinary && mappedNested != "$mappedOuter$${expr.nameAsString}") mappedNested else null
    }

    private fun planTypeScope(unit: Unit, expr: NameExpr) {
        val canonicalName = unit.simpleRenames[expr.nameAsString] ?: return
        val parent = expr.parentNode.orElse(null)
        if (parent is FieldAccessExpr && parent.scope === expr && movedNestedSdkType(unit, parent) != null) return
        val scope = parent is FieldAccessExpr && parent.scope === expr ||
            parent is MethodCallExpr && parent.scope.orElse(null) === expr ||
            parent is MethodReferenceExpr && parent.scope === expr
        if (!scope || runCatching { expr.resolve() }.isSuccess) return
        unit.exprPlans += Plan(expr, depth(expr)) {
            if (canonicalName in unit.simpleUsable) expr.setName(canonicalName.substringAfterLast('.'))
            else expr.replace(StaticJavaParser.parseExpression<Expression>(canonicalName))
        }
    }

    private fun planQualifiedType(unit: Unit, expr: FieldAccessExpr) {
        val text = expr.toString()
        val parent = expr.parentNode.orElse(null)
        val scope = parent is FieldAccessExpr && parent.scope === expr ||
            parent is MethodCallExpr && parent.scope.orElse(null) === expr ||
            parent is MethodReferenceExpr && parent.scope === expr
        if (scope) {
            val moved = movedNestedSdkType(unit, expr)
            if (moved != null && runCatching { expr.resolve() }.isFailure) {
                val targetName = canonical(moved)
                unit.exprPlans += Plan(expr, depth(expr)) {
                    val replacement = if (targetName in unit.simpleUsable) targetName.substringAfterLast('.') else targetName
                    expr.replace(StaticJavaParser.parseExpression<Expression>(replacement))
                }
                edits += Edit(unit.file, line(expr), "forge189-1122-type", text, targetName)
                return
            }
        }
        if (!text.matches(Regex("[a-z_][\\w]*(\\.[\\w]+)+"))) return
        val binary = binaryOf(text) ?: return
        if (parent is FieldAccessExpr && parent.scope === expr && binaryOf(parent.toString()) != null) return
        if (!scope || runCatching { expr.resolve() }.isSuccess) return
        val mapped = mapType(binary)
        if (mapped == binary) return
        unit.exprPlans += Plan(expr, depth(expr)) {
            expr.replace(StaticJavaParser.parseExpression<Expression>(canonical(mapped)))
        }
        edits += Edit(unit.file, line(expr), "forge189-1122-type", text, canonical(mapped))
    }

    // ---- InventoryPlayer NonNullList<ItemStack> & ItemStack.EMPTY safety ------------------------------------

    private fun isInventoryArrayField(expr: Expression?): Pair<String, Expression?>? {
        val fieldName: String
        val scope: Expression?
        when (expr) {
            is FieldAccessExpr -> { fieldName = expr.nameAsString; scope = expr.scope }
            is NameExpr -> { fieldName = expr.nameAsString; scope = null }
            else -> return null
        }
        if (fieldName !in INVENTORY_LIST_FIELDS && fieldName != "stacks") return null
        val resolved = runCatching {
            when (expr) {
                is FieldAccessExpr -> expr.resolve()
                is NameExpr -> expr.resolve()
                else -> return null
            }
        }.getOrNull() ?: return null
        if (!resolved.isField) return null
        val owner = runCatching { binaryName(resolved.asField().declaringType().asReferenceType()) }.getOrNull() ?: return null
        val expectedBase = if (fieldName == "stacks") ITEM_STACK_HANDLER else INVENTORY_PLAYER
        if (owner != expectedBase && !source.isSubtype(owner, expectedBase) &&
            !(modTypes[owner]?.sdkAncestors?.contains(expectedBase) == true)) return null
        return fieldName to scope
    }

    private fun planInventoryLength(unit: Unit, expr: FieldAccessExpr): Boolean {
        if (expr.nameAsString != "length") return false
        isInventoryArrayField(expr.scope) ?: return false
        unit.exprPlans += Plan(expr, depth(expr)) {
            expr.replace(MethodCallExpr(expr.scope.clone(), "size"))
        }
        edits += Edit(unit.file, line(expr), "forge189-1122-nonnulllist-size", expr.toString(), "size()")
        return true
    }

    private fun planInventoryArrayAccess(unit: Unit, expr: ArrayAccessExpr) {
        isInventoryArrayField(expr.name) ?: return
        val parent = expr.parentNode.orElse(null)
        if (parent is AssignExpr && parent.target === expr && parent.operator == AssignExpr.Operator.ASSIGN) {
            markCompatUsed("LegacyItemStacks")
            unit.exprPlans += Plan(parent, depth(parent)) {
                val safeVal = MethodCallExpr(StaticJavaParser.parseExpression("$compat.LegacyItemStacks"), "nonNull", NodeList(parent.value.clone()))
                parent.replace(MethodCallExpr(expr.name.clone(), "set", NodeList(expr.index.clone(), safeVal)))
            }
            edits += Edit(unit.file, line(parent), "forge189-1122-nonnulllist-set", parent.toString(), "set(...)")
        } else {
            unit.exprPlans += Plan(expr, depth(expr)) {
                expr.replace(MethodCallExpr(expr.name.clone(), "get", NodeList(expr.index.clone())))
            }
            edits += Edit(unit.file, line(expr), "forge189-1122-nonnulllist-get", expr.toString(), "get(...)")
        }
    }

    private fun planInventoryAssign(unit: Unit, expr: AssignExpr) {
        if (expr.operator != AssignExpr.Operator.ASSIGN) return
        val targetField = isInventoryArrayField(expr.target)
        if (targetField == null) {
            if (isInventoryArrayField(expr.value) != null && isItemStackArrayExpr(unit, expr.target)) {
                markCompatUsed("LegacyItemStacks")
                unit.exprPlans += Plan(expr.value, depth(expr.value)) {
                    expr.value.replace(
                        StaticJavaParser.parseExpression<Expression>("$compat.LegacyItemStacks.toArray(${expr.value})")
                    )
                }
                edits += Edit(unit.file, line(expr), "forge189-1122-inventory-toarray", expr.value.toString(), "LegacyItemStacks.toArray")
            }
            return
        }
        val (fieldName, scope) = targetField
        markCompatUsed("LegacyInventory")
        markCompatUsed("LegacyItemStacks")
        if (fieldName == "stacks") {
            val value = expr.value
            if (value is ArrayCreationExpr && value.levels.size == 1 && value.levels[0].dimension.isPresent) {
                unit.exprPlans += Plan(expr.value, depth(expr.value)) {
                    val liveSize = (expr.value as? ArrayCreationExpr)?.levels?.firstOrNull()?.dimension?.orElse(null)
                        ?: value.levels[0].dimension.get()
                    expr.value.replace(StaticJavaParser.parseExpression<Expression>("net.minecraft.util.NonNullList.<net.minecraft.item.ItemStack>withSize($liveSize, net.minecraft.item.ItemStack.EMPTY)"))
                }
                edits += Edit(unit.file, line(expr), "forge189-1122-inventory-resize", expr.value.toString(), "NonNullList.withSize")
            } else {
                unit.exprPlans += Plan(expr.value, depth(expr.value)) {
                    expr.value.replace(StaticJavaParser.parseExpression<Expression>("$compat.LegacyInventory.wrapArray(${expr.value})"))
                }
                edits += Edit(unit.file, line(expr), "forge189-1122-inventory-assign", expr.value.toString(), "LegacyInventory.wrapArray")
            }
            return
        }
        val helper = if (fieldName == "mainInventory") "Main" else "Armor"
        val value = expr.value
        if (value is ArrayCreationExpr && value.levels.size == 1 && value.levels[0].dimension.isPresent) {
            unit.exprPlans += Plan(expr, depth(expr)) {
                val liveSize = (expr.value as? ArrayCreationExpr)?.levels?.firstOrNull()?.dimension?.orElse(null)
                    ?: value.levels[0].dimension.get()
                val recv = scope?.clone() ?: ThisExpr()
                expr.replace(StaticJavaParser.parseExpression<Expression>("$compat.LegacyInventory.resize$helper($recv, $liveSize)"))
            }
            edits += Edit(unit.file, line(expr), "forge189-1122-inventory-resize", expr.toString(), "LegacyInventory.resize$helper")
        } else {
            // Assigning an ItemStack[] (or NonNullList) to armorInventory/mainInventory
            unit.exprPlans += Plan(expr, depth(expr)) {
                val recv = scope?.clone() ?: ThisExpr()
                expr.replace(StaticJavaParser.parseExpression<Expression>("$compat.LegacyInventory.set$helper($recv, ${expr.value})"))
            }
            edits += Edit(unit.file, line(expr), "forge189-1122-inventory-assign", expr.toString(), "LegacyInventory.set$helper")
        }
    }

    private fun planInventoryVarInit(unit: Unit, decl: VariableDeclarator) {
        val init = decl.initializer.orElse(null) ?: return
        if (decl.typeAsString != "ItemStack[]" && decl.typeAsString != "net.minecraft.item.ItemStack[]") return
        isInventoryArrayField(init) ?: return
        markCompatUsed("LegacyItemStacks")
        unit.exprPlans += Plan(init, depth(init)) {
            init.replace(StaticJavaParser.parseExpression<Expression>("$compat.LegacyItemStacks.toArray($init)"))
        }
        edits += Edit(unit.file, line(decl), "forge189-1122-inventory-toarray", init.toString(), "LegacyItemStacks.toArray")
    }

    private fun isItemStackArrayExpr(unit: Unit, expr: Expression): Boolean {
        val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
        if (resolved != null && resolved.isArray) {
            val comp = resolved.asArrayType().componentType
            if (comp.isReferenceType && runCatching { binaryName(comp.asReferenceType().typeDeclaration.get()) }.getOrNull() == ITEM_STACK) {
                return true
            }
        }
        return inferExprDesc(unit, expr) == "[Lnet/minecraft/item/ItemStack;"
    }

    private fun planDynamicMethodLookup(unit: Unit, vde: VariableDeclarationExpr) {
        val vd = vde.variables.singleOrNull() ?: return
        val stmt = vde.parentNode.orElse(null) as? ExpressionStmt ?: return
        val block = stmt.parentNode.orElse(null) as? BlockStmt ?: return
        val init = vd.initializer.orElse(null) as? MethodCallExpr ?: return
        if (init.nameAsString != "findMethod" || init.arguments.size < 4) return
        val resolvedInit = runCatching { init.resolve() }.getOrNull() ?: return
        if (resolvedInit.declaringType().packageName != "net.minecraftforge.fml.relauncher") return
        val initDesc = paramDesc(resolvedInit)
        if (!initDesc.startsWith("(Ljava/lang/Class;Ljava/lang/Object;[Ljava/lang/String;")) return

        val ownerExpr = init.arguments[0] as? ClassExpr ?: return
        val ownerDesc = resolveAstTypeToDesc(unit, ownerExpr.type, ownerExpr) ?: return
        val owner = if (ownerDesc.startsWith("L") && ownerDesc.endsWith(";")) {
            ownerDesc.substring(1, ownerDesc.length - 1).replace('/', '.')
        } else return
        if (!source.has(owner)) return

        val namesArr = init.arguments[2] as? ArrayCreationExpr ?: return
        val candidateNames = namesArr.initializer.orElse(null)?.values?.mapNotNull { (it as? StringLiteralExpr)?.value }.orEmpty()
        if (candidateNames.isEmpty()) return

        val rawParamArgs = init.arguments.drop(3)
        val classExprs = if (rawParamArgs.size == 1 && rawParamArgs[0] is ArrayCreationExpr) {
            (rawParamArgs[0] as ArrayCreationExpr).initializer.orElse(null)?.values?.map { it as? ClassExpr ?: return } ?: return
        } else {
            rawParamArgs.map { it as? ClassExpr ?: return }
        }
        val srcParamDescs = ArrayList<String>(classExprs.size)
        for (ce in classExprs) {
            srcParamDescs += resolveAstTypeToDesc(unit, ce.type, ce) ?: return
        }
        val srcParamDesc = "(" + srcParamDescs.joinToString("") + ")"

        val srcMethod = candidateNames.firstNotNullOfOrNull { cand ->
            source.ancestors(owner).firstNotNullOfOrNull { up ->
                source.declaredMethods(up).firstOrNull { m ->
                    (m.name == cand || renames.hiddenMethod("$up#${m.name}${m.desc}") == cand) && m.params == srcParamDesc
                }
            }
        } ?: return

        val mappedOwner = rawMappedType(owner)
        val targetName = renames.method("${srcMethod.owner}#${srcMethod.name}${srcMethod.params}") ?: srcMethod.name
        val tgtParamDesc = mapDesc(srcParamDesc)
        val found = target.findMethod(mappedOwner, targetName, tgtParamDesc) ?: return
        val srg = if (found.isPublic) null else renames.hiddenMethod("${found.owner}#${found.name}${found.desc}")
        if (!found.isPublic && srg == null) return

        val refs = block.findAll(NameExpr::class.java).filter { it.nameAsString == vd.nameAsString }
        val invokeCalls = ArrayList<MethodCallExpr>()
        for (ref in refs) {
            val call = ref.parentNode.orElse(null) as? MethodCallExpr ?: return
            if (call.scope.orElse(null) !== ref || call.nameAsString != "invoke" || call.arguments.size != 1 + classExprs.size) return
            invokeCalls += call
        }
        if (invokeCalls.isEmpty()) return

        if (!found.isPublic && srg != null) {
            atEntries += "public ${found.owner} $srg${found.desc} # ${found.name}"
        }
        unit.exprPlans += Plan(stmt, depth(stmt)) { stmt.remove() }
        for (call in invokeCalls) {
            val recv = call.arguments[0]
            val recvBin = inferExprBinaryType(unit, recv)?.let { rawMappedType(it) }
            val needsCast = recvBin == null || (recvBin != found.owner && found.owner !in target.ancestors(recvBin))
            unit.exprPlans += Plan(call, depth(call)) {
                val liveRecv = call.arguments[0].clone()
                val scopedRecv: Expression = if (needsCast) {
                    CastExpr(StaticJavaParser.parseType(canonical(found.owner)), EnclosedExpr(liveRecv))
                } else {
                    liveRecv
                }
                val argsList = NodeList<Expression>()
                call.arguments.drop(1).forEach { argsList.add(it.clone()) }
                call.replace(MethodCallExpr(EnclosedExpr(scopedRecv), found.name, argsList))
            }
        }
        edits += Edit(unit.file, line(vde), "forge189-1122-at-direct-call", init.toString(), "${found.owner}#${found.name}")
    }

    private fun isItemStackType(expr: Expression): Boolean {
        if (expr is NullLiteralExpr) return false
        if (expr is CastExpr && expr.expression is NullLiteralExpr) return false
        val t = runCatching { expr.calculateResolvedType() }.getOrNull() ?: return false
        return t.isReferenceType && runCatching { binaryName(t.asReferenceType().typeDeclaration.get()) }.getOrNull() == ITEM_STACK
    }

    private fun unwrapNonEntityCastToEntity(scope: Expression?): Expression? {
        var cur: Expression? = scope
        while (cur is EnclosedExpr) {
            cur = cur.inner
        }
        val cast = cur as? CastExpr ?: return null
        if (cast.expression is NullLiteralExpr) return null
        val castType = runCatching { cast.type.resolve() }.getOrNull() ?: return null
        if (!castType.isReferenceType) return null
        val castBin = runCatching { binaryName(castType.asReferenceType().typeDeclaration.get()) }.getOrNull() ?: return null
        if (castBin != ENTITY) return null
        val innerType = runCatching { cast.expression.calculateResolvedType() }.getOrNull()
        if (innerType != null && innerType.isReferenceType) {
            val innerBin = runCatching { binaryName(innerType.asReferenceType().typeDeclaration.get()) }.getOrNull()
            if (innerBin != null) {
                val ancestors = source.ancestors(innerBin) + (modTypes[innerBin]?.sdkAncestors ?: emptySet())
                val isFx = innerBin == ENTITY_FX || ENTITY_FX in ancestors
                val isNonFxEntity = !isFx && (innerBin == ENTITY || ENTITY in ancestors)
                if (isNonFxEntity) return null
            }
        }
        return cast.expression
    }

    private fun planInventoryTotalSize(unit: Unit, expr: BinaryExpr) {
        if (expr.operator != BinaryExpr.Operator.PLUS) return
        fun inventoryArrayLength(e: Expression): Pair<String, Expression?>? {
            if (e !is FieldAccessExpr || e.nameAsString != "length") return null
            val (field, invScope) = isInventoryArrayField(e.scope) ?: return null
            return field to invScope
        }
        val left = inventoryArrayLength(expr.left) ?: return
        val right = inventoryArrayLength(expr.right) ?: return
        if (setOf(left.first, right.first) != setOf("mainInventory", "armorInventory")) return
        if ((left.second?.toString() ?: "") != (right.second?.toString() ?: "")) return
        val targetScope = left.second?.clone()
        val enclosingMethod = expr.findAncestor(MethodDeclaration::class.java).orElse(null)
        val insideSelfGetSize = enclosingMethod != null &&
            enclosingMethod.nameAsString == "getSizeInventory" &&
            enclosingMethod.parameters.isEmpty() &&
            (targetScope == null || targetScope is ThisExpr)
        unit.exprPlans += Plan(expr, depth(expr)) {
            val callScope: Expression? = if (insideSelfGetSize) SuperExpr() else targetScope?.clone()
            expr.replace(MethodCallExpr(callScope, "getSizeInventory"))
        }
        edits += Edit(unit.file, line(expr), "forge189-1122-inventory-total-size", expr.toString(), if (insideSelfGetSize) "super.getSizeInventory()" else "getSizeInventory()")
    }

    private fun planLegacyRegistryArrayCast(unit: Unit, expr: CastExpr) {
        val resolved = runCatching { expr.type.resolve() }.getOrNull() ?: return
        if (!resolved.isArray) return
        val component = resolved.asArrayType().componentType
        if (!component.isReferenceType) return
        val componentName = runCatching { binaryName(component.asReferenceType().typeDeclaration.get()) }.getOrNull()
        if (componentName != "net.minecraft.enchantment.Enchantment") return

        var inner: Expression = expr.expression
        while (inner is EnclosedExpr) {
            inner = inner.inner
        }
        if (inner !is MethodCallExpr || inner.nameAsString != "get" || inner.arguments.size != 1 || inner.arguments[0] !is NullLiteralExpr) return
        val called = runCatching { inner.resolve() }.getOrNull() ?: return
        if (called.declaringType().name != "Field") return

        val enclosing: Node = expr.findAncestor(MethodDeclaration::class.java).orElse(null)
            ?: expr.findAncestor(InitializerDeclaration::class.java).orElse(null)
            ?: return
        val hasEnchantClass = enclosing.findAll(ClassExpr::class.java).any { clsExpr ->
            val t = runCatching { clsExpr.type.resolve() }.getOrNull()
            t != null && t.isReferenceType &&
                runCatching { binaryName(t.asReferenceType().typeDeclaration.get()) }.getOrNull() == "net.minecraft.enchantment.Enchantment"
        }
        if (!hasEnchantClass) return

        markCompatUsed("LegacyEnchantments")
        unit.exprPlans += Plan(expr, depth(expr)) {
            expr.replace(StaticJavaParser.parseExpression<Expression>("$compat.LegacyEnchantments.enchantmentsList()"))
        }
        edits += Edit(unit.file, line(expr), "forge189-1122-enchantment-list", expr.toString(), "LegacyEnchantments.enchantmentsList()")
    }

    private fun planItemStackNullComparison(unit: Unit, expr: BinaryExpr) {
        if (expr.operator != BinaryExpr.Operator.EQUALS && expr.operator != BinaryExpr.Operator.NOT_EQUALS) return
        val isLeft = expr.left is NullLiteralExpr
        val nonNullSide = when {
            expr.right is NullLiteralExpr -> expr.left
            isLeft -> expr.right
            else -> return
        }
        val isGetItemCall = nonNullSide is MethodCallExpr &&
            nonNullSide.nameAsString == "getItem" &&
            nonNullSide.arguments.isEmpty() &&
            nonNullSide.scope.isPresent
        val targetExpr = when {
            isGetItemCall -> (nonNullSide as MethodCallExpr).scope.get().takeIf { isItemStackType(it) } ?: return
            isItemStackType(nonNullSide) -> nonNullSide
            else -> return
        }
        // Only rewrite reads of ItemStack expressions (not InventoryPlayer NonNullList itself, which is List<ItemStack>)
        if (isInventoryArrayField(targetExpr) != null) return
        markCompatUsed("LegacyItemStacks")
        val eq = expr.operator == BinaryExpr.Operator.EQUALS
        unit.exprPlans += Plan(expr, depth(expr)) {
            val freshOther = (if (isLeft) expr.right else expr.left)
            val freshTarget = if (isGetItemCall) (freshOther as MethodCallExpr).scope.get().clone() else freshOther.clone()
            val call = MethodCallExpr(StaticJavaParser.parseExpression("$compat.LegacyItemStacks"), "isEmpty", NodeList(freshTarget))
            val replacement: Expression = if (eq) call else UnaryExpr(call, UnaryExpr.Operator.LOGICAL_COMPLEMENT)
            expr.replace(replacement)
        }
        edits += Edit(unit.file, line(expr), "forge189-1122-itemstack-null", expr.toString(), if (eq) "isEmpty" else "!isEmpty")
    }

    // ---- calls ----------------------------------------------------------------------------------------------

    private fun planCall(unit: Unit, call: MethodCallExpr) {
        val method = runCatching { call.resolve() }.getOrElse {
            if (call.nameAsString == "registerBlock" && call.arguments.size >= 3 &&
                isGameRegistryCall(unit, call) && tryPlanRegisterBlock(unit, call)) {
                return
            }
            if (tryPlanFallbackCall(unit, call)) return
            unresolvedError(unit, call, it)
            return
        }
        val owner = runCatching { binaryName(method.declaringType()) }.getOrNull() ?: return
        val params = runCatching { paramDesc(method) }.getOrNull() ?: return
        val scope = call.scope.orElse(null)

        // Wrap System.arraycopy(mainInventory/armorInventory, ...) where NonNullList replaced ItemStack[]
        if (owner == "java.lang.System" && method.name == "arraycopy" && call.arguments.size == 5) {
            val srcArg = call.arguments[0]
            if (isInventoryArrayField(srcArg) != null) {
                markCompatUsed("LegacyItemStacks")
                unit.exprPlans += Plan(srcArg, depth(srcArg)) {
                    srcArg.replace(StaticJavaParser.parseExpression<Expression>("$compat.LegacyItemStacks.toArray(${srcArg.clone()})"))
                }
                edits += Edit(unit.file, line(call), "forge189-1122-inventory-arraycopy", srcArg.toString(), "LegacyItemStacks.toArray")
                return
            }
        }

        // Replace Arrays.asList(mainInventory/armorInventory) directly with the NonNullList<ItemStack> field
        if (owner == "java.util.Arrays" && method.name == "asList" && call.arguments.size == 1) {
            val arg = call.arguments[0]
            if (isInventoryArrayField(arg) != null) {
                unit.exprPlans += Plan(call, depth(call)) {
                    call.replace(arg.clone())
                }
                edits += Edit(unit.file, line(call), "forge189-1122-inventory-aslist", call.toString(), arg.toString())
                return
            }
        }

        // Normalize anonymous enum-constant subclasses (e.g. 1.12.2 EnumEnchantmentType$11) when unwrapping runtime Class<?>
        if (owner == "com.google.common.primitives.Primitives" && method.name == "unwrap" && call.arguments.size == 1) {
            markCompatUsed("LegacyTypes")
            unit.exprPlans += Plan(call, depth(call)) {
                val arg = call.arguments[0].clone()
                call.replace(StaticJavaParser.parseExpression<Expression>("$compat.LegacyTypes.unwrapClass($arg)"))
            }
            edits += Edit(unit.file, line(call), "forge189-1122-primitives-unwrap-enum", call.toString(), "LegacyTypes.unwrapClass(...)")
            return
        }

        // Zero-reflection rewrite for GameRegistry.registerBlock(block, CustomItemBlock.class|null, name[, extraArgs...])
        if (owner == "net.minecraftforge.fml.common.registry.GameRegistry" && method.name == "registerBlock" &&
            tryPlanRegisterBlock(unit, call)) {
            return
        }

        // 1.8.9 -> 1.12.2 4+-arg fml.relauncher findMethod(Class, Object, String[], Class...) -> findMethod(Class, String, String, Class...)
        if (owner.startsWith("net.minecraftforge.fml.relauncher.") && method.name == "findMethod" &&
            call.arguments.size >= 3 && params.startsWith("(Ljava/lang/Class;Ljava/lang/Object;[Ljava/lang/String;")) {
            val arr = call.arguments[2] as? ArrayCreationExpr
            val entries = arr?.initializer?.orElse(null)?.values?.toList().orEmpty()
            if (entries.size in 1..2) {
                val (mcpExpr, srgExpr) = if (entries.size == 1) {
                    entries[0].clone() to NullLiteralExpr()
                } else {
                    val e0 = entries[0]
                    val e1 = entries[1]
                    if (e0 is StringLiteralExpr && e0.asString().startsWith("func_")) {
                        e1.clone() to e0.clone()
                    } else {
                        e0.clone() to e1.clone()
                    }
                }
                unit.exprPlans += Plan(call, depth(call)) {
                    val newArgs = NodeList<Expression>()
                    newArgs.add(call.arguments[0].clone())
                    newArgs.add(mcpExpr)
                    newArgs.add(srgExpr)
                    call.arguments.drop(3).forEach { newArgs.add(it.clone()) }
                    call.setArguments(newArgs)
                }
                edits += Edit(unit.file, line(call), "forge189-1122-relauncher-findmethod", call.toString(), "findMethod(cls, mcp, srg, ...)")
                return
            }
        }

        // Check concrete SDK receiver type first (handles Enum.name(), subclass overrides, and split class hierarchies like EntityFX->Particle).
        if (!method.isStatic && owner !in modTypes) {
            val recvOwner = if (scope != null && scope !is SuperExpr && scope !is ThisExpr) {
                runCatching { binaryName(scope.calculateResolvedType().asReferenceType().typeDeclaration.get()) }.getOrNull()
                    ?.let { if (source.has(it)) it else modTypes[it]?.sdkAncestors?.firstOrNull() }
            } else {
                call.findAncestor(TypeDeclaration::class.java).orElse(null)?.let { decl ->
                    runCatching { binaryName(decl.resolve()) }.getOrNull()?.let { modTypes[it]?.sdkAncestors?.firstOrNull() }
                }
            }
            if (recvOwner != null && recvOwner != owner && source.has(recvOwner)) {
                val recvRule = rules.call("$recvOwner#${method.name}$params", scope is SuperExpr)
                    ?: source.ancestors(recvOwner)
                        .takeWhile { it != owner }
                        .firstNotNullOfOrNull { up ->
                            rules.call("$up#${method.name}$params", scope is SuperExpr)
                        }
                if (recvRule != null) {
                    planTemplate(unit, call, recvRule, scope, call.arguments.toList(), null, recvOwner, false)
                    return
                }
            }
        }

        if (!method.isStatic && owner == ENTITY && call.arguments.isEmpty() &&
            (method.name == "setDead" || method.name == "isEntityAlive")) {
            val inner = unwrapNonEntityCastToEntity(scope)
            if (inner != null) {
                markCompatUsed("LegacyEntities")
                val methodName = method.name
                unit.exprPlans += Plan(call, depth(call)) {
                    call.replace(MethodCallExpr(StaticJavaParser.parseExpression("$compat.LegacyEntities"), methodName, NodeList(inner.clone())))
                }
                edits += Edit(unit.file, line(call), "forge189-1122-entity-cast-particle", call.toString(), "LegacyEntities.$methodName")
                return
            }
        }

        if (!source.has(owner)) {
            val clashed = clashedMethods[owner to "${method.name}$params"]
            if (clashed != null) {
                unit.exprPlans += Plan(call, depth(call)) { call.setName(clashed) }
                edits += Edit(unit.file, line(call), "forge189-1122-return-clash-call", method.name, clashed)
                return
            }
            val mod = modTypes[owner] ?: return
            if (method.isStatic || method.accessSpecifier() == com.github.javaparser.ast.AccessSpecifier.PRIVATE) return
            val sdk = mod.sdkAncestors.firstOrNull { up ->
                source.declaredMethods(up).any { it.name == method.name && it.params == params && !it.isStatic && it.isVisible }
            } ?: return
            val sdkRule = rules.call("$sdk#${method.name}$params", false)
            if (sdkRule != null && method.name in setOf("setInventorySlotContents")) {
                planTemplate(unit, call, sdkRule, scope, call.arguments.toList(), null, owner, false)
                return
            }
            val directTargetSdks = directSdkSupertypes(mod).map { rawMappedType(it) }
                .filter { target.has(it) }
                .flatMapTo(LinkedHashSet()) { target.ancestors(it) }
            val hasOverrideKeep = mod.sdkAncestors.any { up ->
                val r = rules.override("$up#${method.name}$params")
                r != null && !r.flag("rename")
            }
            if (!hasOverrideKeep && rawMappedType(sdk) in directTargetSdks) {
                val renamed = renames.method("$sdk#${method.name}$params")
                if (renamed != null && target.visibleMethod(rawMappedType(sdk), renamed, mapDesc(params)) != null) {
                    unit.exprPlans += Plan(call, depth(call)) { call.setName(renamed) }
                }
            }
            return
        }

        val ret = runCatching { desc(method.returnType) }.getOrNull()
        planSdkCall(unit, call, owner, method.name, params, ret, method.isStatic, scope)
    }

    private fun planSdkCall(
        unit: Unit,
        call: MethodCallExpr,
        owner: String,
        methodName: String,
        params: String,
        ret: String?,
        isStatic: Boolean,
        scope: Expression?
    ) {
        val key = "$owner#$methodName$params".let { exact ->
            if (rules.call(exact, scope is SuperExpr) != null) exact
            else source.ancestors(owner).filter { up -> source.declaredMethods(up).any { it.name == methodName && it.params == params } }
                .map { "$it#$methodName$params" }.firstOrNull { rules.call(it, scope is SuperExpr) != null } ?: exact
        }
        val rule = rules.call(key, scope is SuperExpr)
        if (rule != null) {
            planTemplate(
                unit, call, rule, scope, call.arguments.toList(), null, owner, isStatic,
                unwrapFirstStringCast = (key == "net.minecraft.entity.Entity#playSound(Ljava/lang/String;FF)")
            )
            return
        }

        val mappedOwner = rawMappedType(owner)
        if (isCompat(mappedOwner)) return

        target.visibleMethod(mappedOwner, methodName, mapDesc(params))?.let { found ->
            if (!isAccessibleFrom(unit, call, found.owner, found.isPublic, found.isProtected, scope)) {
                val srg = renames.hiddenMethod("${found.owner}#${found.name}${found.desc}")
                if (srg != null) {
                    atEntries += "public ${found.owner} $srg${found.desc} # ${found.name}"
                    edits += Edit(unit.file, line(call), "forge189-1122-at-method", key, "${found.owner}#${found.name}")
                }
            }
            return
        }

        val renamed = renames.method(key) ?: source.ancestors(owner).firstNotNullOfOrNull { renames.method("$it#$methodName$params") }
        if (renamed != null && target.visibleMethod(mappedOwner, renamed, mapDesc(params)) != null) {
            unit.exprPlans += Plan(call, depth(call)) { call.setName(renamed) }
            edits += Edit(unit.file, line(call), "forge189-1122-srg-rename", methodName, renamed)
            return
        }

        // Hidden method on target -> static Access Transformer
        val targetMethodName = renamed ?: methodName
        val hiddenTarget = target.findMethod(mappedOwner, targetMethodName, mapDesc(params))
        if (hiddenTarget != null) {
            val srg = renames.hiddenMethod("${hiddenTarget.owner}#${hiddenTarget.name}${hiddenTarget.desc}")
            if (srg != null) {
                atEntries += "public ${hiddenTarget.owner} $srg${hiddenTarget.desc} # ${hiddenTarget.name}"
                if (hiddenTarget.name != methodName) {
                    unit.exprPlans += Plan(call, depth(call)) { call.setName(hiddenTarget.name) }
                }
                edits += Edit(unit.file, line(call), "forge189-1122-at-method", key, "${hiddenTarget.owner}#${hiddenTarget.name}")
                return
            }
        }

        if (ret != null) {
            derived.call(owner, mappedOwner, methodName, params, ret, isStatic, renamed)?.let { derivedRule ->
                planTemplate(unit, call, derivedRule, scope, call.arguments.toList(), null, owner, isStatic)
                return
            }
        }
    }

    private fun tryPlanFallbackCall(unit: Unit, call: MethodCallExpr): Boolean {
        val scope = call.scope.orElse(null)
        val recvBinary = if (scope != null && scope !is SuperExpr && scope !is ThisExpr) {
            inferExprBinaryType(unit, scope)
        } else {
            call.findAncestor(TypeDeclaration::class.java).orElse(null)?.let { decl ->
                val raw = runCatching { binaryName(decl.resolve()) }.getOrNull()
                if (scope is SuperExpr) raw?.let { modTypes[it]?.sdkAncestors?.firstOrNull() } else raw
            }
        } ?: return false
        val sdkRecv = if (source.has(recvBinary)) recvBinary else modTypes[recvBinary]?.sdkAncestors?.firstOrNull() ?: return false
        val argTypes = call.arguments.map { inferExprDesc(unit, it) }
        val matches = LinkedHashMap<String, Forge189SdkIndex.Member>()
        for (up in source.ancestors(sdkRecv)) {
            for (m in source.declaredMethods(up)) {
                if (m.name == call.nameAsString && m.isVisible && !matches.containsKey(m.params) &&
                    matchesFallbackArgs(m.params, argTypes, m.isVarargs)) {
                    matches[m.params] = m
                }
            }
        }
        if (matches.isEmpty()) {
            for (up in source.ancestors(sdkRecv)) {
                val ruleHit = rules.callsFor(up, call.nameAsString, scope is SuperExpr)
                    .firstOrNull { (ruleParams, _) -> matchesFallbackArgs(ruleParams, argTypes, isVarargs = false) }
                if (ruleHit != null) {
                    planTemplate(unit, call, ruleHit.second, scope, call.arguments.toList(), null, up, false)
                    return true
                }
            }
            return false
        }
        val hit = matches.values.singleOrNull() ?: return false
        if (!hit.isStatic && recvBinary != hit.owner && source.has(recvBinary)) {
            val recvRule = rules.call("$recvBinary#${hit.name}${hit.params}", scope is SuperExpr)
                ?: source.ancestors(recvBinary)
                    .takeWhile { it != hit.owner }
                    .firstNotNullOfOrNull { up -> rules.call("$up#${hit.name}${hit.params}", scope is SuperExpr) }
            if (recvRule != null) {
                planTemplate(unit, call, recvRule, scope, call.arguments.toList(), null, recvBinary, false)
                return true
            }
        }
        planSdkCall(unit, call, hit.owner, hit.name, hit.params, hit.desc.substringAfter(')'), hit.isStatic, scope)
        return true
    }

    private fun inferExprBinaryType(unit: Unit, expr: Expression): String? {
        val d = inferExprDesc(unit, expr) ?: return null
        return if (d.startsWith("L") && d.endsWith(";")) d.substring(1, d.length - 1).replace('/', '.') else null
    }

    private fun inferExprDesc(unit: Unit, expr: Expression, depth: Int = 0): String? {
        if (depth > 4) return null
        val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
        if (resolved != null) {
            when {
                resolved.isPrimitive -> return Forge189ApiRules.descriptor(resolved.asPrimitive().describe())
                resolved.isVoid -> return "V"
                resolved.isArray -> return desc(resolved)
                resolved.isReferenceType -> {
                    val b = runCatching { binaryName(resolved.asReferenceType().typeDeclaration.get()) }.getOrNull()
                    if (b != null) {
                        if ((b == "java.lang.Object" || b == "java.lang.Comparable") && expr is MethodCallExpr) {
                            inferGenericMethodReturnDesc(unit, expr)?.let { return it }
                        }
                        return "L${b.replace('.', '/')};"
                    }
                }
                resolved.isTypeVariable -> {
                    if (expr is MethodCallExpr) {
                        inferGenericMethodReturnDesc(unit, expr)?.let { return it }
                    }
                    val bound = resolved.asTypeParameter().bounds.firstOrNull()?.type
                    if (bound != null && bound.isReferenceType) {
                        val b = runCatching { binaryName(bound.asReferenceType().typeDeclaration.get()) }.getOrNull()
                        if (b != null) return "L${b.replace('.', '/')};"
                    }
                }
            }
        }
        if (expr is MethodCallExpr) {
            inferGenericMethodReturnDesc(unit, expr)?.let { return it }
        }
        return when (expr) {
            is ThisExpr -> expr.findAncestor(TypeDeclaration::class.java).orElse(null)?.let { decl ->
                runCatching { binaryName(decl.resolve()) }.getOrNull()?.let { "L${it.replace('.', '/')};" }
            }
            is NameExpr -> findLocalOrFieldAstType(expr, expr.nameAsString)?.let { (t, site) ->
                resolveAstTypeToDesc(unit, t, site)
            }
            is FieldAccessExpr -> {
                val recv = inferExprBinaryType(unit, expr.scope) ?: return null
                source.findField(recv, expr.nameAsString)?.desc?.let { return it }
                val mod = modTypes[recv] ?: return null
                val candidates = listOf(mod.name) + mod.modAncestors
                for (clsName in candidates) {
                    val cls = modTypes[clsName]?.decl ?: continue
                    for (f in cls.fields) {
                        if (f.variables.any { it.nameAsString == expr.nameAsString }) {
                            return resolveAstTypeToDesc(unit, f.commonType, cls)
                        }
                    }
                }
                null
            }
            is MethodCallExpr -> {
                val s = expr.scope.orElse(null)
                val recv = if (s != null && s !is SuperExpr && s !is ThisExpr) {
                    inferExprBinaryType(unit, s)
                } else {
                    expr.findAncestor(TypeDeclaration::class.java).orElse(null)?.let { decl ->
                        val raw = runCatching { binaryName(decl.resolve()) }.getOrNull()
                        if (s is SuperExpr) raw?.let { modTypes[it]?.sdkAncestors?.firstOrNull() } else raw
                    }
                } ?: return null
                val sdkRecv = if (source.has(recv)) recv else modTypes[recv]?.sdkAncestors?.firstOrNull() ?: return null
                val arity = expr.arguments.size
                val rets = source.ancestors(sdkRecv).flatMap { source.declaredMethods(it) }
                    .filter { it.name == expr.nameAsString && Forge189DerivedRules.split(it.params).size == arity }
                    .map { it.desc.substringAfter(')') }
                    .distinct()
                rets.singleOrNull()
            }
            else -> null
        }
    }

    private fun inferGenericMethodReturnDesc(unit: Unit, call: MethodCallExpr): String? {
        val mRes = runCatching { call.resolve() }.getOrNull() ?: return null
        if (!mRes.returnType.isTypeVariable) return null
        val retTvName = mRes.returnType.asTypeParameter().name
        for (idx in 0 until minOf(mRes.numberOfParams, call.arguments.size)) {
            val formal = mRes.getParam(idx).type
            if (!formal.isReferenceType) continue
            val formalRef = formal.asReferenceType()
            val tpIdx = formalRef.typeParametersValues().indexOfFirst {
                it.isTypeVariable && it.asTypeParameter().name == retTvName
            }
            if (tpIdx < 0) continue
            val formalBin = runCatching { binaryName(formalRef.typeDeclaration.get()) }.getOrNull()
            val arg = call.arguments[idx]
            val argType = runCatching { arg.calculateResolvedType() }.getOrNull()
            if (argType != null && argType.isReferenceType) {
                val argRef = argType.asReferenceType()
                val matchedAncestor = if (formalBin != null) {
                    val selfMatch = runCatching { binaryName(argRef.typeDeclaration.get()) }.getOrNull() == formalBin
                    if (selfMatch) argRef else runCatching { argRef.getAllAncestors() }.getOrNull()?.firstOrNull { anc ->
                        anc.typeDeclaration.map { binaryName(it) == formalBin }.orElse(false)
                    }
                } else null
                val candidate = matchedAncestor?.typeParametersValues()?.getOrNull(tpIdx)
                    ?: argRef.typeParametersValues().singleOrNull()
                if (candidate != null && candidate.isReferenceType) {
                    val candBin = runCatching { binaryName(candidate.asReferenceType().typeDeclaration.get()) }.getOrNull()
                    if (candBin != null && candBin != "java.lang.Object" && candBin != "java.lang.Comparable") {
                        return "L${candBin.replace('.', '/')};"
                    }
                }
            }
            val astTypePair = when (arg) {
                is NameExpr -> findLocalOrFieldAstType(arg, arg.nameAsString)
                is FieldAccessExpr -> findLocalOrFieldAstType(arg, arg.nameAsString)
                else -> null
            }
            val astArg = (astTypePair?.first as? ClassOrInterfaceType)?.typeArguments?.orElse(null)?.singleOrNull()
            if (astArg != null) {
                val resolvedDesc = resolveAstTypeToDesc(unit, astArg, astTypePair.second)
                if (resolvedDesc != null && resolvedDesc != "Ljava/lang/Object;" && resolvedDesc != "Ljava/lang/Comparable;") {
                    return resolvedDesc
                }
            }
        }
        return null
    }

    private fun findLocalOrFieldAstType(site: Node, name: String): Pair<Type, Node>? {
        site.findAncestor(MethodDeclaration::class.java).orElse(null)?.let { m ->
            m.parameters.firstOrNull { it.nameAsString == name }?.let { return it.type to m }
            m.findAll(VariableDeclarator::class.java).firstOrNull { it.nameAsString == name && it.parentNode.orElse(null) is VariableDeclarationExpr }
                ?.let { return it.type to m }
        }
        site.findAncestor(ConstructorDeclaration::class.java).orElse(null)?.let { c ->
            c.parameters.firstOrNull { it.nameAsString == name }?.let { return it.type to c }
            c.findAll(VariableDeclarator::class.java).firstOrNull { it.nameAsString == name && it.parentNode.orElse(null) is VariableDeclarationExpr }
                ?.let { return it.type to c }
        }
        val decl = site.findAncestor(TypeDeclaration::class.java).orElse(null) ?: return null
        val declName = runCatching { binaryName(decl.resolve()) }.getOrNull()
        val searchDecls = if (declName != null && declName in modTypes) {
            listOf(decl) + modTypes[declName]!!.modAncestors.mapNotNull { modTypes[it]?.decl }
        } else listOf(decl)
        for (d in searchDecls) {
            for (f in d.fields) {
                if (f.variables.any { it.nameAsString == name }) return f.commonType to d
            }
        }
        return null
    }

    private fun resolveAstTypeToDesc(unit: Unit, astType: Type, site: Node): String? = when (astType) {
        is PrimitiveType -> Forge189ApiRules.descriptor(astType.asString())
        is ArrayType -> resolveAstTypeToDesc(unit, astType.componentType, site)?.let { "[$it" }
        is ClassOrInterfaceType -> {
            val simple = astType.nameAsString
            val cls = site as? ClassOrInterfaceDeclaration ?: site.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val clsName = cls?.let { runCatching { binaryName(it.resolve()) }.getOrNull() }
            val clsChain = if (clsName != null && clsName in modTypes) {
                listOf(cls) + modTypes[clsName]!!.modAncestors.mapNotNull { modTypes[it]?.decl as? ClassOrInterfaceDeclaration }
            } else listOfNotNull(cls)
            val tpBound = clsChain.firstNotNullOfOrNull { c ->
                c.typeParameters.firstOrNull { it.nameAsString == simple }?.typeBound?.firstOrNull()
            }
            if (tpBound != null) {
                resolveAstTypeToDesc(unit, tpBound, site)
            } else {
                val resolved = runCatching { astType.resolve() }.getOrNull()
                if (resolved != null && resolved.isReferenceType) {
                    runCatching { binaryName(resolved.asReferenceType().typeDeclaration.get()) }.getOrNull()
                        ?.let { "L${it.replace('.', '/')};" }
                } else null
            }
        }
        else -> null
    }

    private fun matchesFallbackArgs(params: String, argTypes: List<String?>, isVarargs: Boolean = false): Boolean {
        val formal = Forge189DerivedRules.split(params)
        val widen = mapOf(
            "B" to setOf("B", "S", "I", "J", "F", "D"),
            "S" to setOf("S", "I", "J", "F", "D"),
            "C" to setOf("C", "I", "J", "F", "D"),
            "I" to setOf("I", "J", "F", "D"),
            "J" to setOf("J", "F", "D"),
            "F" to setOf("F", "D"),
            "D" to setOf("D"),
            "Z" to setOf("Z")
        )
        fun matchOne(f: String, a: String?): Boolean {
            if (a == null || f == a || f == "Ljava/lang/Object;") return true
            if (a in widen) return f in widen.getValue(a)
            if (f.startsWith("L") && f.endsWith(";") && a.startsWith("L") && a.endsWith(";")) {
                val fName = f.substring(1, f.length - 1).replace('/', '.')
                val aName = a.substring(1, a.length - 1).replace('/', '.')
                return source.isSubtype(aName, fName) ||
                    modTypes[aName]?.let { fName in it.sdkAncestors || fName in it.modAncestors } == true
            }
            return false
        }
        if (isVarargs && formal.isNotEmpty() && formal.last().startsWith("[")) {
            val fixed = formal.size - 1
            if (argTypes.size < fixed) return false
            if (!(0 until fixed).all { matchOne(formal[it], argTypes[it]) }) return false
            if (argTypes.size == formal.size && matchOne(formal.last(), argTypes.last())) return true
            val elem = formal.last().substring(1)
            return (fixed until argTypes.size).all { matchOne(elem, argTypes[it]) }
        }
        if (formal.size != argTypes.size) return false
        return formal.indices.all { matchOne(formal[it], argTypes[it]) }
    }

    private fun isGameRegistryCall(unit: Unit, call: MethodCallExpr): Boolean {
        val s = call.scope.orElse(null)?.toString()
        return when (s) {
            "net.minecraftforge.fml.common.registry.GameRegistry" -> true
            "GameRegistry" -> unit.cu.imports.any {
                !it.isStatic && (it.nameAsString == "net.minecraftforge.fml.common.registry.GameRegistry" ||
                    (it.isAsterisk && it.nameAsString == "net.minecraftforge.fml.common.registry"))
            }
            null -> unit.cu.imports.any {
                it.isStatic && (it.nameAsString == "net.minecraftforge.fml.common.registry.GameRegistry.${call.nameAsString}" ||
                    (it.isAsterisk && it.nameAsString == "net.minecraftforge.fml.common.registry.GameRegistry"))
            }
            else -> false
        }
    }

    private fun tryPlanRegisterBlock(unit: Unit, call: MethodCallExpr): Boolean {
        if (call.arguments.size < 3) return false
        val arg1 = call.arguments[1]
        if (call.arguments.size == 3 && arg1 is NullLiteralExpr) {
            markCompatUsed("LegacyGameRegistry")
            unit.exprPlans += Plan(call, depth(call)) {
                val b = call.arguments[0].clone()
                val n = call.arguments[2].clone()
                call.replace(StaticJavaParser.parseExpression<Expression>(
                    "$compat.LegacyGameRegistry.registerBlock($b, (net.minecraft.item.ItemBlock) null, $n)"))
            }
            edits += Edit(unit.file, line(call), "forge189-1122-register-block-null", call.toString(), "null ItemBlock")
            return true
        }
        if (arg1 is ClassExpr) {
            val itemType = runCatching { arg1.type.resolve().asReferenceType().typeDeclaration.get() }.getOrNull()
            val itemBinary = itemType?.let { binaryName(it) }
            val extraArgs = if (call.arguments.size == 3) {
                emptyList()
            } else if (call.arguments.size == 4 && call.arguments[3] is ArrayCreationExpr) {
                val arr = call.arguments[3] as ArrayCreationExpr
                val elem = arr.elementType.asString()
                if ((elem == "Object" || elem == "java.lang.Object") && arr.initializer.isPresent) {
                    arr.initializer.get().values.toList()
                } else listOf(arr)
            } else {
                call.arguments.drop(3)
            }
            val hasMatchingCtor = itemType != null && itemType.constructors.any { ctor ->
                val isBlockParam0 = ctor.numberOfParams >= 1 && runCatching {
                    binaryName(ctor.getParam(0).type.asReferenceType().typeDeclaration.get())
                }.getOrNull()?.let { it == "net.minecraft.block.Block" || source.isSubtype(it, "net.minecraft.block.Block") } == true
                isBlockParam0 && (ctor.numberOfParams == 1 + extraArgs.size ||
                    (extraArgs.size >= ctor.numberOfParams - 1 && ctor.numberOfParams >= 1 && ctor.getParam(ctor.numberOfParams - 1).isVariadic))
            }
            if (hasMatchingCtor && itemBinary != null) {
                markCompatUsed("LegacyGameRegistry")
                unit.exprPlans += Plan(call, depth(call)) {
                    val b = call.arguments[0].clone()
                    val n = call.arguments[2].clone()
                    val extra = if (extraArgs.isEmpty()) "" else ", " + extraArgs.joinToString(", ") { it.clone().toString() }
                    call.replace(StaticJavaParser.parseExpression<Expression>(
                        "$compat.LegacyGameRegistry.registerBlock($b, new ${canonical(itemBinary)}($b$extra), $n)"))
                }
                edits += Edit(unit.file, line(call), "forge189-1122-register-block-ctor", call.toString(), "new $itemBinary")
                return true
            }
        }
        return false
    }

    // ---- fields & writes ------------------------------------------------------------------------------------

    // A field plan always requires a declaration in source. Avoid asking the full
    // type solver about a name that no indexed class declares. For bare names, also
    // eliminate proven parameters and earlier direct block locals. Stop at nested
    // type boundaries: a field of an inner class can hide an enclosing local.
    internal class LocalBindings {
        private val localBlocks = java.util.IdentityHashMap<BlockStmt, Map<String, Int>>()
        fun clear() = localBlocks.clear()

        fun contains(ref: NameExpr, name: String = ref.nameAsString): Boolean {
            var child: Node = ref
            while (true) {
                val parent = child.parentNode.orElse(null) ?: return false
                when (parent) {
                    is TypeDeclaration<*>, is ObjectCreationExpr, is com.github.javaparser.ast.body.EnumConstantDeclaration -> return false
                    is MethodDeclaration -> return child === parent.body.orElse(null) && parent.parameters.any { it.nameAsString == name }
                    is ConstructorDeclaration -> return child === parent.body && parent.parameters.any { it.nameAsString == name }
                    is LambdaExpr -> if (child === parent.body && parent.parameters.any { it.nameAsString == name }) return true
                    is BlockStmt -> {
                        val locals = localBlocks.getOrPut(parent) {
                            buildMap {
                                for (stmt in parent.statements) {
                                    if (!stmt.isExpressionStmt) continue
                                    val decl = stmt.asExpressionStmt().expression as? VariableDeclarationExpr ?: continue
                                    val lastLine = stmt.end.orElse(null)?.line ?: continue
                                    for (variable in decl.variables) put(variable.nameAsString, lastLine)
                                }
                            }
                        }
                        val line = locals[name]
                        if (line != null && line < (child.begin.orElse(null)?.line ?: 0)) return true
                    }
                }
                child = parent
            }
        }
    }
    private val localBindings = LocalBindings()

    private fun planField(unit: Unit, expr: Expression, name: String, scope: Expression?) {
        if (!source.hasFieldName(name) || (expr is NameExpr && localBindings.contains(expr, name))) return
        val value = runCatching {
            when (expr) {
                is FieldAccessExpr -> expr.resolve()
                is NameExpr -> expr.resolve()
                else -> return
            }
        }.getOrElse { return }

        val (owner, static) = when {
            value.isField -> (runCatching { binaryName(value.asField().declaringType().asReferenceType()) }.getOrNull() ?: return) to value.asField().isStatic
            value.isEnumConstant -> (runCatching { binaryName(value.type.asReferenceType().typeDeclaration.get()) }.getOrNull() ?: return) to true
            else -> return
        }
        if (!source.has(owner)) return

        val recvOwner = if (!static) {
            if (scope != null && scope !is SuperExpr && scope !is ThisExpr) {
                runCatching { binaryName(scope.calculateResolvedType().asReferenceType().typeDeclaration.get()) }.getOrNull()
                    ?.let { if (source.has(it)) it else modTypes[it]?.sdkAncestors?.firstOrNull() }
            } else {
                expr.findAncestor(TypeDeclaration::class.java).orElse(null)?.let { decl ->
                    runCatching { binaryName(decl.resolve()) }.getOrNull()?.let { modTypes[it]?.sdkAncestors?.firstOrNull() }
                }
            }
        } else null

        val key = run {
            val recvRuleKey = if (recvOwner != null && recvOwner != owner && source.has(recvOwner)) {
                if (rules.get("$recvOwner#$name") != null || rules.set("$recvOwner#$name") != null) {
                    "$recvOwner#$name"
                } else {
                    source.ancestors(recvOwner)
                        .takeWhile { it != owner }
                        .firstOrNull { up -> rules.get("$up#$name") != null || rules.set("$up#$name") != null }
                        ?.let { "$it#$name" }
                }
            } else null
            recvRuleKey ?: "$owner#$name".let { exact ->
                if (rules.get(exact) != null || rules.set(exact) != null) exact
                else source.ancestors(owner).firstOrNull { up ->
                    source.declaredFields(up).any { it.name == name } && (rules.get("$up#$name") != null || rules.set("$up#$name") != null)
                }?.let { "$it#$name" } ?: exact
            }
        }
        val parent = expr.parentNode.orElse(null)
        val write = parent is AssignExpr && parent.target === expr ||
            parent is UnaryExpr && parent.operator.name.contains("CREMENT")

        if (!static && owner == ENTITY && name == "isDead" && expr is FieldAccessExpr) {
            val inner = unwrapNonEntityCastToEntity(expr.scope)
            if (inner != null) {
                if (!write) {
                    markCompatUsed("LegacyEntities")
                    unit.exprPlans += Plan(expr, depth(expr)) {
                        expr.replace(MethodCallExpr(StaticJavaParser.parseExpression("$compat.LegacyEntities"), "isDead", NodeList(inner.clone())))
                    }
                    edits += Edit(unit.file, line(expr), "forge189-1122-entity-cast-particle", expr.toString(), "LegacyEntities.isDead")
                    return
                } else if (parent is AssignExpr && parent.operator == AssignExpr.Operator.ASSIGN) {
                    markCompatUsed("LegacyEntities")
                    unit.exprPlans += Plan(parent, depth(parent)) {
                        parent.replace(MethodCallExpr(StaticJavaParser.parseExpression("$compat.LegacyEntities"), "setDead", NodeList(inner.clone(), parent.value.clone())))
                    }
                    edits += Edit(unit.file, line(parent), "forge189-1122-entity-cast-particle", parent.toString(), "LegacyEntities.setDead")
                    return
                }
            }
        }

        // Special clean compound & increment/decrement handling for ItemStack#stackSize
        if (key == "$ITEM_STACK#stackSize" && write && parent != null) {
            if (parent is UnaryExpr) {
                val helper = when (parent.operator) {
                    UnaryExpr.Operator.POSTFIX_INCREMENT -> "postInc"
                    UnaryExpr.Operator.PREFIX_INCREMENT -> "preInc"
                    UnaryExpr.Operator.POSTFIX_DECREMENT -> "postDec"
                    UnaryExpr.Operator.PREFIX_DECREMENT -> "preDec"
                    else -> null
                }
                if (helper != null) {
                    markCompatUsed("LegacyItemStacks")
                    unit.exprPlans += Plan(parent, depth(parent)) {
                        val recv = (expr as? FieldAccessExpr)?.scope?.clone() ?: scope?.clone() ?: ThisExpr()
                        parent.replace(MethodCallExpr(StaticJavaParser.parseExpression("$compat.LegacyItemStacks"), helper, NodeList(recv)))
                    }
                    edits += Edit(unit.file, line(parent), "forge189-1122-stacksize-unary", parent.toString(), helper)
                    return
                }
            } else if (parent is AssignExpr && (parent.operator == AssignExpr.Operator.PLUS || parent.operator == AssignExpr.Operator.MINUS)) {
                val fn = if (parent.operator == AssignExpr.Operator.PLUS) "grow" else "shrink"
                unit.exprPlans += Plan(parent, depth(parent)) {
                    val recv = (expr as? FieldAccessExpr)?.scope?.clone() ?: scope?.clone() ?: ThisExpr()
                    parent.replace(MethodCallExpr(recv, fn, NodeList(parent.value.clone())))
                }
                edits += Edit(unit.file, line(parent), "forge189-1122-stacksize-compound", parent.toString(), fn)
                return
            }
        }

        val rule = if (write) rules.set(key) else rules.get(key)
        if (rule != null) {
            if (!write && value.isEnumConstant && parent is SwitchEntry) {
                val constName = rule.body.trim().substringAfterLast('.')
                unit.exprPlans += Plan(expr, depth(expr)) { expr.replace(NameExpr(constName)) }
                edits += Edit(unit.file, line(expr), "forge189-1122-switch-enum", expr.toString(), constName)
                return
            }
            if (write) planWrite(unit, expr, parent!!, rule, scope, owner, static, key)
            else planTemplate(unit, expr, rule, scope, emptyList(), null, owner, static)
            return
        }

        val mappedOwner = rawMappedType(owner)
        if (isCompat(mappedOwner)) return

        target.visibleField(mappedOwner, name)?.let { found ->
            if (!isAccessibleFrom(unit, expr, found.owner, found.isPublic, found.isProtected, scope)) {
                planHidden(unit, expr, write, owner, name, key)
                return
            }
            if (write && found.isFinal && source.findField(owner, name)?.isFinal == false) {
                planHidden(unit, expr, write, owner, name, key)
                return
            }
            if (recvOwner != null && recvOwner != owner && source.has(recvOwner)) {
                val mappedRecv = rawMappedType(recvOwner)
                if (mappedRecv != mappedOwner) {
                    target.visibleField(mappedRecv, name)?.let { recvFound ->
                        if (!isAccessibleFrom(unit, expr, recvFound.owner, recvFound.isPublic, recvFound.isProtected, scope) ||
                            (write && recvFound.isFinal && source.findField(recvOwner, name)?.isFinal == false)) {
                            planHidden(unit, expr, write, recvOwner, name, "$recvOwner#$name")
                            return
                        }
                    }
                }
            }
            return
        }

        val renamed = renames.field(key) ?: source.ancestors(owner).firstNotNullOfOrNull { renames.field("$it#$name") }
        val renamedFound = renamed?.let { target.visibleField(mappedOwner, it) }
        if (renamed != null && renamedFound != null) {
            val inaccessible = !isAccessibleFrom(unit, expr, renamedFound.owner, renamedFound.isPublic, renamedFound.isProtected, scope)
            val newlyFinal = write && renamedFound.isFinal && source.findField(owner, name)?.isFinal == false
            if (inaccessible || newlyFinal) {
                planHidden(unit, expr, write, owner, name, key)
                return
            }
            unit.exprPlans += Plan(expr, depth(expr)) {
                when (expr) {
                    is FieldAccessExpr -> expr.setName(renamed)
                    is NameExpr -> expr.setName(renamed)
                }
            }
            edits += Edit(unit.file, line(expr), "forge189-1122-srg-rename", name, renamed)
            return
        }

        planHidden(unit, expr, write, owner, name, key)
    }

    private fun planHidden(unit: Unit, expr: Expression, write: Boolean, owner: String, name: String, key: String): Boolean {
        val mappedOwner = rawMappedType(owner)
        val renamed = renames.field(key) ?: source.ancestors(owner).firstNotNullOfOrNull { renames.field("$it#$name") }
        val targetName = renamed?.takeIf { target.findField(mappedOwner, it) != null } ?: name
        val found = target.findField(mappedOwner, targetName) ?: return false
        val srg = renames.hiddenField("${found.owner}#${found.name}") ?: found.name
        val modPrefix = if (write && found.isFinal) "public-f" else "public"
        atEntries += "$modPrefix ${found.owner} $srg # ${found.name}"
        if (targetName != name) {
            unit.exprPlans += Plan(expr, depth(expr)) {
                when (expr) {
                    is FieldAccessExpr -> expr.setName(targetName)
                    is NameExpr -> expr.setName(targetName)
                }
            }
        }
        edits += Edit(unit.file, line(expr), "forge189-1122-at-field", key, "$modPrefix ${found.owner} $srg")
        return true
    }

    private fun planWrite(
        unit: Unit,
        expr: Expression,
        parent: Node,
        rule: Forge189ApiRules.Entry,
        scope: Expression?,
        owner: String,
        static: Boolean,
        key: String
    ) {
        if (parent is AssignExpr && parent.operator == AssignExpr.Operator.ASSIGN) {
            planTemplate(unit, parent, rule, scope, emptyList(), parent.value, owner, static)
            return
        }
        val getRule = rules.get(key) ?: return
        val targetExpr = parent as? Expression ?: return
        unit.exprPlans += Plan(targetExpr, depth(targetExpr)) {
            val liveScope = (expr as? FieldAccessExpr)?.scope ?: scope
            val current = instantiate(unit, expr, getRule.body, liveScope?.clone(), emptyList(), null, owner, static)
            val value: Expression = when (targetExpr) {
                is AssignExpr -> BinaryExpr(current, EnclosedExpr(targetExpr.value.clone()), targetExpr.operator.toBinaryOperator().get())
                is UnaryExpr -> BinaryExpr(current, IntegerLiteralExpr("1"),
                    if (targetExpr.operator.name.contains("INCREMENT")) BinaryExpr.Operator.PLUS else BinaryExpr.Operator.MINUS)
                else -> error("unexpected write")
            }
            val replacement = instantiate(unit, expr, rule.body, liveScope?.clone(), emptyList(), value, owner, static)
            targetExpr.replace(replacement)
        }
    }

    // ---- constructors ---------------------------------------------------------------------------------------

    private fun planNew(unit: Unit, expr: ObjectCreationExpr) {
        if (expr.anonymousClassBody.isPresent) return
        val resolved = runCatching { expr.resolve() }.getOrNull()
        val (owner, params) = if (resolved != null) {
            val own = runCatching { binaryName(resolved.declaringType()) }.getOrNull() ?: return
            val prm = runCatching { paramDesc(resolved) }.getOrNull() ?: return
            own to prm
        } else {
            val own = runCatching { binaryName(expr.type.resolve().asReferenceType().typeDeclaration.get()) }.getOrNull() ?: return
            if (!source.has(own)) return
            val argTypes = expr.arguments.map { inferExprDesc(unit, it) }
            val candidates = source.declaredMethods(own).filter { m ->
                m.name == "<init>" && m.isVisible && matchesFallbackArgs(m.params, argTypes, m.isVarargs)
            }
            val matched = candidates.singleOrNull()
                ?: candidates.filter { rules.construct("$own${it.params}") != null }.singleOrNull()
                ?: return
            own to matched.params
        }
        if (!source.has(owner)) return
        val key = "$owner$params"
        rules.construct(key)?.let { rule ->
            planTemplate(unit, expr, rule, null, expr.arguments.toList(), null, owner, true)
            return
        }
    }

    private fun planSuperCtor(unit: Unit, stmt: ExplicitConstructorInvocationStmt) {
        if (stmt.isThis) return
        val ctor = runCatching { stmt.resolve() }.getOrNull()
        val (owner, params) = if (ctor != null) {
            val own = runCatching { binaryName(ctor.declaringType()) }.getOrNull() ?: return
            val prm = runCatching { paramDesc(ctor) }.getOrNull() ?: return
            own to prm
        } else {
            val cls = stmt.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return
            val clsBinary = runCatching { binaryName(cls.resolve()) }.getOrNull() ?: return
            val mod = modTypes[clsBinary] ?: return
            val own = mod.sdkAncestors.firstOrNull { source.classes[it]?.isInterface == false } ?: return
            val argTypes = stmt.arguments.map { inferExprDesc(unit, it) }
            val candidates = source.declaredMethods(own).filter { m ->
                m.name == "<init>" && m.isVisible && matchesFallbackArgs(m.params, argTypes, m.isVarargs)
            }
            val matched = candidates.singleOrNull()
                ?: candidates.filter { rules.construct("$own${it.params}", superCall = true) != null }.singleOrNull()
                ?: return
            own to matched.params
        }
        if (!source.has(owner)) return
        val rule = rules.construct("$owner$params", superCall = true) ?: return
        val before = stmt.toString().take(200)
        val argsSnapshot = stmt.arguments.toList()
        expand(rule.body) // ensure compatUsed is recorded during analysis before generateCompat
        unit.declPlans += {
            val block = stmt.parentNode.orElse(null) as? BlockStmt
            val stmtIdx = block?.statements?.indexOfFirst { it === stmt } ?: -1
            val currentArgs = stmt.arguments.toList().ifEmpty { argsSnapshot }
            val text = expand(rule.body.trim()).let { if (it.endsWith(";") || it.endsWith("}")) it else "$it;" }
            val parsedBlock = StaticJavaParser.parse("class __D { __D() {\n$text\n} }")
                .getClassByName("__D").orElseThrow().constructors.single().body
            substitutePlaceholders(parsedBlock, null, currentArgs, null, owner, true)
            val newStmts = parsedBlock.statements.toList()
            val superStmt = newStmts.firstOrNull() as? ExplicitConstructorInvocationStmt
            if (superStmt != null) {
                if (rule.flag("forward-tail")) {
                    for (extra in currentArgs.drop(1)) superStmt.addArgument(extra.clone())
                } else if (rule.flag("forward-tail-last")) {
                    val tailCall = superStmt.arguments.lastOrNull() as? MethodCallExpr
                    if (tailCall != null) {
                        for (extra in currentArgs.drop(1)) tailCall.addArgument(extra.clone())
                    }
                }
                if (block != null && stmtIdx >= 0 && rule.flag("forward-tail-last")) {
                    // Folding a vararg tail into a nested call can make JavaParser
                    // compare every possible alignment of the old and new arguments.
                    // Replace this one statement and retain its attached comment.
                    val replacement = superStmt.clone()
                    stmt.comment.ifPresent { replacement.setComment(it.clone()) }
                    block.statements[stmtIdx] = replacement
                } else {
                    stmt.setArguments(superStmt.arguments)
                }
                if (block != null && stmtIdx >= 0 && newStmts.size > 1) {
                    newStmts.drop(1).forEachIndexed { offset, extraStmt ->
                        block.addStatement(stmtIdx + 1 + offset, extraStmt.clone())
                    }
                }
            }
        }
        edits += Edit(unit.file, line(stmt), "forge189-1122-super-ctor", before, rule.body.take(120))
    }

    private fun planInstanceOf(unit: Unit, expr: InstanceOfExpr) {
        val resolved = runCatching { expr.type.resolve() }.getOrNull() ?: return
        if (!resolved.isReferenceType) return
        val name = binaryName(resolved.asReferenceType().typeDeclaration.orElse(null) ?: return)
        if (name == "net.minecraft.entity.boss.IBossDisplayData") {
            markCompatUsed("LegacyEntities")
            unit.exprPlans += Plan(expr, depth(expr)) {
                val inner = expr.expression.clone()
                expr.replace(StaticJavaParser.parseExpression<Expression>("$compat.LegacyEntities.isBoss($inner)"))
            }
            edits += Edit(unit.file, line(expr), "forge189-1122-instanceof", expr.toString(), "LegacyEntities.isBoss")
        }
    }

    private fun isAccessibleFrom(
        unit: Unit,
        site: Node,
        targetOwner: String,
        isPublic: Boolean,
        isProtected: Boolean,
        scope: Expression?
    ): Boolean {
        if (isPublic) return true
        val enclosingDecl = site.findAncestor(TypeDeclaration::class.java).orElse(null) ?: return false
        val enclosingName = runCatching { binaryName(enclosingDecl.resolve()) }.getOrNull()
        val enclosingPkg = enclosingName?.substringBeforeLast('.', "") ?: ""
        val targetPkg = targetOwner.substringBeforeLast('.', "")
        if (enclosingPkg == targetPkg && targetPkg.isNotEmpty()) return true
        if (!isProtected) return false
        val enclosingMod = enclosingName?.let { modTypes[it] } ?: return false
        val isSubclass = targetOwner in enclosingMod.sdkAncestors || enclosingMod.sdkAncestors.any { rawMappedType(it) == targetOwner }
        if (!isSubclass) return false
        if (scope == null || scope is ThisExpr || scope is SuperExpr) return true
        val recvType = runCatching { scope.calculateResolvedType() }.getOrNull() ?: return false
        if (!recvType.isReferenceType) return false
        val recvName = runCatching { binaryName(recvType.asReferenceType().typeDeclaration.orElse(null) ?: return false) }.getOrNull() ?: return false
        return recvName == enclosingName || (modTypes[recvName]?.modAncestors?.contains(enclosingName) == true)
    }

    // ---- overrides, missing implementations, return clashes & IModGuiFactory --------------------------------

    private fun planSdkReturnClashes() {
        for (modType in modTypes.values) {
            val decl = modType.decl as? ClassOrInterfaceDeclaration ?: continue
            val mappedSdks = modType.sdkAncestors.map { rawMappedType(it) }
                .filter { target.has(it) }
                .flatMapTo(LinkedHashSet()) { target.ancestors(it) }
            for (method in decl.methods) {
                if (method.isStatic) continue
                val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
                val params = runCatching { paramDesc(resolved) }.getOrNull() ?: continue
                val retDesc = runCatching { desc(resolved.returnType) }.getOrNull() ?: continue
                val mName = method.nameAsString
                val existsInSourceSdk = modType.sdkAncestors.any { up ->
                    source.declaredMethods(up).any { it.name == mName && it.params == params && !it.isStatic }
                }
                if (existsInSourceSdk) continue
                val mappedParams = mapDesc(params)
                val targetHit = mappedSdks.firstNotNullOfOrNull { up ->
                    target.declaredMethods(up).firstOrNull { it.name == mName && it.params == mappedParams && !it.isStatic }
                } ?: continue
                val targetRet = targetHit.desc.substringAfter(')')
                if (mapDesc(retDesc) == targetRet) continue

                val newName = "${mName}__modporterLegacy"
                clashedMethods[modType.name to "$mName$params"] = newName
                for (sub in modTypes.values) {
                    if (modType.name in sub.modAncestors) {
                        clashedMethods[sub.name to "$mName$params"] = newName
                    }
                }
                modType.declared -= "$mName$params"
                modType.declared += "$newName$params"
                modType.unit.declPlans += {
                    method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                    method.setName(newName)
                }
                edits += Edit(modType.unit.file, line(method), "forge189-1122-return-clash-decl", mName, newName)
            }
        }
    }

    private fun planRenamedOverrides() {
        for (modType in modTypes.values) {
            val decl = modType.decl as? ClassOrInterfaceDeclaration ?: continue
            if (decl.isInterface || modType.sdkAncestors.isEmpty()) continue
            for (method in decl.methods) {
                if (method.isStatic || method.isPrivate) continue
                val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
                val params = runCatching { paramDesc(resolved) }.getOrNull() ?: continue
                val retDesc = runCatching { desc(resolved.returnType) }.getOrNull() ?: continue
                val mName = method.nameAsString
                var matchedParams = params
                val sdkOwner = modType.sdkAncestors.firstOrNull { up ->
                    source.declaredMethods(up).any { it.name == mName && it.params == params && !it.isStatic }
                } ?: run {
                    var foundUp: String? = null
                    for (up in modType.sdkAncestors) {
                        val m = source.declaredMethods(up).firstOrNull {
                            it.name == mName && !it.isStatic && matchesGenericOverride(params, it.params)
                        }
                        if (m != null) {
                            foundUp = up
                            matchedParams = m.params
                            break
                        }
                    }
                    foundUp
                } ?: continue
                val key = modType.sdkAncestors.firstNotNullOfOrNull { up ->
                    "$up#$mName$matchedParams".takeIf { rules.override(it) != null }
                } ?: "$sdkOwner#$mName$matchedParams"
                val rule = rules.override(key) ?: continue
                if (!rule.flag("rename") || rule.body.isBlank()) continue
                var text = compatPlaceholder.replace(expand(rule.body.trim())) { "modporter.compat" }.replace("\$self", "x")
                text = text.replace(Regex("""[$][TI]\d+"""), "java.lang.Object")
                val parsed = runCatching { StaticJavaParser.parseBodyDeclaration(text) as? MethodDeclaration }.getOrNull() ?: continue
                val bridgeRet = Forge189ApiRules.descriptor(parsed.typeAsString.substringBefore('<'))
                if (bridgeRet == mapDesc(retDesc)) continue
                val renamed = "${mName}__modporter189"
                clashedMethods.putIfAbsent(modType.name to "$mName$params", renamed)
                for (sub in modTypes.values) {
                    if (modType.name in sub.modAncestors) {
                        clashedMethods.putIfAbsent(sub.name to "$mName$params", renamed)
                    }
                }
            }
        }
    }

    private fun directSdkSupertypes(modType: ModType): Set<String> {
        val out = LinkedHashSet<String>()
        fun collectFromDecl(cls: ClassOrInterfaceDeclaration) {
            for (t in cls.extendedTypes + cls.implementedTypes) {
                val bin = runCatching { t.resolve() }.getOrNull()
                    ?.takeIf { it.isReferenceType }
                    ?.let { it.asReferenceType().typeDeclaration.orElse(null) }
                    ?.let { binaryName(it) }
                if (bin != null && source.has(bin)) out += bin
            }
        }
        (modType.decl as? ClassOrInterfaceDeclaration)?.let { collectFromDecl(it) }
        for (anc in modType.modAncestors) {
            (modTypes[anc]?.decl as? ClassOrInterfaceDeclaration)?.let { collectFromDecl(it) }
        }
        return if (out.isNotEmpty()) out else modType.sdkAncestors
    }

    private fun mappedImplementationTypes(types: Set<String>): Set<String> =
        types.map { sourceType ->
            val mapped = rawMappedType(sourceType)
            // A generated interface is absent from the SDK index. Its inherited
            // abstract methods still apply to concrete and anonymous models.
            if (canonical(mapped) == "$compat.LegacyModels.SmartBlockModel") {
                "net.minecraft.client.renderer.block.model.IBakedModel"
            } else mapped
        }.filter { target.has(it) }.flatMapTo(LinkedHashSet()) { target.ancestors(it) }

    private fun computeSdkMethodSets(mappedClasses: Set<String>): Pair<Set<String>, Set<String>> {
        val nonInterfaceClasses = mappedClasses.filter { target.classes[it]?.isInterface == false }
        val superOfAnother = nonInterfaceClasses.mapNotNull { target.classes[it]?.superName }.toSet()
        val leafClass = nonInterfaceClasses.firstOrNull { it !in superOfAnother }
        val classMethodAbstract = HashMap<String, Boolean>()
        var cur = leafClass
        val visitedChain = HashSet<String>()
        while (cur != null && visitedChain.add(cur)) {
            for (m in target.declaredMethods(cur)) {
                if (!m.isStatic) {
                    classMethodAbstract.putIfAbsent(m.name + m.params, m.isAbstract)
                }
            }
            cur = target.classes[cur]?.superName
        }
        val concreteSdkMethods = classMethodAbstract.filterValues { !it }.keys.toMutableSet()
        for (iface in mappedClasses) {
            if (target.classes[iface]?.isInterface != true) continue
            for (m in target.declaredMethods(iface)) {
                if (!m.isStatic && !m.isAbstract && (m.name + m.params) !in classMethodAbstract) {
                    concreteSdkMethods += (m.name + m.params)
                }
            }
        }
        val abstractSdkMethods = classMethodAbstract.filterValues { it }.keys.toMutableSet()
        for (iface in mappedClasses) {
            if (target.classes[iface]?.isInterface != true) continue
            for (m in target.declaredMethods(iface)) {
                if (!m.isStatic && m.isAbstract && (m.name + m.params) !in concreteSdkMethods) {
                    abstractSdkMethods += (m.name + m.params)
                }
            }
        }
        return concreteSdkMethods to abstractSdkMethods
    }

    private fun addMissingImplRules(
        unit: Unit,
        siteNode: Node,
        sdkAncestors: Set<String>,
        mappedClasses: Set<String>,
        alreadyDeclared: MutableSet<String>,
        existingMethods: () -> List<MethodDeclaration>,
        existingFieldNames: () -> Set<String>,
        addMember: (com.github.javaparser.ast.body.BodyDeclaration<*>) -> kotlin.Unit,
        skipRule: (Forge189ApiRules.Entry) -> Boolean
    ) {
        val (concreteSdkMethods, abstractSdkMethods) = computeSdkMethodSets(mappedClasses)
        for (rule in rules.implementations) {
            if (rule.owner !in sdkAncestors || rawMappedType(rule.owner) !in mappedClasses) continue
            if (skipRule(rule)) continue
            val expanded = expand(rule.body.trim())
            val dummy = runCatching { StaticJavaParser.parse("class __DummyStub {\n$expanded\n}") }.getOrNull() ?: continue
            val members = dummy.getClassByName("__DummyStub").orElse(null)?.members ?: continue
            val neededMethods = members.filterIsInstance<MethodDeclaration>().filter { member ->
                val paramSig = "(" + member.parameters.joinToString("") { p ->
                    Forge189ApiRules.descriptor(p.typeAsString.substringBefore('<'))
                } + ")"
                val sig = member.nameAsString + paramSig
                sig in abstractSdkMethods && sig !in concreteSdkMethods && sig !in alreadyDeclared
            }
            if (neededMethods.isEmpty()) continue
            val curFields = existingFieldNames()
            val needed = members.filter { member ->
                when (member) {
                    is MethodDeclaration -> member in neededMethods
                    is FieldDeclaration -> {
                        val fName = member.variables.firstOrNull()?.nameAsString
                        fName != null && fName !in curFields
                    }
                    else -> true
                }
            }
            for (m in needed) {
                if (m is MethodDeclaration) {
                    val paramSig = "(" + m.parameters.joinToString("") { p -> Forge189ApiRules.descriptor(p.typeAsString.substringBefore('<')) } + ")"
                    alreadyDeclared += m.nameAsString + paramSig
                }
            }
            unit.declPlans += {
                val presentFieldNames = existingFieldNames()
                needed.forEach { stub ->
                    val cloned = stub.clone()
                    if (cloned is MethodDeclaration) {
                        val pNames = cloned.parameters.map { it.typeAsString.substringAfterLast('.') }
                        if (existingMethods().none { it.nameAsString == cloned.nameAsString && it.parameters.map { p -> p.typeAsString.substringAfterLast('.') } == pNames }) {
                            addMember(cloned)
                        }
                    } else if (cloned is FieldDeclaration) {
                        val fName = cloned.variables.firstOrNull()?.nameAsString
                        if (fName != null && fName !in presentFieldNames) {
                            addMember(cloned)
                        }
                    }
                }
            }
            edits += Edit(unit.file, line(siteNode), "forge189-1122-implements", rule.owner, needed.joinToString(",") {
                (it as? MethodDeclaration)?.nameAsString ?: it.toString().take(30)
            })
        }
    }

    private fun planMissingImplementations() {
        if (rules.implementations.isEmpty()) return
        for (modType in modTypes.values) {
            val cls = modType.decl as? ClassOrInterfaceDeclaration ?: continue
            if (cls.isInterface) continue
            val directSdks = directSdkSupertypes(modType)
            val mappedClasses = mappedImplementationTypes(directSdks)
            val modHierarchyDeclared = (modType.declared + modType.added +
                modType.modAncestors.flatMap { anc -> modTypes[anc]?.let { it.declared + it.added } ?: emptySet() }).toMutableSet()

            addMissingImplRules(
                unit = modType.unit,
                siteNode = cls,
                sdkAncestors = modType.sdkAncestors,
                mappedClasses = mappedClasses,
                alreadyDeclared = modHierarchyDeclared,
                existingMethods = { cls.methods },
                existingFieldNames = { cls.fields.flatMap { f -> f.variables.map { v -> v.nameAsString } }.toSet() },
                addMember = { m -> cls.addMember(m) },
                skipRule = { rule ->
                    modType.modAncestors.any { anc ->
                        val sup = modTypes[anc]
                        val supCls = sup?.decl as? ClassOrInterfaceDeclaration
                        supCls != null && !supCls.isInterface && rule.owner in sup.sdkAncestors
                    }
                }
            )
            modType.added += modHierarchyDeclared

            if ("mezz.jei.api.recipe.IRecipeWrapper" in modType.sdkAncestors) {
                val superModAlreadyCovers = modType.modAncestors.any { anc ->
                    val sup = modTypes[anc]
                    val supCls = sup?.decl as? ClassOrInterfaceDeclaration
                    supCls != null && !supCls.isInterface && "mezz.jei.api.recipe.IRecipeWrapper" in sup.sdkAncestors
                }
                if (!superModAlreadyCovers) {
                    markCompatUsed("LegacyJei")
                    val wrapperIface = "$compat.LegacyJei.LegacyRecipeWrapper"
                    modType.unit.declPlans += {
                        if (cls.implementedTypes.none { it.asString().endsWith("LegacyRecipeWrapper") }) {
                            cls.addImplementedType(StaticJavaParser.parseClassOrInterfaceType(wrapperIface))
                        }
                    }
                    edits += Edit(modType.unit.file, line(cls), "forge189-1122-implements-iface", "mezz.jei.api.recipe.IRecipeWrapper", wrapperIface)
                }
            }
            if ("mezz.jei.api.IModPlugin" in modType.sdkAncestors) {
                val superModAlreadyCovers = modType.modAncestors.any { anc ->
                    val sup = modTypes[anc]
                    val supCls = sup?.decl as? ClassOrInterfaceDeclaration
                    supCls != null && !supCls.isInterface && "mezz.jei.api.IModPlugin" in sup.sdkAncestors
                }
                if (!superModAlreadyCovers) {
                    markCompatUsed("LegacyJei")
                    val pluginIface = "$compat.LegacyJei.LegacyModPlugin"
                    modType.unit.declPlans += {
                        if (cls.implementedTypes.none { it.asString().endsWith("LegacyModPlugin") }) {
                            cls.addImplementedType(StaticJavaParser.parseClassOrInterfaceType(pluginIface))
                        }
                    }
                    edits += Edit(modType.unit.file, line(cls), "forge189-1122-implements-iface", "mezz.jei.api.IModPlugin", pluginIface)
                }
            }
            if ("mezz.jei.api.recipe.transfer.IRecipeTransferHandler" in modType.sdkAncestors) {
                val superModAlreadyCovers = modType.modAncestors.any { anc ->
                    val sup = modTypes[anc]
                    val supCls = sup?.decl as? ClassOrInterfaceDeclaration
                    supCls != null && !supCls.isInterface && "mezz.jei.api.recipe.transfer.IRecipeTransferHandler" in sup.sdkAncestors
                }
                if (!superModAlreadyCovers) {
                    markCompatUsed("LegacyJei")
                    val transferIface = "$compat.LegacyJei.LegacyRecipeTransferHandler"
                    modType.unit.declPlans += {
                        if (cls.implementedTypes.none { it.asString().endsWith("LegacyRecipeTransferHandler") }) {
                            cls.addImplementedType(StaticJavaParser.parseClassOrInterfaceType(transferIface))
                        }
                    }
                    edits += Edit(modType.unit.file, line(cls), "forge189-1122-implements-iface", "mezz.jei.api.recipe.transfer.IRecipeTransferHandler", transferIface)
                }
            }

            if ("net.minecraft.block.Block" in modType.sdkAncestors) {
                val callsSetBounds = cls.findAll(MethodCallExpr::class.java).any {
                    it.nameAsString == "setBlockBounds" && it.arguments.size == 6
                }
                val hasBoundsOverride = modHierarchyDeclared.any { sig ->
                    sig.startsWith("getBoundingBox(") || sig.startsWith("setBlockBoundsBasedOnState(")
                }
                if (callsSetBounds && !hasBoundsOverride) {
                    markCompatUsed("LegacyWorlds")
                    val stubSrc = "@Override\npublic net.minecraft.util.math.AxisAlignedBB getBoundingBox(net.minecraft.block.state.IBlockState a0, net.minecraft.world.IBlockAccess a1, net.minecraft.util.math.BlockPos a2) {\n    return $compat.LegacyWorlds.getBlockBounds(this);\n}"
                    val stubMethod = StaticJavaParser.parseBodyDeclaration(stubSrc) as MethodDeclaration
                    modType.added += "getBoundingBox(Lnet/minecraft/block/state/IBlockState;Lnet/minecraft/world/IBlockAccess;Lnet/minecraft/util/math/BlockPos;)"
                    modType.unit.declPlans += {
                        if (cls.methods.none { it.nameAsString == "getBoundingBox" && it.parameters.size == 3 }) {
                            cls.addMember(stubMethod.clone())
                        }
                    }
                    edits += Edit(modType.unit.file, line(cls), "forge189-1122-block-bounds-bridge", "setBlockBounds", "getBoundingBox")
                }
            }

            if ("net.minecraft.tileentity.TileEntity" in modType.sdkAncestors) {
                val hasShouldRefresh = modHierarchyDeclared.any { it.startsWith("shouldRefresh(") } ||
                    modType.modAncestors.any { anc -> modTypes[anc]?.added?.any { it.startsWith("shouldRefresh(") } == true }
                val selfStateCall = if (!hasShouldRefresh) {
                    cls.methods.asSequence()
                        .flatMap { it.findAll(MethodCallExpr::class.java).asSequence() }
                        .any { call ->
                            call.nameAsString == "setBlockState" && call.arguments.size in 2..3 && run {
                                val posArg = call.getArgument(0).toString().trim()
                                val stateArg = call.getArgument(1).toString()
                                val ownPos = posArg in setOf("pos", "this.pos", "getPos()", "this.getPos()")
                                val ownBlock = "getBlockType()" in stateArg || "blockType" in stateArg || "getBlockState($posArg)" in stateArg
                                val stateUpdate = ".withProperty(" in stateArg || ".getStateFromMeta(" in stateArg
                                ownPos && ownBlock && stateUpdate
                            }
                        }
                } else false
                if (selfStateCall) {
                    val stubSrc = "@Override\npublic boolean shouldRefresh(net.minecraft.world.World world, net.minecraft.util.math.BlockPos pos, net.minecraft.block.state.IBlockState oldState, net.minecraft.block.state.IBlockState newState) {\n    return oldState.getBlock() != newState.getBlock();\n}"
                    val stubMethod = StaticJavaParser.parseBodyDeclaration(stubSrc) as MethodDeclaration
                    modType.added += "shouldRefresh(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/IBlockState;Lnet/minecraft/block/state/IBlockState;)"
                    modType.unit.declPlans += {
                        if (cls.methods.none { it.nameAsString == "shouldRefresh" && it.parameters.size == 4 }) {
                            cls.addMember(stubMethod.clone())
                        }
                    }
                    edits += Edit(modType.unit.file, line(cls), "forge189-1122-tileentity-should-refresh", "setBlockState", "shouldRefresh")
                }
            }
        }

        // Also handle anonymous classes (`new SomeInterfaceOrClass(...) { ... }`)
        for (unit in units) {
            for (oce in unit.cu.findAll(ObjectCreationExpr::class.java)) {
                val body = oce.anonymousClassBody.orElse(null) ?: continue
                val baseBinary = runCatching {
                    val rt = oce.type.resolve()
                    if (rt.isReferenceType) binaryName(rt.asReferenceType().typeDeclaration.orElse(null) ?: return@runCatching null) else null
                }.getOrNull() ?: continue
                val sdkAncestors = LinkedHashSet<String>()
                val directSdks = LinkedHashSet<String>()
                if (source.has(baseBinary)) {
                    sdkAncestors += source.ancestors(baseBinary)
                    directSdks += baseBinary
                } else {
                    val baseMod = modTypes[baseBinary] ?: continue
                    sdkAncestors += baseMod.sdkAncestors
                    directSdks += directSdkSupertypes(baseMod)
                }
                val mappedClasses = mappedImplementationTypes(directSdks)
                if (mappedClasses.isEmpty()) continue
                val alreadyDeclared = LinkedHashSet<String>()
                for (m in body.filterIsInstance<MethodDeclaration>()) {
                    runCatching { alreadyDeclared += m.nameAsString + paramDesc(m.resolve()) }
                }
                anonAdded[oce]?.let { alreadyDeclared += it }
                addMissingImplRules(
                    unit = unit,
                    siteNode = oce,
                    sdkAncestors = sdkAncestors,
                    mappedClasses = mappedClasses,
                    alreadyDeclared = alreadyDeclared,
                    existingMethods = { body.filterIsInstance<MethodDeclaration>() },
                    existingFieldNames = { body.filterIsInstance<FieldDeclaration>().flatMap { f -> f.variables.map { v -> v.nameAsString } }.toSet() },
                    addMember = { m -> body.add(m) },
                    skipRule = { _ -> false }
                )
            }
        }
    }

    private fun planOverride(unit: Unit, method: MethodDeclaration) {
        if (method.isStatic) return
        val resolved = runCatching { method.resolve() }.getOrNull() ?: return
        val params = runCatching { paramDesc(resolved) }.getOrNull() ?: return
        val name = method.nameAsString

        val parentNode = method.parentNode.orElse(null)
        val enclosingCls = parentNode as? ClassOrInterfaceDeclaration
        val enclosingType = (parentNode as? com.github.javaparser.ast.body.TypeDeclaration<*>)?.takeIf {
            it is ClassOrInterfaceDeclaration || it is com.github.javaparser.ast.body.EnumDeclaration
        }
        val enclosingAnon = (parentNode as? ObjectCreationExpr)?.takeIf { it.anonymousClassBody.isPresent }
        if (enclosingType == null && enclosingAnon == null) return

        val modType: ModType?
        val sdkAncestors: List<String>
        if (enclosingType != null) {
            val ownerName = runCatching { binaryName(enclosingType.resolve()) }.getOrNull() ?: return
            modType = modTypes[ownerName] ?: return
            sdkAncestors = modType.sdkAncestors.toList()
        } else {
            modType = null
            val baseBinary = runCatching {
                val rt = enclosingAnon!!.type.resolve()
                if (rt.isReferenceType) binaryName(rt.asReferenceType().typeDeclaration.orElse(null) ?: return) else null
            }.getOrNull() ?: return
            sdkAncestors = if (source.has(baseBinary)) source.ancestors(baseBinary)
            else modTypes[baseBinary]?.sdkAncestors?.toList() ?: return
        }

        if (name == "getItemCameraTransforms" && params == "()" &&
            "net.minecraft.client.resources.model.IBakedModel" in sdkAncestors &&
            method.typeAsString.substringAfterLast('.') == "ItemCameraTransforms") {
            val only = method.body.orElse(null)?.statements?.singleOrNull()
            if (only is com.github.javaparser.ast.stmt.ReturnStmt && only.expression.orElse(null) is NullLiteralExpr) {
                val fallback = "net.minecraft.client.renderer.block.model.ItemCameraTransforms.DEFAULT"
                unit.declPlans += { only.setExpression(StaticJavaParser.parseExpression<Expression>(fallback)) }
                edits += Edit(unit.file, line(method), "forge189-1122-camera-transforms", "null", fallback)
            }
        }

        val addMember: (com.github.javaparser.ast.body.BodyDeclaration<*>) -> kotlin.Unit = { member ->
            if (enclosingType != null) {
                if (enclosingType is com.github.javaparser.ast.body.EnumDeclaration) {
                    unit.forceFormattedPrint = true
                }
                enclosingType.addMember(member)
            } else {
                enclosingAnon!!.anonymousClassBody.get().add(member)
            }
        }
        val existingMethods: () -> List<MethodDeclaration> = {
            if (enclosingType != null) enclosingType.methods
            else enclosingAnon!!.anonymousClassBody.get().filterIsInstance<MethodDeclaration>()
        }

        if (method.isPrivate) {
            val mappedParams = mapDesc(params)
            val targetHit = sdkAncestors.firstNotNullOfOrNull { up ->
                target.visibleMethod(rawMappedType(up), name, mappedParams)
            }
            if (targetHit != null) {
                val targetKw = if (targetHit.isPublic) Modifier.Keyword.PUBLIC else Modifier.Keyword.PROTECTED
                val targetLabel = if (targetHit.isPublic) "public" else "protected"
                unit.declPlans += {
                    method.modifiers.removeIf { it.keyword == Modifier.Keyword.PRIVATE }
                    method.addModifier(targetKw)
                }
                edits += Edit(unit.file, line(method), "forge189-1122-widen-visibility", name, targetLabel)
            }
            return
        }
        var matchedParams = params
        val sdkOwner = sdkAncestors.firstOrNull { up ->
            source.declaredMethods(up).any { it.name == name && it.params == params && !it.isStatic }
        } ?: run {
            var foundUp: String? = null
            for (up in sdkAncestors) {
                val m = source.declaredMethods(up).firstOrNull {
                    it.name == name && !it.isStatic && matchesGenericOverride(params, it.params)
                }
                if (m != null) {
                    foundUp = up
                    matchedParams = m.params
                    break
                }
            }
            foundUp
        } ?: return

        if (matchedParams != params) {
            val siblingCoversExact = existingMethods().any { other ->
                other !== method && other.nameAsString == name &&
                    runCatching { paramDesc(other.resolve()) }.getOrNull() == matchedParams
            }
            if (siblingCoversExact) {
                if (method.annotations.any { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }) {
                    unit.declPlans += {
                        method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                    }
                    edits += Edit(unit.file, line(method), "forge189-1122-strip-duplicate-bridge-override", name, params)
                }
                return
            }
        }

        if (sdkOwner == "net.minecraft.item.Item" && name == "getColorFromItemStack" &&
            params == "(Lnet/minecraft/item/ItemStack;I)" && enclosingCls != null &&
            modType != null && modType.modAncestors.none { anc ->
                modTypes[anc]?.let { m -> (name + params) in m.declared } == true
            }
        ) {
            markCompatUsed("LegacyItemColors")
            unit.declPlans += {
                val coloredIface = "$compat.LegacyItemColors.ColoredItem"
                if (enclosingCls.implementedTypes.none { it.nameWithScope.endsWith("ColoredItem") }) {
                    enclosingCls.addImplementedType(StaticJavaParser.parseClassOrInterfaceType(coloredIface))
                }
            }
        }

        val key = sdkAncestors.firstNotNullOfOrNull { up ->
            "$up#$name$matchedParams".takeIf { rules.override(it) != null }
        } ?: sdkAncestors.firstNotNullOfOrNull { up ->
            source.declaredMethods(up).firstNotNullOfOrNull { m ->
                if (m.name == name && !m.isStatic && matchesGenericOverride(params, m.params)) {
                    "$up#$name${m.params}".takeIf { rules.override(it) != null }
                } else null
            }
        } ?: "$sdkOwner#$name$matchedParams"

        // Ensure null/casted-null returns from ItemStack-returning overrides return ItemStack.EMPTY, and wrap nullable returns with nonNull
        val retDesc = runCatching { desc(resolved.returnType) }.getOrNull()
        if (retDesc == "Lnet/minecraft/item/ItemStack;") {
            method.body.ifPresent { body ->
                body.findAll(ReturnStmt::class.java).forEach { ret ->
                    if (ret.findAncestor(MethodDeclaration::class.java).orElse(null) !== method ||
                        ret.findAncestor(LambdaExpr::class.java).isPresent) {
                        return@forEach
                    }
                    val e = ret.expression.orElse(null) ?: return@forEach
                    if (e is NullLiteralExpr || (e is CastExpr && e.expression is NullLiteralExpr)) {
                        unit.exprPlans += Plan(ret, depth(ret)) {
                            ret.setExpression(StaticJavaParser.parseExpression("net.minecraft.item.ItemStack.EMPTY"))
                        }
                        edits += Edit(unit.file, line(ret), "forge189-1122-empty-return", ret.toString(), "ItemStack.EMPTY")
                    } else if (e !is ObjectCreationExpr &&
                        e.toString() !in setOf("net.minecraft.item.ItemStack.EMPTY", "ItemStack.EMPTY") &&
                        !(e is MethodCallExpr && (e.scope.orElse(null) is SuperExpr ||
                            (e.nameAsString == "nonNull" && e.scope.orElse(null)?.toString()?.endsWith("LegacyItemStacks") == true)))) {
                        markCompatUsed("LegacyItemStacks")
                        unit.exprPlans += Plan(ret, depth(ret)) {
                            val liveExpr = ret.expression.orElse(null) ?: return@Plan
                            val liveText = liveExpr.toString()
                            if (liveText != "net.minecraft.item.ItemStack.EMPTY" && liveText != "ItemStack.EMPTY" &&
                                !(liveExpr is MethodCallExpr && liveExpr.nameAsString == "nonNull" &&
                                    liveExpr.scope.orElse(null)?.toString()?.endsWith("LegacyItemStacks") == true)) {
                                ret.setExpression(MethodCallExpr(
                                    StaticJavaParser.parseExpression("$compat.LegacyItemStacks"),
                                    "nonNull",
                                    NodeList(liveExpr.clone())
                                ))
                            }
                        }
                        edits += Edit(unit.file, line(ret), "forge189-1122-nonnull-return", e.toString(), "LegacyItemStacks.nonNull(...)")
                    }
                }
            }
        }

        val rule = rules.override(key)
        if (rule != null) {
            if (rule.body.isBlank()) {
                unit.declPlans += {
                    method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                }
                edits += Edit(unit.file, line(method), "forge189-1122-strip-override", name, "retained method")
                return
            }
            applyOverrideRule(unit, method, rule, modType, existingMethods, addMember)
            return
        }

        val mappedOwner = rawMappedType(sdkOwner)
        if (isCompat(mappedOwner)) return
        target.visibleMethod(mappedOwner, name, mapDesc(params))?.let { targetMethod ->
            if (targetMethod.isPublic && !method.isPublic) {
                unit.declPlans += {
                    method.modifiers.removeIf { it.keyword == Modifier.Keyword.PRIVATE || it.keyword == Modifier.Keyword.PROTECTED }
                    method.addModifier(Modifier.Keyword.PUBLIC)
                }
                edits += Edit(unit.file, line(method), "forge189-1122-widen-visibility", method.nameAsString, "public")
            } else if (targetMethod.isProtected && method.isPrivate) {
                unit.declPlans += {
                    method.modifiers.removeIf { it.keyword == Modifier.Keyword.PRIVATE }
                    method.addModifier(Modifier.Keyword.PROTECTED)
                }
                edits += Edit(unit.file, line(method), "forge189-1122-widen-visibility", method.nameAsString, "protected")
            }
            return
        }

        val renamed = renames.method(key)
        val targetRenamedMethod = renamed?.let { target.visibleMethod(mappedOwner, it, mapDesc(params)) }
        if (renamed != null && targetRenamedMethod != null) {
            val targetSrg = renames.hiddenMethod("${targetRenamedMethod.owner}#${targetRenamedMethod.name}${targetRenamedMethod.desc}")
            if (name.startsWith("func_") || targetSrg == name) {
                modType?.added?.add("$renamed${targetRenamedMethod.params}")
                unit.declPlans += {
                    method.setName(renamed)
                    if (targetRenamedMethod.isPublic && !method.isPublic) {
                        method.modifiers.removeIf { it.keyword == Modifier.Keyword.PRIVATE || it.keyword == Modifier.Keyword.PROTECTED }
                        method.addModifier(Modifier.Keyword.PUBLIC)
                    } else if (targetRenamedMethod.isProtected && method.isPrivate) {
                        method.modifiers.removeIf { it.keyword == Modifier.Keyword.PRIVATE }
                        method.addModifier(Modifier.Keyword.PROTECTED)
                    }
                }
                edits += Edit(unit.file, line(method), "forge189-1122-srg-override-rename", name, renamed)
                return
            }
            val targetParams = Forge189DerivedRules.split(targetRenamedMethod.params)
            modType?.added?.add("$renamed${targetRenamedMethod.params}")
            val vis = when {
                targetRenamedMethod.isPublic -> "public"
                targetRenamedMethod.isProtected -> "protected"
                else -> "public"
            }
            val retJava = Forge189DerivedRules.javaType(targetRenamedMethod.desc.substringAfter(')'))
            val argNames = targetParams.indices.map { "a$it" }
            val paramDecls = targetParams.indices.joinToString(", ") { "${Forge189DerivedRules.javaType(targetParams[it])} ${argNames[it]}" }
            val bodyLine = if (retJava == "void") "$name(${argNames.joinToString(", ")});" else "return $name(${argNames.joinToString(", ")});"
            val bridgeSrc = "@Override\n$vis $retJava $renamed($paramDecls) {\n    $bodyLine\n}"
            val parsedBridge = StaticJavaParser.parseBodyDeclaration(bridgeSrc) as MethodDeclaration
            val parsedParamTypes = parsedBridge.parameters.map { it.typeAsString.substringAfterLast('.') }
            unit.declPlans += {
                method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                val alreadyPresent = existingMethods().any { existing ->
                    existing.nameAsString == renamed &&
                        existing.parameters.map { it.typeAsString.substringAfterLast('.') } == parsedParamTypes
                }
                if (!alreadyPresent) addMember(parsedBridge)
            }
            edits += Edit(unit.file, line(method), "forge189-1122-srg-override-bridge", name, renamed)
            return
        }

        val srcRet = source.findMethod(sdkOwner, name, params)?.desc?.substringAfter(')') ?: return
        val sideOnly = method.annotations.filter { it.nameAsString.endsWith("SideOnly") }.map { it.toString() }
        val bridge = derived.override(sdkOwner, mappedOwner, name, params, srcRet, renamed, sideOnly)
        if (bridge != null) {
            applyOverrideRule(unit, method, bridge, modType, existingMethods, addMember)
            return
        }
        if (method.annotations.any { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" } &&
            target.visibleMethod(mappedOwner, name, mapDesc(params)) == null &&
            (modType == null || modType.modAncestors.none { anc -> modTypes[anc]?.let { (name + params) in it.declared } == true }) &&
            target.ancestors(mappedOwner).any { up ->
                target.declaredMethods(up).any { it.name == name && it.params == mapDesc(params) && !it.isVisible }
            }
        ) {
            unit.declPlans += {
                method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
            }
            edits += Edit(unit.file, line(method), "forge189-1122-strip-private-override", name, "private in target")
        }
    }

    private fun resolveOwnerTypeArgs(method: MethodDeclaration, ownerBinary: String): List<String> {
        val parentNode = method.parentNode.orElse(null)
        var ownerDecl: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? = null
        val resolvedRef = when (parentNode) {
            is ClassOrInterfaceDeclaration -> {
                val decl = runCatching { parentNode.resolve() }.getOrNull() ?: return emptyList()
                ownerDecl = decl
                decl.getAllAncestors().firstOrNull { anc ->
                    anc.typeDeclaration.map { binaryName(it) == ownerBinary }.orElse(false)
                }
            }
            is ObjectCreationExpr -> {
                val rt = runCatching { parentNode.type.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
                    ?: return emptyList()
                ownerDecl = rt.typeDeclaration.orElse(null)
                if (rt.typeDeclaration.map { binaryName(it) == ownerBinary }.orElse(false)) rt
                else rt.getAllAncestors().firstOrNull { anc ->
                    anc.typeDeclaration.map { binaryName(it) == ownerBinary }.orElse(false)
                }
            }
            else -> null
        } ?: return emptyList()
        if (resolvedRef.isRawType) return emptyList()
        return resolvedRef.typeParametersValues().map { rt ->
            when {
                rt.isTypeVariable -> {
                    val tp = rt.asTypeVariable().asTypeParameter()
                    val containerBinary = (tp.container as? com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration)?.let { binaryName(it) }
                    if (containerBinary == ownerBinary || (ownerDecl != null && tp.container != ownerDecl && containerBinary == null)) {
                        "java.lang.Object"
                    } else {
                        tp.name
                    }
                }
                rt.isReferenceType -> {
                    val ref = rt.asReferenceType()
                    val td = ref.typeDeclaration.orElse(null)
                    if (td != null && ref.typeParametersValues().isEmpty()) {
                        mapType(binaryName(td)).replace('$', '.')
                    } else {
                        rt.describe()
                    }
                }
                else -> "java.lang.Object"
            }
        }
    }

    private fun applyOverrideRule(
        unit: Unit,
        method: MethodDeclaration,
        rule: Forge189ApiRules.Entry,
        modType: ModType?,
        existingMethods: () -> List<MethodDeclaration>,
        addMember: (com.github.javaparser.ast.body.BodyDeclaration<*>) -> kotlin.Unit
    ) {
        val renameOrig = rule.flag("rename")
        val selfName = if (renameOrig) "${method.nameAsString}__modporter189" else method.nameAsString
        var text = expand(rule.body.trim()).replace("\$self", selfName)
        method.parameters.forEachIndexed { idx, param ->
            text = text.replace("\$T$idx", param.typeAsString)
        }
        if ("\$I" in text) {
            val ownerTypeArgs = resolveOwnerTypeArgs(method, rule.key.substringBefore('#'))
            text = Regex("""[$]I(\d+)""").replace(text) { m ->
                val idx = m.groupValues[1].toIntOrNull() ?: -1
                ownerTypeArgs.getOrNull(idx) ?: "java.lang.Object"
            }
        }
        val parsed = runCatching {
            StaticJavaParser.parseBodyDeclaration(text) as? MethodDeclaration
        }.getOrNull() ?: return
        val parsedSideOnly = parsed.annotations.filter { it.nameAsString.endsWith("SideOnly") }
        if (parsedSideOnly.isEmpty()) {
            method.annotations.filter { it.nameAsString.endsWith("SideOnly") }.forEach { ann ->
                parsed.addAnnotation(ann.clone())
            }
        }
        val parsedParamSig = "(" + parsed.parameters.joinToString("") { p -> Forge189ApiRules.descriptor(p.typeAsString.substringBefore('<')) } + ")"
        val bridgeSig = parsed.nameAsString + parsedParamSig
        val bridgeKey = "${rule.key}=>$bridgeSig"
        val modSuperAlreadyAdds = !renameOrig && modType != null && modType.modAncestors.any { anc ->
            val m = modTypes[anc]
            m != null && bridgeKey in m.addedFromRule
        }
        modType?.added?.add(bridgeSig)
        modType?.addedFromRule?.add(bridgeKey)
        (method.parentNode.orElse(null) as? ObjectCreationExpr)?.takeIf { it.anonymousClassBody.isPresent }?.let { oce ->
            anonAdded.getOrPut(oce) { HashSet() } += bridgeSig
        }
            val parsedParamTypes = parsed.parameters.map { it.typeAsString.substringAfterLast('.') }
            val inInterface = (method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration)?.isInterface == true
            if (inInterface && parsed.body.isPresent) {
                parsed.modifiers.removeIf { it.keyword == Modifier.Keyword.ABSTRACT }
                parsed.addModifier(Modifier.Keyword.DEFAULT)
            }
            unit.declPlans += {
            method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
            if (parsedSideOnly.isNotEmpty() && method.annotations.none { it.nameAsString.endsWith("SideOnly") }) {
                parsedSideOnly.forEach { ann -> method.addAnnotation(ann.clone()) }
            }
            if (renameOrig) {
                method.setName(selfName)
            }
            val alreadyPresent = existingMethods().any { existing ->
                existing.nameAsString == parsed.nameAsString &&
                    existing.parameters.map { it.typeAsString.substringAfterLast('.') } == parsedParamTypes
            }
            if (!alreadyPresent && !modSuperAlreadyAdds) {
                addMember(parsed)
            }
        }
        edits += Edit(unit.file, line(method), "forge189-1122-override-bridge", method.nameAsString, parsed.nameAsString)
    }

    private fun matchesGenericOverride(subParams: String, sdkParams: String): Boolean {
        val sub = Forge189DerivedRules.split(subParams)
        val sdk = Forge189DerivedRules.split(sdkParams)
        if (sub.size != sdk.size) return false
        return sub.indices.all { i ->
            val a = sub[i]
            val b = sdk[i]
            if (a == b) true
            else if (a.startsWith("L") && a.endsWith(";") && b.startsWith("L") && b.endsWith(";")) {
                val subName = a.substring(1, a.length - 1).replace('/', '.')
                val sdkName = b.substring(1, b.length - 1).replace('/', '.')
                modTypes[subName]?.sdkAncestors?.contains(sdkName) == true || source.isSubtype(subName, sdkName)
            } else false
        }
    }

    /** Zero-reflection rewrite of IModGuiFactory.mainConfigGuiClass() -> hasConfigGui() + createConfigGui(GuiScreen). */
    private fun planGuiFactories() {
        for (modType in modTypes.values) {
            if (GUI_FACTORY !in modType.sdkAncestors) continue
            val cls = modType.decl as? ClassOrInterfaceDeclaration ?: continue
            val mainMethod = cls.methods.firstOrNull { it.nameAsString == "mainConfigGuiClass" && it.parameters.isEmpty() }
            val guiClass = mainMethod?.findAll(ClassExpr::class.java)?.firstOrNull()?.type?.toString()
            modType.unit.declPlans += {
                mainMethod?.annotations?.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                cls.methods.filter { it.nameAsString == "getHandlerFor" }.forEach { it.remove() }
                modType.unit.cu.imports.removeIf { it.nameAsString.endsWith("IModGuiFactory.RuntimeOptionGuiHandler") }
                if (cls.methods.none { it.nameAsString == "hasConfigGui" && it.parameters.isEmpty() }) {
                    val hasGui = StaticJavaParser.parseMethodDeclaration(
                        "@Override public boolean hasConfigGui() { return ${guiClass != null}; }"
                    )
                    cls.addMember(hasGui)
                }
                if (cls.methods.none { it.nameAsString == "createConfigGui" && it.parameters.size == 1 }) {
                    val body = if (guiClass != null) "return new $guiClass(parentScreen);" else "return null;"
                    val createGui = StaticJavaParser.parseMethodDeclaration(
                        "@Override public net.minecraft.client.gui.GuiScreen createConfigGui(net.minecraft.client.gui.GuiScreen parentScreen) { $body }"
                    )
                    cls.addMember(createGui)
                }
            }
            edits += Edit(modType.unit.file, line(cls), "forge189-1122-gui-factory", "mainConfigGuiClass", "hasConfigGui/createConfigGui")
        }
    }

    private fun widenAtOverriddenMethods() {
        val allAtLines = LinkedHashSet<String>(atEntries)
        val pendingCompat = ArrayDeque(compatUsed.toList())
        val seenCompat = HashSet<String>()
        while (pendingCompat.isNotEmpty()) {
            val name = pendingCompat.removeFirst()
            if (!seenCompat.add(name)) continue
            val text = compatSources(name) ?: continue
            Regex("""\b[A-Z]\w*\b""").findAll(text).map { it.value }.filter { it in compatIndex && it != name }.forEach { pendingCompat += it }
            AT_DIRECTIVE.findAll(text).forEach { m -> allAtLines += m.groupValues[1].trim() }
        }
        val methodAtPattern = Regex("""^public(?:-f)?\s+(\S+)\s+\S+(\([^)]*\))\S*\s+#\s+(\S+)""")
        data class AtMethod(val owner: String, val name: String, val simpleParams: List<String>)
        val atMethods = allAtLines.mapNotNull { line ->
            val m = methodAtPattern.find(line.trim()) ?: return@mapNotNull null
            val owner = m.groupValues[1]
            val params = m.groupValues[2]
            val name = m.groupValues[3]
            val simple = Forge189DerivedRules.split(params).map {
                Forge189DerivedRules.javaType(it).substringAfterLast('.').substringBefore('<')
            }
            AtMethod(owner, name, simple)
        }
        if (atMethods.isEmpty()) return

        for (modType in modTypes.values) {
            val cls = modType.decl as? ClassOrInterfaceDeclaration ?: continue
            if (cls.isInterface) continue
            val mappedTargets = modType.sdkAncestors.map { rawMappedType(it) }
                .filter { target.has(it) }
                .flatMapTo(LinkedHashSet()) { target.ancestors(it) }
            val matching = atMethods.filter { it.owner in mappedTargets }
            if (matching.isEmpty()) continue
            modType.unit.declPlans += {
                for (m in cls.methods) {
                    if (m.isPublic || m.isPrivate || m.isStatic) continue
                    val pTypes = m.parameters.map { it.typeAsString.substringAfterLast('.').substringBefore('<') }
                    if (matching.any { it.name == m.nameAsString && it.simpleParams == pTypes }) {
                        m.modifiers.removeIf { it.keyword == Modifier.Keyword.PROTECTED }
                        m.addModifier(Modifier.Keyword.PUBLIC)
                        edits += Edit(modType.unit.file, line(m), "forge189-1122-at-widen-override", m.nameAsString, "public")
                    }
                }
            }
        }
    }

    // ---- template instantiation & application ---------------------------------------------------------------

    private fun planTemplate(
        unit: Unit,
        node: Expression,
        rule: Forge189ApiRules.Entry,
        scope: Expression?,
        args: List<Expression>,
        value: Expression?,
        owner: String,
        static: Boolean,
        unwrapFirstStringCast: Boolean = false
    ) {
        val before = node.toString().take(200)
        val body = if (rule.nonnull != null && scope != null) rule.nonnull else rule.body
        unit.exprPlans += Plan(node, depth(node)) {
            val currentScope = when (node) {
                is MethodCallExpr -> node.scope.orElse(null)
                is FieldAccessExpr -> node.scope
                is AssignExpr -> (node.target as? FieldAccessExpr)?.scope
                else -> scope
            }
            val rawArgs = when (node) {
                is MethodCallExpr -> node.arguments.toList()
                is ObjectCreationExpr -> node.arguments.toList()
                else -> args
            }
            val currentArgs = if (unwrapFirstStringCast && rawArgs.size == 3 && rawArgs[0] is CastExpr &&
                (rawArgs[0] as CastExpr).type.asString().substringAfterLast('.') == "String" &&
                (rawArgs[0] as CastExpr).expression !is NullLiteralExpr
            ) {
                listOf((rawArgs[0] as CastExpr).expression) + rawArgs.drop(1)
            } else rawArgs
            val currentValue = (node as? AssignExpr)?.value ?: value
            try {
                val replacement = instantiate(unit, node, body, currentScope, currentArgs, currentValue, owner, static)
                if (rule.flag("forward-tail")) {
                    when {
                        replacement is MethodCallExpr && node is MethodCallExpr ->
                            for (extra in currentArgs.drop(1)) replacement.addArgument(extra.clone())
                        replacement is ObjectCreationExpr && node is ObjectCreationExpr ->
                            for (extra in currentArgs.drop(1)) replacement.addArgument(extra.clone())
                        else -> require(false) { "Expected varargs call or constructor" }
                    }
                } else if (rule.flag("forward-tail-last")) {
                    val tailCall = when (replacement) {
                        is MethodCallExpr -> replacement.arguments.lastOrNull() as? MethodCallExpr
                        is ObjectCreationExpr -> replacement.arguments.lastOrNull() as? MethodCallExpr
                        else -> null
                    }
                    require(tailCall != null) { "Expected trailing helper call for forward-tail-last" }
                    for (extra in currentArgs.drop(1)) tailCall.addArgument(extra.clone())
                }
                val parent = node.parentNode.orElse(null)
                val inStmtPos = parent is ExpressionStmt ||
                    (parent is ForStmt && (parent.initialization.any { it === node } || parent.update.any { it === node }))
                val finalReplacement = if (inStmtPos && !isStatementExpression(replacement)) {
                    val unwrapped = unwrapStatementExpression(replacement)
                    if (isStatementExpression(unwrapped)) {
                        unwrapped.clone()
                    } else {
                        MethodCallExpr(
                            StaticJavaParser.parseExpression("java.util.Objects"),
                            "equals",
                            NodeList(replacement.clone(), NullLiteralExpr())
                        )
                    }
                } else replacement
                node.replace(finalReplacement)
                edits += Edit(unit.file, line(node), "forge189-1122-${rule.kind}", before, finalReplacement.toString().take(200))
            } catch (e: IllegalArgumentException) {
                errors += "${where(unit, node)}: ${e.message}"
            }
        }
    }

    private fun isStatementExpression(expr: Expression): Boolean = when (expr) {
        is MethodCallExpr, is ObjectCreationExpr, is AssignExpr -> true
        is UnaryExpr -> expr.operator in setOf(
            UnaryExpr.Operator.PREFIX_INCREMENT,
            UnaryExpr.Operator.PREFIX_DECREMENT,
            UnaryExpr.Operator.POSTFIX_INCREMENT,
            UnaryExpr.Operator.POSTFIX_DECREMENT
        )
        else -> false
    }

    private fun isSideEffectFreeExpr(expr: Expression): Boolean =
        expr.findAll(Expression::class.java).none { isStatementExpression(it) }

    private fun unwrapStatementExpression(expr: Expression): Expression {
        var cur = expr
        while (true) {
            cur = when {
                cur is EnclosedExpr -> cur.inner
                cur is CastExpr -> cur.expression
                cur is UnaryExpr && cur.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT -> cur.expression
                cur is BinaryExpr && cur.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) -> {
                    val leftUnwrapped = unwrapStatementExpression(cur.left)
                    val rightUnwrapped = unwrapStatementExpression(cur.right)
                    when {
                        isStatementExpression(leftUnwrapped) && isSideEffectFreeExpr(cur.right) -> leftUnwrapped
                        isStatementExpression(rightUnwrapped) && isSideEffectFreeExpr(cur.left) -> rightUnwrapped
                        else -> return cur
                    }
                }
                else -> return cur
            }
        }
    }

    private fun instantiate(
        unit: Unit,
        site: Node,
        body: String,
        scope: Expression?,
        args: List<Expression>,
        value: Expression?,
        owner: String,
        static: Boolean
    ): Expression {
        val text = expand(body.trim())
        val holder = StaticJavaParser.parseExpression<Expression>("java.util.Objects.requireNonNull($text)") as MethodCallExpr
        substitutePlaceholders(holder, scope, args, value, owner, static)
        return holder.arguments[0].also { it.remove() }
    }

    private fun substitutePlaceholders(
        root: Node,
        scope: Expression?,
        args: List<Expression>,
        value: Expression?,
        owner: String,
        static: Boolean
    ) {
        val placeholders = root.findAll(NameExpr::class.java).filter { it.nameAsString.startsWith("$") }
        for (placeholder in placeholders) {
            val name = placeholder.nameAsString
            val actual: Expression? = when {
                name == "\$r" -> scope
                name == "\$v" -> value
                name.drop(1).all { it.isDigit() } -> args.getOrNull(name.drop(1).toInt())
                    ?: throw IllegalArgumentException("template argument $name is missing in $root")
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
                placeholder.replace(ThisExpr())
                continue
            }
            requireNotNull(actual) { "template placeholder $name has no value in $root" }
            val copy = actual.clone()
            val parent = placeholder.parentNode.orElse(null)
            if (actual is SuperExpr) {
                val isScope = (parent is MethodCallExpr && parent.scope.orElse(null) === placeholder) ||
                    (parent is FieldAccessExpr && parent.scope === placeholder) ||
                    (parent is MethodReferenceExpr && parent.scope === placeholder)
                if (!isScope) {
                    placeholder.replace(ThisExpr())
                    continue
                }
            }
            val isArg = parent is MethodCallExpr && parent.arguments.any { it === placeholder } ||
                parent is ObjectCreationExpr && parent.arguments.any { it === placeholder } ||
                parent is ExplicitConstructorInvocationStmt && parent.arguments.any { it === placeholder }
            val needsParens = !isArg && copy !is NameExpr && copy !is FieldAccessExpr && copy !is MethodCallExpr &&
                copy !is ThisExpr && copy !is SuperExpr && copy !is EnclosedExpr
            placeholder.replace(if (needsParens) EnclosedExpr(copy) else copy)
        }
    }

    private fun apply(unit: Unit, before: String): String {
        val hasWildcardTypePlan = unit.forceFormattedPrint || unit.typePlans.any { (type, _) -> type.findAncestor(WildcardType::class.java).isPresent }
        val formattedBefore = if (!hasWildcardTypePlan && unit.cu.containsData(LexicalPreservingPrinter.NODE_TEXT_DATA)) null else unit.cu.toString()
        for ((type, mapped) in unit.typePlans.sortedByDescending { depth(it.first) }) {
            val originalName = type.nameWithScope
            val written = if ('<' in mapped) {
                canonical(mapped)
            } else {
                val top = canonical(mapped.substringBefore('$'))
                if (top in unit.simpleUsable) canonical(mapped).removePrefix(top.substringBeforeLast('.') + ".")
                else canonical(mapped)
            }
            val replacement = StaticJavaParser.parseClassOrInterfaceType(written)
            if (replacement.typeArguments.isEmpty) {
                type.typeArguments.ifPresent { replacement.setTypeArguments(it) }
            }
            val token = type.name.tokenRange.orElse(null)?.begin
            if ('<' !in written && type.scope.isEmpty && replacement.scope.isEmpty && token != null) {
                token.setText(replacement.nameAsString)
                type.name.setIdentifier(replacement.nameAsString)
            } else {
                try {
                    type.replace(replacement)
                } catch (_: UnsupportedOperationException) {
                    type.setScope(replacement.scope.orElse(null))
                    type.setName(replacement.name)
                    if (replacement.typeArguments.isPresent) {
                        type.setTypeArguments(replacement.typeArguments.get())
                    }
                }
            }
            edits += Edit(unit.file, line(type), "forge189-1122-type", originalName, canonical(mapped))
        }
        for (plan in unit.exprPlans.sortedByDescending { it.depth }) {
            if (plan.node.findAncestor(CompilationUnit::class.java).isPresent) {
                plan.run()
            }
        }
        unit.declPlans.forEach { it() }
        for (cls in unit.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val seenImpls = HashSet<String>()
            cls.implementedTypes.toList().forEach { impl ->
                val norm = impl.nameWithScope.substringBefore('<')
                if (!seenImpls.add(norm)) impl.remove()
            }
        }
        rewriteImports(unit)
        val lexical = if (hasWildcardTypePlan) unit.cu.toString() else print(unit.cu)
        if (formattedBefore == lexical) return before
        if (syntaxParser.parse(lexical).isSuccessful) return lexical
        val formatted = unit.cu.toString()
        val parsed = syntaxParser.parse(formatted)
        if (!parsed.isSuccessful) {
            errors += "${rel(unit.file)}: migrated Java does not parse: ${parsed.problems.firstOrNull()?.message}"
        }
        return formatted
    }

    private fun print(cu: CompilationUnit) = try {
        if (cu.containsData(LexicalPreservingPrinter.NODE_TEXT_DATA)) LexicalPreservingPrinter.print(cu) else cu.toString()
    } catch (_: Exception) {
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
                    if (canonical(mapped) !in unit.simpleUsable) continue
                    if (additions.any { it.nameAsString == canonical(mapped) }) continue
                    additions += ImportDeclaration(canonical(mapped), false, false)
                    explicit += simple
                }
                if (!packageSurvives) import.remove()
                continue
            }
            if (binary == null) continue
            val mapped = mapType(binary)
            if (mapped == binary) continue
            if ('<' in mapped) {
                import.remove()
                edits += Edit(unit.file, line(import), "forge189-1122-import", name, canonical(mapped))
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
            edits += Edit(unit.file, line(import), "forge189-1122-import", name, newName)
        }
        additions.forEach { cu.addImport(it) }
    }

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
            if ("$compat.$name" in modTypes) continue
            val text = compatSources(name)
            if (text == null) {
                errors += "compatibility class $name has no template"
                continue
            }
            Regex("""\b[A-Z]\w*\b""").findAll(text).map { it.value }.filter { it in compatIndex && it != name }.forEach { pending += it }
            AT_DIRECTIVE.findAll(text).forEach { m -> atEntries += m.groupValues[1].trim() }
            var cleaned = text.lineSequence().filterNot { it.startsWith("// AT:") }.joinToString("\n")
            if (name == "LegacyGameRegistry") {
                cleaned = cleaned.replace("/* \$ITEM_BLOCK_DISPATCH */", buildItemBlockDispatch())
            }
            out[root.resolve(compat.replace('.', '/')).resolve("$name.java")] = compatPlaceholder.replace(cleaned) { compat }
        }
        return out
    }

    private fun buildItemBlockDispatch(): String {
        val candidates = modTypes.values.mapNotNull { modType ->
            val cls = modType.decl as? ClassOrInterfaceDeclaration ?: return@mapNotNull null
            if (cls.isInterface || cls.isAbstract || !cls.isPublic) return@mapNotNull null
            if ("net.minecraft.item.ItemBlock" !in modType.sdkAncestors) return@mapNotNull null
            var cur: Node? = cls
            var first = true
            while (cur != null) {
                val td = cur as? TypeDeclaration<*>
                if (td != null) {
                    if (!td.isPublic) return@mapNotNull null
                    if (first && td.isNestedType && !td.isStatic) return@mapNotNull null
                    first = false
                }
                cur = cur.parentNode.orElse(null)
            }
            val hasBlockCtor = cls.constructors.any { ctor ->
                if (!ctor.isPublic || ctor.parameters.size != 1) return@any false
                val p = ctor.parameters[0]
                val resolved = runCatching { p.type.resolve() }.getOrNull()
                if (resolved != null && resolved.isReferenceType) {
                    val bin = runCatching { binaryName(resolved.asReferenceType().typeDeclaration.get()) }.getOrNull()
                    bin == "net.minecraft.block.Block"
                } else {
                    p.typeAsString == "Block" || p.typeAsString == "net.minecraft.block.Block"
                }
            }
            if (!hasBlockCtor) null else modType.name.replace('$', '.')
        }.distinct().sorted()
        if (candidates.isEmpty()) return ""
        return candidates.joinToString("\n        ") { fqn ->
            "if (itemClass == $fqn.class) { return new $fqn(block); }"
        }
    }

    private fun unresolvedError(unit: Unit, node: Node, e: Throwable) {
        if (System.getProperty("modporter.forge189.traceUnresolved") == "true") {
            System.err.println("modporter_189_unresolved ${where(unit, node)}: $node (${e.javaClass.simpleName}: ${e.message})")
        }
    }
}

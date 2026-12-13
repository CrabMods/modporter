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
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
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
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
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

    private class Unit(val file: Path, val cu: CompilationUnit) {
        val typePlans = mutableListOf<Pair<ClassOrInterfaceType, String>>()
        val exprPlans = mutableListOf<Plan>()
        val declPlans = mutableListOf<() -> kotlin.Unit>()
        val simpleRenames = HashMap<String, String>()
        val simpleUsable = HashSet<String>()
        var tokens: Set<String> = emptySet()
    }

    private class Plan(val node: Node, val depth: Int, val run: () -> kotlin.Unit)

    private class ModType(val name: String, val decl: TypeDeclaration<*>, val unit: Unit) {
        val sdkAncestors = LinkedHashSet<String>()
        val modAncestors = LinkedHashSet<String>()
        val declared = HashSet<String>()
        val added = HashSet<String>()
    }

    private companion object {
        const val PUBLIC = 0x0001
        const val PROTECTED = 0x0004
        const val VARARGS = 0x0080
        const val ITEM_STACK = "net.minecraft.item.ItemStack"
        const val INVENTORY_PLAYER = "net.minecraft.entity.player.InventoryPlayer"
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
            if (!rightShift) LexicalPreservingPrinter.setup(cu)
            units += Unit(file, cu)
        }

        compat = compatPackage()
        units.forEach { collectTypes(it) }
        resolveAncestry()
        units.forEach { analyze(it) }
        planGuiFactories()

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
        val packages = target.packages().filter { pkg ->
            pkg.endsWith(".modporter1122") && target.has("$pkg.LegacyItemStacks")
        }
        if (packages.size == 1) return packages.single()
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

    private fun mapDesc(descriptor: String): String =
        Regex("L([^;]+);").replace(descriptor) { "L" + mapType(it.groupValues[1].replace('/', '.')).replace('.', '/') + ";" }

    private fun isCompat(name: String) = name.startsWith("$compat.")

    private fun expand(template: String): String = template.replace("\$C", compat).also { expanded ->
        if (expanded.startsWith("$compat.")) {
            compatUsed += expanded.removePrefix("$compat.").substringBefore('.').substringBefore('$')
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
        cu.findAll(BinaryExpr::class.java).forEach {
            planItemStackNullComparison(unit, it)
            planInventoryTotalSize(unit, it)
        }
        cu.findAll(MethodCallExpr::class.java).forEach { planCall(unit, it) }
        cu.findAll(ObjectCreationExpr::class.java).forEach { planNew(unit, it) }
        cu.findAll(MethodDeclaration::class.java).forEach { planOverride(unit, it) }
    }

    private fun planType(unit: Unit, type: ClassOrInterfaceType) {
        val parent = type.parentNode.orElse(null)
        if (parent is ClassOrInterfaceType && parent.scope.orElse(null) === type) return
        val resolved = runCatching { type.resolve() }.getOrNull() ?: return
        if (!resolved.isReferenceType) return
        val name = binaryName(resolved.asReferenceType().typeDeclaration.orElse(null) ?: return)
        if (!source.has(name)) return
        val mapped = mapType(name)
        if (mapped == name) return
        val first = generateSequence(type) { it.scope.orElse(null) }.last().nameAsString
        val imported = unit.cu.imports.any { !it.isStatic && !it.isAsterisk && it.name.identifier == first }
        if (imported && first !in unit.simpleRenames &&
            name.substringAfterLast('$').substringAfterLast('.') == mapped.substringAfterLast('$').substringAfterLast('.')) {
            return
        }
        unit.typePlans += type to mapped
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

    private fun planTypeScope(unit: Unit, expr: NameExpr) {
        val canonicalName = unit.simpleRenames[expr.nameAsString] ?: return
        val parent = expr.parentNode.orElse(null)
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
        if (!text.matches(Regex("[a-z_][\\w]*(\\.[\\w]+)+"))) return
        val binary = binaryOf(text) ?: return
        val parent = expr.parentNode.orElse(null)
        if (parent is FieldAccessExpr && parent.scope === expr && binaryOf(parent.toString()) != null) return
        val scope = parent is FieldAccessExpr && parent.scope === expr ||
            parent is MethodCallExpr && parent.scope.orElse(null) === expr ||
            parent is MethodReferenceExpr && parent.scope === expr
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
        if (fieldName !in INVENTORY_LIST_FIELDS) return null
        val resolved = runCatching {
            when (expr) {
                is FieldAccessExpr -> expr.resolve()
                is NameExpr -> expr.resolve()
                else -> return null
            }
        }.getOrNull() ?: return null
        if (!resolved.isField) return null
        val owner = runCatching { binaryName(resolved.asField().declaringType().asReferenceType()) }.getOrNull() ?: return null
        if (owner != INVENTORY_PLAYER && !source.isSubtype(owner, INVENTORY_PLAYER) &&
            !(modTypes[owner]?.sdkAncestors?.contains(INVENTORY_PLAYER) == true)) return null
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
        val (fieldName, scope) = isInventoryArrayField(expr.target) ?: return
        markCompatUsed("LegacyInventory")
        markCompatUsed("LegacyItemStacks")
        val helper = if (fieldName == "mainInventory") "Main" else "Armor"
        val value = expr.value
        if (value is ArrayCreationExpr && value.levels.size == 1 && value.levels[0].dimension.isPresent) {
            val sizeExpr = value.levels[0].dimension.get()
            unit.exprPlans += Plan(expr, depth(expr)) {
                val recv = scope?.clone() ?: ThisExpr()
                expr.replace(StaticJavaParser.parseExpression<Expression>("$compat.LegacyInventory.resize$helper($recv, $sizeExpr)"))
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

    private fun isItemStackType(expr: Expression): Boolean {
        if (expr is NullLiteralExpr) return false
        if (expr is CastExpr && expr.expression is NullLiteralExpr) return false
        val t = runCatching { expr.calculateResolvedType() }.getOrNull() ?: return false
        return t.isReferenceType && runCatching { binaryName(t.asReferenceType().typeDeclaration.get()) }.getOrNull() == ITEM_STACK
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
        unit.exprPlans += Plan(expr, depth(expr)) {
            expr.replace(MethodCallExpr(targetScope?.clone(), "getSizeInventory"))
        }
        edits += Edit(unit.file, line(expr), "forge189-1122-inventory-total-size", expr.toString(), "getSizeInventory()")
    }

    private fun planItemStackNullComparison(unit: Unit, expr: BinaryExpr) {
        if (expr.operator != BinaryExpr.Operator.EQUALS && expr.operator != BinaryExpr.Operator.NOT_EQUALS) return
        val isLeft = expr.left is NullLiteralExpr
        val targetExpr = when {
            expr.right is NullLiteralExpr && isItemStackType(expr.left) -> expr.left
            isLeft && isItemStackType(expr.right) -> expr.right
            else -> return
        }
        // Only rewrite reads of ItemStack expressions (not InventoryPlayer NonNullList itself, which is List<ItemStack>)
        if (isInventoryArrayField(targetExpr) != null) return
        markCompatUsed("LegacyItemStacks")
        val eq = expr.operator == BinaryExpr.Operator.EQUALS
        unit.exprPlans += Plan(expr, depth(expr)) {
            val freshTarget = (if (isLeft) expr.right else expr.left).clone()
            val call = MethodCallExpr(StaticJavaParser.parseExpression("$compat.LegacyItemStacks"), "isEmpty", NodeList(freshTarget))
            val replacement: Expression = if (eq) call else UnaryExpr(call, UnaryExpr.Operator.LOGICAL_COMPLEMENT)
            expr.replace(replacement)
        }
        edits += Edit(unit.file, line(expr), "forge189-1122-itemstack-null", expr.toString(), if (eq) "isEmpty" else "!isEmpty")
    }

    // ---- calls ----------------------------------------------------------------------------------------------

    private fun planCall(unit: Unit, call: MethodCallExpr) {
        val method = runCatching { call.resolve() }.getOrElse { unresolvedError(unit, call, it); return }
        val owner = runCatching { binaryName(method.declaringType()) }.getOrNull() ?: return
        val params = runCatching { paramDesc(method) }.getOrNull() ?: return
        val scope = call.scope.orElse(null)

        // Zero-reflection rewrite for GameRegistry.registerBlock(block, CustomItemBlock.class, name) with ClassExpr
        if (owner == "net.minecraftforge.fml.common.registry.GameRegistry" && method.name == "registerBlock" &&
            call.arguments.size == 3 && call.arguments[1] is ClassExpr) {
            val itemCls = call.arguments[1] as ClassExpr
            val itemType = runCatching { itemCls.type.resolve().asReferenceType().typeDeclaration.get() }.getOrNull()
            val itemBinary = itemType?.let { binaryName(it) }
            val hasBlockCtor = itemType != null && (itemType.constructors.any {
                it.numberOfParams == 1 && runCatching { binaryName(it.getParam(0).type.asReferenceType().typeDeclaration.get()) }.getOrNull() == "net.minecraft.block.Block"
            })
            if (hasBlockCtor && itemBinary != null) {
                markCompatUsed("LegacyGameRegistry")
                unit.exprPlans += Plan(call, depth(call)) {
                    val b = call.arguments[0].clone()
                    val n = call.arguments[2].clone()
                    call.replace(StaticJavaParser.parseExpression<Expression>(
                        "$compat.LegacyGameRegistry.registerBlock($b, new ${canonical(itemBinary)}($b), $n)"))
                }
                edits += Edit(unit.file, line(call), "forge189-1122-register-block-ctor", call.toString(), "new $itemBinary")
                return
            }
        }

        // Enum methods like Enum.name() resolve declaringType to java.lang.Enum; also check concrete SDK receiver type.
        if (owner == "java.lang.Enum" && scope != null && !method.isStatic) {
            val recvOwner = runCatching {
                binaryName(scope.calculateResolvedType().asReferenceType().typeDeclaration.get())
            }.getOrNull()
            if (recvOwner != null && source.has(recvOwner)) {
                val recvRule = rules.call("$recvOwner#${method.name}$params", scope is SuperExpr)
                if (recvRule != null) {
                    planTemplate(unit, call, recvRule, scope, call.arguments.toList(), null, recvOwner, false)
                    return
                }
            }
        }

        val key = "$owner#${method.name}$params".let { exact ->
            if (rules.call(exact, scope is SuperExpr) != null || !source.has(owner)) exact
            else source.ancestors(owner).filter { up -> source.declaredMethods(up).any { it.name == method.name && it.params == params } }
                .map { "$it#${method.name}$params" }.firstOrNull { rules.call(it, scope is SuperExpr) != null } ?: exact
        }
        val rule = rules.call(key, scope is SuperExpr)

        if (!source.has(owner)) {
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
            val renamed = renames.method("$sdk#${method.name}$params")
            if (renamed != null && target.visibleMethod(mapType(sdk), renamed, mapDesc(params)) != null) {
                unit.exprPlans += Plan(call, depth(call)) { call.setName(renamed) }
            }
            return
        }

        if (rule != null) {
            planTemplate(unit, call, rule, scope, call.arguments.toList(), null, owner, method.isStatic)
            return
        }

        val mappedOwner = mapType(owner)
        if (isCompat(mappedOwner)) return

        target.visibleMethod(mappedOwner, method.name, mapDesc(params))?.let { return }

        val renamed = renames.method(key) ?: source.ancestors(owner).firstNotNullOfOrNull { renames.method("$it#${method.name}$params") }
        if (renamed != null && target.visibleMethod(mappedOwner, renamed, mapDesc(params)) != null) {
            unit.exprPlans += Plan(call, depth(call)) { call.setName(renamed) }
            edits += Edit(unit.file, line(call), "forge189-1122-srg-rename", method.name, renamed)
            return
        }

        // Hidden method on target -> static Access Transformer
        val targetMethodName = renamed ?: method.name
        val hiddenTarget = target.findMethod(mappedOwner, targetMethodName, mapDesc(params))
        if (hiddenTarget != null) {
            val srg = renames.hiddenMethod("${hiddenTarget.owner}#${hiddenTarget.name}${hiddenTarget.desc}")
            if (srg != null) {
                atEntries += "public ${hiddenTarget.owner} $srg${hiddenTarget.desc} # ${hiddenTarget.name}"
                if (hiddenTarget.name != method.name) {
                    unit.exprPlans += Plan(call, depth(call)) { call.setName(hiddenTarget.name) }
                }
                edits += Edit(unit.file, line(call), "forge189-1122-at-method", key, "${hiddenTarget.owner}#${hiddenTarget.name}")
                return
            }
        }

        val ret = runCatching { desc(method.returnType) }.getOrNull()
        if (ret != null) {
            derived.call(owner, mappedOwner, method.name, params, ret, method.isStatic, renamed)?.let { derivedRule ->
                planTemplate(unit, call, derivedRule, scope, call.arguments.toList(), null, owner, method.isStatic)
                return
            }
        }
    }

    // ---- fields & writes ------------------------------------------------------------------------------------

    private fun planField(unit: Unit, expr: Expression, name: String, scope: Expression?) {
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

        val key = "$owner#$name".let { exact ->
            if (rules.get(exact) != null || rules.set(exact) != null) exact
            else source.ancestors(owner).firstOrNull { up ->
                source.declaredFields(up).any { it.name == name } && (rules.get("$up#$name") != null || rules.set("$up#$name") != null)
            }?.let { "$it#$name" } ?: exact
        }
        val parent = expr.parentNode.orElse(null)
        val write = parent is AssignExpr && parent.target === expr ||
            parent is UnaryExpr && parent.operator.name.contains("CREMENT")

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
            if (write) planWrite(unit, expr, parent!!, rule, scope, owner, static, key)
            else planTemplate(unit, expr, rule, scope, emptyList(), null, owner, static)
            return
        }

        val mappedOwner = mapType(owner)
        if (isCompat(mappedOwner)) return

        target.visibleField(mappedOwner, name)?.let { found ->
            if (!found.isPublic && source.findField(owner, name)?.isPublic == true && !static && scope != null && scope !is ThisExpr && scope !is SuperExpr) {
                planHidden(unit, expr, write, owner, name, key)
                return
            }
            if (write && found.isFinal && source.findField(owner, name)?.isFinal == false) {
                planHidden(unit, expr, write, owner, name, key)
            }
            return
        }

        val renamed = renames.field(key) ?: source.ancestors(owner).firstNotNullOfOrNull { renames.field("$it#$name") }
        if (renamed != null && target.visibleField(mappedOwner, renamed) != null) {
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
        val mappedOwner = mapType(owner)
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
        val ctor = runCatching { expr.resolve() }.getOrNull() ?: return
        val owner = runCatching { binaryName(ctor.declaringType()) }.getOrNull() ?: return
        if (!source.has(owner)) return
        val params = runCatching { paramDesc(ctor) }.getOrNull() ?: return
        val key = "$owner$params"
        rules.construct(key)?.let { rule ->
            planTemplate(unit, expr, rule, null, expr.arguments.toList(), null, owner, true)
            return
        }
    }

    // ---- overrides & IModGuiFactory -------------------------------------------------------------------------

    private fun planOverride(unit: Unit, method: MethodDeclaration) {
        if (method.isStatic) return
        val enclosing = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: return
        val ownerName = runCatching { binaryName(enclosing.resolve()) }.getOrNull() ?: return
        val modType = modTypes[ownerName] ?: return
        val resolved = runCatching { method.resolve() }.getOrNull() ?: return
        val params = runCatching { paramDesc(resolved) }.getOrNull() ?: return
        val name = method.nameAsString
        if (method.isPrivate) {
            val mappedParams = mapDesc(params)
            val targetHit = modType.sdkAncestors.firstNotNullOfOrNull { up ->
                target.visibleMethod(mapType(up), name, mappedParams)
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
        val sdkOwner = modType.sdkAncestors.firstOrNull { up ->
            source.declaredMethods(up).any { it.name == name && it.params == params && !it.isStatic }
        } ?: return

        val key = "$sdkOwner#$name$params".let { exact ->
            if (rules.override(exact) != null) exact
            else modType.sdkAncestors.firstNotNullOfOrNull { up ->
                "$up#$name$params".takeIf { rules.override(it) != null }
            } ?: exact
        }

        // Ensure null/casted-null returns from ItemStack-returning overrides return ItemStack.EMPTY
        val retDesc = runCatching { desc(resolved.returnType) }.getOrNull()
        if (retDesc == "Lnet/minecraft/item/ItemStack;") {
            method.body.ifPresent { body ->
                body.findAll(ReturnStmt::class.java).forEach { ret ->
                    val e = ret.expression.orElse(null)
                    if (e is NullLiteralExpr || (e is CastExpr && e.expression is NullLiteralExpr)) {
                        unit.exprPlans += Plan(ret, depth(ret)) {
                            ret.setExpression(StaticJavaParser.parseExpression("net.minecraft.item.ItemStack.EMPTY"))
                        }
                        edits += Edit(unit.file, line(ret), "forge189-1122-empty-return", ret.toString(), "ItemStack.EMPTY")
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
            applyOverrideRule(unit, method, rule, modType)
            return
        }

        val mappedOwner = mapType(sdkOwner)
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
        if (renamed != null && target.visibleMethod(mappedOwner, renamed, mapDesc(params)) != null) {
            modType.added += "$renamed/${method.parameters.size}"
            unit.declPlans += {
                method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                val bridge = method.clone()
                bridge.setName(renamed)
                bridge.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                bridge.addMarkerAnnotation("Override")
                bridge.modifiers.removeIf { it.keyword == Modifier.Keyword.ABSTRACT || it.keyword == Modifier.Keyword.FINAL }
                val call = MethodCallExpr(null, name, NodeList(method.parameters.map { NameExpr(it.nameAsString) as Expression }))
                bridge.setBody(BlockStmt(NodeList(
                    if (method.type.isVoidType) ExpressionStmt(call) else ReturnStmt(call)
                )))
                (method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration)?.addMember(bridge)
            }
            edits += Edit(unit.file, line(method), "forge189-1122-srg-override-bridge", name, renamed)
            return
        }

        val srcRet = source.findMethod(sdkOwner, name, params)?.desc?.substringAfter(')') ?: return
        val sideOnly = method.annotations.filter { it.nameAsString.endsWith("SideOnly") }.map { it.toString() }
        derived.override(sdkOwner, mappedOwner, name, params, srcRet, renamed, sideOnly)?.let { bridge ->
            applyOverrideRule(unit, method, bridge, modType)
        }
    }

    private fun applyOverrideRule(unit: Unit, method: MethodDeclaration, rule: Forge189ApiRules.Entry, modType: ModType) {
        val text = expand(rule.body.trim()).replace("\$self", method.nameAsString)
        val parsed = runCatching {
            StaticJavaParser.parseBodyDeclaration(text) as? MethodDeclaration
        }.getOrNull() ?: return
        modType.added += "${parsed.nameAsString}/${parsed.parameters.size}"
        val parsedParamTypes = parsed.parameters.map { it.typeAsString.substringAfterLast('.') }
        unit.declPlans += {
            method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
            val cls = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
            val alreadyPresent = cls?.methods?.any { existing ->
                existing.nameAsString == parsed.nameAsString &&
                    existing.parameters.map { it.typeAsString.substringAfterLast('.') } == parsedParamTypes
            } == true
            if (cls != null && !alreadyPresent) {
                cls.addMember(parsed)
            }
        }
        edits += Edit(unit.file, line(method), "forge189-1122-override-bridge", method.nameAsString, parsed.nameAsString)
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

    // ---- template instantiation & application ---------------------------------------------------------------

    private fun planTemplate(
        unit: Unit,
        node: Expression,
        rule: Forge189ApiRules.Entry,
        scope: Expression?,
        args: List<Expression>,
        value: Expression?,
        owner: String,
        static: Boolean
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
            val currentArgs = when (node) {
                is MethodCallExpr -> node.arguments.toList()
                is ObjectCreationExpr -> node.arguments.toList()
                else -> args
            }
            val currentValue = (node as? AssignExpr)?.value ?: value
            try {
                val replacement = instantiate(unit, node, body, currentScope, currentArgs, currentValue, owner, static)
                if (rule.flag("forward-tail")) {
                    require(replacement is MethodCallExpr && node is MethodCallExpr) { "Expected varargs call" }
                    for (extra in currentArgs.drop(1)) replacement.addArgument(extra.clone())
                }
                node.replace(replacement)
                edits += Edit(unit.file, line(node), "forge189-1122-${rule.kind}", before, replacement.toString().take(200))
            } catch (e: IllegalArgumentException) {
                errors += "${where(unit, node)}: ${e.message}"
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
        val placeholders = holder.findAll(NameExpr::class.java).filter { it.nameAsString.startsWith("$") }
        for (placeholder in placeholders) {
            val name = placeholder.nameAsString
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
                placeholder.replace(ThisExpr())
                continue
            }
            requireNotNull(actual) { "template placeholder $name has no value in $text" }
            val copy = actual.clone()
            val parent = placeholder.parentNode.orElse(null)
            val isArg = parent is MethodCallExpr && parent.arguments.any { it === placeholder } ||
                parent is ObjectCreationExpr && parent.arguments.any { it === placeholder }
            val needsParens = !isArg && copy !is NameExpr && copy !is FieldAccessExpr && copy !is MethodCallExpr &&
                copy !is ThisExpr && copy !is SuperExpr && copy !is EnclosedExpr
            placeholder.replace(if (needsParens) EnclosedExpr(copy) else copy)
        }
        return holder.arguments[0].also { it.remove() }
    }

    private fun apply(unit: Unit, before: String): String {
        val formattedBefore = if (unit.cu.containsData(LexicalPreservingPrinter.NODE_TEXT_DATA)) null else unit.cu.toString()
        for ((type, mapped) in unit.typePlans.sortedByDescending { depth(it.first) }) {
            val originalName = type.nameWithScope
            val top = canonical(mapped.substringBefore('$'))
            val written = if (top in unit.simpleUsable) canonical(mapped).removePrefix(top.substringBeforeLast('.') + ".")
            else canonical(mapped)
            val replacement = StaticJavaParser.parseClassOrInterfaceType(written)
            type.typeArguments.ifPresent { replacement.setTypeArguments(it) }
            val token = type.name.tokenRange.orElse(null)?.begin
            if (type.scope.isEmpty && replacement.scope.isEmpty && token != null) {
                token.setText(replacement.nameAsString)
                type.name.setIdentifier(replacement.nameAsString)
            } else {
                try {
                    type.replace(replacement)
                } catch (_: UnsupportedOperationException) {
                    type.setScope(replacement.scope.orElse(null))
                    type.setName(replacement.name)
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
        rewriteImports(unit)
        val lexical = print(unit.cu)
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
            if (target.has("$compat.$name")) continue
            val text = compatSources(name)
            if (text == null) {
                errors += "compatibility class $name has no template"
                continue
            }
            Regex("""\b[A-Z]\w*\b""").findAll(text).map { it.value }.filter { it in compatIndex && it != name }.forEach { pending += it }
            AT_DIRECTIVE.findAll(text).forEach { m -> atEntries += m.groupValues[1].trim() }
            val cleaned = text.lineSequence().filterNot { it.startsWith("// AT:") }.joinToString("\n")
            out[root.resolve(compat.replace('.', '/')).resolve("$name.java")] = cleaned.replace("\$C", compat)
        }
        return out
    }

    private fun unresolvedError(unit: Unit, node: Node, e: Throwable) {
        if (System.getProperty("modporter.forge189.traceUnresolved") == "true") {
            System.err.println("modporter_189_unresolved ${where(unit, node)}: $node (${e.javaClass.simpleName}: ${e.message})")
        }
    }
}

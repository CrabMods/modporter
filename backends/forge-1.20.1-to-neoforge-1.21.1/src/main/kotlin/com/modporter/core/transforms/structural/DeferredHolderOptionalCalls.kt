package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.transforms.util.JavaProjectIndex
import com.modporter.core.transforms.util.JavaSourceText
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Forge 1.20.1 `RegistryObject<T>` exposed `Optional`-style helpers directly (`isPresent`,
 * `ifPresent`, `ifPresentOrElse`, `orElse`, `orElseGet`, `orElseThrow`, `map`, `flatMap`,
 * `filter`, `stream`). NeoForge 1.21.1 `DeferredHolder<R, T>` (and subclasses `DeferredItem`,
 * `DeferredBlock`) replaced `isPresent()` with `isBound()` and exposes `asOptional()` for the
 * remaining `Optional<T>` operations (verified in `target-members-1.21.1.tsv.gz`).
 *
 * Precondition: only rewrites calls whose receiver is proven in the AST to be a
 * `DeferredHolder`/`DeferredItem`/`DeferredBlock` field, parameter, or local variable (respecting
 * local shadowing). `Optional`, `LazyOptional`, and unproved receivers are never touched.
 */
internal object DeferredHolderOptionalCalls {
    const val RULE_ID = "forge-1.20.1-to-neoforge-1.21.1.structural.deferred-holder-optional-calls"

    private val HOLDER_SIMPLE_TYPES = setOf("DeferredHolder", "DeferredItem", "DeferredBlock")
    private val OPTIONAL_METHODS_ARITY: Map<String, IntRange> = mapOf(
        "ifPresent" to 1..1,
        "ifPresentOrElse" to 2..2,
        "orElse" to 1..1,
        "orElseGet" to 1..1,
        "orElseThrow" to 0..1,
        "map" to 1..1,
        "flatMap" to 1..1,
        "filter" to 1..1,
        "stream" to 0..0
    )
    private val TRIGGER_TOKENS = (OPTIONAL_METHODS_ARITY.keys + "isPresent").map { ".$it(" }

    fun migrate(pass: StructuralRefactorPass, projectDir: Path, dryRun: Boolean): List<Change> {
        val srcDir = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(srcDir)) return emptyList()
        val files = JavaSourceText.walkJavaSourceRoots(srcDir).use { paths ->
            paths.filter { it.extension == "java" }.toList()
        }
        if (files.isEmpty()) return emptyList()

        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val index = JavaProjectIndex.build(files)
        val holderFieldsByFqn = linkedMapOf<String, MutableSet<String>>()
        val holderFieldsBySimple = linkedMapOf<String, MutableSet<String>>()

        for (file in files) {
            val source = runCatching { file.readText() }.getOrNull() ?: continue
            if (HOLDER_SIMPLE_TYPES.none { source.contains(it) }) continue
            val unit = parser.parse(source).result.orElse(null) ?: continue
            val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
            for (field in unit.findAll(FieldDeclaration::class.java)) {
                if (!isHolderType(field.elementType)) continue
                val owner = field.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                val fqn = if (pkg.isBlank()) owner.nameAsString else "$pkg.${owner.nameAsString}"
                for (variable in field.variables) {
                    holderFieldsByFqn.getOrPut(fqn) { linkedSetOf() }.add(variable.nameAsString)
                    holderFieldsBySimple.getOrPut(owner.nameAsString) { linkedSetOf() }.add(variable.nameAsString)
                }
            }
        }

        val changes = mutableListOf<Change>()
        for (file in files) {
            val source = runCatching { file.readText() }.getOrNull() ?: continue
            if (TRIGGER_TOKENS.none { source.contains(it) }) continue
            val unit = parser.parse(source).result.orElse(null) ?: continue
            val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
            val staticImportedHolders = collectStaticImportedHolderFields(unit, holderFieldsByFqn)
            val importsBySimple = unit.imports
                .filter { !it.isStatic && !it.isAsterisk }
                .associate { it.name.identifier to it.nameAsString }
            val wildcardImports = unit.imports
                .filter { !it.isStatic && it.isAsterisk }
                .map { it.nameAsString }

            LexicalPreservingPrinter.setup(unit)
            var changed = false
            var firstLine = Int.MAX_VALUE

            val calls = unit.findAll(MethodCallExpr::class.java)
            for (call in calls) {
                val methodName = call.nameAsString
                val isPresentCall = methodName == "isPresent" && call.arguments.isEmpty()
                val optionalArity = OPTIONAL_METHODS_ARITY[methodName]
                val isOptionalCall = optionalArity != null && call.arguments.size in optionalArity
                if (!isPresentCall && !isOptionalCall) continue

                val scope = call.scope.orElse(null) ?: continue
                if (!isProvenHolderExpression(
                        scope = scope,
                        call = call,
                        pkg = pkg,
                        importsBySimple = importsBySimple,
                        wildcardImports = wildcardImports,
                        staticImportedHolders = staticImportedHolders,
                        holderFieldsByFqn = holderFieldsByFqn,
                        holderFieldsBySimple = holderFieldsBySimple,
                        index = index
                    )
                ) {
                    continue
                }

                if (isPresentCall) {
                    call.setName("isBound")
                } else {
                    val wrappedScope = MethodCallExpr(scope.clone(), "asOptional")
                    call.setScope(wrappedScope)
                }
                changed = true
                val line = call.begin.map { it.line }.orElse(1)
                if (line < firstLine) firstLine = line
            }

            if (!changed) continue
            val printed = LexicalPreservingPrinter.print(unit)
            check(parser.parse(printed).isSuccessful) { "DeferredHolderOptionalCalls emitted invalid Java: $file" }
            if (!dryRun) file.writeText(printed)
            changes += Change(
                file = file,
                line = if (firstLine == Int.MAX_VALUE) 1 else firstLine,
                description = "Migrate RegistryObject Optional-style calls on DeferredHolder to isBound()/asOptional()",
                before = "holder.ifPresent(...) / holder.isPresent()",
                after = "holder.asOptional().ifPresent(...) / holder.isBound()",
                confidence = Confidence.HIGH,
                ruleId = RULE_ID
            )
        }
        return changes
    }

    private fun isHolderType(type: Type): Boolean {
        val raw = (type as? ClassOrInterfaceType)?.nameAsString ?: return false
        return raw in HOLDER_SIMPLE_TYPES
    }

    private fun collectStaticImportedHolderFields(
        unit: CompilationUnit,
        holderFieldsByFqn: Map<String, Set<String>>
    ): Set<String> {
        val result = linkedSetOf<String>()
        for (imp in unit.imports) {
            if (!imp.isStatic) continue
            if (imp.isAsterisk) {
                holderFieldsByFqn[imp.nameAsString]?.let(result::addAll)
            } else {
                val ownerFqn = imp.name.qualifier.map { it.asString() }.orElse("")
                val member = imp.name.identifier
                if (holderFieldsByFqn[ownerFqn]?.contains(member) == true) {
                    result += member
                }
            }
        }
        return result
    }

    private fun isProvenHolderExpression(
        scope: Expression,
        call: MethodCallExpr,
        pkg: String,
        importsBySimple: Map<String, String>,
        wildcardImports: List<String>,
        staticImportedHolders: Set<String>,
        holderFieldsByFqn: Map<String, Set<String>>,
        holderFieldsBySimple: Map<String, Set<String>>,
        index: JavaProjectIndex
    ): Boolean {
        return when (scope) {
            is NameExpr -> {
                val name = scope.nameAsString
                val localKind = localBindingKind(call, name)
                when (localKind) {
                    LocalBinding.HOLDER -> true
                    LocalBinding.OTHER -> false
                    LocalBinding.NONE -> {
                        if (name in staticImportedHolders) return true
                        val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        enclosing != null && hasInheritedHolderField(enclosing.nameAsString, pkg, name, holderFieldsByFqn, holderFieldsBySimple, index)
                    }
                }
            }
            is FieldAccessExpr -> {
                val fieldName = scope.nameAsString
                val receiver = scope.scope
                when (receiver) {
                    is ThisExpr -> {
                        val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        enclosing != null && hasInheritedHolderField(enclosing.nameAsString, pkg, fieldName, holderFieldsByFqn, holderFieldsBySimple, index)
                    }
                    is NameExpr -> {
                        val ownerName = receiver.nameAsString
                        if (localBindingKind(call, ownerName) != LocalBinding.NONE) return false
                        resolveOwnerFqn(ownerName, pkg, importsBySimple, wildcardImports, holderFieldsByFqn)
                            ?.let { holderFieldsByFqn[it]?.contains(fieldName) == true }
                            ?: false
                    }
                    else -> {
                        val qualifiedOwner = receiver.toString()
                        holderFieldsByFqn[qualifiedOwner]?.contains(fieldName) == true
                    }
                }
            }
            else -> false
        }
    }

    private fun resolveOwnerFqn(
        ownerSimple: String,
        pkg: String,
        importsBySimple: Map<String, String>,
        wildcardImports: List<String>,
        holderFieldsByFqn: Map<String, Set<String>>
    ): String? {
        importsBySimple[ownerSimple]?.let { if (it in holderFieldsByFqn) return it }
        val samePkg = if (pkg.isBlank()) ownerSimple else "$pkg.$ownerSimple"
        if (samePkg in holderFieldsByFqn) return samePkg
        for (wild in wildcardImports) {
            val candidate = "$wild.$ownerSimple"
            if (candidate in holderFieldsByFqn) return candidate
        }
        return null
    }

    private fun hasInheritedHolderField(
        className: String,
        pkg: String,
        fieldName: String,
        holderFieldsByFqn: Map<String, Set<String>>,
        holderFieldsBySimple: Map<String, Set<String>>,
        index: JavaProjectIndex
    ): Boolean {
        val fqn = if (pkg.isBlank()) className else "$pkg.$className"
        if (holderFieldsByFqn[fqn]?.contains(fieldName) == true) return true
        var current: String? = className
        val seen = mutableSetOf<String>()
        while (current != null && seen.add(current)) {
            if (holderFieldsBySimple[current]?.contains(fieldName) == true) return true
            current = index.declaration(current)?.directSuper
        }
        return false
    }

    private enum class LocalBinding { HOLDER, OTHER, NONE }

    private fun localBindingKind(site: Node, name: String): LocalBinding {
        val sitePos = site.begin.orElse(null)
        var current: Node? = site.parentNode.orElse(null)
        while (current != null) {
            when (current) {
                is LambdaExpr -> {
                    val param = current.parameters.firstOrNull { it.nameAsString == name }
                    if (param != null) {
                        return if (isHolderType(param.type)) LocalBinding.HOLDER else LocalBinding.OTHER
                    }
                }
                is CatchClause -> {
                    if (current.parameter.nameAsString == name) return LocalBinding.OTHER
                }
                is ForEachStmt -> {
                    val v = current.variable.variables.firstOrNull { it.nameAsString == name }
                    if (v != null) {
                        return if (isHolderType(v.type)) LocalBinding.HOLDER else LocalBinding.OTHER
                    }
                }
                is ForStmt -> {
                    for (init in current.initialization) {
                        val v = init.findAll(VariableDeclarator::class.java).firstOrNull { it.nameAsString == name }
                        if (v != null) {
                            return if (isHolderType(v.type)) LocalBinding.HOLDER else LocalBinding.OTHER
                        }
                    }
                }
                is BlockStmt -> {
                    for (stmt in current.statements) {
                        val stmtPos = stmt.begin.orElse(null)
                        if (sitePos != null && stmtPos != null && !stmtPos.isBefore(sitePos)) continue
                        val exprStmt = stmt as? com.github.javaparser.ast.stmt.ExpressionStmt ?: continue
                        val varDecl = exprStmt.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: continue
                        val v = varDecl.variables.firstOrNull { it.nameAsString == name }
                        if (v != null) {
                            return if (isHolderType(v.type)) LocalBinding.HOLDER else LocalBinding.OTHER
                        }
                    }
                }
                is CallableDeclaration<*> -> {
                    val param = current.parameters.firstOrNull { it.nameAsString == name }
                    if (param != null) {
                        return if (isHolderType(param.type)) LocalBinding.HOLDER else LocalBinding.OTHER
                    }
                    return LocalBinding.NONE
                }
            }
            current = current.parentNode.orElse(null)
        }
        return LocalBinding.NONE
    }
}

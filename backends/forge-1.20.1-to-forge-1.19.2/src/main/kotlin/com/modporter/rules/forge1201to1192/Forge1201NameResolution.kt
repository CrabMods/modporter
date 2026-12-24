package com.modporter.rules.forge1201to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.streams.toList

/**
 * Shared target-name collision and static-call ownership resolver for Forge 1.20.1 -> 1.19.2.
 * Prevents rewriting a source symbol to a target simple name that collides with user nested types,
 * same-package types, explicit/wildcard/static imports, inherited members, or locals/fields.
 */
internal object Forge1201NameResolution {
    enum class TargetRefMode { USE_SIMPLE, USE_FQN, REFUSE }

    data class TargetRefPlan(
        val mode: TargetRefMode,
        val simpleName: String,
        val fqn: String,
        val reason: String? = null,
    ) {
        val refText: String get() = if (mode == TargetRefMode.USE_FQN) fqn else simpleName
    }

    enum class StaticCallOwnership { PROVEN_TARGET, PROVEN_UNRELATED, AMBIGUOUS }

    enum class SourceRefBinding { PROVEN_SOURCE, PROVEN_USER, AMBIGUOUS }

    sealed class LexicalTypeShadow {
        data class DeclaredType(val decl: TypeDeclaration<*>) : LexicalTypeShadow()
        data class TypeParam(val param: TypeParameter) : LexicalTypeShadow()
    }

    data class LexicalValueShadow(
        val isInstanceField: Boolean,
        val node: Node,
        val ownerType: TypeDeclaration<*>? = null,
    )

    data class SourceRefAnalysis(
        val topLevelClash: Boolean,
        val mcTypeRefs: List<ClassOrInterfaceType>,
        val mcNameRefs: List<NameExpr>,
        val userTypeRefs: List<ClassOrInterfaceType>,
        val userNameRefs: List<NameExpr>,
        val userAnnotRefs: List<AnnotationExpr>,
        val ambiguousNodes: List<Pair<Node, String>>,
    ) {
        val hasMcRefs: Boolean get() = mcTypeRefs.isNotEmpty() || mcNameRefs.isNotEmpty()
        val hasUserRefs: Boolean get() = userTypeRefs.isNotEmpty() || userNameRefs.isNotEmpty() || userAnnotRefs.isNotEmpty()
        val hasAmbiguity: Boolean get() = topLevelClash || ambiguousNodes.isNotEmpty()
        val mcTypeSet: Set<ClassOrInterfaceType> by lazy { identitySetOf(mcTypeRefs) }
        val mcNameSet: Set<NameExpr> by lazy { identitySetOf(mcNameRefs) }
    }

    fun <T> identitySetOf(items: Iterable<T>): Set<T> {
        val set = Collections.newSetFromMap(IdentityHashMap<T, Boolean>())
        for (item in items) set.add(item)
        return set
    }

    class ProjectTypeIndex(
        val topLevelTypesByPackage: Map<String, Set<String>>,
        val topLevelFqns: Set<String>,
        val declaredMemberTypesByFqn: Map<String, Set<String>>,
        val declaredFieldsByFqn: Map<String, Set<String>>,
    ) {
        companion object {
            fun fromUnits(units: Collection<CompilationUnit>): ProjectTypeIndex {
                val byPkg = linkedMapOf<String, LinkedHashSet<String>>()
                val allTop = linkedSetOf<String>()
                val memberTypes = linkedMapOf<String, LinkedHashSet<String>>()
                val fields = linkedMapOf<String, LinkedHashSet<String>>()

                fun recordType(ownerFqn: String, td: TypeDeclaration<*>) {
                    val mTypes = memberTypes.getOrPut(ownerFqn) { linkedSetOf() }
                    val fNames = fields.getOrPut(ownerFqn) { linkedSetOf() }
                    for (member in td.members) {
                        when (member) {
                            is TypeDeclaration<*> -> {
                                mTypes += member.nameAsString
                                recordType("$ownerFqn.${member.nameAsString}", member)
                            }
                            is FieldDeclaration -> {
                                for (v in member.variables) fNames += v.nameAsString
                            }
                        }
                    }
                }

                for (cu in units) {
                    val pkg = cu.packageDeclaration.orElse(null)?.nameAsString ?: ""
                    val pkgSet = byPkg.getOrPut(pkg) { linkedSetOf() }
                    for (td in cu.types) {
                        val simple = td.nameAsString
                        pkgSet += simple
                        val fqn = if (pkg.isEmpty()) simple else "$pkg.$simple"
                        allTop += fqn
                        recordType(fqn, td)
                    }
                }
                return ProjectTypeIndex(byPkg, allTop, memberTypes, fields)
            }
        }
    }

    private fun samePackageTopLevelTypes(
        file: Path,
        unit: CompilationUnit,
        projectTypeIndex: ProjectTypeIndex?,
    ): Set<String> {
        val unitPkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: ""
        if (projectTypeIndex != null) {
            return projectTypeIndex.topLevelTypesByPackage[unitPkg].orEmpty()
        }
        val dir = file.parent ?: return emptySet()
        if (!Files.isDirectory(dir)) return emptySet()
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17),
        )
        val result = linkedSetOf<String>()
        val normalizedSelf = runCatching { file.toAbsolutePath().normalize() }.getOrNull()
        runCatching {
            Files.list(dir).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".java") }
                    .sorted()
                    .toList()
                    .forEach { sibling ->
                        val normSib = runCatching { sibling.toAbsolutePath().normalize() }.getOrNull()
                        if (normalizedSelf != null && normSib == normalizedSelf) return@forEach
                        val parsed = runCatching {
                            parser.parse(Files.readString(sibling, UTF_8)).result.orElse(null)
                        }.getOrNull() ?: return@forEach
                        val sibPkg = parsed.packageDeclaration.orElse(null)?.nameAsString ?: ""
                        if (sibPkg == unitPkg) {
                            for (td in parsed.types) {
                                result += td.nameAsString
                            }
                        }
                    }
            }
        }
        return result
    }

    private fun packageHasType(
        pkg: String,
        simple: String,
        sdkContext: Forge1201BackportSdkContext?,
        projectTypeIndex: ProjectTypeIndex?,
    ): Boolean {
        if (pkg.isEmpty()) return false
        val fqn = "$pkg.$simple"
        if (projectTypeIndex != null && fqn in projectTypeIndex.topLevelFqns) return true
        if (sdkContext?.sourceIndex?.hasSourceOrBinary(fqn) == true) return true
        if (sdkContext?.targetIndex?.hasSourceOrBinary(fqn) == true) return true
        if (pkg == "java.lang") {
            return simple in JAVA_LANG_COMMON_TYPES ||
                sdkContext?.sourceIndex?.hasSourceOrBinary(fqn) == true ||
                sdkContext?.targetIndex?.hasSourceOrBinary(fqn) == true
        }
        return false
    }

    private fun inheritedConflicts(
        unit: CompilationUnit,
        name: String,
        needExprPosition: Boolean,
        sdkContext: Forge1201BackportSdkContext?,
        projectTypeIndex: ProjectTypeIndex?,
    ): Boolean {
        val unitPkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: ""
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val resolvedAncestors = runCatching {
                cls.resolve().allAncestors.mapNotNull { runCatching { it.qualifiedName }.getOrNull() }
            }.getOrNull()
            if (resolvedAncestors != null) {
                for (anc in resolvedAncestors) {
                    if (projectTypeIndex?.declaredMemberTypesByFqn?.get(anc)?.contains(name) == true) return true
                    if (needExprPosition && projectTypeIndex?.declaredFieldsByFqn?.get(anc)?.contains(name) == true) return true
                    if (needExprPosition && sdkContext?.sourceIndex?.visibleField(anc, name) != null) return true
                    if (needExprPosition && sdkContext?.targetIndex?.visibleField(anc, name) != null) return true
                    val innerFqn = "$anc\$$name"
                    if (sdkContext?.sourceIndex?.has(innerFqn) == true) return true
                    if (sdkContext?.targetIndex?.has(innerFqn) == true) return true
                }
            } else {
                // Check explicit/imported extended types in project index when SymbolSolver isn't available
                for (ext in cls.extendedTypes + cls.implementedTypes) {
                    val extName = ext.nameAsString
                    val candFqns = linkedSetOf<String>()
                    if (ext.scope.isPresent) {
                        candFqns += ext.toString().substringBefore('<')
                    } else {
                        for (imp in unit.imports) {
                            if (!imp.isStatic && !imp.isAsterisk && imp.name.identifier == extName) {
                                candFqns += imp.nameAsString
                            }
                        }
                        if (unitPkg.isNotEmpty()) candFqns += "$unitPkg.$extName"
                    }
                    for (cand in candFqns) {
                        if (projectTypeIndex?.declaredMemberTypesByFqn?.get(cand)?.contains(name) == true) return true
                        if (needExprPosition && projectTypeIndex?.declaredFieldsByFqn?.get(cand)?.contains(name) == true) return true
                        if (needExprPosition && sdkContext?.sourceIndex?.visibleField(cand, name) != null) return true
                        if (needExprPosition && sdkContext?.targetIndex?.visibleField(cand, name) != null) return true
                        if (sdkContext?.sourceIndex?.has("$cand\$$name") == true) return true
                        if (sdkContext?.targetIndex?.has("$cand\$$name") == true) return true
                    }
                }
            }
        }
        return false
    }

    private fun hasAnyUnitTypeOrTypeParam(unit: CompilationUnit, name: String): Boolean =
        unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == name } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString == name }

    /**
     * Public wrapper checking whether [unit] contains any type or type-parameter declaration
     * named [name] (used to decide whether a provably unused old SDK import should be stripped).
     */
    fun hasAnyUnitTypeOrTypeParamDecl(unit: CompilationUnit, name: String): Boolean =
        hasAnyUnitTypeOrTypeParam(unit, name)

    /**
     * JLS §6.3 lexical type shadow lookup from [node] upward.
     * Distinguishes class body (nested types in scope) from class header (`extends`/`implements`
     * where nested types are NOT in scope), and tracks class/record/method/constructor type parameters.
     */
    fun findLexicalTypeShadow(node: Node, simpleName: String): LexicalTypeShadow? {
        var prev: Node = node
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            when (cur) {
                is TypeDeclaration<*> -> {
                    val isAnnotOnType = cur.annotations.any { it === prev }
                    if (!isAnnotOnType) {
                        val inBody = cur.members.any { it === prev } ||
                            (cur is EnumDeclaration && cur.entries.any { it === prev })
                        if (inBody) {
                            for (member in cur.members) {
                                if (member is TypeDeclaration<*> && member.nameAsString == simpleName) {
                                    return LexicalTypeShadow.DeclaredType(member)
                                }
                            }
                        }
                        val typeParams = when (cur) {
                            is ClassOrInterfaceDeclaration -> cur.typeParameters
                            is RecordDeclaration -> cur.typeParameters
                            else -> emptyList()
                        }
                        val matchedTp = typeParams.firstOrNull { it.nameAsString == simpleName }
                        if (matchedTp != null) {
                            return LexicalTypeShadow.TypeParam(matchedTp)
                        }
                        if (cur.nameAsString == simpleName) {
                            return LexicalTypeShadow.DeclaredType(cur)
                        }
                    }
                }
                is MethodDeclaration -> {
                    if (cur.annotations.none { it === prev }) {
                        val matchedTp = cur.typeParameters.firstOrNull { it.nameAsString == simpleName }
                        if (matchedTp != null) return LexicalTypeShadow.TypeParam(matchedTp)
                    }
                }
                is ConstructorDeclaration -> {
                    if (cur.annotations.none { it === prev }) {
                        val matchedTp = cur.typeParameters.firstOrNull { it.nameAsString == simpleName }
                        if (matchedTp != null) return LexicalTypeShadow.TypeParam(matchedTp)
                    }
                }
                is BlockStmt -> {
                    val prevIdx = cur.statements.indexOfFirst { it === prev }
                    if (prevIdx >= 0) {
                        for (i in prevIdx downTo 0) {
                            val stmt = cur.statements[i]
                            if (stmt is LocalClassDeclarationStmt && stmt.classDeclaration.nameAsString == simpleName) {
                                return LexicalTypeShadow.DeclaredType(stmt.classDeclaration)
                            }
                        }
                    }
                }
                is ObjectCreationExpr -> {
                    val anonBody = cur.anonymousClassBody.orElse(null)
                    if (anonBody != null && anonBody.any { it === prev }) {
                        for (member in anonBody) {
                            if (member is TypeDeclaration<*> && member.nameAsString == simpleName) {
                                return LexicalTypeShadow.DeclaredType(member)
                            }
                        }
                    }
                }
            }
            prev = cur
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    /**
     * JLS §6.5.2 lexical value shadow lookup (local, parameter, pattern variable, or field).
     */
    fun findLexicalValueShadow(node: Node, simpleName: String): LexicalValueShadow? {
        var prev: Node = node
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            when (cur) {
                is BlockStmt -> {
                    val prevIdx = cur.statements.indexOfFirst { it === prev }
                    if (prevIdx >= 0) {
                        for (i in prevIdx downTo 0) {
                            val stmt = cur.statements[i]
                            if (stmt is ExpressionStmt) {
                                val expr = stmt.expression
                                if (expr is VariableDeclarationExpr) {
                                    val vd = expr.variables.firstOrNull { it.nameAsString == simpleName }
                                    if (vd != null) return LexicalValueShadow(isInstanceField = false, node = vd)
                                }
                            }
                            if (i < prevIdx && stmt is IfStmt) {
                                val negPattern = stmt.condition.findFirst(TypePatternExpr::class.java) { it.nameAsString == simpleName }
                                if (negPattern.isPresent && stmt.elseStmt.isEmpty &&
                                    stmt.condition.toString().trimStart().startsWith("!")
                                ) {
                                    return LexicalValueShadow(isInstanceField = false, node = negPattern.get())
                                }
                            }
                        }
                    }
                }
                is ForStmt -> {
                    if (cur.initialization.none { it === prev }) {
                        for (init in cur.initialization) {
                            if (init is VariableDeclarationExpr) {
                                val vd = init.variables.firstOrNull { it.nameAsString == simpleName }
                                if (vd != null) return LexicalValueShadow(isInstanceField = false, node = vd)
                            }
                        }
                    }
                }
                is ForEachStmt -> {
                    if (prev === cur.body) {
                        val vd = cur.variable.variables.firstOrNull { it.nameAsString == simpleName }
                        if (vd != null) return LexicalValueShadow(isInstanceField = false, node = vd)
                    }
                }
                is TryStmt -> {
                    if (prev === cur.tryBlock) {
                        for (res in cur.resources) {
                            if (res is VariableDeclarationExpr) {
                                val vd = res.variables.firstOrNull { it.nameAsString == simpleName }
                                if (vd != null) return LexicalValueShadow(isInstanceField = false, node = vd)
                            }
                        }
                    }
                }
                is CatchClause -> {
                    if (prev === cur.body && cur.parameter.nameAsString == simpleName) {
                        return LexicalValueShadow(isInstanceField = false, node = cur.parameter)
                    }
                }
                is LambdaExpr -> {
                    if (prev === cur.body) {
                        val p = cur.parameters.firstOrNull { it.nameAsString == simpleName }
                        if (p != null) return LexicalValueShadow(isInstanceField = false, node = p)
                    }
                }
                is MethodDeclaration -> {
                    if (cur.body.orElse(null) === prev) {
                        val p = cur.parameters.firstOrNull { it.nameAsString == simpleName }
                        if (p != null) return LexicalValueShadow(isInstanceField = false, node = p)
                    }
                }
                is ConstructorDeclaration -> {
                    if (cur.body === prev) {
                        val p = cur.parameters.firstOrNull { it.nameAsString == simpleName }
                        if (p != null) return LexicalValueShadow(isInstanceField = false, node = p)
                    }
                }
                is IfStmt -> {
                    if (prev === cur.thenStmt) {
                        val tp = cur.condition.findFirst(TypePatternExpr::class.java) { it.nameAsString == simpleName }
                        if (tp.isPresent) return LexicalValueShadow(isInstanceField = false, node = tp.get())
                    }
                }
                is BinaryExpr -> {
                    if (prev === cur.right && (cur.operator == BinaryExpr.Operator.AND || cur.operator == BinaryExpr.Operator.OR)) {
                        val tp = cur.left.findFirst(TypePatternExpr::class.java) { it.nameAsString == simpleName }
                        if (tp.isPresent) return LexicalValueShadow(isInstanceField = false, node = tp.get())
                    }
                }
                is TypeDeclaration<*> -> {
                    val inBody = cur.members.any { it === prev } ||
                        (cur is EnumDeclaration && cur.entries.any { it === prev })
                    if (inBody) {
                        for (member in cur.members) {
                            if (member is FieldDeclaration) {
                                val vd = member.variables.firstOrNull { it.nameAsString == simpleName }
                                if (vd != null) {
                                    return LexicalValueShadow(isInstanceField = !member.isStatic, node = vd, ownerType = cur)
                                }
                            }
                        }
                        if (cur is RecordDeclaration) {
                            val rp = cur.parameters.firstOrNull { it.nameAsString == simpleName }
                            if (rp != null) {
                                return LexicalValueShadow(isInstanceField = true, node = rp, ownerType = cur)
                            }
                        }
                    }
                }
                is ObjectCreationExpr -> {
                    val anonBody = cur.anonymousClassBody.orElse(null)
                    if (anonBody != null && anonBody.any { it === prev }) {
                        for (member in anonBody) {
                            if (member is FieldDeclaration) {
                                val vd = member.variables.firstOrNull { it.nameAsString == simpleName }
                                if (vd != null) {
                                    return LexicalValueShadow(isInstanceField = !member.isStatic, node = vd, ownerType = null)
                                }
                            }
                        }
                    }
                }
            }
            prev = cur
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun isInStaticContext(node: Node, ownerType: TypeDeclaration<*>): Boolean {
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null && cur !== ownerType) {
            when (cur) {
                is MethodDeclaration -> if (cur.isStatic) return true
                is InitializerDeclaration -> if (cur.isStatic) return true
                is FieldDeclaration -> if (cur.isStatic) return true
                is TypeDeclaration<*> -> {
                    val isImplicitlyStatic = (cur is ClassOrInterfaceDeclaration && cur.isInterface) ||
                        cur is EnumDeclaration || cur is RecordDeclaration
                    if (cur.isStatic || isImplicitlyStatic) return true
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun declaresMemberFieldOrNestedType(decl: TypeDeclaration<*>, memberName: String): Boolean {
        if (decl is EnumDeclaration && decl.entries.any { it.nameAsString == memberName }) {
            return true
        }
        for (member in decl.members) {
            when (member) {
                is FieldDeclaration -> if (member.variables.any { it.nameAsString == memberName }) return true
                is TypeDeclaration<*> -> if (member.nameAsString == memberName) return true
            }
        }
        return false
    }

    private fun declaresMemberMethod(decl: TypeDeclaration<*>, methodName: String, argCount: Int?): Boolean {
        if (decl is EnumDeclaration) {
            if (methodName == "values" && (argCount == null || argCount == 0)) return true
            if (methodName == "valueOf" && (argCount == null || argCount == 1)) return true
        }
        for (member in decl.members) {
            if (member !is MethodDeclaration || member.nameAsString != methodName) continue
            if (argCount == null) return true
            val params = member.parameters
            val hasVarArgs = params.lastOrNull()?.isVarArgs == true
            val matches = if (hasVarArgs) argCount >= params.size - 1 else argCount == params.size
            if (matches) return true
        }
        return false
    }

    private fun hasEnclosingInheritedConflict(
        node: Node,
        unit: CompilationUnit,
        name: String,
        needExprPosition: Boolean,
        sdkContext: Forge1201BackportSdkContext?,
        projectTypeIndex: ProjectTypeIndex?,
    ): Boolean {
        val unitPkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: ""
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) {
                val cls = cur
                val resolvedAncestors = runCatching {
                    cls.resolve().allAncestors.mapNotNull { runCatching { it.qualifiedName }.getOrNull() }
                }.getOrNull()
                if (resolvedAncestors != null) {
                    for (anc in resolvedAncestors) {
                        if (projectTypeIndex?.declaredMemberTypesByFqn?.get(anc)?.contains(name) == true) return true
                        if (needExprPosition && projectTypeIndex?.declaredFieldsByFqn?.get(anc)?.contains(name) == true) return true
                        if (needExprPosition && sdkContext?.sourceIndex?.visibleField(anc, name) != null) return true
                        if (needExprPosition && sdkContext?.targetIndex?.visibleField(anc, name) != null) return true
                        if (sdkContext?.sourceIndex?.has("$anc\$$name") == true) return true
                        if (sdkContext?.targetIndex?.has("$anc\$$name") == true) return true
                    }
                } else {
                    for (ext in cls.extendedTypes + cls.implementedTypes) {
                        val extName = ext.nameAsString
                        val candFqns = linkedSetOf<String>()
                        if (ext.scope.isPresent) {
                            candFqns += ext.toString().substringBefore('<')
                        } else {
                            for (imp in unit.imports) {
                                if (!imp.isStatic && !imp.isAsterisk && imp.name.identifier == extName) {
                                    candFqns += imp.nameAsString
                                }
                            }
                            if (unitPkg.isNotEmpty()) candFqns += "$unitPkg.$extName"
                        }
                        for (cand in candFqns) {
                            if (projectTypeIndex?.declaredMemberTypesByFqn?.get(cand)?.contains(name) == true) return true
                            if (needExprPosition && projectTypeIndex?.declaredFieldsByFqn?.get(cand)?.contains(name) == true) return true
                            if (needExprPosition && sdkContext?.sourceIndex?.visibleField(cand, name) != null) return true
                            if (needExprPosition && sdkContext?.targetIndex?.visibleField(cand, name) != null) return true
                            if (sdkContext?.sourceIndex?.has("$cand\$$name") == true) return true
                            if (sdkContext?.targetIndex?.has("$cand\$$name") == true) return true
                        }
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    /**
     * Classifies every unqualified reference to [srcFqn]'s simple name in [unit] by lexical scope.
     * - Top-level clash with explicit single-type import (JLS §7.5.1) sets `topLevelClash = true`.
     * - Nested classes, local classes, type parameters, locals/parameters/fields shadowing `srcSimple`
     *   in their own scope are classified as user references and preserved untouched.
     * - Unshadowed references in sibling classes/methods/class headers are classified as MC source references.
     * - Ambiguous references (e.g., `static class MapColor {}` + `MapColor.GRASS`, type parameter used as
     *   expression/`new`/`.class`, or unproved inherited conflict) are recorded in `ambiguousNodes`.
     */
    fun analyzeSourceReferences(
        file: Path,
        unit: CompilationUnit,
        srcFqn: String,
        hasExplicitImport: Boolean,
        hasWildcardImport: Boolean,
        sdkContext: Forge1201BackportSdkContext? = null,
        projectTypeIndex: ProjectTypeIndex? = null,
    ): SourceRefAnalysis {
        val srcSimple = srcFqn.substringAfterLast('.')
        val srcPkg = srcFqn.substringBeforeLast('.', "")
        val unitPkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: ""

        val mcTypeRefs = mutableListOf<ClassOrInterfaceType>()
        val mcNameRefs = mutableListOf<NameExpr>()
        val userTypeRefs = mutableListOf<ClassOrInterfaceType>()
        val userNameRefs = mutableListOf<NameExpr>()
        val userAnnotRefs = mutableListOf<AnnotationExpr>()
        val ambiguousNodes = mutableListOf<Pair<Node, String>>()

        // JLS §7.5.1: single-type-import cannot share simple name with a top-level type in another package
        val hasTopLevelSameName = unitPkg != srcPkg && unit.types.any { it.nameAsString == srcSimple }
        if (hasExplicitImport && hasTopLevelSameName) {
            return SourceRefAnalysis(
                topLevelClash = true,
                mcTypeRefs = emptyList(),
                mcNameRefs = emptyList(),
                userTypeRefs = emptyList(),
                userNameRefs = emptyList(),
                userAnnotRefs = emptyList(),
                ambiguousNodes = emptyList(),
            )
        }

        // Import precedence when only a wildcard import brings in srcFqn
        val wildcardPrecedence: SourceRefBinding = when {
            hasExplicitImport -> SourceRefBinding.PROVEN_SOURCE
            !hasWildcardImport -> SourceRefBinding.PROVEN_USER
            hasTopLevelSameName -> SourceRefBinding.PROVEN_USER
            unit.imports.any { !it.isStatic && !it.isAsterisk && it.name.identifier == srcSimple && it.nameAsString != srcFqn } ->
                SourceRefBinding.PROVEN_USER
            unitPkg != srcPkg && srcSimple in samePackageTopLevelTypes(file, unit, projectTypeIndex) ->
                SourceRefBinding.PROVEN_USER
            unit.imports.any {
                !it.isStatic && it.isAsterisk && it.nameAsString != srcPkg &&
                    packageHasType(it.nameAsString, srcSimple, sdkContext, projectTypeIndex)
            } -> SourceRefBinding.AMBIGUOUS
            else -> SourceRefBinding.PROVEN_SOURCE
        }

        // 1. Classify unqualified ClassOrInterfaceType references
        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (t.scope.isPresent || t.nameAsString != srcSimple) continue
            val shadow = findLexicalTypeShadow(t, srcSimple)
            when (shadow) {
                is LexicalTypeShadow.TypeParam -> {
                    val parent = t.parentNode.orElse(null)
                    val invalidTypeParamUse =
                        (parent is ObjectCreationExpr && parent.type === t) ||
                            (parent is ClassExpr && parent.type === t) ||
                            (parent is TypeExpr && parent.parentNode.orElse(null) is MethodReferenceExpr) ||
                            (parent is ClassOrInterfaceType && parent.scope.orElse(null) === t)
                    if (invalidTypeParamUse) {
                        ambiguousNodes += t to "Type parameter '$srcSimple' cannot be used in this position; refusing unsafe rewrite"
                    } else {
                        userTypeRefs += t
                    }
                }
                is LexicalTypeShadow.DeclaredType -> {
                    val parent = t.parentNode.orElse(null)
                    when {
                        parent is ClassOrInterfaceType && parent.scope.orElse(null) === t -> {
                            val resolvedOuter = runCatching { parent.resolve().asReferenceType().qualifiedName }.getOrNull()
                            val provenUser = (resolvedOuter != null && !resolvedOuter.startsWith(srcFqn)) ||
                                declaresMemberFieldOrNestedType(shadow.decl, parent.nameAsString)
                            if (provenUser) userTypeRefs += t
                            else ambiguousNodes += parent to "Member type '$srcSimple.${parent.nameAsString}' is ambiguously shadowed by a project declaration"
                        }
                        parent is TypeExpr && parent.parentNode.orElse(null) is MethodReferenceExpr -> {
                            val mref = parent.parentNode.get() as MethodReferenceExpr
                            val provenUser = mref.identifier == "new" ||
                                declaresMemberMethod(shadow.decl, mref.identifier, null) ||
                                runCatching { mref.resolve().declaringType().qualifiedName }.getOrNull()?.let { it != srcFqn } == true
                            if (provenUser) userTypeRefs += t
                            else ambiguousNodes += mref to "Method reference '$srcSimple::${mref.identifier}' is ambiguously shadowed by a project declaration"
                        }
                        else -> userTypeRefs += t
                    }
                }
                null -> {
                    if (wildcardPrecedence == SourceRefBinding.AMBIGUOUS) {
                        ambiguousNodes += t to "Source type '$srcSimple' is ambiguous across wildcard imports"
                    } else if (wildcardPrecedence == SourceRefBinding.PROVEN_USER) {
                        userTypeRefs += t
                    } else if (hasEnclosingInheritedConflict(t, unit, srcSimple, needExprPosition = false, sdkContext, projectTypeIndex)) {
                        val resolved = runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
                        when (resolved) {
                            srcFqn -> mcTypeRefs += t
                            null -> ambiguousNodes += t to "Source type '$srcSimple' conflicts with an inherited member and cannot be resolved"
                            else -> userTypeRefs += t
                        }
                    } else {
                        mcTypeRefs += t
                    }
                }
            }
        }

        // 2. Classify NameExpr references
        for (ne in unit.findAll(NameExpr::class.java)) {
            if (ne.nameAsString != srcSimple) continue
            val valShadow = findLexicalValueShadow(ne, srcSimple)
            if (valShadow != null) {
                if (valShadow.isInstanceField && valShadow.ownerType != null && isInStaticContext(ne, valShadow.ownerType)) {
                    ambiguousNodes += ne to "Source type '$srcSimple' is ambiguously shadowed by instance field '$srcSimple' in a static context"
                } else {
                    userNameRefs += ne
                }
                continue
            }
            val typeShadow = findLexicalTypeShadow(ne, srcSimple)
            when (typeShadow) {
                is LexicalTypeShadow.TypeParam -> {
                    ambiguousNodes += ne to "Type parameter '$srcSimple' cannot be used as an expression or qualifier"
                }
                is LexicalTypeShadow.DeclaredType -> {
                    val parent = ne.parentNode.orElse(null)
                    when {
                        parent is FieldAccessExpr && parent.scope === ne -> {
                            val resolvedOwner = runCatching {
                                val sym = parent.resolve()
                                if (sym.isField) sym.asField().declaringType().qualifiedName else null
                            }.getOrNull()
                            val provenUser = (resolvedOwner != null && resolvedOwner != srcFqn) ||
                                declaresMemberFieldOrNestedType(typeShadow.decl, parent.nameAsString)
                            if (provenUser) userNameRefs += ne
                            else ambiguousNodes += parent to "Member '$srcSimple.${parent.nameAsString}' is ambiguously shadowed by a project declaration"
                        }
                        parent is MethodCallExpr && parent.scope.orElse(null) === ne -> {
                            val resolvedOwner = runCatching { parent.resolve().declaringType().qualifiedName }.getOrNull()
                            val provenUser = (resolvedOwner != null && resolvedOwner != srcFqn) ||
                                declaresMemberMethod(typeShadow.decl, parent.nameAsString, parent.arguments.size)
                            if (provenUser) userNameRefs += ne
                            else ambiguousNodes += parent to "Call '$srcSimple.${parent.nameAsString}(...)' is ambiguously shadowed by a project declaration"
                        }
                        parent is MethodReferenceExpr && parent.scope === ne -> {
                            val resolvedOwner = runCatching { parent.resolve().declaringType().qualifiedName }.getOrNull()
                            val provenUser = (resolvedOwner != null && resolvedOwner != srcFqn) ||
                                parent.identifier == "new" ||
                                declaresMemberMethod(typeShadow.decl, parent.identifier, null)
                            if (provenUser) userNameRefs += ne
                            else ambiguousNodes += parent to "Method reference '$srcSimple::${parent.identifier}' is ambiguously shadowed by a project declaration"
                        }
                        else -> ambiguousNodes += ne to "Source type '$srcSimple' is ambiguously shadowed by a project declaration"
                    }
                }
                null -> {
                    if (wildcardPrecedence == SourceRefBinding.AMBIGUOUS) {
                        ambiguousNodes += ne to "Source type '$srcSimple' is ambiguous across wildcard imports"
                    } else if (wildcardPrecedence == SourceRefBinding.PROVEN_USER) {
                        userNameRefs += ne
                    } else if (hasEnclosingInheritedConflict(ne, unit, srcSimple, needExprPosition = true, sdkContext, projectTypeIndex)) {
                        val parent = ne.parentNode.orElse(null)
                        val resolvedOwner = when {
                            parent is FieldAccessExpr && parent.scope === ne -> runCatching {
                                val sym = parent.resolve()
                                if (sym.isField) sym.asField().declaringType().qualifiedName else null
                            }.getOrNull()
                            parent is MethodCallExpr && parent.scope.orElse(null) === ne ->
                                runCatching { parent.resolve().declaringType().qualifiedName }.getOrNull()
                            else -> null
                        }
                        when (resolvedOwner) {
                            srcFqn -> mcNameRefs += ne
                            null -> ambiguousNodes += ne to "Source type '$srcSimple' conflicts with an inherited member and cannot be resolved"
                            else -> userNameRefs += ne
                        }
                    } else {
                        mcNameRefs += ne
                    }
                }
            }
        }

        // 3. Classify AnnotationExpr references (none of the migrated 1.20.1 classes are annotations)
        for (ann in unit.findAll(AnnotationExpr::class.java)) {
            if (ann.nameAsString != srcSimple) continue
            val shadow = findLexicalTypeShadow(ann, srcSimple)
            if (shadow is LexicalTypeShadow.DeclaredType) {
                userAnnotRefs += ann
            } else if (hasExplicitImport || hasWildcardImport) {
                ambiguousNodes += ann to "Annotation '@$srcSimple' conflicts with source import $srcFqn"
            }
        }

        return SourceRefAnalysis(
            topLevelClash = false,
            mcTypeRefs = mcTypeRefs,
            mcNameRefs = mcNameRefs,
            userTypeRefs = userTypeRefs,
            userNameRefs = userNameRefs,
            userAnnotRefs = userAnnotRefs,
            ambiguousNodes = ambiguousNodes,
        )
    }

    private fun hasAnyUnitValueBinding(unit: CompilationUnit, name: String): Boolean =
        unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString == name } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }

    /**
     * Checks whether a package root segment (such as `net` or `com`) can safely start an FQN
     * reference in [unit] without being obscured by a local, field, type, import, or inherited member.
     */
    fun canUseFqnRoot(
        file: Path,
        unit: CompilationUnit,
        rootSeg: String,
        needExprPosition: Boolean,
        sdkContext: Forge1201BackportSdkContext? = null,
        projectTypeIndex: ProjectTypeIndex? = null,
    ): Boolean {
        if (rootSeg.isEmpty()) return false
        if (hasAnyUnitTypeOrTypeParam(unit, rootSeg)) return false
        if (needExprPosition && hasAnyUnitValueBinding(unit, rootSeg)) return false
        if (unit.imports.any { !it.isAsterisk && it.name.identifier == rootSeg }) return false
        if (rootSeg in samePackageTopLevelTypes(file, unit, projectTypeIndex)) return false
        for (imp in unit.imports) {
            if (!imp.isStatic && imp.isAsterisk && packageHasType(imp.nameAsString, rootSeg, sdkContext, projectTypeIndex)) {
                return false
            }
        }
        if (inheritedConflicts(unit, rootSeg, needExprPosition, sdkContext, projectTypeIndex)) return false
        return true
    }

    /**
     * Determines whether a target top-level type can be emitted as its simple name (with import),
     * must be emitted as its full qualified name (without adding a conflicting import), or must be
     * refused because both the simple name and the package root segment are shadowed.
     */
    fun planTargetType(
        file: Path,
        unit: CompilationUnit,
        targetTopLevelFqn: String,
        needExprPosition: Boolean,
        srcSimpleBeingReplaced: String? = null,
        sdkContext: Forge1201BackportSdkContext? = null,
        projectTypeIndex: ProjectTypeIndex? = null,
        srcFqnBeingReplaced: String? = null,
    ): TargetRefPlan {
        val simple = targetTopLevelFqn.substringAfterLast('.')
        val targetPkg = targetTopLevelFqn.substringBeforeLast('.', "")
        val unitPkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: ""
        val rootSeg = targetTopLevelFqn.substringBefore('.')

        val alreadyExplicitTarget = unit.imports.any {
            !it.isStatic && !it.isAsterisk && it.nameAsString == targetTopLevelFqn
        }
        val alreadyWildcardTarget = unit.imports.any {
            !it.isStatic && it.isAsterisk && it.nameAsString == targetPkg
        }

        val shadowed = run shadowedCheck@{
            if (hasAnyUnitTypeOrTypeParam(unit, simple)) return@shadowedCheck true
            if (needExprPosition && hasAnyUnitValueBinding(unit, simple)) return@shadowedCheck true
            if (unit.imports.any { imp ->
                    val isReplacedSrc = !imp.isStatic && !imp.isAsterisk && (
                        (srcFqnBeingReplaced != null && imp.nameAsString == srcFqnBeingReplaced) ||
                            (srcFqnBeingReplaced == null && srcSimpleBeingReplaced != null && imp.name.identifier == srcSimpleBeingReplaced)
                        )
                    (!imp.isStatic && !imp.isAsterisk && imp.name.identifier == simple &&
                        imp.nameAsString != targetTopLevelFqn && !isReplacedSrc) ||
                        (imp.isStatic && !imp.isAsterisk && imp.name.identifier == simple)
                }
            ) return@shadowedCheck true
            if (unitPkg != targetPkg && simple in samePackageTopLevelTypes(file, unit, projectTypeIndex)) {
                return@shadowedCheck true
            }
            for (imp in unit.imports) {
                if (!imp.isStatic && imp.isAsterisk && imp.nameAsString != targetPkg &&
                    packageHasType(imp.nameAsString, simple, sdkContext, projectTypeIndex)
                ) {
                    return@shadowedCheck true
                }
            }
            if (inheritedConflicts(unit, simple, needExprPosition, sdkContext, projectTypeIndex)) {
                return@shadowedCheck true
            }
            if (simple != srcSimpleBeingReplaced && unitPkg != targetPkg && !alreadyExplicitTarget && !alreadyWildcardTarget) {
                val hasUnownedSimpleType = unit.findAll(ClassOrInterfaceType::class.java).any { t ->
                    !t.scope.isPresent && t.nameAsString == simple
                }
                if (hasUnownedSimpleType) return@shadowedCheck true
                if (needExprPosition) {
                    val hasUnownedNameExpr = unit.findAll(NameExpr::class.java).any { ne -> ne.nameAsString == simple }
                    if (hasUnownedNameExpr) return@shadowedCheck true
                }
            }
            false
        }

        if (!shadowed) {
            return TargetRefPlan(TargetRefMode.USE_SIMPLE, simple, targetTopLevelFqn)
        }
        return if (canUseFqnRoot(file, unit, rootSeg, needExprPosition, sdkContext, projectTypeIndex)) {
            TargetRefPlan(TargetRefMode.USE_FQN, simple, targetTopLevelFqn)
        } else {
            TargetRefPlan(
                TargetRefMode.REFUSE,
                simple,
                targetTopLevelFqn,
                "Target type $targetTopLevelFqn is shadowed as '$simple' and package root '$rootSeg' is also shadowed; refusing unsafe rewrite",
            )
        }
    }

    /**
     * Checks whether [simpleName] is lexically shadowed at [node] (by an enclosing type, nested type,
     * type parameter, or, when [needExpr] is true, local/parameter/pattern/field).
     */
    fun isLexicallyShadowedAt(node: Node, simpleName: String, needExpr: Boolean): Boolean {
        var cur: Node? = node
        while (cur != null) {
            when (cur) {
                is TypeDeclaration<*> -> {
                    if (cur.nameAsString == simpleName) return true
                    for (member in cur.members) {
                        if (member is TypeDeclaration<*> && member.nameAsString == simpleName) return true
                        if (needExpr && member is FieldDeclaration && member.variables.any { it.nameAsString == simpleName }) {
                            return true
                        }
                    }
                    if (cur is ClassOrInterfaceDeclaration && cur.typeParameters.any { it.nameAsString == simpleName }) {
                        return true
                    }
                }
                is MethodDeclaration -> {
                    if (cur.typeParameters.any { it.nameAsString == simpleName }) return true
                    if (needExpr && cur.parameters.any { it.nameAsString == simpleName }) return true
                }
                is BlockStmt -> {
                    if (needExpr && cur.statements.any { stmt ->
                            stmt.findAll(VariableDeclarator::class.java).any { it.nameAsString == simpleName } ||
                                stmt.findAll(TypePatternExpr::class.java).any { it.nameAsString == simpleName }
                        }
                    ) return true
                }
                is ForStmt -> if (needExpr && cur.initialization.any { init ->
                        init.findAll(VariableDeclarator::class.java).any { it.nameAsString == simpleName }
                    }
                ) return true
                is ForEachStmt -> if (needExpr && cur.variable.variables.any { it.nameAsString == simpleName }) return true
                is TryStmt -> if (needExpr && (
                        cur.resources.any { r -> r.findAll(VariableDeclarator::class.java).any { it.nameAsString == simpleName } } ||
                            cur.catchClauses.any { cc -> cc.parameter.nameAsString == simpleName }
                    )
                ) return true
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun declaresMatchingStaticMethod(td: TypeDeclaration<*>, name: String, argCount: Int): Boolean {
        for (member in td.members) {
            if (member !is MethodDeclaration) continue
            if (!member.isStatic || member.nameAsString != name) continue
            val params = member.parameters
            val hasVarArgs = params.lastOrNull()?.isVarArgs == true
            val matches = if (hasVarArgs) argCount >= params.size - 1 else argCount == params.size
            if (matches) return true
        }
        return false
    }

    private fun findNearestLexicalTypeShadow(node: Node, simpleName: String): TypeDeclaration<*>? {
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is TypeDeclaration<*>) {
                for (member in cur.members) {
                    if (member is TypeDeclaration<*> && member.nameAsString == simpleName) {
                        return member
                    }
                }
                if (cur.nameAsString == simpleName) {
                    return cur
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    /**
     * Classifies ownership of a static method call (e.g. `BlockPos.containing(...)`) relative to
     * [expectedOwnerFqn]. Proven-unrelated user nested classes declaring their own matching static
     * method return [StaticCallOwnership.PROVEN_UNRELATED] and must be left untouched.
     */
    fun classifyStaticCallOwnership(
        call: MethodCallExpr,
        expectedOwnerFqn: String,
        unit: CompilationUnit,
        file: Path,
        projectTypeIndex: ProjectTypeIndex? = null,
    ): StaticCallOwnership {
        val simple = expectedOwnerFqn.substringAfterLast('.')
        val ownerPkg = expectedOwnerFqn.substringBeforeLast('.', "")
        val scope = call.scope.orElse(null)
        if (scope?.toString() == expectedOwnerFqn) return StaticCallOwnership.PROVEN_TARGET
        if (scope !is NameExpr || scope.nameAsString != simple) return StaticCallOwnership.PROVEN_UNRELATED

        val resolvedDecl = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
        if (resolvedDecl != null) {
            return if (resolvedDecl == expectedOwnerFqn) StaticCallOwnership.PROVEN_TARGET
            else StaticCallOwnership.PROVEN_UNRELATED
        }

        val nearestShadowType = findNearestLexicalTypeShadow(call, simple)
        if (nearestShadowType != null) {
            return if (declaresMatchingStaticMethod(nearestShadowType, call.nameAsString, call.arguments.size)) {
                StaticCallOwnership.PROVEN_UNRELATED
            } else {
                StaticCallOwnership.AMBIGUOUS
            }
        }

        // Check for a lexical variable/parameter/field shadow without SymbolSolver confirmation
        if (isLexicallyShadowedAt(call, simple, needExpr = true)) {
            return StaticCallOwnership.AMBIGUOUS
        }

        val unitPkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: ""
        val hasExplicitOwner = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == expectedOwnerFqn }
        if (hasExplicitOwner) {
            return StaticCallOwnership.PROVEN_TARGET
        }
        val hasWildcardOwner = unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == ownerPkg }
        if (hasWildcardOwner) {
            val hasConflictingExplicit = unit.imports.any {
                !it.isStatic && !it.isAsterisk && it.name.identifier == simple && it.nameAsString != expectedOwnerFqn
            }
            if (hasConflictingExplicit) return StaticCallOwnership.PROVEN_UNRELATED
            if (unitPkg != ownerPkg && simple in samePackageTopLevelTypes(file, unit, projectTypeIndex)) {
                return StaticCallOwnership.PROVEN_UNRELATED
            }
            return StaticCallOwnership.PROVEN_TARGET
        }
        return StaticCallOwnership.PROVEN_UNRELATED
    }

    /**
     * Parses a simple or fully qualified type name into a JavaParser [ClassOrInterfaceType].
     */
    fun parseTypeNode(fqnOrSimple: String): ClassOrInterfaceType =
        StaticJavaParser.parseClassOrInterfaceType(fqnOrSimple)

    /**
     * Updates [typeNode]'s scope and name to [fqnOrSimple] while preserving type arguments and annotations.
     */
    fun applyTypeTarget(typeNode: ClassOrInterfaceType, fqnOrSimple: String) {
        val parsed = parseTypeNode(fqnOrSimple)
        typeNode.setScope(parsed.scope.orElse(null))
        typeNode.setName(parsed.nameAsString)
    }

    /**
     * Builds a [NameExpr] or nested [FieldAccessExpr] chain for [fqnOrSimple].
     * Never calls `setName("a.b.C")`.
     */
    fun parseExprNode(fqnOrSimple: String): Expression {
        val parts = fqnOrSimple.split('.')
        var expr: Expression = NameExpr(parts[0])
        for (i in 1 until parts.size) {
            expr = FieldAccessExpr(expr, parts[i])
        }
        return expr
    }

    /**
     * Replaces a qualifier [NameExpr] with either a simple name or a compound [FieldAccessExpr] chain.
     */
    fun replaceNameExprWithTypeRef(ne: NameExpr, fqnOrSimple: String) {
        if ('.' in fqnOrSimple) {
            ne.replace(parseExprNode(fqnOrSimple))
        } else {
            ne.setName(fqnOrSimple)
        }
    }

    private val JAVA_LANG_COMMON_TYPES = setOf(
        "Object", "String", "Class", "System", "Math", "Enum", "Throwable", "Exception",
        "RuntimeException", "Error", "Integer", "Long", "Double", "Float", "Boolean", "Byte",
        "Short", "Character", "Void", "Number", "Comparable", "Iterable", "Runnable", "Thread",
        "StringBuilder", "StringBuffer", "Package", "Record", "Override", "Deprecated", "SuppressWarnings",
        "FunctionalInterface", "SafeVarargs", "AutoCloseable", "Cloneable", "Appendable", "CharSequence",
    )
}

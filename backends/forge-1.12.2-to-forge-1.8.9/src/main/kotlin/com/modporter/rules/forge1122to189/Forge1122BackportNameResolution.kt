package com.modporter.rules.forge1122to189

import com.modporter.core.pipeline.ProjectFileJournal
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.RuleRefusal
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.streams.toList

/**
 * Shared refusal taxonomy and lexical-scope target-name collision resolver for
 * Forge 1.12.2 -> Forge 1.8.9. Ensures rewritten type names never silently bind
 * to user locals, fields, nested types, same-package types, or conflicting imports.
 */
internal object Forge1122BackportNameResolution {
    enum class RefusalCategory {
        SHADOWED_OWNER,
        MISSING_TARGET_SDK,
        AMBIGUOUS_TARGET,
        NON_LOSSLESS_FEATURE,
        UNSUPPORTED_LOADER_API,
        EVALUATION_ORDER_UNSAFE,
    }

    fun refusal(
        ruleId: String,
        file: Path,
        line: Int,
        category: RefusalCategory,
        detail: String,
    ): RuleRefusal = RuleRefusal(ruleId, file, line, "[${category.name}] $detail")

    enum class TargetRefMode { USE_SIMPLE, USE_FQN, REFUSE }

    data class TargetRefPlan(
        val mode: TargetRefMode,
        val simpleName: String,
        val fqn: String,
        val category: RefusalCategory? = null,
        val reason: String? = null,
    ) {
        val refText: String get() = if (mode == TargetRefMode.USE_FQN) fqn else simpleName
    }

    class ProjectTypeIndex(
        val topLevelTypesByPackage: Map<String, Set<String>>,
        val topLevelFqns: Set<String>,
        val declaredMemberTypesByFqn: Map<String, Set<String>>,
    ) {
        companion object {
            fun fromUnits(units: Collection<CompilationUnit>): ProjectTypeIndex {
                val byPkg = linkedMapOf<String, LinkedHashSet<String>>()
                val allTop = linkedSetOf<String>()
                val memberTypes = linkedMapOf<String, LinkedHashSet<String>>()

                fun recordType(ownerFqn: String, td: TypeDeclaration<*>) {
                    val mTypes = memberTypes.getOrPut(ownerFqn) { linkedSetOf() }
                    for (member in td.members) {
                        if (member is TypeDeclaration<*>) {
                            mTypes += member.nameAsString
                            recordType("$ownerFqn.${member.nameAsString}", member)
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
                return ProjectTypeIndex(byPkg, allTop, memberTypes)
            }
        }
    }

    /**
     * Decide whether `targetFqn` can be referenced by simple name, must be fully qualified,
     * or must be refused at `node` inside `cu`.
     */
    fun planTargetTypeRef(
        cu: CompilationUnit,
        node: Node,
        targetFqn: String,
        projectIndex: ProjectTypeIndex?,
        replacingSourceFqn: String? = null,
    ): TargetRefPlan {
        val sourceFqn = targetFqn.replace('$', '.')
        val simpleName = sourceFqn.substringAfterLast('.')
        val pkg = cu.packageDeclaration.orElse(null)?.nameAsString ?: ""

        // 1. Check enclosing type declarations, member types, type parameters, and local classes
        val shadowedByType = hasLexicalTypeShadow(node, simpleName)
        // 2. Check same-package top-level types
        val samePkgTypes = projectIndex?.topLevelTypesByPackage?.get(pkg).orEmpty()
        val samePkgCollision = simpleName in samePkgTypes && "$pkg.$simpleName" != sourceFqn
        // 3. Check explicit single-type imports (ignoring the import currently being relocated)
        val explicitConflict = cu.imports.any { imp ->
            imp !== node &&
                !imp.isStatic && !imp.isAsterisk &&
                imp.nameAsString != sourceFqn &&
                imp.nameAsString != replacingSourceFqn &&
                imp.nameAsString.substringAfterLast('.') == simpleName
        }
        // 4. Check top-level type declarations in the same file
        val unitTypeConflict = cu.types.any { td ->
            td.nameAsString == simpleName && (if (pkg.isEmpty()) simpleName else "$pkg.$simpleName") != sourceFqn
        }

        // If the first package segment of `sourceFqn` (e.g. `net`) is shadowed by a lexical value/type,
        // even FQN cannot safely bind -> refuse with SHADOWED_OWNER.
        val rootSeg = sourceFqn.substringBefore('.')
        if (hasLexicalValueOrTypeName(node, rootSeg)) {
            return TargetRefPlan(
                mode = TargetRefMode.REFUSE,
                simpleName = simpleName,
                fqn = sourceFqn,
                category = RefusalCategory.SHADOWED_OWNER,
                reason = "Root package qualifier '$rootSeg' for '$sourceFqn' is shadowed in lexical scope",
            )
        }

        if (shadowedByType || samePkgCollision || explicitConflict || unitTypeConflict) {
            return TargetRefPlan(TargetRefMode.USE_FQN, simpleName, sourceFqn)
        }
        // For nested classes like `Block.SoundType` or `BiomeGenBase.SpawnListEntry`, qualify via outer or FQN
        if ('$' in targetFqn) {
            return TargetRefPlan(TargetRefMode.USE_FQN, simpleName, sourceFqn)
        }
        return TargetRefPlan(TargetRefMode.USE_SIMPLE, simpleName, sourceFqn)
    }

    fun hasLexicalTypeShadow(node: Node, simpleName: String): Boolean {
        var cur: Node? = node
        while (cur != null) {
            when (cur) {
                is ClassOrInterfaceDeclaration -> {
                    if (cur.nameAsString == simpleName) return true
                    if (cur.typeParameters.any { it.nameAsString == simpleName }) return true
                    if (cur.members.any { it is TypeDeclaration<*> && it.nameAsString == simpleName }) return true
                }
                is EnumDeclaration -> {
                    if (cur.nameAsString == simpleName) return true
                    if (cur.members.any { it is TypeDeclaration<*> && it.nameAsString == simpleName }) return true
                }
                is MethodDeclaration -> {
                    if (cur.typeParameters.any { it.nameAsString == simpleName }) return true
                }
                is ConstructorDeclaration -> {
                    if (cur.typeParameters.any { it.nameAsString == simpleName }) return true
                }
                is LocalClassDeclarationStmt -> {
                    if (cur.classDeclaration.nameAsString == simpleName) return true
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    fun hasLexicalValueOrTypeName(node: Node, name: String): Boolean {
        if (hasLexicalTypeShadow(node, name)) return true
        var cur: Node? = node
        while (cur != null) {
            when (cur) {
                is MethodDeclaration -> {
                    if (cur.parameters.any { it.nameAsString == name }) return true
                }
                is ConstructorDeclaration -> {
                    if (cur.parameters.any { it.nameAsString == name }) return true
                }
                is LambdaExpr -> {
                    if (cur.parameters.any { it.nameAsString == name }) return true
                }
                is CatchClause -> {
                    if (cur.parameter.nameAsString == name) return true
                }
                is ForEachStmt -> {
                    if (cur.variable.variables.any { it.nameAsString == name }) return true
                }
                is ForStmt -> {
                    for (init in cur.initialization) {
                        if (init is VariableDeclarationExpr && init.variables.any { it.nameAsString == name }) return true
                    }
                }
                is TypeDeclaration<*> -> {
                    if (cur.members.any { m -> m is FieldDeclaration && m.variables.any { it.nameAsString == name } }) {
                        return true
                    }
                }
            }
            val parent = cur.parentNode.orElse(null)
            if (parent != null) {
                for (sibling in parent.childNodes) {
                    if (sibling === cur) break
                    if (sibling is VariableDeclarationExpr && sibling.variables.any { it.nameAsString == name }) {
                        return true
                    }
                    if (sibling is LocalClassDeclarationStmt && sibling.classDeclaration.nameAsString == name) {
                        return true
                    }
                }
            }
            cur = parent
        }
        return false
    }

    fun isLocalParameterOrField(node: Node, name: String): Boolean {
        var cur: Node? = node
        while (cur != null) {
            when (cur) {
                is MethodDeclaration -> if (cur.parameters.any { it.nameAsString == name }) return true
                is ConstructorDeclaration -> if (cur.parameters.any { it.nameAsString == name }) return true
                is LambdaExpr -> if (cur.parameters.any { it.nameAsString == name }) return true
                is CatchClause -> if (cur.parameter.nameAsString == name) return true
                is ForEachStmt -> if (cur.variable.variables.any { it.nameAsString == name }) return true
                is ForStmt -> {
                    for (init in cur.initialization) {
                        if (init is VariableDeclarationExpr && init.variables.any { it.nameAsString == name }) return true
                    }
                }
                is TypeDeclaration<*> -> {
                    if (cur.members.any { m -> m is FieldDeclaration && m.variables.any { it.nameAsString == name } }) {
                        return true
                    }
                }
                is Parameter -> if (cur.nameAsString == name) return true
                is TypeParameter -> if (cur.nameAsString == name) return true
            }
            val parent = cur.parentNode.orElse(null)
            if (parent != null) {
                for (sibling in parent.childNodes) {
                    if (sibling === cur) break
                    if (sibling is VariableDeclarationExpr && sibling.variables.any { it.nameAsString == name }) {
                        return true
                    }
                }
            }
            cur = parent
        }
        return false
    }

    /**
     * Parses project Forge Access Transformer (`META-INF/<name>_at.cfg` / `accesstransformer.cfg`)
     * declarations so member rewrites can verify AT-widened visibility strictly without guessing.
     */
    class ProjectAccessTransformers private constructor(
        private val openedFields: Set<Pair<String, String>>,
        private val openedMethods: Set<Pair<String, String>>,
    ) {
        fun opensMethod(ownerBinary: String, methodName: String): Boolean =
            (ownerBinary to methodName) in openedMethods ||
                (ownerBinary to "*()") in openedMethods ||
                (ownerBinary to "*") in openedMethods

        fun opensField(ownerBinary: String, fieldName: String): Boolean =
            (ownerBinary to fieldName) in openedFields ||
                (ownerBinary to "*") in openedFields

        companion object {
            val EMPTY = ProjectAccessTransformers(emptySet(), emptySet())

            fun fromProject(
                projectDir: Path,
                staging: Forge1122BackportSdkContext.CrossPassStaging? = null,
                mappings: Forge1122BackportMappings = Forge1122BackportMappings.INSTANCE,
            ): ProjectAccessTransformers {
                val openedFields = hashSetOf<Pair<String, String>>()
                val openedMethods = hashSetOf<Pair<String, String>>()
                val roots = Forge1122BackportJavaLayout.resourceRoots(projectDir)
                val dirs = roots.flatMap { root -> listOf(root, ProjectFileJournal.child(root, "META-INF")) }
                    .filter { Files.isDirectory(it) }
                for (dir in dirs) {
                    val files = Files.list(dir).use { s ->
                        s.filter {
                            Files.isRegularFile(ProjectFileJournal.checked(it)) && (it.fileName.toString().endsWith("_at.cfg") || it.fileName.toString() == "accesstransformer.cfg")
                        }.toList()
                    }
                    for (file in files) {
                        val text = staging?.readUtf8(file) ?: Forge1122BackportJavaLayout.readUtf8(file)
                        for (raw in text.lineSequence()) {
                            val stripped = raw.substringBefore('#').trim()
                            if (stripped.isEmpty()) continue
                            val parts = stripped.split(Regex("\\s+"))
                            if (parts.size < 3) continue
                            val access = parts[0]
                            // Only `public` AT entries grant unconditional global visibility; `protected` requires caller subclass/package proof.
                            if (access != "public" && access != "public-f" && access != "public+f") continue
                            val owner = parts[1].replace('/', '.')
                            val rawMember = parts[2]
                            if (rawMember == "*") {
                                openedFields += owner to "*"
                                openedMethods += owner to "*"
                            } else if (rawMember == "*()") {
                                openedMethods += owner to "*()"
                            } else if ('(' in rawMember) {
                                val methodName = rawMember.substringBefore('(')
                                if (methodName.isNotEmpty()) {
                                    openedMethods += owner to methodName
                                    mappings.srgToMcpMethods[methodName]?.let { openedMethods += owner to it }
                                }
                            } else if (rawMember.isNotEmpty()) {
                                openedFields += owner to rawMember
                                openedMethods += owner to rawMember
                                mappings.srgToMcpFields[rawMember]?.let { openedFields += owner to it }
                                mappings.srgToMcpMethods[rawMember]?.let { openedMethods += owner to it }
                            }
                        }
                    }
                }
                return ProjectAccessTransformers(openedFields, openedMethods)
            }
        }
    }
}

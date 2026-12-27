package com.modporter.rules.neoforge1211tofabric1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserFieldDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserVariableDeclaration
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Two-phase AST + symbol-ownership pass converting Mojang-mapped `net.minecraft.*` classes,
 * nested types, inherited nested types, static nested receivers, methods, fields, `@Override`
 * declarations (classes + Java 21 records), annotation elements (e.g. `@GameTest(template=...)`),
 * Mixin `@Mixin(targets=...)`, `@Inject`/`@Redirect`/`@ModifyArg` `method` (string or array),
 * `@At(target=...)`, `@Slice`, `@Accessor`, `@Invoker`, `@Shadow` members, and NeoForge
 * vanilla-patch helpers (`BlockTags.create`, `BlockState.isFlammable`) to Yarn 1.21.1 names.
 */
internal class NeoForgeToFabricMappingsPass(
    private val sdk: NeoForgeToFabricSdkContext,
) : Pass {
    override val name = "NeoForge 1.21.1 Mojang -> Fabric 1.21.1 Yarn Mappings"
    override val order = 20

    override val registeredRuleIds = setOf(
        "neo2fabric.map.class",
        "neo2fabric.map.method",
        "neo2fabric.map.field",
        "neo2fabric.map.override",
        "neo2fabric.map.mixin-target",
        "neo2fabric.map.vanilla-patch-helper",
        "neo2fabric.map.refuse-missing-mixin-target",
        "neo2fabric.map.refuse-neoforge-extension",
        "neo2fabric.map.refuse-tab-order",
        "neo2fabric.map.refuse-loader-reflection",
        "neo2fabric.map.ambiguous",
    )

    override fun isApplicable(projectDir: Path): Boolean =
        sdk.isMigratedProject(projectDir) ||
            NeoForgeToFabricProjectLayout.isNeoForgeProject(projectDir) ||
            projectDir.toAbsolutePath().normalize().resolve("build.gradle").toFile().isFile

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "neoforge@1.21.1" &&
            context.target.platform == "fabric@1.21.1"

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private data class PlannedMethodRename(
        val node: MethodCallExpr,
        val owner: String,
        val oldName: String,
        val newName: String,
    )

    private data class PlannedFieldRename(
        val node: FieldAccessExpr,
        val owner: String,
        val oldName: String,
        val newName: String,
    )

    private data class PlannedMethodRefRename(
        val node: MethodReferenceExpr,
        val owner: String,
        val oldName: String,
        val newName: String,
    )

    private data class PlannedOverrideRename(
        val node: MethodDeclaration,
        val oldName: String,
        val newName: String,
    )

    private data class PlannedMixinStringRename(
        val node: StringLiteralExpr,
        val label: String,
        val oldVal: String,
        val newVal: String,
    )

    private data class PlannedImplicitMixinTarget(
        val ann: AnnotationExpr,
        val label: String,
        val oldName: String,
        val newVal: String,
    )

    private data class PlannedShadowFieldRename(
        val mixinType: TypeDeclaration<*>,
        val varDecl: VariableDeclarator,
        val oldName: String,
        val newName: String,
    )

    private data class PlannedShadowMethodRename(
        val mixinType: TypeDeclaration<*>,
        val methodDecl: MethodDeclaration,
        val oldName: String,
        val newName: String,
        val arity: Int,
    )

    private data class PlannedAnnotationPairRename(
        val pair: com.github.javaparser.ast.expr.MemberValuePair,
        val ownerAnn: String,
        val oldName: String,
        val newName: String,
    )

    private data class PlannedInheritedTypeRename(
        val node: ClassOrInterfaceType,
        val fullMoj: String,
        val newSimple: String,
        val yarnOuterFqn: String? = null,
    )

    private data class PlannedVanillaPatchRewrite(
        val call: MethodCallExpr,
        val kind: String, // "tag-create", "is-flammable", "block-sound-type", "blockstate-sound-type", "creative-tab-builder", "entity-builder-build", or "connection-send-payload"
        val registryKeyName: String = "",
    )

    private data class PlannedInheritedFieldRename(
        val node: NameExpr,
        val owner: String,
        val oldName: String,
        val newName: String,
    )

    private fun isMojangNs(fqn: String): Boolean =
        NeoForgeToFabricSdkContext.MappingTable.isMojangNamespace(fqn)

    // Follow the resolved declaration, never another variable with the same spelling.
    // Bound work even for circular references or exponentially expanding concatenations.
    private fun constantString(argument: Expression): String? {
        var remaining = 1024
        fun evaluate(expr: Expression, depth: Int): String? {
            if (depth > 64 || --remaining < 0) return null
            return when (expr) {
                is EnclosedExpr -> evaluate(expr.inner, depth + 1)
                is StringLiteralExpr -> expr.asString()
                is BinaryExpr -> {
                    if (expr.operator != BinaryExpr.Operator.PLUS) return null
                    val left = evaluate(expr.left, depth + 1) ?: return null
                    val right = evaluate(expr.right, depth + 1) ?: return null
                    if (left.length + right.length > 65535) return null
                    left + right
                }
                is NameExpr, is FieldAccessExpr -> {
                    val binding = runCatching {
                        if (expr is NameExpr) expr.resolve() else expr.asFieldAccessExpr().resolve()
                    }.getOrNull()
                    val variable = when (binding) {
                        is JavaParserVariableDeclaration -> binding.variableDeclarator
                        is JavaParserFieldDeclaration -> binding.variableDeclarator
                        else -> return null
                    }
                    val immutable = when (val parent = variable.parentNode.orElse(null)) {
                        is FieldDeclaration -> parent.isFinal
                        is VariableDeclarationExpr -> parent.isFinal
                        else -> false
                    }
                    if (!immutable || variable.typeAsString !in setOf("String", "java.lang.String")) return null
                    evaluate(variable.initializer.orElse(null) ?: return null, depth + 1)
                }
                else -> null
            }
        }
        return evaluate(argument, 0)
    }

    private val tagCreateHelperMap = mapOf(
        "net.minecraft.tags.BlockTags" to "BLOCK",
        "net.minecraft.tags.ItemTags" to "ITEM",
        "net.minecraft.tags.FluidTags" to "FLUID",
        "net.minecraft.tags.EntityTypeTags" to "ENTITY_TYPE",
    )

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = NeoForgeToFabricProjectLayout.inspect(root)
        val table = sdk.mappingTable
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        if (table.isEmpty) {
            notes.add(ReportNote("Mappings", "Mapping table empty (no paired --sdk-lock supplied with ProGuard + Intermediary + Yarn); skipped Mojang -> Yarn AST pass."))
            return PassResult(
                passName = name,
                changes = changes,
                notes = notes,
                refusals = refusals,
                acceptedMatches = accepted,
                registeredRuleIds = registeredRuleIds,
            )
        }

        val solver = sdk.createSourceSolver(info)
        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        if (solver != null) {
            parserCfg.setSymbolResolver(JavaSymbolSolver(solver))
        }
        val parser = JavaParser(parserCfg)
        val srcIndex = sdk.sourceIndex

        fun supertypes(fqn: String): List<String> = srcIndex?.supertypesOf(fqn).orEmpty()

        data class UserReturnType(val fqn: String, val typeArgFqns: List<String>)
        val parsedUnits = mutableListOf<Pair<Path, CompilationUnit>>()
        val userAccessorReturnTypes = linkedMapOf<Pair<String, String>, UserReturnType>()
        val userCustomPayloadTypes = linkedSetOf<String>()

        for (javaFile in sdk.effectiveJavaFiles(root, info.allJavaFiles)) {
            val text = sdk.readEffectiveText(root, javaFile) ?: continue
            val parseResult = parser.parse(text)
            if (!parseResult.isSuccessful || parseResult.result.isEmpty) {
                refusals.add(
                    RuleRefusal(
                        "neo2fabric.map.ambiguous",
                        javaFile,
                        1,
                        "Failed to parse Java file during Mojang -> Yarn mapping pass."
                    )
                )
                continue
            }
            val cu = parseResult.result.get()
            parsedUnits.add(javaFile to cu)

            val uPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val uExplicit = linkedMapOf<String, String>()
            val uWildcard = mutableListOf<String>()
            for (imp in cu.imports) {
                val f = imp.nameAsString
                if (!imp.isStatic && !imp.isAsterisk) uExplicit[f.substringAfterLast('.')] = f
                else if (!imp.isStatic && imp.isAsterisk && isMojangNs(f)) uWildcard.add(f)
            }
            val uLocal = cu.types.map { it.nameAsString }.toSet()
            fun resolveCit(cit: ClassOrInterfaceType): String? {
                val raw = cit.nameWithScope
                if (raw.contains('.')) {
                    if (isMojangNs(raw)) return raw
                    val head = raw.substringBefore('.')
                    val tail = raw.substringAfter('.')
                    uExplicit[head]?.let { return "$it.$tail" }
                    return raw
                }
                if (raw in uLocal) return if (uPkg.isEmpty()) raw else "$uPkg.$raw"
                uExplicit[raw]?.let { return it }
                for (wp in uWildcard) {
                    val c = "$wp.$raw"
                    if (table.mapClass(c) != null) return c
                }
                return if (uPkg.isEmpty()) raw else "$uPkg.$raw"
            }
            fun toUserReturnType(cit: ClassOrInterfaceType): UserReturnType? {
                val fqn = resolveCit(cit) ?: return null
                val args = cit.typeArguments.orElse(null)?.mapNotNull { t ->
                    val acit = when {
                        t.isClassOrInterfaceType -> t.asClassOrInterfaceType()
                        t.isWildcardType -> t.asWildcardType().extendedType.orElse(null) as? ClassOrInterfaceType
                        else -> null
                    }
                    acit?.let { resolveCit(it) }
                }.orEmpty()
                return UserReturnType(fqn, args)
            }
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val simple = td.nameAsString
                val ownerFqn = if (uPkg.isEmpty()) simple else "$uPkg.$simple"
                val implTypes = when (td) {
                    is ClassOrInterfaceDeclaration -> td.implementedTypes
                    is RecordDeclaration -> td.implementedTypes
                    else -> emptyList()
                }
                if (implTypes.any { resolveCit(it) == "net.minecraft.network.protocol.common.custom.CustomPacketPayload" || it.nameAsString == "CustomPacketPayload" }) {
                    userCustomPayloadTypes.add(ownerFqn)
                    userCustomPayloadTypes.add(simple)
                }
                if (td is RecordDeclaration) {
                    for (p in td.parameters) {
                        if (p.type.isClassOrInterfaceType) {
                            val urt = toUserReturnType(p.type.asClassOrInterfaceType()) ?: continue
                            userAccessorReturnTypes[ownerFqn to p.nameAsString] = urt
                            userAccessorReturnTypes.putIfAbsent(simple to p.nameAsString, urt)
                        }
                    }
                }
                for (md in td.methods) {
                    if (md.parameters.isEmpty() && md.type.isClassOrInterfaceType) {
                        val urt = toUserReturnType(md.type.asClassOrInterfaceType()) ?: continue
                        userAccessorReturnTypes[ownerFqn to md.nameAsString] = urt
                        userAccessorReturnTypes.putIfAbsent(simple to md.nameAsString, urt)
                    }
                }
            }
        }

        for ((javaFile, cu) in parsedUnits) {
            var fileChanged = false

            // Collect imports before mutating so lexical resolution stays accurate
            val explicitImports = linkedMapOf<String, String>()
            val wildcardMojangPackages = mutableListOf<String>()
            val allWildcardPackages = mutableListOf<String>()
            val staticImports = linkedMapOf<String, Pair<String, String>>()
            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                when {
                    !imp.isStatic && !imp.isAsterisk -> explicitImports[fqn.substringAfterLast('.')] = fqn
                    !imp.isStatic && imp.isAsterisk -> {
                        allWildcardPackages.add(fqn)
                        if (isMojangNs(fqn)) wildcardMojangPackages.add(fqn)
                    }
                    imp.isStatic && !imp.isAsterisk -> {
                        val owner = fqn.substringBeforeLast('.')
                        val member = fqn.substringAfterLast('.')
                        staticImports[member] = owner to member
                    }
                }
            }
            val pkgName = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val localTopLevelNames = cu.types.map { it.nameAsString }.toSet()

            fun resolveDeclaredTypeSimple(simple: String): String? {
                if (simple in localTopLevelNames) return if (pkgName.isEmpty()) simple else "$pkgName.$simple"
                explicitImports[simple]?.let { return it }
                for (wpkg in wildcardMojangPackages) {
                    val candidate = "$wpkg.$simple"
                    if (table.mapClass(candidate) != null) return candidate
                }
                return null
            }

            fun resolveAnyDeclaredTypeSimple(simple: String): String? {
                resolveDeclaredTypeSimple(simple)?.let { return it }
                for (wpkg in allWildcardPackages) {
                    val candidate = "$wpkg.$simple"
                    if (srcIndex?.hasClass(candidate) == true) return candidate
                    if (wpkg == "org.joml" && simple in setOf(
                            "Quaternionf", "Quaterniond", "Quaternionfc", "Quaterniondc",
                            "Matrix4f", "Matrix4fc", "Matrix3f", "Matrix3fc",
                            "Vector3f", "Vector3fc", "Vector3d", "Vector4f", "Vector2f", "AxisAngle4f"
                        )
                    ) return candidate
                    if (runCatching { Class.forName(candidate) }.isSuccess) return candidate
                }
                return null
            }

            fun isShadowedByValue(name: String, anchor: Node): Boolean {
                var cur: Node? = anchor.parentNode.orElse(null)
                while (true) {
                    val n = cur ?: break
                    when (n) {
                        is LambdaExpr -> if (n.parameters.any { it.nameAsString == name }) return true
                        is CallableDeclaration<*> -> if (n.parameters.any { it.nameAsString == name }) return true
                        is ForEachStmt -> if (n.variable.variables.any { it.nameAsString == name }) return true
                        is TypeDeclaration<*> -> {
                            for (m in n.members) {
                                if (m is FieldDeclaration && m.variables.any { it.nameAsString == name }) return true
                            }
                        }
                    }
                    val parent = n.parentNode.orElse(null)
                    if (n is com.github.javaparser.ast.stmt.BlockStmt) {
                        for (stmt in n.statements) {
                            if (stmt === anchor || stmt.findAll(Node::class.java).any { it === anchor }) break
                            if (stmt.isExpressionStmt) {
                                val expr = stmt.asExpressionStmt().expression
                                if (expr is VariableDeclarationExpr && expr.variables.any { it.nameAsString == name }) {
                                    return true
                                }
                            }
                        }
                    }
                    cur = parent
                }
                return false
            }

            fun resolveStaticTypeChain(expr: Expression): String? {
                return when (expr) {
                    is NameExpr -> {
                        if (isShadowedByValue(expr.nameAsString, expr)) return null
                        val candidate = resolveDeclaredTypeSimple(expr.nameAsString) ?: return null
                        if (isMojangNs(candidate) || table.mapClass(candidate) != null) candidate else null
                    }
                    is FieldAccessExpr -> {
                        val raw = expr.toString()
                        if (isMojangNs(raw) && table.mapClass(raw) != null) return raw
                        val outer = resolveStaticTypeChain(expr.scope) ?: return null
                        val nested = "$outer.${expr.nameAsString}"
                        if (table.mapClass(nested) != null) return nested
                        for (sup in supertypes(outer)) {
                            val supNested = "$sup.${expr.nameAsString}"
                            if (table.mapClass(supNested) != null) return supNested
                        }
                        null
                    }
                    else -> null
                }
            }

            fun resolveTypeFqn(type: ClassOrInterfaceType): String? {
                val full = type.nameWithScope
                if (full.contains('.')) {
                    if (isMojangNs(full)) return full
                    if (table.mapClass(full) != null) return full
                    val head = full.substringBefore('.')
                    val tail = full.substringAfter('.')
                    val headMoj = resolveDeclaredTypeSimple(head)
                    if (headMoj != null && isMojangNs(headMoj)) {
                        if (table.mapClass("$headMoj.$tail") != null) return "$headMoj.$tail"
                        for (sup in supertypes(headMoj)) {
                            if (table.mapClass("$sup.$tail") != null) return "$sup.$tail"
                        }
                        return "$headMoj.$tail"
                    }
                    return runCatching { type.resolve().describe() }.getOrNull()?.substringBefore('<')
                }
                return resolveDeclaredTypeSimple(full)
                    ?: runCatching { type.resolve().describe() }.getOrNull()?.substringBefore('<')
            }

            fun directParentMojangTypes(td: TypeDeclaration<*>): List<String> {
                val parentTypes: List<ClassOrInterfaceType> = when (td) {
                    is ClassOrInterfaceDeclaration -> td.extendedTypes + td.implementedTypes
                    is RecordDeclaration -> td.implementedTypes.toList()
                    is com.github.javaparser.ast.body.EnumDeclaration -> td.implementedTypes.toList()
                    else -> emptyList()
                }
                return parentTypes.mapNotNull { resolveTypeFqn(it) }.filter { isMojangNs(it) }
            }

            fun enclosingMojangSupertypes(node: Node): List<String> {
                var cur: Node? = node.parentNode.orElse(null)
                while (true) {
                    val n = cur ?: break
                    if (n is ObjectCreationExpr && n.anonymousClassBody.isPresent) {
                        val baseMoj = resolveTypeFqn(n.type)?.takeIf(::isMojangNs)
                        if (baseMoj != null) {
                            return (listOf(baseMoj) + supertypes(baseMoj)).distinct()
                        }
                    }
                    if (n is TypeDeclaration<*>) {
                        val direct = directParentMojangTypes(n)
                        if (direct.isNotEmpty()) {
                            return direct.flatMap { listOf(it) + supertypes(it) }.distinct()
                        }
                    }
                    cur = n.parentNode.orElse(null)
                }
                return emptyList()
            }

            fun findDeclaredTypeOfVar(varName: String, anchor: Node): ClassOrInterfaceType? {
                var cur: Node? = anchor.parentNode.orElse(null)
                while (true) {
                    val n = cur ?: break
                    when (n) {
                        is CallableDeclaration<*> -> {
                            n.parameters.firstOrNull { it.nameAsString == varName }?.type
                                ?.let { if (it.isClassOrInterfaceType) return it.asClassOrInterfaceType() }
                        }
                        is ForEachStmt -> {
                            n.variable.variables.firstOrNull { it.nameAsString == varName }?.type
                                ?.let { if (it.isClassOrInterfaceType) return it.asClassOrInterfaceType() }
                        }
                        is com.github.javaparser.ast.stmt.IfStmt -> {
                            if (n.thenStmt === anchor || n.thenStmt.findAll(Node::class.java).any { it === anchor }) {
                                for (ioe in n.condition.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java)) {
                                    val pat = ioe.pattern.orElse(null) as? com.github.javaparser.ast.expr.TypePatternExpr ?: continue
                                    if (pat.nameAsString == varName && pat.type.isClassOrInterfaceType) {
                                        return pat.type.asClassOrInterfaceType()
                                    }
                                }
                            }
                        }
                        is com.github.javaparser.ast.expr.BinaryExpr -> {
                            if (n.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.AND &&
                                (n.right === anchor || n.right.findAll(Node::class.java).any { it === anchor })
                            ) {
                                for (ioe in n.left.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java)) {
                                    val pat = ioe.pattern.orElse(null) as? com.github.javaparser.ast.expr.TypePatternExpr ?: continue
                                    if (pat.nameAsString == varName && pat.type.isClassOrInterfaceType) {
                                        return pat.type.asClassOrInterfaceType()
                                    }
                                }
                            }
                        }
                        is com.github.javaparser.ast.stmt.BlockStmt -> {
                            for (stmt in n.statements) {
                                if (stmt === anchor || stmt.findAll(Node::class.java).any { it === anchor }) break
                                if (stmt is com.github.javaparser.ast.stmt.IfStmt && stmt.elseStmt.isEmpty) {
                                    val cond = stmt.condition
                                    if (cond is com.github.javaparser.ast.expr.UnaryExpr &&
                                        cond.operator == com.github.javaparser.ast.expr.UnaryExpr.Operator.LOGICAL_COMPLEMENT
                                    ) {
                                        for (ioe in cond.expression.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java)) {
                                            val pat = ioe.pattern.orElse(null) as? com.github.javaparser.ast.expr.TypePatternExpr ?: continue
                                            if (pat.nameAsString == varName && pat.type.isClassOrInterfaceType) {
                                                return pat.type.asClassOrInterfaceType()
                                            }
                                        }
                                    }
                                }
                                if (stmt.isExpressionStmt) {
                                    val vde = stmt.asExpressionStmt().expression as? VariableDeclarationExpr ?: continue
                                    val vd = vde.variables.firstOrNull { it.nameAsString == varName } ?: continue
                                    if (vd.type.isClassOrInterfaceType) return vd.type.asClassOrInterfaceType()
                                }
                            }
                        }
                        is TypeDeclaration<*> -> {
                            for (m in n.members) {
                                if (m is FieldDeclaration) {
                                    val vd = m.variables.firstOrNull { it.nameAsString == varName } ?: continue
                                    if (vd.type.isClassOrInterfaceType) return vd.type.asClassOrInterfaceType()
                                }
                            }
                        }
                    }
                    cur = n.parentNode.orElse(null)
                }
                return null
            }

            fun resolveUserExprFqn(expr: Expression?): String? {
                if (expr == null) return null
                val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
                if (resolved != null && resolved.isReferenceType) {
                    return resolved.asReferenceType().qualifiedName
                }
                return when (expr) {
                    is NameExpr -> findDeclaredTypeOfVar(expr.nameAsString, expr)?.let { cit ->
                        resolveTypeFqn(cit) ?: if (pkgName.isEmpty()) cit.nameAsString else "$pkgName.${cit.nameAsString}"
                    }
                    is FieldAccessExpr -> if (expr.scope is ThisExpr) {
                        findDeclaredTypeOfVar(expr.nameAsString, expr)?.let { cit ->
                            resolveTypeFqn(cit) ?: if (pkgName.isEmpty()) cit.nameAsString else "$pkgName.${cit.nameAsString}"
                        }
                    } else null
                    is ThisExpr -> {
                        var cur: Node? = expr.parentNode.orElse(null)
                        while (cur != null && cur !is TypeDeclaration<*>) cur = cur?.parentNode?.orElse(null)
                        (cur as? TypeDeclaration<*>)?.nameAsString?.let { if (pkgName.isEmpty()) it else "$pkgName.$it" }
                    }
                    is MethodCallExpr -> if (expr.arguments.isEmpty()) {
                        val sc = resolveUserExprFqn(expr.scope.orElse(null))
                        if (sc != null) {
                            (userAccessorReturnTypes[sc to expr.nameAsString]
                                ?: userAccessorReturnTypes[sc.substringAfterLast('.') to expr.nameAsString])?.fqn
                        } else null
                    } else null
                    else -> null
                }
            }

            fun resolveUntypedLambdaParamMojangType(ne: NameExpr): String? {
                val pName = ne.nameAsString
                var cur: Node? = ne.parentNode.orElse(null)
                var enclosingLambda: LambdaExpr? = null
                while (true) {
                    val n = cur ?: break
                    if (n is LambdaExpr && n.parameters.any { it.nameAsString == pName && it.type.isUnknownType }) {
                        enclosingLambda = n
                        break
                    }
                    cur = n.parentNode.orElse(null)
                }
                val lambda = enclosingLambda ?: return null
                val parentCall = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
                // Walk back through stream/filter/distinct/sorted wrappers to the underlying collection/Optional
                var srcExpr: Expression? = parentCall.scope.orElse(null)
                while (srcExpr is MethodCallExpr && srcExpr.nameAsString in setOf("stream", "parallelStream", "filter", "distinct", "sorted", "limit", "skip", "peek")) {
                    srcExpr = srcExpr.scope.orElse(null)
                }
                val colExpr = srcExpr ?: return null
                if (colExpr is MethodCallExpr && colExpr.arguments.isEmpty()) {
                    val scFqn = resolveUserExprFqn(colExpr.scope.orElse(null))
                    if (scFqn != null) {
                        val urt = userAccessorReturnTypes[scFqn to colExpr.nameAsString]
                            ?: userAccessorReturnTypes[scFqn.substringAfterLast('.') to colExpr.nameAsString]
                        if (urt != null && urt.typeArgFqns.size == 1 && isMojangNs(urt.typeArgFqns[0])) {
                            return urt.typeArgFqns[0]
                        }
                    }
                }
                val colType: ClassOrInterfaceType? = when (colExpr) {
                    is NameExpr -> findDeclaredTypeOfVar(colExpr.nameAsString, colExpr)
                    is FieldAccessExpr -> if (colExpr.scope is ThisExpr) findDeclaredTypeOfVar(colExpr.nameAsString, colExpr) else null
                    else -> null
                }
                if (colType != null) {
                    val typeArgs = colType.typeArguments.orElse(null)
                    if (typeArgs != null && typeArgs.size == 1) {
                        val argType = typeArgs[0]
                        val cit = when {
                            argType.isClassOrInterfaceType -> argType.asClassOrInterfaceType()
                            argType.isWildcardType -> argType.asWildcardType().extendedType.orElse(null)?.let { it as? ClassOrInterfaceType }
                            else -> null
                        }
                        val fqn = cit?.let { resolveTypeFqn(it) }
                        if (fqn != null && isMojangNs(fqn)) return fqn
                    }
                }
                return null
            }

            // The patched no-arg overload is absent from vanilla mapping jars. Prove
            // the static import independently, checking every enclosing Java type.
            val tabOwner = "net.minecraft.world.item.CreativeModeTab"
            val builderImports = cu.imports.filter { it.isStatic && (it.isAsterisk || it.name.identifier == "builder") }
            val tabImports = builderImports.filter {
                it.nameAsString == if (it.isAsterisk) tabOwner else "$tabOwner.builder"
            }
            val tabCalls = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
            val localBuilders = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
            val builderValues = Collections.newSetFromMap(IdentityHashMap<Expression, Boolean>())
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "builder") continue
                val scope = call.scope.orElse(null)
                val imported = scope == null && tabImports.isNotEmpty()
                val qualified = scope != null && resolveStaticTypeChain(scope) == tabOwner
                if (!imported && !qualified) continue
                val declaration = runCatching { call.resolve() }.getOrNull()
                val owner = declaration?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() }
                val enclosing = call.findAncestor(TypeDeclaration::class.java).orElse(null)
                val own = enclosing?.methods?.filter { it.nameAsString == "builder" }.orEmpty()
                if ((owner != null && owner != tabOwner) ||
                    (imported && own.singleOrNull()?.parameters?.isEmpty() == true && call.arguments.isEmpty())
                ) {
                    // Do not let the general static-import mapping pass reclaim this call.
                    localBuilders.add(call)
                    continue
                }
                val plainImport = enclosing is ClassOrInterfaceDeclaration &&
                    enclosing.parentNode.orElse(null) is CompilationUnit && enclosing.extendedTypes.isEmpty() &&
                    enclosing.implementedTypes.isEmpty() && own.isEmpty() &&
                    call.findAncestor(ObjectCreationExpr::class.java).isEmpty
                if (call.arguments.isNotEmpty() || call.typeArguments.isPresent ||
                    (declaration != null && (owner != tabOwner || !declaration.isStatic || declaration.numberOfParams != 0)) ||
                    (imported && (builderImports.size != 1 || (!plainImport && owner != tabOwner) ||
                        isShadowedByValue("net", call) || "net" in explicitImports || "net" in localTopLevelNames)) ||
                    (qualified && owner == null && cu.findAll(TypeDeclaration::class.java).any { it.nameAsString == "CreativeModeTab" }) ||
                    table.mapClass(tabOwner) != "net.minecraft.item.ItemGroup"
                ) {
                    refusals.add(RuleRefusal("neo2fabric.map.ambiguous", javaFile, call.begin.map { it.line }.orElse(1),
                        "Cannot prove the unique static CreativeModeTab.builder() binding."))
                    continue
                }
                tabCalls.add(call)
                checkBuilderUses(call, builderValues, javaFile, refusals)
            }
            val singleTabImports = tabImports.filterNot { it.isAsterisk }
            for (imp in singleTabImports) {
                if (imp.comment.isPresent || imp.allContainedComments.isNotEmpty()) {
                    refusals.add(RuleRefusal("neo2fabric.map.ambiguous", javaFile, imp.begin.map { it.line }.orElse(1),
                        "Cannot remove a commented creative tab builder import."))
                }
            }
            for (ref in cu.findAll(MethodReferenceExpr::class.java)) {
                if (ref.identifier != "builder") continue
                val name = ref.scope.toString()
                if (name == tabOwner || resolveDeclaredTypeSimple(name) == tabOwner ||
                    runCatching { ref.resolve().declaringType().qualifiedName }.getOrNull() == tabOwner
                ) {
                    refusals.add(RuleRefusal("neo2fabric.map.refuse-tab-order", javaFile, ref.begin.map { it.line }.orElse(1),
                        "Cannot verify ordering uses of a creative tab builder method reference."))
                }
            }

            fun resolveMojangOwners(expr: Expression?): List<String> {
                if (expr == null) return emptyList()
                if (expr in builderValues) return listOf("$tabOwner.Builder")
                resolveStaticTypeChain(expr)?.let { chain ->
                    if (isMojangNs(chain)) return listOf(chain)
                }
                val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
                if (resolved != null && resolved.isReferenceType) {
                    val ref = resolved.asReferenceType()
                    val qname = ref.qualifiedName
                    if (isMojangNs(qname)) return listOf(qname)
                    // Mod subclass extending/implementing Mojang class (e.g. GlowCrystal extends BaseEntityBlock)
                    val mcAncestors = runCatching {
                        ref.allAncestors.map { it.qualifiedName }.filter { isMojangNs(it) }.distinct()
                    }.getOrDefault(emptyList())
                    if (mcAncestors.isNotEmpty()) return mcAncestors
                }
                if (expr is NameExpr) {
                    resolveUntypedLambdaParamMojangType(expr)?.let { return listOf(it) }
                    findDeclaredTypeOfVar(expr.nameAsString, expr)
                        ?.let { resolveTypeFqn(it) }
                        ?.takeIf { isMojangNs(it) }
                        ?.let { return listOf(it) }
                }
                if (expr is MethodCallExpr) {
                    // Return-type chaining fallback for fluent builders when generic type inference fails
                    val scOwners = resolveMojangOwners(expr.scope.orElse(null))
                    val scOwner = scOwners.firstOrNull()
                    if (scOwner != null && isMojangNs(scOwner)) {
                        val supers = (scOwners.drop(1) + scOwners.flatMap { supertypes(it) }).distinct()
                        val mapped = table.resolveUniqueMethod(scOwner, expr.nameAsString, expr.arguments.size, supers)
                        val retType = mapped?.let { NeoForgeToFabricSdkContext.MappingTable.descriptorReturnType(it.mojangDesc) }
                        if (retType != null && isMojangNs(retType)) return listOf(retType)
                    }
                    // User RecordDeclaration component or 0-arg method returning a Mojang type (e.g. config.baseRadius())
                    if (expr.arguments.isEmpty()) {
                        val userSc = if (expr.scope.isPresent) {
                            resolveUserExprFqn(expr.scope.get())
                        } else {
                            var cur: Node? = expr.parentNode.orElse(null)
                            while (cur != null && cur !is TypeDeclaration<*>) cur = cur?.parentNode?.orElse(null)
                            (cur as? TypeDeclaration<*>)?.nameAsString?.let { if (pkgName.isEmpty()) it else "$pkgName.$it" }
                        }
                        if (userSc != null) {
                            val urt = userAccessorReturnTypes[userSc to expr.nameAsString]
                                ?: userAccessorReturnTypes[userSc.substringAfterLast('.') to expr.nameAsString]
                            if (urt != null && isMojangNs(urt.fqn)) return listOf(urt.fqn)
                        }
                    }
                }
                if (expr is FieldAccessExpr) {
                    val scOwners = resolveMojangOwners(expr.scope)
                    val scOwner = scOwners.firstOrNull()
                    if (scOwner != null && isMojangNs(scOwner)) {
                        val supers = (scOwners.drop(1) + scOwners.flatMap { supertypes(it) }).distinct()
                        val mapped = table.resolveUniqueField(scOwner, expr.nameAsString, supers)
                        val desc = mapped?.mojangDesc
                        if (desc != null && desc.startsWith("L") && desc.endsWith(";")) {
                            val fqn = desc.substring(1, desc.length - 1).replace('/', '.').replace('$', '.')
                            if (isMojangNs(fqn)) return listOf(fqn)
                        }
                    }
                }
                if (expr is ObjectCreationExpr) {
                    val fqn = resolveTypeFqn(expr.type)
                    if (fqn != null && isMojangNs(fqn)) return listOf(fqn)
                }
                if (expr is ThisExpr || expr is SuperExpr) {
                    return enclosingMojangSupertypes(expr)
                }
                return emptyList()
            }

            fun resolveExprOwner(expr: Expression?): String? = resolveMojangOwners(expr).firstOrNull()

            fun resolveAnyExprFqn(expr: Expression): String? {
                resolveExprOwner(expr)?.let { return it }
                val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
                if (resolved != null) {
                    if (resolved.isReferenceType) return resolved.asReferenceType().qualifiedName
                    if (resolved.isPrimitive) return resolved.asPrimitive().describe()
                }
                return when (expr) {
                    is NameExpr -> findDeclaredTypeOfVar(expr.nameAsString, expr)?.let { cit ->
                        resolveTypeFqn(cit) ?: resolveAnyDeclaredTypeSimple(cit.nameAsString) ?: cit.nameWithScope
                    }
                    is ObjectCreationExpr -> resolveTypeFqn(expr.type)
                        ?: resolveAnyDeclaredTypeSimple(expr.type.nameAsString)
                        ?: expr.type.nameWithScope
                    is MethodCallExpr -> {
                        val sc = expr.scope.orElse(null) ?: return null
                        val scOwners = resolveMojangOwners(sc)
                        val scMoj = scOwners.firstOrNull()
                        if (scMoj != null) {
                            val supers = (scOwners.drop(1) + scOwners.flatMap { supertypes(it) }).distinct()
                            val mapped = table.resolveUniqueMethod(scMoj, expr.nameAsString, expr.arguments.size, supers)
                            mapped?.let { NeoForgeToFabricSdkContext.MappingTable.descriptorReturnType(it.mojangDesc) }
                        } else {
                            val scAny = resolveAnyExprFqn(sc)
                            when {
                                scAny == "org.joml.Quaternionf" && expr.nameAsString in setOf(
                                    "rotateX", "rotateY", "rotateZ", "rotateXYZ", "rotateYXZ",
                                    "rotateAxis", "mul", "normalize", "conjugate", "invert",
                                    "slerp", "nlerp", "rotationX", "rotationY", "rotationZ",
                                    "rotationXYZ", "rotationAxis"
                                ) -> "org.joml.Quaternionf"
                                scAny == "org.joml.Matrix4f" && expr.nameAsString in setOf(
                                    "mul", "translate", "rotate", "scale", "identity", "invert", "transpose"
                                ) -> "org.joml.Matrix4f"
                                else -> null
                            }
                        }
                    }
                    else -> null
                }
            }

            // =========================================================================
            // PHASE 1: READ-ONLY ANALYSIS ON PRISTINE MOJANG AST
            // =========================================================================

            val plannedMethods = mutableListOf<PlannedMethodRename>()
            val plannedVanillaPatches = mutableListOf<PlannedVanillaPatchRewrite>()
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                val oldName = call.nameAsString
                val scopeExpr = call.scope.orElse(null)
                // Detect NeoForge vanilla-patched static tag helpers: BlockTags.create(id) / ItemTags.create(id)
                if (oldName == "create" && call.arguments.size == 1 && scopeExpr != null) {
                    val staticOwner = resolveStaticTypeChain(scopeExpr)
                    val regKey = staticOwner?.let { tagCreateHelperMap[it] }
                    if (regKey != null) {
                        plannedVanillaPatches.add(PlannedVanillaPatchRewrite(call, "tag-create", regKey))
                        continue
                    }
                }
                // Detect NeoForge IBlockStateExtension.isFlammable(BlockGetter, BlockPos, Direction)
                if (oldName == "isFlammable" && call.arguments.size == 3 && scopeExpr != null) {
                    val scOwner = resolveExprOwner(scopeExpr)
                    if (scOwner == "net.minecraft.world.level.block.state.BlockState") {
                        plannedVanillaPatches.add(PlannedVanillaPatchRewrite(call, "is-flammable"))
                        continue
                    }
                }
                // Detect NeoForge IBlockExtension.getSoundType(BlockState, LevelReader, BlockPos, Entity)
                if (oldName == "getSoundType" && call.arguments.size == 4 && scopeExpr != null) {
                    val owners = resolveMojangOwners(scopeExpr)
                    val allBlockOwners = owners + owners.flatMap { supertypes(it) }
                    if ("net.minecraft.world.level.block.Block" in allBlockOwners ||
                        "net.minecraft.world.level.block.state.BlockBehaviour" in allBlockOwners
                    ) {
                        plannedVanillaPatches.add(PlannedVanillaPatchRewrite(call, "block-sound-type"))
                        continue
                    }
                }
                // Detect NeoForge IBlockStateExtension.getSoundType(LevelReader, BlockPos, Entity)
                if (oldName == "getSoundType" && call.arguments.size == 3 && scopeExpr != null) {
                    val owners = resolveMojangOwners(scopeExpr)
                    val allStateOwners = owners + owners.flatMap { supertypes(it) }
                    if ("net.minecraft.world.level.block.state.BlockState" in allStateOwners ||
                        "net.minecraft.world.level.block.state.BlockBehaviour\$BlockStateBase" in allStateOwners
                    ) {
                        plannedVanillaPatches.add(PlannedVanillaPatchRewrite(call, "blockstate-sound-type"))
                        continue
                    }
                }
                // Detect NeoForge CreativeModeTab.builder() -> FabricItemGroup.builder()
                if (call in localBuilders) continue
                if (call in tabCalls) {
                    plannedVanillaPatches.add(PlannedVanillaPatchRewrite(call, "creative-tab-builder"))
                    continue
                }
                // Detect EntityType.Builder.build(String id) -> build() (0-arg FabricEntityType.Builder.build)
                // Avoids spurious vanilla DFU `[main/ERROR]: No data fixer registered for <id>` on Fabric
                if (oldName == "build" && call.arguments.size == 1 && scopeExpr != null) {
                    val scOwner = resolveExprOwner(scopeExpr)
                    if (scOwner == "net.minecraft.world.entity.EntityType.Builder" || scOwner == "net.minecraft.world.entity.EntityType\$Builder") {
                        plannedVanillaPatches.add(PlannedVanillaPatchRewrite(call, "entity-builder-build"))
                        continue
                    }
                }
                // Detect NeoForge ServerCommonPacketListenerImpl.send(CustomPacketPayload) -> sendPacket(new CustomPayloadS2CPacket(payload))
                if (oldName == "send" && call.arguments.size == 1 && scopeExpr != null) {
                    val scOwner = resolveExprOwner(scopeExpr)
                    if (scOwner == "net.minecraft.server.network.ServerGamePacketListenerImpl" ||
                        scOwner == "net.minecraft.server.network.ServerCommonPacketListenerImpl"
                    ) {
                        val arg0 = call.arguments[0]
                        val argFqn = resolveAnyExprFqn(arg0)
                        val argSimple = argFqn?.substringAfterLast('.')
                            ?: (arg0 as? FieldAccessExpr)?.scope?.toString()?.substringAfterLast('.')
                            ?: (arg0 as? ObjectCreationExpr)?.type?.nameAsString
                        val isCustomPayload = (argFqn != null && (argFqn in userCustomPayloadTypes || argFqn == "net.minecraft.network.protocol.common.custom.CustomPacketPayload" || "net.minecraft.network.protocol.common.custom.CustomPacketPayload" in supertypes(argFqn))) ||
                            (argSimple != null && argSimple in userCustomPayloadTypes)
                        if (isCustomPayload) {
                            plannedVanillaPatches.add(PlannedVanillaPatchRewrite(call, "connection-send-payload"))
                            continue
                        }
                    }
                }
                // A food component lookup would discard NeoForge's stack- and eater-specific hook.
                if ((oldName == "onItemUseFirst" || oldName == "getFoodProperties") &&
                    call.arguments.size == 1 && scopeExpr != null
                ) {
                    val scOwner = resolveExprOwner(scopeExpr)
                    if (scOwner == "net.minecraft.world.item.ItemStack") {
                        val line = call.begin.map { it.line }.orElse(1)
                        refusals.add(
                            RuleRefusal(
                                "neo2fabric.map.refuse-neoforge-extension",
                                javaFile,
                                line,
                                "[UNSUPPORTED_LOADER_API] NeoForge IItemStackExtension.$oldName has no lossless equivalent on Fabric ItemStack."
                            )
                        )
                        continue
                    }
                }
                // Refuse NeoForge-exclusive IBlockExtension/IBlockStateExtension.onDestroyedByPlayer(...)
                if (oldName == "onDestroyedByPlayer" && (call.arguments.size == 5 || call.arguments.size == 6)) {
                    val scOwner = resolveExprOwner(scopeExpr)
                    val scAll = if (scOwner != null) listOf(scOwner) + supertypes(scOwner) else emptyList()
                    if (scOwner == "net.minecraft.world.level.block.state.BlockState" ||
                        "net.minecraft.world.level.block.Block" in scAll ||
                        "net.minecraft.world.level.block.state.BlockBehaviour" in scAll
                    ) {
                        val line = call.begin.map { it.line }.orElse(1)
                        refusals.add(
                            RuleRefusal(
                                "neo2fabric.map.refuse-neoforge-extension",
                                javaFile,
                                line,
                                "[UNSUPPORTED_LOADER_API] NeoForge IBlockExtension.onDestroyedByPlayer has no lossless equivalent on Fabric Block/BlockState."
                            )
                        )
                        continue
                    }
                }

                val resolvedDecl = runCatching { call.resolve() }.getOrNull()
                // Reflection survives import validation. Only inspect the JDK owner, including
                // the Module overload whose class name is the second argument.
                if (oldName == "forName" && call.arguments.size in 1..3) {
                    val owner = resolvedDecl?.declaringType()?.qualifiedName
                    val classScope = scopeExpr?.toString()
                    val classReference = owner == null && when (classScope) {
                        "java.lang.Class" -> !isShadowedByValue("java", call)
                        "Class" -> !isShadowedByValue("Class", call) &&
                            resolveDeclaredTypeSimple("Class") in setOf(null, "java.lang.Class") &&
                            cu.findAll(TypeDeclaration::class.java).none { it.nameAsString == "Class" }
                        null -> staticImports[oldName]?.first == "java.lang.Class"
                        else -> false
                    }
                    if (owner == "java.lang.Class" || classReference) {
                        val nameArg = call.arguments[if (call.arguments.size == 2) 1 else 0]
                        val binaryName = constantString(nameArg)
                        val component = if (binaryName?.startsWith('[') == true) {
                            binaryName.trimStart('[').removePrefix("L")
                        } else binaryName
                        if (component == null || component.startsWith("net.neoforged.") || component.startsWith("cpw.mods.")) {
                            refusals.add(RuleRefusal(
                                "neo2fabric.map.refuse-loader-reflection", javaFile, call.begin.map { it.line }.orElse(1),
                                "[UNSUPPORTED_LOADER_API] Cannot verify Class.forName lookup of '${binaryName ?: nameArg}' on Fabric."
                            ))
                            continue
                        }
                    }
                }
                val paramTypeFqns = resolvedDecl?.let { rd ->
                    runCatching {
                        (0 until rd.numberOfParams).map { idx -> rd.getParam(idx).type.erasure().describe().substringBefore('<') }
                    }.getOrNull()
                } ?: if (call.arguments.isNotEmpty()) {
                    val inferred = call.arguments.map { arg -> resolveAnyExprFqn(arg) }
                    if (inferred.all { it != null }) inferred.filterNotNull() else null
                } else null
                val ownerList = resolveMojangOwners(scopeExpr).ifEmpty {
                    val declOwner = resolvedDecl?.declaringType()?.qualifiedName
                    when {
                        declOwner != null && isMojangNs(declOwner) -> listOf(declOwner)
                        call.scope.isEmpty && staticImports[oldName]?.first?.let(::isMojangNs) == true -> listOf(staticImports[oldName]!!.first)
                        call.scope.isEmpty -> enclosingMojangSupertypes(call)
                        else -> emptyList()
                    }
                }
                val owner = ownerList.firstOrNull() ?: continue
                if (!isMojangNs(owner)) continue
                val supers = (ownerList.drop(1) + ownerList.flatMap { supertypes(it) }).distinct()
                val mapped = table.resolveUniqueMethod(owner, oldName, call.arguments.size, supers, paramTypeFqns)
                    ?: continue
                if (srcIndex != null && sdk.targetIndex != null && !mapped.yarnName.startsWith("<")) {
                    val yarnOwnerInt = table.mapClassInternal(mapped.ownerMojang.replace('.', '/'))
                    if (yarnOwnerInt != null) {
                        val srcRank = srcIndex.methodVisibilityRank(mapped.ownerMojang, mapped.mojangName, mapped.mojangDesc)
                        val tgtRank = sdk.targetIndex?.methodVisibilityRank(yarnOwnerInt, mapped.yarnName, mapped.yarnDesc)
                        if (srcRank != null && tgtRank != null && srcRank > tgtRank) {
                            sdk.addAutoAccessWidenerEntry(root, "accessible\tmethod\t$yarnOwnerInt\t${mapped.yarnName}\t${mapped.yarnDesc}")
                        }
                    }
                }
                if (mapped.yarnName != oldName) {
                    plannedMethods.add(PlannedMethodRename(call, owner, oldName, mapped.yarnName))
                }
            }

            fun recordSdkWidenedField(mapped: NeoForgeToFabricSdkContext.MappedField) {
                val sIdx = srcIndex ?: return
                val tIdx = sdk.targetIndex ?: return
                val yarnOwnerInt = table.mapClassInternal(mapped.ownerMojang.replace('.', '/')) ?: return
                val sMods = sIdx.fieldModifiers(mapped.ownerMojang, mapped.mojangName, mapped.mojangDesc) ?: return
                val tMods = tIdx.fieldModifiers(yarnOwnerInt, mapped.yarnName, mapped.yarnDesc) ?: return
                val sRank = when {
                    javassist.Modifier.isPublic(sMods) -> 3
                    javassist.Modifier.isProtected(sMods) -> 2
                    javassist.Modifier.isPrivate(sMods) -> 0
                    else -> 1
                }
                val tRank = when {
                    javassist.Modifier.isPublic(tMods) -> 3
                    javassist.Modifier.isProtected(tMods) -> 2
                    javassist.Modifier.isPrivate(tMods) -> 0
                    else -> 1
                }
                if (sRank > tRank) {
                    sdk.addAutoAccessWidenerEntry(root, "accessible\tfield\t$yarnOwnerInt\t${mapped.yarnName}\t${mapped.yarnDesc}")
                }
                if (javassist.Modifier.isFinal(tMods) && !javassist.Modifier.isFinal(sMods)) {
                    sdk.addAutoAccessWidenerEntry(root, "mutable\tfield\t$yarnOwnerInt\t${mapped.yarnName}\t${mapped.yarnDesc}")
                }
            }

            val plannedFields = mutableListOf<PlannedFieldRename>()
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (resolveStaticTypeChain(fa) != null) continue
                val oldName = fa.nameAsString
                val owner = resolveExprOwner(fa.scope)
                    ?: (if (fa.scope is ThisExpr) enclosingMojangSupertypes(fa).firstOrNull() else null)
                    ?: runCatching { fa.resolve().asField().declaringType().qualifiedName }.getOrNull()
                    ?: continue
                if (!isMojangNs(owner)) continue
                val supers = if (fa.scope is ThisExpr) enclosingMojangSupertypes(fa) else supertypes(owner)
                val mapped = table.resolveUniqueField(owner, oldName, supers) ?: continue
                recordSdkWidenedField(mapped)
                if (mapped.yarnName != oldName) {
                    plannedFields.add(PlannedFieldRename(fa, owner, oldName, mapped.yarnName))
                }
            }

            val builtInRegistryElementTypes = mapOf(
                "BLOCK" to "net.minecraft.world.level.block.Block",
                "ITEM" to "net.minecraft.world.item.Item",
                "FLUID" to "net.minecraft.world.level.material.Fluid",
                "ENTITY_TYPE" to "net.minecraft.world.entity.EntityType",
                "BLOCK_ENTITY_TYPE" to "net.minecraft.world.level.block.entity.BlockEntityType",
                "MOB_EFFECT" to "net.minecraft.world.effect.MobEffect",
                "SOUND_EVENT" to "net.minecraft.sounds.SoundEvent",
                "PARTICLE_TYPE" to "net.minecraft.core.particles.ParticleType",
                "POTION" to "net.minecraft.world.item.alchemy.Potion",
                "VILLAGER_PROFESSION" to "net.minecraft.world.entity.npc.VillagerProfession",
                "MENU" to "net.minecraft.world.inventory.MenuType",
                "RECIPE_TYPE" to "net.minecraft.world.item.crafting.RecipeType",
                "RECIPE_SERIALIZER" to "net.minecraft.world.item.crafting.RecipeSerializer",
                "CREATIVE_MODE_TAB" to "net.minecraft.world.item.CreativeModeTab",
            )

            fun resolveMethodRefSingleArgMojangType(mref: MethodReferenceExpr): String? {
                val parentCall = mref.parentNode.orElse(null) as? MethodCallExpr ?: return null
                if (parentCall.nameAsString !in setOf("filter", "map", "flatMap", "ifPresent", "anyMatch", "allMatch", "noneMatch", "forEach", "peek")) {
                    return null
                }
                var srcExpr: Expression? = parentCall.scope.orElse(null)
                while (true) {
                    val curMc = srcExpr as? MethodCallExpr ?: break
                    if (curMc.nameAsString !in setOf("stream", "parallelStream", "filter", "distinct", "sorted", "limit", "skip", "peek")) break
                    srcExpr = curMc.scope.orElse(null)
                }
                val colExpr = srcExpr ?: return null
                // 1. JavaParser SymbolSolver generic type argument on Optional<T> / Stream<T> / Collection<T>
                val resolved = runCatching { colExpr.calculateResolvedType() }.getOrNull()
                if (resolved != null && resolved.isReferenceType) {
                    val tpVals = runCatching { resolved.asReferenceType().typeParametersValues() }.getOrNull()
                    if (tpVals != null && tpVals.size == 1) {
                        val tp = tpVals[0]
                        if (tp.isReferenceType) {
                            val qn = tp.asReferenceType().qualifiedName
                            if (isMojangNs(qn)) return qn
                        }
                    }
                }
                // 2. BuiltInRegistries.<REG>.getOptional(...) -> exact Mojang element type
                if (colExpr is MethodCallExpr && colExpr.nameAsString == "getOptional") {
                    val regScope = colExpr.scope.orElse(null) as? FieldAccessExpr
                    if (regScope != null && regScope.scope.toString().substringAfterLast('.') == "BuiltInRegistries") {
                        builtInRegistryElementTypes[regScope.nameAsString]?.let { return it }
                    }
                }
                // 3. Declared variable/field single generic type argument (e.g. Optional<Block> / List<TagKey<Block>>)
                val colType: ClassOrInterfaceType? = when (colExpr) {
                    is NameExpr -> findDeclaredTypeOfVar(colExpr.nameAsString, colExpr)
                    is FieldAccessExpr -> if (colExpr.scope is ThisExpr) findDeclaredTypeOfVar(colExpr.nameAsString, colExpr) else null
                    else -> null
                }
                val typeArgs = colType?.typeArguments?.orElse(null)
                if (typeArgs != null && typeArgs.size == 1) {
                    val argType = typeArgs[0]
                    val cit = when {
                        argType.isClassOrInterfaceType -> argType.asClassOrInterfaceType()
                        argType.isWildcardType -> argType.asWildcardType().extendedType.orElse(null) as? ClassOrInterfaceType
                        else -> null
                    }
                    val fqn = cit?.let { resolveTypeFqn(it) }
                    if (fqn != null && isMojangNs(fqn)) return fqn
                }
                return null
            }

            val plannedMethodRefs = mutableListOf<PlannedMethodRefRename>()
            for (mref in cu.findAll(MethodReferenceExpr::class.java)) {
                val oldName = mref.identifier
                val scopeExpr = mref.scope
                val owner = resolveExprOwner(scopeExpr)
                    ?: (scopeExpr as? com.github.javaparser.ast.expr.TypeExpr)?.type?.asString()?.takeIf { !it.contains('.') }?.let { varName ->
                        findDeclaredTypeOfVar(varName, mref)?.let { resolveTypeFqn(it) }
                    }
                    ?: continue
                if (!isMojangNs(owner)) continue
                val supers = supertypes(owner)
                var mapped = table.resolveUniqueMethod(owner, oldName, null, supers)
                if (mapped == null) {
                    val inferredArg = resolveMethodRefSingleArgMojangType(mref)
                    if (inferredArg != null) {
                        mapped = table.resolveUniqueMethod(owner, oldName, 1, supers, listOf(inferredArg))
                    }
                }
                if (mapped != null && mapped.yarnName != oldName) {
                    plannedMethodRefs.add(PlannedMethodRefRename(mref, owner, oldName, mapped.yarnName))
                }
            }

            val plannedInheritedFields = mutableListOf<PlannedInheritedFieldRename>()
            for (ne in cu.findAll(NameExpr::class.java)) {
                val oldName = ne.nameAsString
                if (oldName in localTopLevelNames || oldName in staticImports) continue
                if (isShadowedByValue(oldName, ne)) continue
                if (resolveDeclaredTypeSimple(oldName) != null) continue
                val supers = enclosingMojangSupertypes(ne)
                if (supers.isEmpty()) continue
                val mapped = table.resolveUniqueField(supers.first(), oldName, supers.drop(1)) ?: continue
                recordSdkWidenedField(mapped)
                if (mapped.yarnName != oldName) {
                    plannedInheritedFields.add(PlannedInheritedFieldRename(ne, supers.first(), oldName, mapped.yarnName))
                }
            }

            val plannedOverrides = mutableListOf<PlannedOverrideRename>()
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val parentFqns = directParentMojangTypes(td)
                if (parentFqns.isEmpty()) continue
                val allSupers = parentFqns.flatMap { listOf(it) + supertypes(it) }.distinct()
                for (method in td.methods) {
                    val hasOverrideAnn = method.annotations.any { it.nameAsString == "Override" }
                    if (!hasOverrideAnn && (method.isPrivate || method.isStatic)) continue
                    val oldName = method.nameAsString
                    if (oldName == "onDestroyedByPlayer" && method.parameters.size == 6 &&
                        ("net.minecraft.world.level.block.Block" in allSupers || "net.minecraft.world.level.block.state.BlockBehaviour" in allSupers)
                    ) {
                        val line = method.begin.map { it.line }.orElse(1)
                        refusals.add(
                            RuleRefusal(
                                "neo2fabric.map.refuse-neoforge-extension",
                                javaFile,
                                line,
                                "[UNSUPPORTED_LOADER_API] NeoForge IBlockExtension.onDestroyedByPlayer override in '${td.nameAsString}' has no lossless equivalent on Fabric Block."
                            )
                        )
                        continue
                    }
                    val paramTypeFqns = method.parameters.mapNotNull { p ->
                        val t = p.type
                        if (t.isClassOrInterfaceType) resolveTypeFqn(t.asClassOrInterfaceType())
                        else t.asString()
                    }.takeIf { it.size == method.parameters.size }
                    val mapped = allSupers.firstNotNullOfOrNull { sup ->
                        val cand = table.resolveUniqueMethod(sup, oldName, method.parameters.size, emptyList(), paramTypeFqns)
                        if (cand != null && !hasOverrideAnn) {
                            // For overrides omitting @Override, require exact parameter type match to avoid renaming unrelated overloads
                            if (paramTypeFqns == null) null
                            else if (NeoForgeToFabricSdkContext.MappingTable.descriptorParamTypes(cand.mojangDesc) == paramTypeFqns) cand
                            else null
                        } else cand
                    } ?: continue
                    if (mapped.yarnName != oldName) {
                        plannedOverrides.add(PlannedOverrideRename(method, oldName, mapped.yarnName))
                    }
                }
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                val anonBody = oce.anonymousClassBody.orElse(null) ?: continue
                val baseMoj = resolveTypeFqn(oce.type)?.takeIf(::isMojangNs) ?: continue
                val allSupers = (listOf(baseMoj) + supertypes(baseMoj)).distinct()
                for (member in anonBody) {
                    val method = member as? MethodDeclaration ?: continue
                    val hasOverrideAnn = method.annotations.any { it.nameAsString == "Override" }
                    if (!hasOverrideAnn && (method.isPrivate || method.isStatic)) continue
                    val oldName = method.nameAsString
                    if (oldName == "onDestroyedByPlayer" && method.parameters.size == 6 &&
                        ("net.minecraft.world.level.block.Block" in allSupers || "net.minecraft.world.level.block.state.BlockBehaviour" in allSupers)
                    ) {
                        val line = method.begin.map { it.line }.orElse(1)
                        refusals.add(
                            RuleRefusal(
                                "neo2fabric.map.refuse-neoforge-extension",
                                javaFile,
                                line,
                                "[UNSUPPORTED_LOADER_API] NeoForge IBlockExtension.onDestroyedByPlayer override in anonymous '${oce.type.nameAsString}' has no lossless equivalent on Fabric Block."
                            )
                        )
                        continue
                    }
                    val paramTypeFqns = method.parameters.mapNotNull { p ->
                        val t = p.type
                        if (t.isClassOrInterfaceType) resolveTypeFqn(t.asClassOrInterfaceType())
                        else t.asString()
                    }.takeIf { it.size == method.parameters.size }
                    val mapped = allSupers.firstNotNullOfOrNull { sup ->
                        val cand = table.resolveUniqueMethod(sup, oldName, method.parameters.size, emptyList(), paramTypeFqns)
                        if (cand != null && !hasOverrideAnn) {
                            if (paramTypeFqns == null) null
                            else if (NeoForgeToFabricSdkContext.MappingTable.descriptorParamTypes(cand.mojangDesc) == paramTypeFqns) cand
                            else null
                        } else cand
                    } ?: continue
                    if (mapped.yarnName != oldName) {
                        plannedOverrides.add(PlannedOverrideRename(method, oldName, mapped.yarnName))
                    }
                }
            }

            // Annotation parameter renaming for net.minecraft.* annotations (e.g. @GameTest(template = ...) -> templateName)
            val plannedAnnPairs = mutableListOf<PlannedAnnotationPairRename>()
            for (ann in cu.findAll(NormalAnnotationExpr::class.java)) {
                val annFqn = resolveDeclaredTypeSimple(ann.nameAsString) ?: continue
                if (!isMojangNs(annFqn)) continue
                for (pair in ann.pairs) {
                    val mapped = table.resolveUniqueMethod(annFqn, pair.nameAsString, 0) ?: continue
                    if (mapped.yarnName != pair.nameAsString) {
                        plannedAnnPairs.add(PlannedAnnotationPairRename(pair, annFqn, pair.nameAsString, mapped.yarnName))
                    }
                }
            }

            // Inherited nested Mojang types (e.g. bare `Properties` inside subclass of Block / BaseEntityBlock)
            val plannedInheritedTypes = mutableListOf<PlannedInheritedTypeRename>()
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.scope.isPresent) continue
                val simple = t.nameAsString
                if (simple in localTopLevelNames || simple in explicitImports || resolveDeclaredTypeSimple(simple) != null) continue
                val resolvedFqn = runCatching { t.resolve().describe() }.getOrNull()?.substringBefore('<') ?: continue
                if (!isMojangNs(resolvedFqn)) continue
                val yarnFqn = table.mapClass(resolvedFqn) ?: continue
                val newSimple = yarnFqn.substringAfterLast('.')
                val maybeOuter = yarnFqn.substringBeforeLast('.', "")
                val outerSimple = maybeOuter.substringAfterLast('.')
                val isNestedYarn = outerSimple.firstOrNull()?.isUpperCase() == true
                if (newSimple != simple || isNestedYarn) {
                    plannedInheritedTypes.add(PlannedInheritedTypeRename(t, resolvedFqn, newSimple, if (isNestedYarn) maybeOuter else null))
                }
            }

            // Mixin targets (@Mixin(targets=...), @Inject/@Redirect method, @At(target=...), @Accessor, @Invoker) + @Shadow
            val plannedMixinStrings = mutableListOf<PlannedMixinStringRename>()
            val plannedImplicitMixinTargets = mutableListOf<PlannedImplicitMixinTarget>()
            val plannedShadowFields = mutableListOf<PlannedShadowFieldRename>()
            val plannedShadowMethods = mutableListOf<PlannedShadowMethodRename>()
            collectMixinMappings(
                cu = cu,
                javaFile = javaFile,
                table = table,
                targetIndex = sdk.targetIndex,
                resolveTypeFqn = ::resolveTypeFqn,
                supertypes = ::supertypes,
                outStrings = plannedMixinStrings,
                outImplicitTargets = plannedImplicitMixinTargets,
                outShadowFields = plannedShadowFields,
                outShadowMethods = plannedShadowMethods,
                refusals = refusals,
            )

            // Collect static nested FieldAccessExpr rewrites BEFORE mutating imports/names
            val plannedStaticNested = mutableListOf<Triple<FieldAccessExpr, String, String>>()
            val staticCandidates = cu.findAll(FieldAccessExpr::class.java)
                .sortedByDescending { it.toString().length }
            val claimedStatic = Collections.newSetFromMap(IdentityHashMap<Expression, Boolean>())
            val extraImports = linkedSetOf<String>()
            for (fa in staticCandidates) {
                if (fa in claimedStatic) continue
                val fullMoj = resolveStaticTypeChain(fa) ?: continue
                val yarnFqn = table.mapClass(fullMoj) ?: continue
                val outerMoj = resolveStaticTypeChain(fa.scope)
                val targetCode = if (outerMoj != null) {
                    val outerYarn = table.mapClass(outerMoj) ?: outerMoj
                    if (yarnFqn.startsWith("$outerYarn.")) {
                        val rel = yarnFqn.removePrefix("$outerYarn.")
                        val outerYarnSimple = outerYarn.substringAfterLast('.')
                        if (outerMoj.substringAfterLast('.') !in explicitImports) {
                            extraImports.add(outerYarn)
                        }
                        "$outerYarnSimple.$rel"
                    } else {
                        yarnFqn
                    }
                } else {
                    yarnFqn
                }
                if (targetCode != fa.toString()) {
                    var cur: Expression? = fa
                    while (true) {
                        val faCur = cur as? FieldAccessExpr ?: break
                        claimedStatic.add(faCur)
                        cur = faCur.scope
                    }
                    val lastCur = cur
                    if (lastCur != null) claimedStatic.add(lastCur)
                    plannedStaticNested.add(Triple(fa, fullMoj, targetCode))
                }
            }

            // =========================================================================
            // PHASE 2: APPLY COLLECTED MEMBER, OVERRIDE, ANNOTATION, MIXIN & PATCH RENAMES
            // =========================================================================

            for (pm in plannedMethods) {
                val line = pm.node.begin.map { it.line }.orElse(1)
                pm.node.setName(pm.newName)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mojang method to Yarn (${pm.owner})", pm.oldName, pm.newName, Confidence.HIGH, "neo2fabric.map.method"))
                accepted.add("neo2fabric.map.method")
            }
            for (pf in plannedFields) {
                val line = pf.node.begin.map { it.line }.orElse(1)
                pf.node.setName(pf.newName)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mojang field to Yarn (${pf.owner})", pf.oldName, pf.newName, Confidence.HIGH, "neo2fabric.map.field"))
                accepted.add("neo2fabric.map.field")
            }
            for (pif in plannedInheritedFields) {
                val line = pif.node.begin.map { it.line }.orElse(1)
                pif.node.setName(pif.newName)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map inherited Mojang field to Yarn (${pif.owner})", pif.oldName, pif.newName, Confidence.HIGH, "neo2fabric.map.field"))
                accepted.add("neo2fabric.map.field")
            }
            for (pr in plannedMethodRefs) {
                val line = pr.node.begin.map { it.line }.orElse(1)
                pr.node.setIdentifier(pr.newName)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mojang method ref to Yarn (${pr.owner})", pr.oldName, pr.newName, Confidence.HIGH, "neo2fabric.map.method"))
                accepted.add("neo2fabric.map.method")
            }
            for (po in plannedOverrides) {
                val line = po.node.begin.map { it.line }.orElse(1)
                po.node.setName(po.newName)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map @Override method to Yarn", po.oldName, po.newName, Confidence.HIGH, "neo2fabric.map.override"))
                accepted.add("neo2fabric.map.override")
            }
            for (pa in plannedAnnPairs) {
                val line = pa.pair.begin.map { it.line }.orElse(1)
                pa.pair.setName(pa.newName)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mojang annotation parameter to Yarn (${pa.ownerAnn})", pa.oldName, pa.newName, Confidence.HIGH, "neo2fabric.map.method"))
                accepted.add("neo2fabric.map.method")
            }
            for (pmx in plannedMixinStrings) {
                val line = pmx.node.begin.map { it.line }.orElse(1)
                pmx.node.setValue(pmx.newVal)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mixin ${pmx.label} target to Yarn", pmx.oldVal, pmx.newVal, Confidence.HIGH, "neo2fabric.map.mixin-target"))
                accepted.add("neo2fabric.map.mixin-target")
            }
            for (pit in plannedImplicitMixinTargets) {
                val line = pit.ann.begin.map { it.line }.orElse(1)
                if (pit.ann.isNormalAnnotationExpr) {
                    pit.ann.asNormalAnnotationExpr().addPair("value", StringLiteralExpr(pit.newVal))
                } else {
                    pit.ann.replace(
                        com.github.javaparser.ast.expr.SingleMemberAnnotationExpr(
                            pit.ann.name.clone(),
                            StringLiteralExpr(pit.newVal),
                        )
                    )
                }
                fileChanged = true
                changes.add(Change(javaFile, line, "Add explicit Yarn target to bare Mixin ${pit.label}", pit.oldName, pit.newVal, Confidence.HIGH, "neo2fabric.map.mixin-target"))
                accepted.add("neo2fabric.map.mixin-target")
            }
            for (sf in plannedShadowFields) {
                val line = sf.varDecl.begin.map { it.line }.orElse(1)
                sf.varDecl.setName(sf.newName)
                for (ne in sf.mixinType.findAll(NameExpr::class.java)) {
                    if (ne.nameAsString == sf.oldName) ne.setName(sf.newName)
                }
                for (fa in sf.mixinType.findAll(FieldAccessExpr::class.java)) {
                    if (fa.scope is ThisExpr && fa.nameAsString == sf.oldName) fa.setName(sf.newName)
                }
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mixin @Shadow field to Yarn", sf.oldName, sf.newName, Confidence.HIGH, "neo2fabric.map.mixin-target"))
                accepted.add("neo2fabric.map.mixin-target")
            }
            for (sm in plannedShadowMethods) {
                val line = sm.methodDecl.begin.map { it.line }.orElse(1)
                sm.methodDecl.setName(sm.newName)
                for (mc in sm.mixinType.findAll(MethodCallExpr::class.java)) {
                    val sc = mc.scope.orElse(null)
                    if (mc.nameAsString == sm.oldName && mc.arguments.size == sm.arity && (sc == null || sc is ThisExpr)) {
                        mc.setName(sm.newName)
                    }
                }
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mixin @Shadow method to Yarn", sm.oldName, sm.newName, Confidence.HIGH, "neo2fabric.map.mixin-target"))
                accepted.add("neo2fabric.map.mixin-target")
            }

            // Apply NeoForge vanilla-patch helpers AFTER inner arguments/scopes have been mapped to Yarn
            for (vp in plannedVanillaPatches) {
                val line = vp.call.begin.map { it.line }.orElse(1)
                val before = vp.call.toString()
                when (vp.kind) {
                    "tag-create" -> {
                        val arg = vp.call.arguments[0].toString()
                        val repl = "TagKey.of(RegistryKeys.${vp.registryKeyName}, $arg)"
                        vp.call.replace(Java21Parser.parseExpression(repl))
                        extraImports.add("net.minecraft.registry.tag.TagKey")
                        extraImports.add("net.minecraft.registry.RegistryKeys")
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Replace NeoForge *Tags.create with TagKey.of", before, repl, Confidence.HIGH, "neo2fabric.map.vanilla-patch-helper"))
                        accepted.add("neo2fabric.map.vanilla-patch-helper")
                    }
                    "is-flammable" -> {
                        val stateCode = vp.call.scope.get().toString()
                        val repl = "(net.fabricmc.fabric.api.registry.FlammableBlockRegistry.getDefaultInstance().get($stateCode.getBlock()).getBurnChance() > 0)"
                        vp.call.replace(Java21Parser.parseExpression(repl))
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Replace NeoForge BlockState.isFlammable with Fabric FlammableBlockRegistry", before, repl, Confidence.HIGH, "neo2fabric.map.vanilla-patch-helper"))
                        accepted.add("neo2fabric.map.vanilla-patch-helper")
                    }
                    "block-sound-type" -> {
                        val stateCode = vp.call.arguments[0].toString()
                        val repl = "$stateCode.getSoundGroup()"
                        vp.call.replace(Java21Parser.parseExpression(repl))
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Replace NeoForge 4-arg Block.getSoundType with BlockState.getSoundGroup", before, repl, Confidence.HIGH, "neo2fabric.map.vanilla-patch-helper"))
                        accepted.add("neo2fabric.map.vanilla-patch-helper")
                    }
                    "blockstate-sound-type" -> {
                        val stateCode = vp.call.scope.get().toString()
                        val repl = "$stateCode.getSoundGroup()"
                        vp.call.replace(Java21Parser.parseExpression(repl))
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Replace NeoForge 3-arg BlockState.getSoundType with BlockState.getSoundGroup", before, repl, Confidence.HIGH, "neo2fabric.map.vanilla-patch-helper"))
                        accepted.add("neo2fabric.map.vanilla-patch-helper")
                    }
                    "creative-tab-builder" -> {
                        val fabricGroup = "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup"
                        if (vp.call.scope.isEmpty) {
                            vp.call.setScope(Java21Parser.parseExpression(fabricGroup))
                        } else {
                            vp.call.setScope(NameExpr("FabricItemGroup"))
                            extraImports.add(fabricGroup)
                        }
                        val repl = vp.call.toString()
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Replace NeoForge CreativeModeTab.builder() with FabricItemGroup.builder()", before, repl, Confidence.HIGH, "neo2fabric.map.vanilla-patch-helper"))
                        accepted.add("neo2fabric.map.vanilla-patch-helper")
                    }
                    "entity-builder-build" -> {
                        vp.call.setArguments(com.github.javaparser.ast.NodeList())
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Replace EntityType.Builder.build(id) with 0-arg FabricEntityType.Builder.build()", before, vp.call.toString(), Confidence.HIGH, "neo2fabric.map.vanilla-patch-helper"))
                        accepted.add("neo2fabric.map.vanilla-patch-helper")
                    }
                    "connection-send-payload" -> {
                        val sc = vp.call.scope.get().toString()
                        val arg = vp.call.arguments[0].toString()
                        val repl = "$sc.sendPacket(new CustomPayloadS2CPacket($arg))"
                        vp.call.replace(Java21Parser.parseExpression(repl))
                        extraImports.add("net.minecraft.network.packet.s2c.common.CustomPayloadS2CPacket")
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Wrap NeoForge ServerCommonPacketListenerImpl.send(CustomPacketPayload) with CustomPayloadS2CPacket", before, repl, Confidence.HIGH, "neo2fabric.map.vanilla-patch-helper"))
                        accepted.add("neo2fabric.map.vanilla-patch-helper")
                    }
                }
            }

            // Replace NeoForge AT-widened `new SimpleParticleType(alwaysShow)` with Fabric API `FabricParticleTypes.simple(alwaysShow)`
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.anonymousClassBody.isPresent || oce.arguments.size != 1) continue
                if (oce.type.nameAsString != "SimpleParticleType") continue
                val resolvedFqn = resolveDeclaredTypeSimple(oce.type.nameAsString)
                if (resolvedFqn != "net.minecraft.core.particles.SimpleParticleType") continue
                val line = oce.begin.map { it.line }.orElse(1)
                val before = oce.toString()
                val repl = "FabricParticleTypes.simple(${oce.arguments[0]})"
                oce.replace(Java21Parser.parseExpression(repl))
                extraImports.add("net.fabricmc.fabric.api.particle.v1.FabricParticleTypes")
                fileChanged = true
                changes.add(Change(javaFile, line, "Replace NeoForge public SimpleParticleType(boolean) with FabricParticleTypes.simple(boolean)", before, repl, Confidence.HIGH, "neo2fabric.map.vanilla-patch-helper"))
                accepted.add("neo2fabric.map.vanilla-patch-helper")
            }

            // =========================================================================
            // PHASE 3: REWRITE IMPORTS, TYPES, STATIC NESTED RECEIVERS, AND NAME EXPRS
            // =========================================================================

            val simpleRenames = linkedMapOf<String, String>()
            val staticFieldRenames = linkedMapOf<String, String>()
            val wildcardUsedMojangPkgs = mutableSetOf<String>()

            // All unqualified uses were classified on the original tree. Any
            // unresolved overload vetoes publication. Wildcards may supply other members.
            if (refusals.isEmpty()) {
                for (imp in singleTabImports) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    imp.remove()
                    fileChanged = true
                    changes.add(Change(javaFile, line, "Remove obsolete creative tab builder import", imp.nameAsString,
                        "", Confidence.HIGH, "neo2fabric.map.vanilla-patch-helper"))
                    accepted.add("neo2fabric.map.vanilla-patch-helper")
                }
            }
            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                when {
                    !imp.isStatic && !imp.isAsterisk -> {
                        if (!isMojangNs(fqn)) continue
                        val yarnFqn = table.mapClass(fqn) ?: continue
                        if (yarnFqn != fqn) {
                            val oldSimple = fqn.substringAfterLast('.')
                            val newSimple = yarnFqn.substringAfterLast('.')
                            if (oldSimple != newSimple) simpleRenames[oldSimple] = newSimple
                            val line = imp.begin.map { it.line }.orElse(1)
                            imp.setName(yarnFqn)
                            fileChanged = true
                            changes.add(Change(javaFile, line, "Map Mojang import to Yarn", fqn, yarnFqn, Confidence.HIGH, "neo2fabric.map.class"))
                            accepted.add("neo2fabric.map.class")
                        }
                    }
                    imp.isStatic && imp.isAsterisk -> {
                        if (!isMojangNs(fqn)) continue
                        val yarnFqn = table.mapClass(fqn) ?: continue
                        if (yarnFqn != fqn) {
                            val line = imp.begin.map { it.line }.orElse(1)
                            imp.setName(yarnFqn)
                            fileChanged = true
                            changes.add(Change(javaFile, line, "Map Mojang static wildcard import to Yarn", "$fqn.*", "$yarnFqn.*", Confidence.HIGH, "neo2fabric.map.class"))
                            accepted.add("neo2fabric.map.class")
                        }
                    }
                    imp.isStatic && !imp.isAsterisk -> {
                        val ownerFqn = fqn.substringBeforeLast('.')
                        val member = fqn.substringAfterLast('.')
                        if (!isMojangNs(ownerFqn)) continue
                        val yarnOwner = table.mapClass(ownerFqn) ?: ownerFqn
                        val mappedField = table.resolveUniqueField(ownerFqn, member, supertypes(ownerFqn))?.yarnName
                        val mappedMethod = if (mappedField == null) {
                            table.resolveUniqueMethod(ownerFqn, member, null, supertypes(ownerFqn))?.yarnName
                        } else null
                        val yarnMember = mappedField ?: mappedMethod ?: member
                        if (mappedField != null && mappedField != member) {
                            staticFieldRenames[member] = mappedField
                        }
                        val newFqn = "$yarnOwner.$yarnMember"
                        if (newFqn != fqn) {
                            val line = imp.begin.map { it.line }.orElse(1)
                            imp.setName(newFqn)
                            fileChanged = true
                            changes.add(Change(javaFile, line, "Map Mojang static import to Yarn", fqn, newFqn, Confidence.HIGH, "neo2fabric.map.class"))
                            accepted.add("neo2fabric.map.class")
                        }
                    }
                }
            }

            // Apply static nested FieldAccessExpr rewrites (e.g. BlockBehaviour.Properties -> AbstractBlock.Settings)
            for ((fa, fullMoj, targetCode) in plannedStaticNested) {
                val line = fa.begin.map { it.line }.orElse(1)
                fa.replace(Java21Parser.parseExpression(targetCode))
                fileChanged = true
                changes.add(Change(javaFile, line, "Map nested Mojang static class reference to Yarn", fullMoj, targetCode, Confidence.HIGH, "neo2fabric.map.class"))
                accepted.add("neo2fabric.map.class")
            }

            // Apply inherited nested Mojang type renames (e.g. Properties -> Item.Settings in Item/ProjectileItem subclass)
            val rewrittenTypeNodes = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
            for (pit in plannedInheritedTypes) {
                val line = pit.node.begin.map { it.line }.orElse(1)
                if (pit.yarnOuterFqn != null) {
                    val outerSimple = pit.yarnOuterFqn.substringAfterLast('.')
                    pit.node.setScope(ClassOrInterfaceType(null, outerSimple))
                    extraImports.add(pit.yarnOuterFqn)
                }
                pit.node.setName(pit.newSimple)
                rewrittenTypeNodes.add(pit.node)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map inherited nested Mojang type to Yarn", pit.fullMoj, pit.newSimple, Confidence.HIGH, "neo2fabric.map.class"))
                accepted.add("neo2fabric.map.class")
            }

            // Rewrite type usages referencing renamed imports, wildcard imports, nested Mojang types, or qualified net.minecraft.* names
            val typeNodes = cu.findAll(ClassOrInterfaceType::class.java)
                .sortedByDescending { it.nameWithScope.length }
            for (t in typeNodes) {
                if (t in rewrittenTypeNodes) continue
                val full = t.nameWithScope
                if (full.contains('.') && isMojangNs(full)) {
                    val yarnFqn = table.mapClass(full) ?: continue
                    if (yarnFqn != full) {
                        val line = t.begin.map { it.line }.orElse(1)
                        val parsed = Java21Parser.parseClassOrInterfaceType(yarnFqn)
                        var child: ClassOrInterfaceType? = t
                        while (child != null) {
                            rewrittenTypeNodes.add(child)
                            child = child.scope.orElse(null)
                        }
                        t.setScope(parsed.scope.orElse(null))
                        t.setName(parsed.nameAsString)
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Map qualified Mojang type to Yarn", full, yarnFqn, Confidence.HIGH, "neo2fabric.map.class"))
                        accepted.add("neo2fabric.map.class")
                    }
                } else if (full.contains('.')) {
                    val outerSimple = full.substringBefore('.')
                    if (outerSimple in localTopLevelNames) continue
                    val outerMoj = resolveDeclaredTypeSimple(outerSimple) ?: continue
                    if (!isMojangNs(outerMoj)) continue
                    val nestedRest = full.substringAfter('.')
                    val fullMoj = if (table.mapClass("$outerMoj.$nestedRest") != null) {
                        "$outerMoj.$nestedRest"
                    } else {
                        supertypes(outerMoj).firstNotNullOfOrNull { sup ->
                            "$sup.$nestedRest".takeIf { table.mapClass(it) != null }
                        } ?: continue
                    }
                    val yarnFqn = table.mapClass(fullMoj) ?: continue
                    val outerYarn = table.mapClass(outerMoj) ?: outerMoj
                    if (outerSimple !in explicitImports) {
                        extraImports.add(outerYarn)
                        wildcardUsedMojangPkgs.add(outerMoj.substringBeforeLast('.'))
                    }
                    if (yarnFqn.startsWith("$outerYarn.")) {
                        val newRel = yarnFqn.removePrefix("$outerYarn.")
                        val outerYarnSimple = outerYarn.substringAfterLast('.')
                        val newShort = "$outerYarnSimple.$newRel"
                        if (newShort != full) {
                            val line = t.begin.map { it.line }.orElse(1)
                            val parsed = Java21Parser.parseClassOrInterfaceType(newShort)
                            var child: ClassOrInterfaceType? = t
                            while (child != null) {
                                rewrittenTypeNodes.add(child)
                                child = child.scope.orElse(null)
                            }
                            t.setScope(parsed.scope.orElse(null))
                            t.setName(parsed.nameAsString)
                            fileChanged = true
                            changes.add(Change(javaFile, line, "Map nested Mojang type to Yarn", fullMoj, yarnFqn, Confidence.HIGH, "neo2fabric.map.class"))
                            accepted.add("neo2fabric.map.class")
                        }
                    } else if (yarnFqn != fullMoj) {
                        val line = t.begin.map { it.line }.orElse(1)
                        val parsed = Java21Parser.parseClassOrInterfaceType(yarnFqn)
                        var child: ClassOrInterfaceType? = t
                        while (child != null) {
                            rewrittenTypeNodes.add(child)
                            child = child.scope.orElse(null)
                        }
                        t.setScope(parsed.scope.orElse(null))
                        t.setName(parsed.nameAsString)
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Map nested Mojang type to Yarn", fullMoj, yarnFqn, Confidence.HIGH, "neo2fabric.map.class"))
                        accepted.add("neo2fabric.map.class")
                    }
                } else if (t.scope.isEmpty) {
                    if (t.nameAsString in localTopLevelNames) continue
                    val renamed = simpleRenames[t.nameAsString]
                    if (renamed != null) {
                        t.setName(renamed)
                        fileChanged = true
                    } else if (t.nameAsString !in explicitImports && wildcardMojangPackages.isNotEmpty()) {
                        val mojFqn = resolveDeclaredTypeSimple(t.nameAsString)
                        if (mojFqn != null && isMojangNs(mojFqn)) {
                            val yarnFqn = table.mapClass(mojFqn)
                            if (yarnFqn != null) {
                                extraImports.add(yarnFqn)
                                wildcardUsedMojangPkgs.add(mojFqn.substringBeforeLast('.'))
                                val newSimple = yarnFqn.substringAfterLast('.')
                                if (newSimple != t.nameAsString) {
                                    t.setName(newSimple)
                                }
                                fileChanged = true
                            }
                        }
                    }
                }
            }

            // Rewrite NameExpr static receivers matching renamed Mojang imports or wildcard imports or static-imported fields
            for (ne in cu.findAll(NameExpr::class.java)) {
                if (ne in claimedStatic) continue
                if (ne.nameAsString in localTopLevelNames) continue
                if (isShadowedByValue(ne.nameAsString, ne)) continue
                val parent = ne.parentNode.orElse(null)
                val isStaticScope =
                    (parent is MethodCallExpr && parent.scope.orElse(null) === ne) ||
                        (parent is FieldAccessExpr && parent.scope === ne) ||
                        (parent is MethodReferenceExpr && parent.scope === ne) ||
                        (parent is ClassExpr)
                if (isStaticScope) {
                    val newSimple = simpleRenames[ne.nameAsString]
                    if (newSimple != null) {
                        ne.setName(newSimple)
                        fileChanged = true
                    } else if (ne.nameAsString !in explicitImports && wildcardMojangPackages.isNotEmpty()) {
                        val mojFqn = resolveDeclaredTypeSimple(ne.nameAsString)
                        if (mojFqn != null && isMojangNs(mojFqn)) {
                            val yarnFqn = table.mapClass(mojFqn)
                            if (yarnFqn != null) {
                                extraImports.add(yarnFqn)
                                wildcardUsedMojangPkgs.add(mojFqn.substringBeforeLast('.'))
                                val mappedSimple = yarnFqn.substringAfterLast('.')
                                if (mappedSimple != ne.nameAsString) ne.setName(mappedSimple)
                                fileChanged = true
                            }
                        }
                    }
                } else {
                    val renamedField = staticFieldRenames[ne.nameAsString]
                    if (renamedField != null) {
                        ne.setName(renamedField)
                        fileChanged = true
                    }
                }
            }

            for (ce in cu.findAll(ClassExpr::class.java)) {
                val ct = ce.type as? ClassOrInterfaceType ?: continue
                val newSimple = simpleRenames[ct.nameAsString] ?: continue
                if (ct.scope.isEmpty && ct.nameAsString !in localTopLevelNames) {
                    ct.setName(newSimple)
                    fileChanged = true
                }
            }

            if (wildcardUsedMojangPkgs.isNotEmpty()) {
                cu.imports.removeIf { imp -> !imp.isStatic && imp.isAsterisk && imp.nameAsString in wildcardUsedMojangPkgs }
            }
            for (imp in extraImports) {
                if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == imp }) {
                    cu.addImport(imp)
                    fileChanged = true
                }
            }

            if (fileChanged) {
                sdk.stageWrite(root, javaFile, cu.toString())
            }
        }

        return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = false)
    }

    // A build() consumes the builder. Every other path must stay in a known
    // fluent chain or a local whose entire set of uses can be checked by identity.
    private fun checkBuilderUses(
        root: MethodCallExpr,
        values: MutableSet<Expression>,
        file: Path,
        refusals: MutableList<RuleRefusal>,
    ) {
        val pending = ArrayDeque<Expression>()
        pending.add(root)
        fun refuse(node: Node, reason: String) {
            refusals.add(RuleRefusal("neo2fabric.map.refuse-tab-order", file, node.begin.map { it.line }.orElse(1), reason))
        }
        while (pending.isNotEmpty()) {
            val value = pending.removeFirst()
            if (!values.add(value)) continue
            val parent = value.parentNode.orElse(null)
            when {
                parent is EnclosedExpr -> pending.add(parent)
                parent is MethodCallExpr && parent.scope.orElse(null) === value -> when (parent.nameAsString) {
                    "withTabsBefore", "withTabsAfter" -> refuse(parent,
                        "FabricItemGroup.builder() cannot preserve NeoForge's ${parent.nameAsString} ordering constraint.")
                    "build" -> if (parent.arguments.isNotEmpty()) refuse(parent, "Unsupported creative tab build overload.")
                    "title", "icon", "displayItems", "backgroundTexture", "hideTitle", "noScrollBar", "alignedRight" ->
                        pending.add(parent)
                    else -> refuse(parent, "Unknown creative tab builder operation '${parent.nameAsString}'.")
                }
                parent is VariableDeclarator && parent.initializer.orElse(null) === value &&
                    parent.parentNode.orElse(null) is VariableDeclarationExpr -> {
                    val declaration = parent.parentNode.get().parentNode.orElse(null)
                    val block = declaration?.parentNode?.orElse(null)
                    if (declaration !is ExpressionStmt || block !is BlockStmt) {
                        refuse(parent, "Cannot bound the scope of this creative tab builder alias.")
                        continue
                    }
                    for (use in block.findAll(NameExpr::class.java)) {
                        if (use.nameAsString != parent.nameAsString) continue
                        val binding = runCatching { use.resolve() }.getOrNull()
                        if (binding == null) refuse(use, "Unresolved creative tab builder alias.")
                        if (binding is JavaParserVariableDeclaration && binding.variableDeclarator === parent) pending.add(use)
                    }
                }
                parent is BinaryExpr && parent.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) &&
                    (parent.left.isNullLiteralExpr || parent.right.isNullLiteralExpr) -> Unit
                parent is ExpressionStmt && parent.parentNode.orElse(null) is BlockStmt -> Unit
                else -> refuse(value, "Creative tab builder escapes before all ordering uses can be verified.")
            }
        }
    }

    private fun collectMixinMappings(
        cu: CompilationUnit,
        javaFile: Path,
        table: NeoForgeToFabricSdkContext.MappingTable,
        targetIndex: NeoForgeToFabricSdkContext.BytecodeIndex?,
        resolveTypeFqn: (ClassOrInterfaceType) -> String?,
        supertypes: (String) -> List<String>,
        outStrings: MutableList<PlannedMixinStringRename>,
        outImplicitTargets: MutableList<PlannedImplicitMixinTarget>,
        outShadowFields: MutableList<PlannedShadowFieldRename>,
        outShadowMethods: MutableList<PlannedShadowMethodRename>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val injectorAnns = setOf(
            "Inject", "Redirect", "ModifyArg", "ModifyArgs",
            "ModifyConstant", "ModifyVariable", "WrapOperation", "WrapWithCondition",
        )
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val mixinAnn = td.annotations.firstOrNull { it.nameAsString == "Mixin" } ?: continue
            val targetOwners = mutableListOf<String>()
            targetOwners.addAll(extractMixinClassTargets(mixinAnn, resolveTypeFqn))

            // Handle @Mixin(targets = "net.minecraft...$Inner") string targets
            if (mixinAnn.isNormalAnnotationExpr) {
                val targetsPair = mixinAnn.asNormalAnnotationExpr().pairs.firstOrNull { it.nameAsString == "targets" }
                if (targetsPair != null) {
                    val strLits = collectStringLiterals(targetsPair.value)
                    for (lit in strLits) {
                        val raw = lit.value
                        val dotNormalized = raw.replace('/', '.').replace('$', '.')
                        if (isMojangNs(dotNormalized)) {
                            targetOwners.add(dotNormalized)
                            val mapped = table.mapClassJvm(raw.replace('/', '.'))
                            if (mapped != null && mapped != raw) {
                                val outVal = if (raw.contains('/')) mapped.replace('.', '/') else mapped
                                outStrings.add(PlannedMixinStringRename(lit, "@Mixin(targets)", raw, outVal))
                            }
                        }
                    }
                }
            }

            val mcTargets = targetOwners.filter { isMojangNs(it) }.distinct()
            if (mcTargets.isEmpty()) continue
            val targetPool = mcTargets.flatMap { listOf(it) + supertypes(it) }.distinct()

            // Map @Shadow fields
            for (fd in td.fields) {
                if (fd.annotations.none { it.nameAsString == "Shadow" }) continue
                for (v in fd.variables) {
                    val oldName = v.nameAsString
                    val mapped = targetPool.firstNotNullOfOrNull { owner -> table.resolveUniqueField(owner, oldName) }
                        ?: continue
                    if (mapped.yarnName != oldName) {
                        outShadowFields.add(PlannedShadowFieldRename(td, v, oldName, mapped.yarnName))
                    }
                }
            }

            // Map @Shadow / @Overwrite methods, @Accessor, @Invoker, and injector annotations
            for (method in td.methods) {
                if (method.annotations.any { it.nameAsString == "Shadow" || it.nameAsString == "Overwrite" }) {
                    val oldName = method.nameAsString
                    val paramTypeFqns = method.parameters.mapNotNull { p ->
                        val t = p.type
                        if (t.isClassOrInterfaceType) resolveTypeFqn(t.asClassOrInterfaceType()) else t.asString()
                    }.takeIf { it.size == method.parameters.size }
                    val mapped = targetPool.firstNotNullOfOrNull { owner ->
                        table.resolveUniqueMethod(owner, oldName, method.parameters.size, emptyList(), paramTypeFqns)
                    }
                    if (mapped != null && mapped.yarnName != oldName) {
                        outShadowMethods.add(PlannedShadowMethodRename(td, method, oldName, mapped.yarnName, method.parameters.size))
                    }
                }

                for (ann in method.annotations) {
                    val annName = ann.nameAsString
                    when {
                        annName == "Accessor" -> {
                            val lit = singleOrValueStringLiteral(ann)
                            if (lit != null) {
                                val mapped = targetPool.firstNotNullOfOrNull { owner -> table.resolveUniqueField(owner, lit.value) }
                                if (mapped != null && mapped.yarnName != lit.value) {
                                    outStrings.add(PlannedMixinStringRename(lit, "@Accessor", lit.value, mapped.yarnName))
                                }
                            } else {
                                val mName = method.nameAsString
                                val candidates = when {
                                    (mName.startsWith("get") || mName.startsWith("set")) && mName.length > 3 ->
                                        listOf(mName.substring(3).replaceFirstChar { it.lowercase() })
                                    mName.startsWith("is") && mName.length > 2 ->
                                        listOf(mName, mName.substring(2).replaceFirstChar { it.lowercase() })
                                    else -> emptyList()
                                }
                                val mappedPair = candidates.firstNotNullOfOrNull { cand ->
                                    targetPool.firstNotNullOfOrNull { owner -> table.resolveUniqueField(owner, cand) }?.let { cand to it }
                                }
                                if (mappedPair != null && mappedPair.second.yarnName != mappedPair.first) {
                                    outImplicitTargets.add(PlannedImplicitMixinTarget(ann, "@Accessor", mappedPair.first, mappedPair.second.yarnName))
                                }
                            }
                        }
                        annName == "Invoker" -> {
                            val lit = singleOrValueStringLiteral(ann)
                            if (lit != null) {
                                val mapped = mapMixinMethodTarget(lit.value, targetPool, table)
                                if (mapped != null && mapped != lit.value) {
                                    outStrings.add(PlannedMixinStringRename(lit, "@Invoker", lit.value, mapped))
                                }
                            } else {
                                val mName = method.nameAsString
                                val cand = when {
                                    mName.startsWith("call") && mName.length > 4 -> mName.substring(4).replaceFirstChar { it.lowercase() }
                                    mName.startsWith("invoke") && mName.length > 6 -> mName.substring(6).replaceFirstChar { it.lowercase() }
                                    else -> null
                                }
                                if (cand != null) {
                                    val mapped = targetPool.firstNotNullOfOrNull { owner ->
                                        table.resolveUniqueMethod(owner, cand, method.parameters.size)
                                    }
                                    if (mapped != null && mapped.yarnName != cand) {
                                        outImplicitTargets.add(PlannedImplicitMixinTarget(ann, "@Invoker", cand, mapped.yarnName))
                                    }
                                }
                            }
                        }
                        annName in injectorAnns -> {
                            val norm = ann.asNormalAnnotationExprOrNull() ?: continue
                            val methodPair = norm.pairs.firstOrNull { it.nameAsString == "method" }
                            if (methodPair != null) {
                                for (lit in collectStringLiterals(methodPair.value)) {
                                    val mapped = mapMixinMethodTarget(lit.value, targetPool, table)
                                    if (mapped != null && mapped != lit.value) {
                                        outStrings.add(PlannedMixinStringRename(lit, "@$annName(method)", lit.value, mapped))
                                    }
                                }
                            }
                            // Map ALL nested @At(target = "...") inside `at` and `slice` and verify against target Fabric SDK!
                            for (atAnn in norm.findAll(NormalAnnotationExpr::class.java)) {
                                if (atAnn.nameAsString != "At") continue
                                val targetPair = atAnn.pairs.firstOrNull { it.nameAsString == "target" } ?: continue
                                val lit = targetPair.value as? StringLiteralExpr ?: continue
                                val mapped = table.mapMixinMemberTarget(lit.value, supertypes)
                                val effectiveTarget = mapped ?: lit.value
                                if (targetIndex != null && effectiveTarget.startsWith("L") &&
                                    NeoForgeToFabricSdkContext.MappingTable.isMojangInternal(effectiveTarget.substring(1).substringBefore(';'))
                                ) {
                                    val semi = effectiveTarget.indexOf(';')
                                    if (semi > 1) {
                                        val ownerInt = effectiveTarget.substring(1, semi)
                                        val rest = effectiveTarget.substring(semi + 1)
                                        val lp = rest.indexOf('(')
                                        val col = rest.indexOf(':')
                                        val missing = when {
                                            lp >= 0 -> {
                                                val mName = rest.substring(0, lp)
                                                val mDesc = rest.substring(lp)
                                                !targetIndex.hasMethod(ownerInt, mName, mDesc)
                                            }
                                            col >= 0 -> {
                                                val fName = rest.substring(0, col)
                                                val fDesc = rest.substring(col + 1)
                                                !targetIndex.hasField(ownerInt, fName, fDesc)
                                            }
                                            else -> false
                                        }
                                        if (missing) {
                                            val line = lit.begin.map { it.line }.orElse(1)
                                            refusals.add(
                                                RuleRefusal(
                                                    "neo2fabric.map.refuse-missing-mixin-target",
                                                    javaFile,
                                                    line,
                                                    "[MISSING_TARGET_SDK] Mixin @At target '${lit.value}' (mapped to '$effectiveTarget') does not exist in target Fabric 1.21.1 SDK (likely a NeoForge-patched signature)."
                                                )
                                            )
                                            continue
                                        }
                                    }
                                }
                                if (mapped != null && mapped != lit.value) {
                                    outStrings.add(PlannedMixinStringRename(lit, "@At(target)", lit.value, mapped))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun collectStringLiterals(expr: Expression): List<StringLiteralExpr> = when {
        expr is StringLiteralExpr -> listOf(expr)
        expr.isArrayInitializerExpr -> expr.asArrayInitializerExpr().values.filterIsInstance<StringLiteralExpr>()
        else -> emptyList()
    }

    private fun singleOrValueStringLiteral(ann: AnnotationExpr): StringLiteralExpr? = when {
        ann.isSingleMemberAnnotationExpr -> ann.asSingleMemberAnnotationExpr().memberValue as? StringLiteralExpr
        ann.isNormalAnnotationExpr -> ann.asNormalAnnotationExpr().pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr
        else -> null
    }

    private fun AnnotationExpr.asNormalAnnotationExprOrNull() =
        if (this.isNormalAnnotationExpr) this.asNormalAnnotationExpr() else null

    private fun extractMixinClassTargets(
        mixinAnn: AnnotationExpr,
        resolveTypeFqn: (ClassOrInterfaceType) -> String?,
    ): List<String> {
        val expr = when {
            mixinAnn.isSingleMemberAnnotationExpr -> mixinAnn.asSingleMemberAnnotationExpr().memberValue
            mixinAnn.isNormalAnnotationExpr -> mixinAnn.asNormalAnnotationExpr().pairs.firstOrNull { it.nameAsString == "value" }?.value
            else -> null
        } ?: return emptyList()
        val items = if (expr.isArrayInitializerExpr) expr.asArrayInitializerExpr().values else listOf(expr)
        return items.mapNotNull { item ->
            if (item.isClassExpr) {
                val t = item.asClassExpr().type as? ClassOrInterfaceType ?: return@mapNotNull null
                resolveTypeFqn(t)
            } else null
        }
    }

    private fun mapMixinMethodTarget(
        raw: String,
        targetPool: List<String>,
        table: NeoForgeToFabricSdkContext.MappingTable,
    ): String? {
        if (raw == "<clinit>" || raw == "<init>") return null
        val lparen = raw.indexOf('(')
        if (lparen < 0) {
            val mapped = targetPool.firstNotNullOfOrNull { owner ->
                table.resolveUniqueMethod(owner, raw, null)
            } ?: return null
            return mapped.yarnName
        }
        val methodName = raw.substring(0, lparen)
        val desc = raw.substring(lparen)
        val yarnDesc = table.mapDescriptor(desc)
        if (methodName == "<init>" || methodName == "<clinit>") {
            return "$methodName$yarnDesc"
        }
        val arity = NeoForgeToFabricSdkContext.MappingTable.countDescriptorParams(desc)
        val paramTypes = NeoForgeToFabricSdkContext.MappingTable.descriptorParamTypes(desc)
        val mapped = targetPool.firstNotNullOfOrNull { owner ->
            table.resolveUniqueMethod(owner, methodName, arity, emptyList(), paramTypes)
        }
        val yarnName = mapped?.yarnName ?: methodName
        return "$yarnName$yarnDesc"
    }
}

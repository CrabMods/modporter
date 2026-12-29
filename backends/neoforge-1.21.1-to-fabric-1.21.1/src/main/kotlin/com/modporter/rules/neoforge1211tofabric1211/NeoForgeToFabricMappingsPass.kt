package com.modporter.rules.neoforge1211tofabric1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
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
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.logic.FunctionalInterfaceLogic
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl
import com.github.javaparser.resolution.types.ResolvedArrayType
import com.github.javaparser.resolution.types.ResolvedReferenceType
import com.github.javaparser.resolution.types.ResolvedType
import com.github.javaparser.resolution.types.ResolvedWildcard
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.BreakStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ContinueStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.ThrowStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserFieldDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserRecordDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserVariableDeclaration
import com.github.javaparser.symbolsolver.javassistmodel.JavassistMethodDeclaration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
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

    private data class ProjectMethod(val owner: String, val name: String, val descriptor: String)

    private fun jvmInternalName(decl: ResolvedReferenceTypeDeclaration): String {
        val pkg = decl.packageName
        val cls = decl.className.replace('.', '$')
        return if (pkg.isEmpty()) cls else "${pkg.replace('.', '/')}/$cls"
    }

    private fun jvmTypeDescriptor(type: ResolvedType): String {
        var erased = type
        val seen = hashSetOf<String>()
        while (erased.isTypeVariable) {
            val variable = erased.asTypeVariable().asTypeParameter().qualifiedName
            check(seen.add(variable)) { "Cyclic erasure of $variable" }
            erased = erased.erasure()
        }
        return when {
            erased.isVoid -> "V"
            erased.isPrimitive -> when (erased.asPrimitive().name.lowercase()) {
                "boolean" -> "Z"
                "byte" -> "B"
                "char" -> "C"
                "short" -> "S"
                "int" -> "I"
                "long" -> "J"
                "float" -> "F"
                "double" -> "D"
                else -> error("Unknown primitive type: ${erased.describe()}")
            }
            erased.isArray -> "[" + jvmTypeDescriptor(erased.asArrayType().componentType)
            erased.isReferenceType -> {
                val decl = erased.asReferenceType().typeDeclaration.orElseThrow()
                "L${jvmInternalName(decl)};"
            }
            else -> error("Unsupported erased type for JVM descriptor: ${erased.describe()}")
        }
    }

    // JavaParserMethodDeclaration.toDescriptor() delegates to AST MethodDeclaration.toDescriptor(),
    // which throws on JavaParserTypeSolver-loaded units without a SymbolResolver and formats nested
    // types with '/' instead of '$'. Compute the exact erased JVM descriptor from resolved types,
    // while reading bytecode descriptors directly for JavassistMethodDeclaration.
    private fun jvmMethodDescriptor(declaration: ResolvedMethodDeclaration): String {
        if (declaration is JavassistMethodDeclaration) {
            return declaration.toDescriptor()
        }
        val params = buildString {
            for (i in 0 until declaration.numberOfParams) {
                append(jvmTypeDescriptor(declaration.getParam(i).type))
            }
        }
        return "($params)${jvmTypeDescriptor(declaration.returnType)}"
    }

    private fun projectMethod(declaration: ResolvedMethodDeclaration) = ProjectMethod(
        declaration.declaringType().qualifiedName, declaration.name, jvmMethodDescriptor(declaration)
    )

    private fun alwaysCompletesAbruptly(stmt: Statement): Boolean = when (stmt) {
        is ReturnStmt, is ThrowStmt, is BreakStmt, is ContinueStmt -> true
        is BlockStmt -> stmt.statements.lastOrNull()?.let(::alwaysCompletesAbruptly) == true
        else -> false
    }

    private fun unwrapEnclosed(expr: Expression): Expression {
        var cur = expr
        while (true) {
            val enc = cur as? EnclosedExpr ?: return cur
            cur = enc.inner
        }
    }

    private fun extractPositivePatterns(expr: Expression): List<TypePatternExpr> {
        val e = unwrapEnclosed(expr)
        return when {
            e is InstanceOfExpr -> listOfNotNull(e.pattern.orElse(null) as? TypePatternExpr)
            e is BinaryExpr && e.operator == BinaryExpr.Operator.AND ->
                extractPositivePatterns(e.left) + extractPositivePatterns(e.right)
            else -> emptyList()
        }
    }

    private fun extractNegatedPatterns(expr: Expression): List<TypePatternExpr> {
        val e = unwrapEnclosed(expr)
        return when {
            e is UnaryExpr && e.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT ->
                extractPositivePatterns(e.expression)
            e is BinaryExpr && e.operator == BinaryExpr.Operator.OR ->
                extractNegatedPatterns(e.left) + extractNegatedPatterns(e.right)
            else -> emptyList()
        }
    }

    private fun resolvePatternVariableType(name: String, useNode: Node, activeSolver: CombinedTypeSolver): ResolvedType? {
        var child: Node = useNode
        var cur: Node? = useNode.parentNode.orElse(null)
        while (true) {
            val node = cur ?: return null
            when (node) {
                is BinaryExpr -> if (node.operator == BinaryExpr.Operator.AND && node.right === child) {
                    val pat = extractPositivePatterns(node.left).singleOrNull { it.nameAsString == name }
                    if (pat != null) return runCatching { JavaParserFacade.get(activeSolver).convert(pat.type, pat) }.getOrNull()
                }
                is IfStmt -> if (node.thenStmt === child) {
                    val pat = extractPositivePatterns(node.condition).singleOrNull { it.nameAsString == name }
                    if (pat != null) return runCatching { JavaParserFacade.get(activeSolver).convert(pat.type, pat) }.getOrNull()
                }
                is BlockStmt -> {
                    val idx = node.statements.indexOfFirst { it === child }
                    if (idx > 0) {
                        for (i in idx - 1 downTo 0) {
                            val prev = node.statements[i]
                            if (prev is ExpressionStmt) {
                                val vde = prev.expression as? VariableDeclarationExpr
                                if (vde != null && vde.variables.any { it.nameAsString == name }) return null
                            }
                            if (prev is IfStmt && prev.elseStmt.isEmpty && alwaysCompletesAbruptly(prev.thenStmt)) {
                                val pat = extractNegatedPatterns(prev.condition).singleOrNull { it.nameAsString == name }
                                if (pat != null) return runCatching { JavaParserFacade.get(activeSolver).convert(pat.type, pat) }.getOrNull()
                            }
                        }
                    }
                }
                is ForEachStmt -> if (node.variable.variables.any { it.nameAsString == name }) return null
                is CatchClause -> if (node.parameter.nameAsString == name) return null
                is LambdaExpr -> if (node.parameters.any { it.nameAsString == name }) return null
                is CallableDeclaration<*>, is TypeDeclaration<*> -> return null
            }
            child = node
            cur = node.parentNode.orElse(null)
        }
    }

    private fun parentTypes(td: TypeDeclaration<*>): List<ClassOrInterfaceType> = when (td) {
        is ClassOrInterfaceDeclaration -> td.extendedTypes + td.implementedTypes
        is RecordDeclaration -> td.implementedTypes.toList()
        is com.github.javaparser.ast.body.EnumDeclaration -> td.implementedTypes.toList()
        else -> emptyList()
    }

    // Walk direct, complete edges. getAllMethods can hide equal signatures from
    // different owners, and incomplete ancestor lists cannot establish uniqueness.
    private fun hierarchy(root: ResolvedReferenceTypeDeclaration): List<ResolvedReferenceTypeDeclaration> {
        val seen = linkedMapOf<String, ResolvedReferenceTypeDeclaration>()
        val visiting = hashSetOf<String>()
        fun visit(type: ResolvedReferenceTypeDeclaration) {
            val id = type.id
            check(id !in visiting) { "Cyclic ancestry at $id" }
            if (seen.putIfAbsent(id, type) != null) return
            visiting.add(id)
            val source = type.toAst().orElse(null)
            // JavaParser 3.26.4 skips getAncestors for classes without a fully
            // qualified name. Resolve every direct edge of a local class instead.
            val parents = if (source is ClassOrInterfaceDeclaration && source.isLocalClassDeclaration) {
                val local = type.asClass()
                listOf(local.superClass.orElseThrow()) + local.interfaces
            } else type.getAncestors(false)
            if (source is TypeDeclaration<*>) {
                check(parents.size >= parentTypes(source).size) { "Incomplete ancestry at $id" }
            }
            for (parent in parents) visit(parent.typeDeclaration.orElseThrow())
            visiting.remove(id)
        }
        visit(root)
        return seen.values.toList()
    }

    private fun receiverBounds(type: ResolvedType): List<ResolvedReferenceType> {
        val visiting = hashSetOf<String>()
        fun visit(bound: ResolvedType): List<ResolvedReferenceType> {
            if (!bound.isTypeVariable) return listOf(bound.asReferenceType())
            val variable = bound.asTypeVariable().asTypeParameter()
            check(visiting.add(variable.qualifiedName)) { "Cyclic receiver bounds" }
            val result = variable.bounds.flatMap { visit(it.type) }
            visiting.remove(variable.qualifiedName)
            return result
        }
        return visit(type)
    }

    private fun verifyReceiver(type: ResolvedType) {
        if (type.isReferenceType || type.isTypeVariable) {
            for (bound in receiverBounds(type)) hierarchy(bound.typeDeclaration.orElseThrow())
        }
    }

    private fun isInheritedOrDeclared(
        root: ResolvedReferenceTypeDeclaration, owner: ResolvedReferenceTypeDeclaration,
        method: ResolvedMethodDeclaration,
    ): Boolean {
        if (owner.qualifiedName == root.qualifiedName) return true
        val access = method.accessSpecifier()
        if (access == AccessSpecifier.PRIVATE) return false
        // Interface methods without an explicit access modifier are public.
        if (owner.isInterface) return !method.isStatic
        if (access != AccessSpecifier.NONE) return true
        // Package access lost at an intermediate superclass cannot be regained
        // by a subclass returning to the declaring package (JLS 8.4.8).
        var current = root
        val seen = hashSetOf<String>()
        while (current.id != owner.id) {
            if (current.packageName != owner.packageName || !current.isClass) return false
            check(seen.add(current.id)) { "Cyclic superclass chain at ${current.id}" }
            val parent = current.asClass().superClass.orElse(null) ?: return false
            current = parent.typeDeclaration.orElseThrow()
        }
        return true
    }

    private fun suppliesName(
        root: ResolvedReferenceTypeDeclaration, owner: ResolvedReferenceTypeDeclaration, name: String,
    ): Boolean = owner.declaredMethods.any { it.name == name && isInheritedOrDeclared(root, owner, it) }

    private fun implicitReceiver(
        call: MethodCallExpr, solver: CombinedTypeSolver, staticCall: Boolean,
    ): ResolvedReferenceType {
        // The nearest scope supplying the name wins, even if no overload there
        // applies. Never use the selected method's owner to narrow that scope.
        fun suppliesCallName(root: ResolvedReferenceTypeDeclaration) =
            hierarchy(root).any { suppliesName(root, it, call.nameAsString) }

        var child: Node = call
        while (true) {
            val node = child.parentNode.orElse(null) ?: break
            val anonymousBody = node is ObjectCreationExpr &&
                node.anonymousClassBody.orElse(null)?.any { it === child } == true
            if (node is TypeDeclaration<*> || anonymousBody) {
                val root = JavaParserFacade.get(solver).getTypeDeclaration(node)
                if (suppliesCallName(root)) return ReferenceTypeImpl(root)
            }
            if (!staticCall) {
                // A static nested class has its own this, but no enclosing this.
                val parent = node.parentNode.orElse(null)
                val inInterface = parent is ClassOrInterfaceDeclaration && parent.isInterface
                val boundary = when (node) {
                    is MethodDeclaration -> node.isStatic
                    is FieldDeclaration -> node.isStatic || inInterface
                    is InitializerDeclaration -> node.isStatic
                    is ClassOrInterfaceDeclaration -> node.isStatic || node.isInterface || inInterface
                    is TypeDeclaration<*>, is EnumConstantDeclaration, is ExplicitConstructorInvocationStmt -> true
                    else -> false
                }
                check(!boundary) { "No enclosing instance for implicit method" }
            }
            child = node
        }

        // A static import supplies a type scope, not an enclosing instance.
        check(staticCall) { "Unproven implicit receiver" }
        val unit = child as? CompilationUnit ?: error("Missing compilation unit")
        val imports = unit.imports.filter { it.isStatic }
        val named = imports.filter { !it.isAsterisk && it.name.identifier == call.nameAsString }
        val owners = if (named.isNotEmpty()) named.map { it.nameAsString.substringBeforeLast('.') }
            else imports.filter { it.isAsterisk }.map { it.nameAsString }
        return ReferenceTypeImpl(owners.distinct().map { solver.solveType(it) }.single(::suppliesCallName))
    }

    private fun candidates(receiver: ResolvedReferenceType, call: MethodCallExpr): List<ResolvedMethodDeclaration> {
        val methods = linkedMapOf<ProjectMethod, ResolvedMethodDeclaration>()
        val root = receiver.typeDeclaration.orElseThrow()
        for (owner in hierarchy(root)) {
            for (method in owner.declaredMethods) {
                if (method.name != call.nameAsString || !isInheritedOrDeclared(root, owner, method)) continue
                val arity = method.numberOfParams
                val acceptsArity = if (method.hasVariadicParameter()) call.arguments.size >= arity - 1
                    else call.arguments.size == arity
                if (!acceptsArity) continue
                val key = ProjectMethod(jvmInternalName(method.declaringType()), method.name, jvmMethodDescriptor(method))
                methods.putIfAbsent(key, method)
            }
        }
        return methods.values.toList()
    }

    // Select a unique declaration before inspecting its functional parameter.
    // This also works when JavaParser cannot resolve a synthetic record accessor
    // in the receiver of the outer call (so call.resolve() is unavailable).
    private fun lambdaInput(call: MethodCallExpr, receiver: ResolvedReferenceType): ResolvedType {
        val method = candidates(receiver, call).single()
        require(!method.isStatic && !method.hasVariadicParameter())
        val owner = method.declaringType().qualifiedName
        val name = method.name
        val primitive = when (owner) {
            "java.util.Optional" -> {
                require(name in setOf("map", "flatMap", "filter", "ifPresent", "ifPresentOrElse"))
                null
            }
            "java.lang.Iterable" -> {
                require(name == "forEach")
                null
            }
            "java.util.Collection" -> {
                require(name == "removeIf")
                null
            }
            "java.util.stream.Stream", "java.util.stream.IntStream",
            "java.util.stream.LongStream", "java.util.stream.DoubleStream" -> {
                require(name in setOf("map", "flatMap", "filter", "forEach", "forEachOrdered",
                    "peek", "anyMatch", "allMatch", "noneMatch"))
                when (owner) {
                    "java.util.stream.IntStream" -> "int"
                    "java.util.stream.LongStream" -> "long"
                    "java.util.stream.DoubleStream" -> "double"
                    else -> null
                }
            }
            else -> error("Unverified lambda target $owner.$name")
        }
        val functional = specializeType(receiver, method.getParam(0).type).asReferenceType()
        val sam = FunctionalInterfaceLogic.getFunctionalMethod(functional).orElseThrow().declaration
        require(sam.isAbstract && !sam.isStatic && sam.numberOfParams == 1 &&
            sam.declaringType().qualifiedName == functional.qualifiedName)
        val input = specializeType(functional, sam.getParam(0).type)
        if (primitive != null) {
            require(input.isPrimitive && input.describe() == primitive)
            return input
        }
        val ground = if (input.isWildcard) {
            require(input.asWildcard().isSuper)
            input.asWildcard().boundedType
        } else input
        require(ground.isReferenceType)
        return ground
    }

    private fun resolveExprType(expr: Expression, activeSolver: CombinedTypeSolver?): ResolvedType? {
        val unwrapped = unwrapEnclosed(expr)
        if (activeSolver == null) return null
        fun calculated() = runCatching { unwrapped.calculateResolvedType() }.getOrNull()
        if (unwrapped is NameExpr) {
            val name = unwrapped.nameAsString
            var child: Node = unwrapped
            var cur: Node? = unwrapped.parentNode.orElse(null)
            while (true) {
                val node = cur ?: break
                when (node) {
                    is BlockStmt -> {
                        val idx = node.statements.indexOfFirst { it === child }
                        for (i in idx - 1 downTo 0) {
                            val vde = (node.statements[i] as? ExpressionStmt)?.expression as? VariableDeclarationExpr
                            if (vde != null && vde.variables.any { it.nameAsString == name }) return calculated()
                        }
                    }
                    is ForEachStmt -> if (node.variable.variables.any { it.nameAsString == name }) return calculated()
                    is CatchClause -> if (node.parameter.nameAsString == name) return calculated()
                    is LambdaExpr -> {
                        val param = node.parameters.singleOrNull { it.nameAsString == name }
                        if (param != null) {
                            val call = node.parentNode.orElse(null) as? MethodCallExpr
                            if (param.type.isUnknownType && node.parameters.size == 1 && call != null &&
                                call.arguments.firstOrNull() === node && call.scope.isPresent
                            ) {
                                val recv = resolveExprType(call.scope.get(), activeSolver) ?: return null
                                return lambdaInput(call, recv.asReferenceType())
                            }
                            return calculated()
                        }
                    }
                    is CallableDeclaration<*>, is TypeDeclaration<*> -> break
                }
                child = node
                cur = node.parentNode.orElse(null)
            }
            return calculated() ?: resolvePatternVariableType(name, unwrapped, activeSolver)
        }
        if (unwrapped is MethodCallExpr && unwrapped.arguments.isEmpty() && unwrapped.scope.isPresent) {
            val recv = resolveExprType(unwrapped.scope.get(), activeSolver)
            if (recv != null && recv.isReferenceType) {
                val reference = recv.asReferenceType()
                val decl = reference.typeDeclaration.orElseThrow()
                if (decl is JavaParserRecordDeclaration) {
                    val comp = decl.wrappedNode.parameters.singleOrNull { it.nameAsString == unwrapped.nameAsString }
                    if (comp != null && decl.wrappedNode.methods.none { it.nameAsString == unwrapped.nameAsString && it.parameters.isEmpty() }) {
                        require(!reference.isRawType)
                        val type = JavaParserFacade.get(activeSolver).convert(comp.type, comp)
                        return specializeType(reference, type)
                    }
                }
            }
        }
        return calculated()
    }

    // JavaParser skips array components even inside generic arguments. Only variables
    // on the current substitution path can form a cycle, never sibling arguments.
    private fun specializeType(
        receiver: ResolvedReferenceType, type: ResolvedType, seen: Set<String> = emptySet(),
    ): ResolvedType = when {
        type.isArray -> ResolvedArrayType(specializeType(receiver, type.asArrayType().componentType, seen))
        type.isWildcard -> {
            val wildcard = type.asWildcard()
            if (!wildcard.isBounded) type else {
                val bound = specializeType(receiver, wildcard.boundedType, seen)
                if (wildcard.isExtends) ResolvedWildcard.extendsBound(bound) else ResolvedWildcard.superBound(bound)
            }
        }
        type.isTypeVariable -> {
            val variable = type.asTypeVariable().asTypeParameter().qualifiedName
            check(variable !in seen) { "Cyclic substitution of $variable" }
            val sub = receiver.useThisTypeParametersOnTheGivenType(type)
            if (sub != type) specializeType(receiver, sub, seen + variable) else type
        }
        type.isReferenceType -> {
            val ref = type.asReferenceType()
            if (ref.isRawType || ref.typeParametersValues().isEmpty()) ref
            else ref.transformTypeParameters { specializeType(receiver, it, seen) }
        }
        else -> type
    }

    // For <U extends T>, erasing U exposes T, which can still be bound by the receiver.
    // Keep this comparison separate from the declaration descriptor used for SDK lookup.
    private fun specializedErasure(receiver: ResolvedReferenceType, type: ResolvedType): ResolvedType {
        val seen = hashSetOf<String>()
        fun erase(current: ResolvedType): ResolvedType {
            var erased = current
            while (erased.isTypeVariable) {
                val variable = erased.asTypeVariable().asTypeParameter().qualifiedName
                check(seen.add(variable)) { "Cyclic specialized erasure of $variable" }
                val sub = receiver.useThisTypeParametersOnTheGivenType(erased)
                erased = if (sub != erased) sub else erased.erasure()
            }
            return if (erased.isArray) ResolvedArrayType(erase(erased.asArrayType().componentType))
                else erased.erasure()
        }
        return erase(type)
    }

    private fun specializedParamDescriptor(
        receiver: ResolvedReferenceType,
        declaration: ResolvedMethodDeclaration,
    ): String = buildString {
        append('(')
        for (i in 0 until declaration.numberOfParams) {
            append(jvmTypeDescriptor(specializedErasure(receiver, declaration.getParam(i).type)))
        }
        append(')')
    }

    private fun resolveMethodOnProvenTypes(
        call: MethodCallExpr, receiver: ResolvedReferenceType, activeSolver: CombinedTypeSolver,
        selected: ResolvedMethodDeclaration?,
    ): ResolvedMethodDeclaration {
        val methods = candidates(receiver, call)
        check(methods.isNotEmpty()) { "No method with the required name and arity" }
        val args = call.arguments.map {
            val type = resolveExprType(it, activeSolver) ?: error("Unresolved argument")
            verifyReceiver(type)
            type
        }
        fun applicable(method: ResolvedMethodDeclaration, erased: Boolean): Boolean {
            val last = method.numberOfParams - 1
            val variadic = method.hasVariadicParameter()
            var matchesAll = true
            for ((index, argument) in args.withIndex()) {
                val type = method.getParam(minOf(index, last)).type
                val param = if (erased) specializedErasure(receiver, type) else specializeType(receiver, type)
                val arg = if (erased) argument.erasure() else argument
                val matched = if (variadic && index >= last) {
                    val component = param.asArrayType().componentType
                    val packed = args.size == last + 1 && param.isAssignableBy(arg)
                    component.isAssignableBy(arg) || packed
                } else param.isAssignableBy(arg)
                // Inspect every argument even after a mismatch. A later exception
                // invalidates the entire candidate set, never just this overload.
                if (!matched) matchesAll = false
            }
            return matchesAll
        }
        val matches = methods.filter { applicable(it, erased = false) }
        val chosen = if (selected != null &&
            isInheritedOrDeclared(receiver.typeDeclaration.orElseThrow(), selected.declaringType(), selected)
        ) {
            val key = projectMethod(selected)
            if (matches.any { projectMethod(it) == key }) selected else {
                // Receiver specialization can disprove a solver choice only when
                // no method type parameters still need inference.
                require(selected.typeParameters.isEmpty()) { "Selected generic declaration applicability is unproven" }
                matches.single()
            }
        } else matches.single()

        val chosenKey = projectMethod(chosen)
        require(methods.none {
            it.typeParameters.isNotEmpty() && projectMethod(it) != chosenKey && applicable(it, erased = true)
        }) { "Competing generic declaration applicability is unproven" }

        // Even a declaration excluded by argument matching can impose an override
        // obligation. Compare every owner outside the chosen declaration's lineage.
        val lineage = hierarchy(chosen.declaringType()).map { it.qualifiedName }.toSet()
        val parameters = chosenKey.descriptor.substringBefore(')')
        val specialized = specializedParamDescriptor(receiver, chosen)
        require(methods.none {
            it.declaringType().qualifiedName !in lineage && (
                jvmMethodDescriptor(it).substringBefore(')') == parameters ||
                specializedParamDescriptor(receiver, it) == specialized
            )
        }) { "Conflicting method owners" }
        return chosen
    }

    private data class PlannedShadowMethodRename(
        val methodDecl: MethodDeclaration,
        val oldName: String,
        val newName: String,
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
        val info = sdk.inspectSource(root)
        val table = sdk.mappingTable
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        if (table.isEmpty) {
            refusals.add(RuleRefusal("neo2fabric.map.ambiguous", root, 1,
                "Cannot prove Mojang owners without the paired SDK mapping tables."))
            return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = false)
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

        val parsedUnits = mutableListOf<Pair<Path, CompilationUnit>>()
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
            val conflictingImports = cu.imports.filterNot { it.isAsterisk }
                .groupBy { it.isStatic to it.name.identifier }.values.any { imports ->
                    imports.map { it.nameAsString }.distinct().size > 1 && imports.any { isMojangNs(it.nameAsString) }
                }
            if (conflictingImports) {
                refusals.add(RuleRefusal("neo2fabric.map.ambiguous", javaFile, 1,
                    "Conflicting explicit imports prevent unique SDK owner resolution."))
                continue
            }
            parsedUnits.add(javaFile to cu)

            val payload = "net.minecraft.network.protocol.common.custom.CustomPacketPayload"
            if (table.mapClass(payload) != null) {
                for (td in cu.findAll(TypeDeclaration::class.java)) {
                    val implTypes = when (td) {
                        is ClassOrInterfaceDeclaration -> td.implementedTypes
                        is RecordDeclaration -> td.implementedTypes
                        else -> emptyList()
                    }
                    if (implTypes.any { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == payload }) {
                        td.fullyQualifiedName.ifPresent { userCustomPayloadTypes.add(it) }
                    }
                }
            }
        }

        // JavaParser can return a different AST for a declaration in a sibling file.
        // Join uses by resolved owner and JVM signature before any unit is mutated.
        val projectTypes = parsedUnits.flatMap { (_, unit) ->
            unit.findAll(TypeDeclaration::class.java).mapNotNull { type ->
                type.fullyQualifiedName.orElse(null)?.let { it to type }
            }
        }.groupBy({ it.first }, { it.second })
        val projectOwners = projectTypes.keys
        val projectSimpleNames = projectOwners.mapTo(hashSetOf()) { it.substringAfterLast('.') }
        val mappedNames = table.methodsByOwnerAndName.keys.mapTo(hashSetOf()) { it.second }
        val mappedFieldNames = table.fieldsByOwnerAndName.keys.mapTo(hashSetOf()) { it.second }
        val projectRenames = mutableMapOf<ProjectMethod, String>()
        val applyUnits = mutableListOf<() -> Unit>()
        for ((javaFile, cu) in parsedUnits) {
            var fileChanged = false

            // Collect imports before mutating so lexical resolution stays accurate
            val explicitImports = linkedMapOf<String, String>()
            val wildcardMojangPackages = mutableListOf<String>()
            val staticImports = linkedMapOf<String, Pair<String, String>>()
            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                when {
                    !imp.isStatic && !imp.isAsterisk -> explicitImports[fqn.substringAfterLast('.')] = fqn
                    !imp.isStatic && imp.isAsterisk -> {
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
                val candidates = wildcardMojangPackages.map { "$it.$simple" }.distinct()
                    .filter { table.mapClass(it) != null }
                if (candidates.size > 1) {
                    refusals.add(RuleRefusal("neo2fabric.map.ambiguous", javaFile, 1,
                        "Multiple SDK wildcard imports supply the same type."))
                }
                return candidates.singleOrNull()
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
                        if (isMojangNs(raw) && table.mapClass(raw) != null) {
                            val head = raw.substringBefore('.')
                            if (isShadowedByValue(head, expr) || head in explicitImports || head in localTopLevelNames) return null
                            return raw
                        }
                        val outer = resolveStaticTypeChain(expr.scope) ?: return null
                        val nested = "$outer.${expr.nameAsString}"
                        if (table.mapClass(nested) != null) return nested
                        supertypes(outer).map { "$it.${expr.nameAsString}" }
                            .filter { table.mapClass(it) != null }.distinct().singleOrNull()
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
                        return supertypes(headMoj).map { "$it.$tail" }
                            .filter { table.mapClass(it) != null }.distinct().singleOrNull()
                    }
                    return runCatching { type.resolve().describe() }.getOrNull()?.substringBefore('<')
                }
                return resolveDeclaredTypeSimple(full)
                    ?: runCatching { type.resolve().describe() }.getOrNull()?.substringBefore('<')
            }

            fun ambiguous(node: Node, message: String) {
                refusals.add(RuleRefusal("neo2fabric.map.ambiguous", javaFile,
                    node.begin.map { it.line }.orElse(1), message))
            }

            fun <T> prove(node: Node, subject: String, action: () -> T): T? =
                runCatching(action).getOrElse { failure ->
                    ambiguous(node, "Cannot verify $subject (${failure.javaClass.simpleName}).")
                    null
                }

            fun verifiedEnclosing(site: Node): Boolean = prove(site, "enclosing ancestry") {
                var current: Node? = site
                while (true) {
                    val node = current ?: break
                    when (node) {
                        is ObjectCreationExpr -> if (node.anonymousClassBody.isPresent) verifyReceiver(node.type.resolve())
                        is TypeDeclaration<*> -> parentTypes(node).forEach { verifyReceiver(it.resolve()) }
                    }
                    current = node.parentNode.orElse(null)
                }
                true
            } == true

            fun directParentMojangTypes(td: TypeDeclaration<*>): List<String> =
                parentTypes(td).mapNotNull { resolveTypeFqn(it) }.filter { isMojangNs(it) }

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
                if (!verifiedEnclosing(call)) continue
                if (prove(call, "CreativeModeTab receiver ancestry") {
                        hierarchy(requireNotNull(solver).solveType(tabOwner))
                    } == null) continue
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

            fun <T> uniqueBinding(node: Node, bindings: List<T>): T? {
                val candidates = bindings.distinct()
                if (candidates.size > 1) ambiguous(node, "Multiple SDK declarations match this member.")
                return candidates.singleOrNull()
            }

            fun sdkOwner(name: String): String? {
                val canonical = name.replace('$', '.')
                if (!isMojangNs(canonical) || table.mapClass(canonical) == null) return null
                if (srcIndex != null && !srcIndex.containsSdkClass(canonical)) return null
                return canonical
            }

            // Names only establish relevance for a refusal. They cannot authorize a rewrite.
            val visibleOwners = buildSet<String> {
                addAll(explicitImports.values)
                addAll(staticImports.values.map { it.first })
                addAll(cu.imports.filter { it.isStatic && it.isAsterisk }.map { it.nameAsString })
                for (type in cu.findAll(ClassOrInterfaceType::class.java)) {
                    val fqn = resolveTypeFqn(type) ?: continue
                    add(fqn)
                    if (!isMojangNs(fqn)) {
                        runCatching { type.resolve().asReferenceType().allAncestors.map { it.qualifiedName } }
                            .getOrNull()?.let { addAll(it) }
                    }
                }
                for (td in cu.findAll(TypeDeclaration::class.java)) addAll(directParentMojangTypes(td))
            }.flatMap { listOf(it) + supertypes(it) }.toSet()

            fun relevant(member: String, scope: Expression?, field: Boolean = false): Boolean {
                val names = if (field) table.fieldsByOwnerAndName.keys else table.methodsByOwnerAndName.keys
                val direct = scope?.let { resolveStaticTypeChain(it) }
                val receiver = scope?.let { runCatching { it.calculateResolvedType().erasure().describe() }.getOrNull() }
                return names.any { (owner, name) ->
                    name == member && (owner == direct || owner == receiver || owner in visibleOwners ||
                        owner.substringBeforeLast('.') in wildcardMojangPackages)
                }
            }

            val projectUses = mutableListOf<Pair<Node, ProjectMethod>>()
            fun registerRename(method: MethodDeclaration, newName: String) {
                val key = runCatching { projectMethod(method.resolve()) }.getOrNull()
                if (key == null || key.name != method.nameAsString || key.owner !in projectOwners) {
                    ambiguous(method, "Cannot prove the project declaration for a mapped method.")
                } else if (projectRenames.putIfAbsent(key, newName) != null) {
                    ambiguous(method, "Multiple mappings claim the same project declaration.")
                }
            }

            fun bindDeclaration(node: Node, member: String, scope: Expression?,
                                declaration: ResolvedMethodDeclaration?,
                                arguments: Int?): NeoForgeToFabricSdkContext.MappedMethod? {
                if (declaration == null) {
                    if (relevant(member, scope)) ambiguous(node, "Cannot resolve a potential SDK method declaration.")
                    return null
                }
                val declaring = runCatching { declaration.declaringType().qualifiedName }.getOrNull()
                if (declaring == null) {
                    if (relevant(member, scope)) ambiguous(node, "Missing declaring type for SDK member.")
                    return null
                }
                if (declaring in projectOwners) {
                    if (member in mappedNames) {
                        val key = runCatching { projectMethod(declaration) }.getOrNull()
                        if (key == null || key.name != member) {
                            ambiguous(node, "Cannot verify the project method descriptor.")
                        } else {
                            projectUses.add(node to key)
                        }
                    }
                    return null
                }
                if (!isMojangNs(declaring)) return null
                val owner = sdkOwner(declaring)
                if (owner == null) {
                    if (relevant(member, scope)) ambiguous(node, "Unverified SDK owner.")
                    return null
                }
                if ((owner to member) !in table.methodsByOwnerAndName) return null
                val binding = runCatching {
                    val arity = declaration.numberOfParams
                    val variadic = declaration.hasVariadicParameter()
                    if (arguments != null) {
                        require(if (variadic) arguments >= arity - 1 else arguments == arity)
                    }
                    val desc = jvmMethodDescriptor(declaration)
                    require(declaration.name == member)
                    require(srcIndex == null || srcIndex.declaresMethod(owner, member, desc, variadic))
                    table.resolveUniqueMethod(owner, member, arity, descriptor = desc)
                }.getOrNull()
                if (binding == null) ambiguous(node, "Cannot prove a unique SDK declaration and descriptor.")
                return binding
            }

            // Static type names and checked creative-tab aliases have independent binding
            // evidence. An ordinary receiver has exactly one inference attempt. Never
            // reconstruct a failed binding from a spelling, accessor or guessed return type.
            fun resolveExprOwner(expr: Expression?): String? {
                if (expr == null) return null
                val known = if (expr in builderValues) "$tabOwner.Builder" else resolveStaticTypeChain(expr)
                if (known != null) {
                    val owner = sdkOwner(known) ?: return null
                    if (!verifiedEnclosing(expr)) return null
                    return prove(expr, "static receiver ancestry") {
                        hierarchy(requireNotNull(solver).solveType(owner))
                        owner
                    }
                }
                val resolved = prove(expr, "receiver type and ancestry") {
                    resolveExprType(expr, solver)?.also { verifyReceiver(it) }
                }
                if (resolved == null) {
                    // A candidate name can justify a refusal, never an inferred owner.
                    val member = when (val use = expr.parentNode.orElse(null)) {
                        is MethodCallExpr -> use.nameAsString
                        is MethodReferenceExpr -> use.identifier
                        is FieldAccessExpr -> use.nameAsString
                        else -> return null
                    }
                    if (relevant(member, expr) || relevant(member, expr, field = true)) {
                        ambiguous(expr, "Cannot resolve the receiver of a potential SDK member rewrite.")
                    }
                    return null
                }
                if (!resolved.isReferenceType) return null
                val owner = sdkOwner(resolved.asReferenceType().qualifiedName) ?: return null
                return owner.takeIf { verifiedEnclosing(expr) }
            }

            fun resolveAnyExprFqn(expr: Expression): String? = runCatching {
                val resolved = expr.calculateResolvedType()
                when {
                    resolved.isReferenceType -> resolved.asReferenceType().qualifiedName
                    resolved.isPrimitive -> resolved.asPrimitive().describe()
                    else -> null
                }
            }.getOrNull()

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
                    val staticOwner = resolveStaticTypeChain(scopeExpr)?.let(::sdkOwner)
                    val regKey = staticOwner?.let { tagCreateHelperMap[it] }
                    if (regKey != null) {
                        if (resolveExprOwner(scopeExpr) == null) continue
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
                    val owner = resolveExprOwner(scopeExpr)
                    val allBlockOwners = if (owner == null) emptyList() else listOf(owner) + supertypes(owner)
                    if ("net.minecraft.world.level.block.Block" in allBlockOwners ||
                        "net.minecraft.world.level.block.state.BlockBehaviour" in allBlockOwners
                    ) {
                        plannedVanillaPatches.add(PlannedVanillaPatchRewrite(call, "block-sound-type"))
                        continue
                    }
                }
                // Detect NeoForge IBlockStateExtension.getSoundType(LevelReader, BlockPos, Entity)
                if (oldName == "getSoundType" && call.arguments.size == 3 && scopeExpr != null) {
                    val owner = resolveExprOwner(scopeExpr)
                    val allStateOwners = if (owner == null) emptyList() else listOf(owner) + supertypes(owner)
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
                        val isCustomPayload = argFqn != null && (argFqn in userCustomPayloadTypes ||
                            argFqn == "net.minecraft.network.protocol.common.custom.CustomPacketPayload" ||
                            "net.minecraft.network.protocol.common.custom.CustomPacketPayload" in supertypes(argFqn))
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

                if (oldName !in mappedNames && oldName != "forName") continue
                val selected = runCatching { call.resolve() }.getOrNull()
                val resolvedDecl = if (oldName in mappedNames) {
                    val (bounds, owners) = prove(call, "method candidates for $oldName") {
                        val active = requireNotNull(solver)
                        val receiver = scopeExpr?.let { scope ->
                            val staticOwner = resolveStaticTypeChain(scope)
                            if (staticOwner != null) ReferenceTypeImpl(active.solveType(staticOwner))
                            else resolveExprType(scope, active)
                        }
                        val bounds = when {
                            receiver != null -> receiverBounds(receiver)
                            scopeExpr != null -> error("Unresolved method receiver")
                            else -> listOf(implicitReceiver(call, active, selected?.isStatic == true))
                        }
                        // Prove every bound before requiring a unique mapping receiver.
                        // JavaParser may select an external method even on a mixed hierarchy.
                        val owners = bounds.flatMap { bound ->
                            val rootType = bound.typeDeclaration.orElseThrow()
                            hierarchy(rootType).filter { suppliesName(rootType, it, oldName) }
                                .map { it.qualifiedName }
                        }
                        bounds to owners
                    } ?: continue
                    if (owners.isNotEmpty() && owners.none { isMojangNs(it) || it in projectOwners }) {
                        // A visible SDK import cannot make an external-only call relevant.
                        if (oldName != "forName") continue
                        selected
                    } else {
                        if (!verifiedEnclosing(call)) continue
                        prove(call, "method candidates for $oldName") {
                            val active = requireNotNull(solver)
                            val target = bounds.single()
                            val method = resolveMethodOnProvenTypes(call, target, active, selected)
                            if (scopeExpr == null && selected?.isStatic == true && !method.isStatic) {
                                // A discarded static interface method proves no enclosing instance.
                                check(implicitReceiver(call, active, false).qualifiedName == target.qualifiedName)
                            }
                            method
                        }
                    }
                } else selected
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
                val mapped = bindDeclaration(call, oldName, scopeExpr, resolvedDecl, call.arguments.size) ?: continue
                val owner = mapped.ownerMojang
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
                if (oldName !in mappedFieldNames) continue
                val resolved = runCatching { fa.resolve() }.getOrNull()
                val fieldDecl = prove(fa, "field receiver and ancestry") {
                    val staticOwner = resolveStaticTypeChain(fa.scope)
                    val receiver = if (staticOwner != null) ReferenceTypeImpl(requireNotNull(solver).solveType(staticOwner))
                        else resolveExprType(fa.scope, solver)
                    if (receiver != null) verifyReceiver(receiver)
                    else if (resolved != null && resolved.isField && isMojangNs(resolved.asField().declaringType().qualifiedName)) {
                        error("Unresolved field receiver")
                    }
                    when {
                        resolved != null -> if (resolved.isField) resolved.asField() else null
                        receiver != null && receiver.isReferenceType ->
                            receiver.asReferenceType().typeDeclaration.orElseThrow().getField(oldName)
                        else -> null
                    }
                }
                if (resolved == null && fieldDecl == null) {
                    if (relevant(oldName, fa.scope, field = true)) ambiguous(fa, "Cannot resolve an SDK field.")
                    continue
                }
                if (fieldDecl == null) continue
                val declaring = fieldDecl.declaringType().qualifiedName
                val owner = sdkOwner(declaring) ?: continue
                if (!verifiedEnclosing(fa)) continue
                val mapped = table.resolveUniqueField(owner, oldName)
                if (mapped == null) {
                    if ((owner to oldName) in table.fieldsByOwnerAndName) ambiguous(fa, "No unique SDK field declaration.")
                    continue
                }
                recordSdkWidenedField(mapped)
                if (mapped.yarnName != oldName) {
                    plannedFields.add(PlannedFieldRename(fa, owner, oldName, mapped.yarnName))
                }
            }

            // JavaParser can represent a bound local in Optional<T>.filter(local::method)
            // as a TypeExpr. Resolve the lexical symbol and exact Predicate<T> signature
            // together. The method must exist on the declaration, including its return type.
            fun optionalPredicate(ref: MethodReferenceExpr, call: MethodCallExpr): ResolvedMethodDeclaration? {
                val context = com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
                    .getContext(ref, requireNotNull(solver))
                val symbol = context.solveSymbol(ref.scope.toString())
                if (!symbol.isSolved) return null
                val receiver = symbol.correspondingDeclaration.type.asReferenceType().typeDeclaration.orElseThrow()
                val optional = call.scope.orElseThrow().calculateResolvedType().asReferenceType()
                if (optional.qualifiedName != "java.util.Optional") return null
                val parameter = optional.typeParametersValues().single().erasure().describe()
                return receiver.allMethods.map { it.declaration }.singleOrNull { method ->
                    method.name == ref.identifier && !method.isStatic && method.numberOfParams == 1 &&
                        !method.hasVariadicParameter() && method.returnType.describe() == "boolean" &&
                        method.getParam(0).type.erasure().describe() == parameter
                }
            }

            // A bound local can be parsed as TypeExpr. For an explicitly typed
            // initializer, use its functional signature to distinguish overloads.
            fun initializedReference(ref: MethodReferenceExpr, variable: VariableDeclarator): ResolvedMethodDeclaration {
                val scope = ref.scope
                val boundName = (scope is TypeExpr || scope is NameExpr) &&
                    isShadowedByValue(scope.toString(), ref)
                val unbound = scope is TypeExpr && !boundName
                val receiverType = when {
                    boundName -> com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
                        .getContext(ref, requireNotNull(solver)).solveSymbol(scope.toString())
                        .correspondingDeclaration.type
                    scope is TypeExpr -> scope.type.resolve()
                    else -> scope.calculateResolvedType()
                }
                if (!receiverType.isReferenceType) return ref.resolve()
                val receiver = receiverType.asReferenceType()
                if (receiver.qualifiedName !in projectOwners) return ref.resolve()
                val declared = receiver.typeDeclaration.orElseThrow().declaredMethods.filter { it.name == ref.identifier }
                if (declared.isEmpty()) return ref.resolve()

                val functional = variable.type.resolve().asReferenceType()
                val sam = functional.typeDeclaration.orElseThrow().allMethods.map { it.declaration }
                    .single { it.isAbstract && !it.isStatic }
                val parameters = (0 until sam.numberOfParams).map {
                    specializeType(functional, sam.getParam(it).type).erasure().describe()
                }
                val result = specializeType(functional, sam.returnType).erasure().describe()
                return declared.single { method ->
                    val inputs = buildList {
                        if (unbound && !method.isStatic) add(receiver.qualifiedName)
                        for (i in 0 until method.numberOfParams) add(method.getParam(i).type.erasure().describe())
                    }
                    (unbound || !method.isStatic) && !method.hasVariadicParameter() &&
                        inputs == parameters && method.returnType.erasure().describe() == result
                }
            }

            val plannedMethodRefs = mutableListOf<PlannedMethodRefRename>()
            for (mref in cu.findAll(MethodReferenceExpr::class.java)) {
                val oldName = mref.identifier
                if (oldName == "new") continue
                val parent = mref.parentNode.orElse(null)
                val declaration = runCatching {
                    if (parent is VariableDeclarator && oldName in mappedNames && parent.initializer.orElse(null) === mref) {
                        initializedReference(mref, parent)
                    } else if (parent is MethodCallExpr && parent.nameAsString == "filter" && parent.arguments.singleOrNull() === mref &&
                        mref.scope is TypeExpr && isShadowedByValue(mref.scope.toString(), mref) &&
                        parent.scope.orElse(null)?.calculateResolvedType()?.asReferenceType()?.qualifiedName == "java.util.Optional"
                    ) optionalPredicate(mref, parent) else mref.resolve()
                }.getOrNull()
                if (oldName in mappedNames && (declaration != null || relevant(oldName, mref.scope))) {
                    if (!verifiedEnclosing(mref)) continue
                    prove(mref, "method reference receiver ancestry") {
                        val scope = mref.scope
                        val type = if (scope is TypeExpr && isShadowedByValue(scope.toString(), mref)) {
                            com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
                                .getContext(mref, requireNotNull(solver)).solveSymbol(scope.toString())
                                .correspondingDeclaration.type
                        } else if (scope is TypeExpr) scope.type.resolve()
                        else requireNotNull(resolveExprType(scope, solver))
                        verifyReceiver(type)
                    }
                }
                val mapped = bindDeclaration(mref, oldName, mref.scope, declaration, null) ?: continue
                if (mapped.yarnName != oldName) {
                    plannedMethodRefs.add(PlannedMethodRefRename(mref, mapped.ownerMojang, oldName, mapped.yarnName))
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
                val mapped = uniqueBinding(ne, supers.mapNotNull { sdkOwner(it)?.let { key ->
                    table.resolveUniqueField(key, oldName)
                } }) ?: continue
                if (!verifiedEnclosing(ne)) continue
                recordSdkWidenedField(mapped)
                if (mapped.yarnName != oldName) {
                    plannedInheritedFields.add(PlannedInheritedFieldRename(ne, mapped.ownerMojang, oldName, mapped.yarnName))
                }
            }

            // Resolve each edge in its declaring unit. The leaf's imports cannot
            // establish ownership for a parent declared in another source file.
            fun overrideRoots(site: Node, parents: List<ClassOrInterfaceType>): Set<String> {
                val roots = linkedSetOf<String>()
                val visiting = hashSetOf<String>()
                val complete = hashSetOf<String>()
                fun visit(edges: List<ClassOrInterfaceType>, direct: Boolean) {
                    for (parent in edges) {
                        val projectCandidate = parent.nameAsString in projectSimpleNames
                        if (projectCandidate && !parent.scope.isPresent) {
                            val imports = parent.findCompilationUnit().orElseThrow().imports
                                .filter { !it.isAsterisk && it.name.identifier == parent.nameAsString }
                                .map { it.nameAsString }.distinct()
                            if (imports.size > 1) {
                                ambiguous(site, "Multiple explicit imports claim a project override ancestor.")
                                continue
                            }
                        }
                        val owner = if (direct && !projectCandidate) {
                            resolveTypeFqn(parent)
                        } else {
                            runCatching { parent.resolve().asReferenceType().qualifiedName }.getOrNull()
                        }
                        if (owner == null) {
                            if (projectCandidate || !direct) {
                                ambiguous(site, "Cannot resolve a project override ancestor.")
                            }
                            continue
                        }
                        val declarations = projectTypes[owner]
                        if (declarations == null) {
                            if (isMojangNs(owner)) roots.add(owner)
                            continue
                        }
                        if (owner in complete) continue
                        val declaration = declarations.singleOrNull()
                        if (declaration == null || !visiting.add(owner)) {
                            ambiguous(site, "Ambiguous or cyclic project override ancestry.")
                            continue
                        }
                        visit(parentTypes(declaration), direct = false)
                        visiting.remove(owner)
                        complete.add(owner)
                    }
                }
                visit(parents, direct = true)
                return roots
            }

            val plannedOverrides = mutableListOf<PlannedOverrideRename>()
            fun planOverrides(
                site: Node, parents: List<ClassOrInterfaceType>, methods: List<MethodDeclaration>, ownerLabel: String
            ) {
                val overrides = methods.filter { !it.isPrivate && !it.isStatic &&
                    (it.nameAsString in mappedNames || it.nameAsString == "onDestroyedByPlayer") }
                if (overrides.isEmpty() || !verifiedEnclosing(site)) return
                val allSupers = overrideRoots(site, parents).flatMap { listOf(it) + supertypes(it) }.distinct()
                for (method in overrides) {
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
                                "[UNSUPPORTED_LOADER_API] NeoForge IBlockExtension.onDestroyedByPlayer override in $ownerLabel has no lossless equivalent on Fabric Block."
                            )
                        )
                        continue
                    }
                    val owners = allSupers.filter { sup ->
                        table.methodsByOwnerAndName[sup to oldName].orEmpty().any { it.paramCount == method.parameters.size }
                    }
                    if (owners.isEmpty()) continue
                    val descriptor = runCatching { jvmMethodDescriptor(method.resolve()) }.getOrNull()
                    if (descriptor == null) {
                        ambiguous(method, "Cannot verify the project override descriptor.")
                        continue
                    }
                    val mapped = uniqueBinding(method, owners.mapNotNull { sup ->
                        val candidates = table.methodsByOwnerAndName.getValue(sup to oldName)
                        if (candidates.none { it.mojangDesc == descriptor }) {
                            if (candidates.any { it.mojangDesc.substringBefore(')') == descriptor.substringBefore(')') }) {
                                ambiguous(method, "Override return descriptor differs from the SDK declaration.")
                            }
                            return@mapNotNull null
                        }
                        val binding = table.resolveUniqueMethod(sup, oldName, method.parameters.size, descriptor = descriptor)
                        if (binding == null || sdkOwner(sup) == null) {
                            ambiguous(method, "Cannot prove a unique SDK override declaration.")
                            return@mapNotNull null
                        }
                        binding
                    }) ?: continue
                    if (mapped.yarnName != oldName) {
                        plannedOverrides.add(PlannedOverrideRename(method, oldName, mapped.yarnName))
                    }
                }
            }
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                planOverrides(td, parentTypes(td), td.methods, "'${td.nameAsString}'")
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                val anonBody = oce.anonymousClassBody.orElse(null) ?: continue
                planOverrides(oce, listOf(oce.type), anonBody.filterIsInstance<MethodDeclaration>(),
                    "anonymous '${oce.type.nameAsString}'")
            }

            // Annotation parameter renaming for net.minecraft.* annotations (e.g. @GameTest(template = ...) -> templateName)
            val plannedAnnPairs = mutableListOf<PlannedAnnotationPairRename>()
            for (ann in cu.findAll(NormalAnnotationExpr::class.java)) {
                val annFqn = resolveDeclaredTypeSimple(ann.nameAsString) ?: continue
                if (sdkOwner(annFqn) == null) continue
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

            for (plan in plannedOverrides) {
                if (plan.node.parentNode.orElse(null) is TypeDeclaration<*>) {
                    registerRename(plan.node, plan.newName)
                }
            }
            for (plan in plannedShadowMethods) registerRename(plan.methodDecl, plan.newName)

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

            applyUnits.add {
                for ((node, key) in projectUses) {
                    val newName = projectRenames[key] ?: continue
                    when (node) {
                        is MethodCallExpr -> plannedMethods.add(PlannedMethodRename(node, key.owner, key.name, newName))
                        is MethodReferenceExpr -> plannedMethodRefs.add(PlannedMethodRefRename(node, key.owner, key.name, newName))
                    }
                }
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
                            val yarnOwner = table.mapClass(ownerFqn) ?: continue
                            val mappedField = table.resolveUniqueField(ownerFqn, member, supertypes(ownerFqn))?.yarnName
                            val mappedMethod = table.resolveUniqueMethod(ownerFqn, member, null, supertypes(ownerFqn))?.yarnName
                            val yarnMember = listOfNotNull(mappedField, mappedMethod).singleOrNull()
                            if (yarnMember == null) {
                                ambiguous(imp, "No unique SDK binding for static import.")
                                continue
                            }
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
                            while (true) {
                                val current = child ?: break
                                rewrittenTypeNodes.add(current)
                                child = current.scope.orElse(null)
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
                            supertypes(outerMoj).map { "$it.$nestedRest" }
                                .filter { table.mapClass(it) != null }.distinct().singleOrNull() ?: continue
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
                                while (true) {
                                    val current = child ?: break
                                    rewrittenTypeNodes.add(current)
                                    child = current.scope.orElse(null)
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
                            while (true) {
                                val current = child ?: break
                                rewrittenTypeNodes.add(current)
                                child = current.scope.orElse(null)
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
        }

        for (applyUnit in applyUnits) applyUnit()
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
            val target = mcTargets.singleOrNull()
            if (target == null || table.mapClass(target) == null || targetOwners.distinct().size != 1) {
                refusals.add(RuleRefusal("neo2fabric.map.ambiguous", javaFile, mixinAnn.begin.map { it.line }.orElse(1),
                    "Mixin members require one SDK-backed target owner."))
                continue
            }
            val targetPool = (listOf(target) + supertypes(target)).distinct()

            // Map @Shadow fields
            for (fd in td.fields) {
                if (fd.annotations.none { it.nameAsString == "Shadow" }) continue
                for (v in fd.variables) {
                    val oldName = v.nameAsString
                    val mapped = table.resolveUniqueField(target, oldName, targetPool.drop(1))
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
                    if (targetPool.any { (it to oldName) in table.methodsByOwnerAndName }) {
                        val descriptor = runCatching { jvmMethodDescriptor(method.resolve()) }.getOrNull()
                        val mapped = descriptor?.let {
                            table.resolveUniqueMethod(target, oldName, method.parameters.size, targetPool.drop(1), descriptor = it)
                        }
                        if (mapped == null) {
                            refusals.add(RuleRefusal("neo2fabric.map.ambiguous", javaFile, method.begin.map { it.line }.orElse(1),
                                "Cannot verify the Mixin method descriptor against the target SDK."))
                        } else if (mapped.yarnName != oldName) {
                            outShadowMethods.add(PlannedShadowMethodRename(method, oldName, mapped.yarnName))
                        }
                    }
                }

                for (ann in method.annotations) {
                    val annName = ann.nameAsString
                    when {
                        annName == "Accessor" -> {
                            val lit = singleOrValueStringLiteral(ann)
                            if (lit != null) {
                                val mapped = table.resolveUniqueField(target, lit.value, targetPool.drop(1))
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
                                val mappedPair = candidates.mapNotNull { cand ->
                                    table.resolveUniqueField(target, cand, targetPool.drop(1))?.let { cand to it }
                                }.singleOrNull()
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
                                    val mapped = table.resolveUniqueMethod(target, cand, method.parameters.size, targetPool.drop(1))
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
            val mapped = table.resolveUniqueMethod(targetPool.first(), raw, null, targetPool.drop(1)) ?: return null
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
        val mapped = table.resolveUniqueMethod(targetPool.first(), methodName, arity, targetPool.drop(1), paramTypes, desc)
            ?: return null
        val yarnName = mapped.yarnName
        return "$yarnName$yarnDesc"
    }
}

package com.modporter.rules.forge1165to1182

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedFieldDeclaration
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration

/**
 * Explicit source closure for atomic registry + material consumers. Both compilation units
 * are attributed against separately verified stock SDKs and TCon artifacts. It certifies only
 * the supported loader registration path, not modifier body equivalence. Caller must complete
 * all remaining target code, independently prove the unchanged suppliers, and re-attribute the
 * complete staged target before handing application to a transactional pass.
 */
internal class TConAtomicStaticTraitRegistration(
    private val sourceApi: TypeSolver,
    private val targetApi: TypeSolver
) {
    data class Binding(val field: TConLazyTraitArguments.Handle, val id: String, val supplierType: String)
    data class Plan(
        val bindingOrder: List<Binding>,
        val traits: List<TConLazyTraitArguments.Plan>
    )

    private data class Registry(
        val modNamespace: String, val registrar: TConLazyTraitArguments.Handle, val bindings: List<Binding>,
        val calls: List<MethodCallExpr>
    )

    fun verify(
        old: CompilationUnit, staged: CompilationUnit,
        independentlyProvenSuppliers: Set<String>
    ): Plan? = runCatching {
        // The attested suppliers remain a separate input (for example color and constructor
        // preservation); the registry pass never makes that decision from a same-name class.
        if (!contracts(sourceApi, true) || !contracts(targetApi, false)) return null
        val source = inspect(old, true) ?: return null
        val target = inspect(staged, false) ?: return null
        if (source.modNamespace != target.modNamespace || source.registrar != target.registrar ||
            source.bindings != target.bindings || source.bindings.any { it.supplierType !in independentlyProvenSuppliers } ||
            source.calls.size != target.calls.size) return null
        val matcher = TConLazyTraitArguments(sourceApi, targetApi)
        val handles = source.bindings.map { it.field }.toSet()
        val linked = source.calls.zip(target.calls).map { (from, to) ->
            val plan = matcher.planLegacyCall(from, handles) ?: return null
            if (!matcher.validateStagedCall(to, plan)) return null
            plan
        }
        if (linked.isEmpty()) return null
        if (!closedUse(old, handles, linked.flatMap { it.edits }.map { it.range }.toSet(), true) ||
            !closedUse(staged, handles, target.calls.flatMap { call ->
                call.arguments.drop(if (call.nameAsString == "addTraits") 2 else 1).map { it.range.orElseThrow() }
            }.toSet(), false)) return null
        Plan(source.bindings, linked)
    }.getOrNull()

    /** This proves an already-native scoped registration, without judging any supplier body. */
    fun existingNativeBindings(unit: CompilationUnit): List<Binding>? = runCatching {
        if (!contracts(targetApi, false)) return null
        inspect(unit, false)?.bindings
    }.getOrNull()

    data class Edit(val start: Int, val end: Int, val before: String, val after: String)
    data class Proposal(val sourceSha256: String, val editPlan: List<Edit>) {
        fun stage(raw: String): String {
            require(digest(raw) == sourceSha256) { "Registration source preimage drift" }
            val out = StringBuilder(raw)
            for (e in editPlan.sortedByDescending { it.start }) {
                require(out.substring(e.start, e.end) == e.before) { "Registration edit preimage drift" }
                out.replace(e.start, e.end, e.after)
            }
            return out.toString()
        }
    }

    /** Generate only the registry/material slice. The caller still checks the entire target via verify(). */
    fun propose(raw: String, old: CompilationUnit, independentlyProvenSuppliers: Set<String>): Proposal? = runCatching {
        if (old.tokenRange.orElseThrow().toString().trimEnd() != raw.trimEnd() ||
            !contracts(sourceApi, true) || !contracts(targetApi, false)) return null
        val source = inspect(old, true) ?: return null
        if (source.bindings.any { it.supplierType !in independentlyProvenSuppliers }) return null
        val keys = source.bindings.map { it.field }.toSet()
        val matcher = TConLazyTraitArguments(sourceApi, targetApi)
        val lazyEdits = source.calls.flatMap { matcher.planLegacyCall(it, keys)?.edits ?: return null }
        if (lazyEdits.isEmpty() || !closedUse(old, keys, lazyEdits.map { it.range }.toSet(), true)) return null

        val edits = mutableListOf<Edit>()
        val fields = (old.types.single() as ClassOrInterfaceDeclaration).fields
            .flatMap { it.variables }.associateBy { it.nameAsString }
        val registry = fields.getValue(source.registrar.field)
        val init = methodInitializer(registry) ?: return null
        val registryDeclarations = mutableSetOf(registry.type.range.orElseThrow())
        edits += canonicalEdit(raw, registry.type.range.orElseThrow(), registry.type.toString(), newRegistrar)
        edits += canonicalEdit(raw, init.range.orElseThrow(), init.toString(),
            "$newRegistrar.create(${init.arguments.last()})")
        for (binding in source.bindings) {
            val varType = fields.getValue(binding.field.field).type.asClassOrInterfaceType()
            val arguments = varType.typeArguments.orElse(null) ?: return null
            if (arguments.size != 1) return null
            val range = varType.range.orElseThrow()
            registryDeclarations += range
            edits += canonicalEdit(raw, range, varType.toString(), "$newHolder<${arguments.single()}>")
        }
        for (plan in lazyEdits) edits += canonicalEdit(raw, plan.range, plan.oldExpression, plan.receiver)

        // Remove only the two unambiguously consumed old import declarations. Anything else
        // referring to these Forge types belongs to a different migration pass.
        val consumedImports = setOf(oldRegistrar, oldHolder)
        val consumedSimple = consumedImports.map { it.substringAfterLast('.') }.toSet()
        if (old.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any {
                it.nameAsString in consumedSimple && it.range.orElse(null) !in registryDeclarations
            }) return null
        val extras = old.findAll(NameExpr::class.java).filter { it.nameAsString in consumedSimple }
        val expected = setOf(init.scope.orElseThrow().range.orElseThrow())
        if (extras.any { it.range.orElseThrow() !in expected }) return null
        for (imp in old.imports.filter { it.nameAsString in consumedImports }) {
            if (imp.isAsterisk || imp.isStatic) return null
            edits += canonicalEdit(raw, imp.range.orElseThrow(), "import ${imp.nameAsString};", "")
        }
        val sorted = edits.sortedBy { it.start }
        if (sorted.zipWithNext().any { (a,b) -> a.end > b.start }) return null
        Proposal(digest(raw), sorted)
    }.getOrNull()

    private fun canonicalEdit(raw: String, range: com.github.javaparser.Range, before: String, after: String): Edit {
        fun offset(line: Int, col: Int): Int {
            var i = 0
            repeat(line - 1) { i = raw.indexOf('\n', i) + 1; require(i > 0) }
            return i + col - 1
        }
        val start = offset(range.begin.line, range.begin.column)
        val end = offset(range.end.line, range.end.column) + 1
        require(raw.substring(start, end) == before) { "Non-canonical registration spelling left untouched" }
        return Edit(start, end, before, after)
    }

    private fun inspect(u: CompilationUnit, old: Boolean): Registry? {
        if (u.types.size != 1) return null
        val c = u.types.single() as? ClassOrInterfaceDeclaration ?: return null
        val scopeName = c.resolve().qualifiedName
        if (listOf("net.minecraft", "net.minecraftforge", "slimeknights.tconstruct", "slimeknights.mantle")
            .any { scopeName == it || scopeName.startsWith("$it.") }) return null
        val annotations = c.annotations.filter { it.resolve().qualifiedName == modAnnotation }
        val a = annotations.singleOrNull() as? SingleMemberAnnotationExpr ?: return null
        val namespace = (a.memberValue as? StringLiteralExpr)?.asString() ?: return null
        if (!namespace.matches(Regex("[a-z][a-z0-9_]{1,63}"))) return null

        val reg = if (old) oldRegistrar else newRegistrar
        val holder = if (old) oldHolder else newHolder
        val declaredFields = c.fields.flatMap { f -> f.variables.map { it to f } }
        val variable = declaredFields.singleOrNull { (v, _) -> named(v.type.resolve(), reg) } ?: return null
        if (!variable.second.isPrivate || !variable.second.isStatic || !variable.second.isFinal ||
            variable.second.variables.size != 1) return null
        val registrar = TConLazyTraitArguments.Handle(scopeName, variable.first.nameAsString)
        val initCall = methodInitializer(variable.first) ?: return null
        if (!factory(initCall.resolve(), reg, old) || initCall.scope.isEmpty) return null
        if (old) {
            val arg = initCall.arguments.firstOrNull() as? ClassExpr ?: return null
            if (!named(arg.type.resolve(), modifier)) return null
        }
        val factoryName = initCall.arguments.lastOrNull() as? StringLiteralExpr ?: return null
        if (factoryName.asString() != namespace) return null

        val usedByRegistration = mutableSetOf<com.github.javaparser.Range>()
        val bindings = declaredFields.filter { (v, _) -> named(v.type.resolve(), holder) }.map { (v, f) ->
            if (!f.isPrivate || !f.isStatic || !f.isFinal || f.variables.size != 1) return null
            val call = methodInitializer(v) ?: return null
            if (!registerEntry(call.resolve(), reg, holder) || call.arguments.size != 2 ||
                fieldKey(call.scope.orElse(null)) != registrar) return null
            val key = (call.getArgument(0) as? StringLiteralExpr)?.asString() ?: return null
            if (!key.matches(Regex("[a-z0-9_./-]+"))) return null
            val supplier = call.getArgument(1) as? MethodReferenceExpr ?: return null
            if (supplier.identifier != "new" || supplier.typeArguments.isPresent) return null
            val typeName = (supplier.scope as? TypeExpr)?.type?.resolve()
                ?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName ?: return null
            usedByRegistration += call.scope.get().range.orElseThrow()
            Binding(TConLazyTraitArguments.Handle(scopeName, v.nameAsString), "$namespace:$key", typeName)
        }
        if (bindings.isEmpty() || bindings.map { it.id }.distinct().size != bindings.size) return null

        val ctor = c.constructors.singleOrNull() ?: return null
        val bind = earlyBusBinding(ctor, registrar, reg) ?: return null
        usedByRegistration += bind.scope.get().range.orElseThrow()
        if (!referencesOnly(u, setOf(registrar), usedByRegistration)) return null

        val calls = u.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "addTraits" || it.nameAsString == "addDefaultTraits"
        }
        return Registry(namespace, registrar, bindings, calls)
    }

    private fun earlyBusBinding(c: ConstructorDeclaration, registrar: TConLazyTraitArguments.Handle, reg: String): MethodCallExpr? {
        if (!c.isPublic || c.parameters.isNotEmpty() || c.body.statements.size != 1) return null
        val statement = c.body.statements.single() as? ExpressionStmt ?: return null
        val call = statement.expression as? MethodCallExpr ?: return null
        if (fieldKey(call.scope.orElse(null)) != registrar || !registerBus(call.resolve(), reg) ||
            call.arguments.size != 1) return null
        val bus = call.getArgument(0) as? MethodCallExpr ?: return null
        if (!busMethod(bus.resolve(), "getModEventBus", false, eventBus) || bus.arguments.isNotEmpty()) return null
        val factory = bus.scope.orElse(null) as? MethodCallExpr ?: return null
        if (!busMethod(factory.resolve(), "get", true, loaderContext) || factory.arguments.isNotEmpty()) return null
        return call
    }

    private fun closedUse(
        u: CompilationUnit, handles: Set<TConLazyTraitArguments.Handle>, ranges: Set<com.github.javaparser.Range>, old: Boolean
    ): Boolean {
        val refs = if (old) u.findAll(MethodCallExpr::class.java).filter { it.range.orElse(null) in ranges }
            .map { it.scope.orElseThrow().range.orElseThrow() }.toSet() else ranges
        return refs.size == ranges.size && referencesOnly(u, handles, refs)
    }

    private fun referencesOnly(
        u: CompilationUnit, handles: Set<TConLazyTraitArguments.Handle>, allowed: Set<com.github.javaparser.Range>
    ): Boolean {
        // Refuse unresolved potential lookalikes rather than silently under-count lexical escapes.
        val names = handles.map { it.field }.toSet()
        val relevant = u.findAll(NameExpr::class.java).filter { it.nameAsString in names } +
            u.findAll(FieldAccessExpr::class.java).filter { it.nameAsString in names }
        val matched = relevant.filter { fieldKey(it) in handles }.map { it.range.orElseThrow() }.toSet()
        return matched == allowed
    }

    private fun fieldKey(e: Expression?): TConLazyTraitArguments.Handle? {
        val f: ResolvedFieldDeclaration = when (e) {
            is NameExpr -> e.resolve().let { if (!it.isField) return null else it.asField() }
            is FieldAccessExpr -> e.resolve().let { if (!it.isField) return null else it.asField() }
            else -> return null
        }
        return TConLazyTraitArguments.Handle(f.declaringType().qualifiedName, f.name)
    }

    private fun methodInitializer(v: VariableDeclarator) = v.initializer.orElse(null) as? MethodCallExpr
    private fun named(t: com.github.javaparser.resolution.types.ResolvedType, name: String): Boolean =
        t.isReferenceType && t.asReferenceType().qualifiedName == name
    private fun returns(m: ResolvedMethodDeclaration, name: String): Boolean = named(m.returnType, name)
    private fun owner(m: ResolvedMethodDeclaration, name: String): Boolean =
        m.declaringType().qualifiedName == name && m.toAst().isEmpty &&
            m.accessSpecifier() == com.github.javaparser.ast.AccessSpecifier.PUBLIC
    private fun factory(m: ResolvedMethodDeclaration, reg: String, old: Boolean): Boolean =
        owner(m, reg) && m.name == "create" && m.isStatic && returns(m, reg) &&
            m.numberOfParams == (if (old) 2 else 1) &&
            (!old || named(m.getParam(0).type, "java.lang.Class")) &&
            named(m.getParam(m.numberOfParams-1).type, "java.lang.String")
    private fun registerEntry(m: ResolvedMethodDeclaration, reg: String, holder: String): Boolean =
        owner(m, reg) && m.name == "register" && !m.isStatic && returns(m, holder) &&
            m.numberOfParams == 2 && named(m.getParam(0).type, "java.lang.String") &&
            named(m.getParam(1).type, "java.util.function.Supplier")
    private fun registerBus(m: ResolvedMethodDeclaration, reg: String): Boolean =
        owner(m, reg) && m.name == "register" && !m.isStatic && m.returnType.isVoid &&
            m.numberOfParams == 1 && named(m.getParam(0).type, eventBus)
    private fun busMethod(m: ResolvedMethodDeclaration, name: String, static: Boolean, ret: String): Boolean =
        owner(m, loaderContext) && m.name == name && m.isStatic == static &&
            m.numberOfParams == 0 && returns(m, ret)

    private fun contracts(solver: TypeSolver, old: Boolean): Boolean {
        val reg = if (old) oldRegistrar else newRegistrar
        val holder = if (old) oldHolder else newHolder
        val methods = solver.solveType(reg).declaredMethods
        val bus = solver.solveType(loaderContext).declaredMethods
        return methods.count { factory(it, reg, old) } == 1 &&
            methods.count { registerEntry(it, reg, holder) } == 1 && methods.count { registerBus(it, reg) } == 1 &&
            bus.count { busMethod(it, "getModEventBus", false, eventBus) } == 1 &&
            bus.count { busMethod(it, "get", true, loaderContext) } == 1
    }

    private companion object {
        fun digest(raw: String): String = java.util.HexFormat.of().formatHex(
            java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)))

        const val oldRegistrar = "net.minecraftforge.registries.DeferredRegister"
        const val newRegistrar = "slimeknights.tconstruct.library.modifiers.util.ModifierDeferredRegister"
        const val oldHolder = "net.minecraftforge.fml.RegistryObject"
        const val newHolder = "slimeknights.tconstruct.library.modifiers.util.StaticModifier"
        const val modifier = "slimeknights.tconstruct.library.modifiers.Modifier"
        const val loaderContext = "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext"
        const val modAnnotation = "net.minecraftforge.fml.common.Mod"
        const val eventBus = "net.minecraftforge.eventbus.api.IEventBus"
    }
}

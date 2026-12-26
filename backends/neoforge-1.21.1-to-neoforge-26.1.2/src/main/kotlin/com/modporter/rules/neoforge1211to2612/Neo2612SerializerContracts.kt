package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedFieldDeclaration
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserFieldDeclaration
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Bind custom serializers across source units before changing their SDK representation.
 *
 * 26.1.2's `RecipeSerializer` is a record of a map codec and a stream codec (1.21.1: an interface whose `codec()` and
 * `streamCodec()` every recipe encode or decode calls). A serializer hierarchy keeps its source classes and object
 * identity; its root loses the SDK interface and gains a factory that each registration calls once, on the registered
 * concrete object, to build the native record from that object's getters. That is the same codec on every call only
 * when each getter of the hierarchy is a pure function of immutable state, which this contract proves:
 * - a hierarchy root is a source class implementing `RecipeSerializer`, or a generated legacy class that reproduces a
 *   library base 26.1.2 removed ([legacyBases]); every source class extending a hierarchy class is a member;
 * - every `codec()`/`streamCodec()` of a member returns one expression built only from literals, static final fields,
 *   final fields of `this`, `this` getters that return such a field (in every hierarchy declaration of that name),
 *   codec-library builder calls ([codecLibrary]), method references whose receiver is a type, `this` or such a value,
 *   lambdas whose bodies obey the same rules, and calls of a source static pure factory ([factory]: its result depends
 *   only on its arguments and is created without effects) whose `this` method references read only final fields of
 *   this ([boundState]);
 * - a static field of another artifact that is not final ([staticReads]) is immutable only under the bytecode proof of
 *   [Neo2612StaticFieldWrites] over the port's resolved 26.1.2 runtime closure.
 */
class Neo2612SerializerContracts(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver) {
    private val sdk = "net.minecraft.world.item.crafting.RecipeSerializer"
    private val recipesPackage by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.recipes" }
    private val bridge by lazy { "$recipesPackage.LegacyRecipeBindings" }
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()

    /** A source root ([source]) or a generated legacy library base ([legacy]); [factory] builds the native record. */
    private class Root(val key: String, val source: ClassOrInterfaceDeclaration?, val legacy: LegacyBase?) { var factory = "modporterNativeSerializer" }
    private class Member(val type: ClassOrInterfaceDeclaration, val qualified: String, val parent: String?, val root: Root)
    /** A registered holder field; [sourceType] is null when the holder's result type is the SDK type (no source view). */
    private data class Registration(val sourceType: String?)
    private val roots = linkedMapOf<String, Root>()
    private val members = linkedMapOf<String, Member>()
    private val referenced = linkedSetOf<LegacyBase>()
    private val retyped = IdentityHashMap<VariableDeclarator, ClassOrInterfaceType>()
    private val singletonFields = Collections.newSetFromMap(IdentityHashMap<VariableDeclarator, Boolean>())

    /**
     * The result type argument of a registered holder [variable] that this contract replaces as a whole with the native
     * record type; a type rename inside it (a legacy base) must not project the variable again.
     */
    fun replacedHolderResult(variable: VariableDeclarator): ClassOrInterfaceType? = retyped[variable]
    /** Types the project declares: their mutable static fields are source state, never another artifact's. */
    private val projectTypes = units.flatMap { it.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java) }
        .mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet()

    /** Non-final static fields of other artifacts that a proven getter reads; [Neo2612StaticFieldWrites] decides them. */
    val staticReads = linkedSetOf<StaticField>()

    init {
        fun add(unit: CompilationUnit, action: () -> Unit) { actions.getOrPut(unit) { mutableListOf() } += action }
        val classes = units.flatMap { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { !it.isInterface }.map { unit to it } }
        val contracts = IdentityHashMap<ClassOrInterfaceDeclaration, ClassOrInterfaceType>()
        for ((_, type) in classes) {
            val contract = type.implementedTypes.singleOrNull { it.nameAsString == "RecipeSerializer" && it.resolve().asReferenceType().qualifiedName == sdk } ?: continue
            require(type.extendedTypes.isEmpty() && type.implementedTypes.size == 1) {
                "Custom serializer inheritance needs a source-bound target contract: ${type.nameAsString}"
            }
            val qualified = type.resolve().qualifiedName
            val root = Root(qualified, type, null)
            roots[qualified] = root
            members[qualified] = Member(type, qualified, null, root)
            contracts[type] = contract
        }
        // Members: every source class whose superclass is a hierarchy class, to a fixed point.
        var grown = true
        while (grown) {
            grown = false
            for ((_, type) in classes) {
                val extended = type.extendedTypes.singleOrNull() ?: continue
                if (members.values.none { it.type.nameAsString == extended.nameAsString } &&
                    legacyBases.none { it.library.substringAfterLast('.') == extended.nameAsString }) continue
                val qualified = type.fullyQualifiedName.orElse(null) ?: continue
                if (qualified in members) continue
                val parent = extended.resolve().asReferenceType().qualifiedName
                val root = members[parent]?.root ?: legacyBases.firstOrNull { it.library == parent }
                    ?.let { base -> roots.getOrPut(base.library) { Root(base.library, null, base) } } ?: continue
                members[qualified] = Member(type, qualified, parent.takeIf { it in members }, root)
                grown = true
            }
        }
        val getterTypes = mapOf("codec" to "com.mojang.serialization.MapCodec", "streamCodec" to "net.minecraft.network.codec.StreamCodec")
        for (member in members.values) for ((name, expected) in getterTypes) {
            for (method in member.type.getMethodsByName(name).filter { it.parameters.isEmpty() }) {
                require(method.isPublic && !method.isStatic && method.type.resolve().let { it.isReferenceType && it.asReferenceType().qualifiedName == expected }) {
                    "Custom serializer getters do not implement the source codec contracts: ${member.type.nameAsString}"
                }
                if (method.isAbstract) continue
                val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                    ?: throw IllegalArgumentException("Custom serializer codec getter must return one expression: ${member.type.nameAsString}.$name")
                impure(returned, member, emptySet())?.let { offending ->
                    throw IllegalArgumentException("Custom serializer codec getter ${member.type.nameAsString}.$name is not a pure function of immutable state: $offending")
                }
            }
        }
        for (root in roots.values) {
            val family = members.values.filter { it.root === root }
            fun taken(name: String) = family.any { member -> member.type.methods.any { it.nameAsString == name } }
            if (root.legacy != null) {
                require(!taken(root.factory)) { "Generated legacy serializer factory ${root.factory} collides with a source member of ${root.key}" }
                continue
            }
            var index = 0
            while (taken(root.factory)) root.factory = "modporterNativeSerializer${++index}"
            val type = requireNotNull(root.source)
            val contract = requireNotNull(contracts[type])
            val recipe = contract.typeArguments.orElseThrow().single().resolve().describe()
            val missing = getterTypes.keys.filter { name -> type.getMethodsByName(name).none { it.parameters.isEmpty() } }
            // An abstract root inherits its getters from the SDK interface; once that is gone it must declare them.
            require(missing.isEmpty() || type.isAbstract) { "Custom serializer must own one ${missing.first()} getter: ${type.nameAsString}" }
            val factory = root.factory
            add(type.findCompilationUnit().orElseThrow()) {
                contract.remove()
                type.getMethodsByName("codec").plus(type.getMethodsByName("streamCodec")).filter { it.parameters.isEmpty() }
                    .forEach { it.annotations.removeIf { annotation -> annotation.nameAsString == "Override" || annotation.nameAsString == "java.lang.Override" } }
                if ("codec" in missing) type.addMember(StaticJavaParser.parseBodyDeclaration("public abstract com.mojang.serialization.MapCodec<$recipe> codec();"))
                if ("streamCodec" in missing) type.addMember(StaticJavaParser.parseBodyDeclaration(
                    "public abstract net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, $recipe> streamCodec();"))
                type.addMember(StaticJavaParser.parseMethodDeclaration("public $sdk<$recipe> $factory() { return $bridge.bind(new $sdk<>(codec(), streamCodec()), this); }"))
            }
        }
        val allowed = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
        val registrations = linkedMapOf<String, Registration>()
        fun memberOf(reference: ClassOrInterfaceType) = if (members.values.none { it.type.nameAsString == reference.nameAsString }) null
            else members[reference.resolve().asReferenceType().qualifiedName]
        /** The hierarchy classes [member] is an instance of, most derived first, ending at its root's key. */
        fun chain(member: Member): List<String> = generateSequence(member) { current -> current.parent?.let { members.getValue(it) } }
            .map { it.qualified }.toList().let { if (member.root.legacy != null) it + member.root.key else it }
        // Each registration is either `() -> new Member(...)` or a zero-argument `Member::new` supplier.
        val sites = units.flatMap { unit ->
            unit.findAll(ObjectCreationExpr::class.java).mapNotNull { creation -> memberOf(creation.type)?.let { Triple(unit, creation as Expression, creation.type) } } +
                unit.findAll(MethodReferenceExpr::class.java).mapNotNull { reference ->
                    val scope = (reference.scope as? TypeExpr)?.type as? ClassOrInterfaceType
                    if (reference.identifier != "new" || scope == null) null else memberOf(scope)?.let { Triple(unit, reference as Expression, scope) }
                }
        }
        for ((unit, site, siteType) in sites) {
            val member = requireNotNull(memberOf(siteType))
            val creation = site as? ObjectCreationExpr
            if (creation != null && bindSingleton(units, member, creation, ::add)) {
                allowed += siteType
                continue
            }
            // The supplier value: `() -> new Member(...)`, or a zero-argument `Member::new`.
            val supplier: Expression? = if (creation != null) {
                require(creation.anonymousClassBody.isEmpty) { "Custom serializer anonymous subclass needs codec dispatch transport: $creation" }
                val expression = creation.parentNode.orElse(null) as? ExpressionStmt
                (expression?.parentNode?.orElse(null) as? LambdaExpr)?.takeIf { it.parameters.isEmpty() }
            } else {
                // `register(String, Supplier)` and `register(String, Function<Identifier, ...>)` overload on arity;
                // only a unique zero-argument constructor binds the reference to the supplier form.
                require(member.type.constructors.isEmpty() || (member.type.constructors.size == 1 && member.type.constructors.single().parameters.isEmpty())) {
                    "Custom serializer constructor reference needs a unique zero-argument source constructor: $site"
                }
                site
            }
            val stored = supplier?.let { registeredHolder(it, 0) }
            require(stored != null) { "Custom serializer construction needs a directly registered source factory: $site" }
            val variable = stored.variable
            val holderType = variable.type as? ClassOrInterfaceType
            val holderName = holderType?.resolve()?.asReferenceType()?.qualifiedName
            val holderArguments = holderType?.typeArguments?.orElse(null)
            val supplierView = holderName == "java.util.function.Supplier"
            val deferredHolder = holderName == "net.neoforged.neoforge.registries.DeferredHolder"
            require(holderType != null && holderArguments != null &&
                (supplierView && holderArguments.size == 1 || deferredHolder && holderArguments.size == 2)) {
                "Custom serializer holder needs an explicit source result type: $variable"
            }
            val resultType = holderArguments.last() as? ClassOrInterfaceType
            // The holder may name the constructed class or any hierarchy class it extends (a source or legacy base), or
            // the SDK type itself, which the native record already is.
            val resolvedResult = resultType?.resolve()?.asReferenceType()
            val sdkResult = resolvedResult?.qualifiedName == sdk
            require(resolvedResult != null && if (supplierView) sdkResult else
                (sdkResult || resolvedResult.qualifiedName in chain(member)) &&
                    holderArguments[0].resolve().asReferenceType().qualifiedName == sdk) {
                "Custom serializer holder does not preserve the source registry bound: $variable"
            }
            // A parameter's declared supplier type fixes the holder's result type; only the SDK type needs no change there.
            require(sdkResult || !stored.throughParameter) {
                "Custom serializer supplier passed through a constructor parameter needs an SDK-typed holder: $variable"
            }
            val result = requireNotNull(resultType)
            allowed += siteType
            if (!sdkResult) { allowed += result; retyped[variable] = result }
            val owner = variable.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).orElseThrow().resolve().qualifiedName
            val legacy = legacyBases.firstOrNull { it.library == resolvedResult.qualifiedName }
            val sourceType = if (sdkResult) null else if (legacy == null) resolvedResult.describe()
                else "$recipesPackage.${legacy.simpleName}" + resolvedResult.typeParametersValues().joinToString(", ", "<", ">") { it.describe() }
            // A holder a constructor assigns is the registration of every construction that reaches it.
            val previous = registrations.put("$owner.${variable.nameAsString}", Registration(sourceType))
            require(previous == null || (stored.constructorAssigned && previous == Registration(sourceType))) {
                "Custom serializer holder registers more than one source factory: $variable"
            }
            // The native record's recipe type is the RecipeSerializer argument the holder's result type implies; an SDK-typed
            // holder keeps its type.
            val projected = if (sdkResult) null else holderType.clone().also { projected ->
                val recipe = (listOf(resolvedResult) + resolvedResult.allAncestors).first { it.qualifiedName == sdk }.typeParametersValues().single().describe()
                val native = StaticJavaParser.parseClassOrInterfaceType(sdk)
                native.setTypeArguments(StaticJavaParser.parseType(recipe))
                projected.typeArguments.orElseThrow()[1] = native
            }
            val constructedGeneric = member.type.typeParameters.isNonEmpty
            // A constructor reference has no type arguments of its own: only a holder naming the class supplies them.
            require(!constructedGeneric || (!sdkResult && resolvedResult.qualifiedName == member.qualified) || (sdkResult && creation != null)) {
                "Custom serializer generic construction needs the holder to name its class: $variable"
            }
            val factory = member.root.factory
            add(unit) {
                if (projected != null) variable.setType(projected)
                if (creation != null) creation.replace(MethodCallExpr(creation.clone(), factory))
                else {
                    // The holder's explicit result type carries the generic arguments a diamond could not infer here.
                    val constructed = siteType.clone().setTypeArguments(if (constructedGeneric) result.typeArguments.map { arguments -> NodeList(arguments.map { it.clone() }) }.orElse(null) else null)
                    site.replace(LambdaExpr(NodeList(), MethodCallExpr(ObjectCreationExpr(null, constructed, NodeList()), factory)))
                }
            }
        }
        val names = members.values.map { it.type.nameAsString }.toSet() + legacyBases.map { it.library.substringAfterLast('.') }
        val hierarchy = members.keys + legacyBases.map { it.library }
        val viewed = if (members.isEmpty()) emptySet() else sourceViews(units, names, hierarchy, ::add)
        for (unit in units) {
            // api-types.json renames every import of a legacy base to its generated class, which must then exist.
            legacyBases.filter { base -> unit.imports.any { it.nameAsString == base.library } }.forEach { referenced += it }
            for (reference in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (reference.nameAsString !in names) continue
                val qualified = reference.resolve().asReferenceType().qualifiedName
                if (qualified !in hierarchy) continue
                legacyBases.firstOrNull { it.library == qualified }?.let { referenced += it }
                // `Member::staticMethod` names the class, never a serializer value.
                val staticReference = ((reference.parentNode.orElse(null) as? TypeExpr)?.parentNode?.orElse(null) as? MethodReferenceExpr)
                    ?.takeIf { it.identifier != "new" && (it.scope as TypeExpr).type === reference }
                    ?.let { method -> members[qualified]?.type?.getMethodsByName(method.identifier)?.let { declared -> declared.isNotEmpty() && declared.all { it.isStatic } } } == true
                // A member's own superclass clause, and the scope of a nested type (`Member.Factory`), name no value.
                val superclass = (reference.parentNode.orElse(null) as? ClassOrInterfaceDeclaration)
                    ?.takeIf { declaration -> declaration.extendedTypes.any { it === reference } && declaration.fullyQualifiedName.orElse(null) in members } != null
                val nestedScope = (reference.parentNode.orElse(null) as? ClassOrInterfaceType)?.takeIf { it.scope.orElse(null) === reference }
                    ?.let { nested -> nested.resolve().asReferenceType().qualifiedName !in hierarchy } == true
                require(staticReference || superclass || nestedScope || reference in allowed || reference in viewed || allowed.any {
                    it.range.isPresent && it.range == reference.range && it.findCompilationUnit().orElse(null) === unit
                }) { "Custom serializer source type escapes the registered adapter: $reference" }
            }
            // An SDK-typed holder keeps its declared type, so nothing but the checks below sees its value: every read of
            // the field must be the receiver of a `get()` call (or the target of a constructor's assignment).
            val sdkHolders = registrations.filterValues { it.sourceType == null }.keys
            if (sdkHolders.isNotEmpty()) for (read in unit.findAll(Expression::class.java).filter { it is NameExpr || it is FieldAccessExpr }) {
                val name = if (read is NameExpr) read.nameAsString else (read as FieldAccessExpr).nameAsString
                if (sdkHolders.none { it.substringAfterLast('.') == name }) continue
                val value = runCatching { if (read is NameExpr) read.resolve() else Neo2612Resolution.field(read as FieldAccessExpr, types) }.getOrNull() ?: continue
                if (!value.isField || "${value.asField().declaringType().qualifiedName}.${value.asField().name}" !in sdkHolders) continue
                val parent = read.parentNode.orElse(null)
                val received = parent is MethodCallExpr && parent.scope.orElse(null) === read && parent.nameAsString == "get" && parent.arguments.isEmpty()
                val assigned = parent is AssignExpr && parent.target === read
                require(received || assigned) { "Custom serializer holder escapes its registered field: $read" }
            }
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "get" && it.arguments.isEmpty() && it.scope.isPresent }) {
                val declaration = when (val scope = call.scope.orElseThrow()) {
                    is NameExpr -> runCatching { scope.resolve() }.getOrNull()
                    is FieldAccessExpr -> runCatching { scope.resolve() }.getOrNull()
                    else -> null
                } ?: continue
                if (!declaration.isField) continue
                val field = declaration.asField()
                val registration = registrations["${field.declaringType().qualifiedName}.${field.name}"] ?: continue
                val parent = call.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) === call) {
                    val method = parent.resolve()
                    val sourceType = registration.sourceType
                    require(sourceType != null && method.declaringType().qualifiedName in hierarchy) { "Custom serializer identity method needs explicit target semantics: $parent" }
                    add(unit) {
                        val original = StaticJavaParser.parseClassOrInterfaceType(sourceType)
                        parent.setScope(MethodCallExpr(StaticJavaParser.parseExpression(bridge), "source")
                            .setTypeArguments(NodeList<com.github.javaparser.ast.type.Type>(original)).addArgument(call.clone()))
                    }
                } else {
                    val returned = parent as? ReturnStmt
                    val method = returned?.findAncestor(MethodDeclaration::class.java)?.orElse(null)
                    // The holder value stays the registered object, so an identity lookup in the
                    // RecipeSerializer registry (getKey/getId/...) observes the same entry in both versions.
                    val lookup = (parent as? MethodCallExpr)?.takeIf { lookup -> lookup.arguments.any { it === call } }?.scope?.orElse(null)
                        ?.let { scope -> runCatching { scope.calculateResolvedType() }.getOrNull() }
                        ?.takeIf { it.isReferenceType }?.asReferenceType()
                        ?.let { registry -> (listOf(registry) + registry.allAncestors).firstOrNull { it.qualifiedName == "net.minecraft.core.Registry" } }
                        ?.typeParametersValues()?.singleOrNull()
                        ?.let { element -> element.isReferenceType && element.asReferenceType().qualifiedName == sdk } == true
                    // `a == HOLDER.get()` compares registered objects; both versions compare the same identities.
                    val identity = parent is BinaryExpr && parent.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS)
                    // A value passed where the SDK type is declared is seen only through RecipeSerializer's members:
                    // its identity and the codec objects the native record carries from the same getters.
                    val sdkArgument = sdkParameter(parent, call)
                    // `(T) HOLDER.get()` returned from `<T extends RecipeSerializer<?>> T m()`: in 26.1.2 every T a caller
                    // infers is a parameterization of the final RecipeSerializer record, so callers see the registered
                    // object; a 1.21.1 caller that inferred a source class is a source view ([sourceViews]).
                    val generic = (parent as? CastExpr)?.let { sdkVariableReturn(it) } == true
                    require(lookup || identity || sdkArgument || generic || (method != null && method.type.resolve().asReferenceType().qualifiedName == sdk)) {
                        "Custom serializer value escapes its native registry return: $call"
                    }
                }
            }
        }
    }

    /**
     * The source field holding the registration of a supplier value; [throughParameter] when the value reached the
     * register call as a constructor parameter, [constructorAssigned] when a constructor assigns the field.
     */
    private class Stored(val variable: VariableDeclarator, val throughParameter: Boolean, val constructorAssigned: Boolean)

    /** The source object can precede its static codecs. Bind the native record
     * on the first registry or recipe read, after the owner has initialized.
     * Both consumers must get the same record and the same original object. */
    private fun bindSingleton(units: List<CompilationUnit>, member: Member, creation: ObjectCreationExpr,
                              add: (CompilationUnit, () -> Unit) -> Unit): Boolean {
        val value = creation.parentNode.orElse(null) as? VariableDeclarator ?: return false
        val field = value.parentNode.orElse(null) as? com.github.javaparser.ast.body.FieldDeclaration ?: return false
        val type = member.type
        val fieldOwner = field.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        val sameOwner = fieldOwner === type && type.isTopLevelType
        val enclosingOwner = !type.isTopLevelType && type.isStatic && fieldOwner === type.parentNode.orElse(null) &&
            fieldOwner.isTopLevelType && fieldOwner.typeParameters.isEmpty()
        if (!field.isStatic || !field.isFinal || field.variables.size != 1 || (!sameOwner && !enclosingOwner) ||
            type.typeParameters.isNotEmpty() || member.root.source !== type ||
            creation.arguments.isNotEmpty() || creation.anonymousClassBody.isPresent || creation.scope.isPresent ||
            value.type.resolve().describe() != member.qualified) return false
        val contract = type.implementedTypes.singleOrNull { it.nameAsString == "RecipeSerializer" } ?: return false
        val recipe = contract.typeArguments.orElse(null)?.singleOrNull()?.resolve()?.describe() ?: return false
        val owner = fieldOwner.nameAsString
        val ownerQualified = fieldOwner.fullyQualifiedName.orElse(null) ?: return false
        val name = value.nameAsString
        val holder = "ModPorterRegisteredSerializer"
        if (fieldOwner.members.any { it is ClassOrInterfaceDeclaration && it.nameAsString == holder } ||
            fieldOwner.fields.any { f -> f.variables.any { it.nameAsString == holder } }) return false
        val fieldReads = mutableListOf<Pair<CompilationUnit, FieldAccessExpr>>()
        val nameReads = mutableListOf<Pair<CompilationUnit, NameExpr>>()
        var registrations = 0
        fun isGetSerializerReturn(use: ReturnStmt): Boolean {
            val method = use.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
            return method.nameAsString == "getSerializer" && method.parameters.isEmpty() && !method.isStatic &&
                runCatching { method.type.resolve().asReferenceType().qualifiedName }.getOrNull() == sdk &&
                method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.fullyQualifiedName?.orElse(null) == recipe &&
                method.body.orElse(null)?.statements?.singleOrNull() === use
        }
        fun isSerializerRegistrationCall(use: MethodCallExpr, read: Expression): Boolean {
            if (use.nameAsString != "register") return false
            // NeoForge RegisterEvent#register(Registries.RECIPE_SERIALIZER, h -> h.register(id, read))
            if (use.arguments.size == 2 && use.getArgument(1) === read) {
                val callback = use.findAncestor(LambdaExpr::class.java).orElse(null) ?: return false
                val event = callback.parentNode.orElse(null) as? MethodCallExpr ?: return false
                val key = event.arguments.firstOrNull() as? FieldAccessExpr ?: return false
                return callback.parameters.size == 1 && (use.scope.orElse(null) as? NameExpr)?.nameAsString == callback.getParameter(0).nameAsString &&
                    event.nameAsString == "register" && event.arguments.size == 2 && event.getArgument(1) === callback &&
                    key.nameAsString == "RECIPE_SERIALIZER" &&
                    runCatching { key.resolve().asField().declaringType().qualifiedName }.getOrNull() == "net.minecraft.core.registries.Registries" &&
                    runCatching { event.scope.orElseThrow().calculateResolvedType().describe() }.getOrNull() == "net.neoforged.neoforge.registries.RegisterEvent"
            }
            // Generic 3-argument registry helper: registry.register(read, idOrName, Registries.RECIPE_SERIALIZER)
            if (use.arguments.size == 3 && use.getArgument(0) === read) {
                val key = use.getArgument(2) as? FieldAccessExpr ?: return false
                if (key.nameAsString != "RECIPE_SERIALIZER" ||
                    runCatching { key.resolve().asField().declaringType().qualifiedName }.getOrNull() != "net.minecraft.core.registries.Registries") return false
                val idType = runCatching { use.getArgument(1).calculateResolvedType().describe() }.getOrNull()
                return idType in setOf("java.lang.String", "net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier")
            }
            return false
        }
        for (unit in units) {
            if (unit.imports.any { it.isStatic && (it.nameAsString == "$ownerQualified.$name" ||
                    it.isAsterisk && it.nameAsString == ownerQualified) }) return false
            if (fieldOwner.findCompilationUnit().orElse(null) === unit) {
                for (nameExpr in fieldOwner.findAll(NameExpr::class.java)) {
                    if (nameExpr.nameAsString != name) continue
                    val binding = runCatching { nameExpr.resolve() }.getOrNull()
                    if (binding == null || !binding.isField || binding.asField().declaringType().qualifiedName != ownerQualified) continue
                    val use = nameExpr.parentNode.orElse(null) as? ReturnStmt ?: return false
                    if (!isGetSerializerReturn(use)) return false
                    nameReads += unit to nameExpr
                }
            }
            for (read in unit.findAll(FieldAccessExpr::class.java)) {
                if (read.nameAsString != name) continue
                val direct = read.scope.toString() in setOf(owner, ownerQualified)
                val binding = runCatching { read.resolve().asField().declaringType().qualifiedName }.getOrNull()
                if (!direct && binding != ownerQualified) continue
                if (!direct || binding != ownerQualified) return false
                when (val use = read.parentNode.orElse(null)) {
                    is ReturnStmt -> if (!isGetSerializerReturn(use)) return false
                    is MethodCallExpr -> {
                        if (!isSerializerRegistrationCall(use, read)) return false
                        registrations++
                    }
                    else -> return false
                }
                fieldReads += unit to read
            }
        }
        if (registrations != 1 || (fieldReads.size + nameReads.size) < 2) return false
        singletonFields += value
        add(fieldOwner.findCompilationUnit().orElseThrow()) {
            fieldOwner.addMember(StaticJavaParser.parseBodyDeclaration("""
                public static final class $holder {
                    private $holder() {}
                    public static final $sdk<$recipe> VALUE = $owner.$name.${member.root.factory}();
                }
            """.trimIndent()))
        }
        for ((unit, read) in fieldReads) add(unit) {
            check(read.replace(StaticJavaParser.parseExpression<Expression>("${read.scope}.$holder.VALUE")))
        }
        for ((unit, nameExpr) in nameReads) add(unit) {
            check(nameExpr.replace(StaticJavaParser.parseExpression<Expression>("$holder.VALUE")))
        }
        return true
    }

    /**
     * Where the supplier [value] (a zero-parameter lambda or a zero-argument constructor reference) is registered: as the
     * supplier argument of `DeferredRegister#register(String, Supplier)` whose result initializes a field, or that a
     * constructor assigns to a final instance field of its class at the top level of its body (javac assigns such a field
     * exactly once per object; the call's result goes nowhere else). The value may first pass, as an argument, into a
     * source constructor (an explicit `this(...)`/`super(...)` or an enum constant's arguments) whose parameter has
     * exactly one occurrence in that constructor: the value reaches only that use, which is again followed. Anything
     * else (another use, a reassignment, a call that is not proven a DeferredRegister registration) proves nothing.
     */
    private fun registeredHolder(value: Expression, depth: Int): Stored? {
        if (depth > 16) return null
        return when (val parent = value.parentNode.orElse(null)) {
            is MethodCallExpr -> {
                if (parent.nameAsString != "register" || parent.arguments.size != 2 || parent.getArgument(1) !== value || !registers(parent, value)) return null
                holderOf(parent, depth > 0)
            }
            is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt -> {
                if (parent.expression.isPresent) return null
                val index = parent.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: return null
                val own = parent.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)
                    ?.parentNode?.orElse(null) as? com.github.javaparser.ast.body.TypeDeclaration<*> ?: return null
                val target = if (parent.isThis) own else {
                    val extended = (own as? ClassOrInterfaceDeclaration)?.extendedTypes?.singleOrNull() ?: return null
                    runCatching { extended.resolve().asReferenceType().typeDeclaration.orElse(null)?.toAst()?.orElse(null) }.getOrNull()
                        as? com.github.javaparser.ast.body.TypeDeclaration<*> ?: return null
                }
                val constructor = bindConstructor(target.constructors, parent.arguments) ?: return null
                parameterFlow(constructor, index, depth)
            }
            is com.github.javaparser.ast.body.EnumConstantDeclaration -> {
                if (parent.classBody.isNonEmpty) return null
                val index = parent.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: return null
                val enum = parent.parentNode.orElse(null) as? com.github.javaparser.ast.body.EnumDeclaration ?: return null
                val constructor = bindConstructor(enum.constructors, parent.arguments) ?: return null
                parameterFlow(constructor, index, depth)
            }
            else -> null
        }
    }

    /** Follows the value bound to parameter [index] of [constructor] to its only occurrence. */
    private fun parameterFlow(constructor: com.github.javaparser.ast.body.ConstructorDeclaration, index: Int, depth: Int): Stored? {
        val parameter = constructor.parameters.getOrNull(index)?.takeIf { !it.isVarArgs } ?: return null
        // Every occurrence of the name counts (a read, an assignment target, a shadowing local or lambda parameter).
        val uses = constructor.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString }
        val use = uses.singleOrNull() ?: return null
        if (runCatching { use.resolve() }.getOrNull()?.let { it.isParameter && it.asParameter().name == parameter.nameAsString } != true) return null
        return registeredHolder(use, depth + 1)
    }

    /**
     * The registration call's holder field. A field initializer (`static final DeferredHolder<..> X = REG.register(..)`),
     * or a constructor's top-level `field = REG.register(..)` / `this.field = ...` of a final instance field of its class.
     */
    private fun holderOf(register: MethodCallExpr, throughParameter: Boolean): Stored? = when (val holder = register.parentNode.orElse(null)) {
        is VariableDeclarator -> if (holder.initializer.orElse(null) === register && holder.parentNode.orElse(null) is com.github.javaparser.ast.body.FieldDeclaration)
            Stored(holder, throughParameter, false) else null
        is AssignExpr -> run {
            if (holder.operator != AssignExpr.Operator.ASSIGN || holder.value !== register) return@run null
            val statement = holder.parentNode.orElse(null) as? ExpressionStmt ?: return@run null
            val body = statement.parentNode.orElse(null) as? BlockStmt ?: return@run null
            val constructor = body.parentNode.orElse(null) as? com.github.javaparser.ast.body.ConstructorDeclaration ?: return@run null
            val target = holder.target
            val field = when {
                target is NameExpr -> runCatching { target.resolve() }.getOrNull()
                target is FieldAccessExpr && (target.scope as? ThisExpr)?.typeName?.isEmpty == true -> runCatching { target.resolve() }.getOrNull()
                else -> null
            }?.takeIf { it.isField }?.asField() as? JavaParserFieldDeclaration ?: return@run null
            val variable = field.variableDeclarator
            val declaring = variable.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).orElse(null)
            if (field.isStatic || !field.wrappedNode.isFinal || variable.initializer.isPresent || declaring !== constructor.parentNode.orElse(null)) null
            else Stored(variable, throughParameter, true)
        }
        else -> null
    }

    /**
     * Whether [call] is `DeferredRegister#register(String, Supplier)` with [value] as the supplier. A zero-parameter lambda,
     * a zero-argument constructor reference or a `Supplier` variable only fit the Supplier overload (the Function overload
     * takes one argument); the symbol solver cannot rank the overloads for a constructor reference, so its receiver is
     * bound instead.
     */
    private fun registers(call: MethodCallExpr, value: Expression): Boolean = runCatching {
        val register = "net.neoforged.neoforge.registries.DeferredRegister"
        if (value is MethodReferenceExpr) return@runCatching call.scope.map { it.calculateResolvedType() }.filter { it.isReferenceType }
            .map { it.asReferenceType().qualifiedName == register }.orElse(false)
        val method = Neo2612Resolution.method(call, types)
        method.declaringType().qualifiedName == register && method.numberOfParams == 2 && (value is LambdaExpr ||
            method.getParam(1).type.let { it.isReferenceType && it.asReferenceType().qualifiedName == "java.util.function.Supplier" })
    }.getOrDefault(false)

    /**
     * The source constructor among [constructors] that javac binds for [arguments]. The source compiled, so the bound
     * constructor is applicable; when exactly one fixed-arity constructor of that arity accepts every argument by these
     * necessary conditions (and no variable-arity constructor could take that count), it is that one: a lambda of n
     * parameters needs a functional interface parameter whose method takes n; a constructor reference `T::new` one whose
     * method takes as many as a constructor of T; another argument of a known type must be assignable. An argument that
     * cannot be typed excludes nothing.
     */
    private fun bindConstructor(constructors: List<com.github.javaparser.ast.body.ConstructorDeclaration>, arguments: List<Expression>):
        com.github.javaparser.ast.body.ConstructorDeclaration? {
        if (constructors.any { constructor -> constructor.parameters.any { it.isVarArgs } && constructor.parameters.size - 1 <= arguments.size }) return null
        return constructors.filter { it.parameters.size == arguments.size }
            .filter { constructor -> arguments.indices.all { accepts(constructor.getParameter(it), arguments[it]) } }.singleOrNull()
    }

    private fun accepts(parameter: com.github.javaparser.ast.body.Parameter, argument: Expression): Boolean {
        val type = runCatching { parameter.type.resolve() }.getOrNull() ?: return true
        fun arity(): Int? = if (!type.isReferenceType) null else runCatching {
            com.github.javaparser.resolution.logic.FunctionalInterfaceLogic.getFunctionalMethod(type).map { it.paramTypes.size }.orElse(null)
        }.getOrNull()
        return when (argument) {
            is LambdaExpr -> type.isReferenceType && arity()?.let { it == argument.parameters.size } ?: !functionalKnown(type)
            is MethodReferenceExpr -> {
                if (!type.isReferenceType) return false
                val sam = arity() ?: return !functionalKnown(type)
                if (argument.identifier != "new") return true
                val target = ((argument.scope as? TypeExpr)?.type as? ClassOrInterfaceType)
                    ?.let { runCatching { it.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() } ?: return true
                val declared = runCatching { target.constructors }.getOrNull() ?: return true
                if (declared.any { it.hasVariadicParameter() }) return true
                sam in declared.map { it.numberOfParams }.ifEmpty { listOf(0) }
            }
            else -> {
                val known = runCatching { Neo2612Resolution.type(argument, types) }.getOrNull() ?: return true
                runCatching { type.isAssignableBy(known) }.getOrDefault(true)
            }
        }
    }

    /** Whether [type] is a class or interface proven not to be a functional interface (a lambda cannot target it). */
    private fun functionalKnown(type: com.github.javaparser.resolution.types.ResolvedType): Boolean = runCatching {
        type.isReferenceType && type.asReferenceType().typeDeclaration.isPresent &&
            com.github.javaparser.resolution.logic.FunctionalInterfaceLogic.getFunctionalMethod(type).isEmpty
    }.getOrDefault(false)

    /** Whether [call] is an argument of [parent] (a call or construction) whose declared parameter is the SDK serializer type. */
    private fun sdkParameter(parent: com.github.javaparser.ast.Node?, call: Expression): Boolean = runCatching {
        val (arguments, declaration) = when (parent) {
            is MethodCallExpr -> parent.arguments to Neo2612Resolution.method(parent, types)
            is ObjectCreationExpr -> parent.arguments to parent.resolve()
            else -> return@runCatching false
        }
        val index = arguments.indexOfFirst { it === call }.takeIf { it >= 0 } ?: return@runCatching false
        val parameter = when {
            index < declaration.numberOfParams - 1 || !declaration.hasVariadicParameter() -> declaration.getParam(index).type
            else -> return@runCatching false
        }
        parameter.isReferenceType && parameter.asReferenceType().qualifiedName == sdk
    }.getOrDefault(false)

    /**
     * Whether [cast] is `(T) value` returned (directly) from a method declaring `<T extends RecipeSerializer<...>>` with
     * return type T, or `(RecipeSerializer<...>) value` returned from a method returning RecipeSerializer.
     */
    private fun sdkVariableReturn(cast: CastExpr): Boolean = runCatching {
        var node: com.github.javaparser.ast.Node = cast
        while (node.parentNode.orElse(null) is EnclosedExpr) node = node.parentNode.get()
        val statement = node.parentNode.orElse(null) as? ReturnStmt ?: return@runCatching false
        val method = statement.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return@runCatching false
        if (statement.findAncestor(LambdaExpr::class.java).orElse(null)?.let { lambda -> lambda.findAncestor(MethodDeclaration::class.java).orElse(null) === method } == true) return@runCatching false
        val castType = cast.type.resolve()
        val returnType = method.type.resolve()
        if (castType.isReferenceType && returnType.isReferenceType) return@runCatching castType.asReferenceType().qualifiedName == sdk && returnType.asReferenceType().qualifiedName == sdk
        castType.isTypeVariable && returnType.isTypeVariable && castType.asTypeParameter().name == returnType.asTypeParameter().name &&
            method.typeParameters.any { it.nameAsString == castType.asTypeParameter().name } &&
            castType.asTypeParameter().bounds.let { bounds -> bounds.isNotEmpty() && bounds.all { it.isExtends && sdkReference(it.type) } }
    }.getOrDefault(false)

    private fun sdkReference(type: com.github.javaparser.resolution.types.ResolvedType?) = type != null && type.isReferenceType && type.asReferenceType().qualifiedName == sdk

    /** Replaces [expression] with `LegacyRecipeBindings.<method>(expression)` (cast to [cast] when given), keeping its node. */
    private fun wrap(expression: Expression, method: String, cast: com.github.javaparser.ast.type.Type? = null) {
        val placeholder = NullLiteralExpr()
        expression.replace(placeholder)
        val call = MethodCallExpr(StaticJavaParser.parseExpression(bridge), method, NodeList(expression))
        placeholder.replace(if (cast == null) call else CastExpr(cast, call))
    }

    /**
     * 1.21.1 code that sees a registered serializer as its source object. 26.1.2 registers the native record its
     * registration supplier builds from that same object (bound once in LegacyRecipeBindings), so:
     * - a cast or instanceof of a hierarchy class applies to `LegacyRecipeBindings.view(operand)`, the source object of a
     *   registered record and otherwise the operand itself: the same check of the same class at the same point, on the
     *   object 1.21.1 checked (an unregistered or other-mod serializer is no hierarchy instance in either version; 26.1.2
     *   names its own record class in a ClassCastException message);
     * - a generic call whose result type variable (bounded by RecipeSerializer) 1.21.1 inferred as a hierarchy class from
     *   a hierarchy-typed target makes that implicit checkcast explicit on the view;
     * - a hierarchy-typed value (a source object) passed, returned or stored where RecipeSerializer is declared becomes
     *   `LegacyRecipeBindings.registered(value)`, the record registered for the object 1.21.1 registered itself; a member
     *   access, a hierarchy-typed position, a discarded value and a null or source comparison need nothing; any other use
     *   fails closed.
     * Returns the hierarchy type references these positions declare.
     */
    private fun sourceViews(units: List<CompilationUnit>, names: Set<String>, hierarchy: Set<String>, add: (CompilationUnit, () -> Unit) -> Unit):
        Set<ClassOrInterfaceType> {
        val viewed = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
        fun hierarchyType(type: com.github.javaparser.resolution.types.ResolvedType?) = type != null && type.isReferenceType && type.asReferenceType().qualifiedName in hierarchy
        fun referenced(type: ClassOrInterfaceType) = type.nameAsString in names && runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() in hierarchy
        val variables = Collections.newSetFromMap(IdentityHashMap<com.github.javaparser.ast.Node, Boolean>())
        val methods = Collections.newSetFromMap(IdentityHashMap<MethodDeclaration, Boolean>())
        val casts = Collections.newSetFromMap(IdentityHashMap<CastExpr, Boolean>())
        for (unit in units) for (reference in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (!referenced(reference)) continue
            when (val parent = reference.parentNode.orElse(null)) {
                is CastExpr -> if (parent.type === reference) {
                    viewed += reference; casts += parent
                    add(unit) { wrap(parent.expression, "view") }
                }
                is InstanceOfExpr -> if (parent.type === reference && parent.pattern.isEmpty) {
                    viewed += reference
                    add(unit) { wrap(parent.expression, "view") }
                }
                is VariableDeclarator -> if (parent.type === reference) {
                    viewed += reference
                    if (parent !in singletonFields) variables += parent
                }
                is com.github.javaparser.ast.body.Parameter -> if (parent.type === reference && !parent.isVarArgs) { viewed += reference; variables += parent }
                is MethodDeclaration -> if (parent.type === reference) { viewed += reference; methods += parent }
                else -> {}
            }
        }
        if (viewed.isEmpty()) return viewed
        val variableNames = variables.map { (it as com.github.javaparser.ast.nodeTypes.NodeWithSimpleName<*>).nameAsString }.toSet()
        val methodNames = methods.map { it.nameAsString }.toSet()
        // The symbol solver binds another unit's declarations in its own parse of that file: match them by position.
        val variableKeys = variables.map { key(it) }.toSet()
        val methodKeys = methods.map { key(it) }.toSet()
        /** The source declaration a name or field access binds: a variable declarator or a parameter. */
        fun declaration(expression: Expression): com.github.javaparser.ast.Node? = runCatching {
            val name = (expression as? com.github.javaparser.ast.nodeTypes.NodeWithSimpleName<*>)?.nameAsString ?: return@runCatching null
            val resolved = when (expression) { is NameExpr -> expression.resolve(); is FieldAccessExpr -> expression.resolve(); else -> return@runCatching null }
            when (val ast = resolved.toAst().orElse(null)) {
                is VariableDeclarator, is com.github.javaparser.ast.body.Parameter -> ast
                is com.github.javaparser.ast.body.FieldDeclaration -> ast.variables.singleOrNull { it.nameAsString == name }
                is VariableDeclarationExpr -> ast.variables.singleOrNull { it.nameAsString == name }
                else -> null
            }
        }.getOrNull()
        fun declaredType(node: com.github.javaparser.ast.Node) = when (node) {
            is VariableDeclarator -> node.type
            is com.github.javaparser.ast.body.Parameter -> node.type
            else -> null
        }
        var registered = false
        /** What happens to the hierarchy-typed [value] in its context. */
        fun classify(unit: CompilationUnit, value: Expression) {
            var expression: Expression = value
            while (expression.parentNode.orElse(null) is EnclosedExpr) expression = expression.parentNode.get() as Expression
            val parent = expression.parentNode.orElse(null)
            fun target(type: com.github.javaparser.resolution.types.ResolvedType?, what: String) {
                if (hierarchyType(type)) return
                requireNotNull(type) { "Cannot type $what a custom serializer source object flows into: $parent" }
                require(sdkReference(type)) { "Custom serializer source object flows into $what that is neither its class nor RecipeSerializer: $parent" }
                registered = true
                add(unit) { wrap(value, "registered") }
            }
            when {
                parent is MethodCallExpr && parent.scope.orElse(null) === expression -> {}
                parent is FieldAccessExpr && parent.scope === expression -> {}
                parent is MethodReferenceExpr && parent.scope === expression -> {}
                parent is ExpressionStmt -> {}
                parent is AssignExpr && parent.target === expression -> {}
                parent is CastExpr -> if (parent !in casts) target(runCatching { parent.type.resolve() }.getOrNull(), "a cast")
                parent is InstanceOfExpr && (parent.type as? ClassOrInterfaceType)?.let { it in viewed } == true -> {}
                parent is ReturnStmt -> {
                    val callable = generateSequence(parent.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .firstOrNull { it is MethodDeclaration || it is LambdaExpr || it is com.github.javaparser.ast.body.ConstructorDeclaration }
                    require(callable is MethodDeclaration) { "Custom serializer source object is returned from a lambda: $parent" }
                    target(runCatching { callable.type.resolve() }.getOrNull(), "a method result")
                }
                parent is VariableDeclarator && parent.initializer.orElse(null) === expression -> target(runCatching { parent.type.resolve() }.getOrNull(), "a variable")
                parent is AssignExpr && parent.value === expression && parent.operator == AssignExpr.Operator.ASSIGN ->
                    target(declaration(parent.target)?.let { declaredType(it) }?.let { runCatching { it.resolve() }.getOrNull() }, "an assignment")
                parent is MethodCallExpr || parent is ObjectCreationExpr || parent is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ->
                    target(parameterType(parent, expression), "a parameter")
                parent is BinaryExpr && parent.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) -> {
                    val other = if (parent.left === expression) parent.right else parent.left
                    require(other is NullLiteralExpr || hierarchyType(runCatching { Neo2612Resolution.type(other, types) }.getOrNull())) {
                        "Custom serializer source object is compared with a registered value: $parent"
                    }
                }
                else -> throw IllegalArgumentException("Custom serializer source object needs explicit target semantics: $parent")
            }
        }
        for (unit in units) {
            val values = mutableListOf<Expression>()
            if (variableNames.isNotEmpty()) {
                unit.findAll(NameExpr::class.java).filter { it.nameAsString in variableNames && declaration(it)?.let { node -> key(node) in variableKeys } == true }.forEach { values += it }
                unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString in variableNames && declaration(it)?.let { node -> key(node) in variableKeys } == true }.forEach { values += it }
            }
            if (methodNames.isNotEmpty()) unit.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString in methodNames && runCatching { Neo2612Resolution.method(call, types).toAst().orElse(null) }.getOrNull()?.let { key(it) in methodKeys } == true
            }.forEach { values += it }
            values += unit.findAll(CastExpr::class.java).filter { it in casts }
            // `this` in a member class body (outside nested classes) is a source object.
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { declaration -> members.values.any { it.type === declaration } }) {
                values += type.findAll(ThisExpr::class.java).filter { self ->
                    self.typeName.isEmpty && generateSequence(self.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .first { it is ClassOrInterfaceDeclaration || (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) || it is com.github.javaparser.ast.body.EnumDeclaration } === type
                }
            }
            values.forEach { classify(unit, it) }
        }
        // Values reaching hierarchy-typed positions: a source object, null, a viewed cast, or a generic call whose
        // RecipeSerializer-bounded result type variable 1.21.1 inferred from this target.
        fun narrowing(unit: CompilationUnit, value: Expression, castType: () -> com.github.javaparser.ast.type.Type) {
            var inner = value
            while (inner is EnclosedExpr) inner = inner.inner
            val expression = inner
            if (expression is NullLiteralExpr || (expression is CastExpr && expression in casts)) return
            if (expression is MethodCallExpr && generic(expression)) {
                val type = castType()
                add(unit) { wrap(expression, "view", type) }
                return
            }
            require(expression is ThisExpr || hierarchyType(runCatching { Neo2612Resolution.type(expression, types) }.getOrNull())) {
                "Custom serializer source position receives a value that is not proven a source object: $value"
            }
        }
        fun inScope(declared: com.github.javaparser.ast.type.Type, site: com.github.javaparser.ast.Node): com.github.javaparser.ast.type.Type {
            fun owner(node: com.github.javaparser.ast.Node) = node.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null)
            if (owner(declared) != null && owner(site) == owner(declared)) return declared.clone()
            val classType = declared as? ClassOrInterfaceType
            require(classType != null && classType.typeArguments.isEmpty) { "Custom serializer source position of generic type $declared is reached from another type: $site" }
            return StaticJavaParser.parseClassOrInterfaceType(classType.resolve().asReferenceType().qualifiedName)
        }
        for (unit in units) {
            for (method in unit.findAll(MethodDeclaration::class.java).filter { it in methods }) {
                method.findAll(ReturnStmt::class.java).filter { statement ->
                    generateSequence(statement.parentNode.orElse(null)) { it.parentNode.orElse(null) }.first { it is MethodDeclaration || it is LambdaExpr } === method
                }.forEach { statement -> statement.expression.ifPresent { narrowing(unit, it) { method.type.clone() } } }
            }
            for (variable in unit.findAll(VariableDeclarator::class.java).filter { it in variables }) {
                variable.initializer.ifPresent { narrowing(unit, it) { variable.type.clone() } }
            }
            for (assignment in unit.findAll(AssignExpr::class.java)) {
                val declared = declaration(assignment.target)?.takeIf { key(it) in variableKeys } ?: continue
                require(assignment.operator == AssignExpr.Operator.ASSIGN) { "Compound assignment of a custom serializer source variable: $assignment" }
                narrowing(unit, assignment.value) { inScope(requireNotNull(declaredType(declared)), assignment) }
            }
            // Calls of the methods and constructors declaring hierarchy-typed parameters (a lambda's parameter is fed by
            // its functional interface: the target compiler checks that argument, which cannot be a 26.1.2 serializer).
            val parameters = variables.filterIsInstance<com.github.javaparser.ast.body.Parameter>()
            if (parameters.isEmpty()) continue
            val callableNames = parameters.mapNotNull { parameter ->
                when (val callable = parameter.parentNode.orElse(null)) {
                    is MethodDeclaration -> callable.nameAsString
                    is com.github.javaparser.ast.body.ConstructorDeclaration -> callable.nameAsString
                    else -> null
                }
            }.toSet()
            val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in callableNames }.map { it as com.github.javaparser.ast.Node } +
                unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString in callableNames } +
                unit.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java)
            for (call in calls) {
                val arguments = (call as com.github.javaparser.ast.nodeTypes.NodeWithArguments<*>).arguments
                if (arguments.isEmpty()) continue
                // The solver types a generic argument by its bound, which a source parameter may not accept: then the
                // only project callable of that name and arity (no variable arity) is the one javac bound.
                val callable = runCatching {
                    when (call) {
                        is MethodCallExpr -> Neo2612Resolution.method(call, types).toAst().orElse(null)
                        is ObjectCreationExpr -> call.resolve().toAst().orElse(null)
                        is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt -> call.resolve().toAst().orElse(null)
                        else -> null
                    } as? com.github.javaparser.ast.nodeTypes.NodeWithParameters<*>
                }.getOrNull() ?: (call as? ObjectCreationExpr)?.let { creation ->
                    // A construction names its class exactly; an unresolved method call is left to the target compiler,
                    // which rejects a serializer-typed argument for a source-typed parameter.
                    val owner = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return@let null
                    units.flatMap { it.findAll(com.github.javaparser.ast.body.ConstructorDeclaration::class.java) }.filter { constructor ->
                        constructor.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null) == owner &&
                            constructor.parameters.size == arguments.size && constructor.parameters.none { it.isVarArgs }
                    }.singleOrNull() as com.github.javaparser.ast.nodeTypes.NodeWithParameters<*>?
                } ?: continue
                callable.parameters.forEachIndexed { index, parameter ->
                    if (key(parameter) in variableKeys && index < arguments.size) narrowing(unit, arguments[index]) { inScope(parameter.type, call) }
                }
            }
        }
        // A source object reaches `registered` only after its registration supplier bound it, unless its constructor or
        // instance initializers let `this` escape: they may use `this` only to access its own fields, and call only
        // static methods or methods of other objects.
        if (registered) for (member in members.values) {
            val bodies = member.type.constructors.map { it.body } +
                member.type.members.filterIsInstance<com.github.javaparser.ast.body.InitializerDeclaration>().filter { !it.isStatic }.map { it.body } +
                member.type.fields.filter { !it.isStatic }.flatMap { field -> field.variables.mapNotNull { it.initializer.orElse(null) } }
            for (body in bodies) {
                for (self in body.findAll(ThisExpr::class.java)) require(self.typeName.isEmpty && (self.parentNode.orElse(null) as? FieldAccessExpr)?.scope === self) {
                    "Custom serializer ${member.type.nameAsString} may let `this` escape before its registration binds it: ${self.parentNode.orElse(self)}"
                }
                for (call in body.findAll(MethodCallExpr::class.java)) {
                    val scope = call.scope.orElse(null)
                    if (scope != null && scope !is ThisExpr && scope !is SuperExpr) continue
                    require(runCatching { Neo2612Resolution.method(call, types).isStatic }.getOrDefault(false)) {
                        "Custom serializer ${member.type.nameAsString} may let `this` escape before its registration binds it: $call"
                    }
                }
            }
        }
        return viewed
    }

    /** A declaration's identity across parses of its file: its top-level-qualified owner type and its source position. */
    private fun key(node: com.github.javaparser.ast.Node): String =
        node.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse("?") + "@" +
            node.range.map { "${it.begin.line}:${it.begin.column}" }.orElse("?") + ":" + node.javaClass.simpleName

    /** Whether [call]'s declared result is a type variable of its own method bounded by RecipeSerializer. */
    private fun generic(call: MethodCallExpr): Boolean = runCatching {
        val returned = Neo2612Resolution.method(call, types).returnType
        returned.isTypeVariable && returned.asTypeParameter().declaredOnMethod() &&
            returned.asTypeParameter().bounds.let { bounds -> bounds.isNotEmpty() && bounds.all { it.isExtends && sdkReference(it.type) } }
    }.getOrDefault(false)

    /** The declared type of [argument]'s parameter in the call or construction [parent] (null for a variable-arity slot). */
    private fun parameterType(parent: com.github.javaparser.ast.Node, argument: Expression): com.github.javaparser.resolution.types.ResolvedType? = runCatching {
        val (arguments, declaration) = when (parent) {
            is MethodCallExpr -> parent.arguments to Neo2612Resolution.method(parent, types)
            is ObjectCreationExpr -> parent.arguments to parent.resolve()
            is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt -> parent.arguments to parent.resolve()
            else -> return@runCatching null
        }
        val index = arguments.indexOfFirst { it === argument }
        if (index < 0 || (declaration.hasVariadicParameter() && index >= declaration.numberOfParams - 1)) return@runCatching null
        declaration.getParam(index).type
    }.getOrNull()

    /**
     * Null when [expression], evaluated by a getter of [member] (or a lambda inside it with parameters [locals]), reads
     * only immutable state and has no effect; otherwise the first offending node with the reason.
     */
    private fun impure(expression: Expression, member: Member, locals: Set<String>): String? = when (expression) {
        is LiteralExpr -> null
        is ClassExpr -> null
        is EnclosedExpr -> impure(expression.inner, member, locals)
        is CastExpr -> impure(expression.expression, member, locals)
        is ThisExpr -> if (expression.typeName.isEmpty) null else "an enclosing instance `$expression`"
        is BinaryExpr -> impure(expression.left, member, locals) ?: impure(expression.right, member, locals)
        is UnaryExpr -> if (expression.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
                UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)) "an assignment `$expression`"
            else impure(expression.expression, member, locals)
        is ConditionalExpr -> impure(expression.condition, member, locals) ?: impure(expression.thenExpr, member, locals) ?: impure(expression.elseExpr, member, locals)
        is NameExpr -> if (expression.nameAsString in locals) null else {
            val value = runCatching { expression.resolve() }.getOrNull()
            if (value == null) "an unresolved name `$expression`" else if (value.isEnumConstant) null
            else if (!value.isField) "a variable `$expression`" else fieldRead(expression, value.asField(), null)
        }
        is FieldAccessExpr -> {
            val value = runCatching { Neo2612Resolution.field(expression, types) }.getOrNull()
            if (value == null) "an unresolved field `$expression`" else if (value.isEnumConstant) null
            else if (!value.isField) "a value `$expression`" else fieldRead(expression, value.asField(), expression.scope)
        }
        is MethodReferenceExpr -> when (val scope = expression.scope) {
            // Creating an unbound, static or constructor reference evaluates nothing; a bound one evaluates its receiver once.
            // A local (a lambda or factory parameter) parses as a type name; evaluating it reads nothing else.
            is TypeExpr -> if (typeName(scope) || (scope.type as? ClassOrInterfaceType)?.let { it.scope.isEmpty && it.typeArguments.isEmpty && it.nameAsString in locals } == true) null
                else "a method reference receiver `$scope` that is not a type"
            is ThisExpr -> if (scope.typeName.isEmpty) null else "an enclosing instance `$scope`"
            is SuperExpr -> if (scope.typeName.isEmpty) null else "an enclosing instance `$scope`"
            else -> impure(scope, member, locals)
        }
        is LambdaExpr -> {
            // A builder lambda (RecordCodecBuilder.mapCodec) runs inside the getter, so every lambda body is held to the same rules.
            val body = when (val statement = expression.body) {
                is ExpressionStmt -> statement.expression
                is BlockStmt -> (statement.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                else -> null
            }
            if (body == null) "a lambda body that is not one expression `$expression`"
            else impure(body, member, locals + expression.parameters.map { it.nameAsString })
        }
        is MethodCallExpr -> call(expression, member, locals)
        else -> "`$expression`"
    }

    private fun call(call: MethodCallExpr, member: Member, locals: Set<String>): String? {
        val scope = call.scope.orElse(null)
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
        val owners = if (method != null) setOf(method.declaringType().qualifiedName) else candidateOwners(call, locals)
            ?: return "an unresolved call `$call`"
        if (owners.all { codecLibrary(it) }) {
            // A static call's type receiver is not evaluated; every other receiver and argument is.
            val receiver = if (scope == null || (method?.isStatic == true && typeName(scope))) null else impure(scope, member, locals)
            // StreamCodec.of(encoder, decoder) only stores its functions in the codec it returns (StreamCodec 1.21.1 and 26.1.2:
            // encode/decode call them), so a lambda argument runs when the codec is used, in both versions alike: creating it
            // captures its locals and evaluates nothing.
            val deferred = method?.isStatic == true && method.name == "of" && method.declaringType().qualifiedName == "net.minecraft.network.codec.StreamCodec"
            return receiver ?: call.arguments.firstNotNullOfOrNull { if (deferred && it is LambdaExpr) null else impure(it, member, locals) }
        }
        if (method != null && !method.isStatic && call.arguments.isEmpty() && (scope == null || scope is ThisExpr && scope.typeName.isEmpty))
            return finalFieldGetter(method, member)
        if (method != null && method.isStatic && method.declaringType().qualifiedName in projectTypes) {
            factory(method, member)?.let { return "a source factory `$call` that is not a pure creation: $it" }
            val receiver = if (scope == null || typeName(scope)) null else impure(scope, member, locals)
            return receiver ?: call.arguments.firstNotNullOfOrNull { impure(it, member, locals) ?: boundState(it, member) }
        }
        return "a call outside the codec library `$call`"
    }

    /**
     * Null when the source static [method] is a pure factory: one `return` whose value depends only on the parameters and
     * is created without effects, by the getter rules with the parameters as locals, or as an anonymous codec-library
     * class with methods only (no fields or initializers run at creation; its methods run when the codec is used, as the
     * methods of a codec built per 1.21.1 call would).
     */
    private fun factory(method: ResolvedMethodDeclaration, member: Member): String? {
        val declaration = runCatching { method.toAst().orElse(null) }.getOrNull() as? com.github.javaparser.ast.body.MethodDeclaration
            ?: return "no source body"
        val returned = (declaration.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
            ?: return "a body that is not one return"
        val parameters = declaration.parameters.map { it.nameAsString }.toSet()
        if (returned is ObjectCreationExpr && returned.anonymousClassBody.isPresent) {
            val type = runCatching { returned.type.resolve().asReferenceType().qualifiedName }.getOrNull()
            return when {
                type == null || !codecLibrary(type) -> "an anonymous class of `${returned.type}` outside the codec library"
                returned.scope.isPresent -> "a qualified creation `$returned`"
                returned.anonymousClassBody.get().any { it !is com.github.javaparser.ast.body.MethodDeclaration } -> "an anonymous class with fields or initializers"
                else -> returned.arguments.firstNotNullOfOrNull { impure(it, member, parameters) }
            }
        }
        return impure(returned, member, parameters)
    }

    /**
     * Null unless [argument] is a `this` method reference whose methods (every hierarchy declaration of that name, and the
     * methods they call on `this`) read an instance field that is not final.
     */
    private fun boundState(argument: Expression, member: Member): String? {
        val reference = argument as? MethodReferenceExpr ?: return null
        if ((reference.scope as? ThisExpr)?.typeName?.isEmpty != true) return null
        val family = members.values.filter { it.root === member.root }.map { it.type }
        val visited = mutableSetOf<String>()
        fun reads(name: String): String? {
            if (!visited.add(name)) return null
            val declarations = family.flatMap { it.getMethodsByName(name) }
            if (declarations.isEmpty()) return "a bound method `$name` the hierarchy source does not declare"
            for (declaration in declarations) {
                val body = declaration.body.orElse(null) ?: return "an abstract bound method `$name`"
                for (expression in body.findAll(NameExpr::class.java) + body.findAll(FieldAccessExpr::class.java)) {
                    if (expression is FieldAccessExpr && (expression.scope as? ThisExpr)?.typeName?.isEmpty != true) continue
                    val value = runCatching { if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve() }.getOrNull() ?: continue
                    if (!value.isField || value.asField().isStatic) continue
                    if (!isFinal(value.asField())) return "a bound method `$name` reading the non-final field `$expression`"
                }
                for (inner in body.findAll(MethodCallExpr::class.java)) {
                    val scope = inner.scope.orElse(null)
                    if (scope != null && !(scope is ThisExpr && scope.typeName.isEmpty)) continue
                    val resolved = runCatching { inner.resolve() }.getOrNull() ?: continue
                    if (resolved.isStatic || members[resolved.declaringType().qualifiedName]?.root !== member.root) continue
                    reads(inner.nameAsString)?.let { return it }
                }
            }
            return null
        }
        return reads(reference.identifier)
    }

    /**
     * The declaring types every same-name method of [call]'s receiver could bind to, when the solver cannot type the
     * call (a builder lambda's parameter): the receiver's erasure is known, so javac's choice is among these.
     */
    private fun candidateOwners(call: MethodCallExpr, locals: Set<String>): Set<String>? = runCatching {
        candidates(call, locals)?.map { it.declaringType().qualifiedName }?.toSet()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    /** The same-name, same-arity methods of [call]'s receiver erasure (see [candidateOwners]). */
    private fun candidates(call: MethodCallExpr, locals: Set<String>): List<ResolvedMethodDeclaration>? {
        val scope = call.scope.orElse(null) ?: return null
        val declaration = receiverDeclaration(scope, locals) ?: return null
        return declaration.allMethods.map { it.declaration }.filter { it.name == call.nameAsString && it.numberOfParams == call.arguments.size }
            .takeIf { it.isNotEmpty() }
    }

    /** The class or interface of [expression]'s static type erasure: a builder lambda's parameter, or a call's declared return. */
    private fun receiverDeclaration(expression: Expression, locals: Set<String>): com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? {
        val type = when {
            expression is NameExpr && expression.nameAsString in locals -> {
                val lambda = generateSequence(expression.parentNode.orElse(null)) { it.parentNode.orElse(null) }.filterIsInstance<LambdaExpr>()
                    .firstOrNull { lambda -> lambda.parameters.any { it.nameAsString == expression.nameAsString } } ?: return null
                Neo2612Resolution.lambdaParameterErasure(lambda, lambda.parameters.indexOfFirst { it.nameAsString == expression.nameAsString }, types)
            }
            expression is MethodCallExpr -> {
                // Every candidate must return the same class or interface, or the receiver stays unknown.
                val methods = runCatching { listOf(Neo2612Resolution.method(expression, types)) }.getOrNull() ?: candidates(expression, locals) ?: return null
                val returns = methods.map { it.returnType }.filter { it.isReferenceType }.map { it.asReferenceType() }
                if (returns.size != methods.size || returns.map { it.qualifiedName }.toSet().size != 1) return null
                returns.first()
            }
            else -> runCatching { Neo2612Resolution.type(expression, types) }.getOrNull()
        }
        return type?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
    }

    /** Null when [method], called on `this`, returns a final instance field in every hierarchy declaration of its name. */
    private fun finalFieldGetter(method: ResolvedMethodDeclaration, member: Member): String? {
        val family = members.values.filter { it.root === member.root }
        val declarations = family.flatMap { candidate -> candidate.type.getMethodsByName(method.name).filter { it.parameters.isEmpty() } }
        val owner = method.declaringType().qualifiedName
        if (members[owner]?.root !== member.root || declarations.isEmpty()) return "a call `${method.name}()` the hierarchy source does not declare"
        for (declaration in declarations) {
            if (declaration.isAbstract || declaration.isStatic) return "an abstract or static `${declaration.nameAsString}()`"
            val returned = (declaration.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                ?: return "a getter `${declaration.nameAsString}()` that is not one return"
            val field = when (returned) {
                is NameExpr -> runCatching { returned.resolve() }.getOrNull()
                is FieldAccessExpr -> if (returned.scope is ThisExpr && (returned.scope as ThisExpr).typeName.isEmpty) runCatching { returned.resolve() }.getOrNull() else null
                else -> null
            }
            if (field == null || !field.isField || field.asField().isStatic || !isFinal(field.asField()))
                return "a getter `${declaration.nameAsString}()` that does not return a final field of this"
        }
        return null
    }

    private fun fieldRead(expression: Expression, field: ResolvedFieldDeclaration, scope: Expression?): String? {
        if (field.isStatic) {
            // An instance receiver of a static field would still be evaluated.
            if (scope != null && !typeName(scope)) return "a static field read through a value `$expression`"
            if (isFinal(field)) return null
            val owner = field.declaringType()
            if (owner.qualifiedName in projectTypes) return "a mutable static field `$expression`; it needs immutable source field ownership"
            val binary = (if (owner.packageName.isEmpty()) "" else owner.packageName.replace('.', '/') + "/") + owner.className.replace('.', '$')
            staticReads += StaticField(binary, field.name)
            return null
        }
        if (scope != null && !(scope is ThisExpr && scope.typeName.isEmpty)) return "a field of another object `$expression`"
        return if (isFinal(field)) null else "a non-final field `$expression`"
    }

    /**
     * Whether a method reference scope or static field receiver names a type, never a variable or a field. JavaParser
     * parses an ambiguous dotted name as either; javac (JLS 6.5.2) reads a leftmost variable, or a field of a type, as
     * an expression, and only a chain of packages and member types as a type.
     */
    private fun typeName(scope: Expression): Boolean = runCatching {
        val names: List<String> = when (scope) {
            is TypeExpr -> {
                val type = scope.type as? ClassOrInterfaceType ?: return@runCatching true
                val chain = generateSequence(type) { it.scope.orElse(null) }.toList().reversed()
                if (chain.any { it.typeArguments.isPresent }) return@runCatching true
                chain.map { it.nameAsString }
            }
            is NameExpr -> listOf(scope.nameAsString)
            is FieldAccessExpr -> generateSequence<Expression>(scope) { (it as? FieldAccessExpr)?.scope }.toList().reversed().map {
                when (it) { is NameExpr -> it.nameAsString; is FieldAccessExpr -> it.nameAsString; else -> return@runCatching false }
            }
            else -> return@runCatching false
        }
        val context = JavaParserFactory.getContext(scope, types)
        if (context.solveSymbol(names.first()).isSolved) return@runCatching false
        var owner: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? = null
        var prefix: String? = null
        for (name in names) {
            val current = owner
            if (current == null) {
                prefix = if (prefix == null) name else "$prefix.$name"
                val solved = runCatching { context.solveType(prefix) }.getOrNull()
                owner = if (solved != null && solved.isSolved && solved.correspondingDeclaration.isReferenceType) solved.correspondingDeclaration.asReferenceType()
                    else types.tryToSolveType(prefix).takeIf { it.isSolved }?.correspondingDeclaration
            } else {
                if (current.hasField(name)) return@runCatching false
                owner = current.internalTypes().firstOrNull { it.name == name } ?: return@runCatching false
            }
        }
        owner != null
    }.getOrDefault(false)

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun generated(): Map<Path, String> {
        val legacy = (roots.values.mapNotNull { it.legacy } + referenced).distinct()
        if (roots.isEmpty() && legacy.isEmpty()) return emptyMap()
        fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", recipesPackage)
        val directory = project.resolve("src/main/java/${recipesPackage.replace('.', '/')}")
        return mapOf(directory.resolve("LegacyRecipeBindings.java") to template("LegacyRecipeBindings.java.template")) +
            legacy.associate { directory.resolve("${it.simpleName}.java") to template(it.template) }
    }

    /** A library serializer base 26.1.2 removed, reproduced by a generated class of the same members (api-types.json renames it). */
    data class LegacyBase(val library: String, val simpleName: String, val template: String)

    companion object {
        /**
         * Nitrogen 1.21.1-1.1.25 `BlockStateRecipeSerializer<T>` (removed in Nitrogen 26.1.2-1.3.5): factory, map codec
         * and stream codec final fields built in the constructor; `codec()`/`streamCodec()` return them; fromNetwork/
         * toNetwork use `BlockStateIngredient.CONTENTS_STREAM_CODEC`, `BlockStateRecipeUtil.readPair/writePair` and an
         * optional function id, all present with the same wire format in Nitrogen 26.1.2.
         */
        val legacyBases = listOf(LegacyBase("com.aetherteam.nitrogen.recipe.serializer.BlockStateRecipeSerializer",
            "LegacyBlockStateRecipeSerializer", "LegacyBlockStateRecipeSerializer.java.template"))

        /** Codec builders: value-returning combinators of DataFixerUpper serialization and Minecraft stream codecs. */
        fun codecLibrary(owner: String) = owner in setOf("com.mojang.serialization.Codec", "com.mojang.serialization.MapCodec",
            "com.mojang.serialization.Encoder", "com.mojang.serialization.Decoder", "com.mojang.serialization.MapEncoder",
            "com.mojang.serialization.MapDecoder", "com.mojang.serialization.codecs.RecordCodecBuilder",
            "com.mojang.serialization.codecs.RecordCodecBuilder.Instance", "com.mojang.datafixers.kinds.Kind1",
            "com.mojang.datafixers.kinds.Applicative", "com.mojang.datafixers.kinds.Functor",
            "net.minecraft.network.codec.StreamCodec", "net.minecraft.network.codec.StreamEncoder",
            "net.minecraft.network.codec.StreamDecoder", "net.minecraft.network.codec.ByteBufCodecs") ||
            Regex("com\\.mojang\\.datafixers\\.Products\\.P\\d+").matches(owner)

        /** A field's `final` modifier from its source, class file or reflection model; anything else counts as mutable. */
        fun isFinal(field: ResolvedFieldDeclaration): Boolean = runCatching {
            if (field.declaringType().isInterface) return@runCatching true
            when (field) {
                is JavaParserFieldDeclaration -> field.wrappedNode.isFinal
                else -> {
                    val holder = listOf("ctField", "field").firstNotNullOfOrNull { name ->
                        generateSequence<Class<*>>(field.javaClass) { it.superclass }.firstNotNullOfOrNull { type ->
                            runCatching { type.getDeclaredField(name) }.getOrNull() } } ?: return@runCatching false
                    holder.isAccessible = true
                    val model = holder.get(field) ?: return@runCatching false
                    val modifiers = model.javaClass.getMethod("getModifiers").invoke(model) as Int
                    modifiers and 0x0010 != 0
                }
            }
        }.getOrDefault(false)
    }
}

package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.neoforge.ResolvedSourceModule
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.zip.ZipFile

/**
 * A public library member whose call shape a consumer's port must change because the library's port threads item lookups.
 * - `lookupParameter`: the method takes the caller's data-run item lookup (`HolderGetter<Item>`) as a new first parameter.
 * - `materialize`: a no-argument accessor of a lookup carrier ([Neo2612LookupCarriers]); a caller passes its data-run item lookup
 *   to the one-parameter overload, unless the receiver comes from one of the [concrete] factories of the owner.
 * - `materializeOnly`: another public reader of a carrier's deferred value; callable only on receivers from [concrete] factories.
 * - `registriesParameter`: the method takes the caller's data-run registries (`HolderLookup.Provider`) as a new first parameter,
 *   and is renamed [target] when that is set ([Neo2612LibraryDatagen]).
 */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable data class DatagenContractEntry(val owner: String, val method: String, val parameters: List<String>, val kind: String,
    val concrete: List<String> = emptyList(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER) val target: String? = null)

/** `META-INF/modporter/datagen-contracts.json` of a ported library. */
@Serializable data class DatagenContractManifest(val schemaVersion: Int, val from: String, val to: String, val library: String,
    val entries: List<DatagenContractEntry> = emptyList())

internal object DatagenContracts {
    const val MANIFEST = "META-INF/modporter/datagen-contracts.json"
    val KINDS = setOf("lookupParameter", "materialize", "materializeOnly", "registriesParameter")
    val json = Json { prettyPrint = true; encodeDefaults = true }
    const val ITEM_LOOKUP = "net.minecraft.core.HolderGetter<net.minecraft.world.item.Item>"
    const val INGREDIENT = "net.minecraft.world.item.crafting.Ingredient"

    /** The datagen manifests of the pinned port candidates whose 1.21.1 modules are on the consumer's source classpath. */
    fun linked(candidates: PortCandidateCatalog, target: PlatformCoordinate, modules: List<ResolvedSourceModule>): List<DatagenContractManifest> {
        val keys = modules.map { it.key }.toSet()
        return candidates.verifyFor(target).filter { it.entry.sourceModules().any(keys::contains) }.mapNotNull { pin ->
            ZipFile(pin.artifact.toFile()).use { jar ->
                val entry = jar.getEntry(MANIFEST) ?: return@mapNotNull null
                val manifest = jar.getInputStream(entry).use { Json.decodeFromString(DatagenContractManifest.serializer(), it.readBytes().decodeToString()) }
                require(manifest.schemaVersion == 1 && manifest.from == "neoforge@1.21.1" && manifest.to == target.toString()) {
                    "Datagen contract manifest of ${pin.entry.sourceModule} is for another route: ${manifest.from} -> ${manifest.to}"
                }
                require(manifest.entries.all { it.kind in KINDS }) { "Datagen contract manifest of ${pin.entry.sourceModule} has an unknown entry" }
                manifest
            }
        }
    }
}

/**
 * Lookup carriers of a library: a value class that keeps a 1.21.1 tag ingredient in a private final field and hands it out.
 *
 * 1.21.1 `Ingredient.of(TagKey)` made a TagValue that resolved its tag only when used; 26.1.2 `Ingredient.of(HolderSet)` needs
 * the tag's named set from an item lookup when it is made. A public factory such as Registrate's `DataIngredient.tag(TagKey)`
 * is called by consumers wherever they build recipes (in suppliers too), long before a data-run lookup is at hand, so the
 * factory cannot take one. The ingredient is only ever used through the carrier's readers, though: the carrier keeps the tag
 * and materializes `Ingredient.of(lookup.getOrThrow(tag))` once, on the first read that brings the data run's item lookup
 * (the same value a data-run `Ingredient.of(tag)` gets, see [Neo2612Datagen]), and returns that same instance afterwards, as
 * 1.21.1 returned its one TagValue ingredient. The no-argument accessor keeps the 1.21.1 result for every carrier that holds a
 * concrete ingredient; for a deferred tag it needs the lookup, so the library's own readers and every consumer reader pass
 * their data-run lookup (library manifest kind `materialize`), or keep the 1.21.1 call on receivers made by a concrete factory.
 *
 * Structural conditions, each checked: the tag site is the ingredient argument of a pure forwarding factory or constructor of
 * the carrier, which stores that parameter, and nothing else, in a private final `Ingredient` field; every other use of the
 * field is a constructor assignment from a parameter, `return field;` in a public no-argument instance accessor, or the
 * receiver of a delegated call; the tag is a parameter of the factory that it never reassigns. Anything else keeps the
 * ordinary lookup threading (and its fail-closed report).
 */
internal class Neo2612LookupCarriers(private val units: List<CompilationUnit>, private val types: TypeSolver) {
    class Carrier(val type: TypeDeclaration<*>, val storage: FieldDeclaration, val accessors: List<MethodDeclaration>,
                  val delegates: List<MethodDeclaration>, val factories: List<MethodDeclaration>) {
        val owner: String get() = type.fullyQualifiedName.orElseThrow()
        val name: String get() = storage.variables.single().nameAsString
        val capitalized: String get() = name.replaceFirstChar { it.uppercase() }
    }

    private class Site(val call: MethodCallExpr, val holder: Expression, val tag: NameExpr, val carrier: Carrier)

    private val carriers = LinkedHashMap<String, Carrier>()
    private val sites = LinkedHashMap<String, Site>()

    private fun key(node: Node): String = node.findCompilationUnit().map { cu ->
        cu.packageDeclaration.map { it.nameAsString }.orElse("") + ":" + (cu.types.firstOrNull()?.nameAsString ?: "")
    }.orElse("") + "@" + node.range.map { "${it.begin.line}:${it.begin.column}-${it.end.line}:${it.end.column}" }.orElse("?")

    /** A tag-ingredient site this transport defers: it takes no lookup where it is written. */
    fun covers(call: MethodCallExpr): Boolean = key(call) in sites

    val any: Boolean get() = carriers.isNotEmpty()

    /** The carrier whose `materialize` accessor (or `materializeOnly` reader, when [readers]) [call] resolves to, if any. */
    fun reader(call: MethodCallExpr, readers: Boolean = false): Carrier? {
        if (carriers.isEmpty()) return null
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return null
        val carrier = carriers[runCatching { method.declaringType().qualifiedName }.getOrNull()] ?: return null
        val signature = runCatching { method.qualifiedSignature }.getOrNull()
        val pool = if (readers) carrier.delegates else carrier.accessors
        return carrier.takeIf { pool.any { runCatching { it.resolve().qualifiedSignature }.getOrNull() == signature } }
    }

    fun analyze() {
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "of" || call.arguments.size != 1) continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (runCatching { method.declaringType().qualifiedName }.getOrNull() != DatagenContracts.INGREDIENT) continue
            val argument = call.getArgument(0) as? NameExpr ?: continue
            if (runCatching { Neo2612Resolution.type(argument, types).describe() }.getOrNull()?.startsWith("net.minecraft.tags.TagKey<") != true) continue
            site(call, argument)?.let { sites[key(call)] = it; carriers.putIfAbsent(it.carrier.owner, it.carrier) }
        }
    }

    private fun site(call: MethodCallExpr, tag: NameExpr): Site? {
        val factory = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (!factory.isStatic) return null
        // The tag is a parameter of the factory that it never reassigns, so reading it again reads the same value.
        val parameter = factory.parameters.firstOrNull { it.nameAsString == tag.nameAsString } ?: return null
        if (factory.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == parameter.nameAsString }) return null
        val type = factory.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (type.isInterface || type.fullyQualifiedName.isEmpty) return null
        val holder = call.parentNode.orElse(null) as? Expression ?: return null
        val index = when (holder) {
            is MethodCallExpr -> holder.arguments.indexOfFirst { it === call }
            is ObjectCreationExpr -> holder.arguments.indexOfFirst { it === call }
            else -> -1
        }
        if (index < 0) return null
        val constructor: ConstructorDeclaration
        val constructorIndex: Int
        when (holder) {
            is ObjectCreationExpr -> {
                constructor = constructorOf(type, holder) ?: return null
                constructorIndex = index
            }
            is MethodCallExpr -> {
                // A pure forwarding factory of the carrier: `return new Carrier(...)` passing the parameter on unchanged.
                val forwarding = forwardingFactory(type, holder) ?: return null
                val returned = (forwarding.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? ObjectCreationExpr ?: return null
                val name = forwarding.getParameter(index).nameAsString
                constructorIndex = returned.arguments.indexOfFirst { (it as? NameExpr)?.nameAsString == name }
                if (constructorIndex < 0 || returned.arguments.count { argument -> argument.findAll(NameExpr::class.java).any { it.nameAsString == name } } != 1) return null
                constructor = constructorOf(type, returned) ?: return null
            }
            else -> return null
        }
        val field = storedField(type, constructor, constructorIndex) ?: return null
        val carrier = carriers[type.fullyQualifiedName.get()] ?: carrierOf(type, field) ?: return null
        if (carrier.storage !== field) return null
        return Site(call, holder, tag, carrier)
    }

    private fun forwardingFactory(type: ClassOrInterfaceDeclaration, call: MethodCallExpr): MethodDeclaration? {
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return null
        if (runCatching { method.declaringType().qualifiedName }.getOrNull() != type.fullyQualifiedName.orElse(null)) return null
        val signature = method.qualifiedSignature
        return type.methods.firstOrNull { it.isStatic && runCatching { it.resolve().qualifiedSignature }.getOrNull() == signature }
    }

    private fun constructorOf(type: ClassOrInterfaceDeclaration, creation: ObjectCreationExpr): ConstructorDeclaration? {
        val resolved = runCatching { creation.resolve() }.getOrNull() ?: return null
        if (runCatching { resolved.declaringType().qualifiedName }.getOrNull() != type.fullyQualifiedName.orElse(null)) return null
        val signature = resolved.qualifiedSignature
        return type.constructors.firstOrNull { runCatching { it.resolve().qualifiedSignature }.getOrNull() == signature }
    }

    /** The private final Ingredient field that [constructor] stores its parameter [index] in, and does nothing else with. */
    private fun storedField(type: ClassOrInterfaceDeclaration, constructor: ConstructorDeclaration, index: Int): FieldDeclaration? {
        val parameter = constructor.parameters.getOrNull(index)?.nameAsString ?: return null
        val uses = constructor.body.findAll(NameExpr::class.java).filter { it.nameAsString == parameter }
        val use = uses.singleOrNull() ?: return null
        val assignment = use.parentNode.orElse(null) as? AssignExpr ?: return null
        if (assignment.value !== use || assignment.operator != AssignExpr.Operator.ASSIGN || assignment.parentNode.orElse(null) !is ExpressionStmt) return null
        val name = fieldName(assignment.target) ?: return null
        return type.fields.firstOrNull { field -> field.variables.size == 1 && field.variables[0].nameAsString == name }
    }

    /** `name` and `this.name` under [node]: the syntactic references to the field [name]. */
    private fun fieldReferences(node: Node, name: String): List<Expression> =
        node.findAll(NameExpr::class.java).filter { it.nameAsString == name }.map<NameExpr, Expression> { it } +
            node.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == name && it.scope is ThisExpr }

    private fun fieldName(target: Expression): String? = when {
        target is NameExpr -> target.nameAsString
        target is FieldAccessExpr && target.scope is ThisExpr && (target.scope as ThisExpr).typeName.isEmpty -> target.nameAsString
        else -> null
    }

    private fun carrierOf(type: ClassOrInterfaceDeclaration, field: FieldDeclaration): Carrier? {
        if (!field.isPrivate || !field.isFinal || field.isStatic || field.variables[0].initializer.isPresent) return null
        if (runCatching { field.variables[0].type.resolve().describe() }.getOrNull() != DatagenContracts.INGREDIENT) return null
        val name = field.variables[0].nameAsString
        if (type.members.any { member -> member is com.github.javaparser.ast.nodeTypes.NodeWithSimpleName<*> && member.nameAsString.startsWith("modporter") } ||
            type.fields.any { it.variables.any { variable -> variable.nameAsString.startsWith("modporter") } }) return null
        val accessors = mutableListOf<MethodDeclaration>()
        val delegates = mutableListOf<MethodDeclaration>()
        val references = fieldReferences(type, name)
        for (reference in references) {
            // A local or parameter of the same name is not the field.
            val callable = reference.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
            if (reference is NameExpr && callable != null) {
                // A parameter of the method or constructor scopes its whole body: the simple name never denotes the field there.
                if (callable.parameters.any { it.nameAsString == name }) continue
                // A local or lambda parameter scopes only part of it: not proven which one the name denotes.
                if (callable.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString == name } ||
                    callable.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == name }) return null
            }
            val owner = reference.findAncestor(TypeDeclaration::class.java).orElse(null)
            if (owner !== type || reference.findAncestor(ObjectCreationExpr::class.java).map { it.anonymousClassBody.isPresent }.orElse(false)) return null
            val parent = reference.parentNode.orElse(null)
            when {
                parent is AssignExpr && parent.target === reference -> {
                    val constructor = callable as? ConstructorDeclaration ?: return null
                    val value = parent.value as? NameExpr ?: return null
                    if (constructor.parameters.none { it.nameAsString == value.nameAsString }) return null
                }
                parent is ReturnStmt && callable is MethodDeclaration && callable.isPublic && !callable.isStatic && callable.parameters.isEmpty() &&
                    callable.body.orElse(null)?.statements?.singleOrNull() === parent -> {
                    if (type.methods.any { it.nameAsString == callable.nameAsString && it.parameters.size == 1 }) return null
                    accessors += callable
                }
                parent is MethodCallExpr && parent.scope.orElse(null) === reference && callable is MethodDeclaration && !callable.isStatic -> {
                    if (delegates.none { it === callable }) delegates += callable
                }
                else -> return null
            }
        }
        if (accessors.isEmpty()) return null
        val factories = type.methods.filter { it.isStatic && it.isPublic && runCatching { it.type.resolve().describe() }.getOrNull() == type.fullyQualifiedName.get() }
        return Carrier(type, field, accessors, delegates.filter { it.isPublic }, factories)
    }

    /** Public factories of [carrier] whose results never hold a deferred tag (they reach no deferred site). */
    private fun concrete(carrier: Carrier): List<MethodDeclaration> {
        val deferring = HashSet<String>()
        sites.values.filter { it.carrier === carrier }.forEach { site -> site.call.findAncestor(MethodDeclaration::class.java).ifPresent { deferring += it.nameAsString + "/" + key(it) } }
        var grown = true
        while (grown) {
            grown = false
            for (factory in carrier.type.methods.filter { it.isStatic }) {
                val id = factory.nameAsString + "/" + key(factory)
                if (id in deferring) continue
                val calls = factory.findAll(MethodCallExpr::class.java).mapNotNull { call -> runCatching { Neo2612Resolution.method(call, types) }.getOrNull() }
                val reaches = calls.any { resolved -> carrier.type.methods.any { method ->
                    method.nameAsString + "/" + key(method) in deferring && runCatching { method.resolve().qualifiedSignature }.getOrNull() == resolved.qualifiedSignature } }
                if (reaches) { deferring += id; grown = true }
            }
        }
        return carrier.factories.filter { it.nameAsString + "/" + key(it) !in deferring }
    }

    /** Parameter types as a consumer's resolved 1.21.1 declaration describes them (a variable arity is its array type). */
    private fun parameters(method: MethodDeclaration): List<String> {
        val resolved = method.resolve()
        return (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
    }

    fun entries(): List<DatagenContractEntry> = carriers.values.flatMap { carrier ->
        val concrete = concrete(carrier).map { "${it.nameAsString}(${parameters(it).joinToString(",")})" }
        carrier.accessors.map { DatagenContractEntry(carrier.owner, it.nameAsString, emptyList(), "materialize", concrete) } +
            carrier.delegates.map { DatagenContractEntry(carrier.owner, it.nameAsString, parameters(it), "materializeOnly", concrete) }
    }

    fun notes(): List<String> = carriers.values.map { carrier ->
        "${carrier.owner}#${carrier.name} keeps a deferred tag (from ${sites.values.filter { it.carrier === carrier }.joinToString { site ->
            site.call.findAncestor(MethodDeclaration::class.java).map { it.nameAsString }.orElse("?") }}) and materializes " +
            "Ingredient.of(lookup.getOrThrow(tag)) once, on the first read that passes the data run's item lookup " +
            "(${carrier.accessors.joinToString { "${it.nameAsString}(HolderGetter<Item>)" }}); the no-argument reader keeps the 1.21.1 value " +
            "for concrete ingredients and throws for a tag nobody materialized. Recorded in ${DatagenContracts.MANIFEST} for consumer ports"
    }

    /** Rewrites of [unit]: deferred sites, the carrier's state, materializer and lookup-taking accessor overloads. */
    fun plan(unit: CompilationUnit, reprints: MutableList<Expression>): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (carrier in carriers.values) {
            val type = unit.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull { it.fullyQualifiedName.orElse(null) == carrier.owner } ?: continue
            val field = type.fields.first { it.variables.size == 1 && it.variables[0].nameAsString == carrier.name }
            val simple = type.nameAsString
            val name = carrier.name
            val tagField = "modporter${carrier.capitalized}Tag"
            val materialize = "modporter${carrier.capitalized}"
            val defer = "modporterDefer${carrier.capitalized}"
            for (site in sites.values.filter { it.carrier === carrier }) {
                val call = unit.findAll(MethodCallExpr::class.java).firstOrNull { key(it) == key(site.call) } ?: continue
                val holder = call.parentNode.get() as Expression
                val tag = site.tag.nameAsString
                // Edits inside a node a rule creates are not observed by the lexical printer: reprinted after every rewrite.
                val deferred = MethodCallExpr(NameExpr(simple), defer)
                reprints += deferred
                actions += {
                    check(call.replace(CastExpr(StaticJavaParser.parseClassOrInterfaceType(DatagenContracts.INGREDIENT), NullLiteralExpr())))
                    check(holder.replace(deferred))
                    deferred.addArgument(holder)
                    deferred.addArgument(NameExpr(tag))
                }
            }
            for (accessor in carrier.accessors.mapNotNull { a -> type.methods.firstOrNull { key(it) == key(a) } }) actions += {
                (accessor.body.get().statements.single() as ReturnStmt).setExpression(StaticJavaParser.parseExpression("this.$materialize(null)"))
            }
            for (delegate in carrier.delegates.mapNotNull { d -> type.methods.firstOrNull { key(it) == key(d) } }) {
                val receivers = fieldReferences(delegate, name)
                for (receiver in receivers) actions += { check(receiver.replace(StaticJavaParser.parseExpression("this.$materialize(null)"))) }
            }
            actions += {
                field.removeModifier(Modifier.Keyword.FINAL)
                val ingredient = DatagenContracts.INGREDIENT
                val items = DatagenContracts.ITEM_LOOKUP
                // The lexical printer drops a Javadoc of an added member, so the generated members carry none.
                type.addMember(StaticJavaParser.parseBodyDeclaration("private net.minecraft.tags.TagKey<net.minecraft.world.item.Item> $tagField;"))
                type.addMember(StaticJavaParser.parseMethodDeclaration(
                    "private static $simple $defer($simple value, net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { value.$tagField = tag; return value; }"))
                type.addMember(StaticJavaParser.parseMethodDeclaration("""
                    private synchronized $ingredient $materialize($items items) {
                        if (this.$tagField != null && this.$name == null) {
                            if (items == null) throw new IllegalStateException("$simple of tag " + this.$tagField.location() + " needs a data run's item lookup to become an ingredient");
                            this.$name = $ingredient.of(items.getOrThrow(this.$tagField));
                        }
                        return this.$name;
                    }
                """.trimIndent()))
                for (accessor in carrier.accessors) type.addMember(StaticJavaParser.parseMethodDeclaration(
                    "public $ingredient ${accessor.nameAsString}($items modporterItems) { return this.$materialize(modporterItems); }"))
            }
        }
        return actions
    }
}

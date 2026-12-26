package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserMethodDeclaration
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.neoforge.ResolvedSourceModule
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Path
import java.util.zip.ZipFile

/** A library member whose 1.21.1 parameter carries a client colour or chunk layer value (see [Neo2612LibraryClientContracts]). */
@Serializable data class ClientContractEntry(val owner: String, val method: String, val parameters: List<String>, val parameter: Int, val kind: String)

/** `META-INF/modporter/client-contracts.json` of a ported library: its client tables and their entry points. */
@Serializable data class ClientContractManifest(val schemaVersion: Int, val from: String, val to: String, val library: String,
    val itemColors: String? = null, val blockTints: String? = null, val blockLayers: String? = null,
    /** The library's LegacyFluidType and LegacyClientFluidTypeExtensions (Neo2612ClientFluids), which consumers replay for their fluids. */
    val fluidTypes: String? = null, val fluidExtensions: String? = null,
    val entries: List<ClientContractEntry> = emptyList(),
    /** The library's generated LegacyDimensionEffects (Neo2612DimensionEffects) and the dimension types it answers for. */
    val dimensionEffects: DimensionEffectsContract? = null)

/** A ported mod's or library's 1.21.1 dimension effects entry: `table#isFoggyAt(ClientLevel, int, int)` for each of [types]. */
@Serializable data class DimensionEffectsContract(val table: String, val types: List<String>)

/** A class moved across packages between a 1.21.1 dependency JAR and its pinned 26.1.2 port artifact. */
data class LinkedRelocatedType(val from: String, val to: String, val targetClass: String, val sha256: String)

internal object ClientContracts {
    const val MANIFEST = "META-INF/modporter/client-contracts.json"
    const val ITEM_EVENT = "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item"
    const val BLOCK_EVENT = "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Block"
    const val ITEM_COLOR = "net.minecraft.client.color.item.ItemColor"
    const val BLOCK_COLOR = "net.minecraft.client.color.block.BlockColor"
    const val RENDER_TYPE = "net.minecraft.client.renderer.RenderType"
    const val RENDER_TYPES = "net.minecraft.client.renderer.ItemBlockRenderTypes"
    const val BLOCK = "net.minecraft.world.level.block.Block"
    const val FLUID = "net.minecraft.world.level.material.Fluid"
    /** 1.21.1 RenderType chunk layer factories with a 26.1.2 pipeline counterpart (as [Neo2612BlockLayers]); tripwire has none. */
    val FACTORIES = mapOf("solid" to "SOLID", "cutoutMipped" to "CUTOUT_MIPPED", "cutout" to "CUTOUT", "translucent" to "TRANSLUCENT")
    val json = Json { prettyPrint = true; encodeDefaults = true }

    /** A project without a mod of its own (Registrate's main source set) whose generated support has a package owner. */
    fun isLibrary(project: Path) = Neo2612ModMetadata.modIdOrNull(project) == null && Neo2612ModMetadata.supportOwner(project) != null

    fun qualified(type: ClassOrInterfaceType): String? = runCatching { type.resolve().let { if (it.isReferenceType) it.asReferenceType().qualifiedName else null } }.getOrNull()

    fun signature(method: ResolvedMethodLikeDeclaration) = (0 until method.numberOfParams).map { method.getParam(it).type.describe() }

    /** The declaration whose declared type holds [node]: a variable declarator or a parameter, else null. */
    fun declarationOf(node: ClassOrInterfaceType): Node? =
        node.findAncestor(VariableDeclarator::class.java).orElse(null)?.takeIf { owner -> owner.type.findAll(ClassOrInterfaceType::class.java).any { it === node } }
            ?: node.findAncestor(Parameter::class.java).orElse(null)?.takeIf { owner -> owner.type.findAll(ClassOrInterfaceType::class.java).any { it === node } }

    /**
     * Re-declares the declaration's current type with every type named [simple] replaced, the way the API type
     * pass re-declares projected variables (declarator types can be lexical phantoms shared with a field).
     */
    fun declaredType(owner: Node): com.github.javaparser.ast.type.Type = when (owner) { is VariableDeclarator -> owner.type; is Parameter -> owner.type; else -> error("Not a declaration: $owner") }

    fun retype(owner: Node, simple: String, replacement: String, original: com.github.javaparser.ast.type.Type) {
        val current = when (owner) { is VariableDeclarator -> owner.type; is Parameter -> owner.type; else -> error("Not a declaration: $owner") }
        // A parameter type prints only nested replacements; a declarator type re-declared by the API type pass is a fresh copy.
        if (owner is Parameter || current !== original) {
            // The API type pass already re-declared this type (a projected copy the printer prints whole): edit it in place,
            // as a second re-declaration of a phantom declarator type desynchronises the lexical printer.
            val targets = current.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == simple }
            check(targets.isNotEmpty()) { "Declared type lost its $simple reference: $owner" }
            check(owner is Parameter || targets.none { it === current }) { "A re-declared $simple declaration type cannot be re-declared twice: $owner" }
            targets.forEach { it.replace(StaticJavaParser.parseClassOrInterfaceType(replacement)) }
            return
        }
        val copy = current.clone()
        val targets = copy.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == simple }
        check(targets.isNotEmpty()) { "Declared type lost its $simple reference: $owner" }
        targets.forEach { it.replace(StaticJavaParser.parseClassOrInterfaceType(replacement)) }
        if (current is ClassOrInterfaceType && current.nameAsString == simple) {
            // The declared type itself was the target: the copy's root cannot be replaced inside the copy.
            val root = StaticJavaParser.parseClassOrInterfaceType(replacement)
            if (owner is VariableDeclarator) owner.setType(root) else (owner as Parameter).setType(root)
            return
        }
        if (owner is VariableDeclarator) owner.setType(copy) else (owner as Parameter).setType(copy)
    }

    /** Removes single-type imports of the given simple names that no remaining type or name reference uses. */
    fun dropUnused(unit: CompilationUnit, simples: Set<String>) {
        for (imported in unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') in simples }.toList()) {
            val simple = imported.nameAsString.substringAfterLast('.')
            val used = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple && !it.scope.isPresent } ||
                unit.findAll(NameExpr::class.java).any { it.nameAsString == simple }
            if (!used) imported.remove()
        }
    }
}

/** The common strict transport for external linked manifests and a library's own in-memory manifest. */
private object ClientContractTransport {
    private const val LAYER_SUPPLIER = "Supplier<Supplier<RenderType>>"

    private fun table(manifests: List<ClientContractManifest>, kind: String, select: (ClientContractManifest) -> String?): String {
        val tables = manifests.mapNotNull(select).distinct()
        return tables.singleOrNull() ?: throw IllegalArgumentException(
            if (tables.isEmpty()) "No linked library declares a $kind table" else "Linked libraries declare several $kind tables: ${tables.joinToString()}")
    }

    /** The chain root of a builder call: the outermost call of which [call] is a scope. */
    private fun chainRoot(call: MethodCallExpr): MethodCallExpr {
        var current = call
        while (true) {
            val parent = current.parentNode.orElse(null) as? MethodCallExpr ?: return current
            if (parent.scope.orElse(null) !== current) return current
            current = parent
        }
    }

    /** The registry path of the block a builder chain registers: `block("path", ...)` at its base, else null. */
    private fun blockName(call: MethodCallExpr): String? {
        var scope = call.scope.orElse(null)
        while (scope is MethodCallExpr) {
            if (scope.nameAsString == "block") (scope.arguments.firstOrNull() as? StringLiteralExpr)?.let { return it.asString() }
            scope = scope.scope.orElse(null)
        }
        return null
    }

    /** `() -> RenderType::factory` or `() -> () -> RenderType.factory()` with a 26.1.2 counterpart, else null. */
    private fun constantLayer(argument: Expression): String? {
        val outer = argument as? LambdaExpr ?: return null
        if (outer.parameters.isNotEmpty()) return null
        val body = outer.expressionBody.orElse(null) ?: return null
        val factory = when (body) {
            is MethodReferenceExpr -> body.takeIf { reference ->
                (reference.scope as? TypeExpr)?.type?.let { it as? ClassOrInterfaceType }?.let(ClientContracts::qualified) == ClientContracts.RENDER_TYPE
            }?.identifier
            is LambdaExpr -> (body.expressionBody.orElse(null) as? MethodCallExpr)?.takeIf { inner ->
                body.parameters.isEmpty() && inner.arguments.isEmpty() &&
                    runCatching { inner.resolve().let { it.isStatic && it.declaringType().qualifiedName == ClientContracts.RENDER_TYPE } }.getOrDefault(false)
            }?.nameAsString
            else -> null
        } ?: return null
        return ClientContracts.FACTORIES[factory]
    }

    private fun resolveProjectCallee(call: MethodCallExpr, units: Collection<CompilationUnit>, types: TypeSolver): MethodDeclaration? {
        (runCatching { Neo2612Resolution.method(call, types) }.getOrNull() as? JavaParserMethodDeclaration)
            ?.wrappedNode?.let { return it }
        val unit = call.findCompilationUnit().orElse(null) ?: return null
        val scope = call.scope.orElse(null)
        val candidates: List<ClassOrInterfaceDeclaration> = when {
            scope == null -> {
                val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val staticImports = unit.imports.filter { it.isStatic }.mapNotNull { imp ->
                    if (!imp.isAsterisk && imp.nameAsString.substringAfterLast('.') != call.nameAsString) return@mapNotNull null
                    val ownerFqn = if (imp.isAsterisk) imp.nameAsString else imp.nameAsString.substringBeforeLast('.')
                    units.asSequence().flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java).asSequence() }
                        .firstOrNull { it.fullyQualifiedName.orElse(null) == ownerFqn }
                }
                listOfNotNull(enclosing) + staticImports
            }
            scope is NameExpr -> {
                val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
                val imported = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == scope.nameAsString }
                    ?.nameAsString
                val fqn = imported ?: if (pkg.isNotEmpty()) "$pkg.${scope.nameAsString}" else scope.nameAsString
                units.asSequence().flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java).asSequence() }
                    .filter { it.fullyQualifiedName.orElse(null) == fqn || (imported == null && it.nameAsString == scope.nameAsString && it.findCompilationUnit().flatMap { u -> u.packageDeclaration }.map { p -> p.nameAsString }.orElse("") == pkg) }
                    .toList()
            }
            else -> emptyList()
        }
        return candidates.asSequence()
            .flatMap { it.methods.asSequence() }
            .singleOrNull { it.nameAsString == call.nameAsString && it.parameters.size == call.arguments.size }
    }

    private fun forwardsLayerParameter(method: MethodDeclaration, paramIndex: Int,
                                       byName: Map<String, List<ClientContractEntry>>,
                                       units: Collection<CompilationUnit>, types: TypeSolver,
                                       seen: java.util.IdentityHashMap<MethodDeclaration, MutableSet<Int>>): Boolean {
        val param = method.parameters.getOrNull(paramIndex) ?: return false
        if (param.type.asString().replace(" ", "") != LAYER_SUPPLIER) return false
        val body = method.body.orElse(null) ?: return false
        val seenParams = seen.getOrPut(method) { hashSetOf() }
        if (!seenParams.add(paramIndex)) return false
        val uses = body.findAll(NameExpr::class.java).filter { use ->
            use.nameAsString == param.nameAsString &&
                use.findAncestor(VariableDeclarator::class.java).map { it.nameAsString != param.nameAsString }.orElse(true)
        }
        if (uses.isEmpty()) return false
        return uses.all { use ->
            val call = use.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
            val argIndex = call.arguments.indexOfFirst { it === use }
            if (argIndex < 0) return@all false
            val entry = byName[call.nameAsString]?.let { entryOf(call, it, types) }
            if (entry != null) return@all entry.kind == "blockLayer" && entry.parameter == argIndex
            val callee = resolveProjectCallee(call, units, types) ?: return@all false
            forwardsLayerParameter(callee, argIndex, byName, units, types, seen)
        }
    }

    private fun forwardsLayerLocal(variable: VariableDeclarator, byName: Map<String, List<ClientContractEntry>>,
                                   units: Collection<CompilationUnit>, types: TypeSolver): Boolean {
        if (variable.type.asString().replace(" ", "") != LAYER_SUPPLIER) return false
        val init = variable.initializer.orElse(null) ?: return false
        if (constantLayer(init) == null) return false
        val method = variable.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val body = method.body.orElse(null) ?: return false
        val uses = body.findAll(NameExpr::class.java).filter { it.nameAsString == variable.nameAsString }
        if (uses.isEmpty()) return false
        return uses.all { use ->
            val call = use.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
            val argIndex = call.arguments.indexOfFirst { it === use }
            if (argIndex < 0) return@all false
            val entry = byName[call.nameAsString]?.let { entryOf(call, it, types) }
            if (entry != null) return@all entry.kind == "blockLayer" && entry.parameter == argIndex
            val callee = resolveProjectCallee(call, units, types) ?: return@all false
            forwardsLayerParameter(callee, argIndex, byName, units, types, java.util.IdentityHashMap())
        }
    }

    private fun forwardingLayerMethods(unit: CompilationUnit, table: String, layers: Neo2612BlockLayers,
                                       byName: Map<String, List<ClientContractEntry>>,
                                       units: Collection<CompilationUnit>,
                                       types: TypeSolver): Pair<Set<Node>, List<() -> Unit>> {
        val actions = mutableListOf<() -> Unit>()
        // Identity-backed: JavaParser Node.equals ignores parentNode, which would collapse same-typed `renderType` parameters across methods.
        val retyped = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())
        fun migrate(argument: Expression) {
            val layer = requireNotNull(constantLayer(argument)) { "Unsupported source layer supplier: $argument" }
            layers.link(table, layer, null)
            actions += {
                check(argument.replace(StaticJavaParser.parseExpression("() -> () -> $table.Layer.$layer"))) {
                    "Layer supplier was detached before transport: $argument"
                }
            }
        }
        fun retype(declaration: Node) {
            val type = ClientContracts.declaredType(declaration)
            actions += { ClientContracts.retype(declaration, "RenderType", "$table.Layer", type) }
            retyped += declaration
        }
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            for (index in method.parameters.indices) {
                if (forwardsLayerParameter(method, index, byName, units, types, java.util.IdentityHashMap())) retype(method.getParameter(index))
            }
        }
        for (variable in unit.findAll(VariableDeclarator::class.java)) {
            if (forwardsLayerLocal(variable, byName, units, types)) {
                retype(variable)
                migrate(variable.initializer.orElseThrow())
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.arguments.none { it is LambdaExpr && constantLayer(it) != null }) continue
            if (byName[call.nameAsString]?.let { entryOf(call, it, types) } != null) continue
            val callee = resolveProjectCallee(call, units, types) ?: continue
            for (index in call.arguments.indices) {
                val argument = call.getArgument(index)
                if (argument !is LambdaExpr) continue
                if (forwardsLayerParameter(callee, index, byName, units, types, java.util.IdentityHashMap())) migrate(argument)
            }
        }
        return retyped to actions
    }

    private fun transformerBlocks(root: MethodCallExpr, units: Collection<CompilationUnit>, types: TypeSolver): List<String> {
        val method = root.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return emptyList()
        val ownerFqn = method.findAncestor(ClassOrInterfaceDeclaration::class.java)
            .flatMap { it.fullyQualifiedName }.orElse(null) ?: return emptyList()
        val paths = mutableListOf<String>()
        for (candidate in units) {
            for (transform in candidate.findAll(MethodCallExpr::class.java)) {
                if (transform.nameAsString != "transform" || transform.arguments.size != 1) continue
                val arg = transform.getArgument(0) as? MethodCallExpr ?: continue
                if (arg.nameAsString != method.nameAsString || arg.arguments.size != method.parameters.size) continue
                val resolvedOwner = runCatching { Neo2612Resolution.method(arg, types).declaringType().qualifiedName }.getOrNull()
                    ?: resolveProjectCallee(arg, units, types)
                        ?.findAncestor(ClassOrInterfaceDeclaration::class.java)
                        ?.flatMap { it.fullyQualifiedName }
                        ?.orElse(null)
                if (resolvedOwner != ownerFqn) continue
                blockName(transform)?.let { paths += it }
            }
        }
        return paths.distinct()
    }

    /**
     * The entry point a call named like one binds to, or null. A lambda argument can leave the call itself unresolved
     * (nested lambda inference); the receiver's type then binds the method by name and arity, and a call whose receiver
     * cannot be typed either fails closed.
     */
    private fun entryOf(call: MethodCallExpr, named: List<ClientContractEntry>, types: TypeSolver): ClientContractEntry? {
        runCatching { Neo2612Resolution.method(call, types) }.getOrNull()?.let { resolved ->
            val signature = ClientContracts.signature(resolved)
            return named.firstOrNull { it.owner == resolved.declaringType().qualifiedName && it.parameters == signature }
        }
        val receiver = call.scope.orElse(null)?.let { scope ->
            runCatching { Neo2612Resolution.type(scope, types) }.getOrNull() ?: Neo2612Resolution.erased(scope, types)
        }
            ?: throw IllegalArgumentException("Cannot resolve a call named like a linked library client entry point: $call")
        if (!receiver.isReferenceType) return null
        val candidates = receiver.asReferenceType().typeDeclaration.orElseThrow().allMethods
            .filter { it.name == call.nameAsString && it.noParams == call.arguments.size }
        val matches = named.filter { entry -> candidates.any { it.declaringType().qualifiedName == entry.owner && ClientContracts.signature(it.declaration) == entry.parameters } }
        if (matches.isEmpty()) return null
        require(candidates.size == 1 && matches.size == 1) { "Cannot bind an overloaded linked library client entry point: $call" }
        return matches.single()
    }

    fun plan(project: Path, unit: CompilationUnit, visuals: Neo2612ItemVisuals?, layers: Neo2612BlockLayers,
             colors: Neo2612BlockColors, types: TypeSolver, manifests: List<ClientContractManifest>,
             kinds: Set<String> = setOf("itemColor", "blockColor", "blockLayer", "fluidLayer"),
             units: Collection<CompilationUnit> = emptyList(),
             sourceSetOwner: (() -> Neo2612GeneratedMixins.Owner)? = null): List<() -> Unit> {
        if (manifests.isEmpty()) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        val byName = manifests.flatMap { it.entries }.filter { it.kind in kinds }.groupBy { it.method }
        val (retypedForwarders, forwardActions) = if ("blockLayer" in kinds && manifests.any { it.blockLayers != null }) {
            forwardingLayerMethods(unit, table(manifests, "block layer") { it.blockLayers }, layers, byName, units, types)
        } else emptySet<Node>() to emptyList()
        actions += forwardActions
        val layerCalls = mutableListOf<Pair<MethodCallExpr, String>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val named = byName[call.nameAsString] ?: continue
            val entry = entryOf(call, named, types) ?: continue
            when (entry.kind) {
                "itemColor" -> {
                    val visual = requireNotNull(visuals) { "Linked item colours need the item visual contract" }
                    visual.linkColors(project, table(manifests, "item colour") { it.itemColors })
                }
                "blockColor" -> colors.link(table(manifests, "block tint") { it.blockTints }, sourceSetOwner?.invoke())
                "fluidLayer" -> {
                    val argument = call.getArgument(entry.parameter)
                    val layer = constantLayer(argument)
                        ?: throw IllegalArgumentException("Library fluid render layer is not a constant 1.21.1 chunk type with a 26.1.2 pipeline counterpart: $call")
                    val table = table(manifests, "block layer") { it.blockLayers }
                    try { layers.linkFluid(table, layer, sourceSetOwner?.invoke()) }
                    catch (failure: IllegalArgumentException) { throw IllegalArgumentException("${failure.message}: $call") }
                    actions += { check(argument.replace(StaticJavaParser.parseExpression("() -> () -> $table.Layer.$layer"))) { "Layer argument was detached before transport: $call" } }
                }
                "blockLayer" -> {
                    val argument = call.getArgument(entry.parameter)
                    if (argument is NameExpr) {
                        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        if (method != null && retypedForwarders.any {
                                it.findAncestor(MethodDeclaration::class.java).orElse(null) === method &&
                                    ((it as? Parameter)?.nameAsString == argument.nameAsString ||
                                        (it as? VariableDeclarator)?.nameAsString == argument.nameAsString)
                            }) continue
                    }
                    val layer = constantLayer(argument)
                        ?: throw IllegalArgumentException("Library block render layer is not a constant 1.21.1 chunk type with a 26.1.2 pipeline counterpart: $call")
                    val table = table(manifests, "block layer") { it.blockLayers }
                    layers.link(table, layer, blockName(call))
                    layerCalls += call to layer
                    actions += { check(argument.replace(StaticJavaParser.parseExpression("() -> () -> $table.Layer.$layer"))) { "Layer argument was detached before transport: $call" } }
                }
            }
        }
        // A model bridge can ask the legacy model for each layer, then assign the returned quads individually.
        for ((root, chain) in layerCalls.groupBy { chainRoot(it.first) }) {
            val distinct = chain.map { it.second }.toSet()
            if (distinct.size == 1) continue
            val modId = Neo2612ModMetadata.modIdOrNull(project)
            val allFour = distinct == ClientContracts.FACTORIES.values.toSet() && chain.size == distinct.size && modId != null
            val discoveredBlocks = if (allFour) {
                blockName(chain.first().first)?.let(::listOf) ?: transformerBlocks(root, units, types)
            } else emptyList()
            require(allFour && discoveredBlocks.isNotEmpty()) {
                "A 1.21.1 block with several chunk render layers (${distinct.joinToString()}) has no single 26.1.2 layer; it needs a per-quad layer contract: ${root.toString().take(240)}"
            }
            discoveredBlocks.forEach { blockPath -> layers.requirePerQuadModel("$modId:$blockPath") }
        }
        if (forwardActions.isNotEmpty() || layerCalls.isNotEmpty()) {
            actions += { ClientContracts.dropUnused(unit, setOf("RenderType")) }
        }
        // 1.21.1 ItemColor implementations and references become the linked library's interface, when a linked library
        // declares an item colour table; without one they are the mod's own (Neo2612ProjectItemColors).
        val itemColorTypes = if ("itemColor" in kinds) unit.findAll(ClassOrInterfaceType::class.java).filter {
            it.nameAsString == "ItemColor" && ClientContracts.qualified(it) == ClientContracts.ITEM_COLOR
        } else emptyList()
        if (itemColorTypes.isNotEmpty() && manifests.any { it.itemColors != null }) {
            val table = table(manifests, "item colour") { it.itemColors }
            val declarations = linkedSetOf<Node>()
            for (type in itemColorTypes) {
                val declaration = ClientContracts.declarationOf(type)
                if (declaration != null) declarations += declaration
                else actions += { type.replace(StaticJavaParser.parseClassOrInterfaceType("$table.ItemColor")) }
            }
            for (declaration in declarations) {
                val original = ClientContracts.declaredType(declaration)
                actions += { ClientContracts.retype(declaration, "ItemColor", "$table.ItemColor", original) }
            }
            actions += { ClientContracts.dropUnused(unit, setOf("ItemColor")) }
        }
        return actions
    }
}

/**
 * Client colour and chunk layer registrations of a ported library (a project without a mod of its own). 1.21.1
 * libraries such as Registrate registered item/block colours (RegisterColorHandlersEvent.Item/Block) and chunk
 * layers (ItemBlockRenderTypes) for their consumers, on the consumer's mod bus. 26.1.2 removed the item colour
 * registry, the chunk RenderType values and ItemBlockRenderTypes, and sizes block tint lists per model. The
 * library keeps each registration at the same point on the same bus, recorded in generated tables
 * (`com.modporter.generated.<owner>.v2612.client.LegacyItemColors/LegacyBlockTints/LegacyBlockLayers`); the
 * consuming mod's port reads `META-INF/modporter/client-contracts.json` from the ported library jar and links
 * the tables ([Neo2612LinkedClientContracts]). ItemColor and BlockColor become library functional interfaces
 * with the 1.21.1 method `getColor`; a chunk RenderType value becomes the library's `Layer`.
 */
class Neo2612LibraryClientContracts {
    companion object {
        fun isLibrary(project: Path) = ClientContracts.isLibrary(project)
    }

    private var owner: String? = null
    private val tables = linkedSetOf<String>()
    private val entries = linkedSetOf<ClientContractEntry>()
    private var fluids: Pair<String, String>? = null

    /** The library's fluid client hooks (Neo2612ClientFluids#libraryFluids) for its manifest. */
    fun fluids(types: String, extensions: String) {
        fluids = types to extensions
        tables += "fluids"
    }

    private fun pkg(project: Path): String {
        val id = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Library client contracts need a rootProject.name" }
        require(owner == null || owner == id)
        owner = id
        return "com.modporter.generated.$id.v2612.client"
    }

    /**
     * The chunk RenderType declaration types of a library file registering ItemBlockRenderTypes layers. [plan] re-declares
     * them as the library Layer; the API type pass leaves them to it (one declarator transition for the lexical printer).
     */
    fun claims(project: Path, unit: CompilationUnit): List<ClassOrInterfaceType> {
        if (!ClientContracts.isLibrary(project)) return emptyList()
        if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == ClientContracts.RENDER_TYPES } ||
            unit.findAll(MethodCallExpr::class.java).none { it.nameAsString == "setRenderLayer" }) return emptyList()
        return unit.findAll(ClassOrInterfaceType::class.java).filter {
            it.nameAsString == "RenderType" && ClientContracts.qualified(it) == ClientContracts.RENDER_TYPE && ClientContracts.declarationOf(it) != null
        }
    }

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        if (!ClientContracts.isLibrary(project)) return emptyList()
        return listeners(project, unit) + colorTypes(project, unit) + layers(project, unit)
    }

    /** A public or protected member of a public type whose parameter [index] the consumer must transport. */
    private fun entry(parameter: Parameter, kind: String) {
        val method = parameter.parentNode.orElse(null) as? CallableDeclaration<*> ?: return
        val type = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return
        if (!type.isPublic || !(method.isPublic || method.isProtected)) return
        val resolved = (if (method is MethodDeclaration) method.resolve() else (method as ConstructorDeclaration).resolve())
        entries += ClientContractEntry(resolved.declaringType().qualifiedName, if (method is MethodDeclaration) method.nameAsString else "<init>",
            ClientContracts.signature(resolved), method.parameters.indexOfFirst { it === parameter }, kind)
    }

    /** `addModListener(owner, RegisterColorHandlersEvent.Item.class, e -> e.register(color, items))`: same bus, 26.1.2 phase event. */
    private fun listeners(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val claimed = mutableListOf<ClassOrInterfaceType>()
        for (literal in unit.findAll(ClassExpr::class.java)) {
            val type = literal.type as? ClassOrInterfaceType ?: continue
            val event = ClientContracts.qualified(type)?.takeIf { it == ClientContracts.ITEM_EVENT || it == ClientContracts.BLOCK_EVENT } ?: continue
            val call = literal.parentNode.orElse(null) as? MethodCallExpr
            val listener = call?.arguments?.lastOrNull() as? LambdaExpr
            require(call != null && listener != null && listener.parameters.size == 1 &&
                (listener.parameters[0].type is UnknownType || (listener.parameters[0].type as? ClassOrInterfaceType)?.let(ClientContracts::qualified) == event)) {
                "Library colour event class needs a listener lambda registered with it: ${call ?: literal}"
            }
            val name = listener.parameters[0].nameAsString
            val uses = listener.body.findAll(NameExpr::class.java).filter { it.nameAsString == name }
            val registrations = uses.map { use ->
                (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === use && it.nameAsString == "register" && it.arguments.size >= 2 }
                    ?: throw IllegalArgumentException("Library colour listener has behaviour other than registration: $listener")
            }
            require(registrations.isNotEmpty()) { "Library colour listener registers nothing: $listener" }
            val pkg = pkg(project)
            val item = event == ClientContracts.ITEM_EVENT
            tables += if (item) "itemColors" else "blockTints"
            claimed += type
            (listener.parameters[0].type as? ClassOrInterfaceType)?.let { claimed += it }
            val phase = if (item) "ItemTintSources" else "BlockTintSources"
            // 1.21.1 fired both colour events in the Minecraft constructor on every mod bus; 26.1.2 fires
            // ItemTintSources (ClientBootstrap) and BlockTintSources (BlockColors.createDefault) there.
            actions += { literal.replace(StaticJavaParser.parseExpression("net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.$phase.class")) }
            if (listener.parameters[0].type !is UnknownType) actions += {
                listener.parameters[0].setType(StaticJavaParser.parseClassOrInterfaceType("net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.$phase"))
            }
            for (registration in registrations) actions += {
                registration.setScope(StaticJavaParser.parseExpression(if (item) "$pkg.LegacyItemColors" else "$pkg.LegacyBlockTints"))
                if (!item) registration.arguments.addFirst(NameExpr(name))
            }
        }
        val stray = unit.findAll(ClassOrInterfaceType::class.java).firstOrNull { type ->
            claimed.none { it === type } && ClientContracts.qualified(type) in setOf(ClientContracts.ITEM_EVENT, ClientContracts.BLOCK_EVENT)
        }
        require(stray == null) {
            "Colour event outside a listener lambda registered with its event class needs an explicit lifecycle rule; this project declares none (a library), so it has no owning namespace or mod bus of its own: ${stray?.parentNode?.orElse(stray)}"
        }
        if (actions.isNotEmpty()) actions += { ClientContracts.dropUnused(unit, setOf("RegisterColorHandlersEvent")) }
        return actions
    }

    /** ItemColor and BlockColor references become the library's interfaces with the same functional method. */
    private fun colorTypes(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val declarations = linkedMapOf<Node, String>()
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            val name = ClientContracts.qualified(type)?.takeIf { it == ClientContracts.ITEM_COLOR || it == ClientContracts.BLOCK_COLOR } ?: continue
            val item = name == ClientContracts.ITEM_COLOR
            require(item || type.parentNode.orElse(null) !is ClassOrInterfaceDeclaration) {
                "A library BlockColor implementation needs the 26.1.2 getter type of its getColor: ${type.parentNode.orElse(type)}"
            }
            val pkg = pkg(project)
            tables += if (item) "itemColors" else "blockTints"
            val replacement = if (item) "$pkg.LegacyItemColors.ItemColor" else "$pkg.LegacyBlockTints.BlockColor"
            val declaration = ClientContracts.declarationOf(type)
            if (declaration != null) {
                val previous = declarations.put(declaration, type.nameAsString)
                require(previous == null || previous == type.nameAsString) { "A declaration names both colour types: $declaration" }
                (declaration as? Parameter)?.let { entry(it, if (item) "itemColor" else "blockColor") }
                require(declaration !is VariableDeclarator || declaration.parentNode.orElse(null) !is FieldDeclaration ||
                    (declaration.parentNode.get() as FieldDeclaration).let { it.isPrivate || !(it.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return@let true).isPublic }) {
                    "A visible library field of a 1.21.1 colour type changes its consumers' API without an entry point: $declaration"
                }
                // Every type of that simple name in the declaration must be the colour type.
                val owned = when (declaration) { is VariableDeclarator -> declaration.type; else -> (declaration as Parameter).type }
                require(owned.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == type.nameAsString }.all { ClientContracts.qualified(it) == name }) {
                    "A declaration names ${type.nameAsString} with two meanings: $declaration"
                }
            } else actions += { type.replace(StaticJavaParser.parseClassOrInterfaceType(replacement)) }
        }
        for ((declaration, simple) in declarations) {
            val pkg = pkg(project)
            val replacement = if (simple == "ItemColor") "$pkg.LegacyItemColors.ItemColor" else "$pkg.LegacyBlockTints.BlockColor"
            val original = ClientContracts.declaredType(declaration)
            actions += { ClientContracts.retype(declaration, simple, replacement, original) }
        }
        if (actions.isNotEmpty()) actions += { ClientContracts.dropUnused(unit, setOf("ItemColor", "BlockColor")) }
        return actions
    }

    /**
     * Chunk RenderType values that only flow into ItemBlockRenderTypes become the library's Layer. Proven per file:
     * every 1.21.1 RenderType type is a variable or parameter type, the only static use is the chunk layer check
     * `chunkBufferLayers().contains(v)` (a null check over Layer: every Layer is a chunk layer), and every value of
     * a type naming RenderType reaches only JDK generic code (type-parametric), equality with null, another such
     * declaration, string concatenation of a wrapper whose own toString is unaffected, or setRenderLayer.
     */
    private fun layers(project: Path, unit: CompilationUnit): List<() -> Unit> {
        // A method reference argument can leave the overloads unresolved; the receiver is then bound through its import,
        // and only the Block overload of 1.21.1 ItemBlockRenderTypes takes a predicate.
        val imported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == ClientContracts.RENDER_TYPES }
        val registrations = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "setRenderLayer" }.mapNotNull { call ->
            val resolved = runCatching { call.resolve() }.getOrNull()
            if (resolved != null) {
                if (resolved.declaringType().qualifiedName != ClientContracts.RENDER_TYPES) return@mapNotNull null
                require(call.arguments.size == 2) { "Unsupported library render layer registration: $call" }
                call to when (val target = resolved.getParam(0).type.describe()) {
                    ClientContracts.BLOCK -> "blockLayer"
                    ClientContracts.FLUID -> "fluidLayer"
                    else -> throw IllegalArgumentException("Library render layer registration for $target has no layer table: $call")
                }
            } else {
                val scope = call.scope.orElse(null) as? NameExpr
                if (!imported || scope?.nameAsString != "ItemBlockRenderTypes") return@mapNotNull null
                require(call.arguments.size == 2 && (call.getArgument(1) is MethodReferenceExpr || call.getArgument(1) is LambdaExpr)) {
                    "Cannot resolve a library render layer registration: $call"
                }
                call to "blockLayer"
            }
        }
        val calls = registrations.map { it.first }
        if (calls.isEmpty()) return emptyList()
        val pkg = pkg(project)
        val table = "$pkg.LegacyBlockLayers"
        val kinds = registrations.map { it.second }.toSet()
        val kind = kinds.singleOrNull() ?: throw IllegalArgumentException("A library file registering both block and fluid layers has no single entry kind: ${calls.first()}")
        val checks = mutableListOf<MethodCallExpr>()
        for (name in unit.findAll(NameExpr::class.java).filter { it.nameAsString == "RenderType" }) {
            val factory = name.parentNode.orElse(null) as? MethodCallExpr
            val contains = factory?.parentNode?.orElse(null) as? MethodCallExpr
            require(factory != null && factory.scope.orElse(null) === name && factory.nameAsString == "chunkBufferLayers" && factory.arguments.isEmpty() &&
                runCatching { factory.resolve().declaringType().qualifiedName }.getOrNull() == ClientContracts.RENDER_TYPE &&
                contains != null && contains.scope.orElse(null) === factory && contains.nameAsString == "contains" && contains.arguments.size == 1) {
                "A library's static 1.21.1 RenderType use other than chunkBufferLayers().contains(layer) has no layer contract: ${name.parentNode.orElse(name)}"
            }
            checks += contains
        }
        val declarations = linkedSetOf<Node>()
        for (type in unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "RenderType" && ClientContracts.qualified(it) == ClientContracts.RENDER_TYPE }) {
            val declaration = ClientContracts.declarationOf(type)
                ?: throw IllegalArgumentException("A library's 1.21.1 chunk RenderType is used outside a variable or parameter type: ${type.parentNode.orElse(type)}")
            val owned = when (declaration) { is VariableDeclarator -> declaration.type; else -> (declaration as Parameter).type }
            require(owned.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "RenderType" }.all { ClientContracts.qualified(it) == ClientContracts.RENDER_TYPE }) {
                "A declaration names RenderType with two meanings: $declaration"
            }
            if (declaration is VariableDeclarator) (declaration.parentNode.orElse(null) as? FieldDeclaration)?.let { field ->
                require(field.isPrivate) { "A visible library field of a 1.21.1 chunk RenderType type changes its consumers' API without an entry point: $field" }
            }
            if (declaration is Parameter) entry(declaration, kind)
            declarations += declaration
        }
        val names = declarations.map { if (it is VariableDeclarator) it.nameAsString else (it as Parameter).nameAsString }.toSet()
        val mention = Regex("""(^|[<,\s])${Regex.escape(ClientContracts.RENDER_TYPE)}([>,\s]|$)""")
        fun jdk(call: MethodCallExpr) = runCatching { call.resolve().declaringType().qualifiedName.startsWith("java.") }.getOrDefault(false)
        fun registration(node: Node?) = calls.any { it === node }
        for (expression in unit.findAll(Expression::class.java).filter { it is NameExpr || it is FieldAccessExpr || it is MethodCallExpr }) {
            if (expression is NameExpr && expression.nameAsString == "RenderType") continue
            if (registration(expression) || checks.any { it === expression || it.scope.orElse(null) === expression }) continue
            val type = runCatching { expression.calculateResolvedType().describe() }.getOrElse {
                val simple = (expression as? NameExpr)?.nameAsString ?: (expression as? FieldAccessExpr)?.nameAsString
                require(simple !in names) { "Cannot type a library chunk layer value: $expression" }
                null
            } ?: continue
            if (!mention.containsMatchIn(type)) continue
            val parent = expression.parentNode.orElse(null)
            val allowed = when {
                parent is MethodCallExpr && parent.scope.orElse(null) === expression -> jdk(parent)
                parent is MethodCallExpr && parent.arguments.any { it === expression } -> registration(parent) || checks.any { it === parent } || jdk(parent)
                parent is MethodReferenceExpr && parent.scope === expression -> registration(parent.parentNode.orElse(null))
                parent is VariableDeclarator -> parent.initializer.orElse(null) === expression && declarations.any { it === parent }
                parent is AssignExpr -> parent.operator == AssignExpr.Operator.ASSIGN && (if (parent.target === expression) parent.value else parent.target).let { other ->
                    runCatching { mention.containsMatchIn(other.calculateResolvedType().describe()) }.getOrDefault(false) }
                parent is BinaryExpr && (parent.operator == BinaryExpr.Operator.EQUALS || parent.operator == BinaryExpr.Operator.NOT_EQUALS) ->
                    (if (parent.left === expression) parent.right else parent.left) is NullLiteralExpr
                // String concatenation calls toString: a RenderType or a JDK container of RenderType would print differently.
                parent is BinaryExpr && parent.operator == BinaryExpr.Operator.PLUS ->
                    type != ClientContracts.RENDER_TYPE && !Regex("""^java\.[\w.]+<${Regex.escape(ClientContracts.RENDER_TYPE)}>$""").matches(type)
                // The value an expression lambda returns goes to the JDK method it was passed to.
                parent is ExpressionStmt && parent.parentNode.orElse(null) is LambdaExpr ->
                    ((parent.parentNode.get() as LambdaExpr).parentNode.orElse(null) as? MethodCallExpr)?.let(::jdk) == true
                parent is ExpressionStmt -> true
                else -> false
            }
            require(allowed) { "A library chunk RenderType value is used where the 26.1.2 layer type would change behaviour: ${parent ?: expression}" }
        }
        tables += "blockLayers"
        val actions = mutableListOf<() -> Unit>()
        for (declaration in declarations) {
            val original = ClientContracts.declaredType(declaration)
            actions += { ClientContracts.retype(declaration, "RenderType", "$table.Layer", original) }
        }
        for (check in checks) actions += {
            check.replace(BinaryExpr(check.getArgument(0).clone(), NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS))
        }
        for (call in calls) actions += { call.setScope(StaticJavaParser.parseExpression(table)) }
        actions += { ClientContracts.dropUnused(unit, setOf("RenderType", "ItemBlockRenderTypes")) }
        return actions
    }

    /** The complete contract accumulated from this project's source, before its generated manifest is written. */
    private fun manifest(project: Path): ClientContractManifest? {
        if (tables.isEmpty() || !ClientContracts.isLibrary(project)) return null
        val pkg = pkg(project)
        return ClientContractManifest(1, "neoforge@1.21.1", "neoforge@26.1.2", requireNotNull(owner),
            itemColors = "$pkg.LegacyItemColors".takeIf { "itemColors" in tables },
            blockTints = "$pkg.LegacyBlockTints".takeIf { "blockTints" in tables },
            blockLayers = "$pkg.LegacyBlockLayers".takeIf { "blockLayers" in tables },
            fluidTypes = fluids?.first, fluidExtensions = fluids?.second,
            entries = entries.sortedWith(compareBy({ it.owner }, { it.method }, { it.parameters.joinToString() }, { it.parameter })))
    }

    /** The single non-main mod that owns a same-project consumer unit, with a unique namespace owner. */
    private fun consumerOwner(project: Path, unit: CompilationUnit): Neo2612GeneratedMixins.Owner {
        val root = project.toAbsolutePath().normalize()
        val file = unit.storage.map { it.path }.orElse(null)?.toAbsolutePath()?.normalize()
            ?: throw IllegalArgumentException("A same-project library client consumer has no source file owner")
        require(file.startsWith(root)) { "A same-project library client consumer is outside its project: $file" }
        val relative = root.relativize(file)
        require(relative.nameCount >= 3 && relative.getName(0).toString() == "src") {
            "A same-project library client consumer is outside a source set: $relative"
        }
        val sourceSet = relative.getName(1).toString()
        require(sourceSet != "main") { "A library's main source set has no mod to own its client registration: $relative" }
        val owner = requireNotNull(Neo2612ModMetadata.sourceSetOwner(project, sourceSet)) {
            "Source set $sourceSet consuming a library client contract has no single literal mod id"
        }
        require(Neo2612ModMetadata.namespaceOwner(project, owner.modId) == owner) {
            "Namespace ${owner.modId} consuming a library client contract does not have one unambiguous source-set owner"
        }
        return owner
    }

    /**
     * Same-project consumers of this library's completed in-memory client contracts. This is planned only after
     * every [plan] call, so it cannot depend on a partially written generated manifest.
     */
    fun planOwn(project: Path, unit: CompilationUnit, visuals: Neo2612ItemVisuals?, layers: Neo2612BlockLayers,
                colors: Neo2612BlockColors, types: TypeSolver): List<() -> Unit> {
        val manifest = manifest(project) ?: return emptyList()
        val main = project.resolve("src/main").toAbsolutePath().normalize()
        if (unit.storage.map { it.path.toAbsolutePath().normalize().startsWith(main) }.orElse(false)) return emptyList()
        return ClientContractTransport.plan(project, unit, visuals, layers, colors, types, listOf(manifest), setOf("fluidLayer", "blockColor")) {
            consumerOwner(project, unit)
        }
    }

    fun generated(project: Path): Map<Path, String> {
        val manifest = manifest(project) ?: return emptyMap()
        val pkg = "com.modporter.generated.${manifest.library}.v2612.client"
        val files = linkedMapOf<Path, String>()
        fun add(table: String, template: String, simple: String) {
            if (table !in tables) return
            files[project.resolve("src/main/java/${pkg.replace('.', '/')}/$simple.java")] = requireNotNull(javaClass.getResourceAsStream(
                "/rules/neoforge1211to2612/$template.java.template")).bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        }
        add("itemColors", "LibraryItemColors", "LegacyItemColors")
        add("blockTints", "LibraryBlockTints", "LegacyBlockTints")
        add("blockLayers", "LibraryBlockLayers", "LegacyBlockLayers")
        files[project.resolve("src/main/resources/${ClientContracts.MANIFEST}")] = ClientContracts.json.encodeToString(ClientContractManifest.serializer(), manifest) + "\n"
        return files
    }
}

/**
 * The consumer side of [Neo2612LibraryClientContracts]: the client-contract manifests of the ported libraries
 * (pinned port candidates) whose 1.21.1 modules are on this project's resolved source classpath, as the
 * library's getOwner() registrations bind to the consuming mod in 1.21.1.
 */
class Neo2612LinkedClientContracts(private val candidates: PortCandidateCatalog, private val target: PlatformCoordinate,
                                   private val modules: () -> List<ResolvedSourceModule>) {
    private var cache: Pair<Set<String>, List<ClientContractManifest>>? = null
    private var librariesCache: Pair<Set<String>, List<Pair<List<String>, java.nio.file.Path>>>? = null
    private var relocatedCache: Pair<Set<Pair<String, Path>>, List<LinkedRelocatedType>>? = null

    fun manifests(): List<ClientContractManifest> {
        val keys = modules().map { it.key }.toSet()
        if (keys.isEmpty()) return emptyList()
        cache?.takeIf { it.first == keys }?.let { return it.second }
        val result = candidates.verifyFor(target).filter { it.entry.sourceModules().any(keys::contains) }.mapNotNull { pin ->
            ZipFile(pin.artifact.toFile()).use { jar ->
                val entry = jar.getEntry(ClientContracts.MANIFEST) ?: return@mapNotNull null
                val manifest = jar.getInputStream(entry).use { Json.decodeFromString(ClientContractManifest.serializer(), it.readBytes().decodeToString()) }
                require(manifest.schemaVersion == 1 && manifest.from == "neoforge@1.21.1" && manifest.to == target.toString()) {
                    "Client contract manifest of ${pin.entry.sourceModule} is for another route: ${manifest.from} -> ${manifest.to}"
                }
                val pkg = "com.modporter.generated.${manifest.library}.v2612.client"
                require((manifest.fluidTypes == null) == (manifest.fluidExtensions == null)) { "Client contract manifest of ${pin.entry.sourceModule} names fluid types without their extensions" }
                for (table in listOfNotNull(manifest.itemColors, manifest.blockTints, manifest.blockLayers, manifest.fluidTypes, manifest.fluidExtensions,
                        manifest.dimensionEffects?.table)) {
                    require(table.startsWith("$pkg.") && jar.getEntry(table.replace('.', '/') + ".class") != null) {
                        "Client contract table $table is not a generated class of ${pin.artifact}"
                    }
                }
                require(manifest.entries.all { it.kind in setOf("itemColor", "blockColor", "blockLayer", "fluidLayer") && it.parameter in it.parameters.indices }) {
                    "Client contract manifest of ${pin.entry.sourceModule} has an unknown entry"
                }
                manifest
            }
        }
        cache = keys to result
        return result
    }

    /**
     * Whether a linked library declares an item colour table. Only then does this rule retype the mod's own 1.21.1 ItemColor
     * references to that table's interface; a mod linking libraries without one keeps them for [Neo2612ProjectItemColors],
     * which generates the mod's own interface with the same single method.
     */
    fun linksItemColors(): Boolean = manifests().any { it.itemColors != null }

    /** The package prefixes and 26.1.2 jars of the linked ported libraries (pinned port candidates on the source classpath). */
    fun libraries(): List<Pair<List<String>, java.nio.file.Path>> {
        val keys = modules().map { it.key }.toSet()
        if (keys.isEmpty()) return emptyList()
        librariesCache?.takeIf { it.first == keys }?.let { return it.second }
        val result = candidates.verifyFor(target).filter { it.entry.sourceModules().any(keys::contains) }.map { it.entry.packagePrefixes to it.artifact }
        librariesCache = keys to result
        return result
    }

    /** Datagen contract entries of the same linked libraries (`META-INF/modporter/datagen-contracts.json`). */
    fun datagenContracts(): List<DatagenContractEntry> = DatagenContracts.linked(candidates, target, modules()).flatMap { it.entries }

    /**
     * Class relocations between pinned 1.21.1 dependency modules on the source classpath and their ported 26.1.2
     * artifacts, proven uniquely by simple class name, interface/class kind, and non-constructor member overlap.
     */
    fun relocatedTypes(): List<LinkedRelocatedType> {
        val current = modules().map { it.key to it.file }.toSet()
        if (current.isEmpty()) return emptyList()
        relocatedCache?.takeIf { it.first == current }?.let { return it.second }

        fun topLevelClasses(jarPath: Path, prefixes: List<String>): Map<String, String> =
            ZipFile(jarPath.toFile()).use { zip ->
                buildMap {
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory || !entry.name.endsWith(".class") || '$' in entry.name ||
                            entry.name.endsWith("module-info.class") || entry.name.endsWith("package-info.class")) continue
                        val fqn = entry.name.removeSuffix(".class").replace('/', '.')
                        if (prefixes.any { fqn.startsWith(it) }) {
                            put(fqn, entry.name)
                        }
                    }
                }
            }

        fun surfaceMembers(surface: Neo2612OptionalIntegrations.Companion.ClassSurface): Set<String> =
            (surface.fields.asSequence().map { it.first } + surface.methods.asSequence().map { it.first })
                .filter { !it.startsWith('<') && '$' !in it }
                .toSet()

        val candidateRelocs = mutableListOf<LinkedRelocatedType>()
        val modsByKey = modules().groupBy { it.key }
        for (pin in candidates.verifyFor(target)) {
            val matched = pin.entry.sourceModules().flatMap { modsByKey[it].orEmpty() }
            if (matched.isEmpty()) continue
            val prefixes = pin.entry.packagePrefixes
            if (prefixes.isEmpty()) continue

            val sourceClasses = linkedMapOf<String, Pair<Path, String>>()
            for (srcMod in matched) {
                for ((fqn, entryName) in topLevelClasses(srcMod.file, prefixes)) {
                    sourceClasses.putIfAbsent(fqn, srcMod.file to entryName)
                }
            }
            if (sourceClasses.isEmpty()) continue

            val targetClasses = topLevelClasses(pin.artifact, prefixes)
            if (targetClasses.isEmpty()) continue
            val targetBySimple = targetClasses.keys.groupBy { it.substringAfterLast('.') }

            val missing = sourceClasses.entries.filter { (oldFqn, _) -> oldFqn !in targetClasses }
            if (missing.isEmpty()) continue

            val sourceZips = matched.map { it.file }.distinct().associateWith { ZipFile(it.toFile()) }
            try {
                ZipFile(pin.artifact.toFile()).use { targetZip ->
                    for ((oldFqn, sourceLoc) in missing) {
                        val (srcJar, oldEntryName) = sourceLoc
                        val newFqn = targetBySimple[oldFqn.substringAfterLast('.')]?.singleOrNull() ?: continue
                        val newEntryName = targetClasses[newFqn] ?: continue
                        val oldEntry = sourceZips[srcJar]?.getEntry(oldEntryName) ?: continue
                        val newEntry = targetZip.getEntry(newEntryName) ?: continue
                        val oldSurface = Neo2612OptionalIntegrations.classSurface(
                            sourceZips.getValue(srcJar).getInputStream(oldEntry).readBytes()
                        )
                        val newSurface = Neo2612OptionalIntegrations.classSurface(
                            targetZip.getInputStream(newEntry).readBytes()
                        )
                        if (oldSurface.isInterface != newSurface.isInterface) continue
                        val shared = surfaceMembers(oldSurface) intersect surfaceMembers(newSurface)
                        if (shared.isEmpty()) continue
                        candidateRelocs += LinkedRelocatedType(oldFqn, newFqn, newEntryName, pin.entry.sha256)
                    }
                }
            } finally {
                sourceZips.values.forEach { runCatching { it.close() } }
            }
        }

        val unique = candidateRelocs.groupBy { it.from }
            .values
            .mapNotNull { group -> group.distinctBy { it.to }.singleOrNull() }
        relocatedCache = current to unique
        return unique
    }

    /** JVMS method descriptors of [methodName] on [targetFqn] in the pinned linked port artifacts, if present. */
    fun methodDescriptors(targetFqn: String, methodName: String): List<String> {
        val entryName = targetFqn.replace('.', '/') + ".class"
        for ((prefixes, artifact) in libraries()) {
            if (prefixes.any { targetFqn.startsWith(it) }) {
                val found = ZipFile(artifact.toFile()).use { zip ->
                    zip.getEntry(entryName)?.let { entry ->
                        val surface = Neo2612OptionalIntegrations.classSurface(zip.getInputStream(entry).readBytes())
                        surface.methods.filter { it.first == methodName }.map { it.second }
                    }
                }
                if (found != null) return found
            }
        }
        return emptyList()
    }

    /**
     * Unique `LegacyItemVisuals` helper FQN inside the pinned linked port artifact owning [targetFqn], when that class
     * exposes the bytecode-verified static `registerColor` / `registerColorSkippingAir` method.
     */
    fun legacyItemVisualsHelper(targetFqn: String, skipAir: Boolean): String? {
        val methodName = if (skipAir) "registerColorSkippingAir" else "registerColor"
        val matches = linkedSetOf<String>()
        for ((prefixes, artifact) in libraries()) {
            if (prefixes.any { targetFqn.startsWith(it) }) {
                ZipFile(artifact.toFile()).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory || !entry.name.startsWith("com/modporter/generated/") ||
                            !entry.name.endsWith("/v2612/client/LegacyItemVisuals.class")
                        ) {
                            continue
                        }
                        val internalName = entry.name.removeSuffix(".class")
                        val surface = Neo2612OptionalIntegrations.classSurface(
                            zip.getInputStream(entry).readBytes()
                        )
                        val expectedDesc = "(L${internalName}\$ColorFunction;[Lnet/minecraft/world/level/ItemLike;)V"
                        if (surface.methods.any { (m, desc) -> m == methodName && desc == expectedDesc }) {
                            matches += internalName.replace('/', '.')
                        }
                    }
                }
            }
        }
        return matches.singleOrNull()
    }

    fun plan(project: Path, unit: CompilationUnit, visuals: Neo2612ItemVisuals?, layers: Neo2612BlockLayers,
             colors: Neo2612BlockColors, types: TypeSolver, units: Collection<CompilationUnit> = emptyList()): List<() -> Unit> {
        if (ClientContracts.isLibrary(project)) return emptyList()
        return ClientContractTransport.plan(project, unit, visuals, layers, colors, types, manifests(), units = units)
    }
}

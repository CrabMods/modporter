package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import com.modporter.platforms.neoforge.ResolvedSourceModule
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.IdentityHashMap

@Serializable internal data class CuriosRendererContract(val type: String, val generated: String, val render: List<String>, val statics: List<String>)
@Serializable internal data class CuriosRegistryContract(val type: String, val generated: String, val methods: List<String>)
@Serializable internal data class CuriosLayerContract(val type: String, val constructor: List<String>, val members: List<String>)
/** `curios-client-contract.json`: the Curios client API of the source versions and its 26.1.2 transport (javap of both jars). */
@Serializable internal data class CuriosClientContract(val schemaVersion: Int, val module: String, val sourceVersions: List<String>,
    val targetCoordinate: String, val renderer: CuriosRendererContract, val registry: CuriosRegistryContract, val layer: CuriosLayerContract,
    val evidence: List<String>)

/**
 * The Curios client renderer API of a 1.21.1 project on Curios 15.0.0 (26.1.2), keyed by the library's coordinates.
 *
 * The contract applies when the project's resolved 1.21.1 classpath holds the contract's module at one of its source
 * versions (whose jar the contract was derived from) and the 26.1.2 dependency pin of that module is the contract's target.
 * Then:
 *
 * 1. Every reference to the 1.21.1 ICurioRenderer and CuriosRendererRegistry names the generated LegacyCurioRenderer and
 *    LegacyCuriosRendererRegistry, which declare the same 1.21.1 members (the render of the 1.21.1 layer inputs on the legacy
 *    layer parent and model, the four static helpers, register and getRenderer); a static use must be one of those members.
 *    A project renderer (a class implementing ICurioRenderer) declares its own 1.21.1 render; its body is a legacy render body
 *    whose buffers are the running submission's.
 * 2. A project subclass of the 1.21.1 CuriosLayer (which adds only a private parent field and its render to RenderLayer)
 *    that declares its own 10-argument render and never calls CuriosLayer's render is a plain 1.21.1 layer: it extends the
 *    generated LegacyRenderLayer. A private final parent field the layer assigns from its constructor's parent parameter and
 *    reads only as the layer-parent argument of a 1.21.1 curio render call forwards the parent to curio renderers.
 * 3. Any other reference to these types (a mixin, a star or static import, another member, a CuriosLayer instance) fails
 *    closed, as does any reference when the contract does not apply.
 */
internal class Neo2612CuriosClientContracts(units: List<CompilationUnit>, private val types: TypeSolver, modules: List<ResolvedSourceModule>,
                                            private val pkg: () -> String,
                                            /** Mixin units another family retargets whole (Neo2612FirstPersonHands): their Curios calls bind as anywhere. */
                                            private val retargetedMixin: (CompilationUnit) -> Boolean = { false }) {
    companion object {
        const val NOTES = "Curios renderers"
        val contract: CuriosClientContract by lazy {
            Json { ignoreUnknownKeys = false }.decodeFromString(CuriosClientContract.serializer(),
                requireNotNull(Neo2612CuriosClientContracts::class.java.getResourceAsStream("/rules/neoforge1211to2612/curios-client-contract.json"))
                    .bufferedReader().use { it.readText() })
        }
        private val pinned: String? by lazy {
            val text = requireNotNull(Neo2612CuriosClientContracts::class.java.getResourceAsStream("/rules/neoforge1211to2612/dependencies.json"))
                .bufferedReader().use { it.readText() }
            Json.parseToJsonElement(text).let { root ->
                (root as kotlinx.serialization.json.JsonObject)["pins"].let { it as kotlinx.serialization.json.JsonArray }.map { it as kotlinx.serialization.json.JsonObject }
                    .firstOrNull { (it["module"] as kotlinx.serialization.json.JsonPrimitive).content == contract.module }
                    ?.let { (it["coordinate"] as kotlinx.serialization.json.JsonPrimitive).content }
            }
        }
        private const val RENDER_LAYER_PARENT = "net.minecraft.client.renderer.entity.RenderLayerParent"
    }

    private val rendererType = contract.renderer.type
    private val registryType = contract.registry.type
    private val layerType = contract.layer.type
    private val owned = setOf(rendererType, registryType, layerType)
    private val simpleNames = owned.map { it.substringAfterLast('.') }.toSet()

    /** Why the contract does not apply to this project, or null when it does. */
    private val inactive: String? = run {
        val resolved = modules.filter { it.key == contract.module }.map { it.version }.distinct()
        when {
            resolved.isEmpty() -> "the project's resolved 1.21.1 classpath has no ${contract.module}"
            resolved.any { it !in contract.sourceVersions } ->
                "the Curios client contract was derived from ${contract.module} ${contract.sourceVersions.joinToString()}, and the project resolves ${resolved.joinToString()}"
            pinned != contract.targetCoordinate -> "the 26.1.2 pin of ${contract.module} is $pinned, not the contract's ${contract.targetCoordinate}"
            else -> null
        }
    }

    val failures = IdentityHashMap<CompilationUnit, String>()
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val notes = mutableListOf<Pair<CompilationUnit, String>>()
    var used = false
        private set
    /** Project curio renderers: their 1.21.1 render bodies draw into the running submission. */
    val renderers: MutableSet<ClassOrInterfaceDeclaration> = java.util.Collections.newSetFromMap(IdentityHashMap())
    /** Project CuriosLayer subclasses rebased onto LegacyRenderLayer, by qualified name. */
    private val layers = mutableMapOf<String, ClassOrInterfaceDeclaration>()
    /** Parent fields of rebased layers, read only as the layer parent of curio render calls. */
    private val forwarding = IdentityHashMap<ClassOrInterfaceDeclaration, Set<String>>()

    init {
        for (unit in units) {
            try {
                bind(unit)
            } catch (failure: IllegalArgumentException) {
                failures[unit] = failure.message ?: failure.toString()
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return actions[unit].orEmpty()
    }

    fun notes(fileOf: (CompilationUnit) -> String): List<ReportNote> =
        notes.filter { (unit, _) -> unit !in failures }.map { (unit, text) -> ReportNote(NOTES, fileOf(unit) + text) }

    /** Whether [declaration] is a project CuriosLayer subclass rebased onto LegacyRenderLayer. */
    fun rebased(declaration: ClassOrInterfaceDeclaration): Boolean = declaration.fullyQualifiedName.map { layers[it] === declaration }.orElse(false)

    /** The parent fields of a rebased layer that forward its parent to curio renderers. */
    fun forwardingFields(declaration: ClassOrInterfaceDeclaration): Set<String> = forwarding[declaration].orEmpty()

    /**
     * A curio renderer reached from a layer of a vanilla mob renderer receives that renderer's legacy parent: each project
     * renderer may use its layer parent only as the receiver of getModel() (the parent model, which the view answers), never
     * for a texture (the 26.1.2 vanilla textures are not the 1.21.1 ones) or anywhere else.
     */
    fun requireParentModelOnly(layer: String) {
        for (renderer in renderers) {
            val render = renderMethod(renderer)
            val parent = render.getParameter(3)
            for (use in render.findAll(NameExpr::class.java).filter { it.nameAsString == parent.nameAsString }) {
                val call = use.parentNode.orElse(null) as? MethodCallExpr
                require(call != null && call.scope.orElse(null) === use && call.nameAsString == "getModel" && call.arguments.isEmpty()) {
                    "$layer hands the legacy parent of 26.1.2 vanilla mob renderers to the curio renderer ${renderer.nameAsString}, which uses " +
                        "its layer parent other than for its model: ${use.parentNode.orElse(use)}"
                }
            }
        }
    }

    private fun qualified(type: ClassOrInterfaceType): String? =
        runCatching { type.resolve().let { if (it.isReferenceType) it.asReferenceType().qualifiedName else null } }.getOrNull()

    private fun renderMethod(declaration: ClassOrInterfaceDeclaration): MethodDeclaration =
        declaration.methods.singleOrNull { it.nameAsString == "render" && it.parameters.size == contract.renderer.render.size && !it.isStatic && it.body.isPresent }
            ?: throw IllegalArgumentException("Curio renderer ${declaration.nameAsString} needs its own 1.21.1 render(${contract.renderer.render.size} arguments)")

    private fun bind(unit: CompilationUnit) {
        val text = com.modporter.platforms.SourceMask.mask(unit.toString())
        val imports = unit.imports.filter { import -> owned.any { import.nameAsString == it || import.nameAsString.startsWith("$it.") } ||
            import.isAsterisk && owned.any { import.nameAsString == it.substringBeforeLast('.') } }
        if (imports.isEmpty() && owned.none { text.contains(it) }) return
        require(inactive == null) { "Curios client API without a contract: $inactive: ${imports.firstOrNull() ?: owned.first { text.contains(it) }}" }
        require(!Neo2612EntityRendering.isMixinUnit(unit) || retargetedMixin(unit)) {
            "A mixin naming the 1.21.1 Curios client API has no Curios 15 transport: ${imports.firstOrNull()}"
        }
        for (import in imports) {
            require(!import.isStatic && !import.isAsterisk && import.nameAsString in owned) { "A Curios client import needs its single type: $import" }
        }
        val unitActions = actions.getOrPut(unit) { mutableListOf() }
        used = true
        val line = { node: Node -> node.begin.map { it.line }.orElse(0) }
        // Rebased CuriosLayer subclasses: their extended type is replaced whole after the type deltas renamed its arguments.
        val rebasedTypes = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val extended = declaration.extendedTypes.firstOrNull()?.takeIf { !declaration.isInterface && qualified(it) == layerType } ?: continue
            bindLayer(declaration, extended)
            rebasedTypes += extended
            unitActions += {
                val arguments = extended.typeArguments.get().joinToString { it.toString() }
                extended.replace(StaticJavaParser.parseClassOrInterfaceType("${pkg()}.LegacyRenderLayer<$arguments>"))
            }
            notes += unit to ":${line(declaration)}: `${declaration.nameAsString}` extends the Curios 9.2.3 CuriosLayer, whose only own member (its " +
                "render) it replaces: it is the 1.21.1 layer it declares (LegacyRenderLayer), drawing where this project adds it"
        }
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (type.nameAsString !in simpleNames || type in rebasedTypes) continue
            val name = qualified(type) ?: throw IllegalArgumentException("Cannot resolve the Curios client type reference $type")
            if (name !in owned) continue
            require(name != layerType) { "Curios 15 has no 1.21.1 CuriosLayer, and this use is no rebased subclass: ${type.parentNode.orElse(type)}" }
            val generated = if (name == rendererType) contract.renderer.generated else contract.registry.generated
            require(!type.typeArguments.isPresent) { "The Curios client type $type takes no type arguments" }
            val declaration = type.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
            if (name == rendererType && declaration != null && type in declaration.implementedTypes) {
                renderMethod(declaration)
                renderers += declaration
                notes += unit to ":${line(declaration)}: `${declaration.nameAsString}` is a Curios 9.2.3 curio renderer (LegacyCurioRenderer): " +
                    "registered, it draws from the Curios 15 layer of the 26.1.2 player renderers only, as Curios 9.2.3 drew it from its player " +
                    "layer (Curios 15 layers on other living renderers skip it), at that layer's pose with its light, the 1.21.1 animation " +
                    "inputs and the 1.21.1 player model view as its layer parent; elsewhere it runs where this project's 1.21.1 code calls it"
            } else if (name == rendererType) {
                require(type.findAncestor(ObjectCreationExpr::class.java).map { it.type !== type }.orElse(true)) {
                    "An anonymous Curios renderer needs a named class for its 1.21.1 render: ${type.parentNode.orElse(type)}"
                }
            }
            unitActions += { type.replace(StaticJavaParser.parseClassOrInterfaceType("${pkg()}.$generated")) }
        }
        for (name in unit.findAll(NameExpr::class.java)) {
            if (name.nameAsString !in simpleNames) continue
            val call = name.parentNode.orElse(null) as? MethodCallExpr
            if (call == null || call.scope.orElse(null) !== name) {
                // A value of this name (a variable, field or parameter) is not the type.
                if (runCatching { name.resolve() }.getOrNull() != null) continue
                throw IllegalArgumentException("Cannot prove what $name names in ${name.parentNode.orElse(name)}")
            }
            bindStaticCall(call, unitActions)
        }
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.toString() !in owned) continue
            val call = access.parentNode.orElse(null) as? MethodCallExpr
            require(call != null && call.scope.orElse(null) === access) { "A qualified Curios client type is used other than for a static call: $access" }
            bindStaticCall(call, unitActions)
        }
        // A method reference to a Curios client member: only the generated members exist.
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            val scope = (reference.scope as? TypeExpr)?.type as? ClassOrInterfaceType ?: continue
            val name = if (scope.nameAsString in simpleNames) qualified(scope) else null
            if (name == rendererType) require(reference.identifier in contract.renderer.statics) { "No 1.21.1 ICurioRenderer member: $reference" }
            if (name == registryType) require(reference.identifier in contract.registry.methods) { "No 1.21.1 CuriosRendererRegistry member: $reference" }
        }
        unitActions += { unit.imports.removeIf { it.nameAsString in owned } }
    }

    /** A static call on a Curios client type: one of the generated members, called on the generated class. */
    private fun bindStaticCall(call: MethodCallExpr, unitActions: MutableList<() -> Unit>) {
        val scope = call.scope.get()
        val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
            ?: throw IllegalArgumentException("Cannot resolve the Curios client call $call")
        if (owner !in owned) {
            // A value named like the type: its own member.
            require(scope is NameExpr && runCatching { scope.resolve() }.getOrNull() != null) { "Cannot prove the receiver of $call" }
            return
        }
        val generated = when (owner) {
            rendererType -> {
                require(call.nameAsString in contract.renderer.statics) { "No 1.21.1 ICurioRenderer static member: $call" }
                contract.renderer.generated
            }
            registryType -> {
                require(call.nameAsString in contract.registry.methods) { "No public 1.21.1 CuriosRendererRegistry member for project code: $call" }
                if (call.nameAsString == "getRenderer") call.findCompilationUnit().ifPresent { unit ->
                    notes += unit to ":${call.begin.map { it.line }.orElse(0)}: `$call` answers a renderer another mod registered for the item " +
                        "(its own 26.1.2 Curios 15 renderer) as one whose 1.21.1 render runs that renderer's Curios 15 render with what the " +
                        "Curios 15 layer hands it for the entity being drawn (render state, the 26.1.2 renderer as layer parent, collector, " +
                        "renderer context) and this call's pose, light, yaw and pitch; called outside a legacy layer drawing the slot's " +
                        "entity, it stops with an error"
                }
                contract.registry.generated
            }
            else -> throw IllegalArgumentException("Curios 15 has no 1.21.1 CuriosLayer member: $call")
        }
        unitActions += { scope.replace(StaticJavaParser.parseExpression("${pkg()}.$generated")) }
    }

    /**
     * A CuriosLayer subclass whose rebase is exact: its own 10-argument render, no call of CuriosLayer's render, its
     * constructors hand one parent to super(parent); parent fields it reads only as the layer parent of curio renders.
     */
    private fun bindLayer(declaration: ClassOrInterfaceDeclaration, extended: ClassOrInterfaceType) {
        require(extended.typeArguments.map { it.size == 2 }.orElse(false)) { "CuriosLayer subclass ${declaration.nameAsString} needs its entity and model arguments" }
        require(declaration.methods.any { it.nameAsString == "render" && it.parameters.size == 10 && !it.isStatic && it.body.isPresent }) {
            "CuriosLayer subclass ${declaration.nameAsString} needs its own 1.21.1 render: Curios 15 has no 1.21.1 CuriosLayer render"
        }
        for (call in declaration.findAll(MethodCallExpr::class.java)) {
            require(!(call.scope.orElse(null) is SuperExpr && call.nameAsString in contract.layer.members)) {
                "CuriosLayer subclass ${declaration.nameAsString} calls the Curios 9.2.3 layer render, which Curios 15 does not have: $call"
            }
        }
        for (constructor in declaration.constructors) {
            val first = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            require(first != null && (first.isThis || first.arguments.size == contract.layer.constructor.size)) {
                "CuriosLayer subclass ${declaration.nameAsString} must hand its parent to super(parent): ${constructor.declarationAsString}"
            }
        }
        declaration.fullyQualifiedName.ifPresent { layers[it] = declaration }
        val fields = mutableSetOf<String>()
        for (field in declaration.fields) {
            for (variable in field.variables) {
                val type = variable.type as? ClassOrInterfaceType ?: continue
                if (qualified(type) != RENDER_LAYER_PARENT) continue
                require(field.isPrivate && field.isFinal && !variable.initializer.isPresent) {
                    "A layer parent field of ${declaration.nameAsString} must be a private final field its constructor assigns: $field"
                }
                requireForwardingReads(declaration, field, variable.nameAsString)
                fields += variable.nameAsString
            }
        }
        forwarding[declaration] = fields
    }

    /** Every read of the parent field [name] is the layer-parent argument of a 1.21.1 curio render call. */
    private fun requireForwardingReads(declaration: ClassOrInterfaceDeclaration, field: FieldDeclaration, name: String) {
        // A bare name is the field unless a parameter of an enclosing method, constructor or lambda declares it.
        fun parameterNamed(node: Node): Boolean = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.any { owner ->
            owner is com.github.javaparser.ast.body.CallableDeclaration<*> && owner.parameters.any { it.nameAsString == name } ||
                owner is LambdaExpr && owner.parameters.any { it.nameAsString == name }
        }
        val reads = declaration.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == name && it.scope is ThisExpr } +
            declaration.findAll(NameExpr::class.java).filter { it.nameAsString == name && !parameterNamed(it) }
        for (read in reads) {
            val parent = read.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === read) {
                val constructor = read.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)
                require(constructor != null && parent.value is NameExpr && constructor.parameters.any { it.nameAsString == (parent.value as NameExpr).nameAsString }) {
                    "The layer parent field ${declaration.nameAsString}.$name is assigned other than from its constructor's parent: $parent"
                }
                continue
            }
            val call = parent as? MethodCallExpr
            require(call != null && call.nameAsString == "render" && call.arguments.size == contract.renderer.render.size &&
                call.arguments.indexOf(read) == 3 && curioRender(call)) {
                "The layer parent field ${declaration.nameAsString}.$name is read other than as the parent of a 1.21.1 curio render: ${parent ?: read}"
            }
        }
        require(field.variables.size == 1) { "A layer parent field must be declared alone: $field" }
    }

    /**
     * Whether [call] is ICurioRenderer#render: by resolution, else as the body of the action given to ifPresent on
     * CuriosRendererRegistry.getRenderer(item), whose lambda parameter is the receiver.
     */
    private fun curioRender(call: MethodCallExpr): Boolean {
        val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
        if (owner != null) return owner == rendererType
        val receiver = call.scope.orElse(null) as? NameExpr ?: return false
        val lambda = call.findAncestor(LambdaExpr::class.java).orElse(null) ?: return false
        if (lambda.parameters.singleOrNull()?.nameAsString != receiver.nameAsString) return false
        val present = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val lookup = present.scope.orElse(null) as? MethodCallExpr ?: return false
        return present.nameAsString == "ifPresent" && lookup.nameAsString == "getRenderer" && lookup.arguments.size == 1 &&
            runCatching { Neo2612Resolution.method(lookup, types).declaringType().qualifiedName }.getOrNull() == registryType
    }
}

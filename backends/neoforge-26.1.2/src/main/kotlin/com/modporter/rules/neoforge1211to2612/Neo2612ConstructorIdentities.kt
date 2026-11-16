package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration
import java.util.Collections
import java.util.IdentityHashMap

/** Carry each actual registry ID to source-owned constructor property allocation. */
internal class Neo2612ConstructorIdentities(private val units: Collection<CompilationUnit>) {
    private data class BoundConstructor(val source: ConstructorDeclaration,
        val registry: String, val id: String, var terminal: Boolean = false,
        var delegate: BoundConstructor? = null)
    private val classes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        .mapNotNull { declaration -> declaration.fullyQualifiedName.orElse(null)?.let { it to declaration } }.toMap()
    private val transported = IdentityHashMap<ConstructorDeclaration, BoundConstructor>()
    private val sites = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
    private val extraActions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val names = IdentityHashMap<CompilationUnit, MutableSet<String>>()

    fun actions(unit: CompilationUnit): List<() -> Unit> = extraActions[unit].orEmpty()

    private fun add(owner: Node, action: () -> Unit) {
        extraActions.getOrPut(owner.findCompilationUnit().orElseThrow()) { mutableListOf() } += action
    }

    private fun fresh(owner: Node): String {
        val unit = owner.findCompilationUnit().orElseThrow()
        val used = names.getOrPut(unit) { unit.findAll(SimpleName::class.java).map { it.identifier }.toMutableSet() }
        var id = "modporterConstructionId"
        var suffix = 0
        while (id in used) id = "modporterConstructionId${++suffix}"
        used += id
        return id
    }

    private fun properties(registry: String) = if (registry == "ITEM")
        "net.minecraft.world.item.Item.Properties" else "net.minecraft.world.level.block.state.BlockBehaviour.Properties"

    private fun sourceClass(creation: ObjectCreationExpr): ClassOrInterfaceDeclaration? =
        classes[creation.type.resolve().asReferenceType().qualifiedName]

    private fun bind(owner: ClassOrInterfaceDeclaration, count: Int,
                     fallback: () -> ResolvedConstructorDeclaration): ConstructorDeclaration {
        val candidates = owner.constructors.filter { it.parameters.size == count && it.parameters.none { p -> p.isVarArgs } }
        if (candidates.size == 1) return candidates.single()
        val signature = fallback().qualifiedSignature
        return owner.constructors.singleOrNull { it.resolve().qualifiedSignature == signature }
            ?: throw IllegalArgumentException("Constructor has no explicit source implementation: $signature")
    }

    private fun propertyIndex(constructor: ResolvedConstructorDeclaration, registry: String) =
        (0 until constructor.numberOfParams).singleOrNull { constructor.getParam(it).type.describe() == properties(registry) }

    private fun identified(value: Expression, registry: String, id: String): Expression =
        MethodCallExpr(value.clone(), "setId").addArgument(StaticJavaParser.parseExpression(
            "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.$registry, $id)"))

    fun creation(creation: ObjectCreationExpr, registry: String, id: String): () -> Unit {
        val owner = sourceClass(creation)
        val source = owner?.let { bind(it, creation.arguments.size) { creation.resolve() } }
        val resolved = source?.resolve() ?: creation.resolve()
        val index = propertyIndex(resolved, registry)
        if (index != null) return {
            creation.setArgument(index, identified(creation.getArgument(index), registry, id))
        }
        require(source != null) { "Constructor properties need source ownership: $creation" }
        transport(source, registry)
        sites += creation
        return { creation.arguments.add(0, NameExpr(id)) }
    }

    fun reference(reference: MethodReferenceExpr, registry: String, id: String): () -> Unit {
        require(reference.identifier == "new" && reference.scope.isTypeExpr) {
            "Registry constructor reference needs an explicit source type: $reference"
        }
        val type = reference.scope.asTypeExpr().type
        val owner = classes[type.resolve().asReferenceType().qualifiedName]
            ?: throw IllegalArgumentException("Registry constructor reference lacks source ownership: $reference")
        // A zero-arg source factory is distinct from property-taking codec constructors.
        val constructor = owner.constructors.singleOrNull { it.parameters.isEmpty() }
            ?: throw IllegalArgumentException("Registry constructor reference needs a unique zero-argument source factory: $reference")
        require(owner.constructors.none { other -> other.parameters.size == 1 &&
            other.getParameter(0).type.resolve().describe() in setOf("net.minecraft.resources.ResourceLocation", "java.lang.Object") }) {
            "Registry constructor reference has ambiguous supplier/function overloads: $reference"
        }
        transport(constructor, registry)
        sites += reference
        return {
            val creation = ObjectCreationExpr().setType(StaticJavaParser.parseClassOrInterfaceType(type.toString()))
                .addArgument(NameExpr(id))
            reference.replace(LambdaExpr(NodeList(Parameter(UnknownType(), id)), creation)
                .setEnclosingParameters(false))
        }
    }

    private fun parent(owner: ClassOrInterfaceDeclaration): ClassOrInterfaceDeclaration? =
        owner.extendedTypes.singleOrNull()?.resolve()?.asReferenceType()?.qualifiedName?.let { classes[it] }

    private fun transport(source: ConstructorDeclaration, registry: String): BoundConstructor {
        transported[source]?.let { require(it.registry == registry); return it }
        val owner = source.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
        require(owner.parentNode.orElse(null) is CompilationUnit || owner.isStatic) {
            "Registry constructor has an untransported enclosing instance: ${owner.nameAsString}"
        }
        val expectedBase = if (registry == "ITEM") "net.minecraft.world.item.Item" else "net.minecraft.world.level.block.Block"
        require(owner.resolve().allAncestors.any { it.qualifiedName == expectedBase }) {
            "Source constructor is outside the bound $registry hierarchy: ${owner.nameAsString}"
        }
        require(source.parameters.none { it.isVarArgs }) { "Registry constructor varargs need explicit identity transport: $source" }
        val projected = listOf("net.minecraft.resources.Identifier") + source.parameters.map {
            it.type.resolve().describe().replace("net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier")
        }
        require(owner.constructors.none { it !== source && it.parameters.map { p ->
            p.type.resolve().describe().replace("net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier")
        } == projected }) { "Registry constructor identity would collide with an existing overload: ${owner.nameAsString}" }
        val info = BoundConstructor(source, registry, fresh(source))
        transported[source] = info
        add(source) { source.parameters.add(0, Parameter(StaticJavaParser.parseType("net.minecraft.resources.Identifier"), info.id)) }
        val invocation = source.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
        if (invocation == null) {
            val base = parent(owner)
                ?: throw IllegalArgumentException("Implicit superclass constructor lacks source identity transport: ${owner.nameAsString}")
            val target = base.constructors.singleOrNull { it.parameters.isEmpty() }
                ?: throw IllegalArgumentException("Implicit superclass constructor has no unique source factory: ${owner.nameAsString}")
            info.delegate = transport(target, registry)
            sites += source
            add(source) { source.body.statements.addFirst(StaticJavaParser.parseStatement("super(${info.id});")) }
        } else {
            require(invocation.expression.isEmpty) { "Qualified superclass construction needs enclosing-instance transport: $invocation" }
            val targetOwner = if (invocation.isThis) owner else parent(owner)
            val target = targetOwner?.let { bind(it, invocation.arguments.size) { invocation.resolve() } }
            val resolved = target?.resolve() ?: invocation.resolve()
            val index = propertyIndex(resolved, registry)
            if (index != null) {
                info.terminal = true
                add(source) {
                    require(invocation.findCompilationUnit().orElse(null) === source.findCompilationUnit().orElseThrow()) {
                        "Another API contract replaced the constructor property invocation"
                    }
                    invocation.setArgument(index, identified(invocation.getArgument(index), registry, info.id))
                }
            } else {
                require(target != null) { "Superclass properties lack source identity transport: $invocation" }
                info.delegate = transport(target, registry)
                sites += invocation
                add(source) { invocation.arguments.add(0, NameExpr(info.id)) }
            }
        }
        return info
    }

    /** Native BlockBehaviour.simpleCodec passes an already identified Properties object. */
    private fun propertyCodec(reference: MethodReferenceExpr, owner: ClassOrInterfaceDeclaration): Boolean {
        val call = reference.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (call.scope.isPresent || call.nameAsString != "simpleCodec" || call.arguments.size != 1 || call.getArgument(0) !== reference) return false
        val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val ancestors = enclosing.resolve().allAncestors.mapNotNull { it.typeDeclaration.orElse(null) }
        if (enclosing.methods.any { it.nameAsString == "simpleCodec" } || ancestors.any {
                it.qualifiedName != "net.minecraft.world.level.block.state.BlockBehaviour" && it.declaredMethods.any { m -> m.name == "simpleCodec" }
            }) return false
        val native = ancestors.singleOrNull { it.qualifiedName == "net.minecraft.world.level.block.state.BlockBehaviour" } ?: return false
        val function = native.declaredMethods.singleOrNull { it.name == "simpleCodec" && it.numberOfParams == 1 }?.getParam(0)?.type ?: return false
        if (!function.isReferenceType || function.asReferenceType().qualifiedName != "java.util.function.Function" ||
            function.asReferenceType().typeParametersValues().firstOrNull()?.describe() != properties("BLOCK")) return false
        return owner.constructors.count { it.parameters.size == 1 && it.getParameter(0).type.resolve().describe() == properties("BLOCK") } == 1
    }

    fun validate() {
        if (transported.isEmpty()) return
        for (info in transported.values) {
            val visited = Collections.newSetFromMap(IdentityHashMap<BoundConstructor, Boolean>())
            var current = info
            while (!current.terminal) {
                require(visited.add(current)) { "Registry constructor identity cycle has no property allocation" }
                current = requireNotNull(current.delegate) { "Registry constructor identity has no property allocation" }
            }
        }
        val owners = transported.keys.map { it.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().fullyQualifiedName.orElseThrow() }.toSet()
        for (unit in units) {
            for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
                val owner = sourceClass(creation) ?: continue
                if (owner.fullyQualifiedName.orElseThrow() !in owners) continue
                val source = bind(owner, creation.arguments.size) { creation.resolve() }
                require(!transported.containsKey(source) || creation in sites) {
                    "Source constructor escapes registration identity transport: $creation"
                }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "new" && it.scope.isTypeExpr }) {
                val type = reference.scope.asTypeExpr().type.resolve()
                if (!type.isReferenceType) continue // Array constructors cannot construct a registered Item or Block.
                val owner = classes[type.asReferenceType().qualifiedName] ?: continue
                if (owner.fullyQualifiedName.orElseThrow() !in owners || reference in sites) continue
                require(propertyCodec(reference, owner)) {
                    "Source constructor reference escapes registration identity transport: $reference"
                }
            }
            for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val base = parent(owner) ?: continue
                if (base.fullyQualifiedName.orElseThrow() !in owners) continue
                require(owner.constructors.isNotEmpty()) { "Implicit subclass constructor needs explicit source identity transport: ${owner.nameAsString}" }
                for (source in owner.constructors) {
                    val invocation = source.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    if (invocation == null) {
                        val target = base.constructors.singleOrNull { it.parameters.isEmpty() }
                        require(target == null || !transported.containsKey(target) || source in sites) {
                            "Implicit super call escapes registration identity transport: ${owner.nameAsString}"
                        }
                    }
                }
            }
            for (invocation in unit.findAll(ExplicitConstructorInvocationStmt::class.java)) {
                val enclosing = invocation.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
                val owner = if (invocation.isThis) enclosing else parent(enclosing) ?: continue
                if (owner.fullyQualifiedName.orElseThrow() !in owners) continue
                val source = bind(owner, invocation.arguments.size) { invocation.resolve() }
                require(!transported.containsKey(source) || invocation in sites) {
                    "Source constructor delegation escapes registration identity transport: $invocation"
                }
            }
        }
    }
}

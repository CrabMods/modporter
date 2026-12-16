package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.nodeTypes.NodeWithTypeParameters
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import java.nio.file.Path

/**
 * Native 1.19.2 has Item.Properties#tab and not the Forge 1.20.1 post-registration
 * tab-contents event. Convert only static one-tab-per-item memberships in which
 * all fresh constructor properties can be proved to reach Item's constructor.
 */
internal object Forge1192CreativeTabMembership : Forge1192DatagenSourcePass {
    private const val EVENT = "BuildCreativeModeTabContentsEvent"
    private const val EVENT_FQN = "net.minecraftforge.event.$EVENT"
    private const val SUBSCRIBE = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private const val MOD = "net.minecraftforge.fml.common.Mod"
    private const val MODERN_TAB = "net.minecraft.world.item.CreativeModeTabs"
    private const val OLD_TAB = "net.minecraft.world.item.CreativeModeTab"
    private const val ITEM = "net.minecraft.world.item.Item"
    private const val JDK_LIST = "java.util.List"
    private val targets = mapOf("TOOLS_AND_UTILITIES" to "TAB_TOOLS", "INGREDIENTS" to "TAB_MATERIALS")
    private val allowedPropertyMethods = setOf(
        "food", "durability", "defaultDurability", "stacksTo", "craftRemainder", "rarity", "fireResistant"
    )
    override val name = "Forge 1.19.2 static creative-tab membership"
    override val order = 30

    private data class Source(val path: Path, val body: CompilationUnit)
    private data class OwnedClass(val unit: CompilationUnit, val node: ClassOrInterfaceDeclaration)
    private data class Plan(val source: Source, val changes: List<Change>, val rewritten: String)

    private fun parse(content: String): CompilationUnit {
        val result = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)).parse(content)
        require(result.isSuccessful && result.result.isPresent) { "Could not parse a source needed to prove creative membership: ${result.problems.take(2)}" }
        return result.result.get()
    }

    override fun stage(root: Path, content: Map<Path, String>, publish: (Map<Path, String>) -> Unit): PassResult {
        val candidates = content.filterValues { it.contains(EVENT) }
        return try {
            if (candidates.isEmpty()) return PassResult(name, emptyList())
            // Parse the owned Java source set once. No generic type guessing or a fake Item ABI.
            val sources = content.map { (file, body) -> Source(file, parse(body)) }
            // Check the actual declaration graph, not a file name. Earlier
            // passes may already have projected the main units in content.
            val graph = Forge1192JavaSources.snapshotWithPeers(root)
            val tabs = setOf(
                EVENT_FQN, SUBSCRIBE, MOD, MODERN_TAB, OLD_TAB, "net.minecraftforge.registries.DeferredRegister",
                "net.minecraftforge.registries.ForgeRegistries", "net.minecraftforge.registries.RegistryObject"
            )
            require(graph != null && graph.keys.filter { it.startsWith(root.resolve("src/main/java")) }.toSet() == content.keys &&
                candidates.values.none { text -> "\\u" in text || text.any { Character.isIdentifierIgnorable(it) } } &&
                Forge1192NativeOwnerCensus.conflict(root, tabs) == null &&
                sources.none { src -> src.body.types.any { ownerFqn(src.body, it.nameAsString) in tabs } }) {
                "Unproved creative tab qualifier in the project source graph"
            }
            val classes = sources.flatMap { src ->
                src.body.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { OwnedClass(src.body, it) }
            }.groupBy { ownerFqn(it.unit, it.node.nameAsString) }
            val units = sources.map { it.body }
            val peerText = graph.filterKeys { it !in content }.values
            fun owned(fqn: String) = classes[fqn]?.singleOrNull()?.also { item ->
                checkCreativeTabDispatch(item, classes, units, peerText)
            }
            // Keep this optional proof local to the immutable-list path.
            // An ambiguous List must not disable unrelated direct members.
            val listOwner = sources.any { src ->
                src.path in candidates && (src.body.imports.any { it.nameAsString == JDK_LIST } ||
                    src.body.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope == JDK_LIST })
            } && Forge1192NativeOwnerCensus.conflict(root, setOf(JDK_LIST)) == null &&
                sources.none { src -> src.body.types.any { ownerFqn(src.body, it.nameAsString) == JDK_LIST } }
            // A plan removes its subscriber from the parsed unit. Capture references
            // from the original graph before planning even the first file.
            val arrays = mutableListOf<NameExpr>()
            val reads = if (sources.any { it.path in candidates && it.body.findFirst(ForEachStmt::class.java).isPresent }) {
                sources.flatMap { src ->
                    src.body.findAll(NameExpr::class.java).map { it.name } +
                        src.body.findAll(FieldAccessExpr::class.java).map { it.name }
                }.groupBy { it.identifier }
            } else emptyMap()
            // DeferredRegister queues entries per instance. Neither a shared
            // namespace nor field order determines dispatcher order.
            // Keep the actual declaration, not its spelling or structural equality.
            val registerByTab = mutableMapOf<String, VariableDeclarator>()
            // Use the same name check on re-entry. A preserved peer type
            // or comment is not an unconverted event on the next pass.
            val plans = sources.filter { it.path in candidates && hasEventUse(it.body) }.map { src ->
                plan(src, sources, ::owned, arrays, registerByTab, listOwner, peerText)
            }
            if (arrays.isNotEmpty()) {
                // The projected text can include earlier passes. Require a complete,
                // Java-only main graph; don't infer absence from a partial view.
                require(graph.keys == content.keys &&
                    content.values.none { text -> "\\u" in text || text.any { Character.isIdentifierIgnorable(it) } }) {
                    "Cannot prove all references to the creative array"
                }
                for (use in arrays) {
                    // final fixes the reference, not its contents. Reject any other
                    // occurrence as a value (including aliases and qualified writes).
                    require(reads[use.nameAsString]?.singleOrNull() === use.name) {
                        "Creative array may be modified or escape before the event"
                    }
                }
            }
            val active = plans.filter { it.changes.isNotEmpty() }
            if (active.isNotEmpty()) {
                require(Forge1192JavaSources.snapshotWithPeers(root) == graph) {
                    "Unproved creative tab qualifier after a source graph change"
                }
                publish(active.associate { it.source.path to it.rewritten })
            }
            PassResult(name, plans.flatMap { it.changes })
        } catch (e: IllegalArgumentException) {
            PassResult(name, emptyList(), errors = listOf(e.message ?: "Unproved creative tab source"))
        }
    }

    private fun ownerFqn(unit: CompilationUnit, simple: String) =
        unit.packageDeclaration.map { "${it.nameAsString}.$simple" }.orElse(simple)

    private fun fqn(unit: CompilationUnit, type: String): String {
        if ('.' in type) return type
        val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == type }
        require(imports.size <= 1) { "Ambiguous constructor owner: $type" }
        return imports.singleOrNull()?.nameAsString ?: ownerFqn(unit, type)
    }

    // Forge 43.5 calls getCreativeTabs before the category fallback in
    // Item.allowedIn. A covariant getter can still intercept the call, and a
    // second interface default conflicts even without a class override.
    // The separate recipe-category proof doesn't transfer a subscriber.
    private fun checkCreativeTabDispatch(item: OwnedClass, classes: Map<String, List<OwnedClass>>,
                                         units: Collection<CompilationUnit>, peerText: Collection<String>) {
        val pending = ArrayDeque<OwnedClass>()
        val seen = mutableSetOf<String>()
        pending.add(item)
        while (pending.isNotEmpty()) {
            val owner = pending.removeFirst()
            val type = owner.node
            require(type.methods.none { method ->
                method.nameAsString == "getCreativeTabs" && method.parameters.isEmpty() &&
                    (!type.isInterface || !method.isStatic && !method.isPrivate)
            }) { "Item may override native creative tab collection behavior" }

            val contracts = if (type.isInterface) type.extendedTypes else type.implementedTypes
            for (contract in contracts) {
                val name = fqn(owner.unit, contract.nameWithScope)
                // A spelling already seen in another file is not a binding proof here.
                require(bindsDeclaredType(owner.unit, type, contract.nameWithScope, units, peerText)) {
                    "Unproved creative item interface owner $name"
                }
                if (!seen.add(name)) continue
                val parent = classes[name]?.singleOrNull()
                require(parent != null && parent.node.isInterface) { "Unproved creative item interface $name" }
                pending.add(parent)
            }
        }
    }

    private fun allowedForward(prop: Expression, param: String): Boolean {
        return when (prop) {
            is NameExpr -> prop.nameAsString == param
            is MethodCallExpr -> prop.nameAsString in allowedPropertyMethods &&
                prop.scope.map { allowedForward(it, param) }.orElse(false)
            else -> false
        }
    }

    // The constructor proof below indexes top-level declarations. A member
    // type in the registering class can hide that declaration even before the
    // member is declared. A qualified outer.new also selects an inner class.
    private fun bindsTopLevel(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration,
                              creation: ObjectCreationExpr, units: Collection<CompilationUnit>,
                              peerText: Collection<String> = emptyList()): Boolean {
        if (creation.scope.isPresent) return false
        val name = creation.type.nameWithScope
        val root = name.substringBefore('.')
        return owner.members.none { it.isTypeDeclaration && it.asTypeDeclaration().nameAsString == root } &&
            unit.imports.none { it.isStatic && it.isAsterisk } &&
            bindsDeclaredType(unit, owner, name, units, peerText)
    }

    // Follow each extends/implements edge in its own unit. A local type
    // named like a package can select a nested parent instead of the
    // top-level class in the index. The declaring class's own members
    // are visible in its body, not in the header that chooses its bases.
    private fun bindsDeclaredType(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, name: String,
                                  units: Collection<CompilationUnit>, peerText: Collection<String>): Boolean {
        val root = name.substringBefore('.')
        if (owner.typeParameters.any { it.nameAsString == root } ||
            unit.imports.any { it.isStatic && !it.isAsterisk && it.name.identifier == root }) return false
        if ('.' !in name) return true
        // Explicit demo.Paper can still denote the top-level Paper despite
        // a member Paper. Prove demo itself is not a visible type first.
        if (unit.imports.any { it.isAsterisk || it.name.identifier == root }) return false
        val local = ownerFqn(unit, root)
        fun masks(src: CompilationUnit) = src.types.any { ownerFqn(src, it.nameAsString) == local }
        // Peers are witnesses only. Never admit their constructors or rewrite them.
        return units.none { masks(it) } && peerText.none { text ->
            "\\u" in text || text.any(Character::isIdentifierIgnorable) || (root in text && masks(parse(text)))
        }
    }

    private fun checkConstructor(unit: CompilationUnit, type: String, arity: Int, owned: (String) -> OwnedClass?,
                                 units: Collection<CompilationUnit>, peerText: Collection<String> = emptyList(),
                                 seen: Set<String> = emptySet()) {
        val qualified = fqn(unit, type)
        if (qualified == ITEM) {
            require(arity == 1) { "Unexpected native Item constructor arity" }
            return
        }
        require(qualified !in seen) { "Cyclic item constructor hierarchy" }
        val cls = requireNotNull(owned(qualified)) { "Unproved Item.Properties consumer $qualified" }
        require(cls.node.extendedTypes.size == 1) { "Unproved direct item parent for $qualified" }
        val ctor = requireNotNull(cls.node.constructors.singleOrNull { it.parameters.size == arity }) {
            "Missing or overloaded per-arity item constructor for $qualified"
        }
        // Formal count alone is not a binding proof: another overload
        // may consume zero or more of these arguments through its varargs.
        // Keep the existing exact-count proof, but never pick a winner
        // between potential candidates. This also applies to super(...).
        require(cls.node.constructors.none { other ->
            other !== ctor && other.parameters.lastOrNull()?.isVarArgs == true &&
                other.parameters.size - 1 <= arity
        }) { "Competing variable-arity item constructor for $qualified" }
        val param = ctor.parameters.firstOrNull()
        require(param != null && param.type.asString().let { it == "Properties" || it == "Item.Properties" }) {
            "First constructor argument of $qualified is not the recognized Item.Properties"
        }
        val forward = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
        require(forward != null && !forward.isThis && forward.arguments.isNotEmpty() &&
            allowedForward(forward.arguments[0], param.nameAsString)) { "Item.Properties not forwarded to the direct parent unchanged in category" }
        // allowedForward proves one read at the base of the fluent receiver.
        // A second read in another super argument or a setter argument can
        // hand the very same tagged object to an unlisted registration.
        // JavaParser can also represent a bound reference such as p::method
        // with a TypeExpr scope, so a NameExpr census alone is insufficient.
        val parameter = param.nameAsString
        require(forward.findAll(NameExpr::class.java).count { it.nameAsString == parameter } == 1 &&
            ctor.body.findAll(MethodReferenceExpr::class.java).none { reference ->
                val receiverType = (reference.scope as? TypeExpr)?.type as? ClassOrInterfaceType
                receiverType?.nameWithScope?.substringBefore('.') == parameter
            }) { "Item.Properties may escape its direct forwarding chain" }
        require(ctor.body.statements.drop(1).none { statement ->
            statement.findAll(NameExpr::class.java).any { it.nameAsString == param.nameAsString }
        }) { "Item.Properties may be used again after construction" }
        require(cls.node.methods.none { it.nameAsString in setOf("fillItemCategory", "allowedIn", "getItemCategory") }) {
            "Item overrides native tab behavior"
        }
        val parent = cls.node.extendedTypes.single().nameWithScope
        require(bindsDeclaredType(cls.unit, cls.node, parent, units, peerText)) {
            "Unproved item superclass owner for $qualified"
        }
        checkConstructor(cls.unit, parent, forward.arguments.size, owned, units, peerText, seen + qualified)
    }

    private fun knownFresh(expr: Expression, cls: ClassOrInterfaceDeclaration): Boolean =
        when (expr) {
            is ObjectCreationExpr -> expr.type.nameWithScope in setOf("Item.Properties", "net.minecraft.world.item.Item.Properties") &&
                expr.arguments.isEmpty() && !expr.anonymousClassBody.isPresent
            is MethodCallExpr -> {
                if (expr.scope.isPresent) expr.nameAsString in allowedPropertyMethods && knownFresh(expr.scope.get(), cls)
                else {
                    val helper = cls.methods.singleOrNull { it.nameAsString == expr.nameAsString && it.parameters.isEmpty() }
                    val body = helper?.body?.orElse(null)
                    val statement = body?.statements?.singleOrNull() as? ReturnStmt
                    expr.arguments.isEmpty() && helper?.isStatic == true &&
                        helper.type.asString() == "Item.Properties" && statement?.expression?.map { e ->
                        // A helper is allowed only for an immediately fresh constructor and native fluent setters.
                        var other = e
                        while (other is MethodCallExpr && other.scope.isPresent && other.nameAsString in allowedPropertyMethods) other = other.scope.get()
                        other is ObjectCreationExpr && knownFresh(other, cls)
                    }?.orElse(false) == true
                }
            }
            else -> false
        }

    /**
     * ShapedRecipeBuilder#save dereferences result.getItemCategory() before
     * invoking the sink on 43.5. A provider-local adapter is safe only after
     * proving a genuine item registration and its non-null native category.
     * This is intentionally distinct from the general uncategorized runtime.
     */
    fun nativeResults(units: Collection<CompilationUnit>, registry: CompilationUnit,
                      members: Set<String>, namespace: String): Map<String, String>? {
        val owner = registry.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val imports = setOf(ITEM, OLD_TAB, "net.minecraftforge.registries.RegistryObject",
            "net.minecraftforge.registries.DeferredRegister", "net.minecraftforge.registries.ForgeRegistries")
        val reserved = imports.map { it.substringAfterLast('.') }.toSet() + namespace.substringBefore('.')
        if (registry.imports.any { it.isAsterisk || it.isStatic } ||
            imports.any { fqn(registry, it.substringAfterLast('.')) != it } ||
            registry.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).size != 1 ||
            registry.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString in reserved } ||
            registry.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString in reserved } ||
            registry.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).isNotEmpty() ||
            owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty()) return null
        val classes = units.flatMap { unit ->
            unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { OwnedClass(unit, it) }
        }.groupBy { ownerFqn(it.unit, it.node.nameAsString) }
        fun owned(name: String): OwnedClass? {
            val found = classes[name]?.singleOrNull() ?: return null
            val cls = found.node
            if (cls.methods.any { it.nameAsString == "asItem" } ||
                cls.constructors.any { c -> c.parameters.any { it.isVarArgs } } ||
                cls.members.any { it.isTypeDeclaration && it.asTypeDeclaration().nameAsString in reserved } ||
                cls.fields.flatMap { it.variables }.any { it.nameAsString == "category" } ||
                cls.findAll(AssignExpr::class.java).any { it.target.toString().substringAfterLast('.') == "category" })
                return null
            return found
        }
        fun fixed(name: String, target: String): MethodCallExpr? {
            val field = owner.fields.singleOrNull { it.variables.singleOrNull()?.nameAsString == name } ?: return null
            if (!field.isStatic || !field.isFinal || field.variables.single().typeAsString != target) return null
            return field.variables.single().initializer.orElse(null) as? MethodCallExpr
        }
        val ids = linkedMapOf<String, String>()
        for (member in members) {
            val register = fixed(member, "RegistryObject<Item>") ?: return null
            val handle = register.scope.orElse(null) as? NameExpr ?: return null
            val factory = fixed(handle.nameAsString, "DeferredRegister<Item>") ?: return null
            if (factory.nameAsString != "create" || factory.scope.orElse(null)?.toString() != "DeferredRegister" ||
                factory.arguments.map { it.toString() } != listOf("ForgeRegistries.ITEMS", namespace) ||
                register.nameAsString != "register" || register.arguments.size != 2) return null
            val id = (register.arguments[0] as? StringLiteralExpr)?.value ?: return null
            if (!Forge1192SpecialRecipeData.acceptedId("test:" + id) || id in ids.values) return null
            val supplier = register.arguments[1] as? LambdaExpr ?: return null
            val creation = supplier.expressionBody.orElse(null) as? ObjectCreationExpr ?: return null
            val tab = creation.arguments.firstOrNull() as? MethodCallExpr ?: return null
            val fresh = tab.scope.orElse(null) ?: return null
            val target = tab.arguments.singleOrNull() as? FieldAccessExpr ?: return null
            if (supplier.parameters.isNotEmpty() || !bindsTopLevel(registry, owner, creation, units) ||
                creation.anonymousClassBody.isPresent ||
                tab.nameAsString != "tab" || !knownFresh(fresh, owner) || target.scope.toString() != "CreativeModeTab" ||
                target.nameAsString !in targets.values) return null
            checkConstructor(registry, creation.type.nameWithScope, creation.arguments.size, ::owned, units)
            ids[member] = id
        }
        return ids
    }

    // A fully qualified factory is still an expression: java.util.List
    // can start with a project field or a member type named java. Check
    // the declaration and the factory independently, including mixed forms.
    private fun jdkListFactory(cls: ClassOrInterfaceDeclaration, group: VariableDeclarator, scope: Expression?): Boolean {
        val unit = cls.findCompilationUnit().orElseThrow()
        val selected = scope as? FieldAccessExpr
        val util = selected?.scope as? FieldAccessExpr
        val qualified = selected?.nameAsString == "List" && selected.typeArguments.isEmpty &&
            util?.nameAsString == "util" && util.typeArguments.isEmpty &&
            (util.scope as? NameExpr)?.nameAsString == "java"
        val simple = (scope as? NameExpr)?.nameAsString == "List"
        if (!qualified && !simple) return false

        fun visibleType(root: String) = unit.types.none { it.nameAsString == root } &&
            cls.members.none { it.isTypeDeclaration && it.asTypeDeclaration().nameAsString == root } &&
            cls.typeParameters.none { it.nameAsString == root }
        if (simple || group.typeAsString == "List<RegistryObject<Item>>") {
            if (!visibleType("List") || fqn(unit, "List") != JDK_LIST ||
                unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == JDK_LIST } ||
                unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier == "List") }) return false
        }
        if (qualified || group.typeAsString == "$JDK_LIST<RegistryObject<Item>>") {
            if (!visibleType("java") || unit.imports.any { it.isAsterisk || it.name.identifier == "java" }) return false
        }
        val root = if (simple) "List" else "java"
        return cls.fields.none { field -> field.variables.any { it.nameAsString == root } }
    }

    // An owner-qualified field is passive only when the qualifier is
    // the proved declaring type, never a primary that must be evaluated.
    private fun registryRead(value: Expression, ownerName: String?): String? = when {
        value is NameExpr -> value.nameAsString
        value is FieldAccessExpr && ownerName != null &&
            (value.scope as? NameExpr)?.nameAsString == ownerName -> value.nameAsString
        else -> null
    }

    // List.of fixes membership and encounter order. Leave the field and
    // initializer in place, including all original evaluation and null checks.
    // Only accept prior local registrations; the caller also verifies their
    // exact field types, constructor suppliers, register identity and order.
    private fun listMembers(cls: ClassOrInterfaceDeclaration, field: FieldDeclaration,
                            group: VariableDeclarator, ownerName: String?): List<String> {
        val factory = group.initializer.orElse(null) as? MethodCallExpr
        require(field.variables.singleOrNull() === group && field.annotations.isEmpty() &&
            factory != null && factory.nameAsString == "of" && factory.typeArguments.isEmpty &&
            jdkListFactory(cls, group, factory.scope.orElse(null)) && factory.arguments.isNotEmpty()) {
            "Unproved immutable registry list in creative loop"
        }
        val prior = cls.fields.takeWhile { it !== field }.flatMap { it.variables }
        return factory.arguments.map { argument ->
            // A qualified read can legally name a later static field.
            // Still require a prior registration here, not just anywhere.
            val id = registryRead(argument.ungrouped(), ownerName)
            val index = prior.indexOfFirst { it.nameAsString == id }
            val register = prior.getOrNull(index)?.initializer?.orElse(null) as? MethodCallExpr
            val source = register?.scope?.orElse(null) as? NameExpr
            require(id != null && source != null && index > 0 &&
                prior.take(index).any { it.nameAsString == source.nameAsString }) {
                "Creative list requires prior local registry fields"
            }
            id
        }
    }

    private fun modsFor(statement: Statement, event: String, cls: ClassOrInterfaceDeclaration,
                        arrays: MutableList<NameExpr>, ownerName: String?, listOwner: Boolean): List<String> {
        val body = (statement as? BlockStmt)?.statements ?: NodeList(statement)
        // Qualify only by the subscriber type already proved free of
        // shadowing. A value or invocation could observe a different list
        // or perform work even when the selected member is static.
        fun member(value: Expression): String? =
            if (value is NameExpr && value.nameAsString == event) null else registryRead(value, ownerName)
        fun add(callStmt: Statement, symbol: String? = null, immutable: Boolean = false): String {
            val call = (callStmt as? ExpressionStmt)?.expression as? MethodCallExpr
            require(call != null && call.nameAsString == "accept" && call.arguments.size == 1) {
                "Unproved creative event insertion shape"
            }
            val receiver = call.scope.orElse(null)
            val argument = call.arguments.single()
            if (symbol != null) {
                // The loop has a distinct lexical binding. Keep its exact
                // receiver and element checks; a static field is not that element.
                val target = if (immutable) receiver?.ungrouped() else receiver
                val element = if (immutable) argument.ungrouped() else argument
                require(target is NameExpr && target.nameAsString == event &&
                    element is NameExpr) { "Unproved creative event insertion shape" }
                require(element.nameAsString == symbol) { "Non-local creative iteration value" }
                return symbol
            }
            require((receiver?.ungrouped() as? NameExpr)?.nameAsString == event) {
                "Unproved creative event insertion shape"
            }
            return requireNotNull(member(argument.ungrouped())) { "Unproved creative event insertion shape" }
        }
        return body.flatMap { task ->
            val loop = task as? ForEachStmt ?: return@flatMap listOf(add(task))
            val name = requireNotNull(member(loop.iterable.ungrouped())) { "Non-local creative iteration source" }
            val group = cls.fields.flatMap { it.variables }.singleOrNull { it.nameAsString == name }
            val field = group?.parentNode?.orElse(null) as? FieldDeclaration
            val loopBody = (loop.body as? BlockStmt)?.statements?.singleOrNull() ?: loop.body
            val variable = loop.variable.variables.singleOrNull()
            if (group != null && (group.typeAsString == "List<RegistryObject<Item>>" ||
                    group.typeAsString == "$JDK_LIST<RegistryObject<Item>>")) {
                require(listOwner && field != null && field.isStatic && field.isFinal && group.nameAsString != event &&
                    variable != null && (variable.type.isVarType || variable.typeAsString == "RegistryObject<Item>") &&
                    loop.variable.annotations.isEmpty()) { "Unproved immutable registry list in creative loop" }
                add(loopBody, variable.nameAsString, immutable = true)
                return@flatMap listMembers(cls, field, group, ownerName)
            }
            // An array still needs the original single, bare graph read.
            val iterable = requireNotNull(loop.iterable as? NameExpr) { "Non-local creative iteration source" }
            require(group != null && group.typeAsString == "RegistryObject<Item>[]" &&
                field != null && field.isStatic && field.isFinal && !field.isPublic && !field.isProtected &&
                !cls.isInterface) { "Unproved or exposed registry collection in creative loop" }
            arrays.add(iterable)
            val expression = group.initializer.orElse(null)
            val array = when (expression) {
                is ArrayCreationExpr -> expression.initializer.orElse(null)
                is ArrayInitializerExpr -> expression
                else -> null
            }
            require(array != null && variable != null) { "Unproved static creative registry collection" }
            add(loopBody, variable.nameAsString)
            array.values.map { require(it is NameExpr) { "Creative array does not consist of local registry objects" }; it.nameAsString }
        }
    }

    private fun Expression.ungrouped(): Expression {
        var node = this
        while (node is EnclosedExpr) node = node.inner
        return node
    }

    private fun plan(src: Source, all: List<Source>, owned: (String) -> OwnedClass?,
                     arrays: MutableList<NameExpr>, registerByTab: MutableMap<String, VariableDeclarator>,
                     listOwner: Boolean, peerText: Collection<String>): Plan {
        val unit = src.body
        require(unit.imports.any { it.nameAsString == EVENT_FQN && !it.isStatic && !it.isAsterisk } &&
            unit.imports.any { it.nameAsString == MODERN_TAB && !it.isStatic && !it.isAsterisk }) {
            "Unsupported creative import owner in ${src.path}"
        }
        val method = unit.findAll(MethodDeclaration::class.java).singleOrNull { candidate ->
            candidate.parameters.size == 1 && candidate.parameters[0].type.asString() == EVENT
        }
        require(method != null && method.isStatic && method.type.isVoidType &&
            method.annotations.size == 1 && method.annotations.single().nameAsString == "SubscribeEvent") {
            "Only a plain static Forge creative event subscriber is recognized"
        }
        // Item.Properties.tab has no equivalent subscription settings.
        val marker = method.annotations.single()
        require(marker is MarkerAnnotationExpr || (marker is NormalAnnotationExpr && marker.pairs.isEmpty())) {
            "Cannot transfer explicit Forge subscriber options to a static item tab"
        }
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
        require(owner != null && fqn(unit, "Item") == ITEM && fqn(unit, "SubscribeEvent") == SUBSCRIBE &&
            unit.imports.any { it.nameAsString == SUBSCRIBE && !it.isStatic && !it.isAsterisk }) {
            "Unproved Forge subscriber owner"
        }
        // A member type in the subscriber class takes precedence over the
        // import throughout its body. A type in an unrelated body does not.
        require(owner.members.none { it.isTypeDeclaration && it.asTypeDeclaration().nameAsString == "SubscribeEvent" }) {
            "Project declaration shadows the Forge subscriber annotation"
        }
        // A member declaration is visible throughout the class body, even
        // if it comes after this method. Do not consume a project event.
        require(fqn(unit, EVENT) == EVENT_FQN && unit.types.none { it.nameAsString == EVENT } &&
            owner.members.none { it.isTypeDeclaration && it.asTypeDeclaration().nameAsString == EVENT } &&
            owner.typeParameters.none { it.nameAsString == EVENT } && method.typeParameters.none { it.nameAsString == EVENT }) {
            "Unproved creative subscriber parameter owner"
        }
        // These are expression qualifiers. A field can mask even an
        // explicitly imported type. Check both the original condition and
        // the new expression in the argument of the parameterless supplier.
        // An unexamined enclosing or inherited scope is not a negative proof.
        val qualifiers = setOf(
            "CreativeModeTabs", "CreativeModeTab", "DeferredRegister", "ForgeRegistries", "RegistryObject"
        )
        require(owner.parentNode.orElse(null) === unit && !owner.isInterface &&
            owner.extendedTypes.isEmpty() && owner.implementedTypes.isEmpty() &&
            unit.types.none { it.nameAsString in qualifiers } &&
            owner.members.none { it.isTypeDeclaration && it.asTypeDeclaration().nameAsString in qualifiers } &&
            owner.fields.none { decl -> decl.variables.any { it.nameAsString in qualifiers } } &&
            owner.typeParameters.none { it.nameAsString in qualifiers } &&
            method.typeParameters.none { it.nameAsString in qualifiers } &&
            method.parameters.none { it.nameAsString in qualifiers } &&
            unit.imports.none { it.isStatic && (it.isAsterisk || it.name.identifier in qualifiers) } &&
            fqn(unit, "CreativeModeTabs") == MODERN_TAB) {
            "Unproved creative tab qualifier in the subscriber"
        }
        // Adding an import must not redirect another existing simple name.
        if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == OLD_TAB }) {
            require(unit.findAll(SimpleName::class.java).none { it.identifier == "CreativeModeTab" } &&
                unit.findAll(Name::class.java).none { it.identifier == "CreativeModeTab" }) {
                "Unproved creative tab qualifier before importing the native type"
            }
        }
        val subscriber = owner.annotations.singleOrNull { annotation ->
            annotation.nameAsString == "Mod.EventBusSubscriber"
        } as? NormalAnnotationExpr
        require(subscriber != null &&
            subscriber.pairs.map { it.nameAsString }.toSet() == setOf("modid", "bus") &&
            subscriber.pairs.single { it.nameAsString == "bus" }.value.toString() == "Mod.EventBusSubscriber.Bus.MOD" &&
            fqn(unit, "Mod") == MOD &&
            fqn(unit, "DeferredRegister") == "net.minecraftforge.registries.DeferredRegister" &&
            fqn(unit, "ForgeRegistries") == "net.minecraftforge.registries.ForgeRegistries" &&
            fqn(unit, "RegistryObject") == "net.minecraftforge.registries.RegistryObject" &&
            unit.imports.none { it.name.identifier == "CreativeModeTab" && it.nameAsString != OLD_TAB }) {
            "Creative membership is not an unconditional Forge mod-bus subscriber"
        }
        require(all.none { s ->
            s.body.findAll(MethodCallExpr::class.java).any { it.nameAsString == method.nameAsString } ||
                s.body.findAll(MethodReferenceExpr::class.java).any { it.identifier == method.nameAsString }
        }) { "A normal method call references the creative subscriber" }
        val event = method.parameters[0].nameAsString
        // The subscriber is top-level and has no unexamined supertypes.
        // Its single parameter and any class field can mask a type used
        // as an expression qualifier, even a field declared later.
        val ownerName = owner.nameAsString.takeUnless { name ->
            name == event || method.typeParameters.any { it.nameAsString == name } ||
                owner.typeParameters.any { it.nameAsString == name } ||
                owner.members.any { it.isTypeDeclaration && it.asTypeDeclaration().nameAsString == name } ||
                owner.fields.any { field -> field.variables.any { it.nameAsString == name } } ||
                unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier == name) }
        }
        val only = method.body.orElse(null)?.statements?.singleOrNull()
        var branch = only as? IfStmt
        require(branch != null) { "Creative subscriber does not consist of static tab branches" }
        val members = linkedMapOf<String, String>()
        val categories = mutableSetOf<String>()
        while (branch != null) {
            // Ignore grouping only. Keep the original evaluation direction
            // and require both a direct event receiver and the exact tab key.
            val cond = branch.condition.ungrouped() as? BinaryExpr
            val tab = cond?.right?.ungrouped() as? FieldAccessExpr
            val lookup = cond?.left?.ungrouped() as? MethodCallExpr
            val receiver = lookup?.scope?.orElse(null)?.ungrouped() as? NameExpr
            require(cond?.operator == BinaryExpr.Operator.EQUALS && (tab?.scope as? NameExpr)?.nameAsString == "CreativeModeTabs" &&
                lookup?.nameAsString == "getTabKey" && receiver?.nameAsString == event && lookup.arguments.isEmpty()) {
                "Dynamic or unsupported Forge creative branch"
            }
            val tabName = requireNotNull(tab).nameAsString
            val target = requireNotNull(targets[tabName]) { "No reviewed Forge 1.19.2 tab mapping for $tabName" }
            // getTabKey returns the same final key throughout this if/else-if chain.
            require(categories.add(target)) { "Repeated creative tab branch is not a separate membership" }
            val names = modsFor(branch.thenStmt, event, owner, arrays, ownerName, listOwner)
            require(names.isNotEmpty()) { "Empty creative branch" }
            require(names.all { members.put(it, target) == null }) { "Repeated item/category membership is not one native item tab" }
            val next = branch.elseStmt.orElse(null)
            require(next == null || next is IfStmt) { "Dynamic else branch in Forge creative subscriber" }
            branch = next as? IfStmt
        }
        val units = all.map { it.body }
        val actions = members.map { (name, tab) ->
            val field = requireNotNull(owner.fields.flatMap { it.variables }.singleOrNull { it.nameAsString == name }) {
                "Missing local registry field $name"
            }
            val decl = owner.fields.single { field in it.variables }
            val register = field.initializer.orElse(null) as? MethodCallExpr
            val registry = register?.scope?.orElse(null) as? NameExpr
            val registryField = requireNotNull(owner.fields.flatMap { it.variables }.singleOrNull {
                it.nameAsString == registry?.nameAsString
            }) { "Unproved local deferred register for $name" }
            val holder = registryField.parentNode.orElse(null) as? FieldDeclaration
            val registryFactory = registryField.initializer.orElse(null) as? MethodCallExpr
            require(field.type.asString() == "RegistryObject<Item>" && decl.isStatic && decl.isFinal &&
                registry != null && registryField.type.asString() == "DeferredRegister<Item>" &&
                holder != null && holder.isStatic && holder.isFinal &&
                registryFactory?.nameAsString == "create" && registryFactory.scope.orElse(null)?.toString() == "DeferredRegister" &&
                registryFactory.arguments.firstOrNull()?.toString() == "ForgeRegistries.ITEMS" &&
                register.nameAsString == "register" && register.arguments.size == 2 && register.arguments[0] is StringLiteralExpr) {
                "Unproved item registration $name"
            }
            require(registerByTab.getOrPut(tab) { registryField } === registryField) {
                "Cannot prove creative order across separate deferred registers"
            }
            val supplier = register.arguments[1] as? LambdaExpr
            val creation = (supplier?.body as? ExpressionStmt)?.expression as? ObjectCreationExpr
            val argument = creation?.arguments?.firstOrNull()
            require(supplier != null && supplier.parameters.isEmpty() && creation != null &&
                !creation.anonymousClassBody.isPresent && argument != null && knownFresh(argument, owner)) {
                "Unproved fresh item properties for $name"
            }
            require(bindsTopLevel(unit, owner, creation, units, peerText)) { "Unproved creative item constructor owner" }
            checkConstructor(unit, creation.type.nameWithScope, creation.arguments.size, owned, units, peerText)
            val line = argument.begin.orElseThrow().line
            Triple(creation, tab, Change(src.path, line, "Preserve $name in its native creative category",
                argument.toString(), "$argument.tab(CreativeModeTab.$tab)", Confidence.HIGH, "forge1192-native-creative-member"))
        }
        // Native 1.19.2 collection traverses registry order. Only transfer the
        // group when its original explicit order agrees with field registration order.
        val declarationOrder = owner.fields.flatMap { field -> field.variables.map { it.nameAsString } }
        require(members.entries.groupBy({ it.value }, { it.key }).values.all { group -> declarationOrder.filter(group::contains) == group }) {
            "Original creative registration order differs from native registry order"
        }
        LexicalPreservingPrinter.setup(unit)
        for ((creation, tab, _) in actions) {
            val arg = creation.arguments[0]
            creation.arguments[0] = MethodCallExpr(arg.clone(), "tab", NodeList(FieldAccessExpr(NameExpr("CreativeModeTab"), tab)))
        }
        val removal = Change(src.path, method.begin.orElseThrow().line, "Consume migrated static creative subscriber", method.toString(), "",
            Confidence.HIGH, "forge1192-native-creative-subscriber")
        method.remove()
        // A type use need not contain a dot (for instance a field or a type
        // argument). Never drop the source import or leave a fully qualified
        // use of a class that the target does not provide.
        require(unit.findAll(ClassOrInterfaceType::class.java).none { needsImportedType(it, MODERN_TAB) }) {
            "Residual source creative tab type"
        }
        val imports = unit.imports.filter { it.nameAsString == EVENT_FQN || it.nameAsString == MODERN_TAB }
        imports.forEach { it.remove() }
        if (unit.imports.none { it.nameAsString == OLD_TAB }) unit.addImport(OLD_TAB)
        require(unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == OLD_TAB }) {
            "Unproved creative tab qualifier after adding the native import"
        }
        // SubscribeEvent is also an annotation interface. Its simple name may
        // still be used as a Java type after the subscriber has been removed.
        val usesMarker = unit.findAll(AnnotationExpr::class.java).any { it.nameAsString == "SubscribeEvent" } ||
            unit.findAll(ClassOrInterfaceType::class.java).any { it.scope.isEmpty && it.nameAsString == "SubscribeEvent" }
        if (!usesMarker) {
            unit.imports.filter { it.nameAsString == "net.minecraftforge.eventbus.api.SubscribeEvent" }.forEach { it.remove() }
        }
        val output = LexicalPreservingPrinter.print(unit)
        val rewritten = parse(output)
        require(!hasEventUse(rewritten) && !hasModernTabAccess(rewritten)) { "Residual unported creative event" }
        return Plan(src, actions.map { it.third } + removal, output)
    }

    // Check identifiers in the actual output, not comments, text literals
    // or longer names. Retain the refusal for unproved expression owners.
    private fun hasEventUse(unit: CompilationUnit): Boolean {
        if (unit.findAll(Name::class.java).any { it.identifier == EVENT }) return true
        return unit.findAll(SimpleName::class.java).any { name ->
            if (name.identifier != EVENT) return@any false
            when (val owner = name.parentNode.orElse(null)) {
                is TypeDeclaration<*> -> owner.name !== name
                is ClassOrInterfaceType -> needsImportedType(owner, EVENT_FQN)
                else -> true
            }
        }
    }

    // The source tab registry has no target class. Look for actual expression
    // scopes and imports, independent of whitespace, comments and literals.
    private fun hasModernTabAccess(unit: CompilationUnit): Boolean {
        val name = MODERN_TAB.substringAfterLast('.')
        // Static imports and qualified annotation names use Name, while
        // field and method qualifiers are expressions.
        if (unit.findAll(Name::class.java).any { it.identifier == name && it.parentNode.orElse(null) is Name }) {
            return true
        }
        fun unproved(scope: Expression?): Boolean = when (val qualifier = scope?.ungrouped()) {
            is NameExpr -> qualifier.nameAsString == name && needsLexicalType(qualifier, name)
            is FieldAccessExpr -> qualifier.nameAsString == name
            else -> false
        }
        return unit.findAll(FieldAccessExpr::class.java).any { unproved(it.scope) } ||
            unit.findAll(MethodCallExpr::class.java).any { unproved(it.scope.orElse(null)) } ||
            unit.findAll(MethodReferenceExpr::class.java).any { unproved(it.scope) }
    }

    // The explicit import was proved before planning. Keep unrelated
    // qualified types and names bound by a lexical declaration.
    private fun needsImportedType(type: ClassOrInterfaceType, imported: String): Boolean {
        val name = type.nameAsString
        if (name != imported.substringAfterLast('.')) return false
        if (type.scope.isPresent) return type.nameWithScope == imported

        return needsLexicalType(type, name)
    }

    private fun needsLexicalType(use: Node, name: String): Boolean {
        var child: Node = use
        while (true) {
            val parent = child.parentNode.orElse(null) ?: return true
            if (parent is NodeWithTypeParameters<*> && child !is AnnotationExpr &&
                parent.typeParameters.any { it.nameAsString == name }) return false
            // A member type shadows an import inside the body, not in the
            // enclosing class's own extends/implements clauses.
            val members = when (parent) {
                is TypeDeclaration<*> -> parent.members
                is ObjectCreationExpr -> parent.anonymousClassBody.orElse(null)
                is EnumConstantDeclaration -> parent.classBody
                else -> null
            }
            if (members != null && members.any { it === child } &&
                members.any { it.isTypeDeclaration && it.asTypeDeclaration().nameAsString == name }) return false
            if (parent is BlockStmt) {
                for (statement in parent.statements) {
                    if (statement === child) break
                    if (statement is LocalClassDeclarationStmt && statement.classDeclaration.nameAsString == name) return false
                    if (statement is LocalRecordDeclarationStmt && statement.recordDeclaration.nameAsString == name) return false
                }
            }
            child = parent
        }
    }
}

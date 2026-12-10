package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.nio.file.Path

/**
 * Per-stack item description ids (lead decision 1). 1.21.1 `ItemStack#getDescriptionId()` returned
 * `getItem().getDescriptionId(this)` (1.21.1 `ItemStack.java:644`), a virtual `Item#getDescriptionId(ItemStack)`
 * (`Item.java:251`, default `this.getDescriptionId()`) overridden per stack by vanilla `CompassItem:75` (lodestone),
 * `PotionItem:137` and `TippedArrowItem:31` (potion name), `ShieldItem:25` (base color), and by mod items; 1.21.1
 * `Item#getName(ItemStack)` (`Item.java:299`) named a stack `translatable(getDescriptionId(stack))`, after
 * `ItemStack#getHoverName` (`ItemStack.java:731`) preferred an explicit `item_name`. 26.1.2 keeps only the final
 * `Item#getDescriptionId()` (`Item.java:350`) and names a stack through `Item#getName(ItemStack)` (`:354`, the
 * `item_name` component every item now carries).
 *
 * The generated `LegacyItemDescriptions` answers as the 1.21.1 dispatch: the project's own overrides first (their
 * topmost declarations, now plain methods; deeper project overrides still override them), then the four vanilla
 * per-stack ids in 26.1.2 components (vanilla class hierarchies are unchanged), then the item's id. Every class with a
 * topmost override also names its stacks as 1.21.1 did through a generated `getName(ItemStack)`, unless it already
 * declares its own name. `super.getDescriptionId(stack)` reaching the platform becomes the vanilla answer for `this`,
 * and calls bound to the platform method go through the dispatch. 26.1.2-native items cannot override per stack.
 * An override the dispatch cannot name (anonymous, local or inaccessible class), a name it cannot prove (a platform
 * superclass or project ancestor with its own name, a `super.getName` reaching 26.1.2's component name, or a project
 * that names `item_name` itself) and a bound method reference fail closed. A method reference keeps the overload its
 * functional target binds: `Item::getDescriptionId` as a one-parameter function is the unchanged no-arg id.
 */
internal class Neo2612ItemDescriptions(private val units: List<CompilationUnit>) {
    private class Root(val declaration: ClassOrInterfaceDeclaration, val qualified: String, val method: MethodDeclaration, val names: Boolean)

    private var roots: List<Root>? = null
    private val used = mutableSetOf<Path>()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        val roots = roots(types)
        val helper = "${pkg(project)}.LegacyItemDescriptions"
        for (root in roots.filter { root -> unit.findAll(ClassOrInterfaceDeclaration::class.java).any { it === root.declaration } }) {
            used.add(key(project))
            // The topmost override no longer overrides anything in 26.1.2: it stays a plain method the dispatch calls.
            actions += root.method to { root.method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" } }
            if (root.names) actions += root.declaration to {
                val name = MethodDeclaration(NodeList(Modifier.publicModifier()), StaticJavaParser.parseType(COMPONENT), "getName")
                    .addParameter(StaticJavaParser.parseType(ITEM_STACK), "modporterStack")
                name.addMarkerAnnotation("Override")
                name.setBody(StaticJavaParser.parseBlock("{ return $helper.name(this, modporterStack); }"))
                root.declaration.addMember(name)
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getDescriptionId" || call.arguments.size > 1) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType()
            if (call.arguments.isEmpty()) {
                if (owner.qualifiedName != ITEM_STACK) continue
                val scope = call.scope.orElse(null)
                require(scope != null && scope !is SuperExpr) { "ItemStack#getDescriptionId() needs an explicit receiver to be transported: $call" }
                used.add(key(project))
                actions += call to { staticCall(call, helper, "getDescriptionId", null) }
                continue
            }
            if (!isA(owner, ITEM) || !platform(owner.qualifiedName) || parameter(resolved) != ITEM_STACK) continue
            used.add(key(project))
            val scope = call.scope.orElse(null)
            if (scope is SuperExpr) {
                val enclosing = enclosingClass(call)
                require(scope.typeName.isEmpty && enclosing != null) {
                    "super.getDescriptionId(ItemStack) outside its own class body needs explicit transport: $call"
                }
                actions += call to { staticCall(call, helper, "vanilla", ThisExpr(), replaceScope = true) }
            } else {
                val implicit = if (scope == null) {
                    val enclosing = enclosingClass(call)
                    require(enclosing != null && runCatching { isA(enclosing.resolve(), ITEM) }.getOrDefault(false)) {
                        "An implicit Item#getDescriptionId(ItemStack) receiver outside its own item class needs explicit transport: $call"
                    }
                    ThisExpr()
                } else null
                actions += call to { staticCall(call, helper, "describe", implicit) }
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "getDescriptionId" }) {
            val resolved = runCatching { reference.resolve() }.getOrNull() ?: continue
            val owner = resolved.declaringType()
            val stackForm = owner.qualifiedName == ITEM_STACK && resolved.numberOfParams == 0
            // 1.21.1 Item declares getDescriptionId() and getDescriptionId(ItemStack). A reference binds the overload whose
            // parameters are the target functional method's, after the receiver for an unbound `Type::getDescriptionId`
            // (JLS 15.13.1), which the solver's own choice does not always follow. The no-arg form is still the final
            // 26.1.2 Item#getDescriptionId() (Item.java:350) and stays as it is.
            val itemForm = if (isA(owner, ITEM) && platform(owner.qualifiedName)) {
                val arity = requireNotNull(functionalArity(reference, types)) {
                    "Cannot tell which Item#getDescriptionId overload this method reference binds: $reference"
                }
                when (arity - if (reference.scope is TypeExpr) 1 else 0) {
                    0 -> false
                    1 -> true
                    else -> throw IllegalArgumentException("Item#getDescriptionId method reference with a $arity-parameter functional target: $reference")
                }
            } else false
            if (!stackForm && !itemForm) continue
            val typeScope = reference.scope is TypeExpr
            require(typeScope) { "A bound method reference to the per-stack description id needs explicit transport: $reference" }
            used.add(key(project))
            // The lexical printer does not observe a method reference's scope; the planned reference replaces it whole.
            actions += reference to {
                val replacement = StaticJavaParser.parseExpression<Expression>("$helper::${if (stackForm) "getDescriptionId" else "describe"}")
                com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(replacement)
                reference.replace(replacement)
            }
        }
    }

    fun generated(project: Path): Map<Path, String> {
        if (key(project) !in used) return emptyMap()
        val pkg = pkg(project)
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemDescriptions.java.template"))
            .bufferedReader().use { it.readText() }
        val newline = if (template.contains("\r\n")) "\r\n" else "\n"
        val dispatch = roots.orEmpty().joinToString("") { root ->
            "        if (item instanceof ${root.qualified} described) {$newline            return described.getDescriptionId(stack);$newline        }$newline"
        }
        val text = template.replace("@PACKAGE@", pkg).replace(Regex("@PROJECT_DISPATCH@\\r?\\n"), Regex.escapeReplacement(dispatch))
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemDescriptions.java") to text)
    }

    /** The project's topmost declarations of `getDescriptionId(ItemStack)` in item classes. */
    private fun roots(types: TypeSolver): List<Root> = roots ?: run {
        val declarations = units.flatMap { unit -> unit.findAll(MethodDeclaration::class.java) }.filter { method ->
            method.nameAsString == "getDescriptionId" && method.parameters.size == 1 && !method.isStatic
        }.mapNotNull { method ->
            val resolved = runCatching { method.resolve() }.getOrNull() ?: return@mapNotNull null
            if (parameter(resolved) != ITEM_STACK) return@mapNotNull null
            val owner = runCatching { resolved.declaringType() }.getOrNull()
            val holder = method.parentNode.orElse(null)
            require(holder is ClassOrInterfaceDeclaration && !holder.isLocalClassDeclaration) {
                "An anonymous or local item override of Item#getDescriptionId(ItemStack) cannot join the 1.21.1 description dispatch: $method"
            }
            if (owner == null || !isA(owner, ITEM)) return@mapNotNull null
            Triple(holder, owner, method)
        }
        val declaring = declarations.map { it.second.qualifiedName }.toSet()
        val mentionsItemName = units.any { unit ->
            unit.findAll(NameExpr::class.java).any { it.nameAsString == "ITEM_NAME" } || unit.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "ITEM_NAME" }
        }
        declarations.filter { (_, owner, _) -> owner.allAncestors.none { it.qualifiedName in declaring } }.map { (declaration, owner, method) ->
            require(accessible(declaration)) {
                "Item class ${owner.qualifiedName} overrides Item#getDescriptionId(ItemStack) but is not public, so the generated description dispatch cannot name it"
            }
            val ownName = declaration.methods.firstOrNull { it.nameAsString == "getName" && it.parameters.size == 1 &&
                runCatching { parameter(it.resolve()) == ITEM_STACK }.getOrDefault(false) }
            val inherited = owner.allMethods.filter { it.name == "getName" && it.declaration.numberOfParams == 1 &&
                runCatching { it.declaration.getParam(0).type.erasure().describe() == ITEM_STACK }.getOrDefault(false) }
                .map { it.declaringType().qualifiedName }.filter { it != owner.qualifiedName }
            if (ownName != null) {
                require(ownName.findAll(MethodCallExpr::class.java).none { it.nameAsString == "getName" && it.scope.map { scope -> scope is SuperExpr }.orElse(false) }) {
                    "${owner.qualifiedName}#getName(ItemStack) calls super.getName, which 26.1.2 answers from the item_name component instead of the 1.21.1 per-stack description"
                }
            } else {
                require(inherited.all { it == ITEM }) {
                    "${owner.qualifiedName} overrides Item#getDescriptionId(ItemStack) and inherits its stack name from ${inherited.first { it != ITEM }}, " +
                        "whose 1.21.1 name needs explicit transport"
                }
                require(!mentionsItemName) {
                    "${owner.qualifiedName} overrides Item#getDescriptionId(ItemStack), and the project names item_name, so its 1.21.1 prototype item_name " +
                        "(which 1.21.1 preferred over the per-stack description) cannot be told from 26.1.2's default"
                }
            }
            Root(declaration, owner.qualifiedName, method, names = ownName == null)
        }.also { roots = it }
    }

    /** A public top-level class, or a public static nested class of such classes, named from the helper package. */
    private fun accessible(declaration: ClassOrInterfaceDeclaration): Boolean {
        var current: Node? = declaration
        while (current != null) {
            if (current is TypeDeclaration<*>) {
                if (!current.isPublic) return false
                if (current !== declaration || current.isNestedType) {
                    if (current.isNestedType && current is ClassOrInterfaceDeclaration && !current.isStatic && !current.isInterface) return false
                }
            }
            if (current is ObjectCreationExpr) return false
            current = current.parentNode.orElse(null)
        }
        return true
    }

    /** `recv.m(args)` (or `super.m(args)`, or `m(args)` with [implicit] as receiver) becomes `helper.name(recv, args)`. */
    private fun staticCall(call: MethodCallExpr, helper: String, name: String, implicit: Expression?, replaceScope: Boolean = false) {
        val receiver = if (replaceScope) implicit!! else call.scope.orElse(null) ?: implicit ?: throw IllegalStateException("No receiver for $call")
        call.setScope(StaticJavaParser.parseExpression(helper))
        call.setName(name)
        call.arguments.add(0, receiver)
    }

    private fun enclosingClass(node: Node): ClassOrInterfaceDeclaration? {
        var current = node.parentNode.orElse(null)
        while (current != null) {
            if (current is ObjectCreationExpr && current.anonymousClassBody.isPresent) return null
            if (current is ClassOrInterfaceDeclaration) return current.takeUnless { it.isLocalClassDeclaration }
            if (current is TypeDeclaration<*>) return null
            current = current.parentNode.orElse(null)
        }
        return null
    }

    /**
     * The parameter count of the functional method [reference] is converted to: from the reference's own type, else from
     * the parameter it is passed to, where every method of the called name and argument count must agree (null otherwise).
     */
    private fun functionalArity(reference: MethodReferenceExpr, types: TypeSolver): Int? {
        fun arity(type: com.github.javaparser.resolution.types.ResolvedType?): Int? = type?.let {
            runCatching { com.github.javaparser.resolution.logic.FunctionalInterfaceLogic.getFunctionalMethod(it).map { method -> method.paramTypes.size }.orElse(null) }.getOrNull()
        }
        arity(runCatching { reference.calculateResolvedType() }.getOrNull())?.let { return it }
        val call = reference.parentNode.orElse(null) as? MethodCallExpr ?: return null
        val index = call.arguments.indexOfFirst { it === reference }
        if (index < 0) return null
        runCatching { Neo2612Resolution.method(call, types) }.getOrNull()?.let { method ->
            return if (index < method.numberOfParams) arity(method.getParam(index).type) else null
        }
        val scope = call.scope.orElse(null)
        val receiver = (if (scope != null) runCatching { scope.calculateResolvedType().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()
            else enclosingClass(call)?.let { runCatching { it.resolve() }.getOrNull() }) ?: return null
        val arities = runCatching { receiver.allMethods.map { it.declaration }.filter { it.name == call.nameAsString && it.numberOfParams == call.arguments.size } }
            .getOrNull().orEmpty().mapNotNull { method -> arity(runCatching { method.getParam(index).type }.getOrNull()) }.distinct()
        return arities.singleOrNull()
    }

    private fun parameter(method: ResolvedMethodDeclaration): String? =
        if (method.numberOfParams != 1) null else runCatching { method.getParam(0).type.erasure().describe() }.getOrNull()

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    private fun platform(name: String) = name.startsWith("net.minecraft.") || name.startsWith("net.neoforged.")

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    private fun pkg(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Item descriptions need a literal owning mod_id or rootProject.name" }
        return "com.modporter.generated.$owner.v2612.world"
    }

    private companion object {
        const val ITEM = "net.minecraft.world.item.Item"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val COMPONENT = "net.minecraft.network.chat.Component"
    }
}

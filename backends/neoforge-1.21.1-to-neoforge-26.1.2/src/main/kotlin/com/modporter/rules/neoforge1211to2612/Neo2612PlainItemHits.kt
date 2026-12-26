package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.VoidType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Transports source-owned, constant-true 1.21.1 Item#hurtEnemy callbacks on a direct Item subclass.
 *
 * The authored boolean method is renamed in place and a target void override delegates to it, so its body, call nodes,
 * receiver/argument order and comments survive. The wrapper activates only the frame whose exact ItemStack and initial Item
 * identities match the current ItemStack#hurtEnemy invocation.
 * A shared expression-value Mixin uses that frame to restore the old true/stat branch after the callback, including when the
 * callback broke the last stack item and target ItemStack#getComponents therefore became empty. Both old and target Player
 * paths retain their nonempty-stack guard, so that breaking hit still skips postHurtEnemy. Direct calls whose
 * old boolean is consumed follow the retained helper; unresolved or Item-typed consumed dispatch refuses before mutation.
 *
 * Source evidence:
 *  - NeoForge 21.1.230 Item.java sha256 c4f2c7b6a36a100a2354f6c3024036b4a7608af69cf64473d1acba8bed766b56:
 *    Item#hurtEnemy returns false and Item#postHurtEnemy is empty.
 *  - NeoForge 21.1.230 ItemStack.java sha256 ace64c8407e32e63183fca7ba7dff2523f3b01f300857c877ce8f2cb30ca9b6b:
 *    a true callback awards ITEM_USED and returns true; the Player path separately keeps its nonempty-stack post guard.
 *  - Minecraft 26.1.2.126 ItemStack.java sha256 15d4b428b48d6a84f0b14683a23f23c5c0adc2dee4638cd1d857c05e7a38c98c:
 *    the void callback runs before has(WEAPON); empty stacks expose DataComponentMap.EMPTY, so component-only recovery loses
 *    the last-durability true branch. The mixin is bound to that one has(DataComponentType) expression in hurtEnemy.
 */
internal class Neo2612PlainItemHits(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver,
    mixins: Neo2612GeneratedMixins,
    private val hitTransport: Neo2612ItemHitTransport = Neo2612ItemHitTransport(project, mixins)
) {
    private data class Callers(
        val calls: List<MethodCallExpr>,
        val references: List<MethodReferenceExpr>
    )

    private data class Plan(
        val owner: ClassOrInterfaceDeclaration,
        val method: MethodDeclaration,
        val legacyName: String,
        val directCalls: List<MethodCallExpr>,
        val directReferences: List<MethodReferenceExpr>
    )

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val plans = mutableListOf<Plan>()
    private val sourceTypes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
    private val sourceMethods = units.flatMap { it.findAll(MethodDeclaration::class.java) }
    init {
        for (method in sourceMethods.filter { it.nameAsString == "hurtEnemy" && it.parameters.size == 3 && !it.isStatic }) {
            val resolved = resolve(method)
            if (parameters(resolved) != HIT_PARAMETERS || resolved.returnType.describe() != "boolean") continue
            val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            if (!isPlainItemHierarchy(owner)) continue // Tool callbacks remain owned by Neo2612ItemRecipeContracts.

            require(named(owner) && !owner.isInterface && !owner.isAbstract) {
                "Plain Item hurtEnemy needs a named concrete non-local class owner: ${method.declarationAsString}"
            }
            require(!Neo2612EntityRendering.isMixinUnit(owner.findCompilationUnit().orElseThrow())) {
                "Mixin Item#hurtEnemy callbacks need target-body proof: ${method.declarationAsString}"
            }
            require(!method.isPrivate && !method.isAbstract && !method.isNative && method.isPublic && method.body.isPresent &&
                method.type.isPrimitiveType && method.type.asPrimitiveType().type == com.github.javaparser.ast.type.PrimitiveType.Primitive.BOOLEAN &&
                method.typeParameters.isEmpty() && method.thrownExceptions.isEmpty() && !method.receiverParameter.isPresent) {
                "Plain Item hurtEnemy supports a concrete public boolean override without type parameters, receiver or throws clause: ${method.declarationAsString}"
            }

            val qualified = owner.fullyQualifiedName.orElseThrow {
                IllegalArgumentException("Plain Item hurtEnemy owner has no qualified source name: ${owner.nameAsString}")
            }
            require(sourceTypes.none { it !== owner && isA(it, qualified) }) {
                "Plain Item hurtEnemy owner has a project descendant whose inherited/overridden boolean result needs separate proof: $qualified"
            }

            val returns = method.findAll(ReturnStmt::class.java).filter { owned(it, method) }
            require(returns.isNotEmpty() && returns.all {
                it.expression.orElse(null) is BooleanLiteralExpr && it.expression.get().asBooleanLiteralExpr().value
            }) {
                "Plain Item hurtEnemy must report constant true on every source return; veto or computed callbacks need a bounded native bridge: $qualified#hurtEnemy"
            }

            val legacyName = freshMethodName(owner, "modporter\$legacyHurtEnemy")
            val callers = callers(qualified)
            val plan = Plan(owner, method, legacyName, callers.calls, callers.references)
            plans += plan
            add(owner.findCompilationUnit().orElseThrow()) { transport(plan) }
        }

        if (plans.isNotEmpty()) hitTransport.request()
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun lateActions(@Suppress("UNUSED_PARAMETER") unit: CompilationUnit): List<() -> Unit> = emptyList()
    fun names(): Set<String> = plans.mapTo(sortedSetOf()) { it.legacyName }

    fun generated(): Map<Path, String> = hitTransport.generated()

    fun notes(): List<ReportNote> = if (plans.isEmpty()) emptyList() else listOf(
        ReportNote(
            "Plain Item hit callbacks",
            "${plans.size} direct Item callback(s) retain their authored constant-true boolean body under a collision-safe source name; " +
                "a target void override activates the shared exact-ItemStack and initial-Item hit frame before that body. Direct boolean " +
                "callers follow the helper; consumed Item-typed dispatch and method references refuse."
        )
    )

    private fun transport(plan: Plan) {
        val body = plan.method.body.orElseThrow()
        val originalCalls = body.findAll(MethodCallExpr::class.java).toList()
        plan.directCalls.forEach { it.setName(plan.legacyName) }
        plan.directReferences.forEach { it.setIdentifier(plan.legacyName) }
        plan.method.annotations.filter { it.nameAsString.substringAfterLast('.') == "Override" }.toList().forEach { it.remove() }
        plan.method.setName(plan.legacyName)

        val statements = NodeList<Statement>()
        statements.add(hitTransport.activation(plan.method.getParameter(0).nameAsString))
        statements.add(ExpressionStmt(
            MethodCallExpr(ThisExpr(), plan.legacyName, NodeList(plan.method.parameters.map { NameExpr(it.nameAsString) }))
        ))
        val wrapper = MethodDeclaration()
            .setPublic(true)
            .setType(VoidType())
            .setName("hurtEnemy")
            .setParameters(NodeList(plan.method.parameters.map { it.clone() }))
            .setBody(BlockStmt(statements))
        wrapper.addMarkerAnnotation("Override")
        val index = plan.owner.members.indexOf(plan.method)
        check(index >= 0)
        plan.owner.members.add(index + 1, wrapper)
        check(plan.method.body.orElseThrow() === body)
        check(originalCalls.all { call -> body.findAll(MethodCallExpr::class.java).any { it === call } })
    }

    /**
     * Source-binds every old three-argument hit use before any declaration is renamed. Direct owner calls and references
     * follow the retained boolean helper. A consumed Item-typed call or any Item-typed method reference can dispatch to
     * this owner at runtime, so it refuses. Unresolved syntax also refuses rather than silently becoming a target void use.
     */
    private fun callers(qualified: String): Callers {
        val calls = mutableListOf<MethodCallExpr>()
        for (call in units.flatMap { it.findAll(MethodCallExpr::class.java) }
            .filter { it.nameAsString == "hurtEnemy" && it.arguments.size == 3 }) {
            val target = try {
                Neo2612Resolution.method(call, types)
            } catch (failure: Exception) {
                throw IllegalArgumentException("Cannot source-bind possible three-argument hurtEnemy call: $call", failure)
            }
            if (parameters(target) != HIT_PARAMETERS || target.returnType.describe() != "boolean") continue
            when (target.declaringType().qualifiedName) {
                qualified -> calls += call
                ITEM -> require(call.parentNode.orElse(null) is ExpressionStmt) {
                    "Consumed Item-typed hurtEnemy call can dispatch to $qualified and cannot become target void: $call"
                }
            }
        }

        val references = mutableListOf<MethodReferenceExpr>()
        for (reference in units.flatMap { it.findAll(MethodReferenceExpr::class.java) }
            .filter { it.identifier == "hurtEnemy" }) {
            val target = try {
                reference.resolve()
            } catch (failure: Exception) {
                throw IllegalArgumentException("Cannot source-bind possible hurtEnemy method reference: $reference", failure)
            }
            if (parameters(target) != HIT_PARAMETERS || target.returnType.describe() != "boolean") continue
            when (target.declaringType().qualifiedName) {
                qualified -> references += reference
                ITEM -> throw IllegalArgumentException(
                    "Item-typed hurtEnemy method reference can dispatch to $qualified and cannot target the target void method: $reference"
                )
            }
        }
        return Callers(calls, references)
    }

    private fun resolve(method: MethodDeclaration): ResolvedMethodDeclaration = try {
        method.resolve()
    } catch (failure: Exception) {
        throw IllegalArgumentException("Cannot classify three-argument hurtEnemy declaration: ${method.declarationAsString}", failure)
    }

    private fun parameters(method: ResolvedMethodDeclaration): List<String> =
        (0 until method.numberOfParams).map { method.getParam(it).type.erasure().describe() }

    private fun directParent(owner: ClassOrInterfaceDeclaration): String? {
        val extended = owner.extendedTypes.singleOrNull() ?: return null
        return try {
            extended.resolve().asReferenceType().qualifiedName
        } catch (failure: Exception) {
            throw IllegalArgumentException("Cannot classify direct parent of possible plain Item hit owner ${owner.nameAsString}", failure)
        }
    }

    /** True when every ancestor up to vanilla Item (source-owned or non-tool platform/library) does not declare its own hit callback. */
    private fun isPlainItemHierarchy(owner: ClassOrInterfaceDeclaration): Boolean {
        var current = owner
        val seen = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
        while (seen.add(current)) {
            val parent = directParent(current) ?: return false
            if (parent == ITEM) return true
            val parentDecl = sourceTypes.singleOrNull { it.fullyQualifiedName.orElse(null) == parent }
            if (parentDecl == null) {
                var external = current.extendedTypes.single().resolve().asReferenceType().typeDeclaration.orElse(null)
                    as? com.github.javaparser.resolution.declarations.ResolvedClassDeclaration
                while (external != null) {
                    val qn = external.qualifiedName
                    if (qn == ITEM) return true
                    if (qn in TOOL_ITEM_ANCESTORS) return false
                    if (external.declaredMethods.any { (it.name == "hurtEnemy" || it.name == "postHurtEnemy") && it.numberOfParams == 3 && !it.isStatic }) {
                        return false
                    }
                    external = external.superClass.orElse(null)?.typeDeclaration?.orElse(null)
                        as? com.github.javaparser.resolution.declarations.ResolvedClassDeclaration
                }
                return false
            }
            if (parentDecl.methods.any { (it.nameAsString == "hurtEnemy" || it.nameAsString == "postHurtEnemy") && it.parameters.size == 3 && !it.isStatic }) {
                return false
            }
            current = parentDecl
        }
        return false
    }

    private fun isA(declaration: ClassOrInterfaceDeclaration, qualified: String): Boolean = try {
        val resolved = declaration.resolve()
        resolved.qualifiedName == qualified || resolved.allAncestors.any { it.qualifiedName == qualified }
    } catch (failure: Exception) {
        throw IllegalArgumentException(
            "Cannot classify possible project descendant ${declaration.nameAsString} of $qualified",
            failure
        )
    }

    private fun freshMethodName(owner: ClassOrInterfaceDeclaration, base: String): String {
        val inherited = try {
            owner.resolve().allMethods.map { it.name }
        } catch (failure: Exception) {
            throw IllegalArgumentException("Cannot prove a collision-free legacy hit name for ${owner.nameAsString}", failure)
        }
        val used = owner.findAll(SimpleName::class.java).map { it.identifier }.toSet() + inherited
        if (base !in used) return base
        var suffix = 2
        while ("$base$suffix" in used) suffix++
        return "$base$suffix"
    }

    private fun owned(node: Node, method: MethodDeclaration): Boolean {
        var current: Node? = node.parentNode.orElse(null)
        while (current != null && current !== method) {
            if (current is MethodDeclaration || current is TypeDeclaration<*> ||
                current is ObjectCreationExpr && current.anonymousClassBody.isPresent) return false
            current = current.parentNode.orElse(null)
        }
        return current === method
    }

    private fun named(owner: ClassOrInterfaceDeclaration): Boolean {
        if (owner.isLocalClassDeclaration) return false
        var current: Node? = owner.parentNode.orElse(null)
        while (current != null) {
            if (current is ObjectCreationExpr && current.anonymousClassBody.isPresent) return false
            current = current.parentNode.orElse(null)
        }
        return true
    }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    private companion object {
        const val ITEM = "net.minecraft.world.item.Item"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        val HIT_PARAMETERS = listOf(ITEM_STACK, LIVING_ENTITY, LIVING_ENTITY)
        val TOOL_ITEM_ANCESTORS = setOf(
            "net.minecraft.world.item.TieredItem",
            "net.minecraft.world.item.SwordItem",
            "net.minecraft.world.item.DiggerItem",
            "net.minecraft.world.item.AxeItem",
            "net.minecraft.world.item.PickaxeItem",
            "net.minecraft.world.item.ShovelItem",
            "net.minecraft.world.item.HoeItem"
        )
    }
}

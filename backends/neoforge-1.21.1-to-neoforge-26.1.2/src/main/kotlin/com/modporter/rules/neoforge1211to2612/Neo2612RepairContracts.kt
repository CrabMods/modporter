package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.declarations.ResolvedClassDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.nio.file.Path

/**
 * Transport 1.21.1 `Item#isValidRepairItem(stack, repair)` overrides.
 *
 * 1.21.1 AnvilMenu (137) asked `item.isValidRepairItem(stack, addition)` (Item 323: false) and nothing else called it;
 * 26.1.2 AnvilMenu#createResultInternal (163) asks `input.isValidRepairItem(addition)`, which only reads the REPAIRABLE
 * component (ItemStack 1210-1212, Repairable 22-24: `addition.is(items)`); the only other 26.1.2 caller is wolf body
 * armour repair (Wolf 465), which 1.21.1 decided by the armadillo material instead (Wolf 454).
 *
 * A material predicate without overriding subclasses becomes the REPAIRABLE component its constructors set: a tag test
 * (`return repair.is(TAG)`) or the tier's repair ingredient. Every other predicate stays a method that a generated
 * mixin at the AnvilMenu call consults for project items (LegacyRepairPredicates), so neither the wolf path nor any
 * other item changes; `super.isValidRepairItem` reads the 1.21.1 superclass answer: Item false, TieredItem the tier's
 * repair material (TieredItem 21-23), ShieldItem planks (ShieldItem 53-55).
 */
internal class Neo2612RepairContracts(private val project: Path, private val units: List<CompilationUnit>,
                                      private val mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins()) {
    private val helperPackage by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.items" }
    private val sourceTypes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        .mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet()
    /** Project classes whose predicate the anvil consults through the generated helper. */
    private val dispatched = sortedSetOf<String>()

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val componentTests = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>())
        for (method in unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString == "isValidRepairItem" && it.parameters.size == 2 }) {
            val resolved = method.resolve()
            if (resolved.declaringType().allAncestors.none { it.qualifiedName == ITEM }) continue
            if (method.parameters.any { it.type.resolve().describe() != ITEM_STACK }) continue
            val type = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
            val owner = resolved.declaringType().qualifiedName
            val value = (method.body.orElseThrow().statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
            val inherited = superDeclaration(type.resolve())
            if (value != null && value.isBooleanLiteralExpr && !value.asBooleanLiteralExpr().value && inherited == ITEM) {
                // 1.21.1 Item and 26.1.2 have no REPAIRABLE default here. Retain this method for project callers.
                actions += { removeOverride(method) }
                continue
            }
            val overridden = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.filter { candidate ->
                candidate !== type && candidate.methods.any { it.nameAsString == "isValidRepairItem" && it.parameters.size == 2 } &&
                    runCatching { candidate.resolve().allAncestors.any { it.qualifiedName == owner } }.getOrDefault(true)
            }
            // A component set by this class's constructors answers for this class only; a dispatched superclass reaches the method virtually.
            // ArmorItem subclasses apply LegacyArmorMaterial#armorProperties (which sets REPAIRABLE) inside super(...), so
            // pre-super Properties#repairable(...) would be overwritten; always dispatch ArmorItem repair overrides through the anvil mixin.
            val isArmorItem = type.resolve().allAncestors.any { it.qualifiedName == ARMOR_ITEM }
            val component = if (value != null && overridden.isEmpty() && !isArmorItem) componentContract(method, value) else null
            if (component != null) {
                (value as? MethodCallExpr)?.let { componentTests += it }
                actions += component
                continue
            }
            actions += dispatch(method, type, inherited)
        }
        fun isPureReceiver(expr: Expression?): Boolean =
            expr is NameExpr || expr is ThisExpr || (expr is FieldAccessExpr && isPureReceiver(expr.scope))
        for (test in unit.findAll(MethodCallExpr::class.java)) {
            if (test in componentTests || test.nameAsString != "test" || test.arguments.size != 1) continue
            val ingredient = test.scope.orElse(null) as? MethodCallExpr ?: continue
            if (ingredient.nameAsString != "getRepairIngredient" || ingredient.arguments.isNotEmpty()) continue
            val owner = runCatching { ingredient.resolve().declaringType().qualifiedName }.getOrNull()
            if (owner !in setOf("net.minecraft.world.item.Tier", "net.minecraft.world.item.Tiers", "net.minecraft.world.item.ToolMaterial")) continue
            val tierExpr = ingredient.scope.orElse(null)
            require(isPureReceiver(tierExpr)) { "Tier repair ingredient receiver has evaluation effects: $test" }
            val stackExpr = test.getArgument(0)
            actions += {
                test.replace(StaticJavaParser.parseExpression("(${stackExpr}).is((${tierExpr}).repairItems())"))
            }
        }
        return actions
    }

    /** The class above [type] whose isValidRepairItem(ItemStack, ItemStack) a `super` call reaches in 1.21.1. */
    private fun superDeclaration(type: ResolvedReferenceTypeDeclaration): String {
        var current = (type as? ResolvedClassDeclaration)?.superClass?.orElse(null)?.typeDeclaration?.orElse(null)
        while (current != null) {
            if (current.declaredMethods.any { it.name == "isValidRepairItem" && it.numberOfParams == 2 && !it.isAbstract }) return current.qualifiedName
            current = (current as? ResolvedClassDeclaration)?.superClass?.orElse(null)?.typeDeclaration?.orElse(null)
        }
        return ITEM
    }

    /** The REPAIRABLE component actions for a material predicate, or null when the predicate is not such a shape. */
    private fun componentContract(method: MethodDeclaration, value: Expression): List<() -> Unit>? {
        tagTest(method, value)?.let { tag -> return componentActions(method, tag) }
        val test = value as? MethodCallExpr ?: return null
        val ingredient = test.scope.orElse(null) as? MethodCallExpr
        if (test.nameAsString != "test" || test.arguments.size != 1 || test.getArgument(0).toString() != method.getParameter(1).nameAsString ||
            ingredient == null || ingredient.nameAsString != "getRepairIngredient" || ingredient.arguments.isNotEmpty() ||
            runCatching { ingredient.resolve().declaringType().qualifiedName }.getOrNull() !in setOf("net.minecraft.world.item.Tier", "net.minecraft.world.item.Tiers")) return null
        val actions = mutableListOf<() -> Unit>()
        val field = ingredient.scope.orElseThrow() as? FieldAccessExpr
            ?: throw IllegalArgumentException("Repair material needs a final constructor-owned field: $ingredient")
        val declaration = field.resolve().toAst().orElse(null)
        val finalField = when (declaration) {
            is FieldDeclaration -> declaration.isFinal
            is VariableDeclarator -> declaration.findAncestor(FieldDeclaration::class.java).map { it.isFinal }.orElse(false)
            else -> false
        }
        require(field.scope.isThisExpr && field.resolve().isField && finalField) { "Repair material is mutable or lacks source ownership: $field" }
        val type = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
        require(type.constructors.isNotEmpty())
        for (constructor in type.constructors) {
            val writes = constructor.findAll(AssignExpr::class.java).filter { it.target.toString() == field.toString() }
            require(writes.size == 1 && writes.single().operator == AssignExpr.Operator.ASSIGN && writes.single().value.isNameExpr) {
                "Repair material needs a direct constructor parameter assignment: $constructor"
            }
            val parameter = writes.single().value.asNameExpr().nameAsString
            require(constructor.parameters.any { it.nameAsString == parameter && it.type.resolve().describe() == "net.minecraft.world.item.Tier" })
            require(constructor.findAll(AssignExpr::class.java).none { it.target.toString() == parameter }) {
                "Repair material parameter is reassigned after the super constructor: $constructor"
            }
            val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            require(invocation != null && !invocation.isThis && invocation.arguments.size == 1 &&
                invocation.getArgument(0).calculateResolvedType().describe() == ITEM_PROPERTIES) {
                "Repair material cannot be transported through this super constructor: $constructor"
            }
            actions += {
                invocation.setArgument(0, MethodCallExpr(invocation.getArgument(0).clone(), "repairable")
                    .addArgument(MethodCallExpr(NameExpr(parameter), "repairItems")))
            }
        }
        actions += {
            test.replace(MethodCallExpr(test.getArgument(0).clone(), "is").addArgument(MethodCallExpr(field.clone(), "repairItems")))
            removeOverride(method)
        }
        return actions
    }

    /**
     * `return repair.is(TAG);` on the repair parameter with a static final `TagKey<Item>`: 1.21.1 ItemStack#is(TagKey)
     * (333-335) is `builtInRegistryHolder().is(tag)`; 26.1.2 Properties#repairable(TagKey) (Item 476-478) stores the
     * named holder set, whose contains (HolderSet 209-211) is `holder.is(key)` at the time of the test. The constant is
     * read at construction instead of at each test, which only moves its owner's class initialization earlier.
     */
    private fun tagTest(method: MethodDeclaration, value: Expression): Expression? {
        val call = value as? MethodCallExpr ?: return null
        if (call.nameAsString != "is" || call.arguments.size != 1 || call.scope.orElse(null)?.toString() != method.getParameter(1).nameAsString) return null
        val declaration = runCatching { call.resolve() }.getOrNull() ?: return null
        if (declaration.declaringType().qualifiedName != ITEM_STACK || !declaration.getParam(0).type.describe().startsWith("net.minecraft.tags.TagKey")) return null
        val tag = call.getArgument(0)
        val field = runCatching { when (tag) { is FieldAccessExpr -> tag.resolve(); is NameExpr -> tag.resolve(); else -> null } }.getOrNull()
        if (field == null || !field.isField || !field.asField().isStatic || !Neo2612SerializerContracts.isFinal(field.asField()) ||
            (tag is FieldAccessExpr && !tag.scope.let { it is NameExpr || it is FieldAccessExpr })) return null
        val type = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
        // The component rides on the one properties operand of each super constructor call.
        if (type.constructors.isEmpty() || type.constructors.any { constructor ->
                val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                invocation == null || !invocation.isThis && properties(invocation) == null
            }) return null
        return tag
    }

    private fun properties(invocation: ExplicitConstructorInvocationStmt): Int? = invocation.arguments.indices.filter { index ->
        runCatching { invocation.getArgument(index).calculateResolvedType().describe() }.getOrNull() == ITEM_PROPERTIES
    }.singleOrNull()

    /** Every constructor passes its properties with the repairable component; the source method stays for project callers. */
    private fun componentActions(method: MethodDeclaration, tag: Expression): List<() -> Unit> {
        val type = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
        val actions = mutableListOf<() -> Unit>()
        for (constructor in type.constructors) {
            val invocation = constructor.body.statements.first() as ExplicitConstructorInvocationStmt
            if (invocation.isThis) continue
            val index = properties(invocation)!!
            actions += { invocation.setArgument(index, MethodCallExpr(invocation.getArgument(index).clone(), "repairable").addArgument(tag.clone())) }
        }
        actions += { removeOverride(method) }
        return actions
    }

    /** The predicate stays a public method the anvil mixin consults; `super` calls read the 1.21.1 superclass answer. */
    private fun dispatch(method: MethodDeclaration, type: ClassOrInterfaceDeclaration, inherited: String): List<() -> Unit> {
        require(method.isPublic && !method.isStatic && method.body.isPresent && !type.isInterface) {
            "Repair predicate needs a public instance method the anvil can consult: $method"
        }
        val resolved = type.resolve()
        val actions = mutableListOf<() -> Unit>()
        for (call in method.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null) is SuperExpr && it.nameAsString == "isValidRepairItem" && it.arguments.size == 2 }) {
            require(call.arguments.all { it is NameExpr }) { "1.21.1 super repair predicate operands need a plain variable: $call" }
            val repair = call.getArgument(1).toString()
            val replacement = when (inherited) {
                in sourceTypes -> continue
                ITEM -> "false"
                TIERED_ITEM -> {
                    // Only the generated LegacyTieredItem keeps the tier; 26.1.2 AxeItem, ShovelItem and HoeItem do not.
                    require(resolved.allAncestors.none { it.qualifiedName in setOf("net.minecraft.world.item.AxeItem", "net.minecraft.world.item.ShovelItem", "net.minecraft.world.item.HoeItem") }) {
                        "1.21.1 TieredItem repair material has no 26.1.2 owner on this vanilla tool class: $call"
                    }
                    "super.modporterTierRepairs($repair)"
                }
                SHIELD_ITEM -> "$repair.is(net.minecraft.tags.ItemTags.PLANKS)"
                ARMOR_ITEM -> "super.modporterArmorRepairs($repair)"
                else -> throw IllegalArgumentException("1.21.1 $inherited#isValidRepairItem has no 26.1.2 repair contract: $call")
            }
            actions += { call.replace(StaticJavaParser.parseExpression(replacement)) }
        }
        // A project superclass still declares the method; otherwise nothing in 26.1.2 does.
        if (inherited !in sourceTypes) actions += { removeOverride(method) }
        dispatched += resolved.qualifiedName
        mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyAnvilRepairMixin", ANVIL_MIXIN.replace("@HELPER@", "$helperPackage.LegacyRepairPredicates"),
            "net.minecraft.world.inventory.AnvilMenu", "net/minecraft/world/inventory/AnvilMenu.java", ANVIL_SHA256, family = "repair predicates"))
        return actions
    }

    private fun removeOverride(method: MethodDeclaration) {
        method.annotations.filter { it.nameAsString in setOf("Override", "java.lang.Override") }.forEach { it.remove() }
    }

    fun generated(): Map<Path, String> {
        if (dispatched.isEmpty()) return emptyMap()
        val checks = dispatched.joinToString("") { "        if (item instanceof $it source) {\n            return source.isValidRepairItem(stack, repair);\n        }\n" }
        val source = """
            |// SPDX-License-Identifier: Apache-2.0
            |package $helperPackage;
            |
            |import net.minecraft.world.item.Item;
            |import net.minecraft.world.item.ItemStack;
            |import org.jspecify.annotations.Nullable;
            |
            |/** 1.21.1 Item#isValidRepairItem of the project item classes that declare a repair predicate. */
            |public final class LegacyRepairPredicates {
            |    private LegacyRepairPredicates() {}
            |
            |    /** The 1.21.1 anvil answer for [stack]'s item, or null when its class has no 1.21.1 predicate of its own. */
            |    public static @Nullable Boolean isValidRepairItem(ItemStack stack, ItemStack repair) {
            |        Item item = stack.getItem();
            |${checks}        return null;
            |    }
            |}
            |""".trimMargin()
        return mapOf(project.resolve("src/main/java/${helperPackage.replace('.', '/')}/LegacyRepairPredicates.java") to source)
    }

    private companion object {
        const val ITEM = "net.minecraft.world.item.Item"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val ITEM_PROPERTIES = "net.minecraft.world.item.Item.Properties"
        const val TIERED_ITEM = "net.minecraft.world.item.TieredItem"
        const val SHIELD_ITEM = "net.minecraft.world.item.ShieldItem"
        const val ARMOR_ITEM = "net.minecraft.world.item.ArmorItem"
        /** minecraft-patched-26.1.2.126 sources. */
        const val ANVIL_SHA256 = "3fef583b0eaacc3bb8a481e21d8c0c587de63cd7f097e1441bf28ffe31e727d6"
        val ANVIL_MIXIN = """
            // SPDX-License-Identifier: Apache-2.0
            package @PACKAGE@;

            import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
            import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
            import net.minecraft.world.inventory.AnvilMenu;
            import net.minecraft.world.item.ItemStack;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;

            /**
             * 1.21.1 AnvilMenu#createResult (137) asked the input item's isValidRepairItem(input, addition); 26.1.2
             * AnvilMenu#createResultInternal (163) asks the input stack's REPAIRABLE component. For a project item whose
             * class declares a 1.21.1 predicate, that predicate answers instead.
             */
            @Mixin(AnvilMenu.class)
            public abstract class LegacyAnvilRepairMixin {
                @WrapOperation(method = "createResultInternal()V", at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/item/ItemStack;isValidRepairItem(Lnet/minecraft/world/item/ItemStack;)Z"))
                private boolean modporter${'$'}legacyRepairPredicate(ItemStack input, ItemStack addition, Operation<Boolean> original) {
                    Boolean legacy = @HELPER@.isValidRepairItem(input, addition);
                    return legacy != null ? legacy : original.call(input, addition);
                }
            }
        """.trimIndent() + "\n"
    }
}

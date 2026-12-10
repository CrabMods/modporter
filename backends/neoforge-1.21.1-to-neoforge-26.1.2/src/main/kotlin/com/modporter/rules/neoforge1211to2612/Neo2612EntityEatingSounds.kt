package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * 1.21.1 LivingEntity#getDrinkingSound(ItemStack) (LivingEntity.java:1561-1563) and #getEatingSound(ItemStack) (1565-1567),
 * which 26.1.2 LivingEntity no longer declares: the item's Consumable component names the sound (26.1.2 ItemStack#onUseTick,
 * Consumable#onConsume). 1.21.1 LivingEntity#eat and #triggerItemUseEffects asked them virtually; the vanilla 26.1.2 Fox,
 * Goat, Armadillo, Sniffer and WanderingTrader lost their overrides the same way, so the platform no longer asks a project
 * entity's override either (lead decision: a platform note per override). The override stays a plain project method its
 * own callers keep binding (`this.getEatingSound(stack)` is exact): its `@Override` goes when no 26.1.2 supertype declares
 * the method.
 *
 * A project call of getEatingSound(ItemStack) that binds no project declaration (lead decision 2026-11-21) reads the
 * generated LegacyEatingSounds, a replica of the 1.21.1 virtual dispatch: the project's entity overrides (subclass first),
 * the 1.21.1 vanilla overrides (Armadillo 347, Fox 188, Goat 206, Sniffer 391), then LivingEntity's default, the stack's
 * 1.21.1 ItemStack#getEatingSound (1087-1089) = its item's Item#getEatingSound: a project item class declaring it (kept
 * as a plain method by Neo2612UseEffects#soundMethod, subclass first), Item's GENERIC_EAT (Item 354-356) with the one 1.21.1
 * vanilla override HoneyBottleItem (64-66, only Items.HONEY_BOTTLE is one: Items.java 1935) for vanilla and project items.
 * An item of another mod answers its 26.1.2 Consumable sound (GENERIC_EAT, the Consumable default, without one), and
 * another mod's entity, whose 1.21.1 override is not reachable, answers its 26.1.2 definition: the sound of
 * Consumable.OverrideConsumeSound when it implements that (26.1.2 Consumable 115, 174-176; lead decision 2026-11-22). Both
 * get a platform note. Vanilla's MilkBucketItem, PotionItem and OminousBottleItem keep the 1.21.1 GENERIC_EAT (they did
 * not override Item#getEatingSound; their drink sound was getDrinkingSound). getDrinkingSound calls still refuse.
 */
internal class Neo2612EntityEatingSounds(private val helperPackage: String = "", private val modId: () -> String = { "" }) {
    private val notes = linkedSetOf<ReportNote>()
    /** Project LivingEntity classes declaring getEatingSound(ItemStack), with their ancestor count. */
    private val entityOverrides = linkedMapOf<String, Int>()
    /** Project Item classes declaring getEatingSound() (true) or inheriting 1.21.1 HoneyBottleItem's (false), with their ancestor count. */
    private val itemSounds = linkedMapOf<String, Pair<Int, Boolean>>()
    private var used = false

    val helper: String get() = "$helperPackage.LegacyEatingSounds"

    /** A source-order legacy eater asks the same virtual sound transport even without an explicit source call. */
    fun requireHelper(): String {
        require(helperPackage.isNotEmpty()) { "Legacy eating sounds need a generated helper package" }
        used = true
        return helper
    }

    fun notes(): List<ReportNote> = notes.toList()

    fun plan(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            val resolved = runCatching { type.resolve() }.getOrNull() ?: continue
            val ancestors = runCatching { resolved.allAncestors.map { it.qualifiedName } }.getOrNull() ?: continue
            if (ITEM !in ancestors) continue
            val declares = type.methods.any { it.nameAsString == "getEatingSound" && it.parameters.isEmpty() && !it.isStatic }
            if (declares || HONEY_BOTTLE_ITEM in ancestors) itemSounds[resolved.qualifiedName] = ancestors.size to declares
        }
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString !in NAMES || method.parameters.size != 1 || method.isStatic) continue
            val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
            val resolved = runCatching { owner.resolve() }.getOrNull() ?: continue
            val ancestors = runCatching { resolved.allAncestors }.getOrNull() ?: continue
            if (ancestors.none { it.qualifiedName == LIVING_ENTITY }) continue
            if (runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() != ITEM_STACK) continue
            if (method.nameAsString == "getEatingSound" && !owner.isInterface) entityOverrides[resolved.qualifiedName] = ancestors.size
            // A 26.1.2 supertype (library or project) that still declares the method keeps the override; an unreadable one too.
            val inherited = ancestors.any { ancestor ->
                runCatching { ancestor.typeDeclaration.orElse(null)?.declaredMethods?.any { declared ->
                    declared.name == method.nameAsString && declared.numberOfParams == 1 && declared.getParam(0).type.describe() == ITEM_STACK } }.getOrNull() != false
            }
            if (inherited) continue
            notes += ReportNote("Platform semantics", "${resolved.qualifiedName}#${method.nameAsString}(ItemStack) overrode 1.21.1 " +
                "LivingEntity#${method.nameAsString}(ItemStack), which LivingEntity#eat and #triggerItemUseEffects asked; 26.1.2 LivingEntity has " +
                "neither the method nor those calls (the item's Consumable names the sound), as for the vanilla Fox, Goat, Armadillo, Sniffer and " +
                "WanderingTrader overrides. The method stays for the project's own calls.")
            val overrides = method.annotations.filter { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
            if (overrides.isNotEmpty()) actions += { overrides.forEach { it.remove() } }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in NAMES || call.arguments.size != 1) continue
            // A project override the call binds keeps it; a 1.21.1 vanilla declaration (LivingEntity's or an animal's) reads the replica.
            val declaration = runCatching { call.resolve() }.getOrNull()
            if (declaration != null && runCatching { declaration.declaringType().qualifiedName }.getOrNull()?.startsWith("net.minecraft.") != true) continue
            val scope = call.scope.orElse(null)
            val receiver = if (scope == null || scope is SuperExpr) call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                ?.let { runCatching { it.resolve().allAncestors.map { ancestor -> ancestor.qualifiedName } + it.resolve().qualifiedName }.getOrNull() }
                else runCatching { scope.calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
                    ?.let { type -> type.allAncestors.map { it.qualifiedName } + type.qualifiedName }
            if (receiver == null || LIVING_ENTITY !in receiver) continue
            require(call.nameAsString == "getEatingSound" && scope !is SuperExpr && helperPackage.isNotEmpty()) {
                "1.21.1 LivingEntity#${call.nameAsString}(ItemStack) has no 26.1.2 declaration (the item's Consumable names " +
                    "the sound) and this call binds no project override: $call"
            }
            used = true
            notes += ReportNote("Platform semantics", "1.21.1 LivingEntity#getEatingSound(ItemStack) calls read the generated LegacyEatingSounds: " +
                "an item of another mod answers its 26.1.2 Consumable sound (GENERIC_EAT without one) rather than its 1.21.1 Item#getEatingSound, " +
                "and another mod's entity answers its 26.1.2 Consumable.OverrideConsumeSound sound when it implements that (its 1.21.1 " +
                "getEatingSound override is not reachable: 26.1.2 has no such method).")
            actions += {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), "getEatingSound")
                call.replace(replacement)
                replacement.addArgument(scope ?: ThisExpr())
                replacement.addArgument(call.getArgument(0))
            }
        }
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        fun branches(entries: Map<String, String>) = entries.entries.joinToString("") { (test, answer) ->
            "        if ($test) {\n            return $answer;\n        }\n"
        }
        val entities = entityOverrides.entries.sortedByDescending { it.value }.associate { (type, _) -> "entity instanceof $type source" to "source.getEatingSound(stack)" }
        val items = itemSounds.entries.sortedByDescending { it.value.first }.associate { (type, entry) ->
            (if (entry.second) "item instanceof $type source" else "item instanceof $type") to
                (if (entry.second) "source.getEatingSound()" else "SoundEvents.HONEY_DRINK.value()")
        }
        val source = """
            |// SPDX-License-Identifier: Apache-2.0
            |package $helperPackage;
            |
            |import java.util.Objects;
            |import net.minecraft.core.component.DataComponents;
            |import net.minecraft.core.registries.BuiltInRegistries;
            |import net.minecraft.sounds.SoundEvent;
            |import net.minecraft.sounds.SoundEvents;
            |import net.minecraft.world.entity.LivingEntity;
            |import net.minecraft.world.entity.animal.armadillo.Armadillo;
            |import net.minecraft.world.entity.animal.fox.Fox;
            |import net.minecraft.world.entity.animal.goat.Goat;
            |import net.minecraft.world.entity.animal.sniffer.Sniffer;
            |import net.minecraft.world.item.Item;
            |import net.minecraft.world.item.ItemStack;
            |import net.minecraft.world.item.Items;
            |import net.minecraft.world.item.component.Consumable;
            |
            |/**
            | * 1.21.1 LivingEntity#getEatingSound(ItemStack) (LivingEntity 1565-1567) as its virtual dispatch answered: this mod's entity
            | * overrides (subclass first), another mod's entity by its 26.1.2 Consumable.OverrideConsumeSound, the 1.21.1 vanilla
            | * overrides of Armadillo (347), Fox (188), Goat (206) and Sniffer (391), otherwise the stack's 1.21.1
            | * ItemStack#getEatingSound (1087-1089).
            | */
            |public final class LegacyEatingSounds {
            |    private LegacyEatingSounds() {}
            |
            |    public static SoundEvent getEatingSound(LivingEntity entity, ItemStack stack) {
            |        // The 1.21.1 call threw a NullPointerException on a null receiver.
            |        Objects.requireNonNull(entity);
            |${branches(entities)}        // Another mod's entity answers its own 26.1.2 definition: the consume sound it overrides (Consumable 115, 174-176).
            |        if (entity instanceof Consumable.OverrideConsumeSound override && !own(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getNamespace())) {
            |            return override.getConsumeSound(stack);
            |        }
            |        if (entity instanceof Armadillo) {
            |            return SoundEvents.ARMADILLO_EAT;
            |        }
            |        if (entity instanceof Fox) {
            |            return SoundEvents.FOX_EAT;
            |        }
            |        if (entity instanceof Goat goat) {
            |            return goat.isScreamingGoat() ? SoundEvents.GOAT_SCREAMING_EAT : SoundEvents.GOAT_EAT;
            |        }
            |        if (entity instanceof Sniffer) {
            |            return SoundEvents.SNIFFER_EAT;
            |        }
            |        return item(stack);
            |    }
            |
            |    /**
            |     * The item's 1.21.1 Item#getEatingSound: this mod's item classes declaring it (subclass first), Item's GENERIC_EAT
            |     * (Item 354-356) with HoneyBottleItem's HONEY_DRINK (64-66) for vanilla and this mod's items, and the 26.1.2
            |     * Consumable sound of another mod's item (GENERIC_EAT, the Consumable default, without one).
            |     */
            |    static SoundEvent item(ItemStack stack) {
            |        Item item = stack.getItem();
            |${branches(items)}        if (own(BuiltInRegistries.ITEM.getKey(item).getNamespace())) {
            |            // 1.21.1 MilkBucketItem, PotionItem and OminousBottleItem kept Item's GENERIC_EAT here; their drink sound was
            |            // the separate getDrinkingSound, which the 26.1.2 Consumable sound of those items now carries.
            |            return item == Items.HONEY_BOTTLE ? SoundEvents.HONEY_DRINK.value() : SoundEvents.GENERIC_EAT.value();
            |        }
            |        Consumable consumable = stack.get(DataComponents.CONSUMABLE);
            |        return consumable != null ? consumable.sound().value() : SoundEvents.GENERIC_EAT.value();
            |    }
            |
            |    /** Vanilla's and this mod's namespace, whose 1.21.1 definitions the replica keeps. */
            |    private static boolean own(String namespace) {
            |        return namespace.equals("minecraft") || namespace.equals("${modId()}");
            |    }
            |}
            |""".trimMargin()
        return mapOf(project.resolve("src/main/java/${helperPackage.replace('.', '/')}/LegacyEatingSounds.java") to source)
    }

    private companion object {
        val NAMES = setOf("getEatingSound", "getDrinkingSound")
        const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        const val ITEM = "net.minecraft.world.item.Item"
        const val HONEY_BOTTLE_ITEM = "net.minecraft.world.item.HoneyBottleItem"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
    }
}

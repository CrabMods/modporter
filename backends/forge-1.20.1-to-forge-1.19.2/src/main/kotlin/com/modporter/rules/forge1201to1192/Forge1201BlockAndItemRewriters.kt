package com.modporter.rules.forge1201to1192

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.expr.ArrayCreationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import java.util.Collections
import java.util.IdentityHashMap
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * SDK-verified Forge 1.20.1 -> Forge 1.19.2 rewrites for:
 *  - `ItemStack.copyWithCount(int)` -> private static helper preserving `stack.isEmpty()` fast path
 *  - `Component.translatableWithFallback(key, fallback, ...)` -> `Component.translatable` (for literal `null`)
 *    or eager fallback helper checking `Language.getInstance().has(key)`
 *  - `ArmorItem.Type` -> `EquipmentSlot` (`HELMET`->`HEAD`, `CHESTPLATE`->`CHEST`, `LEGGINGS`->`LEGS`, `BOOTS`->`FEET`)
 *  - Static `BuildCreativeModeTabContentsEvent` subscribers (one-tab-per-item) -> `Item.Properties().tab(CreativeModeTab.TAB_*)`
 */
internal object Forge1201BlockAndItemRewriters {
    const val RULE_ITEMSTACK_COPY = "forge1201-1192.itemstack-copy-with-count"
    const val RULE_ITEMSTACK_SAME = "forge1201-1192.itemstack-is-same-item"
    const val RULE_TRANSLATION_FALLBACK = "forge1201-1192.translation-fallback"
    const val RULE_ARMOR_TYPE = "forge1201-1192.armor-item-type"
    const val RULE_CREATIVE_TAB_EVENT = "forge1201-1192.creative-tab-event"
    const val RULE_MENU_TYPE = "forge1201-1192.menu-type-feature-flags"

    private const val MENU_TYPE_FQN = "net.minecraft.world.inventory.MenuType"
    private const val FEATURE_FLAGS_FQN = "net.minecraft.world.flag.FeatureFlags"

    private const val ITEM_STACK_FQN = "net.minecraft.world.item.ItemStack"
    private const val COMPONENT_FQN = "net.minecraft.network.chat.Component"
    private const val ARMOR_ITEM_FQN = "net.minecraft.world.item.ArmorItem"
    private const val EQUIPMENT_SLOT_FQN = "net.minecraft.world.entity.EquipmentSlot"
    private const val TAB_EVENT_FQN = "net.minecraftforge.event.BuildCreativeModeTabContentsEvent"
    private const val CREATIVE_TABS_1201 = "net.minecraft.world.item.CreativeModeTabs"
    private const val CREATIVE_TAB_1192 = "net.minecraft.world.item.CreativeModeTab"

    private const val COPY_HELPER = "modporter\$copyWithCount"
    private const val FALLBACK_HELPER = "modporter\$translatableWithFallback"

    private val VANILLA_TAB_MAP = mapOf(
        "BUILDING_BLOCKS" to "TAB_BUILDING_BLOCKS",
        "COLORED_BLOCKS" to "TAB_DECORATIONS",
        "NATURAL_BLOCKS" to "TAB_BUILDING_BLOCKS",
        "FUNCTIONAL_BLOCKS" to "TAB_DECORATIONS",
        "REDSTONE_BLOCKS" to "TAB_REDSTONE",
        "TOOLS_AND_UTILITIES" to "TAB_TOOLS",
        "COMBAT" to "TAB_COMBAT",
        "FOOD_AND_DRINKS" to "TAB_FOOD",
        "INGREDIENTS" to "TAB_MATERIALS",
        "SPAWN_EGGS" to "TAB_MISC",
    )

    private val ARMOR_SLOT_MAP = mapOf(
        "HELMET" to "HEAD",
        "CHESTPLATE" to "CHEST",
        "LEGGINGS" to "LEGS",
        "BOOTS" to "FEET",
    )

    private val COPY_HELPER_SOURCE = """
    private static net.minecraft.world.item.ItemStack $COPY_HELPER(net.minecraft.world.item.ItemStack stack, int count) {
        if (stack.isEmpty()) return net.minecraft.world.item.ItemStack.EMPTY;
        net.minecraft.world.item.ItemStack copy = stack.copy();
        copy.setCount(count);
        return copy;
    }
    """.trimIndent()

    private val FALLBACK_HELPER_SOURCE = """
    private static net.minecraft.network.chat.MutableComponent $FALLBACK_HELPER(String key, String fallback, Object... args) {
        if (net.minecraft.locale.Language.getInstance().has(key)) {
            return args.length == 0
                ? net.minecraft.network.chat.Component.translatable(key)
                : net.minecraft.network.chat.Component.translatable(key, args);
        }
        return args.length == 0
            ? net.minecraft.network.chat.Component.literal(fallback)
            : net.minecraft.network.chat.Component.literal(String.format(java.util.Locale.ROOT, fallback, args));
    }
    """.trimIndent()

    data class RemovedTabHandler(
        val ownerFqn: String,
        val ownerSimple: String,
        val methodName: String,
    )

    data class ReplacedTabRegister(
        val ownerFqn: String,
        val ownerSimple: String,
        val fieldName: String,
    )

    data class RewriteOutcome(
        val updatedSource: String? = null,
        val changes: List<Change> = emptyList(),
        val refusals: List<RuleRefusal> = emptyList(),
        val removedTabHandlers: List<RemovedTabHandler> = emptyList(),
        val replacedTabRegisters: List<ReplacedTabRegister> = emptyList(),
    )

    private const val DISPLAY_ITEMS_HELPER = "modporter\$getDisplayItems"
    private const val DISPLAY_ITEMS_HELPER_SOURCE = """
    private static java.util.Collection<net.minecraft.world.item.ItemStack> $DISPLAY_ITEMS_HELPER(net.minecraft.world.item.CreativeModeTab tab) {
        net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> items = net.minecraft.core.NonNullList.create();
        if (tab != null) tab.fillItemList(items);
        return items;
    }
    """

    private const val MODPORTER_TAB_CLASS_SOURCE = """
    public static abstract class Modporter${'$'}CreativeTab extends net.minecraft.world.item.CreativeModeTab {
        private static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<net.minecraft.world.item.CreativeModeTab>> MODPORTER${'$'}TAB_REG =
            net.minecraft.resources.ResourceKey.createRegistryKey(new net.minecraft.resources.ResourceLocation("minecraft", "creative_mode_tab"));
        private final net.minecraft.resources.ResourceKey<net.minecraft.world.item.CreativeModeTab> modporter${'$'}key;
        private final java.util.List<java.util.function.Consumer<java.util.function.Consumer<net.minecraft.world.item.ItemStack>>> modporter${'$'}externalFillers =
            new java.util.concurrent.CopyOnWriteArrayList<>();

        public Modporter${'$'}CreativeTab(String modId, String tabId) {
            super(tabId);
            this.modporter${'$'}key = net.minecraft.resources.ResourceKey.create(MODPORTER${'$'}TAB_REG, new net.minecraft.resources.ResourceLocation(modId, tabId));
        }

        public net.minecraft.world.item.CreativeModeTab get() {
            return this;
        }

        public net.minecraft.resources.ResourceKey<net.minecraft.world.item.CreativeModeTab> getKey() {
            return this.modporter${'$'}key;
        }

        public void modporter${'$'}addExternalFiller(java.util.function.Consumer<java.util.function.Consumer<net.minecraft.world.item.ItemStack>> filler) {
            this.modporter${'$'}externalFillers.add(filler);
        }

        protected void modporter${'$'}runExternalFillers(net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> items) {
            java.util.function.Consumer<net.minecraft.world.item.ItemStack> out = stack -> {
                if (stack != null && !stack.isEmpty()) items.add(stack);
            };
            for (java.util.function.Consumer<java.util.function.Consumer<net.minecraft.world.item.ItemStack>> filler : this.modporter${'$'}externalFillers) {
                filler.accept(out);
            }
        }
    }
    """

    private const val MODPORTER_TAB_EVENT_CLASS_SOURCE = """
    private static final class Modporter${'$'}CreativeTabEvent {
        private final net.minecraft.resources.ResourceKey<net.minecraft.world.item.CreativeModeTab> tabKey;
        private final net.minecraft.world.item.CreativeModeTab tab;
        private final java.util.function.Consumer<net.minecraft.world.item.ItemStack> out;

        Modporter${'$'}CreativeTabEvent(
            net.minecraft.resources.ResourceKey<net.minecraft.world.item.CreativeModeTab> tabKey,
            net.minecraft.world.item.CreativeModeTab tab,
            java.util.function.Consumer<net.minecraft.world.item.ItemStack> out
        ) {
            this.tabKey = tabKey;
            this.tab = tab;
            this.out = out;
        }

        public net.minecraft.resources.ResourceKey<net.minecraft.world.item.CreativeModeTab> getTabKey() {
            return this.tabKey;
        }

        public net.minecraft.world.item.CreativeModeTab getTab() {
            return this.tab;
        }

        public void accept(net.minecraft.world.item.ItemStack stack) {
            if (stack != null && !stack.isEmpty()) this.out.accept(stack);
        }

        public void accept(net.minecraft.world.level.ItemLike item) {
            if (item != null) this.out.accept(new net.minecraft.world.item.ItemStack(item));
        }

        public void accept(java.util.function.Supplier<? extends net.minecraft.world.level.ItemLike> item) {
            if (item != null) {
                net.minecraft.world.level.ItemLike resolved = item.get();
                if (resolved != null) this.out.accept(new net.minecraft.world.item.ItemStack(resolved));
            }
        }

        public void acceptAll(java.util.Collection<net.minecraft.world.item.ItemStack> stacks) {
            if (stacks != null) {
                for (net.minecraft.world.item.ItemStack stack : stacks) {
                    this.accept(stack);
                }
            }
        }
    }
    """

    private fun hasImport(unit: CompilationUnit, fqn: String): Boolean =
        unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }

    private fun ensureImport(unit: CompilationUnit, fqn: String) {
        if (!hasImport(unit, fqn)) unit.addImport(fqn)
    }

    private fun isShadowedType(unit: CompilationUnit, simpleName: String): Boolean =
        unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == simpleName } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString == simpleName }

    private fun resolveRefTypeFqn(expr: Expression): String? = runCatching {
        val t = expr.calculateResolvedType()
        if (t.isReferenceType) t.asReferenceType().qualifiedName else null
    }.getOrNull()

    fun rewrite(
        file: Path,
        unit: CompilationUnit,
        sdkContext: Forge1201BackportSdkContext? = null,
        projectTypeIndex: Forge1201NameResolution.ProjectTypeIndex? = null,
    ): RewriteOutcome {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val removedTabHandlers = mutableListOf<RemovedTabHandler>()
        val replacedTabRegisters = mutableListOf<ReplacedTabRegister>()
        var changed = false
        val primaryClass = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull()

        // 1. ItemStack.copyWithCount(n)
        var needsCopyHelper = false
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "copyWithCount" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null) ?: continue
            if (resolveRefTypeFqn(scope) != ITEM_STACK_FQN) continue
            if (primaryClass == null) {
                refusals += RuleRefusal(RULE_ITEMSTACK_COPY, file, call.begin.map { it.line }.orElse(1),
                    "ItemStack.copyWithCount helper requires a top-level class")
                continue
            }
            val replacement = MethodCallExpr(null, COPY_HELPER, NodeList(scope.clone(), call.getArgument(0).clone()))
            call.replace(replacement)
            needsCopyHelper = true
            changes += Change(file, call.begin.map { it.line }.orElse(1),
                "Rewrite ItemStack.copyWithCount -> empty-safe helper",
                "copyWithCount", COPY_HELPER, Confidence.HIGH, RULE_ITEMSTACK_COPY)
            changed = true
        }
        if (needsCopyHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == COPY_HELPER }) {
            val helper = com.github.javaparser.StaticJavaParser.parseMethodDeclaration(COPY_HELPER_SOURCE)
            primaryClass.addMember(helper)
        }

        // 1b. ItemStack.isSameItem(a, b) -> a.is(b.getItem())
        // Bytecode-verified: 1.20.1 isSameItem(a, b) returns a.is(b.getItem()) (true when both are EMPTY),
        // unlike 1.19.2 a.sameItem(b) which returns false when b is empty.
        val hasItemStackImport = hasImport(unit, ITEM_STACK_FQN) && !isShadowedType(unit, "ItemStack")
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "isSameItem" || call.arguments.size != 2) continue
            val scopeText = call.scope.orElse(null)?.toString() ?: continue
            val isOwned = (scopeText == "ItemStack" && hasItemStackImport) || scopeText == ITEM_STACK_FQN
            if (!isOwned) continue
            fun wrapIfNonAtomic(expr: Expression): Expression {
                val cloned = expr.clone()
                return when (cloned) {
                    is NameExpr, is FieldAccessExpr, is MethodCallExpr, is com.github.javaparser.ast.expr.EnclosedExpr -> cloned
                    else -> com.github.javaparser.ast.expr.EnclosedExpr(cloned)
                }
            }
            val lhs = wrapIfNonAtomic(call.getArgument(0))
            val rhs = wrapIfNonAtomic(call.getArgument(1))
            val replacement = MethodCallExpr(lhs, "is", NodeList(MethodCallExpr(rhs, "getItem")))
            call.replace(replacement)
            changes += Change(file, call.begin.map { it.line }.orElse(1),
                "Rewrite ItemStack.isSameItem(a, b) -> a.is(b.getItem())",
                "ItemStack.isSameItem", ".is(.getItem())", Confidence.HIGH, RULE_ITEMSTACK_SAME)
            changed = true
        }

        // 2. Component.translatableWithFallback(key, fallback, ...)
        var needsFallbackHelper = false
        if (hasImport(unit, COMPONENT_FQN) && !isShadowedType(unit, "Component")) {
            for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "translatableWithFallback" || call.arguments.size < 2) continue
                val scope = call.scope.orElse(null) ?: continue
                if (scope !is NameExpr || scope.nameAsString != "Component") continue
                val fallbackArg = call.getArgument(1)
                val line = call.begin.map { it.line }.orElse(1)
                if (fallbackArg is NullLiteralExpr) {
                    val newArgs = NodeList<Expression>(call.getArgument(0).clone())
                    for (i in 2 until call.arguments.size) newArgs.add(call.getArgument(i).clone())
                    call.setName("translatable")
                    call.setArguments(newArgs)
                    changes += Change(file, line, "Drop null fallback from Component.translatableWithFallback",
                        "translatableWithFallback(..., null, ...)", "translatable(...)", Confidence.HIGH, RULE_TRANSLATION_FALLBACK)
                    changed = true
                } else if (primaryClass != null) {
                    val newArgs = NodeList<Expression>()
                    call.arguments.forEach { newArgs.add(it.clone()) }
                    call.replace(MethodCallExpr(null, FALLBACK_HELPER, newArgs))
                    needsFallbackHelper = true
                    changes += Change(file, line, "Lower Component.translatableWithFallback to Language-checked helper",
                        "translatableWithFallback", FALLBACK_HELPER, Confidence.HIGH, RULE_TRANSLATION_FALLBACK)
                    changed = true
                } else {
                    refusals += RuleRefusal(RULE_TRANSLATION_FALLBACK, file, line,
                        "Component.translatableWithFallback helper requires a top-level class")
                }
            }
        }
        if (needsFallbackHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == FALLBACK_HELPER }) {
            val helper = com.github.javaparser.StaticJavaParser.parseMethodDeclaration(FALLBACK_HELPER_SOURCE)
            primaryClass.addMember(helper)
        }

        // 3. ArmorItem.Type -> EquipmentSlot
        if (hasImport(unit, ARMOR_ITEM_FQN) || unit.findAll(FieldAccessExpr::class.java).any { it.scope.toString() == "ArmorItem.Type" }) {
            val slotPlan = Forge1201NameResolution.planTargetType(
                file, unit, EQUIPMENT_SLOT_FQN, needExprPosition = true,
                sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
            )
            var needsSlot = false
            val armorTypeNodes = unit.findAll(ClassOrInterfaceType::class.java).filter {
                it.nameAsString == "Type" && it.scope.orElse(null)?.nameAsString == "ArmorItem"
            }
            val armorFieldNodes = unit.findAll(FieldAccessExpr::class.java).filter {
                it.scope.toString() == "ArmorItem.Type" && it.nameAsString in ARMOR_SLOT_MAP
            }
            if ((armorTypeNodes.isNotEmpty() || armorFieldNodes.isNotEmpty()) && slotPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                refusals += RuleRefusal(RULE_ARMOR_TYPE, file, 1, slotPlan.reason ?: "EquipmentSlot is shadowed")
            } else {
                for (t in armorTypeNodes) {
                    Forge1201NameResolution.applyTypeTarget(t, slotPlan.refText)
                    if (slotPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsSlot = true
                    changes += Change(file, t.begin.map { it.line }.orElse(1),
                        "Rewrite ArmorItem.Type -> ${slotPlan.refText}", "ArmorItem.Type", slotPlan.refText, Confidence.HIGH, RULE_ARMOR_TYPE)
                    changed = true
                }
                for (fa in armorFieldNodes) {
                    val mapped = ARMOR_SLOT_MAP[fa.nameAsString] ?: continue
                    fa.setScope(Forge1201NameResolution.parseExprNode(slotPlan.refText))
                    fa.setName(mapped)
                    if (slotPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsSlot = true
                    changes += Change(file, fa.begin.map { it.line }.orElse(1),
                        "Rewrite ArmorItem.Type.${fa.nameAsString} -> ${slotPlan.refText}.$mapped",
                        "ArmorItem.Type", "${slotPlan.refText}.$mapped", Confidence.HIGH, RULE_ARMOR_TYPE)
                    changed = true
                }
            }
            if (needsSlot) ensureImport(unit, EQUIPMENT_SLOT_FQN)
        }

        // 3b. MenuType(supplier, FeatureFlags.DEFAULT_FLAGS|VANILLA_SET) -> MenuType(supplier)
        val hasMenuTypeImport = hasImport(unit, MENU_TYPE_FQN) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.world.inventory" }
        val hasFeatureFlagsImport = hasImport(unit, FEATURE_FLAGS_FQN) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.world.flag" }
        if (hasMenuTypeImport && !isShadowedType(unit, "MenuType")) {
            var loweredMenuType = false
            for (creation in unit.findAll(ObjectCreationExpr::class.java).toList()) {
                if (creation.type.nameAsString != "MenuType" || creation.arguments.size != 2) continue
                val arg1 = creation.getArgument(1)
                val line = creation.begin.map { it.line }.orElse(1)
                val isDefaultFlags = arg1 is FieldAccessExpr &&
                    ((arg1.scope.toString() == "FeatureFlags" && hasFeatureFlagsImport) || arg1.scope.toString() == FEATURE_FLAGS_FQN) &&
                    arg1.nameAsString in setOf("DEFAULT_FLAGS", "VANILLA_SET")
                if (isDefaultFlags) {
                    creation.arguments.removeAt(1)
                    loweredMenuType = true
                    changes += Change(
                        file, line,
                        "Drop default FeatureFlags argument from MenuType constructor for 1.19.2",
                        "new MenuType<>(supplier, $arg1)", "new MenuType<>(supplier)", Confidence.HIGH, RULE_MENU_TYPE,
                    )
                    changed = true
                } else {
                    refusals += RuleRefusal(
                        RULE_MENU_TYPE, file, line,
                        "MenuType constructor uses non-default FeatureFlags '$arg1' which has no 1.19.2 equivalent",
                    )
                }
            }
            if (loweredMenuType &&
                unit.findAll(NameExpr::class.java).none { it.nameAsString == "FeatureFlags" } &&
                unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "FeatureFlags" }
            ) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == FEATURE_FLAGS_FQN }.forEach { it.remove() }
            }
        }

        // 4. Custom DeferredRegister<CreativeModeTab> + CreativeModeTab.builder() -> native 1.19.2 CreativeModeTab subclass
        val hasItemWildcard = unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.world.item" }
        if ((hasImport(unit, CREATIVE_TAB_1192) || hasItemWildcard) && primaryClass != null) {
            changed = rewriteCustomCreativeModeTabs(file, unit, primaryClass, changes, refusals, replacedTabRegisters) || changed
        }

        // 4b. CreativeModeTab.getDisplayItems() -> modporter$getDisplayItems(tab)
        if (primaryClass != null) {
            var needsDisplayItemsHelper = false
            for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "getDisplayItems" || call.arguments.isNotEmpty()) continue
                val scope = call.scope.orElse(null) ?: continue
                val resolvedFqn = resolveRefTypeFqn(scope)
                val looksLikeTab = resolvedFqn == CREATIVE_TAB_1192 ||
                    (scope is MethodCallExpr && scope.nameAsString == "get" && scope.arguments.isEmpty() &&
                        scope.scope.orElse(null)?.toString()?.uppercase()?.contains("TAB") == true)
                if (!looksLikeTab) continue
                call.replace(MethodCallExpr(null, DISPLAY_ITEMS_HELPER, NodeList(scope.clone())))
                needsDisplayItemsHelper = true
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Rewrite CreativeModeTab.getDisplayItems() -> fillItemList helper",
                    "getDisplayItems()", DISPLAY_ITEMS_HELPER, Confidence.HIGH, RULE_CREATIVE_TAB_EVENT)
                changed = true
            }
            if (needsDisplayItemsHelper && primaryClass.methods.none { it.nameAsString == DISPLAY_ITEMS_HELPER }) {
                primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(DISPLAY_ITEMS_HELPER_SOURCE.trimIndent()))
            }
        }

        // 5. CreativeModeTabs.getDefaultTab() -> CreativeModeTab.TAB_BUILDING_BLOCKS
        if (hasImport(unit, CREATIVE_TABS_1201) && !isShadowedType(unit, "CreativeModeTabs")) {
            var replacedDefaultTab = false
            for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString == "getDefaultTab" && call.arguments.isEmpty() &&
                    call.scope.orElse(null)?.toString() == "CreativeModeTabs"
                ) {
                    call.replace(FieldAccessExpr(NameExpr("CreativeModeTab"), "TAB_BUILDING_BLOCKS"))
                    replacedDefaultTab = true
                    changes += Change(file, call.begin.map { it.line }.orElse(1),
                        "Rewrite CreativeModeTabs.getDefaultTab() -> CreativeModeTab.TAB_BUILDING_BLOCKS",
                        "CreativeModeTabs.getDefaultTab()", "CreativeModeTab.TAB_BUILDING_BLOCKS",
                        Confidence.HIGH, RULE_CREATIVE_TAB_EVENT)
                    changed = true
                }
            }
            if (replacedDefaultTab) {
                ensureImport(unit, CREATIVE_TAB_1192)
                if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "CreativeModeTabs" }) {
                    unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == CREATIVE_TABS_1201 }.forEach { it.remove() }
                }
            }
        }

        // 6. Static BuildCreativeModeTabContentsEvent subscriber -> Item.Properties().tab(CreativeModeTab.TAB_*)
        //    or custom/cross-mod BuildCreativeModeTabContentsEvent subscriber -> Forge 1.19.2 InterModComms bridge
        if (hasImport(unit, TAB_EVENT_FQN) && primaryClass != null) {
            val staticLowered = if (hasImport(unit, CREATIVE_TABS_1201) || hasItemWildcard) {
                rewriteStaticCreativeTabSubscriber(file, unit, primaryClass, changes, refusals, removedTabHandlers)
            } else {
                false
            }
            if (staticLowered) {
                changed = true
            } else {
                val imcLowered = rewriteCrossModCreativeTabSubscriber(file, unit, primaryClass, changes, refusals)
                changed = imcLowered || changed
            }
        }

        // 7. Remove dead unused 1.20.1 CreativeModeTabs import (e.g. left over from forward Hop 1 or shadowed user type)
        if (hasImport(unit, CREATIVE_TABS_1201)) {
            val ctAnalysis = Forge1201NameResolution.analyzeSourceReferences(
                file = file, unit = unit, srcFqn = CREATIVE_TABS_1201,
                hasExplicitImport = true, hasWildcardImport = false,
                sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
            )
            if (!ctAnalysis.hasAmbiguity && !ctAnalysis.hasMcRefs) {
                val deadImps = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == CREATIVE_TABS_1201 }
                deadImps.forEach { imp ->
                    changes += Change(file, imp.begin.map { it.line }.orElse(1),
                        "Remove unused 1.20.1 CreativeModeTabs import", CREATIVE_TABS_1201, "(removed)",
                        Confidence.HIGH, RULE_CREATIVE_TAB_EVENT)
                    imp.remove()
                }
                if (deadImps.isNotEmpty()) changed = true
            }
        }

        if (!changed) return RewriteOutcome(refusals = refusals)
        return RewriteOutcome(
            updatedSource = unit.toString(),
            changes = changes,
            refusals = refusals,
            removedTabHandlers = removedTabHandlers,
            replacedTabRegisters = replacedTabRegisters,
        )
    }

    private fun rewriteCustomCreativeModeTabs(
        file: Path,
        unit: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        replacedTabRegisters: MutableList<ReplacedTabRegister>,
    ): Boolean {
        val tabDrFields = cls.fields.filter { fd ->
            fd.commonType.asString() == "DeferredRegister<CreativeModeTab>" &&
                fd.variables.any { v ->
                    val init = v.initializer.orElse(null) as? MethodCallExpr
                    init?.nameAsString == "create" && init.arguments.size == 2 &&
                        init.getArgument(0).toString() == "Registries.CREATIVE_MODE_TAB"
                }
        }
        if (tabDrFields.isEmpty()) return false
        val drToModId = mutableMapOf<String, Expression>()
        for (fd in tabDrFields) {
            for (v in fd.variables) {
                val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (init.nameAsString == "create" && init.arguments.size == 2) {
                    drToModId[v.nameAsString] = init.getArgument(1).clone()
                }
            }
        }
        val drNames = drToModId.keys

        val regFields = cls.fields.filter { fd ->
            fd.commonType.asString() == "RegistryObject<CreativeModeTab>" &&
                fd.variables.any { v ->
                    val init = v.initializer.orElse(null) as? MethodCallExpr
                    init?.nameAsString == "register" && init.arguments.size == 2 &&
                        init.scope.orElse(null)?.toString() in drNames
                }
        }
        if (regFields.isEmpty()) return false

        var changed = false
        var needsAcceptHelpers = false
        val tabFieldNames = mutableListOf<String>()
        for (fd in regFields) {
            val v = fd.variables.singleOrNull() ?: continue
            val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
            val drName = init.scope.orElse(null)?.toString() ?: continue
            val modIdExpr = drToModId[drName] ?: continue
            val tabIdExpr = init.getArgument(0)
            val lam = init.getArgument(1) as? LambdaExpr ?: continue
            val buildCall = lam.body.findFirst(MethodCallExpr::class.java).orElse(null) ?: continue
            if (buildCall.nameAsString != "build" || buildCall.arguments.isNotEmpty()) continue

            val chain = mutableListOf<MethodCallExpr>()
            var cur: Expression? = buildCall.scope.orElse(null)
            while (cur is MethodCallExpr) {
                chain += cur
                cur = cur.scope.orElse(null)
            }
            val root = chain.lastOrNull() ?: continue
            if (root.nameAsString != "builder" || root.scope.orElse(null)?.toString() != "CreativeModeTab") {
                refusals += RuleRefusal(RULE_CREATIVE_TAB_EVENT, file, v.begin.map { it.line }.orElse(1),
                    "Unsupported CreativeModeTab registration shape for ${v.nameAsString}")
                continue
            }

            var iconExpr: Expression? = null
            var titleExpr: Expression? = null
            var displayLam: LambdaExpr? = null
            for (step in chain.dropLast(1)) {
                when (step.nameAsString) {
                    "icon" -> {
                        val iconArg = step.arguments.singleOrNull() as? LambdaExpr
                        iconExpr = iconArg?.expressionBody?.orElse(null)?.clone()
                            ?: iconArg?.body?.findFirst(com.github.javaparser.ast.stmt.ReturnStmt::class.java)?.orElse(null)?.expression?.orElse(null)?.clone()
                    }
                    "title" -> titleExpr = step.arguments.singleOrNull()?.clone()
                    "displayItems" -> displayLam = step.arguments.singleOrNull() as? LambdaExpr
                }
            }

            val anonBody = StringBuilder()
            if (iconExpr != null) {
                anonBody.append("@Override public net.minecraft.world.item.ItemStack makeIcon() { return ").append(iconExpr).append("; }\n")
            } else {
                anonBody.append("@Override public net.minecraft.world.item.ItemStack makeIcon() { return net.minecraft.world.item.ItemStack.EMPTY; }\n")
            }
            if (titleExpr != null) {
                anonBody.append("@Override public net.minecraft.network.chat.Component getDisplayName() { return ").append(titleExpr).append("; }\n")
            }
            if (displayLam != null && displayLam.parameters.size == 2) {
                val outParam = displayLam.parameters[1].nameAsString
                val bodyClone = displayLam.body.clone()
                for (acceptCall in bodyClone.findAll(MethodCallExpr::class.java).toList()) {
                    if (acceptCall.nameAsString == "accept" && acceptCall.scope.orElse(null)?.toString() == outParam && acceptCall.arguments.size == 1) {
                        acceptCall.replace(MethodCallExpr(null, "modporter\$acceptTabItem", NodeList(NameExpr("modporter\$items"), acceptCall.getArgument(0).clone())))
                        needsAcceptHelpers = true
                    }
                }
                val bodyText = if (bodyClone is BlockStmt) bodyClone.toString() else "{ $bodyClone }"
                val withSuper = if (bodyText.trimEnd().endsWith("}")) {
                    bodyText.trimEnd().dropLast(1) + "    super.fillItemList(modporter\$items);\n    this.modporter\$runExternalFillers(modporter\$items);\n}"
                } else {
                    "{ $bodyText; super.fillItemList(modporter\$items); this.modporter\$runExternalFillers(modporter\$items); }"
                }
                anonBody.append("@Override public void fillItemList(net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> modporter\$items) ")
                    .append(withSuper).append("\n")
            } else {
                anonBody.append("@Override public void fillItemList(net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> modporter\$items) { super.fillItemList(modporter\$items); this.modporter\$runExternalFillers(modporter\$items); }\n")
            }

            val fieldSrc = "public static final Modporter\$CreativeTab ${v.nameAsString} = new Modporter\$CreativeTab($modIdExpr, $tabIdExpr) {\n$anonBody};"
            val parsedField = com.github.javaparser.StaticJavaParser.parseBodyDeclaration(fieldSrc) as FieldDeclaration
            fd.replace(parsedField)
            tabFieldNames += v.nameAsString
            changes += Change(file, v.begin.map { it.line }.orElse(1),
                "Lower DeferredRegister<CreativeModeTab> ${v.nameAsString} -> native 1.19.2 Modporter\$CreativeTab handle with ResourceKey + IMC fillers",
                "CreativeModeTab.builder()", "new Modporter\$CreativeTab(...)", Confidence.HIGH, RULE_CREATIVE_TAB_EVENT)
            changed = true
        }

        if (!changed) return false

        if (cls.members.none { it is ClassOrInterfaceDeclaration && it.nameAsString == "Modporter\$CreativeTab" }) {
            cls.addMember(com.github.javaparser.StaticJavaParser.parseBodyDeclaration(MODPORTER_TAB_CLASS_SOURCE.trimIndent()))
        }

        if (needsAcceptHelpers && cls.methods.none { it.nameAsString == "modporter\$acceptTabItem" }) {
            cls.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(
                """private static void modporter${'$'}acceptTabItem(net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> items, net.minecraft.world.item.ItemStack stack) { if (!stack.isEmpty()) items.add(stack); }"""
            ))
            cls.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(
                """private static void modporter${'$'}acceptTabItem(net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> items, net.minecraft.world.level.ItemLike item) { if (item != null) items.add(new net.minecraft.world.item.ItemStack(item)); }"""
            ))
        }

        if (cls.methods.none { it.nameAsString == "modporter\$registerTabs" }) {
            val addFillerStmts = tabFieldNames.joinToString("\n                    ") { name ->
                "$name.modporter\$addExternalFiller(modporter\$out -> modporter\$cb.accept(new java.util.AbstractMap.SimpleImmutableEntry<>($name.getKey(), $name), modporter\$out));"
            }
            val regMethodSrc = """
                public static void modporter${'$'}registerTabs(net.minecraftforge.eventbus.api.IEventBus modporter${'$'}eventBus) {
                    modporter${'$'}eventBus.addListener((net.minecraftforge.fml.event.lifecycle.InterModProcessEvent modporter${'$'}event) -> {
                        modporter${'$'}event.getIMCStream("modporter:creative_tab_contents"::equals).forEach(modporter${'$'}msg -> {
                            Object modporter${'$'}payload = modporter${'$'}msg.messageSupplier().get();
                            if (modporter${'$'}payload instanceof java.util.function.BiConsumer) {
                                @SuppressWarnings("unchecked")
                                java.util.function.BiConsumer<java.util.Map.Entry<net.minecraft.resources.ResourceKey<net.minecraft.world.item.CreativeModeTab>, net.minecraft.world.item.CreativeModeTab>, java.util.function.Consumer<net.minecraft.world.item.ItemStack>> modporter${'$'}cb =
                                    (java.util.function.BiConsumer<java.util.Map.Entry<net.minecraft.resources.ResourceKey<net.minecraft.world.item.CreativeModeTab>, net.minecraft.world.item.CreativeModeTab>, java.util.function.Consumer<net.minecraft.world.item.ItemStack>>) modporter${'$'}payload;
                                $addFillerStmts
                            }
                        });
                    });
                }
            """.trimIndent()
            cls.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(regMethodSrc))
        }

        val pkgName = unit.packageDeclaration.orElse(null)?.nameAsString
        val ownerFqn = if (!pkgName.isNullOrBlank()) "$pkgName.${cls.nameAsString}" else cls.nameAsString
        for (drName in drNames) {
            replacedTabRegisters += ReplacedTabRegister(ownerFqn, cls.nameAsString, drName)
        }

        // Remove DeferredRegister<CreativeModeTab> field(s) and rewrite DR.register(eventBus) -> modporter$registerTabs(eventBus)
        for (dr in tabDrFields) dr.remove()
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString == "register" && call.arguments.size == 1 && call.scope.orElse(null)?.toString() in drNames) {
                call.replace(MethodCallExpr(null, "modporter\$registerTabs", NodeList(call.getArgument(0).clone())))
            }
        }
        // Clean unused imports
        for (impName in listOf(
            "net.minecraft.core.registries.Registries",
            "net.minecraft.world.item.CreativeModeTabs",
            "net.minecraftforge.registries.DeferredRegister",
            "net.minecraftforge.registries.RegistryObject",
        )) {
            val simple = impName.substringAfterLast('.')
            val stillUsed = unit.findAll(NameExpr::class.java).any { it.nameAsString == simple } ||
                unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple }
            if (!stillUsed) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == impName }.forEach { it.remove() }
            }
        }
        return true
    }

    private fun rewriteCrossModCreativeTabSubscriber(
        file: Path,
        unit: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val handlers = cls.methods.filter { md ->
            md.parameters.size == 1 && md.parameters[0].typeAsString == "BuildCreativeModeTabContentsEvent"
        }
        if (handlers.isEmpty()) return false
        for (md in handlers) {
            val bodyText = md.body.orElse(null)?.toString().orEmpty()
            if ("CreativeModeTabs." in bodyText) {
                if (refusals.none { it.ruleId == RULE_CREATIVE_TAB_EVENT && it.line == md.begin.map { p -> p.line }.orElse(1) }) {
                    refusals += RuleRefusal(
                        RULE_CREATIVE_TAB_EVENT,
                        file,
                        md.begin.map { p -> p.line }.orElse(1),
                        "Dynamic BuildCreativeModeTabContentsEvent handler referencing vanilla CreativeModeTabs cannot be lowered via InterModComms",
                    )
                }
                return false
            }
        }
        // Clear any earlier refusal from rewriteStaticCreativeTabSubscriber for these handlers
        val handlerLines = handlers.map { it.begin.map { p -> p.line }.orElse(1) }.toSet()
        refusals.removeAll { it.ruleId == RULE_CREATIVE_TAB_EVENT && it.line in handlerLines }

        if (cls.members.none { it is ClassOrInterfaceDeclaration && it.nameAsString == "Modporter\$CreativeTabEvent" }) {
            cls.addMember(com.github.javaparser.StaticJavaParser.parseBodyDeclaration(MODPORTER_TAB_EVENT_CLASS_SOURCE.trimIndent()))
        }

        val handlerNames = handlers.map { it.nameAsString }.toSet()
        var changed = false
        for (md in handlers) {
            md.parameters[0].setType("Modporter\$CreativeTabEvent")
            val isStatic = md.isStatic
            val hasSubscribe = md.annotations.any { it.nameAsString == "SubscribeEvent" }
            if (hasSubscribe) {
                md.annotations.removeAll { it.nameAsString == "SubscribeEvent" }
                val targetCall = if (isStatic) "${cls.nameAsString}.${md.nameAsString}" else "this.${md.nameAsString}"
                val wrapperSrc = """
                    @net.minecraftforge.eventbus.api.SubscribeEvent
                    public ${if (isStatic) "static " else ""}void modporter${'$'}enqueue_${md.nameAsString}(net.minecraftforge.fml.event.lifecycle.InterModEnqueueEvent modporter${'$'}e) {
                        java.util.function.BiConsumer<java.util.Map.Entry<net.minecraft.resources.ResourceKey<net.minecraft.world.item.CreativeModeTab>, net.minecraft.world.item.CreativeModeTab>, java.util.function.Consumer<net.minecraft.world.item.ItemStack>> modporter${'$'}cb =
                            (modporter${'$'}tab, modporter${'$'}out) -> $targetCall(new Modporter${'$'}CreativeTabEvent(modporter${'$'}tab.getKey(), modporter${'$'}tab.getValue(), modporter${'$'}out));
                        net.minecraftforge.fml.ModList.get().forEachModContainer((modporter${'$'}id, modporter${'$'}c) ->
                            net.minecraftforge.fml.InterModComms.sendTo(modporter${'$'}id, "modporter:creative_tab_contents", () -> modporter${'$'}cb));
                    }
                """.trimIndent()
                cls.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(wrapperSrc))
            }
            changes += Change(
                file, md.begin.map { it.line }.orElse(1),
                "Lower custom/cross-mod BuildCreativeModeTabContentsEvent ${md.nameAsString} -> Forge 1.19.2 InterModComms bridge",
                "BuildCreativeModeTabContentsEvent", "InterModComms(modporter:creative_tab_contents)",
                Confidence.HIGH, RULE_CREATIVE_TAB_EVENT,
            )
            changed = true
        }

        // Replace modBus.addListener(this::handler) / addListener(Owner::handler) with InterModEnqueueEvent IMC sender
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "addListener" || call.arguments.size != 1) continue
            val mref = call.getArgument(0) as? MethodReferenceExpr ?: continue
            if (mref.identifier !in handlerNames) continue
            val refScope = mref.scope.toString()
            if (refScope != "this" && refScope != cls.nameAsString) continue
            val targetCall = if (refScope == "this") "this.${mref.identifier}" else "${cls.nameAsString}.${mref.identifier}"
            val lambdaSrc = """
                (net.minecraftforge.fml.event.lifecycle.InterModEnqueueEvent modporter${'$'}e) -> {
                    java.util.function.BiConsumer<java.util.Map.Entry<net.minecraft.resources.ResourceKey<net.minecraft.world.item.CreativeModeTab>, net.minecraft.world.item.CreativeModeTab>, java.util.function.Consumer<net.minecraft.world.item.ItemStack>> modporter${'$'}cb =
                        (modporter${'$'}tab, modporter${'$'}out) -> $targetCall(new Modporter${'$'}CreativeTabEvent(modporter${'$'}tab.getKey(), modporter${'$'}tab.getValue(), modporter${'$'}out));
                    net.minecraftforge.fml.ModList.get().forEachModContainer((modporter${'$'}id, modporter${'$'}c) ->
                        net.minecraftforge.fml.InterModComms.sendTo(modporter${'$'}id, "modporter:creative_tab_contents", () -> modporter${'$'}cb));
                }
            """.trimIndent()
            call.setArgument(0, com.github.javaparser.StaticJavaParser.parseExpression(lambdaSrc))
            changed = true
        }

        unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == TAB_EVENT_FQN }.forEach { it.remove() }
        return changed
    }

    private fun rewriteStaticCreativeTabSubscriber(
        file: Path,
        unit: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        removedTabHandlers: MutableList<RemovedTabHandler>,
    ): Boolean {
        val handlers = cls.methods.filter { md ->
            md.isStatic && md.parameters.size == 1 && md.parameters[0].typeAsString == "BuildCreativeModeTabContentsEvent"
        }
        if (handlers.isEmpty()) return false
        val handler = handlers.singleOrNull() ?: run {
            refusals += RuleRefusal(RULE_CREATIVE_TAB_EVENT, file, handlers.first().begin.map { it.line }.orElse(1),
                "Multiple BuildCreativeModeTabContentsEvent handlers in one class cannot be statically lowered")
            return false
        }

        data class ItemRegistration(
            val holder: ClassOrInterfaceDeclaration,
            val lambda: LambdaExpr,
            val sharedGroupKey: String?,
        )

        // Map array field names (e.g. WANDS = new RegistryObject[] { A, B }) -> member field names
        val arrayMembers = mutableMapOf<String, List<String>>()
        val deferredRegisterMembers = mutableMapOf<String, MutableList<String>>()
        val registrations = mutableMapOf<String, ItemRegistration>()
        val ambiguousKeys = mutableSetOf<String>()
        val listMembers = mutableMapOf<String, MutableList<String>>()
        val listTrackerCalls = mutableMapOf<String, MutableList<Pair<MethodCallExpr, MethodCallExpr>>>() // listName -> [(wrapperCall, regCall)]
        val unprovableLists = mutableSetOf<String>()
        val trackHelperMethods = mutableMapOf<String, MethodDeclaration>()
        val nestedHolders = cls.members.filterIsInstance<ClassOrInterfaceDeclaration>().filter { it.isStatic }
        val nestedNames = nestedHolders.map { it.nameAsString }.toSet()
        val holders = listOf("" to cls) + nestedHolders.map { "${it.nameAsString}." to it }

        // Discover private static pass-through tracker helpers: helper(list, obj) { if (obj != null && !list.contains(obj)) list.add(obj); return obj; }
        for (md in cls.methods) {
            if (!md.isStatic || !md.isPrivate || md.parameters.size != 2) continue
            val p0 = md.parameters[0].nameAsString
            val p1 = md.parameters[1].nameAsString
            val body = md.body.orElse(null) ?: continue
            val stmts = body.statements
            if (stmts.size != 2) continue
            val ret = stmts[1] as? com.github.javaparser.ast.stmt.ReturnStmt ?: continue
            if ((ret.expression.orElse(null) as? NameExpr)?.nameAsString != p1) continue
            val ifStmt = stmts[0] as? IfStmt ?: continue
            if (ifStmt.elseStmt.isPresent) continue
            val thenStmts = if (ifStmt.thenStmt is BlockStmt) (ifStmt.thenStmt as BlockStmt).statements else listOf(ifStmt.thenStmt)
            val addStmt = thenStmts.singleOrNull() as? ExpressionStmt ?: continue
            val addCall = addStmt.expression as? MethodCallExpr ?: continue
            if (addCall.nameAsString != "add" || addCall.arguments.size != 1) continue
            if ((addCall.scope.orElse(null) as? NameExpr)?.nameAsString != p0) continue
            if ((addCall.getArgument(0) as? NameExpr)?.nameAsString != p1) continue
            trackHelperMethods[md.nameAsString] = md
        }

        fun recordRegistration(key: String, holder: ClassOrInterfaceDeclaration, lambda: LambdaExpr, sharedGroupKey: String?, drKey: String?) {
            if (registrations.put(key, ItemRegistration(holder, lambda, sharedGroupKey)) != null) {
                ambiguousKeys += key
            }
            if (drKey != null) {
                deferredRegisterMembers.getOrPut(drKey) { mutableListOf() }.add(key)
            }
        }

        var staticBlockCounter = 0
        for ((prefix, holder) in holders) {
            val itemDrFields = holder.fields.filter { fd -> fd.commonType.asString() == "DeferredRegister<Item>" }
                .flatMap { fd -> fd.variables.map { it.nameAsString } }.toSet()
            val trackerListFields = if (prefix.isEmpty()) {
                holder.fields.filter { fd ->
                    fd.isStatic && fd.isPrivate && fd.isFinal &&
                        fd.elementType.asString().replace(" ", "").let { t ->
                            t.endsWith("List<RegistryObject<?extendsItem>>") ||
                                t.endsWith("List<net.minecraftforge.registries.RegistryObject<?extendsnet.minecraft.world.item.Item>>")
                        }
                }.flatMap { fd -> fd.variables.map { it.nameAsString } }.toSet()
            } else emptySet()
            for (listName in trackerListFields) {
                var listIdx = 0
                val members = mutableListOf<String>()
                val wrappers = mutableListOf<Pair<MethodCallExpr, MethodCallExpr>>()
                val allRefs = cls.findAll(NameExpr::class.java).filter { it.nameAsString == listName }
                var valid = allRefs.isNotEmpty()
                for (ne in allRefs) {
                    val parent = ne.parentNode.orElse(null)
                    if (parent is ForEachStmt && parent.iterable === ne) {
                        val inHandler = parent.findAncestor(MethodDeclaration::class.java).orElse(null) === handler
                        if (!inHandler) valid = false
                        continue
                    }
                    if (parent is MethodCallExpr && parent.nameAsString in trackHelperMethods && parent.arguments.size == 2 && parent.getArgument(0) === ne) {
                        // Must be unconditional inside ctor or static initializer (not conditional)
                        val enclosingIf = parent.findAncestor(IfStmt::class.java).orElse(null)
                        val enclosingCond = parent.findAncestor(com.github.javaparser.ast.expr.ConditionalExpr::class.java).orElse(null)
                        val regCall = parent.getArgument(1) as? MethodCallExpr
                        val drName = regCall?.scope?.orElse(null)?.toString()
                        val lam = regCall?.arguments?.getOrNull(1) as? LambdaExpr
                        if (enclosingIf != null || enclosingCond != null || regCall == null ||
                            regCall.nameAsString != "register" || regCall.arguments.size != 2 ||
                            drName == null || drName !in itemDrFields || lam == null
                        ) {
                            valid = false
                        } else {
                            val key = "list#$listName#${listIdx++}"
                            members += key
                            wrappers += (parent to regCall)
                            recordRegistration(key, holder, lam, null, "$prefix$drName")
                        }
                        continue
                    }
                    valid = false
                }
                if (valid && members.isNotEmpty()) {
                    listMembers[listName] = members
                    listTrackerCalls[listName] = wrappers
                } else {
                    unprovableLists += listName
                }
            }
            for (fd in holder.fields) {
                for (v in fd.variables) {
                    val init = v.initializer.orElse(null)
                    if (prefix.isEmpty() && init is ArrayCreationExpr) {
                        val elems = init.initializer.orElse(null)?.values ?: continue
                        val names = elems.mapNotNull { (it as? NameExpr)?.nameAsString }
                        if (names.size == elems.size && names.isNotEmpty()) {
                            arrayMembers[v.nameAsString] = names
                        }
                    } else if (init is MethodCallExpr && init.nameAsString == "register" && init.arguments.size == 2) {
                        val drName = init.scope.orElse(null)?.toString()
                        val lam = init.getArgument(1) as? LambdaExpr ?: continue
                        val drKey = if (drName != null && drName in itemDrFields) "$prefix$drName" else null
                        recordRegistration("$prefix${v.nameAsString}", holder, lam, null, drKey)
                    }
                }
            }
            for (member in holder.members) {
                if (member !is InitializerDeclaration || !member.isStatic) continue
                val blockIdx = staticBlockCounter++
                val body = member.body
                val reassignedLocals = body.findAll(AssignExpr::class.java)
                    .mapNotNull { (it.target as? NameExpr)?.nameAsString }
                    .toSet()
                val localSupplierLambdas = mutableMapOf<String, LambdaExpr>()
                for (vd in body.findAll(VariableDeclarator::class.java)) {
                    val rawType = vd.typeAsString.substringBefore('<').trim()
                    if (rawType != "Supplier" && rawType != "java.util.function.Supplier") continue
                    val lam = vd.initializer.orElse(null) as? LambdaExpr ?: continue
                    if (vd.nameAsString in reassignedLocals) continue
                    localSupplierLambdas[vd.nameAsString] = lam
                }
                for (assign in body.findAll(AssignExpr::class.java)) {
                    val call = assign.value as? MethodCallExpr ?: continue
                    if (call.nameAsString != "register" || call.arguments.size != 2) continue
                    val drName = call.scope.orElse(null)?.toString() ?: continue
                    if (drName !in itemDrFields) continue
                    val key = when (val target = assign.target) {
                        is NameExpr -> "$prefix${target.nameAsString}"
                        is FieldAccessExpr -> {
                            val scopeName = (target.scope as? NameExpr)?.nameAsString
                            if (scopeName != null && scopeName in nestedNames) "$scopeName.${target.nameAsString}" else continue
                        }
                        else -> continue
                    }
                    val supplierArg = call.getArgument(1)
                    val (lam, sharedKey) = when (supplierArg) {
                        is LambdaExpr -> supplierArg to null
                        is NameExpr -> {
                            val localLam = localSupplierLambdas[supplierArg.nameAsString] ?: continue
                            localLam to "${prefix}static#$blockIdx:${supplierArg.nameAsString}"
                        }
                        else -> continue
                    }
                    recordRegistration(key, holder, lam, sharedKey, "$prefix$drName")
                }
            }
        }

        val itemToTab = linkedMapOf<String, String>()
        var allResolved = true

        fun resolveItemKey(expr: Expression): String? = when (expr) {
            is NameExpr -> expr.nameAsString
            is FieldAccessExpr -> {
                val scopeName = (expr.scope as? NameExpr)?.nameAsString
                if (scopeName != null && scopeName in nestedNames) "$scopeName.${expr.nameAsString}" else null
            }
            else -> null
        }

        fun processBranch(cond: Expression, body: com.github.javaparser.ast.stmt.Statement) {
            val bin = cond as? com.github.javaparser.ast.expr.BinaryExpr
            val tabConst = if (bin != null && bin.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS &&
                bin.left is MethodCallExpr && (bin.left as MethodCallExpr).nameAsString == "getTabKey"
            ) {
                val rhs = bin.right as? FieldAccessExpr
                if (rhs != null && rhs.scope.toString() == "CreativeModeTabs") VANILLA_TAB_MAP[rhs.nameAsString] else null
            } else null
            if (tabConst == null) {
                allResolved = false
                return
            }
            val stmts = if (body is BlockStmt) body.statements else listOf(body)
            for (s in stmts) {
                when (s) {
                    is ForEachStmt -> {
                        val iterName = (s.iterable as? NameExpr)?.nameAsString
                        val members = iterName?.let { arrayMembers[it] ?: if (it !in unprovableLists) listMembers[it] else null }
                        val loopVar = s.variable.variables.singleOrNull()?.nameAsString
                        val inner = (if (s.body is BlockStmt) (s.body as BlockStmt).statements else listOf(s.body))
                            .singleOrNull() as? ExpressionStmt
                        val acceptCall = inner?.expression as? MethodCallExpr
                        val acceptArg = acceptCall?.arguments?.singleOrNull()
                        val argMatchesVar = acceptArg != null && (
                            acceptArg.toString() == loopVar ||
                                (acceptArg is MethodCallExpr && acceptArg.nameAsString == "get" && acceptArg.arguments.isEmpty() &&
                                    (acceptArg.scope.orElse(null) as? NameExpr)?.nameAsString == loopVar)
                        )
                        if (members != null && loopVar != null && acceptCall?.nameAsString == "accept" && argMatchesVar) {
                            for (m in members) {
                                if (itemToTab.put(m, tabConst) != null && itemToTab[m] != tabConst) allResolved = false
                            }
                        } else {
                            allResolved = false
                        }
                    }
                    is ExpressionStmt -> {
                        val call = s.expression as? MethodCallExpr
                        val argKey = call?.arguments?.singleOrNull()?.let(::resolveItemKey)
                        if (call?.nameAsString == "accept" && argKey != null) {
                            if (itemToTab.put(argKey, tabConst) != null && itemToTab[argKey] != tabConst) allResolved = false
                        } else if (call?.nameAsString == "forEach" && call.arguments.size == 1) {
                            val entriesCall = call.scope.orElse(null) as? MethodCallExpr
                            val drName = (entriesCall?.scope?.orElse(null) as? NameExpr)?.nameAsString
                            val lam = call.getArgument(0) as? LambdaExpr
                            val lamParam = lam?.parameters?.singleOrNull()?.nameAsString
                            val lamBody = (lam?.body as? ExpressionStmt)?.expression as? MethodCallExpr ?: lam?.expressionBody?.orElse(null) as? MethodCallExpr
                            val lamArg = lamBody?.arguments?.singleOrNull() as? MethodCallExpr
                            val members = if (entriesCall?.nameAsString == "getEntries" && drName != null) deferredRegisterMembers[drName] else null
                            if (members != null && members.isNotEmpty() && lamParam != null &&
                                lamBody?.nameAsString == "accept" &&
                                lamArg?.nameAsString == "get" && lamArg.arguments.isEmpty() &&
                                (lamArg.scope.orElse(null) as? NameExpr)?.nameAsString == lamParam
                            ) {
                                // Require every registered item in this DeferredRegister to have a provable Item.Properties arg
                                val allProvable = members.all { f ->
                                    val lamInit = registrations[f]?.lambda
                                    val creation = lamInit?.body?.findFirst(ObjectCreationExpr::class.java)?.orElse(null)
                                    creation?.findAll(ObjectCreationExpr::class.java)?.any { it.typeAsString == "Item.Properties" } == true
                                }
                                if (!allProvable) {
                                    allResolved = false
                                } else {
                                    for (m in members) {
                                        if (itemToTab.put(m, tabConst) != null && itemToTab[m] != tabConst) allResolved = false
                                    }
                                }
                            } else {
                                allResolved = false
                            }
                        } else {
                            allResolved = false
                        }
                    }
                    else -> allResolved = false
                }
            }
        }

        val bodyStmts = handler.body.orElse(null)?.statements.orEmpty()
        for (stmt in bodyStmts) {
            var cur: IfStmt? = stmt as? IfStmt
            if (cur == null) { allResolved = false; break }
            while (cur != null) {
                processBranch(cur.condition, cur.thenStmt)
                val elseStmt = cur.elseStmt.orElse(null)
                cur = when (elseStmt) {
                    is IfStmt -> elseStmt
                    null -> null
                    else -> { allResolved = false; null }
                }
            }
        }

        // Fail-closed pre-validation BEFORE mutating AST:
        //  1) Every mapped item must resolve unambiguously to a registration.
        //  2) Any shared local Supplier<Item> group must have ALL its items mapped to the SAME tab.
        //  3) Every target lambda must have a patchable constructor creation arg.
        if (allResolved && itemToTab.isNotEmpty()) {
            for ((itemKey, tabConst) in itemToTab) {
                if (itemKey in ambiguousKeys) { allResolved = false; break }
                val reg = registrations[itemKey]
                if (reg == null) { allResolved = false; break }
                val sharedKey = reg.sharedGroupKey
                if (sharedKey != null) {
                    val peers = registrations.entries.filter { it.value.sharedGroupKey == sharedKey }.map { it.key }
                    if (peers.any { it !in itemToTab || itemToTab[it] != tabConst }) {
                        allResolved = false
                        break
                    }
                }
                val creation = reg.lambda.body.findFirst(ObjectCreationExpr::class.java).orElse(null)
                if (creation == null || creation.arguments.isEmpty()) {
                    allResolved = false
                    break
                }
            }
        }

        if (!allResolved || itemToTab.isEmpty()) {
            refusals += RuleRefusal(RULE_CREATIVE_TAB_EVENT, file, handler.begin.map { it.line }.orElse(1),
                "Dynamic or multi-tab BuildCreativeModeTabContentsEvent cannot be statically mapped to Item.Properties().tab(...)")
            return false
        }

        // Check whether each item field uses a dedicated Properties helper (e.g. propWand()) or inline new Item.Properties()
        // Key by reference identity (not Node.hashCode/equals) so mutating helper bodies never invalidates lookups.
        val propHelperUsage = IdentityHashMap<ClassOrInterfaceDeclaration, MutableMap<String, MutableSet<String>>>()
        for ((itemKey, tab) in itemToTab) {
            val reg = registrations[itemKey] ?: continue
            val creation = reg.lambda.body.findFirst(ObjectCreationExpr::class.java).orElse(null) ?: continue
            val firstArg = creation.arguments.firstOrNull() as? MethodCallExpr ?: continue
            if (!firstArg.scope.isPresent && firstArg.arguments.isEmpty()) {
                propHelperUsage
                    .computeIfAbsent(reg.holder) { mutableMapOf() }
                    .getOrPut(firstArg.nameAsString) { mutableSetOf() } += tab
            }
        }

        // Patch each target lambda at most once (by identity) while counting every mapped item
        val patchedHelpers = IdentityHashMap<ClassOrInterfaceDeclaration, MutableSet<String>>()
        val patchedLambdas = Collections.newSetFromMap(IdentityHashMap<LambdaExpr, Boolean>())
        var applied = 0
        for ((itemKey, tabConst) in itemToTab) {
            val reg = registrations[itemKey] ?: continue
            if (!patchedLambdas.add(reg.lambda)) {
                applied++
                continue
            }
            val creation = reg.lambda.body.findFirst(ObjectCreationExpr::class.java).orElse(null) ?: continue
            val propObj = creation.findAll(ObjectCreationExpr::class.java).firstOrNull { it.typeAsString == "Item.Properties" }
            val firstArg = creation.arguments.firstOrNull() ?: continue
            if (firstArg is MethodCallExpr && !firstArg.scope.isPresent && firstArg.arguments.isEmpty()) {
                val helperName = firstArg.nameAsString
                val tabsForHelper = propHelperUsage[reg.holder]?.get(helperName).orEmpty()
                val helperMd = reg.holder.methods.firstOrNull { it.nameAsString == helperName && it.parameters.isEmpty() }
                if (tabsForHelper.size == 1 && helperMd != null) {
                    val holderPatched = patchedHelpers.computeIfAbsent(reg.holder) { mutableSetOf() }
                    if (holderPatched.add(helperName)) {
                        val retExpr = helperMd.findFirst(com.github.javaparser.ast.stmt.ReturnStmt::class.java)
                            .orElse(null)?.expression?.orElse(null)
                        if (retExpr != null && ".tab(" !in retExpr.toString()) {
                            retExpr.replace(MethodCallExpr(retExpr.clone(), "tab", NodeList(FieldAccessExpr(NameExpr("CreativeModeTab"), tabConst))))
                            applied++
                        }
                    } else {
                        applied++
                    }
                } else {
                    creation.setArgument(0, MethodCallExpr(firstArg.clone(), "tab", NodeList(FieldAccessExpr(NameExpr("CreativeModeTab"), tabConst))))
                    applied++
                }
            } else if (propObj != null) {
                // Attach .tab(...) directly onto the outermost chain rooted at `new Item.Properties()`
                var rootExpr: Expression = propObj
                while (rootExpr.parentNode.orElse(null) is MethodCallExpr &&
                    (rootExpr.parentNode.get() as MethodCallExpr).scope.orElse(null) === rootExpr
                ) {
                    rootExpr = rootExpr.parentNode.get() as MethodCallExpr
                }
                if (".tab(" !in rootExpr.toString()) {
                    rootExpr.replace(MethodCallExpr(rootExpr.clone(), "tab", NodeList(FieldAccessExpr(NameExpr("CreativeModeTab"), tabConst))))
                }
                applied++
            } else if (".tab(" !in firstArg.toString()) {
                creation.setArgument(0, MethodCallExpr(firstArg.clone(), "tab", NodeList(FieldAccessExpr(NameExpr("CreativeModeTab"), tabConst))))
                applied++
            }
        }

        if (applied == 0) {
            refusals += RuleRefusal(RULE_CREATIVE_TAB_EVENT, file, handler.begin.map { it.line }.orElse(1),
                "Could not locate Item.Properties constructor argument for creative tab items")
            return false
        }

        // Unwrap tracker list calls back to bare DR.register(...) and remove dead list fields + helper methods
        val usedTrackerLists = itemToTab.keys.filter { it.startsWith("list#") }.map { it.substringAfter("list#").substringBefore('#') }.toSet()
        for (listName in usedTrackerLists) {
            listTrackerCalls[listName].orEmpty().forEach { (wrapper, regCall) ->
                if (wrapper.parentNode.isPresent) wrapper.replace(regCall.clone())
            }
            cls.fields.filter { fd -> fd.variables.any { it.nameAsString == listName } }.forEach { fd ->
                if (fd.variables.size == 1) fd.remove()
                else fd.variables.firstOrNull { it.nameAsString == listName }?.remove()
            }
        }
        for ((hName, hMd) in trackHelperMethods) {
            if (cls.findAll(MethodCallExpr::class.java).none { it.nameAsString == hName }) {
                hMd.remove()
            }
        }

        val handlerName = handler.nameAsString
        val pkgName = unit.packageDeclaration.orElse(null)?.nameAsString
        val ownerFqn = if (!pkgName.isNullOrBlank()) "$pkgName.${cls.nameAsString}" else cls.nameAsString
        removedTabHandlers += RemovedTabHandler(ownerFqn, cls.nameAsString, handlerName)
        handler.remove()
        // Remove any modBus.addListener(Owner::handlerName) registration lines in cls
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "addListener" || call.arguments.size != 1) continue
            val mref = call.getArgument(0) as? MethodReferenceExpr ?: continue
            if (mref.identifier != handlerName) continue
            val refScope = mref.scope.toString()
            if (refScope == cls.nameAsString || refScope == "this") {
                (call.parentNode.orElse(null) as? ExpressionStmt)?.remove()
            }
        }
        ensureImport(unit, CREATIVE_TAB_1192)
        unit.imports.filter { !it.isStatic && !it.isAsterisk && (it.nameAsString == TAB_EVENT_FQN || it.nameAsString == CREATIVE_TABS_1201) }
            .forEach { it.remove() }
        changes += Change(file, 1,
            "Lower BuildCreativeModeTabContentsEvent ($applied item(s)) -> Item.Properties().tab(CreativeModeTab.TAB_*)",
            "BuildCreativeModeTabContentsEvent", "Item.Properties().tab(...)", Confidence.HIGH, RULE_CREATIVE_TAB_EVENT)
        return true
    }
}

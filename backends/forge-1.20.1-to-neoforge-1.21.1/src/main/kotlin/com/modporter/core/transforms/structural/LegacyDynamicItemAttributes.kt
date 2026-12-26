package com.modporter.core.transforms.structural

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.transforms.util.JavaSourceText
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * In Forge 1.20.1, `IForgeItem#getAttributeModifiers(EquipmentSlot, ItemStack)` ran unconditionally
 * for every stack, even on swords/tools/armor with non-empty base modifiers. On NeoForge 1.21.1+
 * `IItemStackExtension#getAttributeModifiers()` short-circuits when `DataComponents.ATTRIBUTE_MODIFIERS`
 * is non-empty and never calls `Item#getDefaultAttributeModifiers(ItemStack)`, whereas
 * `CommonHooks.computeModifiedAttributes` always posts `ItemAttributeModifierEvent`.
 *
 * Classes that extend `Item` (directly or transitively within the project) and override
 * `getDefaultAttributeModifiers(ItemStack)` are marked with `<compatPkg>.LegacyDynamicItemAttributes.Provider`,
 * and a generated `ItemAttributeModifierEvent` subscriber applies their dynamic modifiers cleanly
 * with zero reflection.
 */
internal object LegacyDynamicItemAttributes {
    const val RULE_ID = "struct-legacy-dynamic-item-attributes"
    private const val CLASS_NAME = "LegacyDynamicItemAttributes"

    private val KNOWN_ITEM_BASES = setOf(
        "Item", "SwordItem", "TieredItem", "DiggerItem", "PickaxeItem", "AxeItem", "ShovelItem", "HoeItem",
        "ArmorItem", "BowItem", "CrossbowItem", "TridentItem", "ShieldItem", "ProjectileWeaponItem",
        "BlockItem", "ItemNameBlockItem", "FishingRodItem", "ShearsItem", "FlintAndSteelItem", "BrushItem",
        "MaceItem", "ElytraItem", "HorseArmorItem", "AnimalArmorItem", "Vanishable"
    )

    private val classDeclRegex = Regex(
        """(?m)\bclass\s+([A-Za-z_$][\w$]*)\s*(?:<[^>{}]*>)?\s+extends\s+([A-Za-z_$][\w$.]*)(?:\s*<[^>{}]*>)?(\s+implements\s+[^{]+)?\s*\{"""
    )
    private val methodRegex = Regex(
        """\bpublic\s+(?:net\.minecraft\.world\.item\.component\.)?ItemAttributeModifiers\s+getDefaultAttributeModifiers\s*\(\s*(?:final\s+)?(?:net\.minecraft\.world\.item\.)?ItemStack\s+[A-Za-z_$][\w$]*\s*\)"""
    )

    data class Result(val changes: List<Change>, val gates: List<String>)

    fun migrate(projectDir: Path, modId: String, compatPackageSupplier: () -> String, dryRun: Boolean): Result {
        val srcDir = projectDir.resolve("src/main/java")
        if (!srcDir.isDirectory()) return Result(emptyList(), emptyList())
        val files = JavaSourceText.walkJavaSourceRoots(srcDir).use { paths ->
            paths.filter { it.extension == "java" }
                .filter { !it.invariantSeparatorsPathString.contains("/com/modporter/generated/") }
                .toList()
        }
        val sources = files.associateWith { runCatching { it.readText() }.getOrDefault("") }

        // Build simple-name inheritance map across the project.
        val superByClass = mutableMapOf<String, String>()
        for (source in sources.values) {
            val masked = JavaSourceText.maskCommentsAndLiterals(source)
            for (m in classDeclRegex.findAll(masked)) {
                val cls = m.groupValues[1]
                val sup = m.groupValues[2].substringAfterLast('.')
                superByClass[cls] = sup
            }
        }

        fun isItemSubclass(simpleName: String): Boolean {
            var current: String? = simpleName
            val visited = mutableSetOf<String>()
            while (current != null && visited.add(current)) {
                if (current in KNOWN_ITEM_BASES) return true
                current = superByClass[current]
            }
            return false
        }

        val candidates = mutableListOf<Pair<Path, String>>()
        for ((file, source) in sources) {
            val masked = JavaSourceText.maskCommentsAndLiterals(source)
            if (!methodRegex.containsMatchIn(masked)) continue
            if (masked.contains("$CLASS_NAME.Provider")) continue
            val m = classDeclRegex.find(masked) ?: continue
            val supSimple = m.groupValues[2].substringAfterLast('.')
            if (!isItemSubclass(supSimple)) continue
            candidates += file to source
        }
        if (candidates.isEmpty()) return Result(emptyList(), emptyList())

        val compatPackage = compatPackageSupplier()
        val marker = "$compatPackage.$CLASS_NAME.Provider"
        val changes = mutableListOf<Change>()

        for ((file, source) in candidates) {
            val masked = JavaSourceText.maskCommentsAndLiterals(source)
            val m = classDeclRegex.find(masked) ?: continue
            val bracePos = m.range.last
            val implGroup = m.groups[3]
            val updated = if (implGroup != null) {
                val insertAt = implGroup.range.last + 1
                source.substring(0, insertAt) + ", $marker" + source.substring(insertAt)
            } else {
                val insertAt = bracePos
                val prefix = source.substring(0, insertAt).trimEnd()
                "$prefix implements $marker " + source.substring(insertAt)
            }
            if (updated != source) {
                if (!dryRun) file.writeText(updated)
                changes += Change(
                    file, 1,
                    "Mark Item subclass overriding getDefaultAttributeModifiers(ItemStack) for ItemAttributeModifierEvent dispatch",
                    source, updated, Confidence.HIGH, RULE_ID
                )
            }
        }

        val helperPath = srcDir.resolve("${compatPackage.replace('.', '/')}/$CLASS_NAME.java")
        val helperSource = renderHelper(compatPackage, modId)
        val beforeHelper = if (helperPath.exists()) helperPath.readText() else ""
        if (beforeHelper != helperSource) {
            if (!dryRun) {
                helperPath.parent.createDirectories()
                helperPath.writeText(helperSource)
            }
            changes += Change(
                helperPath, 1,
                "Generate zero-reflection ItemAttributeModifierEvent bridge for dynamic Item modifiers",
                beforeHelper, helperSource, Confidence.HIGH, RULE_ID
            )
        }
        return Result(changes, emptyList())
    }

    private fun renderHelper(pkg: String, modId: String): String = """
        package $pkg;

        import net.minecraft.core.component.DataComponents;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.component.ItemAttributeModifiers;
        import net.neoforged.bus.api.SubscribeEvent;
        import net.neoforged.fml.common.EventBusSubscriber;
        import net.neoforged.neoforge.event.ItemAttributeModifierEvent;

        /**
         * Preserves Forge 1.20.1 unconditional per-stack attribute modifier dispatch for Item subclasses
         * whose base {@code DataComponents.ATTRIBUTE_MODIFIERS} component is already non-empty.
         */
        @EventBusSubscriber(modid = "$modId", bus = EventBusSubscriber.Bus.GAME)
        public final class $CLASS_NAME {
            private static final ThreadLocal<Boolean> ACTIVE = ThreadLocal.withInitial(() -> Boolean.FALSE);

            private $CLASS_NAME() {}

            /** Marker interface implemented by Item subclasses overriding {@code getDefaultAttributeModifiers(ItemStack)}. */
            public interface Provider {}

            @SubscribeEvent
            public static void onItemAttributeModifiers(ItemAttributeModifierEvent event) {
                if (Boolean.TRUE.equals(ACTIVE.get())) {
                    return;
                }
                ItemStack stack = event.getItemStack();
                if (!(stack.getItem() instanceof Provider)) {
                    return;
                }
                // Empty component already calls Item#getDefaultAttributeModifiers(stack) in IItemStackExtension.
                if (stack.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY).modifiers().isEmpty()) {
                    return;
                }
                ACTIVE.set(Boolean.TRUE);
                try {
                    ItemAttributeModifiers dynamic = stack.getItem().getDefaultAttributeModifiers(stack);
                    for (ItemAttributeModifiers.Entry entry : dynamic.modifiers()) {
                        event.replaceModifier(entry.attribute(), entry.modifier(), entry.slot());
                    }
                } finally {
                    ACTIVE.set(Boolean.FALSE);
                }
            }
        }
    """.trimIndent() + "\n"
}

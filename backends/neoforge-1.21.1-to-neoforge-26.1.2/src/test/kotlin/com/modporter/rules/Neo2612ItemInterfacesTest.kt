package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612ItemInterfaces
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ItemInterfacesTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, value: String) = root.resolve(name).also {
        it.parent.createDirectories(); it.writeText(value.trimIndent())
    }

    private data class Bound(val project: Path, val units: List<CompilationUnit>)

    @Test fun `an eligibility only item extension keeps its inherited tick and virtual dispatch`() {
        val adapter = """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.entity.LivingEntity;
            import net.neoforged.neoforge.common.extensions.IItemExtension;
            public interface Adapter extends IItemExtension {
                boolean eligible(ItemStack stack, LivingEntity wearer);
                @Override default boolean canElytraFly(ItemStack stack, LivingEntity wearer) {
                    return eligible(stack, wearer);
                }
            }
        """.trimIndent()
        val bound = bind("extension-flight", mapOf("example/Adapter.java" to adapter))
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612ItemInterfaces(bound.project, bound.units, mixins)
        val unit = bound.units.single()
        rule.plan(unit).forEach { it() }
        rule.lateActions(unit).forEach { it() }
        val text = LexicalPreservingPrinter.print(unit)
        assertContains(text, "LegacyElytraItem.InheritedTick")
        assertContains(text, "return eligible(stack, wearer);")
        assertTrue(JavaParser().parse(text).isSuccessful)
        assertEquals(setOf("LegacyElytraItem.java", "LegacyElytraFlight.java"),
            rule.generated().keys.map { it.name }.toSet())
        assertTrue(rule.notes().any { it.section == "Item extension flight" })

        val other = """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.entity.LivingEntity;
            interface Tick extends net.neoforged.neoforge.common.extensions.IItemExtension {
                @Override default boolean elytraFlightTick(ItemStack s, LivingEntity e, int tick) { return true; }
            }
        """.trimIndent()
        val conflict = bind("overridden", mapOf("example/Tick.java" to other, "example/Adapter.java" to
            adapter.replace("extends IItemExtension", "extends Tick")))
        val before = conflict.units.map { it.toString() }
        assertFailsWith<IllegalArgumentException> { Neo2612ItemInterfaces(conflict.project, conflict.units) }
        assertEquals(before, conflict.units.map { it.toString() })
    }

    @Test fun `non-mixin annotation Equipable class literals map to Equippable while mixins and executable literals fail closed`() {
        val okSource = """
            package example;
            import net.minecraft.world.item.Equipable;
            @interface TypeRegistration { Class<?> value(); }
            @TypeRegistration(value = Equipable.class)
            public class ExpandEquipable {}
        """.trimIndent()
        val bound = bind("equipable-annotation", mapOf("example/ExpandEquipable.java" to okSource))
        val rule = Neo2612ItemInterfaces(bound.project, bound.units)
        val unit = bound.units.single()
        rule.plan(unit).forEach { it() }
        val printed = LexicalPreservingPrinter.print(unit)
        assertContains(printed, "net.minecraft.world.item.equipment.Equippable.class")
        assertFalse(printed.contains("import net.minecraft.world.item.Equipable;"), printed)

        val mixinSource = """
            package example;
            import net.minecraft.world.item.Equipable;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(Equipable.class)
            public class EquipableMixin {}
        """.trimIndent()
        val mixinBound = bind("equipable-mixin", mapOf("example/EquipableMixin.java" to mixinSource))
        assertFailsWith<IllegalArgumentException> { Neo2612ItemInterfaces(mixinBound.project, mixinBound.units) }

        val runtimeLiteral = """
            package example;
            import net.minecraft.world.item.Equipable;
            public class Probe { Class<?> type() { return Equipable.class; } }
        """.trimIndent()
        val literalBound = bind("equipable-literal", mapOf("example/Probe.java" to runtimeLiteral))
        assertFailsWith<IllegalArgumentException> { Neo2612ItemInterfaces(literalBound.project, literalBound.units) }
    }

    @Test fun `Equipable constant equip sound and matching stack slot override transport cleanly while custom swap dynamic sound or conflicting slot refuse`() {
        val okSource = mapOf(
            "example/SoundHat.java" to """
                package example;
                import net.minecraft.core.Holder;
                import net.minecraft.sounds.SoundEvent;
                import net.minecraft.sounds.SoundEvents;
                import net.minecraft.world.entity.EquipmentSlot;
                import net.minecraft.world.item.Equipable;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.ItemStack;
                import net.neoforged.neoforge.common.extensions.IItemExtension;
                public class SoundHat extends Item implements Equipable, IItemExtension {
                    public SoundHat(Properties properties) { super(properties); }
                    @Override public EquipmentSlot getEquipmentSlot() { return EquipmentSlot.HEAD; }
                    @Override public Holder<SoundEvent> getEquipSound() { return SoundEvents.ARMOR_EQUIP_LEATHER; }
                    @Override public EquipmentSlot getEquipmentSlot(ItemStack stack) { return EquipmentSlot.HEAD; }
                }
            """
        )
        val bound = bind("equipable-sound-slot", okSource)
        val rule = Neo2612ItemInterfaces(bound.project, bound.units)
        val unit = bound.units.single()
        rule.plan(unit).forEach { it() }
        val printed = LexicalPreservingPrinter.print(unit)
        assertFalse(printed.contains("world.item.Equipable"), printed)
        assertFalse(printed.contains("implements Equipable"), printed)
        assertTrue(printed.contains("implements IItemExtension"), printed)
        assertTrue(printed.contains("LegacyItemInterfaces.equipable(properties, net.minecraft.world.entity.EquipmentSlot.HEAD, net.minecraft.sounds.SoundEvents.ARMOR_EQUIP_LEATHER)"), printed)
        assertFalse(printed.contains("public EquipmentSlot getEquipmentSlot()"), printed)
        assertTrue(printed.contains("public EquipmentSlot getEquipmentSlot(ItemStack stack) { return EquipmentSlot.HEAD; }"), printed)
        assertFalse(Regex("""@Override\s+public Holder<SoundEvent> getEquipSound\(\)""").containsMatchIn(printed), printed)
        assertTrue(printed.contains("public Holder<SoundEvent> getEquipSound() { return SoundEvents.ARMOR_EQUIP_LEATHER; }"), printed)
        val generated = rule.generated()
        assertEquals(setOf("LegacyItemInterfaces.java"), generated.keys.map { it.fileName.toString() }.toSet())

        val evalSources = mapOf(
            "example/SoundHat.java" to printed,
            "probe/SoundProbe.java" to """
                package probe;
                import com.modporter.generated.example.v2612.items.LegacyItemInterfaces;
                import net.minecraft.core.component.DataComponents;
                import net.minecraft.sounds.SoundEvents;
                import net.minecraft.world.entity.EquipmentSlot;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.equipment.Equippable;
                public final class SoundProbe {
                    public static String run() {
                        Item.Properties props = LegacyItemInterfaces.equipable(new Item.Properties(), EquipmentSlot.HEAD, SoundEvents.ARMOR_EQUIP_LEATHER);
                        Equippable eq = (Equippable) props.components.get(DataComponents.EQUIPPABLE);
                        if (eq.slot != EquipmentSlot.HEAD || eq.equipSound != SoundEvents.ARMOR_EQUIP_LEATHER) throw new AssertionError();
                        if (eq.dispensable || eq.swappable || eq.damageOnHurt) throw new AssertionError();
                        new example.SoundHat(new Item.Properties());
                        return "ok";
                    }
                }
            """
        )
        val root = temp.resolve("sound-runtime").createDirectories()
        val src = root.resolve("src").createDirectories()
        val classes = root.resolve("classes").createDirectories()
        val allSources = runtimeApi().toMutableMap()
        allSources.remove("probe/Wing.java")
        allSources.remove("probe/Probe.java")
        allSources["net/neoforged/neoforge/common/extensions/IItemExtension.java"] =
            "package net.neoforged.neoforge.common.extensions; public interface IItemExtension {}"
        for ((name, text) in generated) allSources["com/modporter/generated/example/v2612/items/${name.fileName}"] = text
        allSources.putAll(evalSources)
        allSources["example/SoundHat.java"] = printed.replace("public Holder<SoundEvent> getEquipSound()", "public net.minecraft.core.Holder<SoundEvent> getEquipSound()")
        val paths = allSources.map { (name, text) -> put(src, name, text) }
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics = javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>()
        compiler.getStandardFileManager(diagnostics, null, null).use { manager ->
            val task = compiler.getTask(null, manager, diagnostics, listOf("--release", "17", "-d", classes.toString()), null,
                manager.getJavaFileObjectsFromPaths(paths))
            assertTrue(task.call(), diagnostics.diagnostics.joinToString("\n"))
        }
        URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            assertEquals("ok", loader.loadClass("probe.SoundProbe").getMethod("run").invoke(null))
        }

        val negatives = mapOf(
            "custom-swap" to okSource.getValue("example/SoundHat.java").replace(
                "public EquipmentSlot getEquipmentSlot(ItemStack stack)",
                "public void swapWithEquipmentSlot() {} @Override public EquipmentSlot getEquipmentSlot(ItemStack stack)"
            ),
            "dynamic-sound" to okSource.getValue("example/SoundHat.java").replace(
                "return SoundEvents.ARMOR_EQUIP_LEATHER;",
                "return pickSound();"
            ).replace(
                "public EquipmentSlot getEquipmentSlot(ItemStack stack)",
                "private Holder<SoundEvent> pickSound() { return SoundEvents.ARMOR_EQUIP_LEATHER; } public EquipmentSlot getEquipmentSlot(ItemStack stack)"
            ),
            "non-vanilla-sound" to okSource.getValue("example/SoundHat.java").replace(
                "return SoundEvents.ARMOR_EQUIP_LEATHER;",
                "return CUSTOM_SOUND;"
            ).replace(
                "public SoundHat(Properties properties)",
                "private static final Holder<SoundEvent> CUSTOM_SOUND = SoundEvents.ARMOR_EQUIP_LEATHER; public SoundHat(Properties properties)"
            ),
            "conflicting-slot" to okSource.getValue("example/SoundHat.java").replace(
                "getEquipmentSlot(ItemStack stack) { return EquipmentSlot.HEAD; }",
                "getEquipmentSlot(ItemStack stack) { return EquipmentSlot.CHEST; }"
            ),
            "dynamic-slot" to okSource.getValue("example/SoundHat.java").replace(
                "getEquipmentSlot(ItemStack stack) { return EquipmentSlot.HEAD; }",
                "getEquipmentSlot(ItemStack stack) { return stack == null ? EquipmentSlot.HEAD : EquipmentSlot.CHEST; }"
            )
        )
        for ((name, badCode) in negatives) {
            val badBound = bind("equipable-neg-$name", mapOf("example/SoundHat.java" to badCode))
            val before = badBound.units.map { it.toString() }
            assertFailsWith<IllegalArgumentException>(name) { Neo2612ItemInterfaces(badBound.project, badBound.units) }
            assertEquals(before, badBound.units.map { it.toString() }, name)
        }
    }

    @Test fun `Equipable instanceof, pattern slot query, slot cast, and if-null Equipable get transport cleanly while invalid uses refuse`() {
        val okSource = """
            package example;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.Equipable;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public class Queries {
                public static boolean checkPlain(ItemStack stack) {
                    return stack.getItem() instanceof Equipable;
                }
                public static boolean checkPattern(ItemStack stack) {
                    return stack.getItem() instanceof Equipable eq && eq.getEquipmentSlot() == EquipmentSlot.HEAD;
                }
                public static EquipmentSlot castSlot(Item item) {
                    return ((Equipable) item).getEquipmentSlot();
                }
                public static EquipmentSlot lookupIf(ItemStack stack) {
                    Equipable eq = Equipable.get(stack);
                    if (eq != null) {
                        return eq.getEquipmentSlot();
                    }
                    return EquipmentSlot.MAINHAND;
                }
            }
        """.trimIndent()
        val bound = bind("equipable-queries", mapOf("example/Queries.java" to okSource))
        val rule = Neo2612ItemInterfaces(bound.project, bound.units)
        val unit = bound.units.single()
        rule.plan(unit).forEach { it() }
        val printed = LexicalPreservingPrinter.print(unit)
        assertContains(printed, "LegacyEquipableQueries.isEquipable(stack.getItem())")
        assertContains(printed, "LegacyEquipableQueries.equipableOf(stack.getItem()) instanceof net.minecraft.world.item.equipment.Equippable eq && eq.slot() == EquipmentSlot.HEAD")
        assertContains(printed, "LegacyEquipableQueries.equipmentSlotOrThrow(item)")
        assertContains(printed, "net.minecraft.world.item.equipment.Equippable eq = stack.get(net.minecraft.core.component.DataComponents.EQUIPPABLE);")
        assertContains(printed, "return eq.slot();")
        assertFalse(printed.contains("import net.minecraft.world.item.Equipable;"), printed)
        val generated = rule.generated()
        assertTrue(generated.keys.any { it.fileName.toString() == "LegacyEquipableQueries.java" })
        val helperText = generated.entries.single { it.key.fileName.toString() == "LegacyEquipableQueries.java" }.value
        assertFalse(helperText.contains("java.lang.reflect"), helperText)

        // Negative: non-Item instanceof Equipable, pattern calling non-slot method, bare cast
        val badNonItem = """
            package example;
            import net.minecraft.world.item.Equipable;
            public class Bad { boolean f(Object o) { return o instanceof Equipable; } }
        """.trimIndent()
        assertFailsWith<IllegalArgumentException> {
            val b = bind("equipable-bad-nonitem", mapOf("example/Bad.java" to badNonItem))
            Neo2612ItemInterfaces(b.project, b.units)
        }
        val badBareCast = """
            package example;
            import net.minecraft.world.item.Equipable;
            import net.minecraft.world.item.Item;
            public class Bad { Object f(Item i) { return (Equipable) i; } }
        """.trimIndent()
        assertFailsWith<IllegalArgumentException> {
            val b = bind("equipable-bad-cast", mapOf("example/Bad.java" to badBareCast))
            Neo2612ItemInterfaces(b.project, b.units)
        }
    }

    @Test fun `a class name containing Diving cannot claim an unrelated enchantment overload`() {
        val source = """
            package example;
            import net.minecraft.world.item.ItemStack;
            class DivingTool {
                int getEnchantmentLevel(ItemStack stack, String name) { return name.length(); }
            }
        """.trimIndent()
        val bound = bind("unrelated", mapOf("example/DivingTool.java" to source))
        val rule = Neo2612ItemInterfaces(bound.project, bound.units)
        assertTrue(rule.plan(bound.units.single()).isEmpty())
        assertTrue(rule.generated().isEmpty())
    }

    private fun bind(name: String, sources: Map<String, String>): Bound {
        val project = temp.resolve(name).createDirectories()
        val api = project.resolve("api").createDirectories()
        val src = project.resolve("src/main/java").createDirectories()
        put(project, "gradle.properties", "mod_id=example")
        oldApi().forEach { (path, text) -> put(api, path, text) }
        val paths = sources.map { (path, text) -> put(src, path, text) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(src, config))
        solver.add(ReflectionTypeSolver())
        return Bound(project, paths.map { LexicalPreservingPrinter.setup(JavaParser(config).parse(it).result.orElseThrow()) })
    }

    @Test fun `item extension defaults preserve delegate identity for stacks and instantiate templates once`() {
        val project = bind("extensions", mapOf(
            "example/Adapter.java" to """
                package example;
                import net.minecraft.core.Holder;
                import net.minecraft.world.item.ItemStack;
                import net.minecraft.world.item.enchantment.Enchantment;
                import net.neoforged.neoforge.common.ItemAbility;
                import net.neoforged.neoforge.common.extensions.IItemExtension;
                public interface Adapter extends IItemExtension {
                    boolean accepts(ItemStack first, ItemStack second);
                    int level(ItemStack stack);
                    @Override default boolean canPerformAction(ItemStack stack, ItemAbility action) {
                        boolean modporterInput = action != null;
                        return modporterInput && accepts(stack, stack);
                    }
                    @Override default int getEnchantmentLevel(ItemStack stack, Holder<Enchantment> enchantment) {
                        return level(stack);
                    }
                }
            """,
            "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> {}",
            "net/minecraft/world/item/enchantment/Enchantment.java" to "package net.minecraft.world.item.enchantment; public class Enchantment {}"
        ))
        val rule = Neo2612ItemInterfaces(project.project, project.units)
        project.units.forEach { u -> rule.plan(u).forEach { it() } }
        val code = LexicalPreservingPrinter.print(project.units.first())
        assertContains(code, "ItemInstance modporterInput_")
        assertContains(code, "accepts(stack, stack)")
        assertContains(code, "getEnchantmentLevel(net.minecraft.world.item.ItemInstance")
        val root = temp.resolve("check")
        val sources = mapOf(
            "example/Adapter.java" to code,
            "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> {}",
            "net/minecraft/world/item/enchantment/Enchantment.java" to "package net.minecraft.world.item.enchantment; public class Enchantment {}",
            "net/neoforged/neoforge/common/ItemAbility.java" to "package net.neoforged.neoforge.common; public class ItemAbility {}",
            "net/minecraft/world/item/ItemInstance.java" to "package net.minecraft.world.item; public interface ItemInstance {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack implements ItemInstance { public int count; }",
            "net/minecraft/world/item/ItemStackTemplate.java" to """
                package net.minecraft.world.item;
                public class ItemStackTemplate implements ItemInstance {
                    public int calls;
                    public ItemStack create() { calls++; ItemStack stack = new ItemStack(); stack.count = 7; return stack; }
                }
            """,
            "net/neoforged/neoforge/common/extensions/IItemExtension.java" to """
                package net.neoforged.neoforge.common.extensions;
                public interface IItemExtension {
                    boolean canPerformAction(net.minecraft.world.item.ItemInstance s, net.neoforged.neoforge.common.ItemAbility a);
                    int getEnchantmentLevel(net.minecraft.world.item.ItemInstance s, net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment> e);
                }
            """,
            "example/Run.java" to """
                package example;
                import net.minecraft.world.item.*;
                import net.neoforged.neoforge.common.ItemAbility;
                public class Run implements Adapter {
                    ItemStack seen;
                    public boolean accepts(ItemStack a, ItemStack b) { seen = a; return a == b; }
                    public int level(ItemStack stack) { return stack.count; }
                    public static void test() {
                        Run mod = new Run();
                        ItemStack s = new ItemStack();
                        ItemStackTemplate t = new ItemStackTemplate();
                        if (!mod.canPerformAction(s, new ItemAbility()) || mod.seen != s) throw new AssertionError();
                        if (!mod.canPerformAction(t, new ItemAbility()) || mod.seen.count != 7 || t.calls != 1) throw new AssertionError();
                        if (mod.getEnchantmentLevel(t, null) != 7 || t.calls != 2) throw new AssertionError();
                        try { mod.canPerformAction(new ItemInstance(){}, new ItemAbility()); throw new AssertionError(); }
                        catch (IllegalArgumentException expected) {}
                    }
                }
            """
        )
        val paths = sources.map { (name, text) -> put(root, name, text).toString() }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", *paths.toTypedArray()))
        URLClassLoader(arrayOf(root.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use {
            it.loadClass("example.Run").getMethod("test").invoke(null)
        }
    }

    @Test fun `armor elytra using ElytraItem isFlyEnabled transports durability check and removes ElytraItem import`() {
        val sources = mapOf(
            "example/ArmoredWing.java" to """
                package example;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.item.ArmorItem;
                import net.minecraft.world.item.ElytraItem;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.ItemStack;
                public class ArmoredWing extends ArmorItem {
                    public ArmoredWing(Item.Properties properties) { super(properties); }
                    @Override public boolean canElytraFly(ItemStack stack, LivingEntity entity) {
                        return ElytraItem.isFlyEnabled(stack);
                    }
                    @Override public boolean elytraFlightTick(ItemStack stack, LivingEntity entity, int flightTicks) {
                        return true;
                    }
                }
            """
        )
        val bound = bind("elytra-is-fly-enabled", sources)
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612ItemInterfaces(bound.project, bound.units, mixins)
        for (unit in bound.units) rule.plan(unit).forEach { it() }
        for (unit in bound.units) rule.lateActions(unit).forEach { it() }
        val printed = LexicalPreservingPrinter.print(bound.units.single())
        assertTrue(printed.contains("LegacyItemInterfaces.glider(properties)"), printed)
        assertTrue(printed.contains("LegacyElytraItem"), printed)
        assertTrue(printed.contains("stack.getDamageValue() < stack.getMaxDamage() - 1"), printed)
        assertFalse(printed.contains("world.item.ElytraItem"), printed)
        assertFalse(printed.contains("ElytraItem.isFlyEnabled"), printed)

        val badSources = mapOf(
            "example/CustomWing.java" to """
                package example;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.item.ArmorItem;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.ItemStack;
                public class CustomWing extends ArmorItem {
                    public CustomWing(Item.Properties properties) { super(properties); }
                    @Override public boolean canElytraFly(ItemStack stack, LivingEntity entity) {
                        return !entity.level().isClientSide();
                    }
                    @Override public boolean elytraFlightTick(ItemStack stack, LivingEntity entity, int flightTicks) {
                        return true;
                    }
                }
            """
        )
        val badBound = bind("elytra-custom-neg", badSources)
        val badBefore = LexicalPreservingPrinter.print(badBound.units.single())
        val badMixins = Neo2612GeneratedMixins()
        assertFailsWith<IllegalArgumentException> {
            Neo2612ItemInterfaces(badBound.project, badBound.units, badMixins)
        }
        assertEquals(badBefore, LexicalPreservingPrinter.print(badBound.units.single()))
        assertTrue(badMixins.registered(badBound.project).isEmpty())
    }

    @Test fun `item interfaces keep source callbacks exact and generated flight avoids native durability`() {
        val bound = bind("positive", source())
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612ItemInterfaces(bound.project, bound.units, mixins)
        val notes = rule.notes()
        assertEquals(setOf("Legacy Equipable items", "Legacy item abilities", "Legacy chest-slot flight"), notes.map { it.section }.toSet())
        assertTrue(notes.single { it.section == "Legacy Equipable items" }.text.contains("dispenser use, right-click swapping and armour-hit damage disabled"))
        assertTrue(notes.single { it.section == "Legacy item abilities" }.text.contains("AXE_DIG, HOE_DIG, SHOVEL_DIG, PICKAXE_DIG and SWORD_DIG"))
        assertTrue(notes.single { it.section == "Legacy chest-slot flight" }.text.contains("Curios alternate-slot injectors take precedence"))
        for (unit in bound.units) rule.plan(unit).forEach { it() }
        for (unit in bound.units) rule.lateActions(unit).forEach { it() }
        val printed = bound.units.associate { unit ->
            val text = LexicalPreservingPrinter.print(unit)
            assertEquals(JavaParser().parse(unit.toString()).result.orElseThrow(), JavaParser().parse(text).result.orElseThrow(), text)
            unit.storage.orElseThrow().path.fileName.toString() to text
        }

        val items = printed.getValue("Items.java")
        assertFalse(items.contains("world.item.Equipable"), items)
        assertFalse(printed.getValue("Other.java").contains("world.item.Equipable"), printed.getValue("Other.java"))
        assertFalse(items.contains("implements Equipable"), items)
        assertTrue(items.contains("getEquipmentSlot(net.minecraft.world.item.ItemStack modporterStack)"), items)
        assertTrue(items.contains("LegacyItemInterfaces.equipable(properties, net.minecraft.world.entity.EquipmentSlot.HEAD)"), items)
        assertTrue(items.contains("return \"custom-use\";"), items)
        assertTrue(items.contains("canPerformAction(net.minecraft.world.item.ItemInstance stack"), items)
        for (set in listOf("DEFAULT_AXE_ACTIONS", "DEFAULT_HOE_ACTIONS", "DEFAULT_SHOVEL_ACTIONS", "DEFAULT_PICKAXE_ACTIONS", "DEFAULT_SWORD_ACTIONS")) {
            assertTrue(items.contains("LegacyItemAbilities.$set"), "$set was not transported:\n$items")
        }
        assertTrue(items.contains("ItemAbilities.DEFAULT_SHEARS_ACTIONS"), items)

        val wing = printed.getValue("Wing.java")
        assertTrue(wing.contains("LegacyItemInterfaces.glider(properties)"), wing)
        assertTrue(wing.contains("implements example.Other, com.modporter.generated.example.v2612.items.LegacyElytraItem") ||
            wing.contains("implements com.modporter.generated.example.v2612.items.LegacyElytraItem, example.Other"), wing)
        assertTrue(wing.contains("if (!entity.level().isClientSide())"), wing)
        assertFalse(wing.contains("hurtAndBreak"), wing)

        val livingMixin = printed.getValue("LivingMixin.java")
        assertTrue(livingMixin.contains("LegacyElytraFlight.elytraFlightTick(itemstack, entity, entity.fallFlyTicks)"), livingMixin)
        val localMixin = printed.getValue("LocalMixin.java")
        assertTrue(localMixin.contains(Neo2612ItemInterfaces.NEW_LOCAL_FLIGHT_TARGET), localMixin)
        assertFalse(localMixin.contains(Neo2612ItemInterfaces.OLD_LOCAL_FLIGHT_TARGET), localMixin)

        val generated = rule.generated()
        assertEquals(setOf("LegacyElytraFlight.java", "LegacyElytraItem.java", "LegacyItemAbilities.java", "LegacyItemInterfaces.java"),
            generated.keys.map { it.fileName.toString() }.toSet())
        val interfaces = generated.entries.single { it.key.fileName.toString() == "LegacyItemInterfaces.java" }.value
        for (flag in listOf("setDispensable(false)", "setSwappable(false)", "setDamageOnHurt(false)")) assertTrue(flag in interfaces, interfaces)
        val abilities = generated.entries.single { it.key.fileName.toString() == "LegacyItemAbilities.java" }.value
        for (ability in listOf("AXE_DIG", "HOE_DIG", "SHOVEL_DIG", "PICKAXE_DIG", "SWORD_DIG")) assertTrue(ability in abilities, abilities)

        val registered = mixins.registered(bound.project)
        assertEquals(setOf("LegacyElytraFlightMixin", "LegacyElytraStartMixin"), registered.map { it.name }.toSet())
        val tick = registered.single { it.name == "LegacyElytraFlightMixin" }
        assertEquals(Neo2612ItemInterfaces.LIVING_SHA256, tick.targetSourceSha256)
        assertTrue("callback.isCancelled()" in tick.source, tick.source)
        assertFalse("hurtAndBreak" in tick.source, tick.source)
        val start = registered.single { it.name == "LegacyElytraStartMixin" }
        assertEquals(Neo2612ItemInterfaces.PLAYER_SHA256, start.targetSourceSha256)
        assertTrue("priority = 900" in start.source, start.source)
        assertFalse("@MODID@" in tick.source + start.source)

        compileAndEvaluate(
            generated.values.associateBy { Regex("public (?:final )?(?:class|interface) (\\w+)").find(it)!!.groupValues[1] },
            mapOf("example/Items.java" to items, "example/Wing.java" to wing, "example/Other.java" to printed.getValue("Other.java"))
        )
    }

    @Test fun `unused item interface families emit no report notes`() {
        val bound = bind("unused", mapOf(
            "example/Plain.java" to """
                package example;
                import net.minecraft.world.item.Item;
                public final class Plain extends Item {
                    public Plain(Item.Properties properties) { super(properties); }
                }
            """
        ))
        val rule = Neo2612ItemInterfaces(bound.project, bound.units)
        assertTrue(rule.notes().isEmpty())
        assertTrue(rule.generated().isEmpty())
    }

    @Test fun `nullable equipable lookup preserves explicit slot priority and main-hand fallback`() {
        val fixture = bind("slot-lookup", mapOf("example/Slots.java" to """
            package example;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.Equipable;
            import net.minecraft.world.item.ItemStack;
            public class Slots {
                public static EquipmentSlot forItem(ItemStack stack) {
                    EquipmentSlot explicit = stack.getEquipmentSlot();
                    if (explicit != null) return explicit;
                    Equipable carrier = Equipable.get(stack);
                    return carrier != null ? carrier.getEquipmentSlot() : EquipmentSlot.MAINHAND;
                }
            }
        """))
        val unit = fixture.units.single()
        val rule = Neo2612ItemInterfaces(fixture.project, fixture.units)
        rule.plan(unit).forEach { it() }
        val output = LexicalPreservingPrinter.print(unit)
        assertEquals(JavaParser().parse(unit.toString()).result.orElseThrow(), JavaParser().parse(output).result.orElseThrow(), output)
        assertContains(output, "if (explicit != null) return explicit;")
        assertContains(output, "stack.get(net.minecraft.core.component.DataComponents.EQUIPPABLE)")
        assertContains(output, "carrier != null ? carrier.slot() : EquipmentSlot.MAINHAND")
        assertFalse(output.contains("Equipable"), output)
    }

    @Test fun `dynamic slots calls predicates priorities and generated collisions refuse before mutation`() {
        val cases = mapOf(
            "slot" to source().toMutableMap().also { files ->
                files["example/Items.java"] = files.getValue("example/Items.java").replace(
                    "return EquipmentSlot.HEAD;", "return chooseSlot();"
                ).replace("public String use()", "private EquipmentSlot chooseSlot() { return EquipmentSlot.HEAD; } public String use()")
            },
            "slot-field" to source().toMutableMap().also { files ->
                files["example/Items.java"] = files.getValue("example/Items.java").replace(
                    "public Hat(Item.Properties properties) { super(properties); }",
                    "private static final EquipmentSlot SLOT = EquipmentSlot.HEAD; public Hat(Item.Properties properties) { super(properties); }"
                ).replace("return EquipmentSlot.HEAD;", "return SLOT;")
            },
            "slot-call" to source().toMutableMap().also { files ->
                files["example/Items.java"] = files.getValue("example/Items.java").replace(
                    "public String use() { return \"custom-use\"; }",
                    "public EquipmentSlot mirror() { return getEquipmentSlot(); } public String use() { return \"custom-use\"; }"
                )
            },
            "flight" to source().toMutableMap().also { files ->
                files["example/Wing.java"] = files.getValue("example/Wing.java").replace(
                    "return entity.getItemBySlot(EquipmentSlot.CHEST).is(this);", "return true;"
                )
            },
            "priority" to source().toMutableMap().also { files ->
                files["example/LivingMixin.java"] = files.getValue("example/LivingMixin.java").replace(
                    "@Mixin(LivingEntity.class)", "@Mixin(value = LivingEntity.class, priority = 800)"
                )
            },
            "generated-collision" to source().toMutableMap().also { files ->
                files["com/modporter/generated/example/v2612/items/LegacyItemInterfaces.java"] =
                    "package com.modporter.generated.example.v2612.items; public final class LegacyItemInterfaces {}"
            }
        )
        for ((name, sources) in cases) {
            val bound = bind(name, sources)
            val before = bound.units.map { it.toString() }
            val mixins = Neo2612GeneratedMixins()
            assertFailsWith<IllegalArgumentException>(name) { Neo2612ItemInterfaces(bound.project, bound.units, mixins) }
            assertEquals(before, bound.units.map { it.toString() }, name)
            assertTrue(mixins.registered(bound.project).isEmpty(), name)
        }
    }

    private fun source() = mapOf(
        "example/Other.java" to "package example; import net.minecraft.world.item.Equipable; public interface Other {}",
        "example/Items.java" to """
            package example;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.Equipable;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.common.ItemAbilities;
            import net.neoforged.neoforge.common.ItemAbility;
            public class Items {
                public static class Hat extends Item implements Equipable {
                    public Hat(Item.Properties properties) { super(properties); }
                    @Override public EquipmentSlot getEquipmentSlot() { return EquipmentSlot.HEAD; }
                    public String use() { return "custom-use"; }
                }
                public static class Modes extends Item {
                    public Modes(Item.Properties properties) { super(properties); }
                    @Override public boolean canPerformAction(ItemStack stack, ItemAbility action) {
                        return switch (mode()) {
                            case 1 -> ItemAbilities.DEFAULT_AXE_ACTIONS.contains(action);
                            case 2 -> ItemAbilities.DEFAULT_PICKAXE_ACTIONS.contains(action);
                            case 3 -> ItemAbilities.DEFAULT_SHOVEL_ACTIONS.contains(action);
                            case 4 -> ItemAbilities.DEFAULT_HOE_ACTIONS.contains(action);
                            case 5 -> ItemAbilities.DEFAULT_SHEARS_ACTIONS.contains(action);
                            default -> ItemAbilities.DEFAULT_SWORD_ACTIONS.contains(action);
                        };
                    }
                    private int mode() { return 0; }
                }
            }
        """,
        "example/Wing.java" to """
            package example;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public class Wing extends ArmorItem implements example.Other {
                public Wing(Item.Properties properties) { super(properties); }
                @Override public boolean canElytraFly(ItemStack stack, LivingEntity entity) {
                    return entity.getItemBySlot(EquipmentSlot.CHEST).is(this);
                }
                @Override public boolean elytraFlightTick(ItemStack stack, LivingEntity entity, int flightTicks) {
                    if (!entity.level().isClientSide()) {
                        if ((flightTicks + 1) % 10 == 0) entity.event();
                    }
                    return true;
                }
            }
        """,
        "example/LivingMixin.java" to """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(LivingEntity.class)
            public abstract class LivingMixin {
                @Inject(method = "updateFallFlying", at = @At("HEAD"), cancellable = true)
                private void alternate(CallbackInfo callback) {
                    LivingEntity entity = (LivingEntity)(Object)this;
                    ItemStack itemstack = entity.getAlternate();
                    boolean flag = itemstack.elytraFlightTick(entity, entity.fallFlyTicks);
                    if (flag) callback.cancel();
                }
            }
        """,
        "example/PlayerMixin.java" to """
            package example;
            import net.minecraft.world.entity.player.Player;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(Player.class)
            public abstract class PlayerMixin {
                @Inject(method = "tryToStartFallFlying", at = @At("HEAD"), cancellable = true)
                private void alternate(CallbackInfoReturnable<Boolean> callback) {}
            }
        """,
        "example/LocalMixin.java" to """
            package example;
            import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
            import net.minecraft.client.player.LocalPlayer;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            @Mixin(LocalPlayer.class)
            public abstract class LocalMixin {
                @ModifyExpressionValue(method = "aiStep", at = @At(value = "INVOKE",
                    target = "${Neo2612ItemInterfaces.OLD_LOCAL_FLIGHT_TARGET}"))
                private boolean alternate(boolean original) { return original; }
            }
        """
    )

    private fun oldApi() = mapOf(
        "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> {}",
        "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public class SoundEvent {}",
        "net/minecraft/sounds/SoundEvents.java" to """
            package net.minecraft.sounds;
            import net.minecraft.core.Holder;
            public final class SoundEvents {
                public static final Holder<SoundEvent> ARMOR_EQUIP_LEATHER = new Holder<>() {};
            }
        """,
        "net/minecraft/world/entity/EquipmentSlot.java" to "package net.minecraft.world.entity; public enum EquipmentSlot { HEAD, CHEST, MAINHAND }",
        "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level { public boolean isClientSide() { return false; } }",
        "net/minecraft/world/entity/LivingEntity.java" to """
            package net.minecraft.world.entity;
            public class LivingEntity {
                public int fallFlyTicks;
                public net.minecraft.world.item.ItemStack getItemBySlot(EquipmentSlot slot) { return null; }
                public net.minecraft.world.item.ItemStack getAlternate() { return null; }
                public net.minecraft.world.level.Level level() { return new net.minecraft.world.level.Level(); }
                public void event() {}
            }
        """,
        "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity {}",
        "net/minecraft/client/player/LocalPlayer.java" to "package net.minecraft.client.player; public class LocalPlayer extends net.minecraft.world.entity.player.Player {}",
        "net/minecraft/world/item/ItemInstance.java" to "package net.minecraft.world.item; public interface ItemInstance {}",
        "net/minecraft/world/item/Item.java" to """
            package net.minecraft.world.item;
            public class Item implements net.neoforged.neoforge.common.extensions.IItemExtension {
                public static class Properties {}
                public Item(Properties properties) {}
            }
        """,
        "net/minecraft/world/item/ArmorItem.java" to """
            package net.minecraft.world.item;
            public class ArmorItem extends Item {
                public ArmorItem(Properties properties) { super(properties); }
            }
        """,
        "net/minecraft/world/item/Equipable.java" to """
            package net.minecraft.world.item;
            public interface Equipable {
                static Equipable get(ItemStack stack) { return null; }
                net.minecraft.world.entity.EquipmentSlot getEquipmentSlot();
            }
        """,
        "net/minecraft/world/item/ItemStack.java" to """
            package net.minecraft.world.item;
            public class ItemStack implements net.neoforged.neoforge.common.extensions.IItemStackExtension {
                public Item getItem() { return null; }
                public boolean is(Item item) { return false; }
                public net.minecraft.world.entity.EquipmentSlot getEquipmentSlot() { return null; }
            }
        """,
        "net/neoforged/neoforge/common/ItemAbility.java" to "package net.neoforged.neoforge.common; public final class ItemAbility {}",
        "net/neoforged/neoforge/common/ItemAbilities.java" to """
            package net.neoforged.neoforge.common;
            public final class ItemAbilities {
                public static final java.util.Set<ItemAbility> DEFAULT_AXE_ACTIONS = null;
                public static final java.util.Set<ItemAbility> DEFAULT_HOE_ACTIONS = null;
                public static final java.util.Set<ItemAbility> DEFAULT_SHOVEL_ACTIONS = null;
                public static final java.util.Set<ItemAbility> DEFAULT_PICKAXE_ACTIONS = null;
                public static final java.util.Set<ItemAbility> DEFAULT_SWORD_ACTIONS = null;
                public static final java.util.Set<ItemAbility> DEFAULT_SHEARS_ACTIONS = null;
            }
        """,
        "net/neoforged/neoforge/common/extensions/IItemExtension.java" to """
            package net.neoforged.neoforge.common.extensions;
            public interface IItemExtension {
                default boolean canPerformAction(net.minecraft.world.item.ItemStack stack, net.neoforged.neoforge.common.ItemAbility ability) { return false; }
                default boolean canElytraFly(net.minecraft.world.item.ItemStack stack, net.minecraft.world.entity.LivingEntity entity) { return false; }
                default boolean elytraFlightTick(net.minecraft.world.item.ItemStack stack, net.minecraft.world.entity.LivingEntity entity, int ticks) { return false; }
            }
        """,
        "net/minecraft/world/item/ElytraItem.java" to """
            package net.minecraft.world.item;
            public class ElytraItem extends Item {
                public ElytraItem(Properties properties) { super(properties); }
                public static boolean isFlyEnabled(ItemStack stack) { return true; }
            }
        """,
        "net/neoforged/neoforge/common/extensions/IItemStackExtension.java" to """
            package net.neoforged.neoforge.common.extensions;
            public interface IItemStackExtension {
                default boolean elytraFlightTick(net.minecraft.world.entity.LivingEntity entity, int ticks) { return false; }
            }
        """,
        "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?> value(); int priority() default 1000; }",
        "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; }",
        "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String method(); At at(); boolean cancellable() default false; }",
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo { public void cancel() {} }",
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfoReturnable<T> extends CallbackInfo {}",
        "com/llamalad7/mixinextras/injector/ModifyExpressionValue.java" to "package com.llamalad7.mixinextras.injector; public @interface ModifyExpressionValue { String method(); org.spongepowered.asm.mixin.injection.At at(); }"
    )

    /** Compiles and executes the generated helpers against small 26.1.2-shaped stubs. */
    private fun compileAndEvaluate(generated: Map<String, String>, transformed: Map<String, String>) {
        val root = temp.resolve("runtime").createDirectories()
        val src = root.resolve("src").createDirectories()
        val classes = root.resolve("classes").createDirectories()
        val sources = runtimeApi().toMutableMap()
        for ((name, text) in generated) sources["com/modporter/generated/example/v2612/items/$name.java"] = text
        sources.putAll(transformed)
        val sword = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacySwordItem.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", "com.modporter.generated.example.v2612.items")
        sources["com/modporter/generated/example/v2612/items/LegacySwordItem.java"] = sword
        val paths = sources.map { (name, text) -> put(src, name, text) }
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics = javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>()
        compiler.getStandardFileManager(diagnostics, null, null).use { manager ->
            val task = compiler.getTask(null, manager, diagnostics, listOf("--release", "17", "-d", classes.toString()), null,
                manager.getJavaFileObjectsFromPaths(paths))
            assertTrue(task.call(), diagnostics.diagnostics.joinToString("\n"))
        }
        URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            val result = loader.loadClass("probe.Probe").getMethod("run").invoke(null)
            assertEquals("ok", result)
        }
    }

    private fun runtimeApi() = mapOf(
        "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> {}",
        "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public class SoundEvent {}",
        "net/minecraft/sounds/SoundEvents.java" to """
            package net.minecraft.sounds;
            import net.minecraft.core.Holder;
            public final class SoundEvents {
                public static final Holder<SoundEvent> ARMOR_EQUIP_LEATHER = new Holder<>() {};
            }
        """,
        "net/minecraft/core/component/DataComponents.java" to """
            package net.minecraft.core.component; public final class DataComponents {
                public static final Object EQUIPPABLE = new Object(); public static final Object GLIDER = new Object();
            }
        """,
        "net/minecraft/util/Unit.java" to "package net.minecraft.util; public final class Unit { public static final Unit INSTANCE = new Unit(); private Unit() {} }",
        "net/minecraft/world/entity/EquipmentSlot.java" to "package net.minecraft.world.entity; public enum EquipmentSlot { HEAD, CHEST }",
        "net/minecraft/world/entity/LivingEntity.java" to """
            package net.minecraft.world.entity;
            public class LivingEntity {
                public final Level level; public int events; private net.minecraft.world.item.ItemStack chest;
                public LivingEntity(boolean client) { this.level = new Level(client); }
                public Level level() { return level; }
                public net.minecraft.world.item.ItemStack getItemBySlot(EquipmentSlot slot) { return chest; }
                public void event() { events++; }
                public static final class Level { private final boolean client; Level(boolean client) { this.client = client; } public boolean isClientSide() { return client; } }
            }
        """,
        "net/minecraft/world/item/ItemInstance.java" to "package net.minecraft.world.item; public interface ItemInstance {}",
        "net/minecraft/world/item/ToolMaterial.java" to "package net.minecraft.world.item; public final class ToolMaterial {}",
        "net/minecraft/tags/ItemTags.java" to "package net.minecraft.tags; public final class ItemTags { public static final Object SWORDS = new Object(); }",
        "net/minecraft/world/item/Item.java" to """
            package net.minecraft.world.item;
            public class Item {
                public static class Properties {
                    public final java.util.Map<Object,Object> components = new java.util.IdentityHashMap<>(); public int durability;
                    public <T> Properties component(Object key, T value) { components.put(key, value); return this; }
                }
                public static final class Holder { public boolean is(Object tag) { return false; } }
                public Item(Properties properties) {}
                public net.minecraft.world.entity.EquipmentSlot getEquipmentSlot(ItemStack stack) { return net.minecraft.world.entity.EquipmentSlot.HEAD; }
                public boolean canPerformAction(ItemInstance stack, net.neoforged.neoforge.common.ItemAbility ability) { return false; }
                public Holder builtInRegistryHolder() { return new Holder(); }
            }
        """,
        "net/minecraft/world/item/AxeItem.java" to "package net.minecraft.world.item; public class AxeItem extends Item { public AxeItem(Properties properties) { super(properties); } }",
        "net/minecraft/world/item/ArmorItem.java" to "package net.minecraft.world.item; public class ArmorItem extends Item { public ArmorItem(Properties properties) { super(properties); } }",
        "net/minecraft/world/item/ItemStack.java" to """
            package net.minecraft.world.item;
            public class ItemStack implements ItemInstance {
                private final Item item; public int damage;
                public ItemStack(Item item) { this.item = item; }
                public Item getItem() { return item; }
                public boolean is(Item expected) { return item == expected; }
                public boolean canPerformAction(net.neoforged.neoforge.common.ItemAbility ability) { return item.canPerformAction(this, ability); }
            }
        """,
        "net/minecraft/world/item/equipment/Equippable.java" to """
            package net.minecraft.world.item.equipment;
            public final class Equippable {
                public final net.minecraft.world.entity.EquipmentSlot slot; public final net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> equipSound; public final boolean dispensable, swappable, damageOnHurt;
                private Equippable(Builder b) { slot=b.slot; equipSound=b.equipSound; dispensable=b.dispensable; swappable=b.swappable; damageOnHurt=b.damageOnHurt; }
                public static Builder builder(net.minecraft.world.entity.EquipmentSlot slot) { return new Builder(slot); }
                public static final class Builder {
                    final net.minecraft.world.entity.EquipmentSlot slot; net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> equipSound; boolean dispensable=true, swappable=true, damageOnHurt=true;
                    Builder(net.minecraft.world.entity.EquipmentSlot slot) { this.slot=slot; }
                    public Builder setEquipSound(net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> value) { equipSound=value; return this; }
                    public Builder setDispensable(boolean value) { dispensable=value; return this; }
                    public Builder setSwappable(boolean value) { swappable=value; return this; }
                    public Builder setDamageOnHurt(boolean value) { damageOnHurt=value; return this; }
                    public Equippable build() { return new Equippable(this); }
                }
            }
        """,
        "net/neoforged/neoforge/common/ItemAbility.java" to """
            package net.neoforged.neoforge.common;
            public final class ItemAbility {
                private static final java.util.Map<String,ItemAbility> VALUES = new java.util.HashMap<>();
                public final String name; private ItemAbility(String name) { this.name=name; }
                public static ItemAbility get(String name) { return VALUES.computeIfAbsent(name, ItemAbility::new); }
            }
        """,
        "net/neoforged/neoforge/common/ItemAbilities.java" to """
            package net.neoforged.neoforge.common;
            public final class ItemAbilities {
                public static final ItemAbility AXE_STRIP=ItemAbility.get("axe_strip"), AXE_SCRAPE=ItemAbility.get("axe_scrape"), AXE_WAX_OFF=ItemAbility.get("axe_wax_off");
                public static final ItemAbility HOE_TILL=ItemAbility.get("hoe_till"), SHOVEL_FLATTEN=ItemAbility.get("shovel_flatten"), SHOVEL_DOUSE=ItemAbility.get("shovel_douse");
                public static final ItemAbility SWORD_SWEEP=ItemAbility.get("sword_sweep");
                public static final java.util.Set<ItemAbility> DEFAULT_SHEARS_ACTIONS=java.util.Set.of();
            }
        """,
        "com/modporter/generated/example/v2612/items/LegacyTieredItem.java" to """
            package com.modporter.generated.example.v2612.items;
            public class LegacyTieredItem extends net.minecraft.world.item.Item {
                public LegacyTieredItem(net.minecraft.world.item.ToolMaterial material, Properties properties) { super(properties); }
            }
        """,
        "probe/Wing.java" to """
            package probe;
            public final class Wing extends net.minecraft.world.item.Item implements com.modporter.generated.example.v2612.items.LegacyElytraItem {
                public Wing() { super(new Properties()); }
                public boolean canElytraFly(net.minecraft.world.item.ItemStack stack, net.minecraft.world.entity.LivingEntity entity) { return true; }
                public boolean elytraFlightTick(net.minecraft.world.item.ItemStack stack, net.minecraft.world.entity.LivingEntity entity, int ticks) {
                    if (!entity.level().isClientSide() && (ticks + 1) % 10 == 0) entity.events++;
                    return true;
                }
            }
        """,
        "probe/Probe.java" to """
            package probe;
            import com.modporter.generated.example.v2612.items.*;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.equipment.Equippable;
            import net.neoforged.neoforge.common.*;
            public final class Probe {
                private static void check(boolean value) { if (!value) throw new AssertionError(); }
                private static boolean mode(int mode, ItemAbility ability) {
                    return switch (mode) {
                        case 1 -> LegacyItemAbilities.DEFAULT_AXE_ACTIONS.contains(ability);
                        case 2 -> LegacyItemAbilities.DEFAULT_PICKAXE_ACTIONS.contains(ability);
                        case 3 -> LegacyItemAbilities.DEFAULT_SHOVEL_ACTIONS.contains(ability);
                        case 4 -> LegacyItemAbilities.DEFAULT_HOE_ACTIONS.contains(ability);
                        default -> LegacyItemAbilities.DEFAULT_SWORD_ACTIONS.contains(ability);
                    };
                }
                public static String run() {
                    Item.Properties equip = LegacyItemInterfaces.equipable(new Item.Properties(), EquipmentSlot.HEAD);
                    Equippable component = (Equippable)equip.components.get(DataComponents.EQUIPPABLE);
                    check(component.slot == EquipmentSlot.HEAD && !component.dispensable && !component.swappable && !component.damageOnHurt);
                    Item.Properties glider = new Item.Properties(); glider.durability = 0; LegacyItemInterfaces.glider(glider);
                    check(glider.components.get(DataComponents.GLIDER) == net.minecraft.util.Unit.INSTANCE && glider.durability == 0);
                    check(mode(1, LegacyItemAbilities.AXE_DIG) && mode(2, LegacyItemAbilities.PICKAXE_DIG));
                    check(mode(3, LegacyItemAbilities.SHOVEL_DIG) && mode(4, LegacyItemAbilities.HOE_DIG));
                    check(mode(0, LegacyItemAbilities.SWORD_DIG) && mode(6, ItemAbilities.SWORD_SWEEP));
                    check(!mode(2, ItemAbilities.AXE_STRIP));
                    LegacySwordItem sword = new LegacySwordItem(new ToolMaterial(), new Item.Properties());
                    ItemStack swordStack = new ItemStack(sword);
                    check(sword.canPerformAction(swordStack, LegacyItemAbilities.SWORD_DIG));
                    check(sword.canPerformAction(swordStack, ItemAbilities.SWORD_SWEEP));
                    Wing wing = new Wing(); ItemStack stack = new ItemStack(wing);
                    net.minecraft.world.entity.LivingEntity server = new net.minecraft.world.entity.LivingEntity(false);
                    check(LegacyElytraFlight.canElytraFly(stack, server));
                    check(LegacyElytraFlight.elytraFlightTick(stack, server, 9));
                    check(server.events == 1 && stack.damage == 0);
                    net.minecraft.world.entity.LivingEntity client = new net.minecraft.world.entity.LivingEntity(true);
                    check(LegacyElytraFlight.elytraFlightTick(stack, client, 9));
                    check(client.events == 0 && stack.damage == 0);
                    return "ok";
                }
            }
        """
    )
}

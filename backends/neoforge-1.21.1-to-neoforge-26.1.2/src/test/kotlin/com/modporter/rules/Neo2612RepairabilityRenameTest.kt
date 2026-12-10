// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612MemberRenames
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Neo2612RepairabilityRenameTest {
    @TempDir lateinit var temp: Path

    // Old/new NeoForge extensions delegate stack -> item -> canRepair/canCombineRepair && isDamageable(stack).
    // Pins: old IItemStackExtension a10a6538..., IItemExtension f81d0c27..., Item c4f2c7b6...;
    // target IItemStackExtension 5742282e..., IItemExtension 77461fff..., Item ef86298f... .
    private fun api(target: Boolean): Map<String, String> {
        val query = if (target) "isCombineRepairable" else "isRepairable"
        val flag = if (target) "canCombineRepair" else "canRepair"
        val disable = if (target) "setNoCombineRepair" else "setNoRepair"
        return mapOf(
            "net/neoforged/neoforge/common/extensions/IItemExtension.java" to """
                package net.neoforged.neoforge.common.extensions;
                public interface IItemExtension { boolean $query(net.minecraft.world.item.ItemStack stack); }
            """,
            "net/neoforged/neoforge/common/extensions/IItemStackExtension.java" to """
                package net.neoforged.neoforge.common.extensions;
                public interface IItemStackExtension {
                    net.minecraft.world.item.ItemStack self();
                    default boolean $query() { return self().getItem().$query(self()); }
                }
            """,
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                public class Item implements net.neoforged.neoforge.common.extensions.IItemExtension {
                    protected final boolean $flag;
                    public Item(Properties properties) { this.$flag = properties.$flag; }
                    public boolean $query(ItemStack stack) { return $flag && isDamageable(stack); }
                    public boolean isDamageable(ItemStack stack) { return stack.damageable; }
                    public static class Properties {
                        private boolean $flag = true;
                        public Properties $disable() { $flag = false; return this; }
                    }
                }
            """,
            "net/minecraft/world/item/ItemStack.java" to """
                package net.minecraft.world.item;
                public final class ItemStack implements net.neoforged.neoforge.common.extensions.IItemStackExtension {
                    private final Item item;
                    public final boolean damageable, allowed;
                    public ItemStack(Item item, boolean damageable, boolean allowed) {
                        this.item = item; this.damageable = damageable; this.allowed = allowed;
                    }
                    public Item getItem() { return item; }
                    public ItemStack self() { return this; }
                }
            """
        ).mapValues { it.value.trimIndent() }
    }

    private val source = """
        package probe;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.ItemStack;
        import java.util.function.BooleanSupplier;
        import java.util.function.Predicate;
        import java.util.function.Supplier;
        public final class Driver {
            static int reads;
            static ItemStack selected;
            static ItemStack receiver() { reads++; return selected; }
            static class Special extends Item {
                Special(Properties properties) { super(properties); }
                @Override public boolean isRepairable(ItemStack stack) { return super.isRepairable(stack) && stack.allowed; }
            }
            static class Foreign { boolean isRepairable() { return true; } }
            public static String run() {
                Item.Properties properties = new Item.Properties();
                Supplier<Item.Properties> disable = properties::setNoRepair;
                boolean identity = disable.get() == properties;
                ItemStack disabled = new ItemStack(new Item(properties), true, true);
                Special special = new Special(new Item.Properties());
                ItemStack accepted = new ItemStack(special, true, true);
                ItemStack vetoed = new ItemStack(special, true, false);
                ItemStack undamageable = new ItemStack(special, false, true);
                Predicate<ItemStack> itemQuery = special::isRepairable;
                selected = accepted; reads = 0;
                BooleanSupplier bound = receiver()::isRepairable;
                selected = disabled;
                boolean captured = bound.getAsBoolean();
                selected = null;
                boolean nullAtCreation = false;
                try { BooleanSupplier unused = receiver()::isRepairable; }
                catch (NullPointerException expected) { nullAtCreation = true; }
                return identity + ":" + disabled.isRepairable() + ":" + itemQuery.test(accepted) + ":" +
                    vetoed.isRepairable() + ":" + undamageable.isRepairable() + ":" + captured + ":" + reads + ":" +
                    nullAtCreation + ":" + new Foreign().isRepairable();
            }
        }
    """.trimIndent()

    @Test fun `rename preserves virtual item dispatch stack flags reference capture null timing and foreign names`() {
        val apiRoot = temp.resolve("source-api").createDirectories()
        api(false).forEach { (name, text) -> put(apiRoot, name, text) }
        val sourceRoot = temp.resolve("source").createDirectories()
        put(sourceRoot, "probe/Driver.java", source)
        val solver = CombinedTypeSolver()
        val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiRoot, configuration))
        solver.add(JavaParserTypeSolver(sourceRoot, configuration))
        solver.add(ReflectionTypeSolver())
        val unit = LexicalPreservingPrinter.setup(JavaParser(configuration).parse(source).result.orElseThrow())
        val plan = Neo2612MemberRenames().plan(unit, solver)
        assertTrue(plan.isNotEmpty())
        plan.forEach { it.second() }
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val printed = Neo2612PrintedSource.restoreLostComments(unit, LexicalPreservingPrinter.print(unit), parser).first
        Neo2612PrintedSource.verify(unit, printed, parser)
        assertTrue("boolean isCombineRepairable(ItemStack stack)" in printed, printed)
        assertTrue("receiver()::isCombineRepairable" in printed, printed)
        assertTrue("properties::setNoCombineRepair" in printed, printed)
        assertTrue("new Foreign().isRepairable()" in printed, printed)
        val old = execute("legacy", api(false) + ("probe/Driver.java" to source))
        val target = execute("target", api(true) + ("probe/Driver.java" to printed))
        assertEquals(old, target)
        assertEquals("true:false:true:false:false:true:2:true:true", target)
    }

    private fun put(root: Path, name: String, text: String): Path = root.resolve(name).also {
        it.parent.createDirectories(); it.writeText(text)
    }

    private fun execute(name: String, sources: Map<String, String>): String {
        val root = temp.resolve(name).createDirectories()
        val classes = root.resolve("classes").createDirectories()
        val files = sources.map { (path, text) -> put(root, path, text) }
        val output = ByteArrayOutputStream()
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, output, output,
            *(listOf("-proc:none", "-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }).toTypedArray()),
            output.toString("UTF-8"))
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("probe.Driver").getMethod("run").invoke(null).toString()
        }
    }
}

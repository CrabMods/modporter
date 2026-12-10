package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BookEnchantingTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private fun pass(root: Path, api: Path, mixins: Neo2612GeneratedMixins): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins).apply(root)
    }
    private val sourceItem = """
        package example;
        import net.minecraft.world.item.*;
        public class SourceItem extends Item {
            private final boolean allow;
            public SourceItem(boolean allow) { this.allow=allow; }
            @Override public boolean isBookEnchantable(ItemStack stack, ItemStack book) {
                probe.Trace.add("hook:"+stack.name+":"+stack.damage+":"+stack.enchants+":"+stack.repair+":"+book.name);
                return allow && super.isBookEnchantable(first(stack), second(book));
            }
            private ItemStack first(ItemStack stack) { probe.Trace.add("first"); return stack; }
            private ItemStack second(ItemStack book) { probe.Trace.add("second"); return book; }
        }
    """.trimIndent()
    private val childItem = """
        package example;
        import net.minecraft.world.item.*;
        public class ChildItem extends SourceItem {
            public ChildItem() { super(false); }
            @Override public boolean isBookEnchantable(ItemStack stack, ItemStack book) {
                probe.Trace.add("child");
                return !super.isBookEnchantable(stack,book);
            }
        }
    """.trimIndent()
    private val callSites = """
        package example;
        import net.minecraft.world.item.*;
        public class Calls {
            public static Item receiver(Item value) { probe.Trace.add("receiver"); return value; }
            public static ItemStack argument(ItemStack value, String name) { probe.Trace.add(name); return value; }
            public static boolean direct(Item item, ItemStack stack, ItemStack book) { return receiver(item).isBookEnchantable(argument(stack,"stack"),argument(book,"book")); }
            public static boolean fromStack(ItemStack stack, ItemStack book) { return argument(stack,"stack").isBookEnchantable(argument(book,"book")); }
            public static boolean unrelated(Other item, ItemStack stack, ItemStack book) { return item.isBookEnchantable(stack, book); }
        }
        class Other { public boolean isBookEnchantable(ItemStack stack, ItemStack book) { return false; } }
    """.trimIndent()

    @Test fun `printed item callbacks and default callers preserve source order veto and pre-finalization stack state`() {
        val root = temp.resolve("project").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("source-api")
        files(false).forEach { (name, text) -> put(api, name, text) }
        val originals = mapOf("example/SourceItem.java" to sourceItem, "example/ChildItem.java" to childItem, "example/Calls.java" to callSites)
        val paths = originals.mapValues { (name, text) -> put(root, "src/main/java/$name", text) }
        val mixins = Neo2612GeneratedMixins()
        val result = pass(root, api, mixins)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val printed = paths.mapValues { it.value.readText() }
        assertTrue(printed.getValue("example/SourceItem.java").contains("implements com.modporter.generated.example.v2612.items.LegacyBookEnchantable"))
        assertTrue(printed.getValue("example/SourceItem.java").contains("LegacyBookEnchanting.defaultBookEnchantable(first(stack), second(book))"))
        assertTrue(printed.getValue("example/ChildItem.java").contains("!super.isBookEnchantable(stack,book)") || printed.getValue("example/ChildItem.java").contains("!super.isBookEnchantable(stack, book)"))
        assertTrue(printed.getValue("example/Calls.java").contains("item.isBookEnchantable(stack, book)")) // unrelated Other
        val mixin = mixins.registered(root).single { it.name == "LegacyBookEnchantingMixin" }
        assertEquals("net.minecraft.world.inventory.AnvilMenu", mixin.target)
        assertTrue(mixin.source.contains("ordinal = 4"))
        assertTrue(result.notes.any { "creative players" in it.text })
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/items").listDirectoryEntries("*.java")
            .associate { it.fileName.toString() to it.readText() }
        val before = compileAndRun(false, originals.values.toList())
        val after = compileAndRun(true, printed.values.toList() + generated.values)
        assertEquals(before, after)
        assertTrue(after.contains("hook:renamed:3:old:7:book"), after)
        assertTrue(after.contains("receiver,stack,book"), after)
        assertTrue(after.contains("child,hook:"), after)
    }

    @Test fun `default method reference refuses without rewriting source`() {
        val root = temp.resolve("reference").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("reference-api")
        files(false).forEach { (name, text) -> put(api, name, text) }
        val original = """
            package example;
            class Ref {
                java.util.function.BiPredicate<net.minecraft.world.item.ItemStack,net.minecraft.world.item.ItemStack> f(net.minecraft.world.item.Item item) {
                    return item::isBookEnchantable;
                }
            }
        """.trimIndent()
        val source = put(root, "src/main/java/example/Ref.java", original)
        val result = pass(root, api, Neo2612GeneratedMixins())
        assertTrue(result.errors.any { "captured-receiver" in it }, result.errors.joinToString())
        assertEquals(original, source.readText())
    }

    private fun compileAndRun(target: Boolean, sources: List<String>): String {
        val root = temp.resolve(if (target) "target-execution" else "source-execution").createDirectories()
        val inputs = files(target).toMutableMap()
        for (source in sources) {
            val pkg = Regex("package\\s+([\\w.]+)\\s*;").find(source)!!.groupValues[1]
            val type = Regex("public (?:final )?(?:class|interface) (\\w+)").find(source)!!.groupValues[1]
            inputs["${pkg.replace('.', '/')}/$type.java"] = source
        }
        val paths = inputs.map { (name, text) -> put(root, name, text).toString() }
        val classes = root.resolve("classes").createDirectories()
        val errors = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, errors, errors,
            *(listOf("-proc:none", "-d", classes.toString()) + paths).toTypedArray()), errors.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader -> loader.loadClass("probe.Driver").getMethod("run").invoke(null) as String }
    }

    private fun files(target: Boolean): Map<String, String> = buildMap {
        put("net/minecraft/core/component/DataComponents.java", "package net.minecraft.core.component; public class DataComponents {public static final String STORED_ENCHANTMENTS=\"stored\";}")
        if (!target) put("net/neoforged/neoforge/common/extensions/IItemExtension.java", "package net.neoforged.neoforge.common.extensions; public interface IItemExtension {default boolean isBookEnchantable(net.minecraft.world.item.ItemStack stack,net.minecraft.world.item.ItemStack book){return true;}}")
        put("net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item ${if (target) "" else "implements net.neoforged.neoforge.common.extensions.IItemExtension"} {}")
        val stackHook = if (target) "" else "public boolean isBookEnchantable(ItemStack book) {return item.isBookEnchantable(this,book);}"
        put("net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public static final ItemStack EMPTY=new ItemStack(new Item(),true,false,"empty");
                private final Item item;private final boolean empty;public boolean stored;
                public String name,enchants="old";public int damage=3,repair=7;
                public ItemStack(Item item,boolean empty,boolean stored,String name){this.item=item;this.empty=empty;this.stored=stored;this.name=name;}
                public boolean isEmpty(){return empty;}public boolean has(String component){return stored;}public Item getItem(){return item;}
                $stackHook
            }
        """)
        put("probe/Trace.java", "package probe; public class Trace {public static final java.util.List<String> entries=new java.util.ArrayList<>();public static void add(String s){entries.add(s);}}")
        val gate = if (target) "result=com.modporter.generated.example.v2612.items.LegacyBookEnchanting.beforeFinalization(result,book,usingBook);"
            else "if(usingBook&&!result.isBookEnchantable(book))result=ItemStack.EMPTY;"
        val defaults = if (target) "com.modporter.generated.example.v2612.items.LegacyBookEnchanting.defaultBookEnchantable(null,null)" else "new Item().isBookEnchantable(null,null)"
        put("probe/Driver.java", """
            package probe;
            import net.minecraft.world.item.*;
            public class Driver {
                public static String run() {
                    Trace.entries.clear();int cases=0;
                    for(Item item:new Item[]{new Item(),new example.SourceItem(false),new example.SourceItem(true),new example.ChildItem()})
                    for(boolean empty:new boolean[]{false,true})for(boolean stored:new boolean[]{false,true})for(boolean creative:new boolean[]{false,true})for(boolean mutate:new boolean[]{false,true}) {
                        ItemStack result=new ItemStack(item,false,false,"renamed"),book=new ItemStack(new Item(),empty,stored,"book");
                        boolean usingBook=!book.isEmpty()&&book.has(net.minecraft.core.component.DataComponents.STORED_ENCHANTMENTS);
                        if(mutate)book.stored=!book.stored;
                        int prior=Trace.entries.size();
                        $gate
                        if(!result.isEmpty()){result.repair=15;result.enchants="new";}
                        Trace.add("result:"+result.name+":"+creative+":"+result.repair+":"+result.enchants);cases++;
                        if((empty||!stored)&&Trace.entries.size()!=prior+1)throw new AssertionError("unrelated addition invoked hook");
                    }
                    Item item=new example.SourceItem(true);ItemStack stack=new ItemStack(item,false,false,"calls"),book=new ItemStack(new Item(),false,true,"book");
                    if(!example.Calls.direct(item,stack,book)||!example.Calls.fromStack(stack,book))throw new AssertionError("dispatch");
                    try{example.Calls.direct(null,stack,book);throw new AssertionError("null item");}catch(NullPointerException expected){}
                    try{example.Calls.fromStack(null,book);throw new AssertionError("null stack");}catch(NullPointerException expected){}
                    if(!($defaults))throw new AssertionError("default accepted null arguments");
                    if(cases!=64)throw new AssertionError("cases");return String.join(",",Trace.entries);
                }
            }
        """)
    }
}

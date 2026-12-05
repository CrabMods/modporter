package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612LootTables
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612LootTablesTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    @Test fun `removed static block loot conditions bind the provider instance while live accessors stay static`() {
        val fixture = blockMigrationFixture(temp, "block-loot-access", mapOf(
            "net/minecraft/data/loot/BlockLootSubProvider.java" to """
                package net.minecraft.data.loot;
                public abstract class BlockLootSubProvider {}
            """,
            "net/minecraft/world/level/storage/loot/predicates/LootItemCondition.java" to """
                package net.minecraft.world.level.storage.loot.predicates;
                public interface LootItemCondition { interface Builder {} }
            """,
            "org/spongepowered/asm/mixin/gen/Accessor.java" to """
                package org.spongepowered.asm.mixin.gen;
                public @interface Accessor { String value(); }
            """,
            "example/LootAccess.java" to """
                package example;
                import net.minecraft.data.loot.BlockLootSubProvider;
                import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.gen.Accessor;
                @Mixin(BlockLootSubProvider.class)
                public interface LootAccess {
                    @Accessor("HAS_SILK_TOUCH")
                    static LootItemCondition.Builder silk() { throw new AssertionError(); }
                    @Accessor("HAS_SHEARS_OR_SILK_TOUCH")
                    static LootItemCondition.Builder shearsOrSilk() { throw new AssertionError(); }
                    @Accessor("NORMAL_LEAVES_SAPLING_CHANCES")
                    static float[] chances() { throw new AssertionError(); }
                }
            """,
            "example/LootProvider.java" to """
                package example;
                import net.minecraft.data.loot.BlockLootSubProvider;
                final class LootProvider extends BlockLootSubProvider {
                    Object silk() { return LootAccess.silk(); }
                    Object combined() { return LootAccess.shearsOrSilk(); }
                    float[] chances() { return LootAccess.chances(); }
                }
            """))
        val rule = Neo2612LootTables(fixture.root, fixture.units, fixture.solver)
        fixture.units.flatMap(rule::plan).forEach { it() }
        val printed = fixture.printed()
        fixture.units.zip(printed).forEach { (unit, source) -> assertPrintMatches(unit, source) }
        val accessor = printed.single { "interface LootAccess" in it }
        assertContains(accessor, "@org.spongepowered.asm.mixin.gen.Invoker(\"hasSilkTouch\")")
        assertContains(accessor, "LootItemCondition.Builder silk();")
        assertContains(accessor, "@org.spongepowered.asm.mixin.gen.Invoker(\"hasShearsOrSilkTouch\")")
        assertContains(accessor, "static float[] chances()")
        val provider = printed.single { "class LootProvider" in it }
        assertContains(provider, "((example.LootAccess) (Object) this).silk()")
        assertContains(provider, "((example.LootAccess) (Object) this).shearsOrSilk()")
        assertContains(provider, "return LootAccess.chances();")
    }
    private fun pass(root: Path, api: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
    }
    private val calls = """
        package example;
        import net.minecraft.world.RandomizableContainer;
        import net.minecraft.nbt.CompoundTag;
        public class Calls {
            static RandomizableContainer receiver(RandomizableContainer c) {probe.Trace.add("receiver");return c;}
            static CompoundTag argument(CompoundTag t) {probe.Trace.add("argument");return t;}
            public static boolean load(RandomizableContainer c,CompoundTag t) {return receiver(c).tryLoadLootTable(argument(t));}
            public static boolean save(RandomizableContainer c,CompoundTag t) {return receiver(c).trySaveLootTable(argument(t));}
            public static boolean other(Other c,CompoundTag t) {return c.tryLoadLootTable(t);}
        }
        class Other {boolean tryLoadLootTable(CompoundTag t){return false;}}
    """.trimIndent()
    private val box = """
        package example;
        import net.minecraft.world.RandomizableContainer;
        import net.minecraft.nbt.CompoundTag;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.world.level.storage.loot.LootTable;
        public class Box implements RandomizableContainer {
            public ResourceKey<LootTable> table;public long seed;
            public ResourceKey<LootTable> getLootTable(){probe.Trace.add("getTable");return table;}
            public long getLootTableSeed(){probe.Trace.add("getSeed");return seed;}
            public void setLootTable(ResourceKey<LootTable> t){probe.Trace.add("setTable:"+t);table=t;}
            public void setLootTableSeed(long s){probe.Trace.add("setSeed:"+s);seed=s;}
            public boolean implicit(CompoundTag t){return tryLoadLootTable(t);}
        }
    """.trimIndent()

    @Test fun `printed compound calls preserve exact types existing state mutation callback and evaluation order`() {
        val root = temp.resolve("project").createDirectories(); put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api"); files(false).forEach { (name, text) -> put(api, name, text) }
        val callFile = put(root, "src/main/java/example/Calls.java", calls)
        val boxFile = put(root, "src/main/java/example/Box.java", box)
        val result = pass(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val printed = callFile.readText(); val printedBox = boxFile.readText()
        assertTrue(printed.contains("LegacyLootTables.tryLoadLootTable(receiver(c), argument(t))"), printed)
        assertTrue(printed.contains("LegacyLootTables.trySaveLootTable(receiver(c), argument(t))"), printed)
        assertTrue(printed.contains("return c.tryLoadLootTable(t);"), printed)
        assertTrue(printedBox.contains("LegacyLootTables.tryLoadLootTable(this, t)"), printedBox)
        val helper = root.resolve("src/main/java/com/modporter/generated/example/v2612/storage/LegacyLootTables.java").readText()
        val before = compileAndRun(false, listOf(calls, box))
        val after = compileAndRun(true, listOf(printed, printedBox, helper))
        assertEquals(before, after)
        assertTrue(after.contains("load:0:0:false:minecraft:old:99"), after)
        assertTrue(after.contains("load:2:0:true:minecraft:new:0"), after)
        assertTrue(after.contains("receiver,argument,setTable:minecraft:new,setSeed:0"), after)
        assertTrue(after.contains("save:true:minecraft:new:0:"), after)
    }

    @Test fun `source overrides captured references and implicit outer receivers refuse atomically`() {
        val cases = listOf(
            "override" to (box.replace("public boolean implicit", "@Override public boolean tryLoadLootTable(CompoundTag t){return false;} public boolean implicit") to "virtual compound hook"),
            "reference" to ("""
                package example;
                class Ref {java.util.function.Predicate<net.minecraft.nbt.CompoundTag> f(net.minecraft.world.RandomizableContainer c){return c::tryLoadLootTable;}}
            """ to "captured-receiver"),
            "outer" to (box.replace("public boolean implicit(CompoundTag t){return tryLoadLootTable(t);}",
                "class Inner {boolean load(CompoundTag t){return tryLoadLootTable(t);}}") to "qualified receiver")
        )
        for ((name, spec) in cases) {
            val root = temp.resolve(name).createDirectories(); put(root, "gradle.properties", "mod_id=example\n")
            val api = temp.resolve("$name-api"); files(false).forEach { (path, text) -> put(api, path, text) }
            val source = put(root, "src/main/java/example/${if (name == "reference") "Ref" else "Box"}.java", spec.first)
            val before = source.readText(); val result = pass(root, api)
            assertTrue(result.errors.any { spec.second in it }, "$name: ${result.errors.joinToString()}")
            assertEquals(before, source.readText(), name)
        }
    }

    @Test fun `inherited compound calls request source symbols without naming the vanilla container interface`() {
        val root = temp.resolve("inherited-only").createDirectories()
        put(root, "src/main/java/example/Inherited.java", """
            package example;
            class Inherited extends dependency.Base {
                boolean load(net.minecraft.nbt.CompoundTag tag) {return tryLoadLootTable(tag);}
            }
        """)
        assertTrue(Neo2612ApiTypesPass.needsSymbols(root))
    }

    private fun compileAndRun(target: Boolean, sources: List<String>): String {
        val root = temp.resolve(if (target) "target" else "source").createDirectories()
        val inputs = files(target).toMutableMap()
        for (source in sources) {
            val pkg = Regex("package\\s+([\\w.]+)\\s*;").find(source)!!.groupValues[1]
            val type = Regex("public (?:final )?class (\\w+)").find(source)!!.groupValues[1]
            inputs["${pkg.replace('.', '/')}/$type.java"] = source
        }
        val paths = inputs.map { (name, text) -> put(root, name, text).toString() }
        val classes = root.resolve("classes").createDirectories(); val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            *(listOf("-proc:none", "-d", classes.toString()) + paths).toTypedArray()), diagnostics.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { it.loadClass("probe.Driver").getMethod("run").invoke(null) as String }
    }

    private fun files(target: Boolean): Map<String, String> = buildMap {
        put("net/minecraft/nbt/Tag.java", "package net.minecraft.nbt; public interface Tag {int getId();}")
        for ((name, primitive, id) in listOf(Triple("StringTag", "String", 8), Triple("LongTag", "long", 4), Triple("IntTag", "int", 3), Triple("DoubleTag", "double", 6))) {
            put("net/minecraft/nbt/$name.java", "package net.minecraft.nbt; public record $name($primitive value) implements Tag {public int getId(){return $id;}}")
        }
        put("net/minecraft/nbt/CompoundTag.java", """
            package net.minecraft.nbt;
            public class CompoundTag implements Tag {
                public final java.util.Map<String,Tag> values=new java.util.TreeMap<>();
                public int getId(){return 10;}public Tag get(String key){return values.get(key);}
                public void put(String key,Tag tag){values.put(key,tag);}public void putString(String key,String value){put(key,new StringTag(value));}
                public void putLong(String key,long value){put(key,new LongTag(value));}
                public boolean contains(String key,int type){return get(key)!=null&&get(key).getId()==type;}
                public String getString(String key){return get(key) instanceof StringTag text?text.value():"";}
                public long getLong(String key){return get(key) instanceof LongTag number?number.value():0;}
                public String toString(){return values.toString();}
            }
        """)
        for (name in listOf("ResourceLocation", "Identifier")) put("net/minecraft/resources/$name.java", """
            package net.minecraft.resources;
            public record $name(String value) {public static $name parse(String value){if(value.contains(" "))throw new IllegalArgumentException("bad identifier");return new $name(value);}public String toString(){return value;}}
        """)
        put("net/minecraft/resources/ResourceKey.java", """
            package net.minecraft.resources;
            public record ResourceKey<T>(String id) {
                public static <T> ResourceKey<T> create(Object registry,Object id){return new ResourceKey<>(id.toString());}
                public Identifier identifier(){return new Identifier(id);}public ResourceLocation location(){return new ResourceLocation(id);}public String toString(){return id;}
            }
        """)
        put("net/minecraft/core/registries/Registries.java", "package net.minecraft.core.registries; public class Registries {public static final Object LOOT_TABLE=new Object();}")
        put("net/minecraft/world/level/storage/loot/LootTable.java", "package net.minecraft.world.level.storage.loot; public class LootTable {}")
        val methods = if (target) "" else """
            default boolean tryLoadLootTable(net.minecraft.nbt.CompoundTag tag) {
                if(tag.contains("LootTable",8)) {
                    setLootTable(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.LOOT_TABLE,net.minecraft.resources.ResourceLocation.parse(tag.getString("LootTable"))));
                    if(tag.contains("LootTableSeed",4))setLootTableSeed(tag.getLong("LootTableSeed"));else setLootTableSeed(0L);
                    return true;
                }return false;
            }
            default boolean trySaveLootTable(net.minecraft.nbt.CompoundTag tag) {
                net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> key=getLootTable();
                if(key==null)return false;
                tag.putString("LootTable",key.location().toString());long seed=getLootTableSeed();if(seed!=0L)tag.putLong("LootTableSeed",seed);return true;
            }
        """
        put("net/minecraft/world/RandomizableContainer.java", """
            package net.minecraft.world;
            public interface RandomizableContainer {
                net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> getLootTable();
                void setLootTable(net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> key);
                long getLootTableSeed();void setLootTableSeed(long seed);
                $methods
            }
        """)
        put("probe/Trace.java", "package probe; public class Trace {public static final java.util.List<String> entries=new java.util.ArrayList<>();public static void add(String s){entries.add(s);}}")
        put("probe/Driver.java", """
            package probe;
            import example.*;import net.minecraft.nbt.*;import net.minecraft.resources.*;
            public class Driver {
                static Box box(){Box b=new Box();b.table=new ResourceKey<>("minecraft:old");b.seed=99L;return b;}
                public static String run(){
                    java.util.List<String> results=new java.util.ArrayList<>();int cases=0;
                    Tag[] tables={null,new IntTag(7),new StringTag("minecraft:new"),new StringTag("bad id")};
                    Tag[] seeds={null,new IntTag(42),new DoubleTag(4.5),new LongTag(0),new LongTag(99),new LongTag(Long.MIN_VALUE),new LongTag(Long.MAX_VALUE)};
                    for(int i=0;i<tables.length;i++)for(int j=0;j<seeds.length;j++){
                        Box b=box();CompoundTag t=new CompoundTag();if(tables[i]!=null)t.put("LootTable",tables[i]);if(seeds[j]!=null)t.put("LootTableSeed",seeds[j]);
                        Trace.entries.clear();String value;try{value=""+Calls.load(b,t);}catch(IllegalArgumentException error){value="invalid";}
                        results.add("load:"+i+":"+j+":"+value+":"+b.table+":"+b.seed+":"+t+":"+String.join(",",Trace.entries));cases++;
                    }
                    for(boolean table:new boolean[]{false,true})for(long seed:new long[]{0,1,Long.MIN_VALUE,Long.MAX_VALUE})for(int kind=0;kind<3;kind++){
                        Box b=box();b.table=table?new ResourceKey<>("minecraft:new"):null;b.seed=seed;
                        CompoundTag t=kind==2?null:new CompoundTag();if(kind==1){t.putString("LootTable","minecraft:stale");t.putLong("LootTableSeed",123);t.putString("other","preserve");}
                        Trace.entries.clear();String value;try{value=""+Calls.save(b,t);}catch(NullPointerException error){value="nullTag";}
                        results.add("save:"+value+":"+b.table+":"+b.seed+":"+t+":"+String.join(",",Trace.entries));cases++;
                    }
                    for(boolean load:new boolean[]{false,true}){
                        Trace.entries.clear();try{if(load)Calls.load(null,null);else Calls.save(null,null);throw new AssertionError("null receiver");}catch(NullPointerException expected){}
                        results.add("null:"+String.join(",",Trace.entries));cases++;
                    }
                    Box b=box();CompoundTag empty=new CompoundTag();Trace.entries.clear();if(b.implicit(empty))throw new AssertionError("missing table");
                    results.add("implicit:"+b.table+":"+b.seed+":"+String.join(",",Trace.entries));cases++;
                    if(cases!=55)throw new AssertionError("cases="+cases);return String.join("\n",results);
                }
            }
        """)
    }
}

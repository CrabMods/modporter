package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.rules.neoforge1211to2612.Neo2612EntityQueries
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612EntityQueriesTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source.trimIndent()) }
    private data class Bound(val root: Path, val units: List<CompilationUnit>, val solver: CombinedTypeSolver, val parser: JavaParser)
    private fun bind(label: String, files: Map<String, String>): Bound {
        val root = temp.resolve(label).createDirectories(); put(root, "gradle.properties", "mod_id=example\n")
        val api = root.resolve("api"); api(false).forEach { (p, text) -> put(api, p, text) }
        val paths = files.map { (p, text) -> put(root, "src/main/java/$p", text) }
        val solver = CombinedTypeSolver(); val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        return Bound(root, paths.map { LexicalPreservingPrinter.setup(parser.parse(it).result.orElseThrow()) }, solver, parser)
    }

    private val calls = """
        package example;
        import net.minecraft.world.entity.*;
        import net.minecraft.world.item.ItemStack;
        public class Calls {
            static Entity receiver(Entity value){probe.Trace.add("receiver");return value;}
            public static String water(Entity value){return receiver(value).isInWaterOrBubble()+":"+receiver(value).isInWaterRainOrBubble();}
            public static String armor(LivingEntity value){
                ItemStack feet=value.peek(EquipmentSlot.FEET);
                Iterable<ItemStack> items=value.getArmorSlots();
                String text="";
                int index=0;
                for(ItemStack item:items){if(index++==0 && item!=feet)throw new AssertionError("stack identity");text+=item.id; if(item.id.equals("feet")) value.put(EquipmentSlot.HEAD,new ItemStack("changed"));}
                for(ItemStack item:value.getArmorSlots()) text+=":"+item.id;
                return text;
            }
            public static boolean other(Other value){return value.isInWaterOrBubble();}
            public static class Custom extends Mob {
                @Override public ItemStack getItemBySlot(EquipmentSlot slot){throw new AssertionError("source getArmorSlots bypasses this callback");}
                public boolean isInRain(){throw new AssertionError("source private rain body bypasses this unrelated public method");}
            }
        }
        class Other {boolean isInWaterOrBubble(){return true;}}
    """.trimIndent()

    @Test fun `printed queries preserve short circuit order four live slots stack identity and native store reads`() {
        val bound = bind("positive", mapOf("example/Calls.java" to calls))
        val unit = bound.units.single(); val receivers = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "receiver" }
        val mixins = Neo2612GeneratedMixins(); val rule = Neo2612EntityQueries(bound.root, bound.units, bound.solver, mixins)
        rule.plan(unit).forEach { it() }
        receivers.forEach { assertSame(unit, it.findCompilationUnit().orElse(null)) }
        val printed = Neo2612PrintedSource.restoreLostComments(unit, LexicalPreservingPrinter.print(unit), bound.parser).first
        Neo2612PrintedSource.verify(unit, printed, bound.parser)
        assertTrue(printed.contains("LegacyWaterQueries.isInWaterOrBubble(receiver(value))"), printed)
        assertTrue(printed.contains("LegacyArmorSlots.getArmorSlots(value)"), printed)
        assertTrue(printed.contains("return value.isInWaterOrBubble();"), printed)
        val generated = rule.generated() + mixins.javaSources(bound.root)
        val helper = generated.values.single { it.contains("class LegacyArmorSlots") }
        assertFalse(helper.contains("getItemBySlot"), helper)
        assertTrue(helper.contains("EquipmentSlot.FEET, EquipmentSlot.LEGS, EquipmentSlot.CHEST, EquipmentSlot.HEAD"), helper)
        assertEquals("5d7c1918f6471c88535d518b1406330f3f11be6a75678b83052ff5cd5c714357", mixins.registered(bound.root).single { it.name == "LegacyArmorSlotsAccessor" }.targetSourceSha256)
        assertEquals("f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd", mixins.registered(bound.root).single { it.name == "LegacyEntityRainInvoker" }.targetSourceSha256)
        val old = execute("old", false, calls, emptyMap())
        val target = execute("target", true, printed, generated)
        assertEquals(old, target)
        assertTrue(target.contains("feetlegschestchanged:feet:legs:chest:changed"), target)
        assertTrue(target.contains("callbacks=0"), target)
        assertTrue(target.contains("emptyemptyemptyempty:empty:empty:empty:empty"), target)
        assertTrue(target.endsWith("null:receiver,NullPointerException"), target)
    }

    @Test fun `collection aliases identity escapes and project virtual hooks refuse before mutation`() {
        val bad = listOf(
            "returned" to "package example; class Calls {Object read(net.minecraft.world.entity.LivingEntity e){return e.getArmorSlots();}}",
            "aliased" to "package example; class Calls {void read(net.minecraft.world.entity.LivingEntity e){Iterable<net.minecraft.world.item.ItemStack> a=e.getArmorSlots();Object copy=a;}}",
            "water-hook" to calls + "\nclass Custom extends net.minecraft.world.entity.Entity {@Override public boolean isInWaterOrBubble(){return true;}}",
            "armor-hook" to calls + "\nclass Custom extends net.minecraft.world.entity.Mob {@Override public Iterable<net.minecraft.world.item.ItemStack> getArmorSlots(){return null;}}",
            "factory-hook" to calls + "\nclass Custom extends net.minecraft.world.entity.Mob {public Object createEquipment(){return null;}}"
        )
        for ((name, source) in bad) {
            val bound = bind(name, mapOf("example/Calls.java" to source)); val before = bound.units.single().toString()
            val rule = Neo2612EntityQueries(bound.root, bound.units, bound.solver, Neo2612GeneratedMixins())
            val error = assertFailsWith<IllegalArgumentException>(name) { rule.plan(bound.units.single()) }
            assertTrue(error.message.orEmpty().contains(if (name.endsWith("hook")) "project entity overrides" else "collection"), "$name: ${error.message}")
            assertEquals(before, bound.units.single().toString(), name)
        }
    }

    @Test fun `unrelated query names add no generated sources notes or mixins`() {
        val bound = bind("unrelated", mapOf("example/Other.java" to "package example; class Other {boolean isInWaterOrBubble(){return true;} boolean check(){return isInWaterOrBubble();}}"))
        val mixins = Neo2612GeneratedMixins(); val rule = Neo2612EntityQueries(bound.root, bound.units, bound.solver, mixins)
        assertTrue(rule.plan(bound.units.single()).isEmpty()); assertTrue(rule.generated().isEmpty()); assertTrue(rule.notes().isEmpty())
        assertTrue(mixins.registered(bound.root).isEmpty())
    }

    @Test fun `client-only entity receiver widens to Object to avoid dedicated-server verifier classloading`() {
        val clientCalls = """
            package example;
            import net.minecraft.client.player.LocalPlayer;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            public class Calls {
                public static String water(LocalPlayer cp, Player p, boolean flag) {
                    boolean a = cp.isInWaterOrBubble();
                    boolean b = cp.isInWaterRainOrBubble();
                    boolean c = (flag ? cp : cp).isInWaterOrBubble();
                    boolean d = p.isInWaterOrBubble();
                    String slots = "";
                    for (ItemStack item : cp.getArmorSlots()) slots += item.id;
                    return a + ":" + b + ":" + c + ":" + d + ":" + slots;
                }
            }
        """.trimIndent()
        val bound = bind("client-receiver", mapOf("example/Calls.java" to clientCalls))
        val unit = bound.units.single()
        val mixins = Neo2612GeneratedMixins(); val rule = Neo2612EntityQueries(bound.root, bound.units, bound.solver, mixins)
        rule.plan(unit).forEach { it() }
        val printed = Neo2612PrintedSource.restoreLostComments(unit, LexicalPreservingPrinter.print(unit), bound.parser).first
        Neo2612PrintedSource.verify(unit, printed, bound.parser)
        assertTrue(printed.contains("LegacyWaterQueries.isInWaterOrBubble((Object) cp)"), printed)
        assertTrue(printed.contains("LegacyWaterQueries.isInWaterRainOrBubble((Object) cp)"), printed)
        assertTrue(printed.contains("LegacyWaterQueries.isInWaterOrBubble((Object) (flag ? cp : cp))"), printed)
        assertTrue(printed.contains("LegacyWaterQueries.isInWaterOrBubble(p)"), printed)
        assertFalse(printed.contains("LegacyWaterQueries.isInWaterOrBubble((Object) p)"), printed)
        assertTrue(printed.contains("LegacyArmorSlots.getArmorSlots((Object) cp)"), printed)
        val generated = rule.generated() + mixins.javaSources(bound.root)
        val root = temp.resolve("run-client-receiver").createDirectories()
        val files = api(true).toMutableMap()
        files["example/Calls.java"] = printed
        for ((path, text) in generated) files[path.toString().replace('\\', '/').substringAfter("src/main/java/")] = text
        files["probe/ClientDriver.java"] = """
            package probe;
            import net.minecraft.client.player.LocalPlayer;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            public class ClientDriver {
                public static String run() {
                    LocalPlayer cp = new LocalPlayer();
                    cp.water = true;
                    cp.put(EquipmentSlot.FEET, new ItemStack("boots"));
                    Player p = new Player();
                    p.state.bubble = true;
                    return example.Calls.water(cp, p, true);
                }
            }
        """.trimIndent()
        val paths = files.map { (p, text) -> put(root, p, text).toString() }; val classes = root.resolve("classes").createDirectories()
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            *(listOf("-proc:none", "-d", classes.toString()) + paths).toTypedArray()), diagnostics.toString())
        val result = URLClassLoader(arrayOf(classes.toUri().toURL()), null).use {
            it.loadClass("probe.ClientDriver").getMethod("run").invoke(null) as String
        }
        assertEquals("true:true:true:true:bootsemptyemptyempty", result)
    }

    @Test fun `source method in the native package refuses the new package private rain override relation`() {
        val bound = bind("rain-package", mapOf("example/Calls.java" to calls, "net/minecraft/world/entity/NativeRain.java" to """
            package net.minecraft.world.entity;
            public class NativeRain extends Entity {public boolean isInRain(){return true;}}
        """))
        val before = bound.units.map { it.toString() }
        val mixins = Neo2612GeneratedMixins(); val rule = Neo2612EntityQueries(bound.root, bound.units, bound.solver, mixins)
        val error = assertFailsWith<IllegalArgumentException> { bound.units.forEach { rule.plan(it) } }
        assertTrue(error.message.orEmpty().contains("rain declaration"), error.message)
        assertEquals(before, bound.units.map { it.toString() })
        assertTrue(mixins.registered(bound.root).isEmpty())
    }

    private fun execute(name: String, target: Boolean, source: String, generated: Map<Path, String>): String {
        val root = temp.resolve("run-$name").createDirectories(); val files = api(target).toMutableMap(); files["example/Calls.java"] = source
        for ((path, text) in generated) files[path.toString().replace('\\','/').substringAfter("src/main/java/")] = text
        files["probe/Driver.java"] = driver
        val paths = files.map { (p, text) -> put(root, p, text).toString() }; val classes = root.resolve("classes").createDirectories()
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            *(listOf("-proc:none", "-d", classes.toString()) + paths).toTypedArray()), diagnostics.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { it.loadClass("probe.Driver").getMethod("run").invoke(null) as String }
    }

    private fun api(target: Boolean): Map<String, String> = buildMap {
        put("probe/Trace.java", "package probe; public class Trace {public static final java.util.List<String> events=new java.util.ArrayList<>();public static void add(String s){events.add(s);}}")
        put("net/minecraft/world/level/block/Blocks.java", "package net.minecraft.world.level.block; public class Blocks {public static final Object BUBBLE_COLUMN=new Object();}")
        put("net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState {public boolean bubble;public boolean is(Object block){probe.Trace.add(\"bubble-test\");return bubble;}}")
        val queries = if (target) "" else """
            public boolean isInWaterOrBubble(){return isInWater()||getInBlockState().is(net.minecraft.world.level.block.Blocks.BUBBLE_COLUMN);}
            public boolean isInWaterRainOrBubble(){return isInWater()||isInRain()||getInBlockState().is(net.minecraft.world.level.block.Blocks.BUBBLE_COLUMN);}
        """
        val rainVisibility = if (target) "" else "private"
        val rainInterface = if (target) "implements com.modporter.generated.example.v2612.mixin.LegacyEntityRainInvoker" else ""
        val rainBridge = if (target) "public boolean modporter${'$'}example${'$'}rain(){return isInRain();}" else ""
        put("net/minecraft/world/entity/Entity.java", """
            package net.minecraft.world.entity;
            public class Entity $rainInterface {public boolean water,rain;public final net.minecraft.world.level.block.state.BlockState state=new net.minecraft.world.level.block.state.BlockState();
                public boolean isInWater(){probe.Trace.add("water");return water;} $rainVisibility boolean isInRain(){probe.Trace.add("rain");return rain;}
                public net.minecraft.world.level.block.state.BlockState getInBlockState(){probe.Trace.add("block");return state;}
                $rainBridge
                $queries
            }
        """)
        put("net/minecraft/world/entity/EquipmentSlot.java", "package net.minecraft.world.entity; public enum EquipmentSlot {MAINHAND,OFFHAND,FEET,LEGS,CHEST,HEAD,BODY,SADDLE}")
        put("net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {public static final ItemStack EMPTY=new ItemStack(\"empty\");public final String id;public ItemStack(String s){id=s;}}")
        put("net/minecraft/world/entity/EntityEquipment.java", "package net.minecraft.world.entity; public class EntityEquipment {private final java.util.EnumMap<EquipmentSlot,net.minecraft.world.item.ItemStack> values=new java.util.EnumMap<>(EquipmentSlot.class);public void put(EquipmentSlot s,net.minecraft.world.item.ItemStack v){values.put(s,v);} public net.minecraft.world.item.ItemStack get(EquipmentSlot s){return values.getOrDefault(s,net.minecraft.world.item.ItemStack.EMPTY);}}")
        val base = if (target) "implements com.modporter.generated.example.v2612.mixin.LegacyArmorSlotsAccessor" else ""
        val getter = if (target) "public EntityEquipment modporter${'$'}example${'$'}equipment(){return equipment;}" else "public abstract Iterable<net.minecraft.world.item.ItemStack> getArmorSlots();"
        put("net/minecraft/world/entity/LivingEntity.java", """
            package net.minecraft.world.entity;
            public abstract class LivingEntity extends Entity $base {
                protected final EntityEquipment equipment=new EntityEquipment();
                protected final java.util.List<net.minecraft.world.item.ItemStack> armor=new java.util.ArrayList<>(java.util.Collections.nCopies(4,net.minecraft.world.item.ItemStack.EMPTY));
                public int callbacks;
                public void put(EquipmentSlot slot,net.minecraft.world.item.ItemStack value){equipment.put(slot,value);if(slot.ordinal()>=2&&slot.ordinal()<=5)armor.set(slot.ordinal()-2,value);}
                public net.minecraft.world.item.ItemStack peek(EquipmentSlot slot){return equipment.get(slot);}
                public net.minecraft.world.item.ItemStack getItemBySlot(EquipmentSlot slot){callbacks++;return equipment.get(slot);}
                $getter
            }
        """)
        val armorGetter = if (target) "" else "public Iterable<net.minecraft.world.item.ItemStack> getArmorSlots(){return armor;}"
        put("net/minecraft/world/entity/Mob.java", "package net.minecraft.world.entity; public class Mob extends LivingEntity {$armorGetter}")
        put("net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.Mob {}")
        put("net/minecraft/client/player/LocalPlayer.java", "package net.minecraft.client.player; public class LocalPlayer extends net.minecraft.world.entity.player.Player {}")
        put("net/minecraft/world/entity/decoration/ArmorStand.java", "package net.minecraft.world.entity.decoration; public class ArmorStand extends net.minecraft.world.entity.Mob {}")
        if (target) {
            put("org/spongepowered/asm/mixin/Mixin.java", "package org.spongepowered.asm.mixin; public @interface Mixin {Class<?> value();}")
            put("org/spongepowered/asm/mixin/gen/Accessor.java", "package org.spongepowered.asm.mixin.gen; public @interface Accessor {String value();}")
            put("org/spongepowered/asm/mixin/gen/Invoker.java", "package org.spongepowered.asm.mixin.gen; public @interface Invoker {String value();}")
        }
    }

    // The target fixture explicitly models an already-applied field accessor. This is not native Mixin application proof.
    private val driver = """
        package probe;
        import net.minecraft.world.entity.*; import net.minecraft.world.item.ItemStack;
        public class Driver {public static String run(){String text="";
            for(int bits=0;bits<8;bits++){Entity e=new Entity();e.water=(bits&1)!=0;e.rain=(bits&2)!=0;e.state.bubble=(bits&4)!=0;
                Trace.events.clear();String value=example.Calls.water(e);text+=bits+":"+value+":"+String.join(",",Trace.events)+"|";}
            Entity customWater=new example.Calls.Custom();customWater.rain=true;Trace.events.clear();
            text+="private-rain:"+example.Calls.water(customWater)+":"+String.join(",",Trace.events)+"|";
            LivingEntity[] entities={new Mob(),new net.minecraft.world.entity.player.Player(),new net.minecraft.world.entity.decoration.ArmorStand(),new example.Calls.Custom()};
            for(LivingEntity e:entities){e.put(EquipmentSlot.FEET,new ItemStack("feet"));e.put(EquipmentSlot.LEGS,new ItemStack("legs"));e.put(EquipmentSlot.CHEST,new ItemStack("chest"));e.put(EquipmentSlot.HEAD,new ItemStack("head"));e.put(EquipmentSlot.BODY,new ItemStack("body"));e.put(EquipmentSlot.SADDLE,new ItemStack("saddle"));
                text+=example.Calls.armor(e)+":callbacks="+e.callbacks+"|";}
            text+=example.Calls.armor(new Mob())+"|";
            Trace.events.clear();try{example.Calls.water(null);throw new AssertionError();}catch(NullPointerException expected){Trace.add("NullPointerException");}
            return text+"null:"+String.join(",",Trace.events);
        }}
    """
}

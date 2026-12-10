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
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ItemCooldownsTest {
    @TempDir lateinit var temp:Path
    private fun put(root:Path,name:String,text:String)=root.resolve(name).also{it.parent.createDirectories();it.writeText(text.trimIndent())}
    @Test fun `printed by item cooldown calls retain evaluation order and native state through add query tick and remove`() {
        val source=temp.resolve("source").createDirectories();put(source,"gradle.properties","mod_id=example\n")
        val api=temp.resolve("api")
        put(api,"net/minecraft/world/item/Item.java","package net.minecraft.world.item; public class Item {}")
        put(api,"net/minecraft/world/item/ItemCooldowns.java","""
            package net.minecraft.world.item;
            public class ItemCooldowns {public void addCooldown(Item item,int ticks){}public void removeCooldown(Item item){}public boolean isOnCooldown(Item item){return false;}public float getCooldownPercent(Item item,float partial){return 0;}}
        """)
        val file=put(source,"src/main/java/example/Calls.java","""
            package example;
            import net.minecraft.world.item.*;
            public class Calls {
                public static final java.util.List<String> ORDER=new java.util.ArrayList<>();
                static ItemCooldowns receiver(ItemCooldowns c){ORDER.add("receiver");return c;}
                static Item item(Item i){ORDER.add("item");return i;}
                static int duration(int n){ORDER.add("ticks");return n;}
                public static void add(ItemCooldowns c,Item i,int n){receiver(c).addCooldown(item(i),duration(n));}
                public static boolean active(ItemCooldowns c,Item i){return c.isOnCooldown(i);}
                public static float percent(ItemCooldowns c,Item i,float p){return c.getCooldownPercent(i,p);}
                public static void remove(ItemCooldowns c,Item i){c.removeCooldown(i);}
            }
        """)
        val solver=CombinedTypeSolver();val config=ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api,config));solver.add(JavaParserTypeSolver(source.resolve("src/main/java"),config));solver.add(ReflectionTypeSolver())
        val context=MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge","1.21.1"),PlatformCoordinate("neoforge","26.1.2")),allowExperimental=true)
        val mixins=Neo2612GeneratedMixins();val result=Neo2612ApiTypesPass(context,{config},{solver},mixins=mixins).apply(source)
        assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        assertEquals(setOf("LegacyCooldownStateAccessor","LegacyCooldownEntryAccessor"),mixins.registered(source).map{it.name}.toSet())
        val target=temp.resolve("target")
        put(target,"net/minecraft/resources/Identifier.java","package net.minecraft.resources; public record Identifier(String value) {}")
        put(target,"net/minecraft/world/item/Item.java","package net.minecraft.world.item; public class Item {public final net.minecraft.resources.Identifier id;public Item(String id){this.id=new net.minecraft.resources.Identifier(id);net.minecraft.core.registries.BuiltInRegistries.ITEM.values.put(this.id,this);}}")
        put(target,"net/minecraft/core/registries/BuiltInRegistries.java","package net.minecraft.core.registries; public class BuiltInRegistries {public static final Registry ITEM=new Registry();public static class Registry {public final java.util.Map<net.minecraft.resources.Identifier,net.minecraft.world.item.Item> values=new java.util.HashMap<>();public net.minecraft.resources.Identifier getKey(net.minecraft.world.item.Item i){return i.id;}public net.minecraft.world.item.Item getValue(net.minecraft.resources.Identifier id){return values.get(id);}}}")
        put(target,"net/minecraft/util/Mth.java","package net.minecraft.util; public class Mth {public static float clamp(float x,float min,float max){return x<min?min:Math.min(x,max);}}")
        put(target,"org/spongepowered/asm/mixin/Mixin.java","package org.spongepowered.asm.mixin; public @interface Mixin {Class<?>[] value() default {};String[] targets() default {};}")
        put(target,"org/spongepowered/asm/mixin/gen/Accessor.java","package org.spongepowered.asm.mixin.gen; public @interface Accessor {String value();}")
        put(target,"net/minecraft/world/item/ItemCooldowns.java","""
            package net.minecraft.world.item;
            import com.modporter.generated.example.v2612.mixin.*;
            public class ItemCooldowns implements LegacyCooldownStateAccessor {
                private final java.util.Map<net.minecraft.resources.Identifier,Entry> state=new java.util.HashMap<>();private int tick;
                public final java.util.List<String> hooks=new java.util.ArrayList<>();
                public void addCooldown(net.minecraft.resources.Identifier id,int ticks){state.put(id,new Entry(tick,tick+ticks));hooks.add("start:"+id+":"+ticks);}
                public void removeCooldown(net.minecraft.resources.Identifier id){state.remove(id);hooks.add("end:"+id);}
                public void tick(){tick++;var iterator=state.entrySet().iterator();while(iterator.hasNext()){var e=iterator.next();if(e.getValue().endTime<=tick){iterator.remove();hooks.add("end:"+e.getKey());}}}
                public java.util.Map<net.minecraft.resources.Identifier,?> modporter\u0024cooldowns(){return state;}
                public int modporter\u0024tickCount(){return tick;}
                private record Entry(int startTime,int endTime) implements LegacyCooldownEntryAccessor {
                    public int modporter\u0024startTime(){return startTime;}public int modporter\u0024endTime(){return endTime;}
                }
            }
        """)
        put(target,"probe/Driver.java","""
            package probe;
            import example.Calls;import net.minecraft.world.item.*;
            public class Driver {
                static void equal(float a,float b){if(Float.floatToIntBits(a)!=Float.floatToIntBits(b))throw new AssertionError(a+" != "+b);}
                public static void run(){
                    var c=new ItemCooldowns();var a=new Item("example:a");var b=new Item("example:b");
                    for(int ticks:new int[]{-2,0,1,7,100}) {
                        Calls.add(c,a,ticks);
                        for(int elapsed=0;elapsed<9;elapsed++) {
                            for(float partial:new float[]{-1,0,0.25F,1,Float.NaN,Float.POSITIVE_INFINITY}) {
                                float duration=(float)ticks;float remaining=(float)ticks-((float)elapsed+partial);
                                float expected=elapsed>0&&ticks<=elapsed?0:net.minecraft.util.Mth.clamp(remaining/duration,0,1);
                                equal(expected,Calls.percent(c,a,partial));equal(0,Calls.percent(c,b,partial));
                            }
                            c.tick();
                        }
                        Calls.remove(c,a);equal(0,Calls.percent(c,a,0));
                    }
                    Calls.ORDER.clear();Calls.add(c,a,2);if(!Calls.ORDER.equals(java.util.List.of("receiver","item","ticks")))throw new AssertionError(Calls.ORDER);
                    if(!Calls.active(c,a))throw new AssertionError("active");Calls.remove(c,a);if(Calls.active(c,a))throw new AssertionError("remove");
                    Calls.ORDER.clear();try{Calls.add(null,a,2);throw new AssertionError("null receiver");}catch(NullPointerException expected){}
                    if(!Calls.ORDER.equals(java.util.List.of("receiver","item","ticks")))throw new AssertionError("argument order before NPE");
                    Calls.add(c,null,3);if(!Calls.active(c,null))throw new AssertionError("null item map key");Calls.remove(c,null);
                    if(c.hooks.isEmpty())throw new AssertionError("native hooks");
                }
            }
        """)
        val generated=java.nio.file.Files.walk(source.resolve("src/main/java/com/modporter/generated")).use{paths->paths.filter{it.isRegularFile()&&it.extension=="java"}.toList()}
        val files=java.nio.file.Files.walk(target).use{paths->paths.filter{it.isRegularFile()&&it.extension=="java"}.map{it.toString()}.toList()}+generated.map{it.toString()}+file.toString()
        val classes=temp.resolve("classes").createDirectories();val output=java.io.ByteArrayOutputStream()
        assertEquals(0,assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null,output,output,*(listOf("-proc:none","-d",classes.toString())+files).toTypedArray()),output.toString())
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()),null).use{it.loadClass("probe.Driver").getMethod("run").invoke(null)}
    }
}

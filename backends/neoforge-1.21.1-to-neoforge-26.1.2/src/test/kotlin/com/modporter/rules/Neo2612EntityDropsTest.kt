package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612EntityDropsTest {
    @TempDir lateinit var temp:Path
    private fun put(root:Path,name:String,text:String)=root.resolve(name).also{it.parent.createDirectories();it.writeText(text.trimIndent())}
    private fun migrate(root:Path,api:Path):com.modporter.core.pipeline.PassResult {
        val solver=CombinedTypeSolver();val config=ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api,config));solver.add(JavaParserTypeSolver(root.resolve("src/main/java"),config));solver.add(ReflectionTypeSolver())
        val context=MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge","1.21.1"),PlatformCoordinate("neoforge","26.1.2")),allowExperimental=true)
        return Neo2612ApiTypesPass(context,{config},{solver}).apply(root)
    }
    private val source="""
        package example;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.entity.item.ItemEntity;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.level.ItemLike;
        public class Dropper {
            public static LivingEntity receiver;
            static LivingEntity entity() { probe.Trace.add("receiver"); return receiver; }
            static ItemStack stack(ItemStack stack) { probe.Trace.add("stack");return stack; }
            static float offset(float value) { probe.Trace.add("offset");return value; }
            public static ItemEntity drop(ItemStack stack,float offset) { return entity().spawnAtLocation(stack(stack),offset(offset)); }
            public static ItemEntity like(ItemLike item,int offset) { return receiver.spawnAtLocation(item,offset); }
            public static ItemEntity plain(ItemStack stack) { return receiver.spawnAtLocation(stack); }
            public static ItemEntity plainLike(ItemLike item) { return receiver.spawnAtLocation(item); }
        }
    """.trimIndent()
    @Test fun `default drop overloads preserve argument order client empty capture offsets identity and null receiver`() {
        val root=temp.resolve("project").createDirectories();put(root,"gradle.properties","mod_id=example\n")
        val file=put(root,"src/main/java/example/Dropper.java",source);val api=temp.resolve("api")
        files(false).forEach{(n,t)->put(api,n,t)}
        val result=migrate(root,api);assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        val printed=file.readText();assertTrue(printed.contains("LegacyEntityDrops.spawnAtLocation(entity(), stack(stack),offset(offset))"),printed)
        val helper=root.resolve("src/main/java/com/modporter/generated/example/v2612/entities/LegacyEntityDrops.java").readText()
        assertEquals(compile(false,listOf(source)),compile(true,listOf(printed,helper)))
    }
    @Test fun `broad entity receiver and project override refuse without partial writes`() {
        for(override in listOf(false,true)) {
            val root=temp.resolve("refused-$override").createDirectories();put(root,"gradle.properties","mod_id=example\n")
            val api=temp.resolve("refused-api-$override");files(false).forEach{(n,t)->put(api,n,t)}
            val text=if(override) """
                package example;
                class Custom extends net.minecraft.world.entity.LivingEntity {
                    @Override public net.minecraft.world.entity.item.ItemEntity spawnAtLocation(net.minecraft.world.item.ItemStack stack,float offset) {return null;}
                    void run(net.minecraft.world.item.ItemStack stack) {spawnAtLocation(stack);}
                }
            """ else """
                package example;
                class Custom {void run(net.minecraft.world.entity.Entity entity,net.minecraft.world.item.ItemStack stack) {entity.spawnAtLocation(stack);}}
            """
            val file=put(root,"src/main/java/example/Custom.java",text);val before=file.readText()
            val result=migrate(root,api)
            assertTrue(result.errors.any{if(override)"virtual drop-hook" in it else "HangingEntity" in it},result.errors.joinToString())
            assertEquals(before,file.readText());assertFalse(root.resolve("src/main/java/com/modporter/generated").exists())
        }
    }
    @Test fun `hanging entity subclasses route to LegacyHangingEntityDrops`() {
        val root=temp.resolve("hanging").createDirectories();put(root,"gradle.properties","mod_id=example\n")
        val api=temp.resolve("hanging-api");files(false).forEach{(n,t)->put(api,n,t)}
        put(api,"net/minecraft/core/Direction.java","""
            package net.minecraft.core;
            public enum Direction { NORTH(0,-1); final int x,z; Direction(int x,int z){this.x=x;this.z=z;} public int getStepX(){return x;} public int getStepZ(){return z;} }
        """)
        put(api,"net/minecraft/world/entity/decoration/HangingEntity.java","""
            package net.minecraft.world.entity.decoration;
            public abstract class HangingEntity extends net.minecraft.world.entity.Entity {
                public net.minecraft.core.Direction getDirection(){return net.minecraft.core.Direction.NORTH;}
                @Override public net.minecraft.world.entity.item.ItemEntity spawnAtLocation(net.minecraft.world.item.ItemStack stack, float offset){return null;}
            }
        """)
        val file=put(root,"src/main/java/example/CustomPainting.java","""
            package example;
            import net.minecraft.world.entity.decoration.HangingEntity;
            import net.minecraft.world.entity.item.ItemEntity;
            import net.minecraft.world.item.ItemStack;
            public class CustomPainting extends HangingEntity {
                public ItemEntity dropOne(ItemStack stack) { return this.spawnAtLocation(stack); }
                public ItemEntity dropOffset(ItemStack stack) { return spawnAtLocation(stack, 0.25F); }
            }
        """)
        val result=migrate(root,api);assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        val text=file.readText()
        assertTrue(text.contains("LegacyHangingEntityDrops.spawnAtLocation(this, stack)"),text)
        assertTrue(text.contains("LegacyHangingEntityDrops.spawnAtLocation(this, stack, 0.25F)"),text)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/entities/LegacyHangingEntityDrops.java").isRegularFile())
    }

    @Test fun `stack drop override bridges server overload and narrowed LivingEntity drop accepts`() {
        val root = temp.resolve("override-narrow").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("override-narrow-api")
        files(false).forEach { (n, t) -> put(api, n, t) }
        put(api, "net/minecraft/server/level/ServerLevel.java", "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {}")
        val worm = put(root, "src/main/java/example/GlowWorm.java", """
            package example;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.item.ItemEntity;
            import net.minecraft.world.item.ItemStack;
            public class GlowWorm extends LivingEntity {
                @Override public ItemEntity spawnAtLocation(ItemStack stack) {
                    return super.spawnAtLocation(stack);
                }
                static ItemEntity narrowed(Entity target, ItemStack stack) {
                    if (target instanceof LivingEntity living) {
                        return target.spawnAtLocation(stack);
                    }
                    return null;
                }
            }
        """.trimIndent())
        val result = migrate(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = worm.readText()
        assertTrue(text.contains("implements com.modporter.generated.example.v2612.entities.LegacyEntityDrops.StackDropOverride"), text)
        assertTrue(text.contains("LegacyEntityDrops.spawnAtLocationDefault(this, stack)"), text)
        assertTrue(text.contains("spawnAtLocation(net.minecraft.server.level.ServerLevel modporterLevel"), text)
        assertTrue(text.contains("LegacyEntityDrops.spawnAtLocation(target, stack)"), text)
    }
    private fun compile(target:Boolean,sources:List<String>):String {
        val root=temp.resolve(if(target)"target" else "reference").createDirectories();val files=files(target).map{(n,t)->put(root,n,t).toString()}.toMutableList()
        for(text in sources) {
            val pkg=Regex("package ([\\w.]+);").find(text)!!.groupValues[1];val name=Regex("public (?:final )?class (\\w+)").find(text)!!.groupValues[1]
            files+=put(root,pkg.replace('.','/')+"/$name.java",text).toString()
        }
        val classes=root.resolve("classes").createDirectories();val output=java.io.ByteArrayOutputStream()
        assertEquals(0,assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null,output,output,*(listOf("-proc:none","-d",classes.toString())+files).toTypedArray()),output.toString())
        return java.net.URLClassLoader(arrayOf(classes.toUri().toURL()),null).use{it.loadClass("probe.Driver").getMethod("run").invoke(null) as String}
    }
    private fun files(target:Boolean):Map<String,String> = buildMap {
        put("probe/Trace.java","package probe; public class Trace {public static final java.util.List<String> LOG=new java.util.ArrayList<>();public static void add(String s){LOG.add(s);}}")
        put("net/minecraft/world/level/ItemLike.java","package net.minecraft.world.level; public interface ItemLike {}")
        put("net/minecraft/world/item/Item.java","package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike {}")
        put("net/minecraft/world/item/ItemStack.java","""
            package net.minecraft.world.item;
            public class ItemStack {public boolean empty;public ItemStack(net.minecraft.world.level.ItemLike item){probe.Trace.add("constructStack");java.util.Objects.requireNonNull(item);}public boolean isEmpty(){probe.Trace.add("empty");return empty;}}
        """)
        put("net/minecraft/world/level/Level.java","""
            package net.minecraft.world.level;
            public class Level {public boolean client;public final java.util.List<net.minecraft.world.entity.item.ItemEntity> added=new java.util.ArrayList<>();public boolean isClientSide(){probe.Trace.add("client");return client;}public boolean addFreshEntity(net.minecraft.world.entity.item.ItemEntity e){probe.Trace.add("add");added.add(e);return true;}}
        """)
        put("net/minecraft/world/entity/item/ItemEntity.java","""
            package net.minecraft.world.entity.item;
            public class ItemEntity {public final net.minecraft.world.item.ItemStack stack;public final double y;public boolean delayed;public ItemEntity(net.minecraft.world.level.Level l,double x,double y,double z,net.minecraft.world.item.ItemStack s){probe.Trace.add("constructEntity");stack=s;this.y=y;}public void setDefaultPickUpDelay(){probe.Trace.add("delay");delayed=true;}}
        """)
        val methods=if(target) "" else """
            public net.minecraft.world.entity.item.ItemEntity spawnAtLocation(net.minecraft.world.level.ItemLike item){return spawnAtLocation(item,0);}
            public net.minecraft.world.entity.item.ItemEntity spawnAtLocation(net.minecraft.world.level.ItemLike item,int y){return spawnAtLocation(new net.minecraft.world.item.ItemStack(item),(float)y);}
            public net.minecraft.world.entity.item.ItemEntity spawnAtLocation(net.minecraft.world.item.ItemStack stack){return spawnAtLocation(stack,0.0F);}
            public net.minecraft.world.entity.item.ItemEntity spawnAtLocation(net.minecraft.world.item.ItemStack stack,float offset){
                if(stack.isEmpty())return null;else if(level().isClientSide())return null;
                var dropped=new net.minecraft.world.entity.item.ItemEntity(level(),getX(),getY()+(double)offset,getZ(),stack);dropped.setDefaultPickUpDelay();
                if(captureDrops()!=null)captureDrops().add(dropped);else level().addFreshEntity(dropped);return dropped;
            }
        """
        put("net/minecraft/world/entity/Entity.java","""
            package net.minecraft.world.entity;
            public class Entity {public final net.minecraft.world.level.Level world=new net.minecraft.world.level.Level();public java.util.Collection<net.minecraft.world.entity.item.ItemEntity> capture;
                public net.minecraft.world.level.Level level(){probe.Trace.add("level");return world;}public double getX(){probe.Trace.add("x");return 1;}public double getY(){probe.Trace.add("y");return 2;}public double getZ(){probe.Trace.add("z");return 3;}
                public java.util.Collection<net.minecraft.world.entity.item.ItemEntity> captureDrops(){probe.Trace.add("capture");return capture;}
                $methods
            }
        """)
        put("net/minecraft/world/entity/LivingEntity.java","package net.minecraft.world.entity; public class LivingEntity extends Entity {}")
        if(target)put("org/jspecify/annotations/Nullable.java","package org.jspecify.annotations; @java.lang.annotation.Target(java.lang.annotation.ElementType.TYPE_USE) public @interface Nullable {}")
        put("probe/Driver.java","""
            package probe;
            public class Driver {public static String run(){StringBuilder result=new StringBuilder();
                for(boolean client:new boolean[]{false,true})for(boolean empty:new boolean[]{false,true})for(boolean capture:new boolean[]{false,true}){
                    var owner=new net.minecraft.world.entity.LivingEntity();owner.world.client=client;if(capture)owner.capture=new java.util.ArrayList<>();example.Dropper.receiver=owner;
                    var stack=new net.minecraft.world.item.ItemStack(new net.minecraft.world.item.Item());stack.empty=empty;Trace.LOG.clear();var dropped=example.Dropper.drop(stack,0.125F);
                    if((dropped!=null)!=(!client&&!empty))throw new AssertionError("guard");if(dropped!=null&&(dropped.stack!=stack||dropped.y!=2.125||!dropped.delayed))throw new AssertionError("identity/offset/delay");
                    if(owner.world.added.size()!=(dropped!=null&&!capture?1:0))throw new AssertionError("add path");result.append(Trace.LOG).append(';');
                }
                example.Dropper.receiver=new net.minecraft.world.entity.LivingEntity();Trace.LOG.clear();example.Dropper.like(new net.minecraft.world.item.Item(),16777217);result.append(Trace.LOG).append(';');
                var stack=new net.minecraft.world.item.ItemStack(new net.minecraft.world.item.Item());example.Dropper.plain(stack);example.Dropper.plainLike(new net.minecraft.world.item.Item());
                example.Dropper.receiver=null;Trace.LOG.clear();try{example.Dropper.drop(stack,1);throw new AssertionError("null receiver");}catch(NullPointerException expected){}result.append(Trace.LOG).append(';');
                Trace.LOG.clear();try{example.Dropper.plainLike(null);throw new AssertionError("null receiver");}catch(NullPointerException expected){}result.append(Trace.LOG);return result.toString();}}
        """)
    }
}

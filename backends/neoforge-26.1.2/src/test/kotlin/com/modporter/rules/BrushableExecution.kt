// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.MethodDeclaration
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.*

/** Executes the emitted old-body methods against deterministic SDK boundaries; it does not weave Sponge Mixins. */
internal object BrushableExecution {
    private const val PKG="com.modporter.generated.example.v2612.brush"
    private const val PREFIX="modporter\$example\$legacyBrush\$"
    val QUERIES="""
        package probe;
        import net.minecraft.world.level.block.entity.BrushableBlockEntity;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.core.Direction;
        public final class Use {
            public static String order="";
            private static BrushableBlockEntity receiver(BrushableBlockEntity b) { order+="R"; return b; }
            private static long time(long t) { order+="T"; return t; }
            private static Player player(Player p) { order+="P"; return p; }
            private static Direction direction(Direction d) { order+="D"; return d; }
            // Original argument order remains observable
            public static boolean brush(BrushableBlockEntity b,long t,Player p,Direction d) { return receiver(b).brush(time(t),player(p),direction(d)); }
            public static void unpack(BrushableBlockEntity b,Player p) { receiver(b).unpackLootTable(player(p)); }
            public static void other(Container container) { container.unpackLootTable(null); }
            public static class Container { public void unpackLootTable(Player p) {} }
        }
    """.trimIndent()

    fun verify(root: Path,printed: String,generated: Map<String,String>,mixins: Map<String,String>) {
        val parser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val parsed=parser.parse(mixins.getValue("LegacyBrushableMixin").replace("@PACKAGE@","generated.mixin"))
        assertTrue(parsed.isSuccessful,parsed.problems.joinToString("\n"))
        val unit=parsed.result.orElseThrow()
        val methods=unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString.startsWith(PREFIX) }.joinToString("\n") { it.toString() }
        val imports=unit.imports.joinToString("\n") { it.toString() }
        val target=sdk(true,imports,methods).toMutableMap()
        target.putAll(generated)
        target["generated/mixin/LegacyBrushableMixin.java"]=mixins.getValue("LegacyBrushableMixin").replace("@PACKAGE@","generated.mixin")
        target["generated/mixin/LegacyBrushLevelRandomMixin.java"]=mixins.getValue("LegacyBrushLevelRandomMixin").replace("@PACKAGE@","generated.mixin")
        target["probe/Use.java"]=printed
        target["probe/Driver.java"]=DRIVER
        val old=execute(root.resolve("old"),sdk(false,imports,OLD_METHODS)+mapOf("probe/Use.java" to QUERIES,"probe/Driver.java" to DRIVER))
        val migrated=execute(root.resolve("target"),target)
        assertEquals(old,migrated)
        assertContains(migrated,"client=0,45,0,null,held:64,true,0")
        assertContains(migrated,"args=RTPD|RP")
        assertContains(migrated,"randomGetter=0")
        assertContains(migrated,"CHEST")
        assertFalse("TOOL" in migrated)
        val guard="""
            package probe;
            public final class Guard {
                public static String run() {
                    try { $PKG.LegacyBrushable.brush(new net.minecraft.world.level.block.entity.BrushableBlockEntity(new net.minecraft.core.BlockPos(0,0,0),new net.minecraft.world.level.block.state.BlockState(new net.minecraft.world.level.block.Block("x"),0)) {},0,null,null); }
                    catch (IllegalStateException expected) { return expected.getMessage().split(":")[0]; }
                    return "accepted";
                }
            }
        """
        assertEquals("Untransported runtime brushable subclass",execute(root.resolve("guard"),target+mapOf("probe/Guard.java" to guard),"probe.Guard"))
    }

    private fun sdk(target: Boolean,imports: String,methods: String): Map<String,String> = buildMap {
        put("probe/Trace.java","package probe; public final class Trace { public static String events=\"\"; public static void add(String s){events+=s+\";\";} }")
        put("org/slf4j/Logger.java","package org.slf4j; public interface Logger { void warn(String format,Object a,Object b); }")
        for (name in listOf("Shadow","Final","Unique")) put("org/spongepowered/asm/mixin/$name.java","package org.spongepowered.asm.mixin; public @interface $name {}")
        put("org/spongepowered/asm/mixin/Mixin.java","package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }")
        put("org/spongepowered/asm/mixin/gen/Accessor.java","package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value(); }")
        put("it/unimi/dsi/fastutil/objects/ObjectArrayList.java","package it.unimi.dsi.fastutil.objects; public class ObjectArrayList<T> extends java.util.ArrayList<T> {}")
        put("net/minecraft/core/Direction.java","package net.minecraft.core; public enum Direction { UP,EAST,WEST }")
        put("net/minecraft/core/BlockPos.java","""
            package net.minecraft.core;
            public record BlockPos(int x,int y,int z) {
                public int getX(){return x;} public int getY(){return y;} public int getZ(){return z;}
                public BlockPos relative(Direction d,int n){return new BlockPos(x+(d==Direction.EAST?n:d==Direction.WEST?-n:0),y+(d==Direction.UP?n:0),z);}
                public String toString(){return x+","+y+","+z;}
            }
        """)
        put("net/minecraft/util/RandomSource.java","package net.minecraft.util; public final class RandomSource { public int calls; public int nextInt(int bound){calls++;probe.Trace.add(\"rng(\"+bound+\")\");return 5;} }")
        put("net/minecraft/resources/ResourceKey.java","package net.minecraft.resources; public final class ResourceKey<T> { private final String id; public ResourceKey(String id){this.id=id;} public String ${if(target) "identifier" else "location"}(){return id;} public String toString(){return id;} }")
        put("net/minecraft/world/phys/Vec3.java","package net.minecraft.world.phys; public record Vec3(double x,double y,double z) { public static final Vec3 ZERO=new Vec3(0,0,0); public static Vec3 atCenterOf(net.minecraft.core.BlockPos p){probe.Trace.add(\"origin\");return new Vec3(p.x()+0.5,p.y()+0.5,p.z()+0.5);} }")
        put("net/minecraft/world/entity/player/Player.java","package net.minecraft.world.entity.player; public class Player { public float getLuck(){probe.Trace.add(\"luck\");return 3;} }")
        put("net/minecraft/server/level/ServerPlayer.java","package net.minecraft.server.level; public class ServerPlayer extends net.minecraft.world.entity.player.Player {}")
        put("net/minecraft/world/entity/EntityType.java","package net.minecraft.world.entity; public class EntityType<T> { public static final EntityType<Object> ITEM=new EntityType<>(); public float getWidth(){probe.Trace.add(\"width\");return 0.25F;} public float getHeight(){probe.Trace.add(\"height\");return 0.25F;} }")
        put("net/minecraft/world/item/ItemStack.java","""
            package net.minecraft.world.item;
            public final class ItemStack {
                public static final ItemStack EMPTY=new ItemStack("empty",0); public final String name; public int count;
                public ItemStack(String name,int count){this.name=name;this.count=count;}
                public boolean isEmpty(){return count==0;}
                public ItemStack split(int count){probe.Trace.add("split("+count+")");int n=Math.min(count,this.count);this.count-=n;return new ItemStack(name,n);}
                public String toString(){return name+":"+count;}
            }
        """)
        put("net/minecraft/world/entity/item/ItemEntity.java","""
            package net.minecraft.world.entity.item;
            public class ItemEntity {
                public final net.minecraft.world.item.ItemStack item;
                public ItemEntity(net.minecraft.world.level.Level l,double x,double y,double z,net.minecraft.world.item.ItemStack item){this.item=item;probe.Trace.add("drop("+x+","+y+","+z+","+item+")");}
                public void setDeltaMovement(net.minecraft.world.phys.Vec3 v){probe.Trace.add("velocity");}
            }
        """)
        put("net/minecraft/world/level/block/Block.java","package net.minecraft.world.level.block; public class Block { public final String name; public Block(String n){name=n;} public net.minecraft.world.level.block.state.BlockState defaultBlockState(){return new net.minecraft.world.level.block.state.BlockState(this,0);} public static int getId(net.minecraft.world.level.block.state.BlockState s){return 42;} }")
        put("net/minecraft/world/level/block/Blocks.java","package net.minecraft.world.level.block; public final class Blocks { public static final Block AIR=new Block(\"air\"); }")
        put("net/minecraft/world/level/block/BrushableBlock.java","package net.minecraft.world.level.block; public class BrushableBlock extends Block { public BrushableBlock(){super(\"suspicious\");} public Block getTurnsInto(){probe.Trace.add(\"turnsInto\");return new Block(\"sand\");} }")
        put("net/minecraft/world/level/block/state/properties/BlockStateProperties.java","package net.minecraft.world.level.block.state.properties; public final class BlockStateProperties { public static final Object DUSTED=new Object(); }")
        put("net/minecraft/world/level/block/state/BlockState.java","package net.minecraft.world.level.block.state; public class BlockState { public final net.minecraft.world.level.block.Block block;public final int dust; public BlockState(net.minecraft.world.level.block.Block b,int d){block=b;dust=d;} public net.minecraft.world.level.block.Block getBlock(){probe.Trace.add(\"block\");return block;} public BlockState setValue(Object k,Integer value){probe.Trace.add(\"dusted(\"+value+\")\");return new BlockState(block,value);} }")
        put("net/minecraft/world/level/storage/loot/parameters/LootContextParams.java","package net.minecraft.world.level.storage.loot.parameters; public final class LootContextParams { public static final String ORIGIN=\"ORIGIN\",THIS_ENTITY=\"ENTITY\",TOOL=\"TOOL\"; }")
        put("net/minecraft/world/level/storage/loot/parameters/LootContextParamSets.java","package net.minecraft.world.level.storage.loot.parameters; public final class LootContextParamSets { public static final String CHEST=\"CHEST\",ARCHAEOLOGY=\"ARCHAEOLOGY\"; }")
        put("net/minecraft/world/level/storage/loot/LootParams.java","""
            package net.minecraft.world.level.storage.loot;
            public record LootParams(String set,float luck,String keys,String level) {
                public static class Builder {
                    private final net.minecraft.server.level.ServerLevel level; private float luck;private String keys="";
                    public Builder(net.minecraft.server.level.ServerLevel l){level=l;probe.Trace.add("builder("+l.name+")");}
                    public Builder withParameter(Object key,Object value){keys+=key+",";probe.Trace.add("param("+key+")");return this;}
                    public Builder withLuck(float value){luck=value;return this;}
                    public LootParams create(String set){return new LootParams(set,luck,keys,level.name);}
                }
            }
        """)
        put("net/minecraft/world/level/storage/loot/LootTable.java","""
            package net.minecraft.world.level.storage.loot;
            public class LootTable {
                public static int size=1; public static net.minecraft.world.item.ItemStack first;
                public it.unimi.dsi.fastutil.objects.ObjectArrayList<net.minecraft.world.item.ItemStack> getRandomItems(LootParams p,long seed){
                    probe.Trace.add("loot("+p.set()+","+seed+","+p.luck()+","+p.keys()+","+p.level()+")");
                    var out=new it.unimi.dsi.fastutil.objects.ObjectArrayList<net.minecraft.world.item.ItemStack>();
                    first=new net.minecraft.world.item.ItemStack("loot",32);if(size>0)out.add(first);if(size>1)out.add(new net.minecraft.world.item.ItemStack("extra",1));return out;
                }
            }
        """)
        put("net/minecraft/server/MinecraftServer.java","package net.minecraft.server; public class MinecraftServer { public Registries reloadableRegistries(){probe.Trace.add(\"registries\");return new Registries();} public static class Registries { public net.minecraft.world.level.storage.loot.LootTable getLootTable(net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> key){probe.Trace.add(\"lookup(\"+key+\")\");return new net.minecraft.world.level.storage.loot.LootTable();} } }")
        put("net/minecraft/advancements/CriteriaTriggers.java","package net.minecraft.advancements; public final class CriteriaTriggers { public static Runnable callback; public static final Trigger GENERATE_LOOT=new Trigger(); public static class Trigger { public void trigger(net.minecraft.server.level.ServerPlayer p,net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> key){probe.Trace.add(\"criterion\");if(callback!=null)callback.run();} } }")
        put("net/minecraft/world/level/Level.java","""
            package net.minecraft.world.level;
            public class Level ${if(target) "implements $PKG.LegacyBrushableAccess.LevelRandom" else ""} {
                public final String name; private final boolean client; private final net.minecraft.server.MinecraftServer server;
                ${if(target) "protected" else "public"} final net.minecraft.util.RandomSource random=new net.minecraft.util.RandomSource();
                public int getterCalls;
                public Level(String name,boolean client,boolean server){this.name=name;this.client=client;this.server=server?new net.minecraft.server.MinecraftServer():null;}
                public boolean isClientSide(){probe.Trace.add("client("+name+")");return client;}
                public net.minecraft.server.MinecraftServer getServer(){probe.Trace.add("server("+name+")");return server;}
                public net.minecraft.util.RandomSource getRandom(){getterCalls++;return new net.minecraft.util.RandomSource();}
                ${if(target) "public net.minecraft.util.RandomSource ${PREFIX}random(){return random;}" else ""}
                public void scheduleTick(net.minecraft.core.BlockPos p,net.minecraft.world.level.block.Block b,int t){probe.Trace.add("schedule("+p+","+t+")");}
                public boolean setBlock(net.minecraft.core.BlockPos p,net.minecraft.world.level.block.state.BlockState s,int flags){probe.Trace.add("set("+p+","+s.block.name+","+s.dust+","+flags+")");return true;}
                public void levelEvent(int id,net.minecraft.core.BlockPos p,int value){probe.Trace.add("event("+id+")");}
                public boolean addFreshEntity(net.minecraft.world.entity.item.ItemEntity e){probe.Trace.add("spawn("+e.item+")");return true;}
            }
        """)
        put("net/minecraft/server/level/ServerLevel.java","package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level { public ServerLevel(String n){super(n,false,true);} }")
        put("net/minecraft/world/level/block/entity/BlockEntityType.java","package net.minecraft.world.level.block.entity; public class BlockEntityType<T> { public static final BlockEntityType<Object> BRUSHABLE_BLOCK=new BlockEntityType<>(); }")
        put("net/minecraft/world/level/block/entity/BlockEntity.java","""
            package net.minecraft.world.level.block.entity;
            public class BlockEntity {
                protected net.minecraft.world.level.Level level; protected final net.minecraft.core.BlockPos worldPosition;private final net.minecraft.world.level.block.state.BlockState state;public int changed;
                public BlockEntity(BlockEntityType<?> t,net.minecraft.core.BlockPos p,net.minecraft.world.level.block.state.BlockState s){worldPosition=p;state=s;}
                public void setLevel(net.minecraft.world.level.Level value){level=value;}
                public net.minecraft.core.BlockPos getBlockPos(){probe.Trace.add("pos");return worldPosition;}
                public net.minecraft.world.level.block.state.BlockState getBlockState(){probe.Trace.add("state");return state;}
                public void setChanged(){changed++;probe.Trace.add("changed");}
            }
        """)
        put("net/minecraft/world/level/block/entity/BrushableBlockEntity.java","""
            package net.minecraft.world.level.block.entity;
            $imports
            public class BrushableBlockEntity extends BlockEntity ${if(target) "implements $PKG.LegacyBrushableAccess" else ""} {
                private static final Logger LOGGER=(f,a,b)->probe.Trace.add("warn("+a+","+b+")");
                private int brushCount;private long brushCountResetsAtTick,coolDownEndsAtTick,lootTableSeed=7;
                private ItemStack item=new ItemStack("held",64);private Direction hitDirection;private ResourceKey<LootTable> lootTable=new ResourceKey<>("table");
                public BrushableBlockEntity(BlockPos p,BlockState s){super(BlockEntityType.BRUSHABLE_BLOCK,p,s);}
                public void setup(net.minecraft.world.level.Level value,int count,long cooldown,boolean hasLoot){level=value;brushCount=count;coolDownEndsAtTick=cooldown;lootTable=hasLoot?new ResourceKey<>("table"):null;}
                private int getCompletionState(){return brushCount==0?0:brushCount<3?1:brushCount<6?2:3;}
                public ItemStack getItem(){return item;}
                public String snapshot(){return brushCount+","+brushCountResetsAtTick+","+coolDownEndsAtTick+","+hitDirection+","+item+","+(lootTable!=null)+","+changed;}
                $methods
            }
        """)
    }

    // Independent compact reference of the four old SDK methods (source sha7c76715d...). No target method is called.
    private val OLD_METHODS="""
        public boolean brush(long time,Player player,Direction direction){
            if(hitDirection==null)hitDirection=direction;brushCountResetsAtTick=time+40L;
            if(time>=coolDownEndsAtTick && level instanceof ServerLevel){coolDownEndsAtTick=time+10L;unpackLootTable(player);int before=getCompletionState();
                if(++brushCount>=10){completed(player);return true;}
                level.scheduleTick(getBlockPos(),getBlockState().getBlock(),2);int after=getCompletionState();
                if(before!=after){BlockState state=getBlockState();BlockState next=state.setValue(BlockStateProperties.DUSTED,Integer.valueOf(after));level.setBlock(getBlockPos(),next,3);}
            }return false;
        }
        public void unpackLootTable(Player player){if(lootTable!=null && level!=null && !level.isClientSide() && level.getServer()!=null){
            LootTable table=level.getServer().reloadableRegistries().getLootTable(lootTable);if(player instanceof ServerPlayer sp)CriteriaTriggers.GENERATE_LOOT.trigger(sp,lootTable);
            LootParams params=new LootParams.Builder((ServerLevel)level).withParameter(LootContextParams.ORIGIN,Vec3.atCenterOf(worldPosition)).withLuck(player.getLuck()).withParameter(LootContextParams.THIS_ENTITY,player).create(LootContextParamSets.CHEST);
            ObjectArrayList<ItemStack> out=table.getRandomItems(params,lootTableSeed);
            item=switch(out.size()){case 0->ItemStack.EMPTY;case 1->out.get(0);default->{LOGGER.warn("Expected max 1 loot from loot table {}, but got {}",lootTable.location(),out.size());yield out.get(0);}};
            lootTable=null;setChanged();
        }}
        private void completed(Player player){if(level!=null && level.getServer()!=null){drop(player);BlockState state=getBlockState();level.levelEvent(3008,getBlockPos(),Block.getId(state));Block block;if(getBlockState().getBlock() instanceof BrushableBlock brushable)block=brushable.getTurnsInto();else block=Blocks.AIR;level.setBlock(worldPosition,block.defaultBlockState(),3);}}
        private void drop(Player player){if(level!=null && level.getServer()!=null){unpackLootTable(player);if(!item.isEmpty()){
            double width=(double)EntityType.ITEM.getWidth(),range=1.0-width,half=width/2.0;Direction direction=Objects.requireNonNullElse(hitDirection,Direction.UP);BlockPos p=worldPosition.relative(direction,1);
            double x=(double)p.getX()+0.5*range+half,y=(double)p.getY()+0.5+(double)(EntityType.ITEM.getHeight()/2.0F),z=(double)p.getZ()+0.5*range+half;
            ItemEntity drop=new ItemEntity(level,x,y,z,item.split(level.random.nextInt(21)+10));drop.setDeltaMovement(Vec3.ZERO);level.addFreshEntity(drop);item=ItemStack.EMPTY;
        }}}
    """

    private val DRIVER="""
        package probe;
        import net.minecraft.world.level.block.entity.BrushableBlockEntity;
        import net.minecraft.world.level.block.state.BlockState;
        import net.minecraft.world.level.block.*;
        import net.minecraft.core.*;
        import net.minecraft.world.level.Level;
        import net.minecraft.server.level.*;
        import net.minecraft.world.level.storage.loot.LootTable;
        public final class Driver {
            static BrushableBlockEntity tile(Level level,int count,long cooldown,boolean loot,boolean brushable){
                var tile=new BrushableBlockEntity(new BlockPos(2,3,4),new BlockState(brushable?new BrushableBlock():new Block("other"),0));tile.setup(level,count,cooldown,loot);return tile;
            }
            public static String run(){
                StringBuilder result=new StringBuilder();var player=new ServerPlayer();
                var client=tile(new Level("client",true,false),0,0,true,true);Trace.events="";Use.brush(client,5,null,null);result.append("client=").append(client.snapshot()).append('|').append(Trace.events).append('\n');
                var unloaded=tile(null,0,100,true,true);Trace.events="";Use.brush(unloaded,1,null,Direction.EAST);Use.unpack(unloaded,null);result.append("unloaded=").append(unloaded.snapshot()).append('|').append(Trace.events).append('\n');
                var level=new ServerLevel("A");var progress=tile(level,0,0,true,true);LootTable.size=1;Trace.events="";Use.order="";
                boolean done=false;for(int i=0;i<10;i++){done=Use.brush(progress,i*10,player,Direction.EAST);if(i==0)Use.brush(progress,1,player,Direction.WEST);}
                if(!done)throw new AssertionError("not completed");result.append("progress=").append(progress.snapshot()).append('|').append(Trace.events).append("|randomGetter=").append(level.getterCalls).append('\n');
                for(int size=0;size<3;size++){var t=tile(new ServerLevel("L"),0,0,true,true);LootTable.size=size;Trace.events="";Use.unpack(t,player);if(size>0 && t.getItem()!=LootTable.first)throw new AssertionError("first identity");result.append("loot").append(size).append('=').append(t.snapshot()).append('|').append(Trace.events).append('\n');}
                var noPlayer=tile(new ServerLevel("N"),0,0,true,true);Trace.events="";try{Use.unpack(noPlayer,null);}catch(NullPointerException expected){Trace.add("NPE");}result.append("nullPlayer=").append(noPlayer.snapshot()).append('|').append(Trace.events).append('\n');
                var swap=tile(new ServerLevel("before"),0,0,true,true);net.minecraft.advancements.CriteriaTriggers.callback=()->swap.setLevel(new ServerLevel("after"));LootTable.size=1;Trace.events="";Use.unpack(swap,player);net.minecraft.advancements.CriteriaTriggers.callback=null;result.append("swap=").append(swap.snapshot()).append('|').append(Trace.events).append('\n');
                for(boolean b:new boolean[]{true,false}){var t=tile(new ServerLevel("fallback"),9,0,false,b);Trace.events="";Use.brush(t,100,null,null);result.append("fallback=").append(t.snapshot()).append('|').append(Trace.events).append('\n');}
                Use.order="";try{Use.brush(null,1,player,Direction.UP);}catch(NullPointerException expected){}String a=Use.order;Use.order="";try{Use.unpack(null,player);}catch(NullPointerException expected){}result.append("args=").append(a).append('|').append(Use.order);
                return result.toString();
            }
        }
    """

    private fun execute(root: Path,sources: Map<String,String>,entry: String="probe.Driver"): String {
        val classes=root.resolve("classes").createDirectories()
        val files=sources.map { (path,text)->root.resolve(path).also { it.parent.createDirectories();it.writeText(text.trimIndent()) } }
        val out=ByteArrayOutputStream()
        assertEquals(0,requireNotNull(ToolProvider.getSystemJavaCompiler()).run(null,out,out,
            *(listOf("-proc:none","-encoding","UTF-8","-d",classes.toString())+files.map(Path::toString)).toTypedArray()),out.toString("UTF-8"))
        return URLClassLoader(arrayOf(classes.toUri().toURL()),null).use { it.loadClass(entry).getMethod("run").invoke(null).toString() }
    }
}
